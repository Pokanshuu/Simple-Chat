package com.simplechat.app.ui.history

import com.simplechat.app.data.NativeCore
import com.simplechat.app.db.ConversationEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Kotlin boundary of the stateless history-drawer time grouping owned by Rust
 * (`chat_ui::history_groups`).
 *
 * `HistoryDrawer.kt`'s `groupConversations` and `HistoryViewModel.kt`'s
 * `groupOf` used to bucket conversations in Kotlin. Grouping is a pure function
 * of `(id, pinned, updatedAt)` per conversation plus `now`, so it now lives in
 * Rust and is reached through one **stateless** JNI function —
 * `NativeCore.historyGroups(requestJson)`: no handle, no registry and no
 * retained state (the nine stateful UI registries stay nine), one request JSON
 * in and one response JSON out. Kotlin still owns the `ConversationEntity`
 * payload, builds the request and maps the returned ids back to the original
 * conversation objects for rendering.
 *
 * ### Wire contract (camelCase, locked on both sides by tests)
 *
 * - **Request.** `{conversations: [{id, pinned, updatedAt}], now}` — field
 *   order mirrors Rust. `conversations` is the caller's list in display order;
 *   only the three fields grouping reads cross the bridge (`title`, `mode`,
 *   etc. stay in Kotlin). `now` is captured once by the caller
 *   (`System.currentTimeMillis()` by default) and sent verbatim.
 * - **Response.** `{groups: [{group, ids}]}`. `group` is one of `"PINNED"`,
 *   `"TODAY"`, `"YESTERDAY"`, `"LAST_7_DAYS"`, `"EARLIER"` — the
 *   [HistoryGroup] enum names, in that enum order. `ids` are the
 *   conversation ids of that group in the caller's input order. Only non-empty
 *   groups are emitted, so an empty input yields `{"groups":[]}`.
 *
 * `crates/chat-ui/src/history_groups.rs` is the single source of truth for the
 * rules (pinned wins over the timestamp; `delta = now - updatedAt`; strict `<`
 * at one day, two days and seven days; negative deltas and equal timestamps
 * land in `TODAY`; enum order; input order inside a group). Kotlin never
 * re-evaluates those rules.
 *
 * ### Mapping back to `ConversationEntity`
 *
 * `ConversationEntity.id` is the Room primary key, so real ids are unique.
 * Because the response carries ids only, duplicate input ids could not be
 * mapped back unambiguously and are rejected up front. The returned ids are
 * then resolved through the input id → entity map, preserving group order and
 * member order. Every structural invariant of a stable partition is checked so
 * a truncated, reordered or duplicated native answer throws instead of hiding
 * or repeating a drawer row:
 *
 * - every group name must be one of the five exact wire names;
 * - groups must follow [HistoryGroup] enum order (strictly increasing, so a
 *   repeated or out-of-order bucket is rejected);
 * - no group may have an empty `ids` list;
 * - every returned id must be an input conversation id;
 * - inside a group the ids must be a strictly increasing subsequence of the
 *   input order (no reordering, no duplicates inside a group);
 * - no id may appear in more than one group, and the groups together must
 *   cover every input conversation exactly once.
 *
 * Which bucket a conversation belongs to is decided only by Rust; the checks
 * above validate the shape of the answer, not the time rules.
 *
 * ### Failure policy
 *
 * Pure presentation logic must never fail silently: an empty group list would
 * hide every conversation from the drawer. There is **no Kotlin fallback
 * implementation**. If [NativeCore.enabled] is `false`, the request cannot be
 * encoded, the JNI call throws, Rust answers `null` (invalid request / panic /
 * JNI failure) or the response is unreadable or violates the contract, these
 * helpers throw a clear [IllegalStateException] (wrapping the cause where
 * there is one). An empty input returns an empty list only after a successful
 * native round trip. Request builders are pure and never call JNI; the single
 * native round trip is in [historyGroups].
 */
internal val HistoryGroupingJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

// ── Request DTOs (property order mirrors the Rust structs) ───────────────────

/** One conversation projected into the history-grouping request. */
@Serializable
internal data class HistoryConversationDto(
    val id: String,
    val pinned: Boolean,
    val updatedAt: Long,
)

/** Request of `NativeCore.historyGroups`; field order matches Rust. */
@Serializable
internal data class HistoryGroupsRequestDto(
    val conversations: List<HistoryConversationDto>,
    val now: Long,
)

// ── Response DTOs (all fields required; an unknown group name is rejected) ──

/**
 * One returned group. `group` stays a `String` here so an unknown or
 * wrong-case bucket is reported by name instead of as a generic decode error.
 */
@Serializable
internal data class HistoryGroupBucketDto(
    val group: String,
    val ids: List<String>,
)

/** Response of `NativeCore.historyGroups`; field order matches Rust. */
@Serializable
internal data class HistoryGroupsResponseDto(
    val groups: List<HistoryGroupBucketDto>,
)

// ── Pure request builder (no JNI) ────────────────────────────────────────────

/** Projects one conversation into the history-grouping DTO. */
internal fun historyConversationDto(conversation: ConversationEntity): HistoryConversationDto =
    HistoryConversationDto(
        id = conversation.id,
        pinned = conversation.pinned,
        updatedAt = conversation.updatedAt,
    )

/** Builds the history-grouping request, preserving the caller's order. */
internal fun historyGroupsRequest(
    conversations: List<ConversationEntity>,
    now: Long,
): HistoryGroupsRequestDto = HistoryGroupsRequestDto(
    conversations = conversations.map(::historyConversationDto),
    now = now,
)

// ── Native availability + error helpers ─────────────────────────────────────

/**
 * Fails loudly when the native library is unavailable. There is no Kotlin
 * fallback grouping: silently returning an empty list would hide every
 * conversation from the drawer and duplicate the Rust rules.
 *
 * [enabled] exists only as a test seam; production callers always use the
 * default [NativeCore.enabled].
 */
internal fun requireHistoryGroupingNative(operation: String, enabled: Boolean = NativeCore.enabled) {
    check(enabled) {
        "$operation requires the Rust android_bridge library, but NativeCore.enabled is false " +
            "(RUST_ENABLED=false). History-drawer time grouping lives in Rust only and is not " +
            "duplicated in Kotlin."
    }
}

private inline fun encodeHistoryGroupingRequest(operation: String, encode: () -> String): String =
    try {
        encode()
    } catch (failure: Throwable) {
        throw IllegalStateException("$operation: could not encode the request JSON", failure)
    }

private inline fun callHistoryGrouping(operation: String, jniName: String, call: () -> String?): String? =
    try {
        call()
    } catch (failure: Throwable) {
        throw IllegalStateException("$operation: NativeCore.$jniName threw", failure)
    }

// ── Response mapping (pure; also the validation seam for native answers) ─────

/** Maps one wire group name to [HistoryGroup]; only the five exact names are valid. */
private fun historyGroupFromWire(name: String): HistoryGroup? = when (name) {
    "PINNED" -> HistoryGroup.PINNED
    "TODAY" -> HistoryGroup.TODAY
    "YESTERDAY" -> HistoryGroup.YESTERDAY
    "LAST_7_DAYS" -> HistoryGroup.LAST_7_DAYS
    "EARLIER" -> HistoryGroup.EARLIER
    else -> null
}

/**
 * Decodes a `historyGroups` response and resolves every returned id back to
 * the exact input [ConversationEntity], preserving group order and member
 * order. See the file KDoc for the invariants checked; a `null` response,
 * unreadable JSON or any violated invariant throws [IllegalStateException].
 */
internal fun mapHistoryGroupsResponse(
    responseJson: String?,
    conversations: List<ConversationEntity>,
): List<Pair<HistoryGroup, List<ConversationEntity>>> {
    val operation = "historyGroups"
    if (responseJson == null) {
        throw IllegalStateException(
            "$operation: NativeCore.historyGroups returned null for a well-formed request; " +
                "the Rust history-grouping derivation is the only implementation",
        )
    }
    val response = try {
        HistoryGroupingJson.decodeFromString(HistoryGroupsResponseDto.serializer(), responseJson)
    } catch (failure: Throwable) {
        throw IllegalStateException("$operation: could not decode the native response JSON", failure)
    }
    // ConversationEntity.id is the Room primary key, so real ids are unique.
    // The response carries ids only; duplicate input ids could not be mapped
    // back unambiguously, so they are rejected instead of silently picking one.
    val indexById = HashMap<String, Int>(conversations.size)
    conversations.forEachIndexed { index, conversation ->
        val previous = indexById.put(conversation.id, index)
        if (previous != null) {
            throw IllegalStateException(
                "$operation: input conversations contain duplicate id \"${conversation.id}\" " +
                    "at indexes $previous and $index; ids cannot be mapped unambiguously",
            )
        }
    }
    val seenIds = HashSet<String>(conversations.size)
    var previousGroup: HistoryGroup? = null
    val grouped = response.groups.mapIndexed { groupIndex, bucket ->
        val group = historyGroupFromWire(bucket.group)
            ?: throw IllegalStateException(
                "$operation: native response group #$groupIndex has unknown group \"${bucket.group}\"; " +
                    "expected one of PINNED, TODAY, YESTERDAY, LAST_7_DAYS, EARLIER",
            )
        if (previousGroup != null && group.ordinal <= previousGroup.ordinal) {
            throw IllegalStateException(
                "$operation: native response groups are not in HistoryGroup enum order " +
                    "(${previousGroup.name} before ${group.name} at group #$groupIndex)",
            )
        }
        previousGroup = group
        if (bucket.ids.isEmpty()) {
            throw IllegalStateException(
                "$operation: native response group #$groupIndex (${group.name}) has no ids; " +
                    "only non-empty groups may be returned",
            )
        }
        var previousInputIndex = -1
        val members = bucket.ids.map { id ->
            val inputIndex = indexById[id]
                ?: throw IllegalStateException(
                    "$operation: native response group #$groupIndex (${group.name}) references " +
                        "unknown conversation id \"$id\"",
                )
            if (inputIndex <= previousInputIndex) {
                throw IllegalStateException(
                    "$operation: native response group #$groupIndex (${group.name}) must list " +
                        "conversation ids in input order, without duplicates; \"$id\" is out of order",
                )
            }
            previousInputIndex = inputIndex
            if (!seenIds.add(id)) {
                throw IllegalStateException(
                    "$operation: native response returns conversation id \"$id\" more than once",
                )
            }
            conversations[inputIndex]
        }
        group to members
    }
    if (seenIds.size != conversations.size) {
        throw IllegalStateException(
            "$operation: native response must cover every input conversation exactly once " +
                "(${seenIds.size} ids returned for ${conversations.size} conversations)",
        )
    }
    return grouped
}

// ── Stateless JNI round trip (one request JSON in, one response JSON out) ───

/**
 * Groups [conversations] into the history-drawer sections through the
 * stateless Rust JNI function `NativeCore.historyGroups`; this is what
 * [groupConversations] delegates to.
 *
 * [now] is sent verbatim and defaults to the current wall clock. The call runs
 * synchronously on the caller's thread (the drawer calls it inside
 * `remember(conversations)`, like the old in-Kotlin filter) and is safe from
 * any thread: the JNI function is pure and retains no state.
 *
 * Throws [IllegalStateException] when native is disabled, the call fails or
 * the response is `null` / unreadable / inconsistent — never returns an empty
 * list as a silent failure (an empty input legitimately yields an empty list
 * from Rust).
 */
internal fun historyGroups(
    conversations: List<ConversationEntity>,
    now: Long = System.currentTimeMillis(),
): List<Pair<HistoryGroup, List<ConversationEntity>>> {
    val operation = "historyGroups"
    requireHistoryGroupingNative(operation)
    val requestJson = encodeHistoryGroupingRequest(operation) {
        HistoryGroupingJson.encodeToString(
            HistoryGroupsRequestDto.serializer(),
            historyGroupsRequest(conversations, now),
        )
    }
    val responseJson = callHistoryGrouping(operation, "historyGroups") {
        NativeCore.historyGroups(requestJson)
    }
    return mapHistoryGroupsResponse(responseJson, conversations)
}
