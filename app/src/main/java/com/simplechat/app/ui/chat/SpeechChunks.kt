package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.apiProfileJson
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** System TTS imposes an input limit per utterance. Rust keeps every character and surrogate pair. */
internal fun speechChunks(text: String, maxChars: Int): List<String> {
    val request = buildJsonObject {
        put("op", "speechChunks")
        put("text", text)
        put("maxChars", maxChars)
    }
    val raw = requireNotNull(NativeCore.textLayoutPlan(request.toString())) {
        "maxChars must be >= 2"
    }
    return apiProfileJson.parseToJsonElement(raw).jsonArray.map { it.jsonPrimitive.content }
}
