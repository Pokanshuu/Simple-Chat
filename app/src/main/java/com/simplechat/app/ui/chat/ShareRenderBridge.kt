package com.simplechat.app.ui.chat

import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.net.ReplyBlocks
import com.simplechat.core.shareRenderPlan
import com.simplechat.core.shareSectionUsesMarkdown as nativeShareSectionUsesMarkdown
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * P2-1 share-image text/plan bridge — thin JSON adapters and DTOs over Rust
 * `chat_runtime::p13_content::share_render` (FFI `shareRenderPlan` /
 * `shareSectionUsesMarkdown`). No grouping, chunking, range/surrogate or
 * decoding rule lives here; Canvas/CoreGraphics rendering and the Markdown /
 * formula / table block layout stay in [ShareRenderBlocks.kt].
 */

internal data class ShareImageText(val text: String, val reasoning: Boolean = false)

/**
 * Use one reasoning source; the legacy field often contains the same text as
 * the timeline. Grouping rules (hide reasoning by default / non-assistant,
 * legacy fallback only without non-blank thinking, adjacent merge, tool
 * metadata dropped) live in Rust `shareRenderPlan`; this wrapper only encodes
 * the message timeline and maps the FFI items.
 */
internal fun shareImageText(message: UiMessage, hideReasoning: Boolean = true): List<ShareImageText> {
    val timeline = ReplyBlocks.encode(message.timeline)
        ?.let { apiProfileJson.parseToJsonElement(it) } ?: JsonArray(emptyList())
    val request = buildJsonObject {
        put("op", "imageText")
        put("content", message.content)
        put("assistant", message.role == MessageRole.ASSISTANT)
        put("hideReasoning", hideReasoning)
        message.reasoning?.let { put("reasoning", it) }
        put("timeline", timeline)
    }
    val raw = shareRenderPlan(request.toString())
        ?: error("Share render plan rejected the imageText request")
    return apiProfileJson.parseToJsonElement(raw).jsonObject.getValue("items").jsonArray.map { element ->
        val item = element.jsonObject
        ShareImageText(
            text = item.getValue("text").jsonPrimitive.content,
            reasoning = item["reasoning"]?.jsonPrimitive?.boolean ?: false,
        )
    }
}

/** Share-section markdown switch: `!reasoning && (!user || excerpt)` (Rust-owned). */
internal fun shareSectionUsesMarkdown(user: Boolean, excerpt: Boolean, reasoning: Boolean): Boolean =
    nativeShareSectionUsesMarkdown(user, excerpt, reasoning)

/**
 * Bound native text layout, preserving every character and UTF-16 surrogate
 * pair. Lossless UTF-16 chunking, newline preference, protected formula/token
 * ranges and surrogate-pair handling live in Rust `shareRenderPlan`
 * (`boundedChunks`); the signature and default limit stay unchanged.
 */
internal fun boundedShareChunks(
    text: String,
    limit: Int = 6000,
    protected: List<IntRange> = emptyList(),
): List<String> {
    require(limit >= 2)
    val request = buildJsonObject {
        put("op", "boundedChunks")
        put("text", text)
        put("limit", limit)
        put("protected", JsonArray(protected.map { range ->
            buildJsonObject {
                put("first", range.first)
                put("last", range.last)
            }
        }))
    }
    val raw = shareRenderPlan(request.toString())
        ?: error("Share render plan rejected the boundedChunks request")
    return apiProfileJson.parseToJsonElement(raw).jsonObject.getValue("chunks").jsonArray
        .map { it.jsonPrimitive.content }
}
