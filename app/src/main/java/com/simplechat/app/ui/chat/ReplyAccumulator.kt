package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore
import com.simplechat.app.net.Citation
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.StreamEvent
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Compose-facing facade over the Rust streaming reply accumulator
 * (`chat_ui::reply_accumulator::ReplyAccumulatorState`).
 *
 * The response-scoped block index map, pending `Text` / `Thinking` fields,
 * citation url de-duplication, signature accumulation, thinking start/end
 * times, title, stop reason and derived `answer` / `thinking` strings all live
 * in Rust behind one native handle (the tenth stateful UI registry).
 *
 * ### What stays in Kotlin
 * Only serialization and lifecycle: this class turns a [StreamEvent] or a
 * `List<ReplyBlock>` into the existing `ReplyBlocks` JSON dialect
 * (`"type"` discriminator, omitted nulls), calls the stateless-per-event JNI
 * entry point and publishes the decoded snapshot through cached getters. No
 * second block accumulator exists here — when the native library is missing
 * or a call is rejected the facade throws a clear [IllegalStateException].
 *
 * ### Caching and snapshots
 * [consume], [seed] and [settle] invalidate the cached snapshot; the next
 * getter reads one Rust snapshot JSON (`blocks`, `title`, `stopReason`,
 * `answer`, `thinking`) and caches it, so a getter burst costs one JNI call
 * and repeated reads of [blocks] return the same immutable list instance
 * until another event arrives. A previously returned [blocks] list is never
 * mutated by later events. Streaming deltas themselves only send a tiny event
 * JSON per call.
 *
 * ### Lifecycle
 * Each instance allocates a native handle; [close] releases it. The
 * `ChatViewModel` closes accumulators when its stream coroutine finishes
 * (including cancellation) and after each temporary evidence accumulator.
 * `close` is idempotent; after it, getters keep serving the last cached
 * snapshot (so a late flush tick cannot crash), mutating calls throw.
 *
 * 单测覆盖：块增量的归并、引用去重、思考计时、安全拒绝收尾（`ReplyAccumulatorTest`，经真实 JNI）。
 */
class ReplyAccumulator : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L
    private var cached: ReplyAccumulatorSnapshotDto? = null
    private var dirty = true

    init {
        check(NativeCore.enabled) {
            "ReplyAccumulator requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The streaming reply accumulator lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.replyAccumulatorNew(null)
        check(created != 0L) {
            "NativeCore.replyAccumulatorNew returned an invalid handle (0)"
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** Current materialized blocks in arrival order (immutable snapshot). */
    val blocks: List<ReplyBlock>
        get() = snapshot().blocks

    /** Server-generated conversation title received via `Title`, if any. */
    val title: String?
        get() = snapshot().title

    /** Stop reason received via `Stopped` (`"refusal"`, `"max_tokens"`, ...), if any. */
    val stopReason: String?
        get() = snapshot().stopReason

    /** All `Text` blocks concatenated in order (empty when none). */
    val answer: String
        get() = snapshot().answer

    /** All `Thinking` blocks concatenated in order (empty when none). */
    val thinking: String
        get() = snapshot().thinking

    /**
     * 续写：以已有回复开局，新事件往**后面**接。
     *
     * 只种内容、不种 index 映射 —— 续写是**新的一次响应**，它的块序号从 0 重新开始，
     * 与旧的块下标毫无关系。
     */
    fun seed(existing: List<ReplyBlock>) {
        val blocksJson = try {
            ReplyAccumulatorJson.encodeToString(ListSerializer(ReplyBlock.serializer()), existing)
        } catch (failure: Exception) {
            throw IllegalStateException("ReplyAccumulator seed blocks could not be encoded (count=${existing.size})", failure)
        }
        synchronized(lock) {
            val current = requireOpen("replyAccumulatorSeed")
            if (!NativeCore.replyAccumulatorSeed(current, blocksJson)) {
                throw IllegalStateException("NativeCore.replyAccumulatorSeed rejected the block list (count=${existing.size})")
            }
            dirty = true
        }
    }

    /**
     * 归并一个流式事件。只有块级 / 标题 / 结束原因事件会过桥；OpenAI 通道的
     * `Content` / `Reasoning` / `Usage` / `Error` / `Done` / `ToolCallDelta`
     * 与旧实现一样被忽略（不发起 JNI 调用）。
     */
    fun consume(event: StreamEvent, now: Long) {
        val eventJson = encodeEvent(event) ?: return
        synchronized(lock) {
            val current = requireOpen("replyAccumulatorConsume")
            if (!NativeCore.replyAccumulatorConsume(current, eventJson, now)) {
                throw IllegalStateException("NativeCore.replyAccumulatorConsume rejected event type=${event::class.simpleName} now=$now")
            }
            dirty = true
        }
    }

    /**
     * 收尾：把所有未结束的思考块按 [now] 收口。
     *
     * 安全拒绝（`refusal`）**不丢任何已经收到的内容**：`stopReason` 仍记着
     * `refusal`，已写入的正文与思考只是不模拟删除。
     */
    fun settle(now: Long) {
        synchronized(lock) {
            val current = requireOpen("replyAccumulatorSettle")
            if (!NativeCore.replyAccumulatorSettle(current, now)) {
                throw IllegalStateException("NativeCore.replyAccumulatorSettle was rejected for now=$now")
            }
            dirty = true
        }
    }

    /** 思考总用时（毫秒）。没有思考块时为 null。 */
    fun thinkingMillis(now: Long): Long? {
        val raw = synchronized(lock) {
            val current = requireOpen("replyAccumulatorThinkingMillis")
            NativeCore.replyAccumulatorThinkingMillis(current, now)
                ?: throw IllegalStateException("NativeCore.replyAccumulatorThinkingMillis returned null for now=$now")
        }
        val element = try {
            ReplyAccumulatorJson.parseToJsonElement(raw)
        } catch (failure: Exception) {
            throw IllegalStateException("NativeCore.replyAccumulatorThinkingMillis returned unreadable JSON", failure)
        }
        return when {
            element is JsonNull -> null
            element is JsonPrimitive && !element.isString -> element.content.toLongOrNull()
                ?: throw IllegalStateException("NativeCore.replyAccumulatorThinkingMillis returned a non-integer value")
            else -> throw IllegalStateException("NativeCore.replyAccumulatorThinkingMillis returned an unexpected JSON shape")
        }
    }

    /**
     * Releases the native handle. Idempotent; the last cached snapshot stays
     * readable, mutating calls after [close] throw [IllegalStateException].
     */
    override fun close() {
        val previous = synchronized(lock) {
            val previous = handle
            handle = 0L
            previous
        }
        if (previous != 0L) {
            NativeCore.replyAccumulatorFree(previous)
        }
    }

    /** Must be called with [lock] held. */
    private fun requireOpen(operation: String): Long {
        val current = handle
        if (current == 0L) {
            throw IllegalStateException("ReplyAccumulator is closed; $operation cannot be applied")
        }
        return current
    }

    private fun snapshot(): ReplyAccumulatorSnapshotDto = synchronized(lock) {
        val existing = cached
        if (existing != null && !dirty) return existing
        val current = handle
        if (current == 0L) {
            // Closed: keep the last known snapshot rather than throwing from a
            // getter that a late background flush might still touch.
            val fallback = existing ?: ReplyAccumulatorSnapshotDto()
            cached = fallback
            dirty = false
            return fallback
        }
        val raw = NativeCore.replyAccumulatorSnapshot(current)
            ?: throw IllegalStateException("NativeCore.replyAccumulatorSnapshot returned null for an open handle")
        val decoded = try {
            ReplyAccumulatorJson.decodeFromString(ReplyAccumulatorSnapshotDto.serializer(), raw)
        } catch (failure: Exception) {
            throw IllegalStateException("NativeCore.replyAccumulatorSnapshot returned an unreadable snapshot", failure)
        }
        cached = decoded
        dirty = false
        decoded
    }

    private fun encodeEvent(event: StreamEvent): String? = when (event) {
        is StreamEvent.BlockStart -> buildJsonObject {
            put("type", "blockStart")
            put("index", event.index)
            put("block", ReplyAccumulatorJson.encodeToJsonElement(ReplyBlock.serializer(), event.block))
        }.toString()

        is StreamEvent.TextDelta -> buildJsonObject {
            put("type", "textDelta")
            put("index", event.index)
            put("text", event.text)
        }.toString()

        is StreamEvent.ThinkingDelta -> buildJsonObject {
            put("type", "thinkingDelta")
            put("index", event.index)
            put("text", event.text)
        }.toString()

        is StreamEvent.SignatureDelta -> buildJsonObject {
            put("type", "signatureDelta")
            put("index", event.index)
            put("signature", event.signature)
        }.toString()

        is StreamEvent.CitationDelta -> buildJsonObject {
            put("type", "citationDelta")
            put("index", event.index)
            put("citation", ReplyAccumulatorJson.encodeToJsonElement(Citation.serializer(), event.citation))
        }.toString()

        is StreamEvent.BlockStop -> buildJsonObject {
            put("type", "blockStop")
            put("index", event.index)
        }.toString()

        is StreamEvent.Title -> buildJsonObject {
            put("type", "title")
            put("text", event.text)
        }.toString()

        is StreamEvent.Stopped -> buildJsonObject {
            put("type", "stopped")
            put("reason", event.reason?.let { JsonPrimitive(it) } ?: JsonNull)
        }.toString()

        // OpenAI 通道增量与其他非块级事件不进入块累加器。
        is StreamEvent.Content, is StreamEvent.Reasoning, StreamEvent.Done,
        is StreamEvent.Error, is StreamEvent.ToolCallDelta, is StreamEvent.Usage -> null
    }

    companion object {
        /** 安全拒绝的结束原因字面值。 */
        const val Refusal = "refusal"

        /** 输出被上限截断 —— 可以续写。 */
        const val MaxTokens = "max_tokens"
    }
}

/**
 * One Rust snapshot of `ReplyAccumulatorState`. Field order matches the Rust
 * struct; decoding ignores unknown fields and absent nulls use the defaults.
 */
@Serializable
internal data class ReplyAccumulatorSnapshotDto(
    val blocks: List<ReplyBlock> = emptyList(),
    val title: String? = null,
    val stopReason: String? = null,
    val answer: String = "",
    val thinking: String = "",
)

/**
 * JSON dialect shared with Rust for block lists, events and snapshots: the
 * same sealed `ReplyBlock` serialization as `ReplyBlocks` (type discriminator
 * `"type"`, defaults encoded, nulls omitted) plus lenient decoding of native
 * snapshots.
 */
internal val ReplyAccumulatorJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}
