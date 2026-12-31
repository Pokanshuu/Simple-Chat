package com.simplechat.app.ui.chat

/**
 * Long-message pagination window (display/scroll derivation, kept on the host
 * per P2-3).
 *
 * Text/TTS chunking and the incremental streaming cache moved to Rust
 * `chat_runtime::text_layout` (FFI `textChunks`, `speechChunks`,
 * `TextChunksSession`; see `TextChunks.kt` / `SpeechChunks.kt`). What remains
 * here is the former Rust `chat_ui::text_layout::message_page` UI rule: an 8,000-unit
 * page window for very large messages. Page boundaries never split a surrogate
 * pair; when a search hit spans the boundary the boundary is moved so the hit
 * stays whole on one page, and the next page starts exactly where the previous
 * one ended.
 *
 * `messagePage` is a display/scroll derivation (the host chooses pages and
 * renders them), so it is classified `KEEP_PLATFORM`/`ui-state` with a
 * `rule-relocation` note rather than migrated again.
 */
internal object TextLayoutCore {
    private fun isHigh(unit: Char): Boolean = unit in '\uD800'..'\uDBFF'
    private fun isLow(unit: Char): Boolean = unit in '\uDC00'..'\uDFFF'

    /**
     * A bounded [MESSAGE_PAGE_CHARS]-unit page window. Offsets count UTF-16
     * code units; invalid/stale page requests clamp inside `0 until count`.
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
