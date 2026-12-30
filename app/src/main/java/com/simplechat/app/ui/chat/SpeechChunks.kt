package com.simplechat.app.ui.chat

/**
 * System TTS imposes an input limit per utterance. Pure Kotlin [TextLayoutCore]
 * keeps every character and surrogate pair (原 Rust `text_layout::speech_chunks`).
 */
internal fun speechChunks(text: String, maxChars: Int): List<String> =
    TextLayoutCore.speechChunks(text, maxChars)
