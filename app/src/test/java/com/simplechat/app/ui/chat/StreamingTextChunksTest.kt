package com.simplechat.app.ui.chat

import com.simplechat.core.TextChunksSession
import com.simplechat.core.TextLayoutException
import com.simplechat.core.textChunks as nativeTextChunks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Pure-JVM tests for the streaming incremental chunker (`StreamingTextChunks`
 * / `ChunksSession`) and the FFI session object (`TextChunksSession`).
 *
 * 两个不变量：
 * 1. 任意前缀的增量结果都**逐块等于**一次性 `textChunks`；
 * 2. 只追加时，前面的块**原样保留**；整段被替换时缓存重置。
 *
 * P2-3 后 `source` / 已封口块 / `sealedStart` / `reported` / 非前缀替换 reset 全部在
 * Rust `chat_runtime::text_layout::ChunksSession`（FFI 对象 `TextChunksSession`）；
 * `ChunksSession` 与 `StreamingTextChunks` 只做记录映射、展示列表与关闭状态。
 * 保留旧 `StreamingTextChunksTest` 向量，并新增直接驱动 FFI 对象的契约测试。
 */
class StreamingTextChunksTest {
    private val maxChars = 120

    private fun sampleText(lines: Int = 400): String = buildString {
        repeat(lines) { index -> appendLine("第 $index 行：这是一段用来验证分块的思考内容。") }
    }

    // ── Rust port: streaming_matches_one_shot_at_every_prefix_and_reports_delta ─

    @Test
    fun streaming_matches_one_shot_at_every_prefix_and_reports_delta() {
        val max = 120
        val text = buildString {
            repeat(400) { index -> append("第 $index 行：这是一段用来验证分块的思考内容。\n") }
        }
        val session = ChunksSession(max)
        val sealed = ArrayList<String>()
        var end = 0
        while (true) {
            val prefix = text.substring(0, end)
            val response = session.advance(prefix)
            if (response.reset) sealed.clear()
            sealed += response.newlySealed
            val tail = response.tail
            val incremental = ArrayList<String>(sealed)
            if (tail.isNotEmpty()) incremental.add(tail)
            assertEquals("prefix at char $end", textChunks(prefix, max), incremental)
            assertTrue(tail.length <= max)
            if (end == text.length) break
            end = minOf(end + 13, text.length)
        }

        val first = ChunksSession(max).advance("x")
        assertFalse(first.reset)
        assertTrue(first.newlySealed.isEmpty())
        assertEquals("x", first.tail)
        assertThrows(IllegalArgumentException::class.java) { ChunksSession(1) }
    }

    // ── Rust port: streaming_keeps_sealed_prefix_and_resets_on_replacement ────

    @Test
    fun streaming_keeps_sealed_prefix_and_resets_on_replacement() {
        val max = 120
        val text = buildString {
            repeat(40) { index -> append("第 $index 行：这是一段用来验证分块的思考内容。\n") }
        }
        val session = ChunksSession(max)
        var cut = minOf(1_000, text.length)
        val first = session.advance(text.substring(0, cut))
        val firstSealed = first.newlySealed
        assertTrue("expected at least 2 sealed chunks, got $firstSealed", firstSealed.size >= 2)

        val longer = text + "追加一行"
        val second = session.advance(longer)
        assertFalse(second.reset)
        val after = ArrayList<String>(firstSealed)
        after += second.newlySealed
        if (second.tail.isNotEmpty()) after.add(second.tail)
        assertEquals(textChunks(longer, max), after)

        val replaced = "换了一段完全不同的思考内容。".repeat(40)
        val third = session.advance(replaced)
        assertTrue(third.reset)
        val rebuilt = ArrayList<String>(third.newlySealed)
        if (third.tail.isNotEmpty()) rebuilt.add(third.tail)
        assertEquals(textChunks(replaced, max), rebuilt)
    }

    // ── Old StreamingTextChunksTest cases ────────────────────────────────────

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

    @Test
    fun `invalid max chars is rejected by the wrapper`() {
        assertThrows(IllegalArgumentException::class.java) { StreamingTextChunks(1) }
    }

    // ── FFI 契约：状态与规则在 Rust `TextChunksSession` ──────────────────────

    @Test
    fun `ffi session object is the incremental rule source`() {
        val max = 120
        val text = sampleText(400)
        val session = TextChunksSession(max)
        val sealed = ArrayList<String>()
        var end = 0
        while (true) {
            val prefix = text.substring(0, end)
            val advance = session.advance(prefix)
            assertFalse("prefix $end should extend the previous source", advance.reset)
            sealed += advance.newlySealed
            val incremental = ArrayList<String>(sealed)
            if (advance.tail.isNotEmpty()) incremental.add(advance.tail)
            assertEquals("prefix at char $end", nativeTextChunks(prefix, max), incremental)
            assertTrue("tail ${advance.tail.length} exceeds $max", advance.tail.length <= max)
            if (end == text.length) break
            end = minOf(end + 13, text.length)
        }
        session.close()

        // First advance from the empty source: no reset, no sealed chunks;
        // a non-prefix replacement reports reset through the record.
        val fresh = TextChunksSession(max)
        val first = fresh.advance("x")
        assertFalse(first.reset)
        assertTrue(first.newlySealed.isEmpty())
        assertEquals("x", first.tail)
        val replaced = fresh.advance("different")
        assertTrue(replaced.reset)
        val replacedChunks = ArrayList(replaced.newlySealed)
        if (replaced.tail.isNotEmpty()) replacedChunks.add(replaced.tail)
        assertEquals(nativeTextChunks("different", max), replacedChunks)
        fresh.close()

        // One-shot advance through the object equals one-shot text_chunks.
        val oneShot = TextChunksSession(max)
        val state = oneShot.advance(text)
        assertFalse(state.reset)
        assertEquals(textChunks(text, max), state.newlySealed + state.tail)
        oneShot.close()

        // Invalid limits: typed FFI error at the object, old exception through
        // the thin wrapper classes.
        for (limit in listOf(1, 0, -1, Int.MIN_VALUE)) {
            assertThrows(TextLayoutException::class.java) { TextChunksSession(limit) }
            assertThrows(IllegalArgumentException::class.java) { ChunksSession(limit) }
            assertThrows(IllegalArgumentException::class.java) { StreamingTextChunks(limit) }
        }
    }

    @Test
    fun `ffi session reset vectors preserve sealed prefix and rebuild on replacement`() {
        val max = 120
        val text = sampleText(40)
        val session = TextChunksSession(max)
        val first = session.advance(text.substring(0, minOf(1_000, text.length)))
        assertTrue("expected at least 2 sealed chunks", first.newlySealed.size >= 2)

        val longer = text + "追加一行"
        val second = session.advance(longer)
        assertFalse(second.reset)
        val after = ArrayList(first.newlySealed)
        after += second.newlySealed
        if (second.tail.isNotEmpty()) after.add(second.tail)
        assertEquals(nativeTextChunks(longer, max), after)

        // Same text again reports no new sealed chunks and the same tail.
        val again = session.advance(longer)
        assertFalse(again.reset)
        assertTrue(again.newlySealed.isEmpty())
        assertEquals(second.tail, again.tail)

        // Replacement → reset; rebuilt chunks equal a fresh one-shot call.
        val replaced = "换了一段完全不同的思考内容。".repeat(40)
        val third = session.advance(replaced)
        assertTrue(third.reset)
        val rebuilt = ArrayList(third.newlySealed)
        if (third.tail.isNotEmpty()) rebuilt.add(third.tail)
        assertEquals(nativeTextChunks(replaced, max), rebuilt)
        session.close()
    }
}
