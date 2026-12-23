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

internal fun messageBranchKey(message: UiMessage): String = "branch-footer:${message.parentId}"

/**
 * 当前消息列表要渲染的行：每条消息一个主行，`variantCount > 1` 且不在选择/流式
 * 状态时再跟一个分支 footer 行；`deletedNavigation` 消息不渲染主行，只在有
 * footer 时渲染那一个 footer 行。
 *
 * 规则由 Rust `chat_ui::chat_presentation::message_list_entries` 计算，经无状态 JNI
 * `NativeCore.chatMessageListEntries` 返回；Kotlin 按响应里的 `messageIndex` 把
 * 每行映射回 `messages[index]`（不按 id，重复 id 也不会挂错消息），并校验
 * `messageId` 与 key 规则（主行 `id`，footer [messageBranchKey]）。`key` /
 * `footer` / `separateActions` / `lastOnPath` 全部取自 Rust 结果，见
 * `ChatPresentation.kt`。
 */
internal fun messageListEntries(messages: List<UiMessage>, selecting: Boolean): List<MessageListEntry> =
    chatMessageListEntries(messages, selecting)
