package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/** One visible message row before a path rebuild (`chat_ui::path_scroll::PathRowAnchor`). */
@Serializable
data class PathRowAnchorDto(
    val key: String = "",
    val offset: Int = 0,
)

/** Signed placement returned for one path rebuild (`PathScrollRequest`). */
@Serializable
data class PathScrollRequestDto(
    val rowKey: String = "",
    val scrollOffset: Int = 0,
)

/**
 * Immutable Rust snapshot for one-shot path scroll anchoring:
 * `pending` candidate rows captured before the rebuild, and the single
 * `request` resolved against the rebuilt row keys. Default wire shape:
 * `{"pending":null,"request":null}`.
 */
@Serializable
data class PathScrollStateDto(
    val pending: List<PathRowAnchorDto>? = null,
    val request: PathScrollRequestDto? = null,
)

/** JSON dialect shared with Rust (defaults + explicit nulls + forward-compatible reads). */
internal val PathScrollJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

private fun anchorsJson(rows: List<PathRowAnchorDto>) = buildJsonArray {
    rows.forEach { row ->
        add(
            buildJsonObject {
                put("key", row.key)
                put("offset", row.offset)
            },
        )
    }
}

/**
 * Compose-facing wrapper around Rust one-shot path-scroll anchoring
 * (`chat_ui::path_scroll`), the 14th independent Rust UI state registry.
 *
 * `ChatScreen` used to keep a `MessagePathAnchor`, an accumulating
 * `anchorTopSpace` top padding and a `pathRebuilding` flag in Compose. That
 * state machine now lives in Rust: this controller owns one native handle,
 * queues the visible-row snapshot before a rebuild, resolves it once against
 * the rebuilt row keys and publishes the signed scroll request. It keeps no
 * second Kotlin state machine; candidate ordering and one-shot semantics are
 * enforced by Rust.
 *
 * Events (see `chat_ui::path_scroll::PathScrollEvent`):
 * - [queueReplacement] — variant switch / replacement: footer/branch row
 *   first, mapped replacement row second, remaining visible rows last.
 * - [queueVisible] — deletion: first still-existing visible row in order.
 * - [resolve] — consume pending candidates exactly once against `rowKeys`;
 *   returns the resolved request (`scrollOffset = -offset`, saturating).
 * - [clear] — forget pending anchors and the last request (resume following,
 *   search jump, conversation change).
 *
 * Compose still reads `LazyListState.layoutInfo.visibleItemsInfo`, applies
 * `requestScrollToItem` with the resolved request, and owns every scroll
 * follow/side effect.
 */
class PathScrollController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: PathScrollStateDto by mutableStateOf(PathScrollStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "PathScrollController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The path-scroll anchor state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.pathScrollNew(restoreJson)
        check(created != 0L) {
            "NativeCore.pathScrollNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.pathScrollSnapshot(created)
                ?: error("NativeCore.pathScrollSnapshot returned null for a fresh handle")
            state = PathScrollJson.decodeFromString(PathScrollStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.pathScrollFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** Candidate rows awaiting the next [resolve], or `null` when idle. */
    val pending: List<PathRowAnchorDto>? get() = state.pending

    /** Signed placement from the last [resolve], or `null` when nothing resolved. */
    val request: PathScrollRequestDto? get() = state.request

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): PathScrollStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.pathScrollDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = PathScrollJson.decodeFromString(PathScrollStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Authoritative Rust snapshot for [saver]; falls back to last state after close. */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.pathScrollSnapshot(current) else null
        snapshot ?: PathScrollJson.encodeToString(PathScrollStateDto.serializer(), state)
    }

    /** Releases the native handle and resets [state]; idempotent. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = PathScrollStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.pathScrollFree(current)
        }
    }

    /**
     * Variant switch / replacement: Rust orders candidates as branch/footer row,
     * mapped replacement row, then the remaining visible rows.
     */
    fun queueReplacement(
        messageId: String,
        branchKey: String,
        replacementId: String,
        visibleRows: List<PathRowAnchorDto>,
    ): PathScrollStateDto? = dispatch(
        buildJsonObject {
            put("type", "queueReplacement")
            put("messageId", messageId)
            put("branchKey", branchKey)
            put("replacementId", replacementId)
            put("visibleRows", anchorsJson(visibleRows))
        }.toString(),
    )

    /** Deletion: anchor the first visible row that still exists after the rebuild. */
    fun queueVisible(visibleRows: List<PathRowAnchorDto>): PathScrollStateDto? =
        dispatch(
            buildJsonObject {
                put("type", "queueVisible")
                put("visibleRows", anchorsJson(visibleRows))
            }.toString(),
        )

    /**
     * Consume pending candidates exactly once against the rebuilt row keys.
     * Returns the new state (whose [PathScrollStateDto.request] is the signed
     * placement, or `null` when no candidate survived / nothing was pending).
     */
    fun resolve(rowKeys: List<String>): PathScrollStateDto? = dispatch(
        buildJsonObject {
            put("type", "resolve")
            put(
                "rowKeys",
                buildJsonArray {
                    rowKeys.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                },
            )
        }.toString(),
    )

    /** Forget pending candidates and the last resolved request. */
    fun clear(): PathScrollStateDto? = dispatch("""{"type":"clear"}""")

    companion object {
        fun restore(savedJson: String?): PathScrollController = PathScrollController(savedJson)

        val saver: Saver<PathScrollController, String> = Saver(
            save = { it.saveJson() },
            restore = { PathScrollController.restore(it) },
        )
    }
}
