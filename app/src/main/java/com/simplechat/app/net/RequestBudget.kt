package com.simplechat.app.net

import com.simplechat.app.R
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.net.anthropic.AnthropicRequest
import com.simplechat.core.requestBudgetContentTokens
import com.simplechat.core.requestBudgetEstimate
import com.simplechat.core.requestBudgetEstimateAnthropic
import com.simplechat.core.requestBudgetVerdict
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Estimates the actual outgoing payload, including system prompts, attachments and continuation.
 *
 * ### 职责边界（P1-2，见 docs/ERROR-POLICY.md）
 *
 * 估算与预算规则全部在 **Rust `chat-core::request_budget`**（经 `net_policy` FFI）：
 * - 每条消息 `+8`、`content` 的递归口径（原始文本按 `TokenEstimate.of` 取整；
 *   数组求和；`image`/`image_url` 对象固定 `1024`；其它对象累加除 `type`/
 *   `signature` 外的值）、`toolCalls` 逐项计费、`reasoningContent` 计费；
 * - Anthropic：`TokenEstimate.of(system) + Σ(8 + content)`；
 * - 预算校验：无窗口（或窗口 <= 0）直接放行；输出额度 =
 *   `maxTokens`（> 0 时）否则 `min(4096, contextWindow / 8, maxOutputTokens ?: Int.MAX_VALUE)`；
 *   `input + output > contextWindow` 拒绝。
 *
 * 本文件只做输入收集（把宿主 DTO 整理成 Rust 的 wire JSON）、FFI 薄适配，以及
 * 把 verdict 映射成 `AppTextException(error_context_budget, input, output, window)`；
 * 资源文案/异常类型留平台，没有 Kotlin 回退实现。
 *
 * 预算检查仍在打开连接前执行：`SseClient.stream` / `streamResponses` 与
 * `AnthropicApi.streamMessage` 都先调用 [validateRequestBudget]（超限即抛
 * `AppTextException`，不发请求）。
 */
internal fun estimatedInputTokens(request: ChatRequestDto): Long = estimatedInputTokens(request.messages)

internal fun estimatedInputTokens(messages: List<OutMessageDto>): Long {
    // Keep only the fields the budget needs; content stays a JSON element so
    // Rust sees the same primitive/array/object shape as the old Kotlin walk.
    val payload = buildJsonObject {
        put("messages", buildJsonArray {
            messages.forEach { message ->
                add(buildJsonObject {
                    put("content", message.content)
                    message.toolCalls?.let { put("toolCalls", JsonArray(it)) }
                    message.reasoningContent?.let { put("reasoningContent", it) }
                })
            }
        })
    }
    return requestBudgetEstimate(payload.toString()) ?: error("requestBudgetEstimate returned null")
}

internal fun estimatedInputTokens(request: AnthropicRequest): Long {
    val payload = buildJsonObject {
        put("system", request.system)
        put("messages", buildJsonArray {
            request.messages.forEach { message ->
                add(buildJsonObject { put("content", message.content) })
            }
        })
    }
    return requestBudgetEstimateAnthropic(payload.toString())
        ?: error("requestBudgetEstimateAnthropic returned null")
}

/**
 * Content tokens for one JSON element: primitive text weights, array sums,
 * `image`/`image_url` → 1024, other objects → every value except `type` /
 * `signature`. The walk lives in Rust `request_budget::content_tokens`.
 */
internal fun contentTokens(content: JsonElement): Long =
    requestBudgetContentTokens(content.toString())
        ?: error("requestBudgetContentTokens returned null")

/**
 * Throws [AppTextException] for `error_context_budget` with the same args as
 * before (`inputTokens`, computed `outputTokens`, `contextWindow`) when the
 * Rust verdict rejects the request. A missing/zero/non-positive window skips
 * the check.
 */
internal fun validateRequestBudget(inputTokens: Long, maxTokens: Int?, contextWindow: Int?, maxOutputTokens: Int? = null) {
    val verdict = apiProfileJson.decodeFromString(
        BudgetVerdict.serializer(),
        requestBudgetVerdict(inputTokens, maxTokens, contextWindow, maxOutputTokens),
    )
    if (verdict.allowed) return
    throw AppTextException(
        R.string.error_context_budget,
        inputTokens.toString(),
        checkNotNull(verdict.outputTokens).toString(),
        checkNotNull(verdict.contextWindow).toString(),
    )
}

/** `requestBudgetVerdict` wire reply: `{allowed, inputTokens, outputTokens?, contextWindow?}`. */
@Serializable
private data class BudgetVerdict(
    val allowed: Boolean,
    val inputTokens: Long = 0,
    val outputTokens: Int? = null,
    val contextWindow: Int? = null,
)
