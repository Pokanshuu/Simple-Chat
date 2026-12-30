package com.simplechat.app.ui.history

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Page size the history search page starts from and grows by on load-more.
 * (Former `chat_ui::history_search::PAGE_SIZE`.)
 */
internal const val HISTORY_SEARCH_PAGE_SIZE = 100

/**
 * Pure Kotlin history-search page lifecycle state machine (formerly
 * `chat_ui::history_search::HistorySearchState`): query, page size,
 * loading/error flags and the generation token that keeps stale database
 * results from overwriting newer state.
 *
 * `HistoryViewModel` used to keep all of this in Kotlin next to the `hits`
 * payload: `searchLimit`, a `SearchPage(query, hits, hasMore, isLoading,
 * failed)` flow, a debounce coroutine and several "cancel and start again"
 * branches. The flags, the paging arithmetic and the staleness rules now live
 * here; Compose still reads the returned snapshot, but only through the
 * Kotlin [HistorySearchController].
 *
 * What deliberately stays in Kotlin (data and side effects, not UI state):
 * the Room hits payload (`List<ConversationSearchHit>`), reading the current
 * search options from `SettingsStore`, the 180 ms debounce, cancelling the
 * previous repository collection, and calling `searchConversations`.
 *
 * Wire format is kept from the former Rust module and covered by tests:
 * - the state uses camelCase fields: `query`, `limit`, `isLoading`, `hasMore`,
 *   `failed`, `generation`;
 * - events are internally tagged with `type` and camelCase variant/field names:
 *   `{"type":"updateQuery","value":"needle"}`, `{"type":"loadMore"}`,
 *   `{"type":"results","generation":1,"received":101}`,
 *   `{"type":"failed","generation":1,"keepHits":true}` and
 *   `{"type":"restart","keepHits":false}`.
 *
 * ## Events
 *
 * - `updateQuery { value }` — the search box changed. A value equal to the
 *   stored (raw) query is a no-op, mirroring the old
 *   `if (value == query) return`. Any other value replaces the query verbatim
 *   (not trimmed), resets `limit` to [HISTORY_SEARCH_PAGE_SIZE], clears
 *   `hasMore`/`failed`, bumps `generation` and sets `isLoading` to
 *   `value.trim().isNotEmpty()`. The new generation invalidates every
 *   in-flight request, and the cleared page is what lets Kotlin drop the
 *   previous query's hits synchronously.
 * - `loadMore` — accepted only when the query is non-blank, `hasMore` is set
 *   and the page is not already loading. Bumps `limit` by
 *   [HISTORY_SEARCH_PAGE_SIZE], bumps `generation`, sets `isLoading` and clears
 *   a previous `failed` (a new attempt starts). `hasMore` is kept so a failed
 *   load-more can be retried. (The old Kotlin `copy(isLoading = true)` left
 *   `failed` set while such a retry was loading; clearing it is the one
 *   intentional snapshot difference. A page with kept hits renders the list,
 *   never the failed label, so the visible behaviour is unchanged.)
 * - `results { generation, received }` — the database answered with `received`
 *   rows for the `limit + 1` lookahead query. Accepted only for the current
 *   generation and a non-blank query; then `isLoading = false`, `failed = false`
 *   and `hasMore = received > limit`. Any other generation is ignored
 *   completely. Repeated results for the same generation are accepted because
 *   Room may re-emit the collected flow after a database change; the old code
 *   replaced the page on every emission too.
 * - `failed { generation, keepHits? }` — the database read failed. Accepted only
 *   for the current generation and a non-blank query; then `isLoading = false`
 *   and `failed = true`. `keepHits` (default `false`) says whether Kotlin is
 *   keeping the already-shown hits: `true` (a failed load-more) preserves
 *   `hasMore` so the user can retry; `false` (no hits on screen, or the first
 *   page failed after a re-search) clears `hasMore` to a plain failed page.
 * - `restart { keepHits? }` — re-run the *same* query without changing it or
 *   the current `limit`. This is the old "search options changed" call
 *   `startSearch(query)` (it did not reset `searchLimit`) and also models a
 *   retry of a failed query. It always bumps `generation` and sets
 *   `isLoading = true`. With `keepHits = false` (the default, used when the
 *   options change) it clears `hasMore` and `failed`, like the old
 *   `SearchPage(query = value, isLoading = true)`; Kotlin drops the hits.
 *   With `keepHits = true` it preserves `hasMore` and only clears `failed`,
 *   like `_searchPage.value.copy(isLoading = true)` for a retry (except that
 *   the stale failure flag is cleared while the retry loads). On a blank query
 *   it has nothing to run and normalizes to the idle blank page.
 *
 * ## Invariants (enforced by [normalized] after every event and restore)
 *
 * 1. `limit` is a positive multiple of [HISTORY_SEARCH_PAGE_SIZE] (at least 100).
 * 2. A blank query (`query.trim().isEmpty()`) is always an idle, empty page:
 *    `limit == 100`, `!isLoading`, `!hasMore`, `!failed`.
 * 3. `isLoading` and `failed` are mutually exclusive: a new attempt clears the
 *    previous failure and a finished attempt is never still loading.
 * 4. `generation` never decreases. Every accepted state-changing event bumps
 *    it by exactly one; no-ops and ignored/stale events never touch it.
 *
 * ## Staleness (generation) policy
 *
 * Every request Kotlin launches captures `(generation, limit)` from the
 * snapshot returned by `updateQuery` / `loadMore` / `restart`. Kotlin submits
 * the database answer with that generation, and only touches its `hits`
 * payload when the snapshot returned by [HistorySearchController] still
 * carries the same generation. Because `updateQuery`, `loadMore` and `restart`
 * each bump the generation, results or a failure from an older query or an
 * older load-more (or from before an options re-search) can never flip
 * `isLoading`, overwrite `hasMore`, mark `failed`, or replace the hits of the
 * current page.
 */

/** One history-search intent. JSON: `{"type":"<camelCase variant>", ...fields}`. */
@Serializable
internal sealed interface HistorySearchEvent {
    /** Search box changed to [value]; the same value as the stored query is a no-op. */
    @Serializable
    @SerialName("updateQuery")
    data class UpdateQuery(val value: String) : HistorySearchEvent

    /** Load the next page: only when idle and `hasMore`. */
    @Serializable
    @SerialName("loadMore")
    data object LoadMore : HistorySearchEvent

    /**
     * Database answer for the current generation with [received] rows fetched
     * for the `limit + 1` lookahead. Stale generations are ignored.
     */
    @Serializable
    @SerialName("results")
    data class Results(val generation: Long, val received: Int) : HistorySearchEvent

    /**
     * Database read failed for [generation]. [keepHits] says whether Kotlin
     * keeps the shown hits (preserving `hasMore` for a load-more retry).
     */
    @Serializable
    @SerialName("failed")
    data class Failed(val generation: Long, val keepHits: Boolean = false) : HistorySearchEvent

    /**
     * Re-run the same query (options changed / retry) without resetting query
     * or limit. [keepHits] preserves `hasMore` for a retry.
     */
    @Serializable
    @SerialName("restart")
    data class Restart(val keepHits: Boolean = false) : HistorySearchEvent
}

/** JSON dialect of the event object accepted by [HistorySearchController.dispatch]. */
internal val HistorySearchEventJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/** Encodes this event in the locked camelCase wire shape (used by tests / diagnostics). */
internal fun HistorySearchEvent.toJson(): String =
    HistorySearchEventJson.encodeToString(HistorySearchEvent.serializer(), this)

/**
 * Parses one event JSON. Malformed JSON, unknown `type`, missing required
 * fields, wrong field types and out-of-range unsigned values (`generation < 0`,
 * `received < 0`) return `null` and leave the state untouched.
 */
internal fun parseHistorySearchEvent(eventJson: String): HistorySearchEvent? {
    val obj = parseStrictJsonObject(eventJson) ?: return null
    val type = obj["type"].strictStringOrNull() ?: return null
    val validShape = when (type) {
        "updateQuery" -> obj.hasStrict("value") { it.strictStringOrNull() != null }
        "loadMore" -> true
        "results" -> obj.hasStrict("generation") { it.strictLongOrNull() != null } &&
            obj.hasStrict("received") { it.strictIntOrNull() != null }
        "failed" -> obj.hasStrict("generation") { it.strictLongOrNull() != null } &&
            obj.optionalStrict("keepHits") { it.strictBooleanOrNull() != null }
        "restart" -> obj.optionalStrict("keepHits") { it.strictBooleanOrNull() != null }
        else -> false
    }
    if (!validShape) return null
    val event = try {
        HistorySearchEventJson.decodeFromString(HistorySearchEvent.serializer(), eventJson)
    } catch (_: Exception) {
        return null
    }
    return when (event) {
        is HistorySearchEvent.Results ->
            event.takeIf { it.generation >= 0L && it.received >= 0 }
        is HistorySearchEvent.Failed ->
            event.takeIf { it.generation >= 0L }
        else -> event
    }
}

/**
 * Decodes a saved snapshot and repairs it to satisfy the invariants.
 *
 * A blank string restores the default; malformed JSON, a non-object shape, a
 * wrong field type or a negative `limit`/`generation` returns `null` so the
 * caller can decide how to recover ([HistorySearchController] starts from
 * defaults). Unknown fields are ignored and missing fields take their default.
 */
internal fun decodeHistorySearchState(savedJson: String): HistorySearchStateDto? {
    if (savedJson.trim().isEmpty()) return HistorySearchStateDto()
    // Validate the raw JSON strictly first: kotlinx.serialization coerces
    // quoted numbers/booleans even when not lenient, while the former serde
    // contract rejects wrong JSON types outright.
    val obj = parseStrictJsonObject(savedJson) ?: return null
    if (!obj.optionalStrict("query") { it.strictStringOrNull() != null }) return null
    if (!obj.optionalStrict("limit") { it.strictIntOrNull() != null }) return null
    if (!obj.optionalStrict("isLoading") { it.strictBooleanOrNull() != null }) return null
    if (!obj.optionalStrict("hasMore") { it.strictBooleanOrNull() != null }) return null
    if (!obj.optionalStrict("failed") { it.strictBooleanOrNull() != null }) return null
    if (!obj.optionalStrict("generation") { it.strictLongOrNull() != null }) return null
    val decoded = try {
        HistorySearchJson.decodeFromString(HistorySearchStateDto.serializer(), savedJson)
    } catch (_: Exception) {
        return null
    }
    // `limit` and `generation` were unsigned on the wire: a negative value is a
    // wrong shape (rejected), not something to repair.
    if (decoded.limit < 0 || decoded.generation < 0L) return null
    return decoded.normalized()
}

/**
 * Pure transition: returns the state after [event] without mutating this
 * snapshot. The input and the result are normalized.
 */
internal fun HistorySearchStateDto.apply(event: HistorySearchEvent): HistorySearchStateDto {
    var next = normalized()
    when (event) {
        is HistorySearchEvent.UpdateQuery -> {
            // Same raw value: keep the in-flight request, page size and
            // failures untouched (old `if (value == query) return`).
            if (event.value == next.query) return next
            next = next.copy(
                query = event.value,
                limit = HISTORY_SEARCH_PAGE_SIZE,
                isLoading = event.value.trim().isNotEmpty(),
                hasMore = false,
                failed = false,
                generation = next.generation.bump(),
            )
        }
        HistorySearchEvent.LoadMore -> {
            if (next.query.trim().isEmpty() || next.isLoading || !next.hasMore) return next
            next = next.copy(
                limit = next.limit.grow(),
                isLoading = true,
                failed = false,
                generation = next.generation.bump(),
            )
        }
        is HistorySearchEvent.Results -> {
            if (next.query.trim().isEmpty() || event.generation != next.generation) return next
            next = next.copy(
                isLoading = false,
                failed = false,
                hasMore = event.received > next.limit,
            )
        }
        is HistorySearchEvent.Failed -> {
            if (next.query.trim().isEmpty() || event.generation != next.generation) return next
            next = next.copy(
                isLoading = false,
                failed = true,
                // A failed load-more keeps the shown page (and its "load more"
                // affordance so the user can retry); a failed page without kept
                // hits is a plain failed page with no pagination.
                hasMore = event.keepHits && next.hasMore,
            )
        }
        is HistorySearchEvent.Restart -> {
            next = if (next.query.trim().isEmpty()) {
                // Nothing to re-run: normalize to the idle blank page.
                next.copy(
                    limit = HISTORY_SEARCH_PAGE_SIZE,
                    isLoading = false,
                    hasMore = false,
                    failed = false,
                    generation = next.generation.bump(),
                )
            } else if (event.keepHits) {
                next.copy(
                    isLoading = true,
                    failed = false,
                    generation = next.generation.bump(),
                )
            } else {
                next.copy(
                    isLoading = true,
                    hasMore = false,
                    failed = false,
                    generation = next.generation.bump(),
                )
            }
        }
    }
    return next.normalized()
}

/** Checks every invariant documented at the top of this file. */
internal fun HistorySearchStateDto.invariantsHold(): Boolean {
    val blank = query.trim().isEmpty()
    val pageShape = limit >= HISTORY_SEARCH_PAGE_SIZE && limit % HISTORY_SEARCH_PAGE_SIZE == 0
    val blankShape = !blank ||
        (limit == HISTORY_SEARCH_PAGE_SIZE && !isLoading && !hasMore && !failed)
    val activityShape = !(isLoading && failed)
    return pageShape && blankShape && activityShape
}

/**
 * Repairs every invariant deterministically:
 * - a limit that is not a positive multiple of [HISTORY_SEARCH_PAGE_SIZE] falls
 *   back to the default page size;
 * - a blank query drops every active flag and resets the limit;
 * - a snapshot that is both loading and failed keeps the loading attempt (and
 *   its generation) and drops the stale failure.
 */
internal fun HistorySearchStateDto.normalized(): HistorySearchStateDto {
    var next = this
    if (next.limit < HISTORY_SEARCH_PAGE_SIZE || next.limit % HISTORY_SEARCH_PAGE_SIZE != 0) {
        next = next.copy(limit = HISTORY_SEARCH_PAGE_SIZE)
    }
    if (next.query.trim().isEmpty()) {
        next = next.copy(
            limit = HISTORY_SEARCH_PAGE_SIZE,
            isLoading = false,
            hasMore = false,
            failed = false,
        )
    }
    if (next.isLoading) {
        next = next.copy(failed = false)
    }
    return next
}

/** `generation.saturating_add(1)` for the former unsigned 64-bit token. */
private fun Long.bump(): Long = if (this == Long.MAX_VALUE) Long.MAX_VALUE else this + 1L

/** `limit.saturating_add(PAGE_SIZE)` for the former unsigned 32-bit page size. */
private fun Int.grow(): Int =
    if (this > Int.MAX_VALUE - HISTORY_SEARCH_PAGE_SIZE) Int.MAX_VALUE else this + HISTORY_SEARCH_PAGE_SIZE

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

private fun JsonElement?.strictIntOrNull(): Int? {
    val primitive = this as? JsonPrimitive ?: return null
    if (primitive.isString || primitive is JsonNull) return null
    return primitive.content.toIntOrNull()
}

private fun JsonElement?.strictLongOrNull(): Long? {
    val primitive = this as? JsonPrimitive ?: return null
    if (primitive.isString || primitive is JsonNull) return null
    return primitive.content.toLongOrNull()
}

/** True when [name] is absent or its value satisfies [predicate]. */
private fun JsonObject.optionalStrict(name: String, predicate: (JsonElement?) -> Boolean): Boolean =
    !containsKey(name) || predicate(this[name])

/** True when [name] is present and its value satisfies [predicate]. */
private fun JsonObject.hasStrict(name: String, predicate: (JsonElement?) -> Boolean): Boolean =
    containsKey(name) && predicate(this[name])
