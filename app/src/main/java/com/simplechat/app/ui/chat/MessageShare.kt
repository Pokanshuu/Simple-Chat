package com.simplechat.app.ui.chat

import java.io.Writer

/**
 * The current visible branch, in conversation order. An orphan answer is its own group.
 *
 * [available] is derived by the Rust chat-presentation plan
 * (`chatShareGroupsResponse` in `p13_content::chat_presentation`) and carried
 * through on groups returned by [messageShareGroups]: the old computed rule,
 * evaluated over the group's own messages only — no streaming member and at
 * least one member with non-blank content or an attachment. The flag is stored
 * from the plan's response instead of being recalculated on every read; it is
 * never double-computed for a group returned by [messageShareGroups].
 *
 * The default only exists so ad-hoc one-message groups constructed directly
 * (excerpt quotes in ChatScreen, and tests) keep their exact pre-migration
 * availability. Per-message delete groups go through the batched
 * [messageDeletionGroups]. It asks Rust for the same predicate
 * ([chatPresentationGroupAvailable]) rather than re-implementing it in Kotlin.
 * It is not used for groups derived from the chat branch and is not a second
 * derivation path for them.
 */
data class MessageShareGroup(
    val id: String,
    val messages: List<UiMessage>,
    val available: Boolean = chatPresentationGroupAvailable(messages),
)

/**
 * 分享 / 多选删除的分组：一条提问 + 紧跟在它后面**一条**回复；连续两条助手消息必须拆开。
 *
 * 助手消息只会在"提问还在"时紧跟提问；一旦中间的用户消息被删除/隐藏，
 * 剩下的两条助手回复在可见列表里就会挨在一起。以前按"直到下一条用户消息"
 * 归组，会把它们塞进同一组：分享时点一条，两条 AI 回复一起被勾选
 * （用户反馈的 bug）。所以规则是：
 * - 用户消息永远开新组；
 * - 助手消息只有在上一组最后一条是**用户消息**时才并进去，否则它是孤儿，自己一组；
 * - 组 id = 组首条消息 id；`available` 只看本组（有流式成员 → 不可选；全空白且无附件 → 不可选）。
 *
 * 纯派生由 Rust `p13_content::chat_presentation` 的 `message_share_groups` 计算
 * （UniFFI `chatShareGroupsResponse`；Kotlin 只编码请求、严格解码响应并映射回
 * `UiMessage`），这里保留原公开签名。
 */
fun messageShareGroups(messages: List<UiMessage>): List<MessageShareGroup> =
    chatPresentationShareGroups(messages)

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
 * 纯函数由 Rust `p13_content::chat_presentation` 的 `deletion_message_ids` 计算
 * （与 `message_share_groups` 共用同一分组规则；UniFFI
 * `chatDeletionMessageIdsResponse`），这里保留原签名。单测见 `MessageDeletionTest`。
 */
internal fun deletionMessageIds(messages: List<UiMessage>, selectedIds: Set<String>): Set<String> =
    chatPresentationDeletionMessageIds(messages, selectedIds)

/**
 * 多选删除模式的勾选分组：**每条可见消息一个组**（`id` = 该消息 id），`available`
 * 由 Rust `p13_content::chat_presentation` 的同一条可用性规则给出（非流式且有正文或
 * 附件）。选中用户消息后由 [deletionMessageIds] 再展开成整轮；这里只决定哪些消息
 * 可选。
 *
 * 由一次批量计划（`chatSingleMessageGroupsResponse`）生成，代替对每条消息构造
 * `MessageShareGroup(it.id, listOf(it))` 而逐条询问可用性；展示时仍映射回原
 * `UiMessage` 实例（重复 id 按位置各归各）。
 */
internal fun messageDeletionGroups(messages: List<UiMessage>): List<MessageShareGroup> =
    chatPresentationSingleMessageGroups(messages)

/**
 * Compose-facing facade over the pure-Kotlin chat share / multi-select delete
 * group selection state ([ShareSelectionController] + [ShareSelectionMachine],
 * formerly Rust `chat_ui::share_selection`).
 *
 * Keeps the public API that ChatScreen, MessageList, MessageShareControls and
 * MessageShareTools already use. There is no separate shadow state here:
 * [active] and [selectedIds] read the snapshot published by the controller, so
 * reading them in composition subscribes to state changes. [selected] is the
 * old pure filter (`available && id in selectedIds`, group order preserved) —
 * it derives a view and never owns state. `available` is still derived from
 * the message data by [messageShareGroups] and passed in on the groups.
 *
 * [close] keeps its original meaning: leave selection mode (the machine's
 * `close` event), and remain reusable for the next long-press. Releasing the
 * controller is [release], called from ChatScreen's `DisposableEffect`.
 *
 * `active` stays an independent flag (R semantics, not derived from
 * `selectedIds`): an active-but-empty session is valid so the delete bar can
 * stay visible with a count of 0 after `toggleAll` clears everything.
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
     * Resets the controller. Idempotent; called when the chat page leaves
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

/**
 * Writes the complete Markdown export through the generated UniFFI function
 * `com.simplechat.core.shareMarkdown` (`chat_core::share_export::shared_markdown`).
 *
 * The signature and the output are the old Kotlin writer's: the title and
 * attachment names replace `\n` / `\r` with spaces, groups are separated by
 * `---`, every message gets `## <role label>` + verbatim content, images become
 * `> <image label>: <name>` and file bodies are wrapped in a `text` fence that
 * is `max(3, longest backtick run + 1)` long with the old newline layout
 * exactly. Rust returns the whole document; this function only appends it to
 * [writer] (`Writer.append` has the same `write(csq)` effect as the old
 * per-piece appends). The file name and the `File` are still decided in
 * `MessageShareFiles.exportSharedMarkdown`, which owns the I/O.
 *
 * Throws [IllegalStateException] when the call fails or Rust returns `null`;
 * there is no Kotlin fallback (see `ShareExport.kt`).
 */
internal fun writeSharedMarkdown(document: MessageShareDocument, writer: Writer, me: String, assistant: String, image: String) {
    writer.append(shareExportMarkdown(document, me, assistant, image))
}

/**
 * The plain-text export through the generated UniFFI function
 * `com.simplechat.core.sharePlainText` (`chat_core::share_export::shared_plain_text`).
 *
 * The signature and the output are the old `buildString`'s: title + newline,
 * then for every message (flattened across groups in order) a blank line, the
 * role label, the verbatim content and one line per attachment — images as
 * `"<image>: <name>"`, files as `"<name>\n<data>"` — with every line ending in
 * `\n` and nothing trimmed or escaped.
 *
 * Throws [IllegalStateException] when the call fails or Rust returns `null`;
 * there is no Kotlin fallback (see `ShareExport.kt`).
 */
internal fun sharedPlainText(document: MessageShareDocument, me: String, assistant: String, image: String): String =
    shareExportPlainText(document, me, assistant, image)
