package com.simplechat.app.ui.chat

import com.simplechat.app.net.ReplyBlock
import com.simplechat.core.messageEditableReasoning
import com.simplechat.core.messageInheritedThinking
import com.simplechat.core.messageInheritedThinkingForEdit
import com.simplechat.core.messageMarkInheritedThinking
import com.simplechat.core.messageRewriteTimelineReasoning
import com.simplechat.core.messageRewriteTimelineText
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 编辑一条消息后走哪条落库路径（入口分流，保留 Kotlin 枚举）。
 */
internal enum class EditSaveMode {
    IN_PLACE,
    RESEND,
}

internal fun editSaveMode(requestedResend: Boolean): EditSaveMode =
    if (requestedResend) EditSaveMode.RESEND else EditSaveMode.IN_PLACE

/** 沿用的旧思维链末尾标记（Rust `message_editing` 使用同一字面量）。 */
internal const val InheritedThinkingSuffix = "（此思维沿用修改前回复）"

/**
 * 消息编辑 / 沿用旧思维链业务已迁入 Rust `chat_runtime::message_editing`，
 * 经 UniFFI 暴露为 `com.simplechat.core.*`。
 * Kotlin 只负责 `ReplyBlock` sealed 时间线 ↔ wire JSON 的编解码与 UiMessage
 * 字段映射；规则（后缀、历史思考复制、旧 reasoning 回落、编辑后沿用、
 * 时间线正文/思考重写）全部由 Rust 决定。单测见 `MessageEditingTest`。
 */
private val EditJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

private fun encodeTimeline(blocks: List<ReplyBlock>): String = EditJson.encodeToString(blocks)

private fun decodeTimeline(raw: String): List<ReplyBlock> = EditJson.decodeFromString(raw)

/** 在旧思考末尾标一次来源；已经标过就不重复追加。 */
internal fun markInheritedThinking(text: String): String =
    messageMarkInheritedThinking(text)

/** 取一条原 AI 回复的思考过程，做成只读沿用块（规则在 Rust）。 */
internal fun inheritedThinkingFrom(reply: UiMessage?): List<ReplyBlock.Thinking> {
    if (reply == null || reply.role != MessageRole.ASSISTANT) return emptyList()
    val raw = messageInheritedThinking(
        assistant = true,
        timelineJson = encodeTimeline(reply.timeline),
        reasoning = reply.reasoning.orEmpty(),
        reasoningSeconds = reply.reasoningSeconds ?: -1L,
    ) ?: error("messageInheritedThinking returned null")
    return decodeTimeline(raw).filterIsInstance<ReplyBlock.Thinking>()
}

/**
 * 编辑后是否沿用旧思维链：只有 AI 回复自己的「修改并续写」才沿用；
 * 用户消息的「修改并发送」从空思维链开始。
 */
internal fun inheritedThinkingForEdit(target: UiMessage, editedReasoning: String?): List<ReplyBlock.Thinking> {
    if (target.role != MessageRole.ASSISTANT) return emptyList()
    val raw = messageInheritedThinkingForEdit(
        assistant = true,
        timelineJson = encodeTimeline(target.timeline),
        reasoning = target.reasoning.orEmpty(),
        reasoningSeconds = target.reasoningSeconds ?: -1L,
        hasEditedReasoning = editedReasoning != null,
        editedReasoning = editedReasoning.orEmpty(),
    ) ?: error("messageInheritedThinkingForEdit returned null")
    return decodeTimeline(raw).filterIsInstance<ReplyBlock.Thinking>()
}

/** 编辑弹窗里「思维过程」输入框的初始文本（规则在 Rust）。 */
internal fun editableReasoningOf(message: UiMessage): String? {
    return messageEditableReasoning(
        reasoning = message.reasoning.orEmpty(),
        timelineJson = encodeTimeline(message.timeline),
    )
}

/** 「纯编辑」时把用户改过的思维链写回时间线（规则在 Rust）。 */
internal fun rewriteTimelineReasoning(timeline: List<ReplyBlock>, reasoning: String?): List<ReplyBlock> {
    if (timeline.none { it is ReplyBlock.Thinking }) return timeline
    val raw = messageRewriteTimelineReasoning(
        timelineJson = encodeTimeline(timeline),
        reasoning = reasoning.orEmpty(),
    ) ?: error("messageRewriteTimelineReasoning returned null")
    return decodeTimeline(raw)
}

/** 「保存」编辑后的 AI 回复时，把内容块时间线里的正文换成新文本（规则在 Rust）。 */
internal fun rewriteTimelineText(timeline: List<ReplyBlock>, text: String): List<ReplyBlock> {
    if (timeline.isEmpty()) return timeline
    val raw = messageRewriteTimelineText(
        timelineJson = encodeTimeline(timeline),
        text = text,
    ) ?: error("messageRewriteTimelineText returned null")
    return decodeTimeline(raw)
}
