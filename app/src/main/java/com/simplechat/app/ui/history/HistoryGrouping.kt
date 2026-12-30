package com.simplechat.app.ui.history

import com.simplechat.app.db.ConversationEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigInteger

/**
 * Pure Kotlin history-drawer time grouping (formerly Rust `chat_ui::history_groups`).
 *
 * `HistoryDrawer.kt`'s `groupConversations` and `HistoryViewModel.kt`'s former
 * `groupOf` bucket conversations. Grouping is a pure function of
 * `(id, pinned, updatedAt)` per conversation plus `now`; this file derives the
 * five [HistoryGroup] buckets in enum order, returning ids only so Kotlin can
 * map them back to the original `ConversationEntity` payload for rendering.
 * There is no JNI, no native handle, no retained state and no fallback path:
 * the derivation below is the only implementation.
 *
 * ### Wire contract (camelCase, kept for saved/derived snapshots and tests)
 *
 * - **Request.** `{conversations: [{id, pinned, updatedAt}], now}` — field
 *   order mirrors the former Rust request. `conversations` is the caller's list
 *   in display order; only the three fields grouping reads cross the boundary
 *   (`title`, `mode`, etc. stay in Kotlin). `now` is captured once by the
 *   caller (`System.currentTimeMillis()` by default).
 * - **Response.** `{groups: [{group, ids}]}`. `group` is one of `"PINNED"`,
 *   `"TODAY"`, `"YESTERDAY"`, `"LAST_7_DAYS"`, `"EARLIER"` — the [HistoryGroup]
 *   enum names, in that enum order. `ids` are the conversation ids of that
 *   group in the caller's input order. Only non-empty groups are emitted, so
 *   an empty input yields `{"groups":[]}`.
 *
 * ### Rules (identical to the old Kotlin `groupOf` + filter)
 *
 * - `pinned == true` → `PINNED`, regardless of `updatedAt` (a pinned
 *   conversation never appears in a time bucket).
 * - Otherwise let `day = 86_400_000` and `delta = now - updatedAt`:
 *   - `delta < day` → `TODAY` (this includes `delta == 0` and every negative
 *     delta, i.e. a conversation updated in the future);
 *   - `delta < 2 * day` → `YESTERDAY`;
 *   - `delta < 7 * day` → `LAST_7_DAYS`;
 *   - otherwise → `EARLIER`.
 *   Every comparison is strictly `<`: exactly `day` ago is `YESTERDAY`,
 *   exactly `2 * day` ago is `LAST_7_DAYS`, exactly `7 * day` ago is
 *   `EARLIER`. The subtraction is done in [BigInteger] (the former Rust
 *   `i128`), so no `Long` input can overflow it; the old Kotlin `Long`
 *   subtraction wrapped for differences outside the `Long` range, while no
 *   real epoch-millisecond timestamp comes close to that.
 * - Groups follow the enum order `PINNED, TODAY, YESTERDAY, LAST_7_DAYS,
 *   EARLIER`, skipping empty ones; inside a group the caller's input order is
 *   preserved exactly (the old `conversations.filter { groupOf(it, now) == group }`,
 *   including duplicate ids if the caller ever sent them to the derivation
 *   itself).
 *
 * ### Mapping back to `ConversationEntity`
 *
 * `ConversationEntity.id` is the Room primary key, so real ids are unique.
 * Because the derivation carries ids only, duplicate input ids could not be
 * mapped back unambiguously and [historyGroups] rejects them up front. The
 * returned ids are then resolved through the input id → entity map, preserving
 * group order and member order. Every structural invariant of a stable
 * partition is checked so a truncated, reordered or duplicated answer throws
 * instead of hiding or repeating a drawer row:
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
 * Which bucket a conversation belongs to is decided only by [historyGroupOf];
 * [mapHistoryGroupsResponse] validates the shape of an encoded response, not
 * the time rules.
 *
 * ### Failure policy
 *
 * Pure presentation logic must never fail silently: an empty group list would
 * hide every conversation from the drawer. [historyGroups] is total over its
 * inputs and cannot fail from missing native state; corrupt restore-like
 * response JSON or a response that violates the contract throws a clear
 * [IllegalStateException] (wrapping the cause where there is one).
 */

/** JSON dialect of the history-grouping request/response snapshots. */
internal val HistoryGroupingJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

// ── Request DTOs (property order mirrors the former Rust structs) ────────────

/** One conversation projected into the history-grouping request. */
@Serializable
internal data class HistoryConversationDto(
    val id: String,
    val pinned: Boolean,
    val updatedAt: Long,
)

/** Request of the history-grouping derivation; field order matches the wire. */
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

/** Response of the history-grouping derivation; field order matches the wire. */
@Serializable
internal data class HistoryGroupsResponseDto(
    val groups: List<HistoryGroupBucketDto>,
)

// ── Pure request builder ─────────────────────────────────────────────────────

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

// ── Pure derivation: (id, pinned, updatedAt) + now → ids per bucket ──────────

private const val DAY_MS = 86_400_000L
private val DAY_MS_BIG: BigInteger = BigInteger.valueOf(DAY_MS)
private val TWO_DAYS_MS_BIG: BigInteger = BigInteger.valueOf(2 * DAY_MS)
private val SEVEN_DAYS_MS_BIG: BigInteger = BigInteger.valueOf(7 * DAY_MS)

/**
 * Bucket of one conversation: the exact old Kotlin `groupOf(conversation, now)`.
 * Pinned always wins; the difference is computed in [BigInteger] so extreme
 * `Long` timestamps never wrap.
 */
internal fun historyGroupOf(conversation: HistoryConversationDto, now: Long): HistoryGroup {
    if (conversation.pinned) return HistoryGroup.PINNED
    val delta = BigInteger.valueOf(now).subtract(BigInteger.valueOf(conversation.updatedAt))
    return when {
        delta < DAY_MS_BIG -> HistoryGroup.TODAY
        delta < TWO_DAYS_MS_BIG -> HistoryGroup.YESTERDAY
        delta < SEVEN_DAYS_MS_BIG -> HistoryGroup.LAST_7_DAYS
        else -> HistoryGroup.EARLIER
    }
}

/** The exact uppercase wire name of a bucket, matching [HistoryGroup] enum order. */
internal fun historyGroupToWire(group: HistoryGroup): String = when (group) {
    HistoryGroup.PINNED -> "PINNED"
    HistoryGroup.TODAY -> "TODAY"
    HistoryGroup.YESTERDAY -> "YESTERDAY"
    HistoryGroup.LAST_7_DAYS -> "LAST_7_DAYS"
    HistoryGroup.EARLIER -> "EARLIER"
}

/** Maps one wire group name to [HistoryGroup]; only the five exact names are valid. */
internal fun historyGroupFromWire(name: String): HistoryGroup? = when (name) {
    "PINNED" -> HistoryGroup.PINNED
    "TODAY" -> HistoryGroup.TODAY
    "YESTERDAY" -> HistoryGroup.YESTERDAY
    "LAST_7_DAYS" -> HistoryGroup.LAST_7_DAYS
    "EARLIER" -> HistoryGroup.EARLIER
    else -> null
}

/**
 * Derives the history groups from [request] without any side effect or retained
 * state. Total over every request value: every conversation lands in exactly
 * one non-empty group, groups follow [HistoryGroup] enum order and members
 * keep the caller's order. Only ids are returned.
 */
internal fun historyGroupsResponse(request: HistoryGroupsRequestDto): HistoryGroupsResponseDto {
    // Old: HistoryGroup.entries.map { group ->
    //          group to conversations.filter { groupOf(it, now) == group } }
    //      .filter { it.second.isNotEmpty() }
    val groups = HistoryGroup.entries
        .map { group ->
            HistoryGroupBucketDto(
                group = historyGroupToWire(group),
                ids = request.conversations
                    .filter { historyGroupOf(it, request.now) == group }
                    .map { it.id },
            )
        }
        .filter { it.ids.isNotEmpty() }
    return HistoryGroupsResponseDto(groups)
}

// ── Strict wire decoding (serde-compatible field typing) ─────────────────────

/**
 * Opens the raw JSON strictly and requires a top-level object. Malformed JSON
 * and non-object shapes (`[]`, `null`, scalars) return `null`.
 *
 * The former Rust wire used serde, which rejects quoted numbers/booleans and
 * missing required fields. kotlinx.serialization's JSON codec accepts quoted
 * primitives for numeric/boolean fields even when not lenient, so every wire
 * object is shape-checked here before it is turned into a DTO.
 */
private fun parseStrictJsonObject(json: String): JsonObject? = try {
    Json.parseToJsonElement(json) as? JsonObject
} catch (_: Exception) {
    null
}

/**
 * Decodes and strictly validates one history-grouping request:
 * `{conversations: [{id, pinned, updatedAt}], now}`. Unknown fields are
 * ignored at every nesting level; missing required fields and wrong JSON types
 * return `null`.
 */
internal fun decodeHistoryGroupsRequest(json: String): HistoryGroupsRequestDto? {
    val obj = parseStrictJsonObject(json) ?: return null
    val conversationsElement = obj["conversations"] as? JsonArray ?: return null
    val conversations = ArrayList<HistoryConversationDto>(conversationsElement.size)
    for (element in conversationsElement) {
        val conversation = element as? JsonObject ?: return null
        val id = conversation["id"].strictStringOrNull() ?: return null
        val pinned = conversation["pinned"].strictBooleanOrNull() ?: return null
        val updatedAt = conversation["updatedAt"].strictLongOrNull() ?: return null
        conversations.add(HistoryConversationDto(id = id, pinned = pinned, updatedAt = updatedAt))
    }
    val now = obj["now"].strictLongOrNull() ?: return null
    return HistoryGroupsRequestDto(conversations = conversations, now = now)
}

/**
 * Decodes and strictly validates one history-grouping response:
 * `{groups: [{group, ids}]}`. `group` stays a plain string here so the
 * exact-name check stays in [historyGroupFromWire]; unknown fields are
 * ignored, while missing required fields / wrong JSON types return `null`.
 */
internal fun decodeHistoryGroupsResponse(json: String): HistoryGroupsResponseDto? {
    val obj = parseStrictJsonObject(json) ?: return null
    val groupsElement = obj["groups"] as? JsonArray ?: return null
    val groups = ArrayList<HistoryGroupBucketDto>(groupsElement.size)
    for (element in groupsElement) {
        val bucket = element as? JsonObject ?: return null
        val group = bucket["group"].strictStringOrNull() ?: return null
        val ids = bucket["ids"].strictStringListOrNull() ?: return null
        groups.add(HistoryGroupBucketDto(group = group, ids = ids))
    }
    return HistoryGroupsResponseDto(groups = groups)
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

private fun JsonElement?.strictLongOrNull(): Long? {
    val primitive = this as? JsonPrimitive ?: return null
    if (primitive.isString || primitive is JsonNull) return null
    return primitive.content.toLongOrNull()
}

private fun JsonElement?.strictStringListOrNull(): List<String>? {
    val array = this as? JsonArray ?: return null
    val values = ArrayList<String>(array.size)
    for (element in array) {
        values.add(element.strictStringOrNull() ?: return null)
    }
    return values
}

// ── Response mapping (pure; validates the stable-partition shape) ────────────

/**
 * Decodes an encoded `historyGroups` response and resolves every returned id
 * back to the exact input [ConversationEntity], preserving group order and
 * member order. See the file KDoc for the invariants checked; a `null`
 * response, unreadable JSON or any violated invariant throws
 * [IllegalStateException].
 */
internal fun mapHistoryGroupsResponse(
    responseJson: String?,
    conversations: List<ConversationEntity>,
): List<Pair<HistoryGroup, List<ConversationEntity>>> {
    val operation = "historyGroups"
    if (responseJson == null) {
        throw IllegalStateException(
            "$operation: response JSON returned null; history grouping derives its response in " +
                "Kotlin, so a null answer is never valid",
        )
    }
    val response = decodeHistoryGroupsResponse(responseJson)
        ?: throw IllegalStateException("$operation: could not decode the response JSON")
    return mapHistoryGroups(response, conversations)
}

/** Resolves each bucket's ids back to the input entities and checks the stable partition. */
private fun mapHistoryGroups(
    response: HistoryGroupsResponseDto,
    conversations: List<ConversationEntity>,
): List<Pair<HistoryGroup, List<ConversationEntity>>> {
    val operation = "historyGroups"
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
                "$operation: response group #$groupIndex has unknown group \"${bucket.group}\"; " +
                    "expected one of PINNED, TODAY, YESTERDAY, LAST_7_DAYS, EARLIER",
            )
        if (previousGroup != null && group.ordinal <= previousGroup.ordinal) {
            throw IllegalStateException(
                "$operation: response groups are not in HistoryGroup enum order " +
                    "(${previousGroup.name} before ${group.name} at group #$groupIndex)",
            )
        }
        previousGroup = group
        if (bucket.ids.isEmpty()) {
            throw IllegalStateException(
                "$operation: response group #$groupIndex (${group.name}) has no ids; " +
                    "only non-empty groups may be returned",
            )
        }
        var previousInputIndex = -1
        val members = bucket.ids.map { id ->
            val inputIndex = indexById[id]
                ?: throw IllegalStateException(
                    "$operation: response group #$groupIndex (${group.name}) references " +
                        "unknown conversation id \"$id\"",
                )
            if (inputIndex <= previousInputIndex) {
                throw IllegalStateException(
                    "$operation: response group #$groupIndex (${group.name}) must list " +
                        "conversation ids in input order, without duplicates; \"$id\" is out of order",
                )
            }
            previousInputIndex = inputIndex
            if (!seenIds.add(id)) {
                throw IllegalStateException(
                    "$operation: response returns conversation id \"$id\" more than once",
                )
            }
            conversations[inputIndex]
        }
        group to members
    }
    if (seenIds.size != conversations.size) {
        throw IllegalStateException(
            "$operation: response must cover every input conversation exactly once " +
                "(${seenIds.size} ids returned for ${conversations.size} conversations)",
        )
    }
    return grouped
}

// ── Public-to-the-package entry point ────────────────────────────────────────

/**
 * Groups [conversations] into the history-drawer sections, in [HistoryGroup]
 * enum order and keeping the caller's input order inside each group.
 *
 * [now] defaults to the current wall clock and is captured once per call. The
 * derivation is pure and runs synchronously on the caller's thread (the drawer
 * calls it inside `remember(conversations)`); it retains no state between
 * calls and is safe from any thread.
 *
 * Returns the exact input [ConversationEntity] instances mapped back by id.
 * Throws [IllegalStateException] if the input contains duplicate ids (they
 * cannot be mapped back unambiguously) or if an encoded response would violate
 * the stable-partition contract — never returns an empty list as a silent
 * failure (an empty input legitimately yields an empty list).
 */
internal fun historyGroups(
    conversations: List<ConversationEntity>,
    now: Long = System.currentTimeMillis(),
): List<Pair<HistoryGroup, List<ConversationEntity>>> {
    val request = historyGroupsRequest(conversations, now)
    val response = historyGroupsResponse(request)
    return mapHistoryGroups(response, conversations)
}
