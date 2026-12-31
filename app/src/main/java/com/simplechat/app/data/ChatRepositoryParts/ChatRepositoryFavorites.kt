package com.simplechat.app.data

import kotlinx.coroutines.flow.map
import android.util.Base64
import androidx.room.withTransaction
import com.simplechat.app.db.FavoriteEntity
import com.simplechat.app.db.FavoriteFolderEntity
import com.simplechat.app.db.FavoriteMediaEntity
import com.simplechat.app.db.FavoriteMembershipEntity
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

// ChatRepository 的「收藏与收藏夹」实现（internal 扩展函数；公开入口见 ChatRepository.kt）。

// ── 收藏夹（§48）──────────────────────────────────────

internal fun ChatRepository.observeFavoritesImpl(): Flow<List<FavoriteEntity>> = favorites.observeAll()

internal fun ChatRepository.observeFavoriteFoldersImpl(): Flow<List<FavoriteFolderEntity>> = favoriteFolders.observeAll()

internal fun ChatRepository.observeFavoriteMembershipsImpl(): Flow<List<FavoriteMembershipEntity>> = favoriteMemberships.observeAll()

internal suspend fun ChatRepository.favoriteForMessageImpl(messageId: String): FavoriteEntity? = favorites.byMessage(messageId)

/**
 * 收藏跳转前检查：原消息还在不在（会话没进回收站、消息没进回收站/没被彻底删）。
 *
 * 收藏是快照（正文/图片都存了副本），跳转只是"回原处"。原处没了就不该硬跳 ——
 * 陌生会话里凭空多出一个新对话，比一句"原消息已删除"更让人困惑。
 */
internal suspend fun ChatRepository.canJumpToFavoriteImpl(conversationId: String, messageId: String?): Boolean {
    if (messageId.isNullOrBlank()) return false
    val conversation = conversations.findById(conversationId) ?: return false
    if (conversation.deletedAt != null) return false
    val message = messages.findById(messageId) ?: return false
    return message.trashedAt == null && !message.isDeletedNode
}

internal suspend fun ChatRepository.favoriteFolderIdsImpl(favoriteId: String): List<String> =
    favoriteMemberships.ofFavorite(favoriteId).map { it.folderId }

/** 默认夹不存在时补一行；[localizedName] 用于把迁移时的英文 Default 换成本地名称。 */
internal suspend fun ChatRepository.ensureDefaultFavoriteFolderImpl(localizedName: String? = null): String {
    val id = FavoriteFolders.DefaultId
    val existing = favoriteFolders.byId(id)
    if (existing == null) {
        favoriteFolders.insertIgnore(FavoriteFolderEntity(id, localizedName ?: "Default", 0, 0, 0))
    } else if (localizedName != null && existing.name == "Default" && existing.name != localizedName) {
        favoriteFolders.rename(id, localizedName, System.currentTimeMillis())
    }
    return id
}

/**
 * 收藏一条消息；已收藏时只补归属，不覆盖第一次保存的快照、备注和夹。
 * 返回收藏 id，消息不存在时返回 null。
 */
internal suspend fun ChatRepository.favoriteMessageImpl(messageId: String, folderIds: List<String> = emptyList()): String? {
    favorites.byMessage(messageId)?.let { existing ->
        attachFavoriteFolders(existing.id, folderIds)
        return existing.id
    }
    val message = messages.findById(messageId) ?: return null
    val conversation = conversations.findById(message.conversationId)
    // 内联图片要走 base64 解码 + 落盘、正文也要过一遍预览压缩：都在 IO 上做，
    // 否则收藏一条带大图的消息会在主线程卡到掉帧（StrictMode 也会报）。
    val (images, favoriteBody) = withContext(Dispatchers.IO) {
        val raw = Attachments.decode(message.attachments)
        val encoded = raw.filter { it.isImage }.map { attachment ->
            if (attachment.isStored) {
                attachment.copy(data = "")
            } else {
                val path = runCatching {
                    AttachmentFiles.save(
                        context,
                        Base64.decode(attachment.data, Base64.NO_WRAP).inputStream(),
                        attachment.mime,
                    )
                }.getOrNull()
                if (path != null) attachment.copy(data = "", path = path) else attachment
            }
        }
        val names = raw.filterNot { it.isImage }.map { it.name }
        encoded to FavoriteEntity(
            id = UUID.randomUUID().toString(),
            messageId = messageId,
            conversationId = message.conversationId,
            conversationTitle = conversation?.title.orEmpty(),
            role = message.role,
            content = message.content,
            preview = FavoriteContent.preview(message.content),
            attachments = Attachments.encode(encoded),
            coverImage = FavoriteContent.coverJson(encoded),
            imageCount = encoded.size,
            attachmentNames = FavoriteContent.encodeNames(names),
            messageCreatedAt = message.createdAt,
            createdAt = System.currentTimeMillis(),
        )
    }
    val favorite = favoriteBody
    return db.withTransaction {
        if (favorites.insertIgnore(favorite) == -1L) {
            favorites.byMessage(messageId)?.id
        } else {
            attachFavoriteFolders(favorite.id, folderIds)
            images.mapNotNull { it.path }.forEach { favoriteMedia.insertIgnore(FavoriteMediaEntity(it, favorite.id)) }
            favorite.id
        }
    }
}

internal suspend fun ChatRepository.attachFavoriteFolders(favoriteId: String, folderIds: List<String>) {
    val default = ensureDefaultFavoriteFolder()
    val ids = folderIds.ifEmpty { listOf(default) }.distinct()
    val now = System.currentTimeMillis()
    ids.forEach { favoriteMemberships.insertIgnore(FavoriteMembershipEntity(favoriteId, it, now)) }
    if (favoriteMemberships.ofFavorite(favoriteId).isEmpty()) {
        favoriteMemberships.insertIgnore(FavoriteMembershipEntity(favoriteId, default, now))
    }
}

/** 只撕掉一个夹归属；最后一个归属被撕掉时保留收藏本身，由 UI 决定是否彻底取消。 */
internal suspend fun ChatRepository.removeFavoriteFolderImpl(favoriteId: String, folderId: String) {
    favoriteMemberships.remove(favoriteId, folderId)
    if (favoriteMemberships.ofFavorite(favoriteId).isEmpty()) {
        favoriteMemberships.insertIgnore(
            FavoriteMembershipEntity(favoriteId, FavoriteFolders.DefaultId, System.currentTimeMillis()),
        )
    }
}

/**
 * 面板里保存归属。
 *
 * 空集合 = 面板内取消掉最后一个归属 → 整条取消收藏（§48.7.1 表格 L149），
 * 而不是悄悄落回默认夹。
 */
internal suspend fun ChatRepository.setFavoriteFoldersImpl(favoriteId: String, folderIds: List<String>) {
    if (folderIds.isEmpty()) {
        removeFavorite(favoriteId)
        return
    }
    val now = System.currentTimeMillis()
    val ids = folderIds.distinct()
    db.withTransaction {
        favoriteMemberships.clear(favoriteId)
        ids.forEach { favoriteMemberships.insertIgnore(FavoriteMembershipEntity(favoriteId, it, now)) }
    }
}

/** 批量「加入夹」：只 insertIgnore，绝不清已有归属，也不依赖调用方手里的旧快照。 */
internal suspend fun ChatRepository.addFavoriteFoldersImpl(favoriteId: String, folderIds: List<String>) {
    val ids = folderIds.distinct()
    if (ids.isEmpty()) return
    val now = System.currentTimeMillis()
    db.withTransaction {
        ids.forEach { favoriteMemberships.insertIgnore(FavoriteMembershipEntity(favoriteId, it, now)) }
        if (favoriteMemberships.ofFavorite(favoriteId).isEmpty()) {
            favoriteMemberships.insertIgnore(
                FavoriteMembershipEntity(favoriteId, FavoriteFolders.DefaultId, now),
            )
        }
    }
}

internal suspend fun ChatRepository.updateFavoriteImpl(favoriteId: String, note: String?) {
    favorites.byId(favoriteId)?.let { favorites.update(it.copy(note = note)) }
}

internal suspend fun ChatRepository.removeFavoriteImpl(favoriteId: String) {
    val paths = favoriteMedia.pathsOf(favoriteId)
    db.withTransaction {
        favoriteMemberships.clear(favoriteId)
        favoriteMedia.clear(favoriteId)
        favorites.delete(favoriteId)
    }
    withContext(Dispatchers.IO) {
        paths.forEach { path ->
            if (!attachmentRefs.containsPath(path) &&
                favoriteMedia.references(path) == 0 &&
                !messages.referencesAttachment(path)
            ) {
                AttachmentFiles.delete(context, path)
            }
        }
    }
}

internal suspend fun ChatRepository.createFavoriteFolderImpl(rawName: String): String? {
    val name = FavoriteFolders.normalizeName(rawName) ?: return null
    val existing = favoriteFolders.all()
    if (existing.size >= FavoriteFolders.MaxFolders || existing.any { it.name == name }) return null
    val id = UUID.randomUUID().toString()
    val now = System.currentTimeMillis()
    favoriteFolders.insertIgnore(
        FavoriteFolderEntity(id, name, (existing.maxOfOrNull { it.sortOrder } ?: 0) + 1, now, now),
    )
    return id
}

internal suspend fun ChatRepository.renameFavoriteFolderImpl(id: String, rawName: String): Boolean {
    val name = FavoriteFolders.normalizeName(rawName) ?: return false
    val all = favoriteFolders.all()
    if (all.any { it.id != id && it.name == name }) return false
    favoriteFolders.rename(id, name, System.currentTimeMillis())
    return true
}

/** 删夹只删关系；只属于它的收藏补到默认夹，其余只少一个归属。 */
internal suspend fun ChatRepository.deleteFavoriteFolderImpl(id: String): Boolean {
    if (id == FavoriteFolders.DefaultId) return false
    val default = ensureDefaultFavoriteFolder()
    val now = System.currentTimeMillis()
    db.withTransaction {
        favoriteMemberships.ofFolder(id).forEach { membership ->
            if (favoriteMemberships.ofFavorite(membership.favoriteId).size <= 1) {
                favoriteMemberships.insertIgnore(
                    FavoriteMembershipEntity(membership.favoriteId, default, now),
                )
            }
        }
        favoriteMemberships.clearFolder(id)
        favoriteFolders.delete(id)
    }
    return true
}

internal suspend fun ChatRepository.searchFavoritesImpl(query: String): List<FavoriteEntity> =
    if (query.isBlank()) emptyList() else favorites.search(query)

internal suspend fun ChatRepository.favoriteCountImpl(): Int = favorites.count()

internal suspend fun ChatRepository.deleteConversationsImpl(ids: List<String>) {
    /*
     * 落盘图片的路径从**引用表**查，不读 `messages.attachments` ——
     * 那一列是几兆的大 JSON，读它必然撞 `CursorWindow` 的 2MB 上限
     * （实测「删除所有历史对话」就是这么失败的：
     * `Row too big to fit into CursorWindow requiredPos=954`）。
     */
    val files = ids.flatMap { attachmentRefs.pathsOf(it) }
    val wallpapers = db.withTransaction {
        val removed = ids.chunked(500).flatMap { conversations.wallpaperOverrides(it) }.mapNotNull(ConversationWallpaper::decode)
        conversations.deleteAll(ids)
        // 会话没了草稿就没人读 —— 同步清掉，别留死数据
        drafts.clearAll(ids)
        attachmentRefs.clearAll(ids)
        // 收藏保留正文快照；只断开指向已删消息的指针。
        favorites.detachConversations(ids)
        removed
    }
    withContext(Dispatchers.IO) { wallpapers.forEach { WallpaperFiles.deleteWallpaper(context, it.fileName) } }
    files.distinct().forEach { path ->
        if (!attachmentRefs.containsPath(path) && favoriteMedia.references(path) == 0 &&
            !messages.referencesAttachment(path)
        ) {
            AttachmentFiles.delete(context, path)
        }
    }
    ids.forEach { deleteCompactionCheckpoint(it) }
    // G10: drop cached memory-replay texts together with the conversations (privacy:
    // deleted chats must not leave injected memory behind in app-private prefs).
    ids.forEach { memoryReplay.clear(it) }
}

internal suspend fun ChatRepository.touchConversationImpl(id: String) = conversations.touch(id, System.currentTimeMillis())
