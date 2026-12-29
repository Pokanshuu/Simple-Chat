package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * 流式长文本的增量分块（`StreamingTextChunks`）。
 *
 * 两个不变量：
 * 1. 任意前缀的增量结果都**逐块等于**一次性 `textChunks` —— 否则流式结束那一刻会重排；
 * 2. 只追加时，前面的块**原样保留**（对象都不该变），这是"超长思考不卡"的关键。
 */
class StreamingTextChunksTest {
    private val maxChars = 120

    private fun sampleText(lines: Int = 400): String = buildString {
        repeat(lines) { index -> appendLine("第 $index 行：这是一段用来验证分块的思考内容。") }
    }

    @Test
    fun `incremental chunks equal one-shot chunking at every prefix`() {
        val text = sampleText()
        val chunker = StreamingTextChunks(maxChars)
        var end = 0
        while (end <= text.length) {
            val prefix = text.substring(0, end)
            assertEquals("prefix length $end", textChunks(prefix, maxChars), chunker.chunksOf(prefix))
            end += 13
        }
    }

    @Test
    fun `sealed chunks stay identical while the tail grows`() {
        val text = sampleText()
        val chunker = StreamingTextChunks(maxChars)
        val first = chunker.chunksOf(text.substring(0, 2000))
        val extended = chunker.chunksOf(text.substring(0, 2400))
        // 追加之后块列表只是变长，前面的块必须是同一份字符串内容
        assertEquals(first.dropLast(1), extended.take(first.size - 1))
        assertEquals(textChunks(text.substring(0, 2400), maxChars), extended)
    }

    @Test
    fun `replaced text resets the cache`() {
        val chunker = StreamingTextChunks(maxChars)
        chunker.chunksOf(sampleText())
        val replaced = "换了一段完全不同的思考内容。".repeat(40)
        assertEquals(textChunks(replaced, maxChars), chunker.chunksOf(replaced))
    }

    @Test
    fun `empty text yields no chunks`() {
        assertEquals(emptyList<String>(), StreamingTextChunks(maxChars).chunksOf(""))
    }

    @Test
    fun `hard split when there is no newline`() {
        val text = "字".repeat(500)
        val chunks = textChunks(text, maxChars)
        assertEquals(5, chunks.size)
        assertEquals(text, chunks.joinToString(""))
        val chunker = StreamingTextChunks(maxChars)
        assertEquals(chunks, chunker.chunksOf(text))
    }

    @Test
    fun `closing is idempotent and rejects further chunks`() {
        val chunker = StreamingTextChunks(maxChars)
        assertEquals(emptyList<String>(), chunker.chunksOf(""))
        chunker.close()
        chunker.close()
        try {
            chunker.chunksOf("x")
            fail("closed chunker must reject calls")
        } catch (expected: IllegalStateException) {
            assertEquals("StreamingTextChunks is closed", expected.message)
        }
    }
}
