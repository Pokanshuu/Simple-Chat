package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 多选删除的展开规则（见 `deletionMessageIds`）。
 *
 * 核心不变量：**删掉提问就必须连它的回复一起删**，否则会在时间线上留下
 * 一条没有提问的 AI 回复；只删回复则允许，用来清掉不满意的回答。
 */
class MessageDeletionTest {
    private fun user(id: String) = UiMessage(id = id, role = MessageRole.USER, content = "问-$id")
    private fun reply(id: String) = UiMessage(id = id, role = MessageRole.ASSISTANT, content = "答-$id")

    @Test
    fun `deleting a prompt brings the whole exchange`() {
        val messages = listOf(user("u1"), reply("a1"), user("u2"), reply("a2"))
        assertEquals(setOf("u1", "a1"), deletionMessageIds(messages, setOf("u1")))
    }

    @Test
    fun `deleting a reply alone keeps the prompt`() {
        val messages = listOf(user("u1"), reply("a1"), user("u2"), reply("a2"))
        assertEquals(setOf("a1"), deletionMessageIds(messages, setOf("a1")))
    }

    @Test
    fun `selecting both sides of an exchange does not duplicate ids`() {
        val messages = listOf(user("u1"), reply("a1"))
        assertEquals(setOf("u1", "a1"), deletionMessageIds(messages, setOf("u1", "a1")))
    }

    @Test
    fun `consecutive assistant replies are treated as separate exchanges`() {
        // 原始数据里同一轮可能有多条 AI 消息；但可见列表里"两条助手消息相邻"更常见的来源是
        // 中间的提问被删掉了（分享 bug 的根因）。现在孤儿回复各自成组：
        val messages = listOf(user("u1"), reply("a1"), reply("a1b"), user("u2"), reply("a2"))
        assertEquals(setOf("u1", "a1"), deletionMessageIds(messages, setOf("u1")))
        assertEquals(setOf("a1b"), deletionMessageIds(messages, setOf("a1b")))
    }

    @Test
    fun `orphan reply at the head of the list stands alone`() {
        // 历史数据里可能出现开头就是 AI 回复（提问已被删过）
        val messages = listOf(reply("a0"), user("u1"), reply("a1"))
        assertEquals(setOf("a0"), deletionMessageIds(messages, setOf("a0")))
        assertEquals(setOf("u1", "a1"), deletionMessageIds(messages, setOf("u1")))
    }

    @Test
    fun `empty selection deletes nothing`() {
        val messages = listOf(user("u1"), reply("a1"))
        assertEquals(emptySet<String>(), deletionMessageIds(messages, emptySet()))
    }
}
