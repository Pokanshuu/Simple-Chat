package com.simplechat.app.data

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.room.withTransaction
import com.simplechat.app.R
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.db.ConversationPresetEntity
import com.simplechat.app.db.ConversationSearchHit
import com.simplechat.app.db.MemoryMessage
import com.simplechat.app.db.MemorySession
import com.simplechat.app.db.MessageTree
import com.simplechat.app.ui.chat.ConversationMode
import com.simplechat.app.ui.chat.Preset
import com.simplechat.core.conversationCreatePlan
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString

// ChatRepository 的「会话列表 / 搜索 / 回收站」实现（internal 扩展函数；公开入口见 ChatRepository.kt）。

// ── 会话列表 ──────────────────────────────────────────

internal fun ChatRepository.observeConversationsImpl(): Flow<List<ConversationEntity>> = conversations.observeAll()

internal suspend fun ChatRepository.memorySessionsImpl(currentId: String, limit: Int, titleChars: Int): List<MemorySession> =
    conversations.memorySessions(currentId, limit, titleChars)

internal suspend fun ChatRepository.memoryMessagesImpl(
    conversationId: String, maxDepth: Int, maxMessages: Int, maxChars: Int,
): List<MemoryMessage> = messages.memoryMessages(conversationId, maxDepth, maxMessages, maxChars)

/**
 * 观察**单个会话**。
 *
 * 存在的理由只有一个：让「标题」有唯一真相。
 * 顶栏、抽屉、对话设置里的名称框都从这一列读，谁改了都从库流回来。
 */
internal fun ChatRepository.observeConversationImpl(id: String): Flow<ConversationEntity?> = conversations.observeById(id)

/** 时间上下文用：上一条已完成消息的时间（见 docs/43 §53.5）。 */
internal suspend fun ChatRepository.lastMessageAtBeforeImpl(
    conversationId: String,
    beforeMillis: Long,
    excludeId: String,
): Long? = messages.lastMessageAtBefore(conversationId, beforeMillis, excludeId)

/** 时间上下文用：会话创建时间；会话不存在时返回 null。 */
internal suspend fun ChatRepository.conversationCreatedAtImpl(id: String): Long? = conversations.findById(id)?.createdAt

/** Full-text search across titles and message bodies, optionally including inactive branches. */
internal fun ChatRepository.searchConversationsImpl(
    query: String,
    limit: Int = Int.MAX_VALUE,
    includeInactiveBranches: Boolean = false,
    includeReasoning: Boolean = false,
): Flow<List<ConversationSearchHit>> {
    val keyword = query.trim()
    return conversations.search(
        query = keyword,
        pattern = likePattern(keyword),
        includeInactiveBranches = includeInactiveBranches,
        limit = limit,
        includeReasoning = includeReasoning,
    )
}

/** 给 LIKE 的 %、_、! 转义；SQL 侧统一 `ESCAPE '!'`。 */
internal fun ChatRepository.likePattern(query: String): String = buildString {
    append('%')
    for (ch in query) {
        if (ch == '!' || ch == '%' || ch == '_') append('!')
        append(ch)
    }
    append('%')
}

internal fun ChatRepository.observePresetsImpl(): Flow<List<Preset>> = presets.observeAll().map { list -> list.map { it.toUi() } }

internal suspend fun ChatRepository.createConversationImpl(
    mode: ConversationMode,
    provider: String,
    model: String,
    systemPrompt: String? = null,
    enabledPresetIds: List<String> = emptyList(),
    agentSession: String? = null,
    title: String = Res.get(R.string.conversation_default_title),
    memoryEnabled: Boolean = true,
): String = db.withTransaction {
    val now = System.currentTimeMillis()
    val id = UUID.randomUUID().toString()
    // P2-10: title trim + blank→host-localized default and systemPrompt trim/blank→null
    // live in Rust `conversation_title::create_plan`; this is decode-only.
    val createPlan = apiProfileJson.decodeFromString<ConversationCreatePlan>(
        conversationCreatePlan(title, Res.get(R.string.conversation_default_title), systemPrompt),
    )
    conversations.upsert(
        ConversationEntity(
            id = id,
            title = createPlan.title,
            mode = mode.toStorage(),
            provider = provider,
            model = model,
            systemPrompt = createPlan.systemPrompt,
            memoryEnabled = memoryEnabled,
            // The frozen tool contract must be persisted with the row; otherwise the
            // first open comes back with null and the conversation silently unfreezes.
            agentSession = agentSession,
            createdAt = now,
            updatedAt = now,
        ),
    )
    writePresetLinks(id, enabledPresetIds)
    id
}

/** Wire reply of `conversationCreatePlan` (P2-10); the host stores fields verbatim. */
@Serializable
private data class ConversationCreatePlan(
    val title: String,
    val systemPrompt: String? = null,
)

/**
 * 写入会话级设置：补充提示词 + 挂载的预设。
 *
 * ⚠️ 这两项**属于会话，不属于全局设置**。先前只在建会话那一刻写一次，
 * 之后在 ⚙ 面板里改了就不作数 —— 切走再切回来会退回旧值，
 * 预设更是从来没被写进去过（`openConversation` 也从不读它）。
 */
internal suspend fun ChatRepository.setConversationSettingsImpl(
    conversationId: String,
    systemPrompt: String,
    enabledPresetIds: List<String>,
) = db.withTransaction {
    conversations.setSystemPrompt(
        conversationId,
        systemPrompt.trim().takeIf { it.isNotBlank() },
    )
    writePresetLinks(conversationId, enabledPresetIds)
}

/** 该会话挂载的预设 id，按拼接顺序。 */
internal suspend fun ChatRepository.getEnabledPresetIdsImpl(conversationId: String): List<String> =
    conversationPresets.getFor(conversationId)
        .filter { it.enabled }
        .map { it.presetId }

/** 预设挂载关系：**先清后写**，`sortOrder` 即拼接顺序。 */
internal suspend fun ChatRepository.writePresetLinks(conversationId: String, presetIds: List<String>) {
    conversationPresets.clear(conversationId)
    if (presetIds.isEmpty()) return
    conversationPresets.upsertAll(
        presetIds.mapIndexed { index, presetId ->
            ConversationPresetEntity(
                conversationId = conversationId,
                presetId = presetId,
                sortOrder = index,
                enabled = true,
            )
        },
    )
}

internal fun ChatRepository.observeConversationWallpaperImpl(id: String): Flow<ConversationWallpaper?> =
    conversations.observeWallpaper(id).distinctUntilChanged().map(ConversationWallpaper::decode)

internal suspend fun ChatRepository.saveConversationWallpaperImpl(id: String, wallpaper: ConversationWallpaper?) {
    if (conversations.setWallpaper(id, wallpaper?.encode()) != 1) {
        throw java.io.IOException("Conversation is no longer available")
    }
}

internal suspend fun ChatRepository.findConversationImpl(id: String): ConversationEntity? = conversations.findById(id)

internal suspend fun ChatRepository.setConversationMemoryEnabledImpl(id: String, enabled: Boolean) =
    conversations.setMemoryEnabled(id, enabled)

/** 重建工具契约（G12）：持久化新快照；返回是否命中会话行（会话已删时为 false）。 */
internal suspend fun ChatRepository.setConversationAgentSessionImpl(id: String, agentSession: String): Boolean =
    conversations.setAgentSession(id, agentSession) == 1

internal suspend fun ChatRepository.revealSearchMessageImpl(conversationId: String, messageId: String): Boolean = db.withTransaction {
    val path = MessageTree.ancestry(MessageTree.navigable(messages.getLightFor(conversationId)), messageId)
    if (path.lastOrNull()?.let { it.id == messageId && it.visible } != true) {
        return@withTransaction false
    }
    path.forEach { messages.activate(it.id, conversationId, it.parentId) }
    true
}

internal suspend fun ChatRepository.renameConversationImpl(id: String, title: String) =
    conversations.rename(
        id,
        title.trim().ifBlank { Res.get(R.string.conversation_default_title) },
        System.currentTimeMillis(),
    )

internal suspend fun ChatRepository.setPinnedImpl(id: String, pinned: Boolean) =
    conversations.setPinned(id, pinned, if (pinned) System.currentTimeMillis() else null)

/**
 * 删除会话 = **移入回收站**（软删除）。
 *
 * 与 [deleteConversations] 的区别：不碰消息 / 附件 / 引用表 —— 恢复时要原样回来。
 * 真删交给 [purgeExpiredTrash]（15 天）或回收站里的「彻底删除」。
 */
internal suspend fun ChatRepository.trashConversationsImpl(ids: List<String>) {
    if (ids.isEmpty()) return
    db.withTransaction { conversations.moveToTrash(ids, System.currentTimeMillis()) }
}

/** 从回收站恢复（清掉 deletedAt）。 */
internal suspend fun ChatRepository.restoreConversationsImpl(ids: List<String>) {
    if (ids.isEmpty()) return
    db.withTransaction { conversations.restoreFromTrash(ids) }
}

/** 回收站列表（Flow）。 */
internal fun ChatRepository.observeTrashImpl(): Flow<List<ConversationEntity>> = conversations.observeTrash()

/**
 * 回收站超过 [TRASH_RETENTION_DAYS] 天的会话真删，连同附件与草稿。
 *
 * 在 App 启动时跑一次即可：15 天粒度不需要后台定时器，
 * 而 WorkManager 为一个纯本地清理引入一整个依赖也不值。
 *
 * @return 被清理的会话数
 */
internal suspend fun ChatRepository.purgeExpiredTrashImpl(now: Long = System.currentTimeMillis()): Int {
    val threshold = now - TRASH_RETENTION_DAYS * 24L * 60 * 60 * 1000
    val expired = runCatching { conversations.expiredTrashIds(threshold) }.getOrDefault(emptyList())
    if (expired.isEmpty()) return 0
    // 复用真删逻辑：附件引用、草稿、压缩检查点一次清干净
    deleteConversations(expired)
    return expired.size
}
