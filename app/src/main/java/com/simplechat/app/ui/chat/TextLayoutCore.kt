package com.simplechat.app.ui.chat

/**
 * Pure-Kotlin long-text layout rules (formerly Rust `chat_ui::text_layout`,
 * Round 207): UTF-16 chunk boundaries, the incremental "sealed chunk" session
 * used while streaming, bounded message page windows that keep a search hit
 * intact, and TTS chunking.
 *
 * All offsets count **UTF-16 code units** (Kotlin `Char` indexes), matching the
 * former Rust unit-based implementation. Hard cuts never tear a surrogate pair;
 * chunk boundaries prefer newlines and never end a non-final chunk with a
 * newline (the next `Text` provides it), so stacked `Text` nodes keep the exact
 * line structure of the whole body.
 */
internal object TextLayoutCore {
    private fun isHigh(unit: Char): Boolean = unit in '\uD800'..'\uDBFF'
    private fun isLow(unit: Char): Boolean = unit in '\uDC00'..'\uDFFF'

    /**
     * One chunk starting at [start]: prefer the last newline in the window,
     * else hard cut. A trailing newline run belongs to the boundary (the next
     * `Text` provides it); only the first newline is consumed so blank lines
     * stay at the next head. A hard cut never tears a surrogate pair.
     */
    internal fun nextChunk(text: String, start: Int, maxChars: Int): Pair<String, Int> {
        val len = text.length
        if (start >= len) return "" to len
        val limit = minOf(start.toLong() + maxChars.toLong(), len.toLong()).toInt()
        if (limit >= len) return text.substring(start, len) to len
        var newline = -1
        var index = limit - 1
        while (index >= start) {
            if (text[index] == '\n') {
                newline = index
                break
            }
            index -= 1
        }
        if (newline > start) {
            var runStart = newline
            while (runStart > start && text[runStart - 1] == '\n') runStart -= 1
            return text.substring(start, runStart) to (runStart + 1)
        }
        var end = limit
        if (end > start + 1 && isLow(text[end]) && isHigh(text[end - 1])) end -= 1
        return text.substring(start, end) to end
    }

    /** Splits long text into pieces that stack as separate `Text` nodes. */
    fun textChunks(text: String, maxChars: Int = TEXT_CHUNK_MAX_CHARS): List<String> {
        require(maxChars >= 2) { "maxChars must be >= 2" }
        val len = text.length
        val chunks = ArrayList<String>()
        var start = 0
        while (start < len) {
            val (chunk, next) = nextChunk(text, start, maxChars)
            if (chunk.isNotEmpty()) chunks.add(chunk)
            if (next >= len || next <= start) break
            start = next
        }
        return chunks
    }

    /** Speech utterances keep every character (and surrogate pair) under the TTS limit. */
    fun speechChunks(text: String, maxChars: Int): List<String> {
        require(maxChars >= 2) { "maxChars must be >= 2" }
        val len = text.length
        val chunks = ArrayList<String>()
        var start = 0
        while (start < len) {
            var end = minOf(start.toLong() + maxChars.toLong(), len.toLong()).toInt()
            if (end < len && isLow(text[end]) && isHigh(text[end - 1])) end -= 1
            chunks.add(text.substring(start, end))
            start = end
        }
        return chunks
    }

    /**
     * A bounded 8,000-unit page window for very large messages. Page boundaries
     * never split a surrogate pair; when the search hit spans the boundary the
     * boundary is moved so the hit stays whole on one page, and the next page
     * starts exactly where the previous one ended.
     */
    fun messagePage(
        text: String,
        requested: Int,
        matchStart: Int = -1,
        matchEnd: Int = -1,
    ): MessagePage {
        val len = text.length
        val count = maxOf(1, ((len.toLong() + MESSAGE_PAGE_CHARS - 1) / MESSAGE_PAGE_CHARS).toInt())
        val index = requested.coerceIn(0, count - 1)
        fun boundary(offset: Int): Int {
            if (offset == 0 || offset >= len) return offset
            val safe = if (isLow(text[offset]) && isHigh(text[offset - 1])) offset - 1 else offset
            val offsetLong = offset.toLong()
            val matchStartLong = matchStart.toLong()
            val matchEndLong = matchEnd.toLong()
            if (matchStartLong >= offsetLong - MESSAGE_PAGE_CHARS &&
                matchStartLong < offsetLong &&
                matchEndLong > safe.toLong() &&
                matchEndLong < offsetLong + MESSAGE_PAGE_CHARS
            ) {
                return matchEnd.coerceIn(0, len)
            }
            return safe
        }
        val start = boundary(
            minOf(index.toLong() * MESSAGE_PAGE_CHARS, len.toLong()).toInt(),
        )
        val end = boundary(
            minOf((index.toLong() + 1) * MESSAGE_PAGE_CHARS, len.toLong()).toInt(),
        )
        return MessagePage(start = start, end = end, index = index, count = count)
    }
}

/**
 * Incremental chunk cache for streaming text: sealed chunks never change; only
 * the tail is re-cut while the text grows. A non-prefix replacement resets the
 * cache. Formerly Rust `text_layout::ChunksSession` behind
 * `textChunksNew/Free/Call`; now a plain Kotlin object held by
 * [StreamingTextChunks].
 */
internal class ChunksSession(maxChars: Int) {
    data class Advance(
        val reset: Boolean,
        /** Chunks newly sealed since the previous call. */
        val newlySealed: List<String>,
        /** The still-growing tail (at most `maxChars` units, may be empty). */
        val tail: String,
    )

    private val maxChars: Int = maxChars

    init {
        require(maxChars >= 2) { "maxChars must be >= 2" }
    }

    private var source: String = ""
    private val sealedChunks: MutableList<String> = ArrayList()
    private var sealedStart: Int = 0
    private var reported: Int = 0

    /**
     * Advances the cache to [text]. Returns the newly sealed chunks since the
     * previous call plus the still-growing tail. A non-prefix replacement clears
     * the cache and reports `reset = true`.
     */
    fun advance(text: String): Advance {
        val reset = !text.startsWith(source)
        if (reset) {
            sealedChunks.clear()
            sealedStart = 0
            reported = 0
        }
        source = text
        val len = text.length
        while (sealedStart.toLong() + maxChars.toLong() < len.toLong()) {
            val (chunk, next) = TextLayoutCore.nextChunk(text, sealedStart, maxChars)
            if (chunk.isNotEmpty()) sealedChunks.add(chunk)
            if (next <= sealedStart) break
            sealedStart = next
        }
        val newlySealed = if (reported < sealedChunks.size) {
            sealedChunks.subList(reported, sealedChunks.size).toList()
        } else {
            emptyList()
        }
        reported = sealedChunks.size
        val tail = if (sealedStart >= len) "" else text.substring(sealedStart, len)
        return Advance(reset = reset, newlySealed = newlySealed, tail = tail)
    }
}
