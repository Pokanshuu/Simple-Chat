package com.simplechat.app.ui.chat

import com.simplechat.app.R
import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.Res
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 消息索引（§34）的一条。
 *
 * [index] 是这条在 `vm.messages`（当前分支路径）里的下标。高亮用它，跳转用稳定 id 定位渲染行，
 * 因为版本选择器也可能单独占一行。
 */
data class MessageIndexEntry(
    val id: String,
    val index: Int,
    val preview: String,
    val favorited: Boolean = false,
)

/**
 * 预览占位的四句话。
 *
 * **做成 lambda 是为了让下面的纯函数不碰 Android Resources**：默认实现只在
 * 真被调用时才走 [Res]（随界面语言），单测则把中文直接塞进来 —— 两边都不牺牲。
 */
class MessageIndexLabels(
    val empty: () -> String = { Res.get(R.string.msg_index_empty) },
    val attachments: (Int) -> String = { count -> Res.get(R.string.msg_index_attachments, count) },
    val image: () -> String = { Res.get(R.string.msg_index_image) },
    val file: (String) -> String = { name -> Res.get(R.string.msg_index_file, name) },
)

/** Capture on the caller's UI thread before the index traverses messages in the background. */
internal suspend fun buildMessageIndexSnapshot(
    messages: List<UiMessage>,
    labels: MessageIndexLabels = MessageIndexLabels(),
    favoriteIds: Set<String> = emptySet(),
): List<MessageIndexEntry> {
    val snapshot = messages.toList()
    return withContext(Dispatchers.Default) { buildMessageIndexEntries(snapshot, labels, favoriteIds) }
}

/**
 * 建索引：**只列用户消息**（§34.3）。
 *
 * 用户说的话是"章节标记"，AI 回复是"展开"；长会话里想找的是"我当初是怎么说的"。
 * 顺带把预览文本**在这里算完** —— 索引是快照，别在组合里现算（每次重组跑一遍
 * `take(N)` 是白烧）。
 */
internal fun buildMessageIndexEntries(
    messages: List<UiMessage>,
    labels: MessageIndexLabels = MessageIndexLabels(),
    favoriteIds: Set<String> = emptySet(),
): List<MessageIndexEntry> {
    if (NativeCore.enabled) {
        // One metadata byte per row. Only visible headings need preview strings.
        val flags = ByteArray(messages.size) { i ->
            val row = messages[i]
            var bits = if (row.role == MessageRole.USER) 1 else 0
            if (row.deletedNavigation) bits = bits or 2
            if (row.id in favoriteIds) bits = bits or 4
            bits.toByte()
        }
        return NativeCore.indexSections(flags).map { encoded ->
            val index = if (encoded < 0) encoded.inv() else encoded
            val row = messages[index]
            MessageIndexEntry(row.id, index, messageIndexPreview(row, labels), favorited = encoded < 0)
        }
    }
    val favoritedUsers = favoritedUserMessageIds(messages, favoriteIds)
    return messages.mapIndexedNotNull { index, message ->
        if (message.role != MessageRole.USER || message.deletedNavigation) return@mapIndexedNotNull null
        MessageIndexEntry(
            id = message.id,
            index = index,
            preview = messageIndexPreview(message, labels),
            favorited = message.id in favoritedUsers,
        )
    }
}

/**
 * 大纲只列用户消息；一条 AI 回复被收藏时，把角标挂回它所属的用户提问。
 *
 * “所属”按当前分支上的最近一条用户消息计算，直到下一条用户消息为止。这样
 * 收藏第二版回复、或中间夹着工具/思考块时，大纲仍落在正确的章节上。
 */
internal fun favoritedUserMessageIds(
    messages: List<UiMessage>,
    favoriteIds: Set<String>,
): Set<String> {
    if (favoriteIds.isEmpty()) return emptySet()
    val out = LinkedHashSet<String>()
    var currentUserId: String? = null
    for (message in messages) {
        if (message.deletedNavigation) {
            if (message.role == MessageRole.USER) currentUserId = null
            continue
        }
        when (message.role) {
            MessageRole.USER -> {
                currentUserId = message.id
                if (message.id in favoriteIds) out += message.id
            }
            MessageRole.ASSISTANT -> {
                val userId = currentUserId
                if (userId != null && message.id in favoriteIds) out += userId
            }
        }
    }
    return out
}

/**
 * 索引行的预览文本（§34.3）。**只管内容，不管截断** —— 一行收尾交给 UI 的
 * `maxLines = 1` + 省略号。
 *
 * 有正文一律优先正文；纯附件、没有正文的用户消息按附件占位 —— 这种消息
 * `content` 是空的，不能在索引里留一行空白（占位文案见 [MessageIndexLabels]）：
 *
 * | 情形 | 显示 |
 * |---|---|
 * | 一张图片 | `（图片）` |
 * | 多个附件 | `（附件 3）` |
 * | 单个文件 | `（文件·设定.md）` |
 */
internal fun messageIndexPreview(
    message: UiMessage,
    labels: MessageIndexLabels = MessageIndexLabels(),
): String {
    val text = message.content.take(PreviewSourceChars).trim()
    if (text.isNotEmpty()) return text

    val attachments = message.attachments
    return when {
        attachments.isEmpty() -> labels.empty()
        attachments.size > 1 -> labels.attachments(attachments.size)
        attachments.first().isImage -> labels.image()
        else -> labels.file(attachments.first().name)
    }
}

/**
 * 生成预览时最多看正文开头多少字。
 *
 * 预览只显示一行（`maxLines = 1`），但早先是 `content.trim()` ——
 * 一条几万字的用户消息会**复制一份全文**再丢掉；长会话里打开一次索引就是几十兆的
 * 垃圾分配。先截断再 trim，语义不变（trim 只影响首尾空白）。
 */
private const val PreviewSourceChars = 240

/** A footer is a second LazyColumn row, not a second message. Resolve the
 * logical position before looking up the last heading at or before it. */
internal fun List<MessageIndexEntry>.currentSection(top: Int): Int {
    val hit = binarySearchBy(top) { it.index }
    return if (hit >= 0) hit else -hit - 2
}
