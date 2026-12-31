package com.simplechat.app.ui.chat

import com.simplechat.app.db.CompactionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 请求序列的筛选规则。
 *
 * 输入是**已经走好的活跃路径**（顺序由 `MessageTree.activePath` 保证，
 * 见 `MessageTreeTest`），这里只负责挑哪些发出去。
 *
 * 这一层错了只会表现为"模型答非所问"，从现象上几乎不可能定位，
 * 所以把规则钉死。
 */
class RequestOrderingTest {

    @Test
    fun `model switch notice compares against last completed assistant`() {
        val path = listOf(
            msg("u1", "", MessageRole.USER, "question"),
            msg("a1", "u1", MessageRole.ASSISTANT, "Flash answer").copy(model = "deepseek-flash"),
            msg("u2", "a1", MessageRole.USER, "follow up"),
            msg("a2", "u2", MessageRole.ASSISTANT, "", MessageStatus.STREAMING).copy(model = "deepseek-v4-pro"),
        )
        assertEquals("deepseek-flash", modelSwitchedFrom(path, "deepseek-v4-pro"))
        assertEquals(null, modelSwitchedFrom(path, "deepseek-flash"))
    }

    @Test
    fun `compaction with blank historical replies must retain the newly sent user message`() {
        val path = listOf(
            msg("u1", "", MessageRole.USER, "old question"),
            msg("a1", "u1", MessageRole.ASSISTANT, ""),
            msg("u2", "a1", MessageRole.USER, "old followup"),
            msg("a2", "u2", MessageRole.ASSISTANT, "old response"),
            msg("u3", "a2", MessageRole.USER, "1"),
            msg("a3", "u3", MessageRole.ASSISTANT, "", MessageStatus.STREAMING),
        )
        val outgoing = orderedOutgoingMessages(path, compaction("a2"))
        assertEquals(listOf("u3"), outgoing.map { it.id })
        val request = buildAnthropicRequest("model", "summary", outgoing, false, false, false, null)
        assertTrue(request.messages.any { it.role == "user" })
    }

    @Test
    fun `summary from another branch is not included in request context`() {
        assertEquals(null, validCompaction(chain(4), compaction("other-branch")))
    }

    @Test
    fun `withheld search notice is never sent or used as previous model`() {
        val path = listOf(
            msg("u1", "", MessageRole.USER, "搜一下"),
            msg("a1", "u1", MessageRole.ASSISTANT, "真实回答").copy(
                model = "deepseek-flash",
                stopReason = "end_turn",
            ),
            msg("guard", "a1", MessageRole.ASSISTANT, "本轮已成功联网搜索，结果和来源显示在上方，但模型给出了“无法搜索”的矛盾说明。").copy(
                model = "deepseek-v4-pro",
                stopReason = com.simplechat.app.net.SEARCH_CONTRADICTION_STOP_REASON,
            ),
            msg("u2", "guard", MessageRole.USER, "继续"),
        )
        assertEquals(listOf("u1", "a1", "u2"), orderedOutgoingMessages(path, null).map { it.id })
        assertEquals("deepseek-flash", modelSwitchedFrom(path, "deepseek-v4-pro"))
        assertTrue(compactionCandidates(path, null).none { it.id == "guard" })
    }

    @Test
    fun `legacy withheld notice without marker is still excluded from history`() {
        val legacy = msg(
            "guard",
            "a1",
            MessageRole.ASSISTANT,
            "Web search succeeded this turn; results and sources are shown above, but the model incorrectly claimed it could not search.",
        )
        val path = listOf(
            msg("u1", "", MessageRole.USER, "question"),
            msg("a1", "u1", MessageRole.ASSISTANT, "answer"),
            legacy,
            msg("u2", "guard", MessageRole.USER, "follow up"),
        )
        assertEquals(listOf("u1", "a1", "u2"), orderedOutgoingMessages(path, null).map { it.id })
    }

    private fun msg(
        id: String,
        parentId: String,
        role: MessageRole,
        content: String,
        status: MessageStatus = MessageStatus.DONE,
        attachments: List<com.simplechat.app.data.Attachment> = emptyList(),
    ) = UiMessage(
        id = id,
        role = role,
        content = content,
        attachments = attachments,
        parentId = parentId,
        status = status,
    )

    /**
     * 只挂附件、没打字的用户消息**不能被丢掉**。
     *
     * 这是真实用法："丢一张图进来说『你看看这个』"。
     * 按 `content.isNotBlank()` 过滤会把它整条删掉，请求里只剩一串 assistant，
     * 服务端直接回 `Empty input messages` —— 现象是"发了消息但 AI 报错"。
     */
    @Test
    fun `user message with only attachments is kept`() {
        val path = listOf(
            msg(
                id = "u1",
                parentId = "",
                role = MessageRole.USER,
                content = "",
                attachments = listOf(
                    com.simplechat.app.data.Attachment(
                        kind = com.simplechat.app.data.Attachment.Kind.IMAGE,
                        name = "a.png",
                        data = "AAAA",
                    ),
                ),
            ),
        )

        assertEquals(listOf("u1"), orderedOutgoingMessages(path, null).map { it.id })
    }

    /** 页脚消息：既没正文也没附件 —— 这才该被丢掉。 */
    @Test
    fun `empty message without attachments is dropped`() {
        val path = listOf(
            msg("u1", "", MessageRole.USER, "你好"),
            msg("a1", "u1", MessageRole.ASSISTANT, "   "),
        )

        assertEquals(listOf("u1"), orderedOutgoingMessages(path, null).map { it.id })
    }

    /** 一条正常的 u/a 交替路径。 */
    private fun chain(n: Int): List<UiMessage> {
        val out = mutableListOf<UiMessage>()
        var parent = ""
        repeat(n) { index ->
            val id = "m$index"
            out += msg(
                id = id,
                parentId = parent,
                role = if (index % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT,
                content = "c$index",
            )
            parent = id
        }
        return out
    }

    private fun List<UiMessage>.contents() = map { it.content }

    @Test
    fun `keeps path order as given`() {
        val path = chain(4)

        assertEquals(
            listOf("c0", "c1", "c2", "c3"),
            orderedOutgoingMessages(path, null).contents(),
        )
    }

    @Test
    fun `drops the streaming placeholder`() {
        val path = listOf(
            msg("u1", "", MessageRole.USER, "a"),
            msg("a1", "u1", MessageRole.ASSISTANT, "", MessageStatus.STREAMING),
        )

        assertEquals(listOf("a"), orderedOutgoingMessages(path, null).contents())
    }

    @Test
    fun `drops blank content`() {
        // 重新生成失败会留下空的 active 版本，不该把这一轮发出去
        val path = listOf(
            msg("u1", "", MessageRole.USER, "a"),
            msg("a1", "u1", MessageRole.ASSISTANT, "   "),
            msg("u2", "a1", MessageRole.USER, "b"),
        )

        assertEquals(listOf("a", "b"), orderedOutgoingMessages(path, null).contents())
    }

    @Test
    fun `never starts with an assistant message`() {
        val path = listOf(
            msg("a0", "", MessageRole.ASSISTANT, "orphan"),
            msg("u1", "a0", MessageRole.USER, "a"),
            msg("a1", "u1", MessageRole.ASSISTANT, "b"),
        )

        val result = orderedOutgoingMessages(path, null)

        assertEquals(MessageRole.USER, result.first().role)
        assertEquals(listOf("a", "b"), result.contents())
    }

    @Test
    fun `returns empty when there is no user message at all`() {
        val path = listOf(msg("a0", "", MessageRole.ASSISTANT, "orphan"))

        assertTrue(orderedOutgoingMessages(path, null).isEmpty())
    }

    @Test
    fun `compaction drops everything up to and including the covered node`() {
        val path = chain(6)

        assertEquals(
            listOf("c4", "c5"),
            orderedOutgoingMessages(path, compaction("m3")).contents(),
        )
    }

    @Test
    fun `compaction covering the whole path leaves only the user guard result`() {
        val path = chain(4)

        // 覆盖到 m2，剩 m3（assistant）→ 首条不是 user → 全丢
        assertTrue(orderedOutgoingMessages(path, compaction("m2")).isEmpty())
    }

    @Test
    fun `editing any message covered by compaction invalidates its summary`() {
        val path = chain(6)
        val summary = compaction("m3")

        assertTrue(compactionInvalidatedByEdit(path, summary, "m1"))
        assertTrue(compactionInvalidatedByEdit(path, summary, "m3"))
        assertTrue(!compactionInvalidatedByEdit(path, summary, "m4"))
        assertTrue(!compactionInvalidatedByEdit(path, compaction("other-branch"), "m1"))
    }

    @Test
    fun `stale compaction from another branch is ignored`() {
        // 摘要是别的分支留下的（那个 id 不在当前路径上）→ 不该白丢一半上下文
        val path = chain(6)

        assertEquals(
            path.contents(),
            orderedOutgoingMessages(path, compaction("不存在的消息")).contents(),
        )
    }

    /**
     * 空摘要不是压缩：否则覆盖范围内原文被丢掉、摘要又没内容可发，
     * 模型会静默失去整段上下文。必须退回全量发送。
     */
    @Test
    fun `blank summary never drops the messages it covers`() {
        val path = chain(6)
        val blank = compaction("m3").copy(summary = "   ")

        assertEquals(null, validCompaction(path, blank))
        assertEquals(path.contents(), orderedOutgoingMessages(path, blank).contents())
    }

    @Test
    fun `selectCompaction prefers the summary covering the most of the path`() {
        val path = chain(6)
        val near = compaction("m2")
        val far = compaction("m4").copy(id = "c2", updatedAt = 10)

        assertEquals(far, selectCompaction(path, listOf(near, far)))
    }

    @Test
    fun `selectCompaction ignores summaries from other branches or with blank bodies`() {
        val path = chain(6)

        assertEquals(null, selectCompaction(path, listOf(compaction("missing"))))
        assertEquals(
            null,
            selectCompaction(path, listOf(compaction("m3").copy(summary = ""))),
        )
    }

    @Test
    fun `selectCompaction breaks ties by most recently updated`() {
        val path = chain(6)
        val older = compaction("m4").copy(id = "old", updatedAt = 1)
        val newer = compaction("m4").copy(id = "new", updatedAt = 2)

        assertEquals(newer, selectCompaction(path, listOf(older, newer)))
    }

    private fun compaction(throughId: String) = CompactionEntity(
        id = "c1",
        conversationId = "conv",
        throughMessageId = throughId,
        summary = "前情提要",
        createdAt = 0,
        updatedAt = 0,
    )
}
