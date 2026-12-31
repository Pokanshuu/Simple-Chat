package com.simplechat.app.ui.chat

import com.simplechat.core.TextLayoutException
import com.simplechat.core.speechTextChunks as nativeSpeechTextChunks
import com.simplechat.core.textChunks as nativeTextChunks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM long-text / TTS chunking tests.
 *
 * 块之间是分开渲染的（`Column` 里一串 `Text`，块间零间距），所以
 * **块本身的换行行为**就是排版的一部分：
 * 1. 非换行字符一个都不能丢；
 * 2. 块不能以换行结尾（边界换行由"下一块另起一个 `Text`"承担）；
 * 3. 按顺序排下去，行结构必须与整段一次渲染完全一致。
 *
 * P2-3 后分块规则本体在 Rust `chat_runtime::text_layout`（FFI `textChunks` /
 * `speechChunks`）；Kotlin 只做薄适配。本文件保留旧 `TextChunksTest` 与
 * `text_layout.rs` 的全部向量（经薄适配走 FFI），并新增直接断言 FFI 契约的用例：
 * 代理对、换行 run、maxChars 边界、旧边界怪癖、TTS 分块与非法上限错误映射。
 */
class TextChunksTest {

    /** 把一串块当成"上下叠放的 Text"求行序列：每块内部按换行拆行，块之间天然换行。 */
    private fun renderedLines(chunks: List<String>): List<String> =
        chunks.flatMap { it.split("\n") }

    private fun withoutNewlines(text: String): String = text.replace("\n", "")

    // ── Rust port: chunking_preserves_characters_and_line_structure ──────────

    @Test
    fun chunking_preserves_characters_and_line_structure() {
        val cases = listOf(
            "短",
            "a\nb\nc",
            "一".repeat(5_000),
            "段落一\n\n段落二\n\n段落三\n".repeat(400),
            "没有换行的超长单行".repeat(900),
            "混合\ntext with\n中英文 mixed\n".repeat(300),
        )
        for (text in cases) {
            val pieces = textChunks(text, 2_000)
            assertEquals(
                "lost non-newline characters at length ${text.length}",
                text.replace("\n", ""),
                pieces.joinToString("").replace("\n", ""),
            )
            if (text.contains('\n')) {
                assertEquals(text.split("\n"), renderedLines(pieces))
            }
        }
        assertEquals(listOf("只有一行"), textChunks("只有一行", 2_000))
        assertTrue(textChunks("", 2_000).isEmpty())
    }

    // ── Rust port: chunk_edges_are_newlines_and_limits_hold ──────────────────

    @Test
    fun chunk_edges_are_newlines_and_limits_hold() {
        val text = "段落一\n\n段落二\n\n段落三\n".repeat(300)
        val pieces = textChunks(text, 2_000)
        assertTrue(pieces.dropLast(1).all { !it.endsWith("\n") })
        assertTrue(pieces.last().endsWith("\n"))

        val noNewline = "没有换行的超长单行".repeat(900)
        assertTrue(textChunks(noNewline, 2_000).all { it.length <= 2_000 })

        val lines = (1..10).joinToString("\n") { "第${it}行内容占十个字" }
        val linePieces = textChunks(lines, 25)
        assertTrue(linePieces.size > 1)
        assertEquals(lines.split("\n"), renderedLines(linePieces))
        assertTrue(linePieces.dropLast(1).all { !it.endsWith("\n") })
    }

    // ── Rust port: hard_cut_never_splits_a_surrogate_pair ────────────────────

    @Test
    fun hard_cut_never_splits_a_surrogate_pair() {
        val text = "a".repeat(9) + "😀" + "b".repeat(10)
        val pieces = textChunks(text, 10)
        assertEquals(text, pieces.joinToString(""))
        assertEquals(text, textChunks(text, 2_000).joinToString(""))
        assertTrue(pieces.all { it.length >= 2 })
        val emoji = "😀".repeat(50)
        val emojiPieces = textChunks(emoji, 10)
        assertEquals(emoji, emojiPieces.joinToString(""))
        assertTrue(emojiPieces.all { it.length <= 10 })
        assertThrows(IllegalArgumentException::class.java) { textChunks("abc", 1) }
    }

    // ── Rust port: speech_chunks_preserve_pairs_and_validate_limit ───────────

    @Test
    fun speech_chunks_preserve_pairs_and_validate_limit() {
        val text = "a".repeat(9) + "😀" + "b".repeat(10)
        val pieces = speechTextChunks(text, 10)
        assertEquals(text, pieces.joinToString(""))
        assertTrue(pieces.all { it.length <= 10 })
        assertTrue(speechTextChunks("", 10).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { speechTextChunks("abc", 1) }

        assertEquals(listOf("ab", "c"), speechTextChunks("abc", 2))
        assertEquals(listOf("ab", "cd"), textChunks("ab\ncd", 3))
        assertEquals(listOf("😀", "a"), speechTextChunks("😀a", 2))
    }

    // ── Old TextChunksTest cases ─────────────────────────────────────────────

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
        val text = ("段落一\n\n段落二\n\n段落三\n").repeat(300)
        val chunks = textChunks(text)
        chunks.dropLast(1).forEach {
            assertTrue("块以换行结尾，会多出空行：'${it.takeLast(6)}'", !it.endsWith("\n"))
        }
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
        val text = (1..10).joinToString("\n") { "第${it}行内容占十个字" }
        val chunks = textChunks(text, maxChars = 25)
        assertTrue("块数应该大于 1", chunks.size > 1)
        assertEquals(text.split("\n"), renderedLines(chunks))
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
        val text = buildString {
            repeat(40) { append("第").append(it).append("段：").append("字".repeat(120)).append("\n\n") }
        }
        val chunks = textChunks(text, maxChars = 300)
        assertEquals(text.split("\n"), renderedLines(chunks))
    }

    @Test
    fun `realistic long message is split into a sane number of pieces`() {
        val text = "The quick brown fox jumps over the lazy dog. ".repeat(4500)
        val chunks = textChunks(text)
        assertEquals(withoutNewlines(text), withoutNewlines(chunks.joinToString("")))
        assertTrue("块数不合理：${chunks.size}", chunks.size in 50..200)
    }

    // ── FFI 契约：规则本体在 Rust，Kotlin 只做异常映射与默认值 ─────────────

    @Test
    fun `ffi text and speech chunk exports match the old vectors`() {
        // Old hard-split vector: 100 x's under a 30-unit limit.
        assertEquals(
            listOf(30, 30, 30, 10),
            nativeTextChunks("x".repeat(100), 30).map { it.length },
        )
        // Surrogate pair at the cut: back off one unit; pair never split.
        val text = "a".repeat(9) + "😀" + "b".repeat(10)
        assertEquals(
            listOf("a".repeat(9), "😀" + "b".repeat(8), "bb"),
            nativeTextChunks(text, 10),
        )
        assertEquals(text, nativeTextChunks(text, 10).joinToString(""))
        assertEquals(text, nativeTextChunks(text, 2_000).joinToString(""))
        assertEquals(text, nativeSpeechTextChunks(text, 10).joinToString(""))
        assertTrue(nativeSpeechTextChunks(text, 10).all { it.length <= 10 })

        // Minimal limit 2; newline preference vs TTS plain hard cut.
        assertEquals(listOf("😀", "a"), nativeTextChunks("😀a", 2))
        assertEquals(listOf("😀", "a"), nativeSpeechTextChunks("😀a", 2))
        assertEquals(listOf("ab", "cd"), nativeTextChunks("ab\ncd", 3))
        assertEquals(listOf("ab\n", "cd"), nativeSpeechTextChunks("ab\ncd", 3))
        assertEquals(listOf("ab", "c"), nativeSpeechTextChunks("abc", 2))
        assertEquals(emptyList<String>(), nativeTextChunks("", 10))
        assertEquals(emptyList<String>(), nativeSpeechTextChunks("", 10))

        // Exact-fit boundaries at the default 2,000-unit window.
        assertEquals(listOf("a".repeat(2_000)), nativeTextChunks("a".repeat(2_000), 2_000))
        assertEquals(
            listOf("a".repeat(2_000), "a"),
            nativeTextChunks("a".repeat(2_001), 2_000),
        )
        assertEquals(
            listOf("a".repeat(2_000), "a".repeat(2_000)),
            nativeTextChunks("a".repeat(4_000), 2_000),
        )

        // Old AutoReadAloudTest TTS vector: every character/emoji kept, each
        // utterance within the engine limit and never starting/ending mid-pair.
        val tts = "a".repeat(3999) + "😀\n中文".repeat(2000)
        val utterances = nativeSpeechTextChunks(tts, 4000)
        assertEquals(tts, utterances.joinToString(""))
        assertTrue(utterances.isNotEmpty() && utterances.all { it.length <= 4000 })
        assertTrue(utterances.all { !it.first().isLowSurrogate() && !it.last().isHighSurrogate() })

        // Wrappers are pure FFI passthroughs for the same inputs.
        for ((sample, limit) in listOf(
            "x".repeat(100) to 30,
            text to 10,
            "ab\ncd" to 3,
            "a\n\n\nb" to 3,
            "abcd\nxyz" to 4,
            "\nabc" to 3,
        )) {
            assertEquals("textChunks($sample, $limit)", nativeTextChunks(sample, limit), textChunks(sample, limit))
            assertEquals("speechTextChunks($sample, $limit)", nativeSpeechTextChunks(sample, limit), speechTextChunks(sample, limit))
        }
    }

    @Test
    fun `ffi boundary quirks and newline runs are preserved verbatim`() {
        // Newline at limit - 1 is consumed; at limit it stays at the next head.
        assertEquals(listOf("abc", "xyz"), nativeTextChunks("abc\nxyz", 4))
        assertEquals(listOf("abcd", "\nxyz"), nativeTextChunks("abcd\nxyz", 4))
        // Newline at exactly `start` is not a preferred split point.
        assertEquals(listOf("\nab", "c"), nativeTextChunks("\nabc", 3))
        // Newline run consumes one newline; blank lines stay at the next head.
        assertEquals(listOf("aaa", "\nbbb"), nativeTextChunks("aaa\n\nbbb", 4))
        assertEquals(listOf("aaa", "\nbbb"), nativeTextChunks("aaa\n\nbbb", 5))
        assertEquals(
            "aaa\n\nbbb".split("\n"),
            renderedLines(nativeTextChunks("aaa\n\nbbb", 4)),
        )
        // Window-size-dependent legacy quirk with a long newline run.
        assertEquals(listOf("a", "\n\nb"), nativeTextChunks("a\n\n\nb", 3))
        assertEquals(listOf("a", "\nb"), nativeTextChunks("a\n\n\nb", 2))
        assertTrue("非换行字符不丢", "a\n\n\nb".replace("\n", "") == nativeTextChunks("a\n\n\nb", 2).joinToString("").replace("\n", ""))
    }

    @Test
    fun `ffi invalid maxChars is a typed error mapped to IllegalArgumentException`() {
        for (limit in listOf(1, 0, -1, Int.MIN_VALUE)) {
            // Raw FFI: typed TextLayoutException.InvalidMaxChars.
            assertThrows(TextLayoutException::class.java) { nativeTextChunks("abc", limit) }
            assertThrows(TextLayoutException::class.java) { nativeSpeechTextChunks("abc", limit) }
            // Validation precedes the empty-text loop.
            assertThrows(TextLayoutException::class.java) { nativeTextChunks("", limit) }
            assertThrows(TextLayoutException::class.java) { nativeSpeechTextChunks("", limit) }
            // Thin adapters restore the old `require` contract.
            assertThrows(IllegalArgumentException::class.java) { textChunks("abc", limit) }
            assertThrows(IllegalArgumentException::class.java) { speechTextChunks("abc", limit) }
        }
        // The minimal valid limit is 2.
        assertEquals(listOf("😀", "a"), textChunks("😀a", 2))
        assertEquals(listOf("😀", "a"), speechTextChunks("😀a", 2))
    }
}
