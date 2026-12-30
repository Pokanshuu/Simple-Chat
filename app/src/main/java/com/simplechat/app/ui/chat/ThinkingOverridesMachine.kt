package com.simplechat.app.ui.chat

import com.simplechat.app.data.ThinkingOverrideLimit
import kotlinx.serialization.json.JsonObject

/**
 * One thinking-overrides intent, ported one-for-one from the former Rust
 * `chat_ui::thinking_overrides::ThinkingOverridesEvent`.
 */
internal sealed interface ThinkingOverridesEvent {
    /** Pin a message's thinking panel open/closed (old `setThinkingExpanded`). */
    data class SetExpanded(val messageId: String, val expanded: Boolean) : ThinkingOverridesEvent

    /** Forget one message's manual state (old `clearThinkingOverride`). */
    data class Clear(val messageId: String) : ThinkingOverridesEvent

    /** Reset every pin. */
    data object Close : ThinkingOverridesEvent
}

/**
 * Pure Kotlin per-message thinking-override state machine (formerly
 * `chat_ui::thinking_overrides`).
 *
 * The map is an insertion-ordered list (`messageId -> expanded`):
 * - `setExpanded` inserts a new id at the tail, or updates an existing entry
 *   **in place** (Kotlin `LinkedHashMap`/`Map + Pair` keeps insertion order);
 * - when a *new* id arrives at capacity (`limit`, 1000 in the app), the oldest
 *   entries are evicted from the front; updating an existing id never evicts;
 * - `clear` removes one id (missing/blank id is a no-op);
 * - `close` resets the whole map.
 *
 * What stays in Compose: resolving the effective expansion policy
 * (`ThinkingDisplaySettings`), panel animation and render decisions.
 */

/** Capacity used by the app (mirrors Rust `THINKING_OVERRIDE_LIMIT`). */
internal const val ThinkingOverridesDefaultLimit: Int = ThinkingOverrideLimit

/** Lookup helper: `true`/`false` override, or `null` when the id is not pinned. */
internal fun ThinkingOverridesStateDto.getOverride(messageId: String): Boolean? =
    overrides.firstOrNull { it.messageId == messageId }?.expanded

/**
 * Normalization: drops blank ids, merges duplicate ids at the first occurrence
 * (last value wins, order preserved) and keeps only the newest [limit]
 * entries. A zero/negative limit is treated as one to keep the "newest write
 * fits" invariant.
 */
internal fun ThinkingOverridesStateDto.normalized(
    limit: Int = ThinkingOverridesDefaultLimit,
): ThinkingOverridesStateDto {
    val capacity = limit.coerceAtLeast(1)
    val merged = LinkedHashMap<String, Boolean>()
    for (entry in overrides) {
        if (entry.messageId.trim().isEmpty()) continue
        // LinkedHashMap keeps the original insertion position for existing keys.
        merged[entry.messageId] = entry.expanded
    }
    val entries = merged.map { (messageId, expanded) -> ThinkingOverrideDto(messageId, expanded) }
    val kept = if (entries.size > capacity) entries.drop(entries.size - capacity) else entries
    return ThinkingOverridesStateDto(overrides = kept)
}

/** Invariant: non-blank unique ids and at most [limit] entries. */
internal fun ThinkingOverridesStateDto.invariantsHold(
    limit: Int = ThinkingOverridesDefaultLimit,
): Boolean {
    if (overrides.size > limit.coerceAtLeast(1)) return false
    val ids = HashSet<String>()
    return overrides.all { entry ->
        entry.messageId.trim().isNotEmpty() && ids.add(entry.messageId)
    }
}

/** Pure transition: returns the state after [event] without mutating [this]. */
internal fun ThinkingOverridesStateDto.apply(
    event: ThinkingOverridesEvent,
    limit: Int = ThinkingOverridesDefaultLimit,
): ThinkingOverridesStateDto {
    val base = normalized(limit)
    val capacity = limit.coerceAtLeast(1)
    val next = when (event) {
        is ThinkingOverridesEvent.SetExpanded -> {
            if (event.messageId.trim().isEmpty()) return base
            val existingIndex = base.overrides.indexOfFirst { it.messageId == event.messageId }
            if (existingIndex >= 0) {
                base.copy(
                    overrides = base.overrides.mapIndexed { index, entry ->
                        if (index == existingIndex) entry.copy(expanded = event.expanded) else entry
                    },
                )
            } else {
                val kept = base.overrides.toMutableList()
                while (kept.size >= capacity) kept.removeAt(0)
                kept.add(ThinkingOverrideDto(messageId = event.messageId, expanded = event.expanded))
                base.copy(overrides = kept)
            }
        }

        is ThinkingOverridesEvent.Clear -> base.copy(
            overrides = base.overrides.filterNot { it.messageId == event.messageId },
        )

        ThinkingOverridesEvent.Close -> return ThinkingOverridesStateDto()
    }
    return next.normalized(limit)
}

/**
 * Parses one event JSON. `setExpanded` requires a string `messageId` and a
 * boolean `expanded`; `clear` requires a string `messageId`; `close` is a unit
 * event. Unknown fields are ignored on every event. Malformed JSON, wrong
 * types and missing required fields return `null`.
 */
internal fun parseThinkingOverridesEvent(eventJson: String): ThinkingOverridesEvent? = try {
    val obj = parseComposerJsonObject(eventJson)
    when (val type = obj.composerString("type")) {
        "setExpanded" -> ThinkingOverridesEvent.SetExpanded(
            messageId = obj.composerString("messageId"),
            expanded = obj.composerBoolean("expanded"),
        )

        "clear" -> ThinkingOverridesEvent.Clear(obj.composerString("messageId"))
        "close" -> ThinkingOverridesEvent.Close
        else -> throw ComposerWireException("unknown thinking overrides event type '$type'")
    }
} catch (_: Exception) {
    null
}

/**
 * Decodes a saved snapshot. Blank/null input restores defaults; malformed JSON,
 * non-object roots, wrong field types and non-object entries return `null`.
 * Unknown fields (including the non-wire `limit`) are ignored, missing fields
 * default and [normalized] drops blank ids / merges duplicates / trims to
 * [limit] entries. The wire never carries the eviction limit; the default is
 * 1000, with [limit] exposed for capacity tests.
 */
internal fun decodeThinkingOverridesState(
    savedJson: String?,
    limit: Int = ThinkingOverridesDefaultLimit,
): ThinkingOverridesStateDto? {
    if (savedJson == null || savedJson.trim().isEmpty()) return ThinkingOverridesStateDto()
    return try {
        val obj = parseComposerJsonObject(savedJson)
        val entries = if (!obj.containsKey("overrides")) {
            emptyList()
        } else {
            obj.composerArray("overrides").mapIndexed { index, element ->
                val entry = element as? JsonObject
                    ?: throw ComposerWireException("overrides[$index] must be an object")
                ThinkingOverrideDto(
                    messageId = entry.composerStringOrEmpty("messageId"),
                    expanded = entry.composerBooleanOrDefault("expanded", false),
                )
            }
        }
        ThinkingOverridesStateDto(overrides = entries).normalized(limit)
    } catch (_: Exception) {
        null
    }
}
