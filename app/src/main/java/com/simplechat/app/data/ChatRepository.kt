package com.simplechat.app.data

import android.content.Context
import kotlinx.coroutines.flow.map
import android.util.Base64
import com.simplechat.app.R
import com.simplechat.app.db.AppDatabase
import com.simplechat.app.db.CompactionEntity
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.db.UsageTotals
import com.simplechat.app.db.ConversationSearchHit
import com.simplechat.app.db.MemoryMessage
import com.simplechat.app.db.MemorySession
import com.simplechat.app.db.FavoriteEntity
import com.simplechat.app.db.FavoriteFolderEntity
import com.simplechat.app.db.FavoriteMembershipEntity
import com.simplechat.app.db.MessageEntity
import com.simplechat.app.db.MessageDeletionScope
import com.simplechat.app.data.import.DeepSeekShare
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.ui.chat.ConversationMode
import java.io.File
import com.simplechat.app.ui.chat.MessageRole
import com.simplechat.app.ui.chat.MessageStatus
import com.simplechat.app.ui.chat.Preset
import com.simplechat.app.ui.chat.UiMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

// 本文件是 ChatRepository 的公开门面：成员签名与行为保持不变，实现见同包
// ChatRepositoryParts/（含共享的顶层常量与预设对账逻辑）。
/**
 * 会话与消息的持久化门面。
 *
 * 两条通道刻意分开：
 * - **列表页**走 Room 的 `Flow`，天然响应式（重命名 / 置顶 / 删除立刻反映）。
 * - **对话流**以内存中的 `SnapshotStateList` 为准，按 §4.4 的策略**节流 checkpoint 落库**。
 *   若让每个 token 都回写 Room，一次 2000 字回复就是 2000 次磁盘事务。
 */
class ChatRepository(internal val db: AppDatabase, internal val context: Context) {

    internal val conversations = db.conversationDao()

    internal val messages = db.messageDao()

    internal val presets = db.presetDao()

    internal val conversationPresets = db.conversationPresetDao()

    internal val compactionDao = db.compactionDao()

    internal val drafts = db.draftDao()

    /**
     * G10: per-message injected memory (messageId → text) replayed on later turns so
     * historical user messages stay byte-identical in the prompt prefix. Cache-only
     * side storage: never part of exports/backups and never shown in the UI.
     */
    internal val memoryReplay = MemoryReplayStore(context)

    internal val attachmentRefs = db.attachmentRefDao()

    internal val favorites = db.favoriteDao()

    internal val favoriteFolders = db.favoriteFolderDao()

    internal val favoriteMemberships = db.favoriteMembershipDao()

    internal val favoriteMedia = db.favoriteMediaDao()

    internal val compactionCheckpoints = CompactionCheckpointStore(File(context.noBackupFilesDir, "compaction"))

    fun observeConversations(): Flow<List<ConversationEntity>> = observeConversationsImpl()
    internal suspend fun memorySessions(currentId: String, limit: Int, titleChars: Int): List<MemorySession> = memorySessionsImpl(currentId, limit, titleChars)
    internal suspend fun memoryMessages(
        conversationId: String, maxDepth: Int, maxMessages: Int, maxChars: Int,
    ): List<MemoryMessage> = memoryMessagesImpl(conversationId, maxDepth, maxMessages, maxChars)
    fun observeConversation(id: String): Flow<ConversationEntity?> = observeConversationImpl(id)
    suspend fun lastMessageAtBefore(
        conversationId: String,
        beforeMillis: Long,
        excludeId: String,
    ): Long? = lastMessageAtBeforeImpl(conversationId, beforeMillis, excludeId)
    suspend fun conversationCreatedAt(id: String): Long? = conversationCreatedAtImpl(id)
    fun searchConversations(
        query: String,
        limit: Int = Int.MAX_VALUE,
        includeInactiveBranches: Boolean = false,
        includeReasoning: Boolean = false,
    ): Flow<List<ConversationSearchHit>> = searchConversationsImpl(query, limit, includeInactiveBranches, includeReasoning)
    fun observePresets(): Flow<List<Preset>> = observePresetsImpl()
    suspend fun createConversation(
        mode: ConversationMode,
        provider: String,
        model: String,
        systemPrompt: String? = null,
        enabledPresetIds: List<String> = emptyList(),
        agentSession: String? = null,
        title: String = Res.get(R.string.conversation_default_title),
        memoryEnabled: Boolean = true,
    ): String = createConversationImpl(mode, provider, model, systemPrompt, enabledPresetIds, agentSession, title, memoryEnabled)
    suspend fun setConversationSettings(
        conversationId: String,
        systemPrompt: String,
        enabledPresetIds: List<String>,
    ) = setConversationSettingsImpl(conversationId, systemPrompt, enabledPresetIds)
    suspend fun getEnabledPresetIds(conversationId: String): List<String> = getEnabledPresetIdsImpl(conversationId)
    internal fun observeConversationWallpaper(id: String): Flow<ConversationWallpaper?> = observeConversationWallpaperImpl(id)
    internal suspend fun saveConversationWallpaper(id: String, wallpaper: ConversationWallpaper?) = saveConversationWallpaperImpl(id, wallpaper)
    suspend fun findConversation(id: String): ConversationEntity? = findConversationImpl(id)
    internal suspend fun setConversationMemoryEnabled(id: String, enabled: Boolean) = setConversationMemoryEnabledImpl(id, enabled)
    /** 重建工具契约（G12）：只更新会话的快照列；返回是否命中会话行。 */
    internal suspend fun setConversationAgentSession(id: String, agentSession: String): Boolean = setConversationAgentSessionImpl(id, agentSession)
    suspend fun revealSearchMessage(conversationId: String, messageId: String): Boolean = revealSearchMessageImpl(conversationId, messageId)
    suspend fun renameConversation(id: String, title: String) = renameConversationImpl(id, title)
    suspend fun setPinned(id: String, pinned: Boolean) = setPinnedImpl(id, pinned)
    suspend fun trashConversations(ids: List<String>) = trashConversationsImpl(ids)
    suspend fun restoreConversations(ids: List<String>) = restoreConversationsImpl(ids)
    fun observeTrash(): Flow<List<ConversationEntity>> = observeTrashImpl()
    suspend fun purgeExpiredTrash(now: Long = System.currentTimeMillis()): Int = purgeExpiredTrashImpl(now)
    fun observeFavorites(): Flow<List<FavoriteEntity>> = observeFavoritesImpl()
    fun observeFavoriteFolders(): Flow<List<FavoriteFolderEntity>> = observeFavoriteFoldersImpl()
    fun observeFavoriteMemberships(): Flow<List<FavoriteMembershipEntity>> = observeFavoriteMembershipsImpl()
    suspend fun favoriteForMessage(messageId: String): FavoriteEntity? = favoriteForMessageImpl(messageId)
    suspend fun canJumpToFavorite(conversationId: String, messageId: String?): Boolean = canJumpToFavoriteImpl(conversationId, messageId)
    suspend fun favoriteFolderIds(favoriteId: String): List<String> = favoriteFolderIdsImpl(favoriteId)
    suspend fun ensureDefaultFavoriteFolder(localizedName: String? = null): String = ensureDefaultFavoriteFolderImpl(localizedName)
    suspend fun favoriteMessage(messageId: String, folderIds: List<String> = emptyList()): String? = favoriteMessageImpl(messageId, folderIds)
    suspend fun removeFavoriteFolder(favoriteId: String, folderId: String) = removeFavoriteFolderImpl(favoriteId, folderId)
    suspend fun setFavoriteFolders(favoriteId: String, folderIds: List<String>) = setFavoriteFoldersImpl(favoriteId, folderIds)
    suspend fun addFavoriteFolders(favoriteId: String, folderIds: List<String>) = addFavoriteFoldersImpl(favoriteId, folderIds)
    suspend fun updateFavorite(favoriteId: String, note: String?) = updateFavoriteImpl(favoriteId, note)
    suspend fun removeFavorite(favoriteId: String) = removeFavoriteImpl(favoriteId)
    suspend fun createFavoriteFolder(rawName: String): String? = createFavoriteFolderImpl(rawName)
    suspend fun renameFavoriteFolder(id: String, rawName: String): Boolean = renameFavoriteFolderImpl(id, rawName)
    suspend fun deleteFavoriteFolder(id: String): Boolean = deleteFavoriteFolderImpl(id)
    suspend fun searchFavorites(query: String): List<FavoriteEntity> = searchFavoritesImpl(query)
    suspend fun favoriteCount(): Int = favoriteCountImpl()
    suspend fun deleteConversations(ids: List<String>) = deleteConversationsImpl(ids)

    /**
     * 写库前把**内联**的图片字节搬到磁盘。
     *
     * 备份里图片是 base64 内联的（格式不变），直接写进库又会回到"一行几兆、
     * 读不出来"的老问题。所有导入路径（自家备份 / Chatbox / DeepSeek）都经过
     * [writeStreamedSession]，所以在这里统一落盘，等于给整条链路上了保险。
     */
    internal fun MessageEntity.withOffloadedImages(createdPaths: MutableSet<String>? = null): MessageEntity {
        val decoded = Attachments.decode(attachments)
        if (decoded.none { it.isImage && !it.isStored }) return this
        val offloaded = decoded.map { attachment ->
            if (!attachment.isImage || attachment.isStored) return@map attachment
            val bytes = runCatching { Base64.decode(attachment.data, Base64.NO_WRAP) }.getOrNull()
                ?: return@map attachment
            val stored = AttachmentFiles.save(context, bytes.inputStream(), attachment.mime)
            createdPaths?.add(stored)
            attachment.copy(data = "", path = stored)
        }
        return copy(attachments = Attachments.encode(offloaded))
    }

    suspend fun touchConversation(id: String) = touchConversationImpl(id)
    suspend fun forkConversation(fromMessageId: String): String? = forkConversationImpl(fromMessageId)
    /**
     * 复制整条会话（所有未删除分支 + 压缩摘要 + 挂载预设 + 附件引用），返回新会话 id。
     *
     * 失败（源会话已不存在 / 在回收站 / 写库异常）返回 [Result.failure] 并记日志，
     * 不抛异常、不留半截数据。语义见 docs/DUPLICATE-CONVERSATION.md。
     */
    suspend fun duplicateConversation(id: String): Result<String> = duplicateConversationImpl(id)
    suspend fun loadActivePath(conversationId: String): List<UiMessage> = loadActivePathImpl(conversationId)
    suspend fun tailId(conversationId: String): String = tailIdImpl(conversationId)

    /** The stored order can have gaps after deletions or imports. UI arrows use positions. */
    internal fun MessageEntity.toUiWithPosition(siblingIds: List<String>): UiMessage =
        toUi().copy(variantIndex = siblingIds.indexOf(id).coerceAtLeast(0), variantCount = siblingIds.size.coerceAtLeast(1))

    suspend fun appendUserMessage(
        conversationId: String,
        content: String,
        attachments: List<Attachment> = emptyList(),
    ): UiMessage = appendUserMessageImpl(conversationId, content, attachments)
    suspend fun beginAssistantMessage(
        conversationId: String,
        parentId: String,
        model: String? = null,
        imageGeneration: Boolean = false,
        imageRequest: ImageRequest? = null,
    ): String = beginAssistantMessageImpl(conversationId, parentId, model, imageGeneration, imageRequest)
    suspend fun checkpoint(
        id: String,
        content: String,
        reasoning: String?,
        timeline: List<ReplyBlock> = emptyList(),
    ) = checkpointImpl(id, content, reasoning, timeline)
    suspend fun resetForRetry(id: String, model: String?) = resetForRetryImpl(id, model)
    suspend fun resumeStreaming(id: String) = resumeStreamingImpl(id)
    suspend fun finishMessage(
        id: String,
        content: String,
        reasoning: String?,
        status: MessageStatus,
        errorMessage: String? = null,
        ttftMs: Long? = null,
        tps: Float? = null,
        thinkingMs: Long? = null,
        timeline: List<ReplyBlock> = emptyList(),
        stopReason: String? = null,
        /** 服务端回报的用量；没报就留 null，不要填 0（0 会被当成真实值参与计价）。 */
        tokensIn: Int? = null,
        tokensOut: Int? = null,
        cacheHitTokens: Int? = null,
        directImageRequest: ImageRequest? = null,
    ) = finishMessageImpl(id, content, reasoning, status, errorMessage, ttftMs, tps, thinkingMs, timeline, stopReason, tokensIn, tokensOut, cacheHitTokens, directImageRequest)
    internal suspend fun attachGeneratedImage(messageId: String, bytes: ByteArray, markDone: Boolean = false): Attachment = attachGeneratedImageImpl(messageId, bytes, markDone)
    internal suspend fun settleImageGeneration(id: String, status: MessageStatus, error: String? = null): Boolean = settleImageGenerationImpl(id, status, error)
    suspend fun markImageGeneration(messageId: String, request: ImageRequest) = markImageGenerationImpl(messageId, request)
    suspend fun usageTotals(): UsageTotals = usageTotalsImpl()
    suspend fun dailyUsage(since: Long) = dailyUsageImpl(since)
    suspend fun resolveDanglingStreams(conversationId: String) = resolveDanglingStreamsImpl(conversationId)
    fun observeMessageTrash() = observeMessageTrashImpl()
    suspend fun deleteMessageVersions(conversationId: String, messageIds: Set<String>): Int = deleteMessageVersionsImpl(conversationId, messageIds)
    suspend fun deleteMessages(
        conversationId: String,
        messageIds: Set<String>,
        scope: MessageDeletionScope,
    ): Int = deleteMessagesImpl(conversationId, messageIds, scope)
    suspend fun changeMessageTrash(entries: List<com.simplechat.app.db.TrashedMessage>, restore: Boolean) = changeMessageTrashImpl(entries, restore)
    suspend fun activateVariantAt(conversationId: String, parentId: String, position: Int): String? = activateVariantAtImpl(conversationId, parentId, position)
    suspend fun addActiveVariant(
        conversationId: String,
        parentId: String,
        role: MessageRole,
        content: String,
        attachments: List<Attachment> = emptyList(),
        reasoning: String? = null,
        /** 新版本预置的时间线；「修改并续写」时用来把旧回复的思考过程带到修改后的回复上。 */
        timeline: List<ReplyBlock> = emptyList(),
        status: MessageStatus = MessageStatus.DONE,
        ttftMs: Long? = null,
        tps: Float? = null,
        thinkingMs: Long? = null,
        versionOf: String? = null,
    ): UiMessage = addActiveVariantImpl(conversationId, parentId, role, content, attachments, reasoning, timeline, status, ttftMs, tps, thinkingMs, versionOf)
    suspend fun editMessageInPlace(
        id: String,
        content: String,
        attachments: List<Attachment> = emptyList(),
        timeline: List<ReplyBlock> = emptyList(),
        reasoning: String? = null,
    ) = editMessageInPlaceImpl(id, content, attachments, timeline, reasoning)
    suspend fun updateMessageAttachments(id: String, attachments: List<Attachment>) = updateMessageAttachmentsImpl(id, attachments)
    suspend fun activeMessageAt(conversationId: String, parentId: String): UiMessage? = activeMessageAtImpl(conversationId, parentId)
    suspend fun reconcileBuiltInPresets(removedIds: Set<String> = emptySet()) = reconcileBuiltInPresetsImpl(removedIds)
    suspend fun upsertPreset(preset: Preset, order: Int) = upsertPresetImpl(preset, order)
    suspend fun deletePreset(id: String) = deletePresetImpl(id)
    suspend fun getCompactions(conversationId: String): List<CompactionEntity> = getCompactionsImpl(conversationId)
    suspend fun saveCompaction(compaction: CompactionEntity) = saveCompactionImpl(compaction)
    suspend fun deleteCompaction(id: String) = deleteCompactionImpl(id)
    internal suspend fun loadCompactionCheckpoint(id: String, fingerprint: String): CompactionCheckpoint? = loadCompactionCheckpointImpl(id, fingerprint)
    internal suspend fun saveCompactionCheckpoint(id: String, state: CompactionCheckpoint) = saveCompactionCheckpointImpl(id, state)
    internal suspend fun deleteCompactionCheckpoint(id: String) = deleteCompactionCheckpointImpl(id)
    suspend fun findDraft(key: String): String? = findDraftImpl(key)
    suspend fun findDraftTitle(key: String): String? = findDraftTitleImpl(key)
    internal suspend fun findNewConversationMemoryEnabled(): Boolean = findNewConversationMemoryEnabledImpl()
    internal suspend fun saveNewConversationMemoryEnabled(enabled: Boolean) = saveNewConversationMemoryEnabledImpl(enabled)
    suspend fun saveDraft(key: String, text: String) = saveDraftImpl(key, text)
    suspend fun saveDraftTitle(key: String, title: String?) = saveDraftTitleImpl(key, title)
    suspend fun clearDraft(key: String) = clearDraftImpl(key)
    suspend fun draftCount(): Int = draftCountImpl()
    suspend fun deleteAllConversations() = deleteAllConversationsImpl()
    suspend fun conversationCount(): Int = conversationCountImpl()
    suspend fun exportBackup(): String = exportBackupImpl()
    suspend fun exportBackup(
        file: File,
        onProgress: (Float) -> Unit = {},
        onlyConversation: String? = null,
        /**
         * 备份里的 `exportedAt`。普通导出用当前时间；**同步分片必须传固定值**，
         * 否则同一份内容每次导出字节都不同，内容哈希失去"判变化"的意义。
         */
        exportedAt: Long = System.currentTimeMillis(),
    ) = exportBackupImpl(file, onProgress, onlyConversation, exportedAt)

    // ── 多端同步分片（docs/40 §50.8）──────────────────────

    /** 同步候选：活动会话参与同步；回收站里的会话既不上传也不传播删除。 */
    data class SyncConversationInfo(
        val id: String,
        val updatedAtMillis: Long,
        val trashed: Boolean,
    )

    suspend fun syncConversationInfo(): List<SyncConversationInfo> = syncConversationInfoImpl()
    suspend fun exportSyncShard(conversationId: String, file: File, onProgress: (Float) -> Unit = {}) = exportSyncShardImpl(conversationId, file, onProgress)
    suspend fun importSyncShard(
        file: File,
        scratchDir: File,
        mode: ImportMode = ImportMode.SYNC_APPLY,
        onProgress: (Float) -> Unit = {},
    ): ImportReport = importSyncShardImpl(file, scratchDir, mode, onProgress)
    suspend fun exportMarkdown(file: File, conversationId: String) = exportMarkdownImpl(file, conversationId)
    suspend fun exportDeepSeekArchive(file: File, onProgress: (Float) -> Unit = {}) = exportDeepSeekArchiveImpl(file, onProgress)
    suspend fun exportArchive(file: File, onProgress: (Float) -> Unit = {}) = exportArchiveImpl(file, onProgress)

    internal fun MessageEntity.asExportStructure(): MessageEntity = MessageEntity(
        id = id, conversationId = conversationId, parentId = parentId, variantIndex = variantIndex,
        active = active, role = role, content = "", createdAt = createdAt, versionGroup = versionGroup,
        isDeletedNode = true,
    )

    suspend fun exportConversation(conversationId: String): String? = exportConversationImpl(conversationId)
    suspend fun exportConversationMarkdown(conversationId: String): String? = exportConversationMarkdownImpl(conversationId)
    suspend fun importBackup(text: String, mode: ImportMode): ImportReport = importBackupImpl(text, mode)
    suspend fun importExternal(
        bytes: ByteArray,
        scratchDir: File,
        mode: ImportMode,
    ): Pair<ImportReport, String> = importExternalImpl(bytes, scratchDir, mode)
    suspend fun importExternal(
        file: File,
        scratchDir: File,
        mode: ImportMode,
        onProgress: (Float) -> Unit = {},
    ): Pair<ImportReport, String> = importExternalImpl(file, scratchDir, mode, onProgress)
    fun lastImportReportFile(): File? = lastImportReportFileImpl()
    internal suspend fun materialize(attachments: List<Attachment>): List<Attachment> = materializeImpl(attachments)
    internal suspend fun prepareRequestAttachments(
        attachments: List<Attachment>,
    ): Pair<List<Attachment>, Int> = prepareRequestAttachmentsImpl(attachments)

    internal val fileApiTextCache by lazy { FileApiTextCache(context) }

    internal suspend fun prepareLongTextForRequest(text: String, attachments: List<Attachment>, settings: StoredSettings) = prepareLongTextForRequestImpl(text, attachments, settings)

    /**
     * 导出的前置处理：把落盘附件的字节读回 base64。
     *
     * 备份格式没变（图片仍是内联 base64），所以"导入 → 导出 → 再导入"这条链路
     * 与原来自洽；区别只在**运行期**的存储位置。
     */
    internal suspend fun List<MessageEntity>.withInlineAttachments(): List<MessageEntity> =
        if (none { Attachments.decode(it.attachments).any { a -> a.isStored } }) {
            this
        } else withContext(Dispatchers.IO) {
            map { message ->
                val attachments = Attachments.decode(message.attachments)
                if (attachments.none { it.isStored }) message
                else message.copy(
                    attachments = Attachments.encode(AttachmentFiles.materialize(context, attachments)),
                )
            }
        }

    suspend fun importParsed(file: BackupFile, mode: ImportMode): ImportReport = importParsedImpl(file, mode)
    internal suspend fun previewDeepSeekShare(file: File, shareId: String, fallbackTitle: String): DeepSeekShare.Preview = previewDeepSeekShareImpl(file, shareId, fallbackTitle)
    internal suspend fun importDeepSeekShare(
        stream: DeepSeekShare.ShareStream,
        onProgress: (Float) -> Unit = {},
    ): String = importDeepSeekShareImpl(stream, onProgress)
}

/** Storage backend for [MemoryReplayStore] (SharedPreferences in the app, a map in JVM tests). */
internal interface MemoryReplayStorage {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
    fun clear()
}

private class SharedPreferencesMemoryReplayStorage(context: Context) : MemoryReplayStorage {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    override fun get(key: String): String? = prefs.getString(key, null)
    override fun put(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }
    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
    override fun clear() {
        prefs.edit().clear().apply()
    }
    private companion object {
        const val PREFS_NAME = "memory_replay_v1"
    }
}

/**
 * G10 memory-replay sidecar.
 *
 * Stores each user message's injected memory text in app-private SharedPreferences
 * (`memory_replay_v1`, one JSON object per conversation). Deliberately outside Room
 * and the backup/export formats: if this cache is lost (reinstall/backup restore) the
 * app simply falls back to the old behaviour (only the latest user gets memory).
 * Reads are served from an in-memory cache; writes are synchronous to that cache and
 * persisted with `apply()`. JSON is encoded with kotlinx.serialization so the class
 * is testable on the JVM with a fake [MemoryReplayStorage].
 */
internal class MemoryReplayStore internal constructor(private val storage: MemoryReplayStorage) {
    constructor(context: Context) : this(SharedPreferencesMemoryReplayStorage(context))

    private val cache = mutableMapOf<String, Map<String, String>>()

    @Synchronized
    fun load(conversationId: String): Map<String, String> {
        if (conversationId.isBlank()) return emptyMap()
        cache[conversationId]?.let { return it }
        val raw = storage.get(conversationId) ?: return emptyMap()
        val parsed = runCatching {
            json.decodeFromString(STRING_MAP_SERIALIZER, raw).filterValues { it.isNotBlank() }
        }.getOrDefault(emptyMap())
        cache[conversationId] = parsed
        return parsed
    }

    @Synchronized
    fun save(conversationId: String, messageId: String, memoryText: String) {
        if (conversationId.isBlank() || messageId.isBlank() || memoryText.isBlank()) return
        val existing = load(conversationId)
        if (existing[messageId] == memoryText) return
        val updated = existing + (messageId to memoryText)
        cache[conversationId] = updated
        storage.put(conversationId, json.encodeToString(STRING_MAP_SERIALIZER, updated))
    }

    @Synchronized
    fun clear(conversationId: String) {
        if (conversationId.isBlank()) return
        cache.remove(conversationId)
        storage.remove(conversationId)
    }

    /** Drop every saved memory-replay entry (used when all conversations are erased). */
    @Synchronized
    fun clearAll() {
        cache.clear()
        storage.clear()
    }

    private companion object {
        val STRING_MAP_SERIALIZER = MapSerializer(String.serializer(), String.serializer())
        val json = Json { ignoreUnknownKeys = true }
    }
}
