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
interface DraftDao {

    @Query("SELECT * FROM drafts WHERE conversationId = :key")
    suspend fun find(key: String): DraftEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(draft: DraftEntity)

    /** 空草稿不占行 —— 删掉，别留一堆空壳（§4.2）。 */
    @Query("DELETE FROM drafts WHERE conversationId = :key")
    suspend fun clear(key: String)

    /** 会话被删时同步清掉它的草稿。 */
    @Query("DELETE FROM drafts WHERE conversationId IN (:keys)")
    suspend fun clearAll(keys: List<String>)

    /** 「删除所有对话」连草稿一起清 —— 留着就是没人读的死数据。 */
    @Query("DELETE FROM drafts")
    suspend fun clearEverything()

    /** 验收 / 诊断用。 */
    @Query("SELECT COUNT(*) FROM drafts")
    suspend fun count(): Int
}

/**
 * 落盘图片的引用表（见 [AttachmentRefEntity]）。
 *
 * 只有三件事：登记、按会话查、按会话删。**刻意不做"全表 JOIN 消息"** ——
 * 那是为了避开 messages.attachments 那列大 JSON。
 */

@Dao
interface AttachmentRefDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(refs: List<AttachmentRefEntity>)

    @Query("SELECT path FROM attachment_refs WHERE conversationId = :conversationId")
    suspend fun pathsOf(conversationId: String): List<String>

    @Query("SELECT DISTINCT path FROM attachment_refs")
    suspend fun allPaths(): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM attachment_refs WHERE path = :path)")
    suspend fun containsPath(path: String): Boolean

    @Query("""
        DELETE FROM attachment_refs WHERE conversationId = :conversationId AND path = :path
        AND NOT EXISTS(SELECT 1 FROM messages WHERE conversationId = :conversationId
            AND instr(attachments, '"' || :path || '"') > 0)
    """)
    suspend fun removeIfUnused(conversationId: String, path: String)

    @Query("DELETE FROM attachment_refs WHERE conversationId = :conversationId")
    suspend fun clear(conversationId: String)

    @Query("DELETE FROM attachment_refs WHERE conversationId IN (:ids)")
    suspend fun clearAll(ids: List<String>)

    @Query("DELETE FROM attachment_refs")
    suspend fun clearEverything()
}


/** 全库累计用量投影（见 [MessageDao.usageTotals]）。 */
data class UsageTotals(
    /** 有服务端用量回报的回复条数。 */
    val replies: Int,
    val promptTokens: Int,
    val completionTokens: Int,
    val cacheHitTokens: Int,
)


/** Local date and reported input plus output tokens. */
data class DailyUsage(val day: String, val tokens: Long)
