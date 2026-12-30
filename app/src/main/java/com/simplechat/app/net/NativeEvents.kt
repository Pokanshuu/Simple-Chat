package com.simplechat.app.net

import com.simplechat.core.decodePayload
import kotlinx.serialization.json.*

/** Only maps Rust's tagged event values. Wire-field precedence lives in the Rust SSE payload decoder. */
internal fun decodeNativeEvents(data: String): List<StreamEvent> {
    val payload = checkNotNull(decodePayload(data)) { "Native SSE decoding failed" }
    val events = Json.parseToJsonElement(payload).jsonArray
    return events.map { element ->
        val event = element.jsonObject
        val value = event.getValue("value")
        fun field(name: String) = value.jsonObject[name]?.jsonPrimitive?.contentOrNull
        when (val kind = event.getValue("kind").jsonPrimitive.content) {
            "text_delta" -> StreamEvent.Content(value.jsonPrimitive.content)
            "reasoning_delta" -> StreamEvent.Reasoning(value.jsonPrimitive.content)
            "stopped" -> StreamEvent.Stopped(value.jsonPrimitive.content)
            "title" -> StreamEvent.Title(value.jsonPrimitive.content)
            "tool" -> StreamEvent.ToolCallDelta(field("index")!!.toInt(), field("id"), field("name"), field("arguments"))
            "citation" -> StreamEvent.CitationDelta(0, Citation(checkNotNull(field("url")), field("title")))
            "usage" -> StreamEvent.Usage(field("prompt_tokens")?.toInt() ?: 0, field("completion_tokens")?.toInt() ?: 0,
                field("cache_hit_tokens")?.toInt())
            "error" -> StreamEvent.Error(checkNotNull(field("message")))
            else -> error("Unknown native stream event: $kind")
        }
    }
}
