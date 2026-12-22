package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import java.io.Writer

/** The current visible branch, in conversation order. An orphan answer is its own group. */
data class MessageShareGroup(val id: String, val messages: List<UiMessage>) {
    val available: Boolean get() = messages.none { it.streaming } &&
        messages.any { it.content.isNotBlank() || it.attachments.isNotEmpty() }
}

fun messageShareGroups(messages: List<UiMessage>): List<MessageShareGroup> {
    val groups = mutableListOf<MutableList<UiMessage>>()
    messages.forEach { message ->
        /*
         * 分组 = 一条提问 + 它后面**一条**回复；连续两条助手消息必须拆开。
         *
         * 助手消息只会在"提问还在"时紧跟提问；一旦中间的用户消息被删除/隐藏，
         * 剩下的两条助手回复在可见列表里就会挨在一起。以前按"直到下一条用户消息"
         * 归组，会把它们塞进同一组：分享时点一条，两条 AI 回复一起被勾选
         * （用户反馈的 bug）。现在规则改成：
         * - 用户消息永远开新组；
         * - 助手消息只有在上一组最后一条是**用户消息**时才并进去，否则它是孤儿，自己一组。
         */
        val appendToPrevious = groups.isNotEmpty() &&
            message.role != MessageRole.USER &&
            groups.last().last().role == MessageRole.USER
        if (!appendToPrevious) groups += mutableListOf<UiMessage>()
        groups.last() += message
    }
    return groups.map { MessageShareGroup(it.first().id, it.toList()) }
}

/**
 * 多选删除时，把选中的消息展开成**真正要删的 id 集合**。
 *
 * 规则的由来（实测 bug）：多选删除是**按单条消息**勾选的，只删用户消息会留下
 * 一条没有提问的 AI 回复 —— 它在时间线上还占着位置，而且之后发消息的"上一条"
 * 会变成它，角色交替直接错乱。所以：
 *
 * - 选中的是**用户消息** → 连同它这一轮的所有 AI 回复一起删（整组 `messageShareGroups`）；
 * - 选中的是 **AI 回复**（没选它的提问）→ 只删这条回复本身，
 *   用户可以只清掉一条不满意的回答，再用「重新生成」要一条新的；
 * - 同一组里两条都选了 → 自然去重。
 *
 * 纯函数，有单测（`MessageDeletionTest`）。
 */
internal fun deletionMessageIds(messages: List<UiMessage>, selectedIds: Set<String>): Set<String> {
    if (selectedIds.isEmpty()) return emptySet()
    val out = LinkedHashSet<String>()
    messageShareGroups(messages).forEach { group ->
        val selected = group.messages.filter { it.id in selectedIds }
        if (selected.isEmpty()) return@forEach
        // 只要选了提问，就按"整轮问答"删；否则只删被选中的那几条回复。
        val expanded = if (selected.any { it.role == MessageRole.USER }) group.messages else selected
        expanded.forEach { out += it.id }
    }
    return out
}

/**
 * Compose-facing facade over the Rust-owned chat share / multi-select delete
 * group selection (`chat_ui::share_selection::ShareSelectionState`, driven by
 * [ShareSelectionController]).
 *
 * Keeps the public API that ChatScreen, MessageList, MessageShareControls and
 * MessageShareTools already use. There is no Kotlin shadow state here: [active]
 * and [selectedIds] read the native snapshot published by the controller, so
 * reading them in composition subscribes to Rust state changes. [selected] is
 * the old pure filter (`available && id in selectedIds`, group order preserved)
 * — it derives a view and never owns state.
 *
 * [close] keeps its original meaning: leave selection mode by sending Rust's
 * `close` event, and remain reusable for the next long-press. Releasing the
 * native handle is [release], called from ChatScreen's `DisposableEffect`.
 */
class MessageShareSelection(restoreJson: String? = null) {
    private val controller = ShareSelectionController(restoreJson)

    val active: Boolean get() = controller.active
    val selectedIds: Set<String> get() = controller.selectedIds.toSet()

    fun begin(messageId: String, groups: List<MessageShareGroup>) {
        controller.begin(messageId, groups)
    }

    fun toggle(group: MessageShareGroup) {
        controller.toggle(group)
    }

    fun toggleAll(groups: List<MessageShareGroup>) {
        controller.toggleAll(groups)
    }

    fun reconcile(groups: List<MessageShareGroup>) {
        controller.reconcile(groups)
    }

    fun selected(groups: List<MessageShareGroup>): List<MessageShareGroup> {
        val selected = selectedIds
        return groups.filter { it.available && it.id in selected }
    }

    /** Leaves selection mode; the instance stays usable for a later [begin]. */
    fun close() {
        controller.exit()
    }

    /**
     * Releases the native handle. Idempotent; called when the chat page leaves
     * composition. The facade must not be used after this.
     */
    fun release() {
        controller.close()
    }
}

/** A fixed snapshot taken when an export action starts; streaming/branch changes cannot alter it. */
data class MessageShareDocument(
    val title: String,
    val groups: List<MessageShareGroup>,
    val excerptFooter: List<String> = emptyList(),
) {
    val messages: List<UiMessage> get() = groups.flatMap { it.messages }
}

internal enum class ShareImageMode { LONG, PAGES }

/** Long screenshots use a bounded memory budget and fall back to more pages at this height. */
internal fun shareImagePageHeight(mode: ShareImageMode, memoryClassMb: Int): Int =
    if (mode == ShareImageMode.PAGES) 2400
    else (memoryClassMb.toLong() * 1024 * 1024 / 8 / (1080 * 4)).toInt().coerceIn(2400, 12_000)

internal fun writeSharedMarkdown(document: MessageShareDocument, writer: Writer, me: String, assistant: String, image: String) {
    writer.append("# ").append(document.title.replace('\n', ' ').replace('\r', ' ')).append("\n\n")
    document.groups.forEachIndexed { index, group ->
        if (index > 0) writer.append("---\n\n")
        group.messages.forEach { message ->
            writer.append("## ").append(if (message.role == MessageRole.USER) me else assistant).append("\n\n")
            writer.append(message.content).append("\n\n")
            message.attachments.forEach { attachment ->
                val name = attachment.name.replace('\n', ' ').replace('\r', ' ')
                if (attachment.isImage) writer.append("> ").append(image).append(": ").append(name).append("\n\n")
                else {
                    val fence = "`".repeat(maxOf(3, Regex("`+").findAll(attachment.data).maxOfOrNull { it.value.length + 1 } ?: 3))
                    writer.append("### ").append(name).append("\n\n").append(fence).append("text\n")
                        .append(attachment.data).append('\n').append(fence).append("\n\n")
                }
            }
        }
    }
}

internal fun sharedPlainText(document: MessageShareDocument, me: String, assistant: String, image: String): String = buildString {
    appendLine(document.title)
    document.messages.forEach { message ->
        appendLine().appendLine(if (message.role == MessageRole.USER) me else assistant)
        appendLine(message.content)
        message.attachments.forEach { attachment ->
            appendLine(if (attachment.kind == Attachment.Kind.IMAGE) "$image: ${attachment.name}" else "${attachment.name}\n${attachment.data}")
        }
    }
}
