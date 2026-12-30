package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Pure-JVM tests for the bounded message page window (formerly Rust
 * `chat_ui::text_layout::message_page`). Ports the Rust
 * `message_pages_preserve_unicode_and_search_hits_across_boundaries` test plus
 * the old `MessagePageTest` cases.
 */
class MessagePageTest {
    // ── Rust port: message_pages_preserve_unicode_and_search_hits_across_boundaries ─

    @Test
    fun message_pages_preserve_unicode_and_search_hits_across_boundaries() {
        val text = "a".repeat(MESSAGE_PAGE_CHARS - 1) + "😀" +
            "中".repeat(MESSAGE_PAGE_CHARS - 2) + "😀" + "end"
        val first = messagePage(text, 0, -1, -1)
        val pages = (0 until first.count).map { index -> messagePage(text, index, -1, -1) }
        val joined = buildString { pages.forEach { append(text.substring(it.start, it.end)) } }
        assertEquals(text, joined)
        pages.zipWithNext().forEach { (left, right) -> assertEquals(left.end, right.start) }
        pages.forEach { page ->
            assertFalse(page.start in 0 until text.length && text[page.start].isLowSurrogate())
            assertFalse(page.end > 0 && text[page.end - 1].isHighSurrogate())
        }

        val query = "跨边界😀命中"
        val hit = MESSAGE_PAGE_CHARS - 2
        val hitText = "a".repeat(hit) + query + "b".repeat(16)
        val hitFirst = messagePage(hitText, 0, hit, hit + query.length)
        val hitSecond = messagePage(hitText, 1, hit, hit + query.length)
        assertEquals(query, hitText.substring(hit, hitFirst.end))
        assertEquals(hitFirst.end, hitSecond.start)
        assertEquals(
            hitText,
            hitText.substring(hitFirst.start, hitFirst.end) +
                hitText.substring(hitSecond.start, hitSecond.end),
        )

        val empty = messagePage("", Int.MAX_VALUE, -1, -1)
        assertEquals(MessagePage(0, 0, 0, 1), empty)
        val full = "x".repeat(MESSAGE_PAGE_CHARS)
        val page = messagePage(full, Int.MAX_VALUE, -1, -1)
        assertEquals(MessagePage(0, full.length, 0, 1), page)
        assertEquals(0, messagePage(full, -10, -1, -1).index)
    }

    // ── Old MessagePageTest cases ────────────────────────────────────────────

    @Test
    fun `page boundaries preserve all unicode exactly once`() {
        val text = "a".repeat(MESSAGE_PAGE_CHARS - 1) + "😀" + "中".repeat(MESSAGE_PAGE_CHARS - 2) + "😀" + "end"
        val windows = (0 until messagePage(text, 0).count).map { messagePage(text, it) }
        assertEquals(text, windows.joinToString("") { text.substring(it.start, it.end) })
        windows.zipWithNext().forEach { (left, right) -> assertEquals(left.end, right.start) }
        windows.forEach { assertFalse(text[it.start].isLowSurrogate()); assertFalse(text[it.end - 1].isHighSurrogate()) }
    }

    @Test
    fun `search spanning two chunks is visible as one match`() {
        val query = "跨边界😀命中"
        val hit = MESSAGE_PAGE_CHARS - 2
        val text = "a".repeat(hit) + query + "b".repeat(16)
        val first = messagePage(text, 0, hit, hit + query.length)
        val second = messagePage(text, 1, hit, hit + query.length)
        assertEquals(query, text.substring(hit, first.end))
        assertEquals(first.end, second.start)
        assertEquals(text, text.substring(first.start, first.end) + text.substring(second.start, second.end))
    }

    @Test
    fun `empty text and stale indices stay inside bounds`() {
        assertEquals(MessagePage(0, 0, 0, 1), messagePage("", Int.MAX_VALUE))
        val text = "x".repeat(MESSAGE_PAGE_CHARS)
        assertEquals(MessagePage(0, text.length, 0, 1), messagePage(text, Int.MAX_VALUE))
        assertEquals(0, messagePage(text, -10).index)
    }
}
