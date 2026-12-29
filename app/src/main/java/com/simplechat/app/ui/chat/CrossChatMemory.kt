package com.simplechat.app.ui.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 跨对话记忆：从**其它会话**里检索与当前提问相关的片段，拼成一段可注入的参考文本。
 *
 * 词元化、回忆意图门槛、会话索引、IDF/最近度排序、兜底与片段拼装归 Rust
 * `cross_chat_memory::Session`；Kotlin 只负责协程加载/超时/取消、每会话时间标签
 * 和结果映射。
 */
object CrossChatMemory {

    private const val MAX_SCAN_MS = 220L
    private const val MAX_SESSION_LOAD_MS = 750L
    internal const val MAX_SCAN_SESSIONS = 50
    internal const val MAX_DEPTH = 4096
    internal const val MAX_MESSAGES = 80
    internal const val MAX_BODY_CHARS = 1200
    internal const val MAX_TITLE_CHARS = 120

    /** 一个候选会话的引用信息。 */
    data class SessionRef(val id: String, val title: String, val updatedAt: Long)

    data class Message(val role: String, val content: String)

    /** 一次检索的统计；[text] 为空表示没有注入。 */
    data class Result(
        val text: String,
        val queryTokens: Int = 0,
        val candidates: Int = 0,
        val picked: Int = 0,
        val fallback: Boolean = false,
        /** 没注入时的原因：ok / disabled / empty-query / no-candidates / no-history / no-match / truncated。 */
        val reason: String = "ok",
    ) {
        val injected: Boolean get() = text.isNotEmpty()
    }

    /**
     * 生成要注入的记忆文本；没有可用记忆时返回空 [Result]。
     *
     * [loadMessages] 负责按会话 id 取消息（调用方传入，避免本对象依赖仓库层）。
     */
    suspend fun build(
        query: String,
        currentConversationId: String,
        limit: Int,
        sessions: List<SessionRef>,
        loadMessages: suspend (String) -> List<Message>,
        scanMillis: Long = MAX_SCAN_MS,
    ): Result {
        val session = CrossChatMemorySession(query, limit)
        try {
            val plan = session.plan()
            plan.earlyResult?.let { return it }
            val candidates = sessions
                .asSequence()
                .filter { it.id != currentConversationId }
                .take(MAX_SCAN_SESSIONS)
                .toList()
            if (candidates.isEmpty()) {
                return Result("", plan.queryTokens, 0, reason = "no-candidates")
            }
            val started = System.nanoTime()
            var budgetHit = false
            for (ref in candidates) {
                currentCoroutineContext().ensureActive()
                val remaining = scanMillis - (System.nanoTime() - started) / 1_000_000
                if (remaining <= 0) {
                    budgetHit = true
                    break
                }
                val loaded = try {
                    // A single bounded batch may finish after the soft limit. Keep its hits.
                    withTimeoutOrNull(MAX_SESSION_LOAD_MS) { loadMessages(ref.id) }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    continue
                }
                if (loaded == null) {
                    budgetHit = true
                    break
                }
                session.add(ref, loaded, formatTime(ref.updatedAt))
            }
            return session.finish(candidates.size, budgetHit, System.currentTimeMillis())
        } finally {
            session.close()
        }
    }

    /** 中英混合分词：英文/数字按词，中文按单字 + 相邻双字，过滤停用词。 */
    internal fun tokenize(text: String, filter: Set<String>? = null): MutableSet<String> =
        tokenizeCrossChatMemory(text, filter)

    private fun formatTime(timestamp: Long): String =
        SimpleDateFormat("yyyy/M/d HH:mm", Locale.ROOT).format(Date(timestamp))
}
