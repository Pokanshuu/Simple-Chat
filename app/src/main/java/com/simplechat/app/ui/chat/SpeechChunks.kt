package com.simplechat.app.ui.chat

import com.simplechat.core.TextLayoutException
import com.simplechat.core.speechTextChunks as nativeSpeechTextChunks

/**
 * System TTS imposes an input limit per utterance. The chunking rule lives in
 * Rust `chat_runtime::text_layout::speech_chunks` (FFI `speechTextChunks`): hard
 * cuts under `maxChars` UTF-16 units that keep every character and never split
 * a surrogate pair (no newline preference, unlike `textChunks`).
 *
 * The wrapper keeps the old call-site signature under the name
 * `speechTextChunks` (the old Kotlin `speechChunks` helper is retired; the FFI
 * export is named `speech_text_chunks` to avoid colliding with it) and maps
 * Rust's `InvalidMaxChars` back to
 * `IllegalArgumentException("maxChars must be >= 2")` (the old Kotlin
 * `require(maxChars >= 2)`).
 */
internal fun speechTextChunks(text: String, maxChars: Int): List<String> =
    try {
        nativeSpeechTextChunks(text, maxChars)
    } catch (_: TextLayoutException) {
        throw IllegalArgumentException("maxChars must be >= 2")
    }
