package com.simplechat.app.data

import android.util.Log
import androidx.room.withTransaction
import com.simplechat.app.R
import com.simplechat.app.db.AttachmentRefEntity
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

// ChatRepository 的「复制对话」实现（internal 扩展函数；公开入口见 ChatRepository.kt）。
//
// 语义与边界见 docs/DUPLICATE-CONVERSATION.md；共享规划规则在 Rust
// crates/chat-runtime/src/p13_content/conversation_duplicate.rs，Kotlin 适配器在
// data/ConversationDuplicatePlanner.kt。

/** 复制对话的预期失败（源会话不存在 / 在回收站里 / 数据不完整）；由公开入口包成 Result.failure。 */
internal class DuplicateConversationException(message: String) : Exception(message)

private const val DuplicateLogTag = "SimpleChat/Duplicate"

/**
 * 把 [id] 指向的会话复制成一条独立的新会话，返回新会话 id（[Result]）。
 *
 * 复制范围（都是源会话**当前状态**的快照，源会话一个字节都不改）：
 * - 会话行全部元数据（mode / provider / model / systemPrompt / memoryEnabled /
 *   wallpaperOverride / agentSession），但 id 换新、标题加副本后缀、createdAt /
 *   updatedAt = now、pinned = false、deletedAt = null；
 * - 未删除的消息：排除 `trashedAt != null` 与 `isDeletedNode`，保留其余所有分支 /
 *   版本 / 状态 / 正文 / reasoning / timeline / usage / 附件 / 时间戳等全部列；
 *   id / parentId / variantIndex / active / versionGroup 一致性重映射（见 planner）；
 * - 压缩摘要：边界消息仍被保留的才复制，`throughMessageId` 指向新消息 id；边界被
 *   排除的整条丢弃（不留悬空引用）；
 * - conversation_presets：原样复制 sortOrder 与 enabled；
 * - attachment_refs：为副本消息里出现的落盘图片路径登记新会话的一行。
 *
 * 不复制：drafts（未发送草稿）、favorites / favorite_memberships（收藏是独立副本，
 * 其 messageId 指向旧消息，不随复制迁移）、压缩检查点（进行中的自动压缩临时状态）。
 *
 * 整个数据库写入在一个 Room 事务里：任何一步失败都整体回滚，返回 [Result.failure]
 * 并写诊断日志，不抛给界面。源会话被删 / 不存在时同样安全失败。
 *
 * 附件：落盘图片（`Attachment.path`）与源会话**共用同一份文件**（与本应用 fork /
 * 导入后的共享模型一致，见 AttachmentFiles 注释），不复制字节；副本通过
 * attachment_refs 保活，删任一方都不会删掉另一方仍在引用的文件。内联图片 / 文本
 * 附件（`data` 字段）随 `messages.attachments` 列整段复制，自包含、不依赖文件。
 *
 * 壁纸：`wallpaperOverride` 指向 `filesDir/wallpaper/` 下的独立文件，删除或改裁
 * 会话会删旧文件，所以这里把壁纸文件（主图 + 重裁原图 + 裁剪参数）**复制成新文件
 * 名**并改写副本的 override，两个会话之后互不影响。源文件已经缺失时保留原
 * override 引用（与源会话的缺失状态一致，不新建文件）。
 */
internal suspend fun ChatRepository.duplicateConversationImpl(id: String): Result<String> {
    val newId = UUID.randomUUID().toString()
    val copiedWallpapers = mutableListOf<String>()
    return try {
        db.withTransaction {
            val origin = conversations.findById(id)
                ?: throw DuplicateConversationException("Source conversation not found: $id")
            if (origin.deletedAt != null) {
                throw DuplicateConversationException("Source conversation is in trash: $id")
            }
            val now = System.currentTimeMillis()
            val rows = messages.getLightFor(id)
            val compactions = compactionDao.getFor(id)
            // 纯规划（过滤 / 父链 / active 投影 / versionGroup / 压缩边界 / 标题唯一性）
            // 全部由 Rust 规则决定；Kotlin 只给源数据、全库标题、本地化后缀模板与 UUID 池。
            val plan = ConversationDuplicatePlanner.plan(
                rows = rows,
                compactions = compactions,
                sourceTitle = origin.title,
                takenTitles = conversations.allTitles(),
                copySuffix = Res.get(R.string.conversation_copy_suffix),
                copySuffixN = Res.get(R.string.conversation_copy_suffix_n),
                newConversationId = newId,
            )
            val title = plan.title

            // 只读保留下来的消息正文（分块 + 超大行兜底）；被排除的消息一个字节都不读。
            val sourceMessages = loadMessagesByIds(plan.messages.map { it.sourceId }).associateBy { it.id }
            val copies = plan.messages.map { planned ->
                val source = sourceMessages[planned.sourceId]
                    ?: throw DuplicateConversationException("Source message disappeared: ${planned.sourceId}")
                source.duplicateFor(planned, newId)
            }

            // 文件先复制好再写会话行；若事务最终没提交，下面会清理（见 releaseUncommittedWallpapers）。
            val wallpaperOverride = duplicateWallpaperOverride(origin.wallpaperOverride, copiedWallpapers)
            conversations.upsert(
                origin.duplicateFor(newId = newId, title = title, now = now, wallpaperOverride = wallpaperOverride),
            )
            // ABORT 冲突策略：新 id 绝不能覆盖并发出现的别人的消息；任何一条失败都会回滚整条会话。
            copies.chunked(ImportMessageBatch).forEach { chunk -> messages.insertImported(chunk) }
            plan.compactions.forEach { compactionDao.upsert(it) }
            // 原样复制挂载关系：sortOrder（拼接顺序）与 enabled（停用但保留的预设）都不丢。
            val presetLinks = conversationPresets.getFor(id)
            if (presetLinks.isNotEmpty()) {
                conversationPresets.upsertAll(presetLinks.map { it.copy(conversationId = newId) })
            }
            // 落盘图片路径共用，登记副本的引用行：删源会话或删副本都不会误删另一方还在用的文件。
            val sharedPaths = duplicateAttachmentRefPaths(copies)
            if (sharedPaths.isNotEmpty()) {
                attachmentRefs.upsertAll(sharedPaths.map { path -> AttachmentRefEntity(path = path, conversationId = newId) })
            }
        }
        Result.success(newId)
    } catch (cancelled: CancellationException) {
        releaseUncommittedWallpapers(newId, copiedWallpapers)
        throw cancelled
    } catch (error: Throwable) {
        releaseUncommittedWallpapers(newId, copiedWallpapers)
        Log.w(
            DuplicateLogTag,
            "duplicate conversation failed (${error.javaClass.simpleName}): ${error.message}",
        )
        Result.failure(error)
    }
}

/**
 * 把会话壁纸复制成独立文件并改写 override 里的 fileName；文件缺失 / 解码失败时返回原值。
 * 新文件名记进 [copied]（供事务失败时清理）。
 */
private fun ChatRepository.duplicateWallpaperOverride(raw: String?, copied: MutableList<String>): String? {
    if (raw == null) return null
    val decoded = ConversationWallpaper.decode(raw) ?: return raw
    val fresh = WallpaperFiles.duplicateWallpaper(context, decoded.fileName) ?: return raw
    copied += fresh
    return decoded.copy(fileName = fresh).encode()
}

/**
 * 事务失败 / 取消后清掉本次复制出来的壁纸文件。
 *
 * 先确认新会话行确实没落库再删：极小概率的“提交瞬间被取消”里提交可能已经成功，
 * 那时删文件会让副本丢壁纸。检查放在 NonCancellable 里，协程已取消也能完成清理。
 */
private suspend fun ChatRepository.releaseUncommittedWallpapers(newId: String, copied: List<String>) {
    if (copied.isEmpty()) return
    withContext(NonCancellable) {
        val committed = runCatching { conversations.findExistingId(newId) != null }.getOrDefault(false)
        if (!committed) copied.forEach { WallpaperFiles.deleteWallpaper(context, it) }
    }
}
