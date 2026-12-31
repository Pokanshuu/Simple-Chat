package com.simplechat.app.ui.chat

import com.simplechat.app.R
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.data.DefaultAutoCompactThresholdSentinel
import com.simplechat.app.data.CompactionCheckpoint
import com.simplechat.app.data.MinAutoCompactThresholdPercent
import com.simplechat.app.data.MaxAutoCompactReserveTokens
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.db.CompactionEntity
import com.simplechat.app.net.isWithheldSearchAnswer
import com.simplechat.core.compactionPlan
import com.simplechat.core.contextCompactDefaultThresholdPercent
import com.simplechat.core.contextCompactRecentTokenBudget
import com.simplechat.core.contextCompactReserveTokens
import com.simplechat.core.contextCompactThresholdPercent
import com.simplechat.core.contextCompactThresholdTokensForPercent
import com.simplechat.core.contextCompactThresholdTokensForSetting
import androidx.annotation.StringRes
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** 默认档按“最多保留 32k”反推出的阈值百分比。 */
internal fun autoCompactDefaultThresholdPercent(modelWindow: Int): Float {
    return contextCompactDefaultThresholdPercent(modelWindow).toFloat()
}

/**
 * 把持久化档位换算成实际阈值百分比。
 *
 * 25 / 50 是字面阈值；100 是“默认保留 32k”的哨兵值，会换算成当前窗口对应的
 * `(窗口 - 32k) / 窗口`。自定义值不能晚于默认档。
 */
internal fun autoCompactThresholdPercent(
    modelWindow: Int,
    settingPercent: Int = DefaultAutoCompactThresholdSentinel,
): Float {
    return contextCompactThresholdPercent(modelWindow, settingPercent).toFloat()
}

internal fun autoCompactThresholdTokensForSetting(
    modelWindow: Int,
    settingPercent: Int = DefaultAutoCompactThresholdSentinel,
): Int = contextCompactThresholdTokensForSetting(modelWindow, settingPercent)

internal fun autoCompactThresholdTokensForPercent(
    modelWindow: Int,
    thresholdPercent: Float,
): Int {
    return contextCompactThresholdTokensForPercent(modelWindow, thresholdPercent.toDouble())
}

/** 阈值是进度，保留区是它的补集。 */
internal fun autoCompactReserveTokens(
    modelWindow: Int,
    settingPercent: Int = DefaultAutoCompactThresholdSentinel,
): Int {
    return contextCompactReserveTokens(modelWindow, settingPercent)
}

/** Reserve room for the summary while keeping recent turns verbatim. */
internal fun compactionRecentTokenBudget(
    modelWindow: Int,
    requestWindow: Int?,
    thresholdPercent: Int = DefaultAutoCompactThresholdSentinel,
): Int {
    return contextCompactRecentTokenBudget(modelWindow, requestWindow ?: 0, thresholdPercent)
}

/** Messages that are still eligible to be folded into the summary. */
internal fun compactionCandidates(
    path: List<UiMessage>,
    compaction: CompactionEntity?,
): List<UiMessage> {
    if (path.isEmpty()) return emptyList()
    val request = buildJsonObject {
        put("op", "candidates")
        put("rows", JsonArray(path.map { message ->
            buildJsonObject {
                put("id", message.id)
                put("streaming", message.streaming)
                put("contentBlank", message.content.isBlank())
                put("hasAttachments", message.attachments.isNotEmpty())
                put(
                    "contextExcluded",
                    message.role == MessageRole.ASSISTANT &&
                        isWithheldSearchAnswer(message.content, message.stopReason),
                )
            }
        }))
        compaction?.let { put("compaction", compactionRefJson(it)) }
    }
    val byId = path.associateBy { it.id }
    return compactionPlanCall(request).getValue("ids").jsonArray.mapNotNull { element ->
        byId[element.jsonPrimitive.content]
    }
}

internal fun compactedSummaryReduced(previous: String, next: String): Boolean =
    compactionPlanCall(
        buildJsonObject {
            put("op", "summaryReduced")
            put("previous", previous)
            put("next", next)
        },
    ).getValue("reduced").jsonPrimitive.boolean

/**
 * 摘要输出目标长度（P2-9）。
 *
 * 三档的 `targetDivisor` / `targetMaxChars` 与
 * `(maxTokens / divisor).coerceIn(32, targetMaxChars)` 都在 Rust
 * `compaction_plan`（`outputTarget`）；Kotlin 只传档位名和本轮 `maxTokens`。
 */
internal fun compactionOutputTarget(maxTokens: Int, detail: CompactionDetailLevel): Int =
    compactionPlanCall(
        buildJsonObject {
            put("op", "outputTarget")
            put("detail", detail.name)
            put("maxTokens", maxTokens)
        },
    ).getValue("target").jsonPrimitive.int

internal fun hasCompactableHistory(
    path: List<UiMessage>,
    compaction: CompactionEntity?,
    modelWindow: Int,
    thresholdPercent: Int = DefaultAutoCompactThresholdSentinel,
): Boolean {
    if (modelWindow <= 0) return false
    val candidates = compactionCandidates(path, compaction)
    return compactionCutIndex(candidates, compactionRecentTokenBudget(modelWindow, null, thresholdPercent)) > 0
}

/**
 * 候选消息的输入 token 合计（P2-9）：每条 `content + 8 + attachments`。
 *
 * `+8` 的每条消息请求开销与求和都在 Rust `compaction_plan`，避免它与上下文统计的
 * 同值字面量在 Kotlin 侧出现第二份；Kotlin 只整理候选行的 content/attachment 估算。
 */
internal fun compactionCandidateTokenTotal(messages: List<UiMessage>): Int {
    if (messages.isEmpty()) return 0
    val request = buildJsonObject {
        put("op", "candidateTokenTotal")
        put("rows", JsonArray(messages.map { message ->
            buildJsonObject {
                put("contentTokens", TokenEstimate.of(message.content))
                put("attachmentTokens", attachmentTokenSummary(message.attachments).tokens)
            }
        }))
    }
    return compactionPlanCall(request).getValue("total").jsonPrimitive.int
}

/** Keep six messages when practical, but allow recovery even when a few messages fill the window. */
internal fun compactionCutIndex(
    messages: List<UiMessage>,
    recentTokenBudget: Int,
    keepRecentMessages: Int = 6,
    forceLatestIntoSummary: Boolean = false,
): Int {
    if (messages.isEmpty()) return 0
    val request = buildJsonObject {
        put("op", "cutIndexWithTokenCosts")
        put("rows", JsonArray(messages.map { message ->
            buildJsonObject {
                put("isUser", message.role == MessageRole.USER)
                put("contentTokens", TokenEstimate.of(message.content))
                put("attachmentTokens", attachmentTokenSummary(message.attachments).tokens)
            }
        }))
        put("recentTokenBudget", recentTokenBudget)
        put("keepRecentMessages", keepRecentMessages)
        put("forceLatestIntoSummary", forceLatestIntoSummary)
    }
    return compactionPlanCall(request).getValue("cut").jsonPrimitive.int
}

private fun compactionRefJson(compaction: CompactionEntity): JsonObject = buildJsonObject {
    put("throughMessageId", compaction.throughMessageId)
    put("summaryBlank", compaction.summary.isBlank())
}

private fun compactionPlanCall(request: JsonObject): JsonObject {
    val raw = compactionPlan(request.toString())
        ?: error("Native compaction plan returned null")
    return apiProfileJson.parseToJsonElement(raw).jsonObject
}

internal data class CompactionPrompts(
    val system: String,
    val existing: String,
    val newMessages: String,
    val user: String,
    val assistant: String,
    val image: String,
    val unreadableAttachment: String,
    val remoteAttachmentSupplement: String = "",
)

internal enum class CompactionStyle { GENERAL, CREATIVE, TECHNICAL }

/** 手动压缩的摘要详细程度；自动压缩固定使用 [BALANCED]。 */
enum class CompactionDetailLevel(
    @StringRes val labelRes: Int,
    @StringRes val instructionRes: Int,
) {
    CONCISE(R.string.compact_detail_concise, R.string.prompt_compact_detail_concise),
    BALANCED(R.string.compact_detail_balanced, R.string.prompt_compact_detail_balanced),
    DETAILED(R.string.compact_detail_detailed, R.string.prompt_compact_detail_detailed),
}

/** Classify from user-authored context, ignoring code fences and quoted assistant output. */
internal fun classifyCompaction(messages: List<UiMessage>, previousSummary: String? = null): CompactionStyle {
    val request = buildJsonObject {
        put("op", "classify")
        put(
            "userContents",
            JsonArray(messages.filter { it.role == MessageRole.USER }.map { JsonPrimitive(it.content) }),
        )
        previousSummary?.let { put("previousSummary", it) }
    }
    return when (compactionPlanCall(request).getValue("style").jsonPrimitive.content) {
        "CREATIVE" -> CompactionStyle.CREATIVE
        "TECHNICAL" -> CompactionStyle.TECHNICAL
        else -> CompactionStyle.GENERAL
    }
}

/** Yield original text in order; never concatenate the whole history or a huge attachment. */
internal fun compactionSegments(
    messages: List<UiMessage>,
    previousSummary: String?,
    prompts: CompactionPrompts,
): Sequence<String> = sequence {
    if (!previousSummary.isNullOrBlank()) {
        yield(prompts.existing)
        yield(previousSummary)
        yield(prompts.newMessages)
    }
    val promptJson = buildJsonObject {
        put("user", prompts.user)
        put("assistant", prompts.assistant)
        put("image", prompts.image)
        put("unreadableAttachment", prompts.unreadableAttachment)
    }
    for (message in messages) {
        val request = buildJsonObject {
            put("op", "messageSegments")
            put("role", if (message.role == MessageRole.USER) "user" else "assistant")
            put("content", message.content)
            put("attachments", JsonArray(message.attachments.map { attachment ->
                buildJsonObject {
                    put("kind", attachment.kind.name)
                    put("name", attachment.name)
                    put("data", attachment.data)
                    attachment.fileId?.let { put("fileId", it) }
                    put("remoteImage", attachment.remoteImage)
                }
            }))
            put("prompts", promptJson)
        }
        val segments = compactionPlanCall(request).getValue("segments").jsonArray
        for (segment in segments) yield(segment.jsonPrimitive.content)
    }
}

internal data class CompactionProgress(
    val level: Int,
    val batch: Int,
    val processedChars: Long,
    val totalChars: Long,
    val attempt: Int,
    val inputChars: Int,
    val effectiveWindow: Int,
    val outputTokens: Int,
    val isWholeSource: Boolean = level == 0 && processedChars == 0L && inputChars.toLong() == totalChars,
    val recovery: CompactionFailureKind? = null,
)

internal const val CompactionRequestLimit = 8
private const val CompactionDeadlineMillis = 180_000L

/** Each explicit invocation gets one budget shared by source, merge and rejected requests. */
internal suspend fun compactInBatches(
    segments: Sequence<String>,
    prompts: CompactionPrompts,
    contextWindow: Int,
    checkpoint: CompactionCheckpoint = CompactionCheckpoint(),
    onCheckpoint: suspend (CompactionCheckpoint) -> Unit = {},
    onProgress: suspend (CompactionProgress) -> Unit = {},
    attemptTimeoutMillis: (Int) -> Long = { if (it <= 4_000) 45_000L else 90_000L },
    harnessBudget: Boolean = false,
    deadlineMillis: Long = CompactionDeadlineMillis,
    summarize: suspend (transcript: String, maxTokens: Int, batch: Int) -> String,
): String = withTimeoutOrNull(deadlineMillis) {
    require(contextWindow > 0)
    if (checkpoint.outputExhausted && !(harnessBudget && checkpoint.requestWindow >= 524_288 && !checkpoint.triedHarnessBudget)) throw AppTextException(R.string.compact_output_exhausted)
    val session = CompactionBatchSession(checkpoint, contextWindow, prompts.system, harnessBudget)
    try {
        var state = session.checkpoint
        var attempts = 0
        while (state.level <= 12) {
            currentCoroutineContext().ensureActive()
            val source = if (state.level == 0) segments else state.sources.asSequence().flatMap { sequenceOf(it, "\n\n") }
            val totalChars = source.sumOf { it.length.toLong() }
            val bufferSize = session.beginLevel(totalChars)
            val chunks = sequence {
                for (segment in source) yieldAll(session.pushSegment(segment))
                yieldAll(session.finishChunks())
            }.iterator()
            var pending = ""
            while (pending.isNotEmpty() || chunks.hasNext()) {
                currentCoroutineContext().ensureActive()
                if (attempts >= CompactionRequestLimit) throw AppTextException(R.string.compact_request_cap, CompactionRequestLimit)
                if (pending.length < minOf(bufferSize, state.chunkChars) && chunks.hasNext()) pending += chunks.next()
                val plan = session.nextRequest(pending)
                if (plan.end <= 0) throw CompactionRequestFailure(CompactionFailureKind.INPUT_LIMIT)
                val end = plan.end
                val outputTokens = plan.outputTokens
                val input = pending.substring(0, end)
                val progress = CompactionProgress(state.level, state.summaries.size + 1, state.offset, totalChars, ++attempts, end, state.requestWindow, outputTokens)
                onProgress(progress)
                val accepted = try {
                    val candidate = withTimeoutOrNull(if (outputTokens == 65_536) deadlineMillis else attemptTimeoutMillis(end)) {
                        summarize(input, outputTokens, progress.batch)
                    }?.trim() ?: throw CompactionRequestFailure(CompactionFailureKind.TIMEOUT)
                    currentCoroutineContext().ensureActive()
                    val result = session.accept(candidate)
                    when (result.action) {
                        "empty" -> throw CompactionRequestFailure(CompactionFailureKind.EMPTY)
                        "truncated" -> throw CompactionRequestFailure(CompactionFailureKind.TRUNCATED)
                        else -> result
                    }
                } catch (failure: CompactionRequestFailure) {
                    // A timeout or a partial response may already be billed. Only an explicit input
                    // rejection justifies using smaller requests.
                    val recovery = session.fail(failure.kind.name, failure.inputLimit?.toLong() ?: 0L)
                    recovery.checkpoint?.let { state = it }
                    if (recovery.changed) onCheckpoint(state)
                    onProgress(progress.copy(recovery = failure.kind))
                    when (recovery.action) {
                        "outputExhausted" -> throw AppTextException(R.string.compact_output_exhausted)
                        "retry" -> continue
                        else -> throw failure
                    }
                } catch (_: IOException) {
                    throw CompactionRequestFailure(CompactionFailureKind.TRANSIENT)
                }
                state = accepted.checkpoint ?: error("Compaction batch accepted without a checkpoint")
                onCheckpoint(state)
                pending = pending.substring(end)
            }
            val level = session.finishLevel()
            level.checkpoint?.let { state = it }
            when (level.action) {
                "return" -> return@withTimeoutOrNull level.text.orEmpty()
                "noProgress" -> {
                    onCheckpoint(state)
                    throw AppTextException(R.string.compact_no_progress)
                }
                "nextLevel" -> onCheckpoint(state)
                else -> throw AppTextException(R.string.error_no_content)
            }
        }
        throw AppTextException(R.string.compact_no_progress)
    } finally {
        session.close()
    }
} ?: throw AppTextException(R.string.compact_deadline, deadlineMillis / 1000)
