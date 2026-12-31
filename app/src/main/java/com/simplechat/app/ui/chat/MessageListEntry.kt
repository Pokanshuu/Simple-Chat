package com.simplechat.app.ui.chat

/** Each row owns its message so an older lazy item provider stays safe after a path change. */
data class MessageListEntry(
    val key: String,
    val message: UiMessage,
    val messageIndex: Int,
    val lastOnPath: Boolean,
    val footer: Boolean = false,
    val separateActions: Boolean = false,
)

/**
 * Key of a message's branch-footer row: `branch-footer:<parentId>` verbatim.
 *
 * The Rust list plan emits this key on every footer row; Kotlin keeps the
 * helper for UI scroll anchors and for mapping validation (the response key
 * must equal this rule), mirroring the wire contract locked by the Rust tests.
 */
internal fun messageBranchKey(message: UiMessage): String = "branch-footer:${message.parentId}"

/**
 * 当前消息列表要渲染的行：每条消息一个主行，`variantCount > 1` 且不在选择/流式
 * 状态时再跟一个分支 footer 行；`deletedNavigation` 消息不渲染主行，只在有
 * footer 时渲染那一个 footer 行。
 *
 * 规则由 Rust `p13_content::chat_presentation` 的 `message_list_entries` 计算
 * （UniFFI `chatMessageListEntriesResponse`）；Kotlin 只编码请求、严格解码响应，
 * 按响应里的 `messageIndex` 把每行映射回 `messages[index]`（不按 id，重复 id 也
 * 不会挂错消息），并校验 `messageId` 与 key 规则（主行 `id`，footer
 * [messageBranchKey]）。`key` / `footer` / `separateActions` / `lastOnPath`
 * 全部取自计划结果，见 `ChatPresentation.kt`。
 */
internal fun messageListEntries(messages: List<UiMessage>, selecting: Boolean): List<MessageListEntry> =
    chatPresentationListEntries(messages, selecting)
