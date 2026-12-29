package com.simplechat.app.ui.chat

import com.simplechat.app.net.Citation
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.ReplyBlocks
import com.simplechat.app.net.StreamEvent
import com.simplechat.core.ConversationCheckpoint
import com.simplechat.core.MessageDelta as RuntimeMessageDelta
import com.simplechat.core.MessageRole as RuntimeRole
import com.simplechat.core.MessageSnapshot
import com.simplechat.core.MessageStatus as RuntimeMessageStatus
import com.simplechat.core.RuntimeEvent as CoreRuntimeEvent
import com.simplechat.core.StreamDelta
import com.simplechat.core.TurnCheckpoint
import com.simplechat.core.TurnPhase
import com.simplechat.core.TurnUsage
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * JSON dialect shared with the Rust conversation runtime for the **persisted**
 * reply-blocks blob (`ReplyBlocks` serialization: `"type"` discriminator,
 * defaults encoded, nulls omitted) and for the single-block payload carried by
 * `BlockStart` deltas. This is the only JSON left in the streaming path; live
 * deltas themselves are typed UniFFI enums and never carry the whole message.
 */
internal val ConversationStreamJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

internal fun encodeReplyBlock(block: ReplyBlock): String =
    ConversationStreamJson.encodeToString(ReplyBlock.serializer(), block)

internal fun encodeReplyBlocks(blocks: List<ReplyBlock>): String =
    ConversationStreamJson.encodeToString(ListSerializer(ReplyBlock.serializer()), blocks)

internal fun decodeReplyBlocks(raw: String?): List<ReplyBlock> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        ConversationStreamJson.decodeFromString(ListSerializer(ReplyBlock.serializer()), raw)
    }.getOrDefault(emptyList())
}

/** Map one typed SSE event to the typed `StreamDelta` fed to `pushStream`. */
internal fun StreamEvent.toStreamDelta(): StreamDelta? = when (this) {
    is StreamEvent.Content -> StreamDelta.Text(text)
    is StreamEvent.Reasoning -> StreamDelta.Reasoning(text)
    is StreamEvent.BlockStart -> StreamDelta.BlockStart(index.toUInt(), encodeReplyBlock(block))
    is StreamEvent.TextDelta -> StreamDelta.BlockText(index.toUInt(), text)
    is StreamEvent.ThinkingDelta -> StreamDelta.BlockThinking(index.toUInt(), text)
    is StreamEvent.SignatureDelta -> StreamDelta.Signature(index.toUInt(), signature)
    is StreamEvent.CitationDelta ->
        StreamDelta.Citation(index.toUInt(), citation.url, citation.title, citation.citedText)
    is StreamEvent.BlockStop -> StreamDelta.BlockStop(index.toUInt())
    is StreamEvent.ToolCallDelta ->
        StreamDelta.ToolCallDelta(index.toUInt(), id, name, arguments)
    is StreamEvent.Title -> StreamDelta.Title(text)
    is StreamEvent.Stopped -> StreamDelta.Stopped(reason)
    is StreamEvent.Usage ->
        StreamDelta.Usage(promptTokens.toLong(), completionTokens.toLong(), cacheHitTokens?.toLong())
    StreamEvent.Done, is StreamEvent.Error -> null
}

internal fun MessageRole.toRuntimeRole(): RuntimeRole = when (this) {
    MessageRole.USER -> RuntimeRole.USER
    MessageRole.ASSISTANT -> RuntimeRole.ASSISTANT
}

internal fun RuntimeRole.toUiRole(): MessageRole = when (this) {
    RuntimeRole.USER -> MessageRole.USER
    RuntimeRole.ASSISTANT -> MessageRole.ASSISTANT
}

internal fun MessageStatus.toRuntimeStatus(): RuntimeMessageStatus = when (this) {
    MessageStatus.DONE -> RuntimeMessageStatus.DONE
    MessageStatus.STREAMING -> RuntimeMessageStatus.STREAMING
    MessageStatus.STOPPED -> RuntimeMessageStatus.STOPPED
    MessageStatus.ERROR -> RuntimeMessageStatus.ERROR
}

internal fun RuntimeMessageStatus.toUiStatus(): MessageStatus = when (this) {
    RuntimeMessageStatus.DONE -> MessageStatus.DONE
    RuntimeMessageStatus.STREAMING -> MessageStatus.STREAMING
    RuntimeMessageStatus.STOPPED -> MessageStatus.STOPPED
    RuntimeMessageStatus.ERROR -> MessageStatus.ERROR
}

private fun UiMessage.usageOrNull(): TurnUsage? {
    if (tokensIn == null && tokensOut == null && cacheHitTokens == null) return null
    return TurnUsage(
        promptTokens = (tokensIn ?: 0).toLong(),
        completionTokens = (tokensOut ?: 0).toLong(),
        cacheHitTokens = cacheHitTokens?.toLong(),
    )
}

/**
 * Project a display row into the runtime's canonical message shape. Used only
 * when the runtime is (re)loaded from the active path at the start of a turn or
 * on reopen; not on the streaming hot path.
 */
internal fun UiMessage.toRuntimeSnapshot(): MessageSnapshot = MessageSnapshot(
    id = id,
    role = role.toRuntimeRole(),
    content = content,
    reasoning = reasoning.orEmpty(),
    status = status.toRuntimeStatus(),
    revision = 1L,
    createdAt = createdAt,
    updatedAt = createdAt,
    title = null,
    stopReason = stopReason,
    errorMessage = errorMessage,
    usage = usageOrNull(),
    timelineJson = ReplyBlocks.encode(timeline),
)

/**
 * Patch the runtime-owned fields of a display row from a committed snapshot.
 * Local-only fields (attachments, model, variant info, ttft/tps, image request,
 * reasoningDone) survive. `timelineJson == null` keeps the local timeline (the
 * plain OpenAI channel builds its timeline locally from research/citations;
 * placeholder commits have no timeline yet).
 */
internal fun UiMessage.mergedWith(snapshot: MessageSnapshot): UiMessage {
    val nextTimeline = snapshot.timelineJson?.let(::decodeReplyBlocks)
    val nextUsage = snapshot.usage
    return copy(
        content = snapshot.content,
        reasoning = snapshot.reasoning.ifEmpty { null },
        status = snapshot.status.toUiStatus(),
        errorMessage = snapshot.errorMessage,
        stopReason = snapshot.stopReason,
        timeline = nextTimeline ?: timeline,
        tokensIn = nextUsage?.promptTokens?.toInt()?.takeIf { it > 0 } ?: tokensIn,
        tokensOut = nextUsage?.completionTokens?.toInt()?.takeIf { it > 0 } ?: tokensOut,
        cacheHitTokens = nextUsage?.cacheHitTokens?.toInt() ?: cacheHitTokens,
    )
}

/** Build a display row from a canonical snapshot when no local row exists yet. */
internal fun MessageSnapshot.toUiMessage(): UiMessage = UiMessage(
    id = id,
    role = role.toUiRole(),
    content = content,
    reasoning = reasoning.ifEmpty { null },
    status = status.toUiStatus(),
    errorMessage = errorMessage,
    stopReason = stopReason,
    timeline = decodeReplyBlocks(timelineJson),
    tokensIn = usage?.promptTokens?.toInt()?.takeIf { it > 0 },
    tokensOut = usage?.completionTokens?.toInt()?.takeIf { it > 0 },
    cacheHitTokens = usage?.cacheHitTokens?.toInt(),
    createdAt = createdAt,
)

/**
 * Snapshot of the active path for `ConversationRuntime.load` (before a turn or
 * on reopen). Hidden "deleted navigation" placeholder rows are not real
 * messages and are left out of the runtime view.
 */
internal fun runtimeCheckpoint(
    conversationId: String,
    title: String,
    path: List<UiMessage>,
    turn: TurnCheckpoint? = null,
): ConversationCheckpoint = ConversationCheckpoint(
    conversationId = conversationId,
    title = title,
    messages = path.filterNot { it.deletedNavigation }.map { it.toRuntimeSnapshot() },
    revision = path.size.toLong(),
    cursor = 0L,
    turn = turn,
)

/**
 * Turn checkpoint for a dangling `STREAMING` row found on reopen: restore it as
 * `Cancelling` in the runtime and let `finishTurn(Cancelled)` commit the
 * partial reply. The reply-blocks timeline (when present) is rebuilt into the
 * accumulator snapshot so the committed timeline is preserved.
 */
internal fun UiMessage.toRecoveryTurnCheckpoint(nowMillis: Long): TurnCheckpoint {
    val blocks = timeline
    val hasBlocks = blocks.isNotEmpty()
    // A clean block-channel message derives content/reasoning from its Text /
    // Thinking blocks. Older or partially persisted rows may carry a timeline and
    // a separate reasoning string without a Thinking block: keep that reasoning
    // as the plain baseline so recovery does not drop it. Same for text content
    // not represented by any Text block.
    val hasTextBlock = blocks.any { it is ReplyBlock.Text && it.text.isNotEmpty() }
    val hasThinkingBlock = blocks.any { it is ReplyBlock.Thinking && it.thinking.isNotEmpty() }
    val accumulatorSnapshot = if (hasBlocks) {
        ConversationStreamJson.encodeToString(
            ReplyAccumulatorSnapshotWire.serializer(),
            ReplyAccumulatorSnapshotWire(
                blocks = blocks,
                stopReason = stopReason,
                answer = content,
                thinking = reasoning.orEmpty(),
            ),
        )
    } else {
        null
    }
    return TurnCheckpoint(
        turnId = "recover-$id",
        messageId = id,
        phase = TurnPhase.CANCELLING,
        nextSeq = 1L,
        startedAt = if (createdAt > 0) createdAt else nowMillis,
        plainAnswer = if (hasTextBlock) "" else content,
        plainReasoning = if (hasThinkingBlock) "" else reasoning.orEmpty(),
        accumulatorSnapshotJson = accumulatorSnapshot,
        pendingTitle = null,
        stopReason = stopReason,
        usage = usageOrNull(),
    )
}

/**
 * Compact wire mirror of `chat_core::reply_accumulator::ReplyAccumulatorSnapshot`
 * (the checkpoint blob accepted by `ConversationRuntime.load`).
 */
@Serializable
private data class ReplyAccumulatorSnapshotWire(
    val blocks: List<ReplyBlock> = emptyList(),
    val title: String? = null,
    val stopReason: String? = null,
    val answer: String = "",
    val thinking: String = "",
)

/**
 * Applies `ConversationRuntime` events to the Compose display buffer.
 *
 * - `MessageDelta`: in-place append only (text / reasoning / one block delta).
 * - `MessageCommitted`: replace the runtime-owned fields of the target row.
 * - `Resync`: reported to the caller, which fetches `messages()` / checkpoint.
 *
 * The response-scoped `index → timeline position` map mirrors the runtime's
 * accumulator mapping so block deltas land on the right displayed block.
 */
internal class ConversationDisplayProjector(private val mirror: ConversationMirror) {
    private val blockIndex = mutableMapOf<Int, Int>()

    /** New streaming attempt / reset: response-scoped block indices restart. */
    fun resetTurn() {
        blockIndex.clear()
    }

    /** Apply one event; returns true when the caller must resynchronise. */
    fun apply(event: CoreRuntimeEvent): Boolean = when (event) {
        is CoreRuntimeEvent.MessageDelta -> {
            val delta = event.delta
            if (delta is RuntimeMessageDelta.BlockStop) {
                blockIndex.remove(delta.index.toInt())
            } else {
                patch(event.messageId) { applyDelta(it, delta) }
            }
            false
        }
        is CoreRuntimeEvent.MessageCommitted -> {
            val snapshot = event.snapshot
            if (snapshot != null) merge(snapshot)
            false
        }
        is CoreRuntimeEvent.Resync -> true
        is CoreRuntimeEvent.SliceChanged, is CoreRuntimeEvent.TurnChanged -> false
    }

    /** Merge a `messages()` window after a `Resync`. */
    fun applyWindow(snapshots: List<MessageSnapshot>) {
        snapshots.forEach(::merge)
    }

    private fun merge(snapshot: MessageSnapshot) {
        val existing = mirror.messages.lastOrNull { it.id == snapshot.id }
        if (existing == null) mirror.append(snapshot.toUiMessage())
        else mirror.replace(snapshot.id, existing.mergedWith(snapshot))
    }

    private inline fun patch(id: String, transform: (UiMessage) -> UiMessage) {
        val index = mirror.messages.indexOfLast { it.id == id }
        if (index >= 0) mirror.replace(id, transform(mirror.messages[index]))
    }

    private fun applyDelta(message: UiMessage, delta: RuntimeMessageDelta): UiMessage = when (delta) {
        /*
         * Plain OpenAI / Responses channel. When research blocks were already
         * projected into `timeline`, the trailing thinking / answer blocks must
         * keep growing in place so the timeline UI (which renders from
         * `timeline` when non-empty) streams live. With an empty timeline the
         * UI renders from content/reasoning, so only those fields change.
         */
        is RuntimeMessageDelta.Text -> {
            val content = message.content + delta.text
            val blocks = message.timeline
            if (blocks.isEmpty()) {
                message.copy(content = content)
            } else {
                val updated = blocks.toMutableList()
                val last = updated.lastOrNull()
                if (last is ReplyBlock.Text) {
                    updated[updated.size - 1] = last.copy(text = last.text + delta.text)
                } else {
                    updated.add(ReplyBlock.Text(delta.text))
                }
                message.copy(content = content, timeline = updated)
            }
        }
        is RuntimeMessageDelta.Reasoning -> {
            val reasoning = (message.reasoning.orEmpty() + delta.text).ifEmpty { null }
            val blocks = message.timeline
            if (blocks.isEmpty()) {
                message.copy(reasoning = reasoning)
            } else {
                val updated = blocks.toMutableList()
                when (val last = updated.lastOrNull()) {
                    is ReplyBlock.Thinking ->
                        updated[updated.size - 1] = last.copy(thinking = last.thinking + delta.text)
                    is ReplyBlock.Text -> {
                        val before = updated.getOrNull(updated.size - 2)
                        if (before is ReplyBlock.Thinking) {
                            updated[updated.size - 2] = before.copy(thinking = before.thinking + delta.text)
                        } else {
                            updated.add(updated.size - 1, ReplyBlock.Thinking(delta.text))
                        }
                    }
                    else -> updated.add(ReplyBlock.Thinking(delta.text))
                }
                message.copy(reasoning = reasoning, timeline = updated)
            }
        }
        is RuntimeMessageDelta.BlockStart -> {
            val block = runCatching {
                ConversationStreamJson.decodeFromString(ReplyBlock.serializer(), delta.blockJson)
            }.getOrNull() ?: return message
            blockIndex[delta.index.toInt()] = message.timeline.size
            when (block) {
                is ReplyBlock.Text -> message.copy(
                    timeline = message.timeline + block,
                    content = message.content + block.text,
                )
                is ReplyBlock.Thinking -> message.copy(
                    timeline = message.timeline + block,
                    reasoning = (message.reasoning.orEmpty() + block.thinking).ifEmpty { null },
                )
                else -> message.copy(timeline = message.timeline + block)
            }
        }
        is RuntimeMessageDelta.BlockText -> {
            val position = blockIndex[delta.index.toInt()] ?: return message
            val blocks = message.timeline.toMutableList()
            val block = blocks.getOrNull(position) as? ReplyBlock.Text ?: return message
            blocks[position] = block.copy(text = block.text + delta.text)
            message.copy(timeline = blocks, content = message.content + delta.text)
        }
        is RuntimeMessageDelta.BlockThinking -> {
            val position = blockIndex[delta.index.toInt()] ?: return message
            val blocks = message.timeline.toMutableList()
            val block = blocks.getOrNull(position) as? ReplyBlock.Thinking ?: return message
            blocks[position] = block.copy(thinking = block.thinking + delta.text)
            message.copy(
                timeline = blocks,
                reasoning = (message.reasoning.orEmpty() + delta.text).ifEmpty { null },
            )
        }
        is RuntimeMessageDelta.Signature -> {
            val position = blockIndex[delta.index.toInt()] ?: return message
            val blocks = message.timeline.toMutableList()
            val block = blocks.getOrNull(position) as? ReplyBlock.Thinking ?: return message
            blocks[position] = block.copy(signature = block.signature.orEmpty() + delta.signature)
            message.copy(timeline = blocks)
        }
        is RuntimeMessageDelta.Citation -> {
            val position = blockIndex[delta.index.toInt()] ?: return message
            val blocks = message.timeline.toMutableList()
            val block = blocks.getOrNull(position) as? ReplyBlock.Text ?: return message
            if (block.citations.any { it.url == delta.url }) return message
            blocks[position] = block.copy(
                citations = block.citations + Citation(
                    url = delta.url,
                    title = delta.title,
                    citedText = delta.citedText,
                ),
            )
            message.copy(timeline = blocks)
        }
        is RuntimeMessageDelta.BlockStop -> message
        // OpenAI function-call deltas are forwarded to the image tool only and
        // are not part of the rendered timeline.
        is RuntimeMessageDelta.ToolCallDelta -> message
        is RuntimeMessageDelta.Title -> message
    }
}
