package com.simplechat.app.ui.chat

import com.simplechat.app.net.ReplyBlock

/**
 * 编辑一条消息后走哪条落库路径。
 *
 * 入口已经拆成独立动作：
 * - 普通「编辑」永远 `IN_PLACE`：只改这一条，不新增版本、不发请求；
 * - 用户消息输入栏的发送键、AI 回复菜单的「修改并续写」才显式请求 `RESEND`。
 *
 * AI 回复的「修改并续写」是特意保留的续写：先在同一父节点下新建改过的 assistant 版本，
 * 再新建一条空 assistant 去请求。流式占位不在请求历史里，服务端看到的历史以改过的
 * assistant 结尾，于是接着它往下写。普通编辑绝不能落到这条路径。
 */
internal enum class EditSaveMode {
    IN_PLACE,
    RESEND,
}

internal fun editSaveMode(requestedResend: Boolean): EditSaveMode =
    if (requestedResend) EditSaveMode.RESEND else EditSaveMode.IN_PLACE

/** 沿用的旧思维链末尾标记。 */
internal const val InheritedThinkingSuffix = "（此思维沿用修改前回复）"

/** 在旧思考末尾标一次来源；已经标过就不重复追加。 */
internal fun markInheritedThinking(text: String): String {
    val body = text.trimEnd()
    return if (body.endsWith(InheritedThinkingSuffix)) body else body + InheritedThinkingSuffix
}

/**
 * 取一条原 AI 回复的思考过程，做成**只读沿用**的块。
 *
 * - 扩展通道优先用 `timeline` 里的 Thinking 块：文本、签名、起止时间复制过来，
 *   只把 [ReplyBlock.Thinking.inherited] 标为 true；在最后一个思考块末尾追加
 *   [InheritedThinkingSuffix]，这是给用户看的来源标记，不改旧回复本身。
 * - 没有 Thinking 块的旧数据 / OpenAI 通道退回 `reasoning` 字段，按它记的秒数补回
 *   起止时刻并追加同样的标记；没有秒数就留空，不编时间。
 *
 * 返回的块只用于展示与落库记录，**不会进入请求历史、也不会作为工具循环上下文**。
 */
internal fun inheritedThinkingFrom(reply: UiMessage?): List<ReplyBlock.Thinking> {
    if (reply == null || reply.role != MessageRole.ASSISTANT) return emptyList()
    val fromTimeline = reply.timeline
        .filterIsInstance<ReplyBlock.Thinking>()
        .filter { it.thinking.isNotBlank() }
    if (fromTimeline.isNotEmpty()) {
        val copies = fromTimeline.map { it.copy(inherited = true) }.toMutableList()
        val last = copies.lastIndex
        copies[last] = copies[last].copy(thinking = markInheritedThinking(copies[last].thinking))
        return copies
    }
    val raw = reply.reasoning?.takeIf { it.isNotBlank() } ?: return emptyList()
    val millis = reply.reasoningSeconds?.takeIf { it > 0 }?.times(1000)
    return listOf(
        ReplyBlock.Thinking(
            thinking = markInheritedThinking(raw),
            startedAt = millis?.let { 0L },
            endedAt = millis,
            inherited = true,
        ),
    )
}

/**
 * 编辑后是否沿用旧思维链，以及沿用哪一条。
 *
 * **只有 AI 回复自己的「修改并续写」**才取被编辑回复的思考（若用户改了思维过程，取编辑后的版本）；
 * 用户消息的「修改并发送」是一个新请求，随后的新 AI 回复必须从空思维链开始，不能拿被替换的旧回复来垫。
 * 把角色分流放在这里，聊天流只消费结果，不再需要猜测“用户消息后面那条 AI 是不是要沿用”。
 * （main 26879f8 同步）
 */
internal fun inheritedThinkingForEdit(target: UiMessage, editedReasoning: String?): List<ReplyBlock.Thinking> {
    if (target.role != MessageRole.ASSISTANT) return emptyList()
    val submittedReasoning = editedReasoning?.trim()?.ifEmpty { null }
    val reasoningChanged = editedReasoning != null &&
        editedReasoning.trim() != editableReasoningOf(target)?.trim().orEmpty()
    val editedReply = if (reasoningChanged) {
        target.copy(
            reasoning = submittedReasoning,
            timeline = rewriteTimelineReasoning(target.timeline, submittedReasoning),
        )
    } else {
        target
    }
    return inheritedThinkingFrom(editedReply)
}

/**
 * 编辑弹窗里「思维过程」输入框的初始文本。
 *
 * `reasoning` 是摘要字段（扩展通道里与思考块文本一致，沿用旧链时两段之间有来源标记）；
 * 老数据只有时间线思考块时退回把它们按序拼起来。两者都没有返回 null，表示这条没有思维链可编辑。
 */
internal fun editableReasoningOf(message: UiMessage): String? =
    message.reasoning?.takeIf { it.isNotBlank() }
        ?: message.timeline
            .filterIsInstance<ReplyBlock.Thinking>()
            .map { it.thinking }
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
            .takeIf { it.isNotBlank() }

/**
 * 「纯编辑」时把用户改过的思维链写回时间线。
 *
 * 一条回复可能有多段思考块。弹窗只暴露一个整体文本，所以保留第一段思考的位置与计时，
 * 把正文改成新文本，其余思考块合并进来后移除；搜索、读链接等非思考块原样保序。
 * 内容被用户改过就不再是模型原文，清掉旧 `signature`，避免继续把旧签名安在新文字上。
 * 用户把思维过程清空时，移除全部思考块。
 */
internal fun rewriteTimelineReasoning(timeline: List<ReplyBlock>, reasoning: String?): List<ReplyBlock> {
    if (timeline.none { it is ReplyBlock.Thinking }) return timeline
    val replacement = reasoning?.trim()?.takeIf { it.isNotEmpty() }
    val out = ArrayList<ReplyBlock>(timeline.size)
    var inserted = false
    for (block in timeline) {
        if (block is ReplyBlock.Thinking) {
            if (!inserted && replacement != null) {
                out += block.copy(thinking = replacement, signature = null)
                inserted = true
            }
            continue
        }
        out += block
    }
    return out
}

/**
 * 「保存」编辑后的 AI 回复时，把**内容块时间线**里的正文换成新文本。
 *
 * ### 为什么不能只改 `UiMessage.content`
 *
 * 两条通道读正文的地方根本不是同一个字段：
 *
 * | 通道 | 界面渲染 | 发请求 |
 * |---|---|---|
 * | OpenAI 兼容 | `message.content` | `MessageContent.text(content)` |
 * | Anthropic 兼容 | `timeline` 里的 `Text` 块 | `assistantContent(timeline)` |
 *
 * 只改 `content` 会得到"保存了却没变"或"界面变了、发出去还是旧的"。所以保存必须
 * 连时间线一起改写；如果用户同时编辑了思维过程，再由 [rewriteTimelineReasoning] 处理。
 * 旧正文块合并成一段放回第一块正文的位置；第一块之后的正文块合并进来后移除，
 * 其余块原样保序。若一条正文块都没有，新文本补在末尾。
 *
 * 纯函数，有单测（`MessageEditingTest`）。
 */
internal fun rewriteTimelineText(timeline: List<ReplyBlock>, text: String): List<ReplyBlock> {
    if (timeline.isEmpty()) return timeline
    val out = ArrayList<ReplyBlock>(timeline.size + 1)
    var inserted = false
    for (block in timeline) {
        if (block is ReplyBlock.Text) {
            // 第一块正文的位置放新文本，其余正文块丢掉（它们已被合并成这一段）
            if (!inserted) {
                out += ReplyBlock.Text(text)
                inserted = true
            }
            continue
        }
        out += block
    }
    if (!inserted) out += ReplyBlock.Text(text)
    return out
}
