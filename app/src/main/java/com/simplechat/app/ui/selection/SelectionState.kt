package com.simplechat.app.ui.selection

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Pure Kotlin multi-select state machine (formerly `chat_ui::selection`).
 *
 * Both `HistoryViewModel` (the conversation drawer) and `FavoritesScreen` keep
 * one selection session in a [SelectionStateDto] snapshot: which screen owns
 * the session (`history` / `favorites`) and which entity ids are selected, in
 * selection order. Compose reads the snapshot through [SelectionController]
 * and forwards intents as [SelectionEvent] values. Nothing here depends on
 * Android, Compose or JNI.
 *
 * What deliberately stays at the call sites (side effects and data, not UI
 * state): the selected conversations/favorites themselves, pinning/deleting/
 * assigning folders, which sheet or confirmation dialog is open, and the
 * derived "visible items" that decide when to prune.
 *
 * Wire format is kept from the former Rust module and covered by tests:
 * - states use camelCase fields: `owner`, `active`, `selectedIds`;
 * - events are internally tagged with `type` and camelCase variant/field
 *   names, for example `{"type":"enter","owner":"history","initial":"id"}`,
 *   `{"type":"toggle","id":"id"}`, `{"type":"exit"}`,
 *   `{"type":"setSelected","ids":["a","b"]}` or
 *   `{"type":"prune","validIds":["a","b"]}`.
 *
 * Invariants (enforced by [normalized], checked after every event and after
 * restoring a snapshot):
 * 1. Outside an active session both `owner` and `selectedIds` are empty:
 *    `!active => owner == "" && selectedIds.isEmpty()`.
 * 2. A non-empty selection implies an active session:
 *    `selectedIds.isNotEmpty() => active`. The converse is not required:
 *    `Enter { initial: null }` opens a session with nothing selected yet.
 * 3. `selectedIds` never contains duplicates; toggling and pruning preserve
 *    insertion order (toggling an id off and back on appends it at the end).
 * 4. An active session always has a non-blank `owner`; a session cannot be
 *    opened without one. `Exit` clears the owner too, so an exited snapshot is
 *    byte-identical to [SelectionStateDto].
 *
 * `owner` is an open string so new screens can join without a wire break; the
 * two current values are `history` and `favorites`
 * ([SelectionController.OWNER_HISTORY] / [SelectionController.OWNER_FAVORITES]).
 */

/** One multi-select intent. JSON: `{"type":"<camelCase variant>", ...fields}`. */
@Serializable
internal sealed interface SelectionEvent {
    /**
     * Open (or restart) a selection session for [owner]. The selected list is
     * always replaced — `[initial]` when given, `[]` otherwise — so an `Enter`
     * from a previous session never leaks old ids. A blank owner cannot own a
     * session and normalizes to the inactive default state.
     */
    @Serializable
    @SerialName("enter")
    data class Enter(val owner: String, val initial: String? = null) : SelectionEvent

    /**
     * Add [id] to the selection, or remove it when already selected. Toggling
     * off then on appends [id] at the end. Ignored while no session is active.
     */
    @Serializable
    @SerialName("toggle")
    data class Toggle(val id: String) : SelectionEvent

    /**
     * Close the session: `active = false`, `selectedIds = []` and `owner = ""`.
     * Idempotent.
     */
    @Serializable
    @SerialName("exit")
    data object Exit : SelectionEvent

    /**
     * Replace the selection with [ids], deduplicated in first-seen order. Used
     * by "select all" and callers that compute a selection set in bulk. Ignored
     * while no session is active: it carries no owner, so it cannot implicitly
     * open one; `[]` while active keeps the session open.
     */
    @Serializable
    @SerialName("setSelected")
    data class SetSelected(val ids: List<String>) : SelectionEvent

    /**
     * Keep only the currently valid ids ([validIds]), in their existing order.
     * Used when the visible set shrinks after data changes. An empty valid set
     * clears the ids but keeps the session active (the UI decides to [Exit]).
     * Ignored while no session is active.
     */
    @Serializable
    @SerialName("prune")
    data class Prune(val validIds: List<String>) : SelectionEvent
}

/** JSON dialect of the event object accepted by [SelectionController.dispatch]. */
internal val SelectionEventJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/** Encodes this event in the locked camelCase wire shape (used by tests / diagnostics). */
internal fun SelectionEvent.toJson(): String =
    SelectionEventJson.encodeToString(SelectionEvent.serializer(), this)

/**
 * Parses one event JSON. Malformed JSON, unknown `type`, missing required
 * fields, wrong field types and snake_case wire names return `null` and leave
 * the caller's state untouched (the controller never mutates on rejection).
 */
internal fun parseSelectionEvent(eventJson: String): SelectionEvent? {
    val obj = parseStrictJsonObject(eventJson) ?: return null
    val type = obj["type"].strictStringOrNull() ?: return null
    val validShape = when (type) {
        "enter" -> obj.hasStrict("owner") { it.strictStringOrNull() != null } &&
            obj.optionalStrict("initial") { it is JsonNull || it.strictStringOrNull() != null }
        "toggle" -> obj.hasStrict("id") { it.strictStringOrNull() != null }
        "exit" -> true
        "setSelected" -> obj.hasStrict("ids") { it.strictStringListOrNull() != null }
        "prune" -> obj.hasStrict("validIds") { it.strictStringListOrNull() != null }
        else -> false
    }
    if (!validShape) return null
    return try {
        SelectionEventJson.decodeFromString(SelectionEvent.serializer(), eventJson)
    } catch (_: Exception) {
        null
    }
}

/**
 * Decodes a saved snapshot and repairs it to satisfy the invariants.
 *
 * A blank string restores the default; malformed JSON, a non-object shape or a
 * wrong field type returns `null` so the caller can decide how to recover
 * ([SelectionController] starts from defaults). Unknown fields are ignored and
 * missing fields take their default.
 */
internal fun decodeSelectionState(savedJson: String): SelectionStateDto? {
    if (savedJson.trim().isEmpty()) return SelectionStateDto()
    // The raw JSON is validated strictly first: kotlinx.serialization accepts
    // quoted numbers/booleans for primitive fields even when not lenient, while
    // the former serde contract rejects wrong JSON types outright.
    val obj = parseStrictJsonObject(savedJson) ?: return null
    if (!obj.optionalStrict("owner") { it.strictStringOrNull() != null }) return null
    if (!obj.optionalStrict("active") { it.strictBooleanOrNull() != null }) return null
    if (!obj.optionalStrict("selectedIds") { it.strictStringListOrNull() != null }) return null
    return try {
        SelectionJson.decodeFromString(SelectionStateDto.serializer(), savedJson).normalized()
    } catch (_: Exception) {
        null
    }
}

/**
 * Pure transition: returns the state after [event] without mutating this
 * snapshot. The input and the result are normalized.
 */
internal fun SelectionStateDto.apply(event: SelectionEvent): SelectionStateDto {
    var next = normalized()
    when (event) {
        is SelectionEvent.Enter -> {
            // Always reset: the previous session's ids never survive.
            next = next.copy(
                owner = event.owner,
                active = true,
                selectedIds = listOfNotNull(event.initial),
            )
        }
        is SelectionEvent.Toggle -> if (next.active) {
            val index = next.selectedIds.indexOf(event.id)
            next = if (index >= 0) {
                next.copy(selectedIds = next.selectedIds.filterIndexed { i, _ -> i != index })
            } else {
                next.copy(selectedIds = next.selectedIds + event.id)
            }
        }
        SelectionEvent.Exit -> {
            next = next.copy(active = false, selectedIds = emptyList())
            // `normalized` also clears the owner of an inactive session.
        }
        is SelectionEvent.SetSelected -> if (next.active) {
            val deduped = LinkedHashSet<String>(event.ids.size)
            event.ids.forEach { deduped.add(it) }
            next = next.copy(selectedIds = deduped.toList())
        }
        is SelectionEvent.Prune -> if (next.active) {
            val valid = event.validIds.toHashSet()
            next = next.copy(selectedIds = next.selectedIds.filter { it in valid })
        }
    }
    return next.normalized()
}

/** Checks every invariant documented at the top of this file. */
internal fun SelectionStateDto.invariantsHold(): Boolean {
    val ownerShape = if (active) owner.trim().isNotEmpty() else owner.isEmpty()
    // `!active => selected empty` is the same statement as
    // `selected non-empty => active`.
    val selectionShape = active || selectedIds.isEmpty()
    val unique = selectedIds.size == selectedIds.toSet().size
    return ownerShape && selectionShape && unique
}

/**
 * Repairs every invariant deterministically:
 * - an inactive session drops its owner and selected ids;
 * - an active session drops duplicate ids while keeping first-seen order;
 * - an active session without a non-blank owner is not a session at all, so it
 *   falls back to the default inactive state.
 */
internal fun SelectionStateDto.normalized(): SelectionStateDto {
    if (!active) {
        return if (owner.isEmpty() && selectedIds.isEmpty()) {
            this
        } else {
            copy(owner = "", selectedIds = emptyList())
        }
    }
    val deduped = LinkedHashSet<String>(selectedIds.size).apply { addAll(selectedIds) }.toList()
    if (owner.trim().isEmpty()) {
        return copy(owner = "", active = false, selectedIds = emptyList())
    }
    return if (deduped == selectedIds) this else copy(selectedIds = deduped)
}

// ── Strict JSON helpers (serde-compatible field typing) ──────────────────────

/** Parses JSON strictly and requires a top-level object; malformed/non-object input is `null`. */
private fun parseStrictJsonObject(json: String): JsonObject? = try {
    Json.parseToJsonElement(json) as? JsonObject
} catch (_: Exception) {
    null
}

private fun JsonElement?.strictStringOrNull(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonElement?.strictBooleanOrNull(): Boolean? {
    val primitive = this as? JsonPrimitive ?: return null
    if (primitive.isString || primitive is JsonNull) return null
    return when (primitive.content) {
        "true" -> true
        "false" -> false
        else -> null
    }
}

private fun JsonElement?.strictStringListOrNull(): List<String>? {
    val array = this as? JsonArray ?: return null
    val values = ArrayList<String>(array.size)
    for (element in array) {
        values.add(element.strictStringOrNull() ?: return null)
    }
    return values
}

/** True when [name] is absent or its value satisfies [predicate]. */
private fun JsonObject.optionalStrict(name: String, predicate: (JsonElement?) -> Boolean): Boolean =
    !containsKey(name) || predicate(this[name])

/** True when [name] is present and its value satisfies [predicate]. */
private fun JsonObject.hasStrict(name: String, predicate: (JsonElement?) -> Boolean): Boolean =
    containsKey(name) && predicate(this[name])
