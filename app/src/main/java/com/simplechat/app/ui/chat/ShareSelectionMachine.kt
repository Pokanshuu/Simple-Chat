package com.simplechat.app.ui.chat

import kotlinx.serialization.json.JsonObject

/**
 * The part of a [MessageShareGroup] the selection state machine needs: its id,
 * whether it can be shared/deleted right now, and the message ids it contains.
 * Messages themselves stay in Kotlin; the groups' `available` flag is still
 * derived from message data ([messageShareGroups]) by the caller and passed in.
 */
internal data class ShareSelectionGroup(
    val id: String,
    val available: Boolean,
    val messageIds: List<String>,
)

/**
 * One selection intent, ported one-for-one from the former Rust
 * `chat_ui::share_selection::ShareSelectionEvent` (6 events).
 *
 * Wire JSON (`{"type":"<camelCase variant>", ...}`):
 * - `{"type":"begin","messageId":"m","groups":[{"id":"g","available":true,"messageIds":["m"]}]}`
 * - `{"type":"toggle","groupId":"g","available":true}`
 * - `{"type":"toggleAll","availableIds":["g"]}`
 * - `{"type":"reconcile","availableIds":["g"]}`
 * - `{"type":"close"}`
 * - `{"type":"setSelected","ids":["g"]}`
 */
internal sealed interface ShareSelectionEvent {
    /** Long-press/enter selection on `messageId`; first available group containing it wins. */
    data class Begin(val messageId: String, val groups: List<ShareSelectionGroup>) : ShareSelectionEvent

    /** Add `groupId` or remove it when already selected; unavailable groups / inactive are ignored. */
    data class Toggle(val groupId: String, val available: Boolean) : ShareSelectionEvent

    /** "Select all" set semantics; an empty available set clears the selection. */
    data class ToggleAll(val availableIds: List<String>) : ShareSelectionEvent

    /** Keep only selected ids still listed in `availableIds`, in existing order. */
    data class Reconcile(val availableIds: List<String>) : ShareSelectionEvent

    /** Leave selection mode; the controller stays usable for a later [Begin]. */
    data object Close : ShareSelectionEvent

    /** Replace the selection with `ids`, deduplicated in first-seen order. */
    data class SetSelected(val ids: List<String>) : ShareSelectionEvent
}

/**
 * Pure Kotlin chat share / multi-select delete group-selection state machine
 * (formerly Rust `chat_ui::share_selection`, the 10th independent stateful UI
 * registry).
 *
 * Business rules (the old `MessageShareSelection` semantics):
 * - `begin` activates only when `messageId` belongs to an *available* group.
 *   It then selects exactly that group's id (the first matching group wins).
 *   When no available group contains the message, the state is left completely
 *   unchanged — an already active selection survives a `begin` for a
 *   streaming/deleted message, matching the old `?: return`.
 * - `toggle` adds/removes one group id and ignores unavailable groups.
 *   Deselecting the last id keeps the session active.
 * - `toggleAll` uses set semantics: when every available id is already
 *   selected, the selection is cleared; otherwise it becomes exactly the set
 *   of available ids (stale ids are dropped). With no available ids the
 *   "everything is selected" check is vacuously true, so the selection is
 *   cleared while the session stays active.
 * - `reconcile` keeps only still-available ids in their existing order; it
 *   never opens or closes the session (an empty result keeps `active`).
 * - `close` returns to the default (inactive, empty) snapshot and is
 *   idempotent; another `begin` may follow on the same controller.
 * - `toggle`, `toggleAll`, `reconcile` and `setSelected` are ignored while
 *   inactive: they carry no intent to enter selection mode, and an inactive
 *   snapshot is always empty.
 *
 * Invariants (enforced by [normalized] after every event and restore):
 * 1. An inactive snapshot has no selected ids: `!active => selectedIds.isEmpty()`.
 *    The converse is not required: `toggleAll` clearing a full selection (or
 *    toggling off the last id) keeps the session active with nothing selected.
 * 2. `selectedIds` never contains duplicates.
 *
 * This deliberately keeps the R (2.0.0-r) semantics where `active` is an
 * independent flag, not derived from `selectedIds` (main e49c4a2 derived
 * `active` from a non-empty set). The delete-mode UI needs an active-but-empty
 * session: `toggleAll` clearing everything and deselecting the last group keep
 * the delete bar visible with a count of 0, and `Rust` tests / `MessageShareTest`
 * lock that behavior.
 */
internal object ShareSelectionMachine {
    fun defaultState(): ShareSelectionStateDto = ShareSelectionStateDto()

    /** Deduplicates ids in first-seen order. */
    fun dedupe(ids: List<String>): List<String> {
        val seen = HashSet<String>()
        return ids.filter { seen.add(it) }
    }

    /**
     * Repairs every invariant deterministically:
     * - an inactive snapshot drops any selected ids;
     * - an active snapshot drops duplicate ids while keeping first-seen order.
     */
    fun normalized(state: ShareSelectionStateDto): ShareSelectionStateDto {
        if (!state.active) return state.copy(selectedIds = emptyList())
        return state.copy(selectedIds = dedupe(state.selectedIds))
    }

    /** Invariants: `!active => empty`, and no duplicate selected ids. */
    fun invariantsHold(state: ShareSelectionStateDto): Boolean =
        (state.active || state.selectedIds.isEmpty()) &&
            state.selectedIds.distinct().size == state.selectedIds.size

    /** Pure transition: returns the state after [event] without mutating [current]. */
    fun apply(current: ShareSelectionStateDto, event: ShareSelectionEvent): ShareSelectionStateDto {
        val base = normalized(current)
        val next = when (event) {
            is ShareSelectionEvent.Begin -> {
                // First available group containing the message, like the old
                // `groups.firstOrNull { it.available && it.messages.any { ... } }`.
                val found = event.groups.firstOrNull { group ->
                    group.available && group.messageIds.any { it == event.messageId }
                }
                // No match is the old `?: return`: keep the previous state
                // (including an active selection) untouched.
                if (found == null) {
                    base
                } else {
                    base.copy(active = true, selectedIds = listOf(found.id))
                }
            }

            is ShareSelectionEvent.Toggle -> {
                if (base.active && event.available) {
                    if (event.groupId in base.selectedIds) {
                        base.copy(selectedIds = base.selectedIds.filterNot { it == event.groupId })
                    } else {
                        base.copy(selectedIds = base.selectedIds + event.groupId)
                    }
                } else {
                    base
                }
            }

            is ShareSelectionEvent.ToggleAll -> {
                if (base.active) {
                    // Set semantics: dedupe first-seen so the snapshot never
                    // contains duplicates. `containsAll(empty)` is true, so an
                    // empty available set clears the selection while keeping the
                    // session active.
                    val available = dedupe(event.availableIds)
                    if (available.all { it in base.selectedIds }) {
                        base.copy(selectedIds = emptyList())
                    } else {
                        base.copy(selectedIds = available)
                    }
                } else {
                    base
                }
            }

            is ShareSelectionEvent.Reconcile -> {
                if (base.active) {
                    val valid = event.availableIds.toSet()
                    base.copy(selectedIds = base.selectedIds.filter { it in valid })
                } else {
                    base
                }
            }

            ShareSelectionEvent.Close -> base.copy(active = false, selectedIds = emptyList())

            is ShareSelectionEvent.SetSelected -> {
                if (base.active) base.copy(selectedIds = dedupe(event.ids)) else base
            }
        }
        return normalized(next)
    }

    /**
     * Parses one event JSON. Required fields/shapes follow the former serde
     * derives exactly; unknown `type`, snake_case names, missing required
     * fields and wrong types (quoted numbers/booleans, `null` where a value is
     * required, wrong array element types) are rejected. Unknown extra fields
     * on a known event are ignored.
     */
    fun parseEvent(eventJson: String): ShareSelectionEvent? = try {
        val obj = parseChatUiJsonObject(eventJson)
        when (val type = obj.requiredUiString("type")) {
            "begin" -> ShareSelectionEvent.Begin(
                messageId = obj.requiredUiString("messageId"),
                groups = obj.requiredUiObjectArray("groups").map(::parseGroup),
            )

            "toggle" -> ShareSelectionEvent.Toggle(
                groupId = obj.requiredUiString("groupId"),
                available = obj.requiredUiBoolean("available"),
            )

            "toggleAll" -> ShareSelectionEvent.ToggleAll(obj.requiredUiStringArray("availableIds"))
            "reconcile" -> ShareSelectionEvent.Reconcile(obj.requiredUiStringArray("availableIds"))
            "close" -> ShareSelectionEvent.Close
            "setSelected" -> ShareSelectionEvent.SetSelected(obj.requiredUiStringArray("ids"))
            else -> throw ChatUiWireException("unknown share selection event type '$type'")
        }
    } catch (_: Exception) {
        null
    }

    private fun parseGroup(obj: JsonObject): ShareSelectionGroup = ShareSelectionGroup(
        id = obj.requiredUiString("id"),
        available = obj.requiredUiBoolean("available"),
        messageIds = obj.requiredUiStringArray("messageIds"),
    )

    /**
     * Strict snapshot decode matching the former Rust `restore`: `null`/blank
     * input restores defaults; malformed JSON, a non-object root and wrong
     * field types throw; unknown fields are ignored, missing fields take their
     * defaults and inconsistent-but-well-typed snapshots are normalized.
     */
    fun restoreStrict(savedJson: String?): ShareSelectionStateDto {
        if (savedJson == null || savedJson.trim().isEmpty()) return defaultState()
        val obj = parseChatUiJsonObject(savedJson)
        return normalized(
            ShareSelectionStateDto(
                active = obj.optionalUiBoolean("active"),
                selectedIds = obj.optionalUiStringArray("selectedIds"),
            ),
        )
    }

    /** Lenient snapshot decode: corrupt/wrong-shape input starts from defaults. */
    fun restore(savedJson: String?): ShareSelectionStateDto = try {
        restoreStrict(savedJson)
    } catch (_: Exception) {
        defaultState()
    }
}
