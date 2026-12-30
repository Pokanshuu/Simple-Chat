package com.simplechat.app.ui.chat

import kotlinx.serialization.json.JsonObject

/**
 * One path-scroll intent, ported one-for-one from the former Rust
 * `chat_ui::path_scroll::PathScrollEvent` (4 events).
 *
 * Wire JSON (`{"type":"<camelCase variant>", ...}`):
 * - `{"type":"queueReplacement","messageId":"m1","branchKey":"...","replacementId":"...","visibleRows":[{"key":"...","offset":40}]}`
 * - `{"type":"queueVisible","visibleRows":[...]}`
 * - `{"type":"resolve","rowKeys":["..."]}`
 * - `{"type":"clear"}`
 */
internal sealed interface PathScrollEvent {
    /** Queue replacement anchors (`branchKey` > mapped `messageId` > others). */
    data class QueueReplacement(
        val messageId: String,
        val branchKey: String,
        val replacementId: String,
        val visibleRows: List<PathRowAnchorDto>,
    ) : PathScrollEvent

    /** Queue deletion anchors (first still-visible row wins). */
    data class QueueVisible(val visibleRows: List<PathRowAnchorDto>) : PathScrollEvent

    /** Consume pending anchors against the rebuilt row keys. */
    data class Resolve(val rowKeys: List<String>) : PathScrollEvent

    /** Forget pending anchors and the last resolved request. */
    data object Clear : PathScrollEvent
}

/**
 * Pure Kotlin one-shot path-scroll anchoring state machine (formerly Rust
 * `chat_ui::path_scroll`, the 14th independent stateful UI registry).
 *
 * Rebuilding the message path (switching variants, regenerating, deleting a
 * message or a group of selected versions) replaces rows under the same keys
 * or shifts their indices. This replaces the old Compose `MessagePathAnchor` +
 * growing `anchorTopSpace` content padding + `pathRebuilding` flag:
 *
 * - `pending` — candidate anchors captured from the visible rows before the
 *   path rebuild, in priority order;
 * - `request` — the single scroll request produced by the last [Resolve], or
 *   `null` when nothing could be resolved. It is consumed by the next
 *   queue/clear/resolve, never replayed.
 *
 * Anchors carry the row `key` and its LazyColumn `offset` (which excludes top
 * content padding and may be negative). The resolved `scrollOffset` is the
 * negated offset (`Int.MIN_VALUE` saturates to `Int.MAX_VALUE`), i.e. the
 * signed `scrollToItem` / `requestScrollToItem` value that puts the row back at
 * its previous viewport position; short lists clamp naturally at their bounds,
 * with no cumulative padding.
 *
 * Invariants: pending anchors have non-blank unique keys, request has a
 * non-blank `rowKey`, and `pending` and `request` are never both set.
 */
internal object PathScrollMachine {
    fun defaultState(): PathScrollStateDto = PathScrollStateDto()

    /** Drops blank keys and duplicate keys (first occurrence, including offset, wins). */
    fun cleanRows(rows: List<PathRowAnchorDto>): List<PathRowAnchorDto> {
        val seen = HashSet<String>()
        val out = ArrayList<PathRowAnchorDto>(rows.size)
        for (row in rows) {
            if (row.key.trim().isNotEmpty() && seen.add(row.key)) out += row
        }
        return out
    }

    /**
     * Candidate priority mirrors the old `replacementPathAnchors`: the
     * branch/footer row first (the control the user tapped must not move), then
     * the replaced main message row mapped to `replacementId` as fallback, then
     * the remaining visible rows in order (excluding the old message/branch
     * keys, de-duplicated).
     */
    fun replacementCandidates(
        messageId: String,
        branchKey: String,
        replacementId: String,
        visibleRows: List<PathRowAnchorDto>,
    ): List<PathRowAnchorDto> {
        val rows = cleanRows(visibleRows)
        val validMessage = messageId.trim().isNotEmpty()
        val validBranch = branchKey.trim().isNotEmpty()
        val validReplacement = replacementId.trim().isNotEmpty()
        val seen = HashSet<String>()
        val out = ArrayList<PathRowAnchorDto>()
        fun add(key: String, offset: Int) {
            if (key.trim().isNotEmpty() && seen.add(key)) out += PathRowAnchorDto(key, offset)
        }
        if (validBranch) {
            rows.firstOrNull { it.key == branchKey }?.let { add(it.key, it.offset) }
        }
        if (validMessage && validReplacement) {
            rows.firstOrNull { it.key == messageId }?.let { add(replacementId, it.offset) }
        }
        for (row in rows) {
            if ((validMessage && row.key == messageId) || (validBranch && row.key == branchKey)) continue
            add(row.key, row.offset)
        }
        return out
    }

    private fun saturatingNeg(value: Int): Int = if (value == Int.MIN_VALUE) Int.MAX_VALUE else -value

    /**
     * Repairs invariants deterministically: blank/duplicate pending keys are
     * dropped (an empty result is `null`); a pending list wins over a stale
     * request, and a blank request key is dropped.
     */
    fun normalized(state: PathScrollStateDto): PathScrollStateDto {
        val pending = state.pending?.let(::cleanRows)?.takeIf { it.isNotEmpty() }
        var request = state.request
        if (pending != null || (request != null && request.rowKey.trim().isEmpty())) request = null
        return state.copy(pending = pending, request = request)
    }

    fun invariantsHold(state: PathScrollStateDto): Boolean {
        val pendingOk = state.pending == null || (
            state.pending.isNotEmpty() &&
                state.pending.all { it.key.trim().isNotEmpty() } &&
                state.pending.map { it.key }.distinct().size == state.pending.size
            )
        val requestOk = state.request == null || state.request.rowKey.trim().isNotEmpty()
        return pendingOk && requestOk && !(state.pending != null && state.request != null)
    }

    /** Pure transition: returns the state after [event] without mutating [current]. */
    fun apply(current: PathScrollStateDto, event: PathScrollEvent): PathScrollStateDto {
        val base = normalized(current)
        val next = when (event) {
            is PathScrollEvent.QueueReplacement -> {
                val candidates = replacementCandidates(
                    event.messageId,
                    event.branchKey,
                    event.replacementId,
                    event.visibleRows,
                )
                base.copy(
                    pending = candidates.takeIf { it.isNotEmpty() },
                    request = null,
                )
            }

            is PathScrollEvent.QueueVisible -> {
                val candidates = cleanRows(event.visibleRows)
                base.copy(
                    pending = candidates.takeIf { it.isNotEmpty() },
                    request = null,
                )
            }

            is PathScrollEvent.Resolve -> {
                val resolved = base.pending?.firstOrNull { anchor -> event.rowKeys.any { it == anchor.key } }
                base.copy(
                    pending = null,
                    request = resolved?.let {
                        PathScrollRequestDto(
                            rowKey = it.key,
                            scrollOffset = saturatingNeg(it.offset),
                        )
                    },
                )
            }

            PathScrollEvent.Clear -> return defaultState()
        }
        return normalized(next)
    }

    /**
     * Parses one event JSON. Missing optional event fields (`messageId`,
     * `branchKey`, `replacementId`, `visibleRows`, `rowKeys`) take their
     * defaults; row objects require a string `key` and an `i32` `offset`
     * (quoted numbers rejected). Unknown `type`/snake_case names and wrong
     * types are rejected; unknown extra fields are ignored.
     */
    fun parseEvent(eventJson: String): PathScrollEvent? = try {
        val obj = parseChatUiJsonObject(eventJson)
        when (val type = obj.requiredUiString("type")) {
            "queueReplacement" -> PathScrollEvent.QueueReplacement(
                messageId = obj.optionalUiStringDefaultEmpty("messageId"),
                branchKey = obj.optionalUiStringDefaultEmpty("branchKey"),
                replacementId = obj.optionalUiStringDefaultEmpty("replacementId"),
                visibleRows = rows(obj),
            )

            "queueVisible" -> PathScrollEvent.QueueVisible(rows(obj))
            "resolve" -> PathScrollEvent.Resolve(obj.optionalUiStringArray("rowKeys"))
            "clear" -> PathScrollEvent.Clear
            else -> throw ChatUiWireException("unknown path scroll event type '$type'")
        }
    } catch (_: Exception) {
        null
    }

    private fun rows(obj: JsonObject): List<PathRowAnchorDto> =
        obj.optionalUiObjectArray("visibleRows").map(::parseRow)

    private fun parseRow(obj: JsonObject): PathRowAnchorDto =
        PathRowAnchorDto(
            key = obj.requiredUiString("key"),
            offset = obj.requiredUiInt("offset"),
        )

    /**
     * Strict snapshot decode matching the former Rust `restore`: `null`/blank
     * input restores defaults; malformed JSON, a non-object root and wrong
     * field types throw; unknown fields are ignored and inconsistent-but-
     * well-typed snapshots are normalized (blank/duplicate pending rows dropped,
     * pending wins over a stale request, blank request key dropped).
     */
    fun restoreStrict(savedJson: String?): PathScrollStateDto {
        if (savedJson == null || savedJson.trim().isEmpty()) return defaultState()
        val obj = parseChatUiJsonObject(savedJson)
        val pending = obj.optionalUiObjectArrayOrNull("pending")?.map(::parseRow)
        val request = obj.optionalUiObjectOrNull("request")?.let {
            PathScrollRequestDto(
                rowKey = it.requiredUiString("rowKey"),
                scrollOffset = it.requiredUiInt("scrollOffset"),
            )
        }
        return normalized(PathScrollStateDto(pending = pending, request = request))
    }

    /** Lenient snapshot decode: corrupt/wrong-shape input starts from defaults. */
    fun restore(savedJson: String?): PathScrollStateDto = try {
        restoreStrict(savedJson)
    } catch (_: Exception) {
        defaultState()
    }
}
