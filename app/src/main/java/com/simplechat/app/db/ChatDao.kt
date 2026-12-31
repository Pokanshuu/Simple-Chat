package com.simplechat.app.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow



@Dao
interface ConversationDao {

    /** 列表页主查询：置顶优先，其次按最近更新。**排除回收站**。 */
    @Query(
        """
        SELECT * FROM conversations
        WHERE deletedAt IS NULL
        ORDER BY pinned DESC,
                 CASE WHEN pinned THEN pinnedAt ELSE updatedAt END DESC
        """,
    )
    fun observeAll(): Flow<List<ConversationEntity>>

    /** 回收站列表：最近删的在前。 */
    @Query("SELECT * FROM conversations WHERE deletedAt IS NOT NULL ORDER BY deletedAt DESC")
    fun observeTrash(): Flow<List<ConversationEntity>>

    /** 软删除：打标记，消息与附件原样留着（恢复要用）。 */
    @Query("UPDATE conversations SET deletedAt = :at WHERE id IN (:ids)")
    suspend fun moveToTrash(ids: List<String>, at: Long)

    /** 从回收站恢复。 */
    @Query("UPDATE conversations SET deletedAt = NULL WHERE id IN (:ids)")
    suspend fun restoreFromTrash(ids: List<String>)

    /** 回收站里超过阈值的会话 id（用于真删 + 清附件）。 */
    @Query("SELECT id FROM conversations WHERE deletedAt IS NOT NULL AND deletedAt < :before")
    suspend fun expiredTrashIds(before: Long): List<String>

    /** 清空回收站（真删）。 */
    @Query("DELETE FROM conversations WHERE deletedAt IS NOT NULL AND deletedAt < :before")
    suspend fun purgeTrashBefore(before: Long): Int

    @Query(
        """
        SELECT id, substr(title, 1, :titleChars) AS title, updatedAt
        FROM conversations WHERE id != :currentId AND memoryEnabled = 1 AND deletedAt IS NULL
            AND EXISTS (SELECT 1 FROM conversations WHERE id = :currentId AND memoryEnabled = 1)
        ORDER BY updatedAt DESC, id ASC LIMIT :limit
        """,
    )
    suspend fun memorySessions(currentId: String, limit: Int, titleChars: Int): List<MemorySession>

    @Query("UPDATE conversations SET memoryEnabled = :enabled WHERE id = :id")
    suspend fun setMemoryEnabled(id: String, enabled: Boolean)

    /** 重建工具契约（G12）：只更新快照列，不动其它会话设置；返回命中行数。 */
    @Query("UPDATE conversations SET agentSession = :agentSession WHERE id = :id")
    suspend fun setAgentSession(id: String, agentSession: String?): Int

    /**
     * One bounded preview per matching message; title-only hits remain visible.
     *
     * 先在子查询里只按命中条件排序取前 [limit] 条（只带会话/消息 id），再回表算
     * snippet、版本数、收藏标记。否则 ORDER BY 的临时排序会把**每一条命中**的
     * substr/lower 和三个相关子查询都算一遍 —— 几千个会话、几十万条消息时，
     * "我的" 这种高频词会让搜索停在"加载中"许久。
     *
     * 匹配改用 LIKE ... ESCAPE（SQLite 默认对 ASCII 大小写不敏感），不再对
     * 每条消息做 lower(content) 拷贝；特殊字符由仓库层转义后传入 [pattern]。
     */
    @Query(
        """
        SELECT c.*,
            CASE WHEN m.id IS NULL THEN NULL
                 WHEN instr(lower(m.content), lower(:query)) > 0 THEN
                    substr(m.content, max(1, instr(lower(m.content), lower(:query)) - 60), max(180, length(:query) + 120))
                 ELSE substr(m.reasoning, max(1, instr(lower(m.reasoning), lower(:query)) - 60), max(180, length(:query) + 120))
            END AS snippet,
            CASE WHEN m.id IS NOT NULL AND instr(lower(m.content), lower(:query)) = 0
                THEN 1 ELSE 0 END AS reasoningMatch,
            m.id AS messageId, m.role AS messageRole, m.createdAt AS messageCreatedAt,
            CASE WHEN m.id IS NOT NULL THEN
                (SELECT count(*) FROM messages sibling WHERE sibling.conversationId = m.conversationId
                 AND sibling.parentId = m.parentId AND sibling.variantIndex < m.variantIndex)
            END AS variantIndex,
            CASE WHEN m.id IS NULL THEN 0 ELSE
                (SELECT count(*) FROM messages sibling WHERE sibling.conversationId = m.conversationId
                 AND sibling.parentId = m.parentId)
            END AS variantCount,
            CASE WHEN m.id IS NOT NULL AND EXISTS(
                SELECT 1 FROM favorites favorite WHERE favorite.messageId = m.id
            ) THEN 1 ELSE 0 END AS messageFavorited
        FROM (
            SELECT c.id AS matchedConversationId, m.id AS matchedMessageId
            FROM conversations c
            LEFT JOIN messages m ON m.conversationId = c.id AND m.trashedAt IS NULL AND m.isDeletedNode = 0
                AND (m.content LIKE :pattern ESCAPE '!'
                     OR (:includeReasoning AND m.reasoning LIKE :pattern ESCAPE '!'))
                AND (:includeInactiveBranches OR m.active = 1)
            WHERE c.deletedAt IS NULL AND length(:query) > 0
                AND (m.id IS NOT NULL OR c.title LIKE :pattern ESCAPE '!')
            ORDER BY c.pinned DESC,
                     CASE WHEN c.pinned THEN c.pinnedAt ELSE c.updatedAt END DESC,
                     c.id ASC, m.createdAt DESC, m.id ASC
            LIMIT :limit
        ) top
        JOIN conversations c ON c.id = top.matchedConversationId
        LEFT JOIN messages m ON m.id = top.matchedMessageId
        ORDER BY c.pinned DESC,
                 CASE WHEN c.pinned THEN c.pinnedAt ELSE c.updatedAt END DESC,
                 c.id ASC, m.createdAt DESC, m.id ASC
        """,
    )
    fun search(
        query: String,
        pattern: String,
        includeInactiveBranches: Boolean = false,
        limit: Int = Int.MAX_VALUE,
        includeReasoning: Boolean = false,
    ): Flow<List<ConversationSearchHit>>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun findById(id: String): ConversationEntity?

    @Query("SELECT * FROM conversations WHERE id = :id")
    fun observeById(id: String): Flow<ConversationEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(conversation: ConversationEntity)

    @Query("UPDATE conversations SET title = :title, updatedAt = :now WHERE id = :id")
    suspend fun rename(id: String, title: String, now: Long)

    @Query("SELECT wallpaperOverride FROM conversations WHERE id = :id")
    fun observeWallpaper(id: String): Flow<String?>

    @Query("UPDATE conversations SET wallpaperOverride = :value WHERE id = :id AND deletedAt IS NULL")
    suspend fun setWallpaper(id: String, value: String?): Int

    @Query("SELECT wallpaperOverride FROM conversations WHERE id IN (:ids) AND wallpaperOverride IS NOT NULL")
    suspend fun wallpaperOverrides(ids: List<String>): List<String>

    @Query("SELECT wallpaperOverride FROM conversations WHERE wallpaperOverride IS NOT NULL")
    suspend fun allWallpaperOverrides(): List<String>

    @Query("UPDATE conversations SET pinned = :pinned, pinnedAt = :pinnedAt WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean, pinnedAt: Long?)

    /** 会话补充提示词。挂载的预设另存于 `conversation_presets`。 */
    @Query("UPDATE conversations SET systemPrompt = :systemPrompt WHERE id = :id")
    suspend fun setSystemPrompt(id: String, systemPrompt: String?)

    @Query("UPDATE conversations SET updatedAt = :now WHERE id = :id")
    suspend fun touch(id: String, now: Long)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM conversations WHERE id IN (:ids)")
    suspend fun deleteAll(ids: List<String>)

    @Query("SELECT COUNT(*) FROM conversations")
    suspend fun count(): Int

    /** 导出用：全量（含未激活的历史版本）。 */
    @Query("SELECT * FROM conversations ORDER BY createdAt ASC")
    suspend fun getAllRaw(): List<ConversationEntity>

    /** 全部标题。「从这里新建对话」生成副本名时用来去重。 */
    @Query("SELECT title FROM conversations")
    suspend fun allTitles(): List<String>

    @Query("SELECT id FROM conversations WHERE id = :id")
    suspend fun findExistingId(id: String): String?

    /**
     * 按**标题**找 id —— 导入时判定"同名"用。
     *
     * 为什么同名要靠标题而不是 id：同一条会话换个设备、或者隔一次导出，id 就变了，
     * 而标题是用户认得出的那个"同一个对话"。
     */
    @Query("SELECT id FROM conversations WHERE title = :title ORDER BY createdAt ASC LIMIT 1")
    suspend fun findIdByTitle(title: String): String?

    /** 导入（覆盖模式）用。会话删除会级联清掉消息 / 预设挂载 / 摘要。 */
    @Query("DELETE FROM conversations")
    suspend fun deleteEverything()
}


/**
 * 一条消息的**骨架**（见 `MessageDao.getLightFor`）。
 *
 * 刻意只有这几列：判断"当前分支是哪条"不需要正文与附件。
 */

data class MessageLight(
    val id: String,
    val parentId: String,
    val variantIndex: Int,
    val active: Boolean,
    val role: String,
    val status: String,
    val createdAt: Long,
    val versionGroup: String? = null,
    val trashedAt: Long? = null,
    val trashOperationId: String? = null,
    val isDeletedNode: Boolean = false,
) {
    val visible: Boolean get() = trashedAt == null && !isDeletedNode
    val groupKey: String get() = versionGroup ?: parentId
}


data class TrashedMessage(
    val conversationId: String,
    val title: String,
    val operationId: String,
    val groupKey: String,
    val deletedAt: Long,
    val role: String,
    val preview: String,
    val versions: Int,
)


data class MemorySession(val id: String, val title: String, val updatedAt: Long)


data class MemoryMessage(val role: String, val content: String)


/**
 * 搜索命中：会话 + 命中的那条消息正文。
 *
 * [snippet] 为 null 表示只有**标题**命中，没有正文片段可显示。
 */

data class ConversationSearchHit(
    @Embedded val conversation: ConversationEntity,
    val snippet: String?,
    val messageId: String? = null,
    val messageRole: String? = null,
    val messageCreatedAt: Long? = null,
    val variantIndex: Int? = null,
    val variantCount: Int = 0,
    val reasoningMatch: Boolean = false,
    val messageFavorited: Boolean = false,
)


/** Bounded fields for lossless export of messages larger than CursorWindow. */
data class MessageTextChunk(
    val content: ByteArray?,
    val attachments: ByteArray?,
    val reasoning: ByteArray?,
    val timeline: ByteArray?,
    val errorMessage: ByteArray?,
    val attachmentsPresent: Boolean = false,
    val reasoningPresent: Boolean = false,
    val timelinePresent: Boolean = false,
    val errorPresent: Boolean = false,
)
