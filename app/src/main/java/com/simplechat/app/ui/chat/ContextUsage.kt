package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import com.simplechat.core.anthropicContentPlan
import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.net.ReplyBlocks
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * 上下文进度条的语义分段。
 *
 * 前六项是实际占用；后三项是展示用的预留 / 可用空间。
 * [ContextStats.usedTokens] 永远只累加实际占用项，因此预留段不会污染圆环或使用率。
 */
enum class ContextSegmentKind {
    SYSTEM_PROMPT,
    PRESETS,
    COMPACTED_HISTORY,
    MESSAGES,
    ATTACHMENTS,
    TOOL_DECLARATIONS,
    TOOL_HISTORY,
    MEMORY,
    MEMORY_RESERVE,
    AUTO_COMPACT_RESERVE,
    FREE_SPACE,
}

data class ContextSegment(
    val kind: ContextSegmentKind,
    val tokens: Int,
) {
    val isUsed: Boolean
        get() = kind in UsedContextSegmentKinds
}

internal val UsedContextSegmentKinds = setOf(
    ContextSegmentKind.SYSTEM_PROMPT,
    ContextSegmentKind.PRESETS,
    ContextSegmentKind.COMPACTED_HISTORY,
    ContextSegmentKind.MESSAGES,
    ContextSegmentKind.ATTACHMENTS,
    ContextSegmentKind.TOOL_DECLARATIONS,
    ContextSegmentKind.TOOL_HISTORY,
    ContextSegmentKind.MEMORY,
)

/**
 * Where a used-context bucket shows up in the breakdown.
 *
 * Mirrors the reference panel's split: configuration that is the same (or nearly
 * the same) on every request, versus content accumulated by this conversation.
 * Reserves and free space belong to neither group.
 */
enum class ContextSegmentGroup {
    CONFIG,
    SESSION,
}

internal fun ContextSegmentKind.contextGroup(): ContextSegmentGroup? = when (this) {
    ContextSegmentKind.SYSTEM_PROMPT,
    ContextSegmentKind.PRESETS,
    ContextSegmentKind.TOOL_DECLARATIONS -> ContextSegmentGroup.CONFIG
    ContextSegmentKind.COMPACTED_HISTORY,
    ContextSegmentKind.MESSAGES,
    ContextSegmentKind.ATTACHMENTS,
    ContextSegmentKind.TOOL_HISTORY,
    ContextSegmentKind.MEMORY -> ContextSegmentGroup.SESSION
    ContextSegmentKind.MEMORY_RESERVE,
    ContextSegmentKind.AUTO_COMPACT_RESERVE,
    ContextSegmentKind.FREE_SPACE -> null
}

/** 上下文进入警告 / 危险态的已用比例。警告提前到 60%，给自动压缩留出反应时间。 */
const val ContextWarningRatio = 0.6f
const val ContextDangerRatio = 0.9f

/** 按实际请求顺序组装已占用类别；零值类别不占图例和进度条。 */
internal fun usedContextSegments(
    systemPromptTokens: Int,
    compactedTokens: Int,
    messageTokens: Int,
    attachmentTokens: Int,
    toolDeclarationTokens: Int = 0,
    toolHistoryTokens: Int = 0,
    presetTokens: Int = 0,
    memoryTokens: Int = 0,
    runtimeTokens: Int = 0,
): List<ContextSegment> = listOf(
    // 系统 = 自定义/内置系统提示、禁英文思考、模型切换/生图头注、时间与元数据等
    // 逐轮动态上下文。启用预设单独成类，请求构造与统计共用同一份拆分规则。
    ContextSegmentKind.SYSTEM_PROMPT to (systemPromptTokens + runtimeTokens),
    ContextSegmentKind.PRESETS to presetTokens,
    ContextSegmentKind.COMPACTED_HISTORY to compactedTokens,
    ContextSegmentKind.MESSAGES to messageTokens,
    ContextSegmentKind.ATTACHMENTS to attachmentTokens,
    // 工具声明/说明每轮随请求发送；工具调用结果只有会回传的部分（带签名的
    // read-link 历史与本轮临时工具循环）才占用下一轮上下文。
    ContextSegmentKind.TOOL_DECLARATIONS to toolDeclarationTokens,
    ContextSegmentKind.TOOL_HISTORY to toolHistoryTokens,
    ContextSegmentKind.MEMORY to memoryTokens,
).mapNotNull { (kind, tokens) ->
    ContextSegment(kind, tokens).takeIf { tokens > 0 }
}

/**
 * 只估算真正会作为历史回传的工具块。
 *
 * 服务端搜索过程与搜索结果不会回传，只有带签名的 `read_link` 调用 / 结果会进入下一轮
 * 请求（见 `AnthropicRequestBuilder.assistantContent`）。把不可回传的块算进去会让用户
 * 看到一个无论怎么压缩都降不下来的“工具调用”分段。
 */
internal fun outgoingToolHistoryTokens(
    messages: List<UiMessage>,
    allowedModel: String?,
): Int {
    val relevant = messages.filter { it.role == MessageRole.ASSISTANT && it.timeline.isNotEmpty() }
    if (relevant.isEmpty()) return 0
    val request = buildJsonObject {
        put("op", "outgoingToolHistoryTokens")
        allowedModel?.let { put("allowedModel", it) }
        put(
            "history",
            JsonArray(relevant.map { message ->
                buildJsonObject {
                    message.model?.let { put("model", it) }
                    put("timelineJson", ReplyBlocks.encode(message.timeline) ?: "[]")
                }
            }),
        )
    }
    val raw = anthropicContentPlan(request.toString())
        ?: error("Native anthropic content returned null")
    return apiProfileJson.parseToJsonElement(raw).jsonObject.getValue("tokens").jsonPrimitive.int
}

/** Attachments retained on this device. Remote-only file references are context, not local content. */
internal fun locallyStoredAttachmentTokens(messages: List<UiMessage>): Int =
    attachmentTokenSummary(
        messages.flatMap { message ->
            message.attachments.filter { attachment ->
                attachment.isAvailableLocally
            }
        },
    ).tokens

private val Attachment.isAvailableLocally: Boolean
    get() = fileId.isNullOrBlank() || data.isNotBlank()

internal fun autoCompactThresholdTokens(windowTokens: Int, reserveTokens: Int): Int =
    (windowTokens - reserveTokens).coerceAtLeast(0)

internal fun autoCompactRemainingTokens(usedTokens: Int, thresholdTokens: Int): Int =
    (thresholdTokens - usedTokens).coerceAtLeast(0)
