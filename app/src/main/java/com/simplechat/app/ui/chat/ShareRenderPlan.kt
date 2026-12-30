package com.simplechat.app.ui.chat

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Share-image text planning and bounded chunking, ported one-for-one from the
 * former Rust `chat_ui::share_render` (Round 203).
 *
 * Rust owned the reasoning/text grouping used by long screenshots and the
 * lossless UTF-16 chunker that protects math/token ranges and surrogate pairs.
 * This pure Kotlin port keeps the exact `plan` request/response JSON shapes so
 * the existing wrapper (`ShareRenderBlocks.kt`) and the former Rust tests map
 * over unchanged:
 *
 * - request: `{"op":"imageText","content":...,"assistant":...,"hideReasoning":...,
 *   "reasoning":...,"timeline":[...]}` or
 *   `{"op":"boundedChunks","text":...,"limit":N,"protected":[{"first":..,"last":..}]}`
 * - response: `{"items":[{"text":...,"reasoning":...}]}` or `{"chunks":[...]}`
 * - invalid requests fail closed (`null`), matching the former JNI wrapper's
 *   `Option<String>`: malformed JSON, non-object root, wrong field types
 *   (quoted numbers/booleans, `null` for non-optional fields, wrong array
 *   shapes), unknown `op`, `limit < 2`/missing `limit` and missing/invalid
 *   `text` for chunking all produce no plan.
 *
 * Serialization of the response uses `buildJsonObject(...).toString()`; both
 * the wrapper and tests parse it back with `apiProfileJson`/`Json`, so key
 * order is not part of the contract (the former serde output was compared as a
 * parsed value in tests too).
 */

/** One image-text run: either answer body or reasoning. */
internal data class ShareRenderTextItem(val text: String, val reasoning: Boolean)

/** One protected UTF-16 range (`first..=last`), formerly `ProtectedRange`. */
internal data class ShareRenderProtectedRange(val first: Long = 0L, val last: Long = 0L)

/**
 * Strictly decoded `share_render` request (formerly `RenderRequest` with
 * struct-level `#[serde(default)]`). Every field except `op`/`content` defaults
 * to its former serde default when missing; an explicit `null` or wrong type
 * where serde required a value is a decode error.
 */
internal data class ShareRenderRequest(
    val op: String = "",
    val content: String = "",
    val assistant: Boolean = false,
    val hideReasoning: Boolean = false,
    val reasoning: String? = null,
    val timeline: List<JsonElement> = emptyList(),
    val text: String? = null,
    val limit: Long? = null,
    /** The JSON field is `protected` (a Kotlin keyword); mapped here from the request. */
    val protectedRanges: List<ShareRenderProtectedRange> = emptyList(),
)

/**
 * Strictly decodes one render request. Throws [ChatUiWireException] on
 * malformed JSON / wrong shapes or types; callers (`shareRenderPlan`) turn
 * that into `null` (fail closed).
 */
internal fun decodeShareRenderRequest(requestJson: String): ShareRenderRequest {
    val obj = parseChatUiJsonObject(requestJson)
    return ShareRenderRequest(
        op = obj.optionalUiStringDefaultEmpty("op"),
        content = obj.optionalUiStringDefaultEmpty("content"),
        assistant = obj.optionalUiBoolean("assistant"),
        hideReasoning = obj.optionalUiBoolean("hideReasoning"),
        reasoning = obj.optionalUiStringOrNull("reasoning"),
        timeline = obj.optionalUiValueArray("timeline"),
        text = obj.optionalUiStringOrNull("text"),
        limit = obj.optionalUiLongOrNull("limit"),
        protectedRanges = obj.optionalUiObjectArray("protected").map { range ->
            ShareRenderProtectedRange(
                first = range.optionalUiLong("first"),
                last = range.optionalUiLong("last"),
            )
        },
    )
}

/** `Option<i64>` with serde default `0` on a struct whose fields default. */
private fun JsonObject.optionalUiLong(field: String): Long =
    if (!containsKey(field)) 0L else requiredUiLong(field)

/** Extracts a string property from a timeline block; non-objects/non-strings yield `null`. */
private fun JsonElement.blockString(field: String): String? {
    val obj = this as? JsonObject ?: return null
    val value = obj[field] as? JsonPrimitive ?: return null
    if (!value.isString) return null
    return value.content
}

private fun JsonElement.blockType(): String? = blockString("type")

private fun appendGroup(
    items: MutableList<ShareRenderTextItem>,
    pending: StringBuilder,
    isReasoning: Boolean,
    text: String,
    reasoning: Boolean,
): Boolean {
    if (reasoning != isReasoning && pending.isNotEmpty()) {
        items += ShareRenderTextItem(pending.toString(), isReasoning)
        pending.setLength(0)
    }
    pending.append(text)
    return reasoning
}

/**
 * Image text grouping: hide reasoning by default and for non-assistant
 * messages; fall back to the legacy `reasoning` field only when the timeline
 * has no non-blank thinking block; otherwise merge adjacent thinking/text
 * timeline blocks in order, dropping tool/unknown blocks and never emitting
 * their private metadata.
 */
internal fun shareImageTextItems(request: ShareRenderRequest): List<ShareRenderTextItem> {
    val items = mutableListOf<ShareRenderTextItem>()
    fun body() = ShareRenderTextItem(request.content, false)
    if (request.hideReasoning || !request.assistant) {
        items += body()
        return items
    }
    val hasThinking = request.timeline.any { block ->
        block.blockType() == "thinking" &&
            block.blockString("thinking")?.trim()?.isNotEmpty() == true
    }
    if (!hasThinking) {
        val legacy = request.reasoning?.takeIf { it.trim().isNotEmpty() }
        if (legacy != null) items += ShareRenderTextItem(legacy, true)
        items += body()
        return items
    }
    val pending = StringBuilder()
    var isReasoning = false
    var hasAnswer = false
    for (block in request.timeline) {
        when (block.blockType()) {
            "text" -> {
                val text = block.blockString("text") ?: ""
                if (text.isNotEmpty()) {
                    hasAnswer = true
                    isReasoning = appendGroup(items, pending, isReasoning, text, false)
                }
            }

            "thinking" -> {
                val thought = block.blockString("thinking") ?: ""
                if (thought.trim().isNotEmpty()) {
                    isReasoning = appendGroup(items, pending, isReasoning, thought, true)
                }
            }
        }
    }
    if (pending.isNotEmpty()) items += ShareRenderTextItem(pending.toString(), isReasoning)
    if (!hasAnswer) items += body()
    return items
}

/**
 * Bounded UTF-16 chunking: every code unit is preserved in order, each chunk
 * is at most `limit` UTF-16 units, a newline in the second half of the window
 * is preferred as the cut, complete protected ranges are not split (the cut
 * moves before the range, or past it when it already started), surrogate pairs
 * are never split, and invalid limits fail closed.
 *
 * Returns `null` when `limit` is missing or below 2 (the former `?` / `if
 * limit < 2 { return None }`). An empty/absent `text` yields an empty list.
 */
internal fun boundedShareChunks(request: ShareRenderRequest): List<String>? {
    val limit = request.limit ?: return null
    if (limit < 2) return null
    val source = request.text ?: ""
    val length = source.length
    val out = mutableListOf<String>()
    var start = 0
    var rangeIndex = 0
    while (start < length) {
        var end = minOf(start.toLong() + limit, length.toLong()).toInt()
        if (end < length) {
            // Prefer a newline that is not too close to the window start.
            var newline = -1
            var probe = end - 1
            while (probe >= start) {
                if (source[probe] == '\n') {
                    newline = probe
                    break
                }
                probe--
            }
            if (newline >= 0 && newline.toLong() > start.toLong() + limit / 2) {
                end = newline + 1
            }
            while (rangeIndex < request.protectedRanges.size && request.protectedRanges[rangeIndex].last < end.toLong()) {
                rangeIndex++
            }
            if (rangeIndex < request.protectedRanges.size) {
                val range = request.protectedRanges[rangeIndex]
                if (end.toLong() > range.first) {
                    end = if (range.first > start.toLong()) {
                        range.first.toInt()
                    } else {
                        // Clamp to the text length: a range running past the end
                        // must not address outside the Chunk source. (Rust only
                        // ever receives in-bounds token ranges here.)
                        (range.last + 1).coerceAtLeast(0L).coerceAtMost(length.toLong()).toInt()
                    }
                }
            }
            if (end < length && end > 0 &&
                source[end - 1].isHighSurrogate() && source[end].isLowSurrogate()
            ) {
                end -= 1
            }
        }
        if (end <= start) end = minOf(start.toLong() + limit, length.toLong()).toInt()
        out += source.substring(start, end)
        start = end
    }
    return out
}

/**
 * Plans one share-render request and returns the response JSON, or `null` when
 * the request is invalid (fail-closed, like the former JNI `plan`).
 */
internal fun shareRenderPlan(requestJson: String): String? {
    val request = try {
        decodeShareRenderRequest(requestJson)
    } catch (_: Exception) {
        return null
    }
    return when (request.op) {
        "imageText" -> buildJsonObject {
            put(
                "items",
                buildJsonArray {
                    shareImageTextItems(request).forEach { item ->
                        add(
                            buildJsonObject {
                                put("text", item.text)
                                put("reasoning", item.reasoning)
                            },
                        )
                    }
                },
            )
        }.toString()

        "boundedChunks" -> boundedShareChunks(request)?.let { chunks ->
            buildJsonObject {
                put(
                    "chunks",
                    buildJsonArray {
                        chunks.forEach { add(JsonPrimitive(it)) }
                    },
                )
            }.toString()
        }

        else -> null
    }
}
