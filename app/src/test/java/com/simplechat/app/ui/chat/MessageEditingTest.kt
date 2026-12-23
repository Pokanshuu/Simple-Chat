package com.simplechat.app.ui.chat

import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.ReplyBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 编辑回复时对**内容块时间线**的改写。
 *
 * 这一条连着两条通道的差异：OpenAI 通道只读 `content`，扩展通道的界面与请求都读
 * `timeline`。只改 `content` 的后果是"保存了却没变"（或者界面变了、发出去的还是旧的）——
 * 从现象上几乎不可能定位，所以把规则在这里钉死。
 */
class MessageEditingTest {

    private fun reply(
        reasoning: String? = null,
        seconds: Long? = null,
        timeline: List<ReplyBlock> = emptyList(),
    ) = UiMessage(
        id = "old-reply",
        role = MessageRole.ASSISTANT,
        content = "旧正文",
        reasoning = reasoning,
        reasoningSeconds = seconds,
        timeline = timeline,
    )

    @Test
    fun `沿用旧回复的时间线思考时文本签名时间原样复制并只读标记`() {
        val original = ReplyBlock.Thinking("先看题意", signature = "sig-old", startedAt = 100, endedAt = 900)
        val old = reply(timeline = listOf(original, ReplyBlock.Text("旧正文")))
        val carried = inheritedThinkingFrom(old)
        assertEquals(1, carried.size)
        assertEquals("先看题意" + InheritedThinkingSuffix, carried[0].thinking)
        assertEquals("sig-old", carried[0].signature)
        assertEquals(100L, carried[0].startedAt)
        assertEquals(900L, carried[0].endedAt)
        assertTrue(carried[0].inherited)
        // 不能改坏旧回复本身
        assertFalse((old.timeline.first() as ReplyBlock.Thinking).inherited)
    }

    @Test
    fun `旧回复只有reasoning字段时按原记秒数还原为沿用思考`() {
        val carried = inheritedThinkingFrom(reply(reasoning = "旧字段里的思考", seconds = 3))
        assertEquals(1, carried.size)
        assertEquals("旧字段里的思考" + InheritedThinkingSuffix, carried.single().thinking)
        assertNull(carried.single().signature)
        assertEquals(0L, carried.single().startedAt)
        assertEquals(3_000L, carried.single().endedAt)
        assertTrue(carried.single().inherited)
    }

    @Test
    fun `多段思考只在最后一段末尾加一次沿用标记且不改旧回复`() {
        val first = ReplyBlock.Thinking("第一段", signature = "s1", startedAt = 0, endedAt = 100)
        val second = ReplyBlock.Thinking("第二段", signature = "s2", startedAt = 100, endedAt = 200)
        val old = reply(timeline = listOf(first, ReplyBlock.ToolUse("t", "n", "k", "search", listOf("q")), second, ReplyBlock.Text("旧正文")))
        val carried = inheritedThinkingFrom(old)
        assertEquals(listOf("第一段", "第二段" + InheritedThinkingSuffix), carried.map { it.thinking })
        assertTrue(carried.all { it.inherited })
        assertEquals(listOf("s1", "s2"), carried.map { it.signature })
        assertEquals("第二段", (old.timeline[2] as ReplyBlock.Thinking).thinking)
        assertFalse((old.timeline[2] as ReplyBlock.Thinking).inherited)
    }

    @Test
    fun `修改并续写沿用编辑器当前的思维过程而不是旧文本`() {
        val original = reply(
            reasoning = "旧思考",
            timeline = listOf(ReplyBlock.Thinking("旧思考", signature = "old-signature", startedAt = 10, endedAt = 90)),
        )
        val editedText = "修改后思考"
        val carried = inheritedThinkingForEdit(original, editedText)
        assertEquals("修改后思考$InheritedThinkingSuffix", carried.single().thinking)
        assertNull(carried.single().signature)
        assertTrue(carried.single().inherited)
        assertEquals("旧思考", (original.timeline.single() as ReplyBlock.Thinking).thinking)
    }

    @Test
    fun `已经带沿用标记的旧链再次沿用时不重复追加`() {
        val marked = "旧思考" + InheritedThinkingSuffix
        val carried = inheritedThinkingFrom(reply(reasoning = marked, seconds = 2))
        assertEquals(marked, carried.single().thinking)
        assertEquals(marked, markInheritedThinking(marked))
        assertEquals("旧思考" + InheritedThinkingSuffix, markInheritedThinking("旧思考"))
    }

    @Test
    fun `没有思考或者不是AI回复时不沿用`() {
        assertTrue(inheritedThinkingFrom(null).isEmpty())
        assertTrue(inheritedThinkingFrom(reply(reasoning = "  ")).isEmpty())
        assertTrue(inheritedThinkingFrom(UiMessage(id = "u", role = MessageRole.USER, content = "问", reasoning = "不是回复")).isEmpty())
    }

    @Test
    fun `编辑用户消息修改并发送不沿用旧AI回复的思维链`() {
        // 被编辑的用户消息即使带有异常残留的思考字段，也不能作为 AI 链的来源。
        val editedUser = UiMessage(
            id = "edited-user-message",
            role = MessageRole.USER,
            content = "改过的问题",
            reasoning = "不是可沿用的 AI 思维",
            timeline = listOf(ReplyBlock.Thinking("用户消息里不应存在的思考")),
        )
        assertTrue(inheritedThinkingForEdit(editedUser, editedReasoning = null).isEmpty())
        assertTrue(inheritedThinkingForEdit(editedUser, editedReasoning = "也不存在可编辑的思维框").isEmpty())
    }

    @Test
    fun `编辑AI回复时未改动的思维链原样沿用，清空后不再沿用`() {
        val original = reply(
            reasoning = "原思考",
            timeline = listOf(
                ReplyBlock.Thinking("原思考", signature = "sig", startedAt = 10, endedAt = 90),
                ReplyBlock.Text("旧正文"),
            ),
        )
        val untouched = inheritedThinkingForEdit(original, editedReasoning = null)
        assertEquals("原思考$InheritedThinkingSuffix", untouched.single().thinking)
        assertEquals("sig", untouched.single().signature)
        assertTrue(untouched.single().inherited)

        val cleared = inheritedThinkingForEdit(original, editedReasoning = "")
        assertTrue(cleared.isEmpty())
    }

    @Test
    fun `沿用标记只在为true时写入时间线JSON`() {
        val normal = ReplyBlocks.encode(listOf(ReplyBlock.Thinking("普通", signature = "s")))!!
        val inherited = ReplyBlocks.encode(listOf(ReplyBlock.Thinking("沿用", signature = "s", inherited = true)))!!
        assertFalse(normal.contains("inherited"))
        assertTrue(inherited.contains("\"inherited\":true"))
        val decodedNormal = ReplyBlocks.decode(normal).single() as ReplyBlock.Thinking
        val decodedInherited = ReplyBlocks.decode(inherited).single() as ReplyBlock.Thinking
        assertFalse(decodedNormal.inherited)
        assertTrue(decodedInherited.inherited)
        assertEquals("沿用", decodedInherited.thinking)
    }

    @Test
    fun `普通编辑保存一律原地不续写`() {
        assertEquals(EditSaveMode.IN_PLACE, editSaveMode(requestedResend = false))
    }

    @Test
    fun `只有明确选择修改并续写或用户发送才走重发`() {
        assertEquals(EditSaveMode.RESEND, editSaveMode(requestedResend = true))
    }

    @Test
    fun `没有时间线的消息原样返回`() {
        assertEquals(emptyList<ReplyBlock>(), rewriteTimelineText(emptyList(), "新文字"))
    }

    @Test
    fun `只有一段正文时换成新文字`() {
        val timeline = listOf(ReplyBlock.Text("旧文字"))
        assertEquals(listOf(ReplyBlock.Text("新文字")), rewriteTimelineText(timeline, "新文字"))
    }

    @Test
    fun `思考块保留，多段正文合并成一段并落在第一段的位置`() {
        val timeline = listOf(
            ReplyBlock.Thinking("想过", signature = "sig"),
            ReplyBlock.Text("第一段"),
            ReplyBlock.Text("第二段"),
        )
        val out = rewriteTimelineText(timeline, "改过的正文")
        assertEquals(2, out.size)
        assertTrue(out[0] is ReplyBlock.Thinking)
        assertEquals(ReplyBlock.Text("改过的正文"), out[1])
    }

    @Test
    fun `搜索与读链接块保持原序`() {
        val timeline = listOf(
            ReplyBlock.ToolUse("t1", "deepseek_web_search", "search", "search", listOf("q")),
            ReplyBlock.SearchResult("t1", "search", emptyList()),
            ReplyBlock.Text("旧正文"),
            ReplyBlock.ToolUse("rl1", "deepseek_read_url", ReadLinkKind, "read_link", url = "https://e.com"),
            ReplyBlock.FetchResult("rl1", ReadLinkKind, url = "https://e.com", signature = "s"),
        )
        val out = rewriteTimelineText(timeline, "新正文")
        // 只有正文那一块被替换，其余四块顺序不变
        assertEquals(5, out.size)
        assertTrue(out[0] is ReplyBlock.ToolUse)
        assertTrue(out[1] is ReplyBlock.SearchResult)
        assertEquals(ReplyBlock.Text("新正文"), out[2])
        assertTrue(out[3] is ReplyBlock.ToolUse)
        assertTrue(out[4] is ReplyBlock.FetchResult)
    }

    @Test
    fun `没有正文块时新文字补在末尾`() {
        val timeline = listOf(ReplyBlock.Thinking("想过", signature = "sig"))
        val out = rewriteTimelineText(timeline, "补上的正文")
        assertEquals(2, out.size)
        assertTrue(out[0] is ReplyBlock.Thinking)
        assertEquals(ReplyBlock.Text("补上的正文"), out[1])
    }

    // ── 纯编辑：思维过程也可编辑 ─────────────────────────────

    @Test
    fun `纯编辑修改思维链时保留位置和计时并清掉旧签名`() {
        val timeline = listOf(
            ReplyBlock.ToolUse("t1", "deepseek_web_search", "search", "search", listOf("q")),
            ReplyBlock.Thinking("模型原来想到的", signature = "old-sig", startedAt = 100, endedAt = 900),
            ReplyBlock.Text("模型原来回答的"),
        )
        val out = rewriteTimelineReasoning(timeline, "我手改后的思维过程")
        assertEquals(3, out.size)
        assertEquals(timeline[0], out[0])
        val thought = out[1] as ReplyBlock.Thinking
        assertEquals("我手改后的思维过程", thought.thinking)
        assertNull("改过的思考不再是模型原文，旧签名必须清掉", thought.signature)
        assertEquals(100L, thought.startedAt)
        assertEquals(900L, thought.endedAt)
        assertFalse(thought.inherited)
        assertEquals(ReplyBlock.Text("模型原来回答的"), out[2])
    }

    @Test
    fun `纯编辑把多段思考合并到第一段位置并保留工具块顺序`() {
        val timeline = listOf(
            ReplyBlock.Thinking("段一", signature = "s1", startedAt = 10, endedAt = 20),
            ReplyBlock.ToolUse("t1", "deepseek_web_search", "search", "search", listOf("q")),
            ReplyBlock.Thinking("段二", signature = "s2", startedAt = 30, endedAt = 40),
            ReplyBlock.Text("正文"),
        )
        val out = rewriteTimelineReasoning(timeline, "  合并后的思维过程\n")
        assertEquals(3, out.size)
        val first = out[0] as ReplyBlock.Thinking
        assertEquals("合并后的思维过程", first.thinking)
        assertNull(first.signature)
        assertEquals(10L, first.startedAt)
        assertEquals(20L, first.endedAt)
        assertTrue(out[1] is ReplyBlock.ToolUse)
        assertEquals(ReplyBlock.Text("正文"), out[2])
    }

    @Test
    fun `纯编辑清空思维过程会移除思考块但保留正文与工具`() {
        val timeline = listOf(
            ReplyBlock.Thinking("想过", signature = "sig"),
            ReplyBlock.ToolUse("t1", "deepseek_web_search", "search", "search", listOf("q")),
            ReplyBlock.SearchResult("t1", "search", emptyList()),
            ReplyBlock.Text("旧正文"),
        )
        val out = rewriteTimelineReasoning(timeline, " \n ")
        assertEquals(3, out.size)
        assertTrue(out.none { it is ReplyBlock.Thinking })
        assertTrue(out[0] is ReplyBlock.ToolUse)
        assertTrue(out[1] is ReplyBlock.SearchResult)
        assertEquals(ReplyBlock.Text("旧正文"), out[2])
    }

    @Test
    fun `纯编辑没有时间线时改思维过程不影响空时间线`() {
        assertEquals(emptyList<ReplyBlock>(), rewriteTimelineReasoning(emptyList(), "新的思考"))
    }

    @Test
    fun `编辑框的思维过程初始文本优先取reasoning否则取时间线思考块`() {
        assertEquals("摘要字段", editableReasoningOf(reply(reasoning = "摘要字段", timeline = listOf(ReplyBlock.Thinking("时间线旧字")))))
        val fallback = reply(timeline = listOf(ReplyBlock.Thinking("第一段"), ReplyBlock.ToolUse("t", "n", "k", "search", emptyList()), ReplyBlock.Thinking("第二段")))
        assertEquals("第一段\n\n第二段", editableReasoningOf(fallback))
        assertNull(editableReasoningOf(reply()))
    }
}
