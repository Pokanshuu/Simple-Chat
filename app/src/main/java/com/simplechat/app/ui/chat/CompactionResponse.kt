package com.simplechat.app.ui.chat

import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.StreamEvent
import com.simplechat.core.netCompactionFailurePlan
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.serialization.Serializable

internal enum class CompactionFailureKind { INPUT_LIMIT, TRANSIENT, TIMEOUT, TRUNCATED, EMPTY, PERMANENT }

internal class CompactionRequestFailure(
    val kind: CompactionFailureKind,
    val event: StreamEvent.Error? = null,
    val inputLimit: Int? = null,
) : Exception(kind.name)

/** Reply of `netCompactionFailurePlan`: `{kind, inputLimit?}` (`inputLimit` only for `INPUT_LIMIT`). */
@Serializable
private data class CompactionFailurePlan(
    val kind: String,
    val inputLimit: Int? = null,
)

/**
 * A rejection can describe a per-request limit; it must never rewrite model capabilities.
 *
 * 失败分类与输入上限提取在 Rust `chat_core::error_rules::compaction_failure`
 * （FFI `netCompactionFailurePlan`，复用共享的 HTTP 状态类别与服务商提示表）：
 * 401/402/403/404 及鉴权/额度/模型缺失/无通道提示 → PERMANENT；上下文超限/请求过大
 * 提示或 413 → INPUT_LIMIT；`retryable`、429、5xx、限流提示或 `overloaded` 文案 →
 * TRANSIENT；其余 PERMANENT。仅 INPUT_LIMIT 时从原文按旧正则提取首个正的上限。
 *
 * 这里只把计划映射回 [CompactionRequestFailure]（保留 `event` 供文案/日志与批量重试
 * 编排使用）；没有 Kotlin 分类表或上限正则副本。
 */
internal fun compactionFailure(event: StreamEvent.Error): CompactionRequestFailure {
    val raw = event.rawMessage ?: event.message
    val plan = apiProfileJson.decodeFromString(
        CompactionFailurePlan.serializer(),
        netCompactionFailurePlan(event.code, raw, event.retryable),
    )
    val kind = when (plan.kind) {
        "INPUT_LIMIT" -> CompactionFailureKind.INPUT_LIMIT
        "TRANSIENT" -> CompactionFailureKind.TRANSIENT
        "PERMANENT" -> CompactionFailureKind.PERMANENT
        else -> error("Unknown compaction failure kind: ${plan.kind}")
    }
    return CompactionRequestFailure(kind, event, plan.inputLimit)
}

/**
 * Accept only complete text. Partial output from failed attempts is never reusable.
 *
 * 这是宿主的流式收集编排：消费 `Flow<StreamEvent>`、缓冲文本、映射结束原因到
 * TRUNCATED / TRANSIENT / PERMANENT / EMPTY、执行 `maxChars` 缓冲上限、`trim` 与
 * 日志回调。错误事件（`StreamEvent.Error`）的分类走 [compactionFailure]（Rust）。
 */
internal suspend fun collectCompactionSummary(
    stream: Flow<StreamEvent>,
    maxChars: Int = 64_000,
    onFinish: (reason: String, textChars: Int, thinkingChars: Int) -> Unit = { _, _, _ -> },
): String {
    val text = StringBuilder()
    var completed = false
    var thinkingChars = 0
    // A finish reason is sufficient for summaries; usage trailers are irrelevant.
    // Returning early also cancels the upstream SSE read if the peer keeps it open.
    stream.takeWhile { event ->
        thinkingChars += when (event) {
            is StreamEvent.Reasoning -> event.text.length
            is StreamEvent.ThinkingDelta -> event.text.length
            else -> 0
        }
        val piece = when (event) {
            is StreamEvent.Content -> event.text
            is StreamEvent.TextDelta -> event.text
            is StreamEvent.BlockStart -> (event.block as? ReplyBlock.Text)?.text
            else -> null
        }
        if (piece != null) {
            if (piece.length > maxChars - text.length) {
                onFinish("client_character_limit", text.length, thinkingChars)
                throw CompactionRequestFailure(CompactionFailureKind.TRUNCATED)
            }
            text.append(piece)
        }
        when (event) {
            is StreamEvent.Error -> throw compactionFailure(event)
            is StreamEvent.Stopped -> {
                val reason = event.reason
                if (reason != null) onFinish(if (reason in setOf("length", "max_tokens", "stop", "end_turn", "stop_sequence")) reason else "other", text.length, thinkingChars)
                when (reason) {
                    "length", "max_tokens" -> throw CompactionRequestFailure(CompactionFailureKind.TRUNCATED)
                    "stop", "end_turn", "stop_sequence" -> completed = true
                    null -> Unit
                    else -> throw CompactionRequestFailure(CompactionFailureKind.PERMANENT)
                }
            }
            StreamEvent.Done -> {
                onFinish("done", text.length, thinkingChars)
                completed = true
            }
            else -> Unit
        }
        !completed
    }.collect {}
    if (!completed) throw CompactionRequestFailure(CompactionFailureKind.TRANSIENT)
    return text.toString().trim().ifEmpty { throw CompactionRequestFailure(CompactionFailureKind.EMPTY) }
}
