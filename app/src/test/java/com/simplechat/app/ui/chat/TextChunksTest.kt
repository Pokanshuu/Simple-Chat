package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 长文本分块。
 *
 * 块之间是分开渲染的（`Column` 里一串 `Text`，块间零间距），所以
 * **块本身的换行行为**就是排版的一部分：
 *
 * 1. **非换行字符一个都不能丢**（丢一个字符、句子被吃掉一截，界面上都看得出来）；
 * 2. **块不能以换行结尾**，否则每个块的末尾会多出一行空白
 *    （`Text("a\n")` 排两行）；边界处的换行由"下一块另起一个 `Text`"承担；
 * 3. 于是把块按顺序排下去，**行结构必须与整段一次渲染完全一致**。
 */
class TextChunksTest {

    /** 把一串块当成"上下叠放的 Text"求行序列：每块内部按换行拆行，块之间天然换行。 */
    private fun renderedLines(chunks: List<String>): List<String> =
        chunks.flatMap { it.split("\n") }

    private fun withoutNewlines(text: String): String = text.replace("\n", "")

    @Test
    fun `short text stays in one piece`() {
        val text = "只有一行"
        assertEquals(listOf(text), textChunks(text))
    }

    @Test
    fun `empty text yields no chunks`() {
        assertEquals(emptyList<String>(), textChunks(""))
    }

    @Test
    fun `non-newline characters are never lost`() {
        val cases = listOf(
            "短",
            "a\nb\nc",
            "一".repeat(5000),
            ("段落一\n\n段落二\n\n段落三\n").repeat(400),
            "没有换行的超长单行".repeat(900),
            "混合\ntext with\n中英文 mixed\n".repeat(300),
        )
        for (text in cases) {
            val joined = textChunks(text).joinToString("")
            assertEquals(
                "分块后非换行字符变了（长度 ${text.length}）",
                withoutNewlines(text),
                withoutNewlines(joined),
            )
        }
    }

    @Test
    fun `line structure survives chunking`() {
        val cases = listOf(
            "a\nb\nc",
            "段落一\n\n段落二\n\n段落三",
            ("混合\ntext with\n中英文 mixed\n\n列表：\n- 一\n- 二\n").repeat(300),
        )
        for (text in cases) {
            assertEquals(
                "分块后的行结构与原文不一致（长度 ${text.length}）",
                text.split("\n"),
                renderedLines(textChunks(text)),
            )
        }
    }

    @Test
    fun `no chunk except the last ends with a newline`() {
        // 块以换行结尾 = 多一行空白；除了整段文本自己就以换行结尾的最后一块，禁止
        val text = ("段落一\n\n段落二\n\n段落三\n").repeat(300)
        val chunks = textChunks(text)
        chunks.dropLast(1).forEach {
            assertTrue("块以换行结尾，会多出空行：'${it.takeLast(6)}'", !it.endsWith("\n"))
        }
        // 最后一块以换行结尾是原文如此（整段以 \n 收尾），不能改
        assertTrue(chunks.last().endsWith("\n"))
    }

    @Test
    fun `no chunk exceeds the limit`() {
        val text = "没有换行的超长单行".repeat(900)
        for (chunk in textChunks(text, maxChars = 2000)) {
            assertTrue("有块超过上限：${chunk.length}", chunk.length <= 2000)
        }
    }

    @Test
    fun `splits at a line boundary when one is available`() {
        // 每行 10 字，上限 25 → 应该在换行处断，而不是硬切到 25
        val text = (1..10).joinToString("\n") { "第${it}行内容占十个字" }
        val chunks = textChunks(text, maxChars = 25)
        assertTrue("块数应该大于 1", chunks.size > 1)
        // 块边界落在行边界上：每块都是完整行（不是半行）
        text.split("\n").let { lines ->
            assertEquals(lines, renderedLines(chunks))
        }
        chunks.dropLast(1).forEach {
            assertTrue("块以换行结尾会多出空行：'${it.takeLast(5)}'", !it.endsWith("\n"))
        }
    }

    @Test
    fun `hard splits a single line with no newline`() {
        val text = "x".repeat(100)
        val chunks = textChunks(text, maxChars = 30)
        assertEquals(4, chunks.size)
        assertEquals(listOf(30, 30, 30, 10), chunks.map { it.length })
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun `hard split does not tear a surrogate pair`() {
        val text = "a".repeat(9) + "😀" + "b".repeat(10)
        val chunks = textChunks(text, maxChars = 10)
        assertEquals(text, chunks.joinToString(""))
        for (chunk in chunks) {
            assertTrue(chunk.isNotEmpty())
            assertTrue(!chunk.first().isLowSurrogate())
            assertTrue(!chunk.last().isHighSurrogate())
        }
    }

    @Test
    fun `blank lines at a boundary are kept exactly once`() {
        // 边界正好落在 "\n\n" 中间时，绝不能变成两行空白
        val text = buildString {
            repeat(40) { append("第").append(it).append("段：").append("字".repeat(120)).append("\n\n") }
        }
        val chunks = textChunks(text, maxChars = 300)
        assertEquals(text.split("\n"), renderedLines(chunks))
    }

    @Test
    fun `realistic long message is split into a sane number of pieces`() {
        // 21 万字（用户实测能复现 bug 的量级）
        val text = "The quick brown fox jumps over the lazy dog. ".repeat(4500)
        val chunks = textChunks(text)
        assertEquals(withoutNewlines(text), withoutNewlines(chunks.joinToString("")))
        assertTrue("块数不合理：${chunks.size}", chunks.size in 50..200)
    }
}
