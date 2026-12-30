package com.simplechat.app.ui.common

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Pure Kotlin page-level open-row menu state machine (formerly
 * `chat_ui::row_menu_state`).
 *
 * Favorites rows, favorite-folder sheet rows, message rows and history drawer
 * rows keep one context menu open per list. This state machine owns which
 * stable row key is open (`null` = none) instead of one Compose `menuOpen`
 * boolean per row; rows read [isOpen], long-press/click calls
 * [RowMenuStateController.open], dismiss/select calls
 * [RowMenuStateController.dismiss]. A single page-level holder avoids creating
 * one state holder per row while scrolling a list.
 *
 * Menu layout, press position, animation, callbacks and rendering stay
 * Compose. Wire default: `{"openTarget":null}`. Events: `open{target}`
 * (blank target clears), `close`, `reset` (defaults, idempotent).
 *
 * Restore cleans blank targets, ignores unknown fields, treats blank input as
 * defaults and rejects wrong types / non-object JSON.
 */

/** One row-menu intent. JSON: `{"type":"<camelCase variant>", ...fields}`. */
@Serializable
internal sealed interface RowMenuEvent {
    /** Make [target] the open row; a blank target clears the open row. */
    @Serializable
    @SerialName("open")
    data class Open(val target: String) : RowMenuEvent

    /** Dismiss the open menu (idempotent). */
    @Serializable
    @SerialName("close")
    data object Close : RowMenuEvent

    /** Reset to defaults (same result as [Close]). */
    @Serializable
    @SerialName("reset")
    data object Reset : RowMenuEvent
}

/** JSON dialect of the event object accepted by [RowMenuStateController.dispatch]. */
internal val RowMenuEventJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/** Encodes this event in the locked camelCase wire shape (used by tests / diagnostics). */
internal fun RowMenuEvent.toJson(): String =
    RowMenuEventJson.encodeToString(RowMenuEvent.serializer(), this)

/**
 * Parses one event JSON. Malformed JSON, unknown `type`, missing required
 * fields and wrong field types return `null` and leave the state untouched.
 */
internal fun parseRowMenuEvent(eventJson: String): RowMenuEvent? {
    val obj = parseStrictJsonObject(eventJson) ?: return null
    val type = obj["type"].strictStringOrNull() ?: return null
    val validShape = when (type) {
        "open" -> obj.containsKey("target") && obj["target"].strictStringOrNull() != null
        "close", "reset" -> true
        else -> false
    }
    if (!validShape) return null
    return try {
        RowMenuEventJson.decodeFromString(RowMenuEvent.serializer(), eventJson)
    } catch (_: Exception) {
        null
    }
}

/**
 * Pure transition: normalizes the input, applies [event] and normalizes the
 * result. Opening a row replaces the previous target (one menu page-wide); a
 * blank target opens nothing; non-blank targets are stored verbatim (no
 * trimming) so key equality stays exact.
 */
internal fun RowMenuStateDto.apply(event: RowMenuEvent): RowMenuStateDto {
    val next = normalized()
    val applied = when (event) {
        is RowMenuEvent.Open -> next.copy(openTarget = cleanTarget(event.target))
        RowMenuEvent.Close, RowMenuEvent.Reset -> RowMenuStateDto()
    }
    return applied.normalized()
}

/**
 * Decodes a saved snapshot. Blank input restores the default; malformed JSON,
 * a non-object shape or a wrong field type returns `null` so the caller can
 * decide how to recover ([RowMenuStateController] starts from defaults).
 * Unknown fields are ignored and missing fields take their default.
 */
internal fun decodeRowMenuState(savedJson: String): RowMenuStateDto? {
    if (savedJson.trim().isEmpty()) return RowMenuStateDto()
    // Validate the raw JSON strictly first: kotlinx.serialization coerces
    // quoted primitives, while the serde contract rejects wrong JSON types.
    val obj = parseStrictJsonObject(savedJson) ?: return null
    if (obj.containsKey("openTarget")) {
        val target = obj["openTarget"]
        if (target !is JsonNull && target.strictStringOrNull() == null) return null
    }
    return try {
        RowMenuStateJson.decodeFromString(RowMenuStateDto.serializer(), savedJson).normalized()
    } catch (_: Exception) {
        null
    }
}

/** True while [target]'s row is the one whose menu is open; blank never matches. */
internal fun RowMenuStateDto.isOpen(target: String): Boolean =
    target.trim().isNotEmpty() && openTarget == target

/** Invariant: an open target is always non-blank. */
internal fun RowMenuStateDto.invariantsHold(): Boolean =
    openTarget == null || openTarget.trim().isNotEmpty()

/** Repairs the invariant: blank targets become `null`; non-blank targets are verbatim. */
internal fun RowMenuStateDto.normalized(): RowMenuStateDto =
    if (openTarget == null) this else copy(openTarget = cleanTarget(openTarget))

private fun cleanTarget(target: String?): String? =
    target?.takeUnless { it.trim().isEmpty() }

// ── Strict JSON helpers (serde-compatible field typing) ──────────────────────

/** Parses JSON strictly and requires a top-level object; malformed/non-object input is `null`. */
private fun parseStrictJsonObject(json: String): JsonObject? = try {
    Json.parseToJsonElement(json) as? JsonObject
} catch (_: Exception) {
    null
}

private fun JsonElement?.strictStringOrNull(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content
