package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** One visible message row before a path rebuild (formerly `chat_ui::path_scroll::PathRowAnchor`). */
@Serializable
data class PathRowAnchorDto(
    val key: String = "",
    val offset: Int = 0,
)

/** Signed placement returned for one path rebuild (formerly `PathScrollRequest`). */
@Serializable
data class PathScrollRequestDto(
    val rowKey: String = "",
    val scrollOffset: Int = 0,
)

/**
 * Immutable snapshot for one-shot path scroll anchoring: `pending` candidate
 * rows captured before the rebuild, and the single `request` resolved against
 * the rebuilt row keys. Default wire shape: `{"pending":null,"request":null}`.
 */
@Serializable
data class PathScrollStateDto(
    val pending: List<PathRowAnchorDto>? = null,
    val request: PathScrollRequestDto? = null,
)

/**
 * JSON dialect of saved snapshots: explicit defaults/nulls keep the default DTO
 * byte-identical to the former wire shape. Event and snapshot *decoding* goes
 * through [PathScrollMachine]'s strict readers (see `ChatUiJsonSupport`).
 */
internal val PathScrollJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for one-shot path-scroll anchoring (formerly Rust
 * `chat_ui::path_scroll`, the 14th independent state registry).
 *
 * `ChatScreen` used to keep a `MessagePathAnchor`, an accumulating
 * `anchorTopSpace` top padding and a `pathRebuilding` flag in Compose. The
 * pure-Kotlin [PathScrollMachine] owns the candidate ordering, one-shot consume
 * and signed scroll request; this controller publishes the snapshot and
 * forwards intents. No native library is required.
 *
 * Events (see [PathScrollEvent]):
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

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest snapshot; corrupt restore JSON starts from defaults. */
    var state: PathScrollStateDto by mutableStateOf(PathScrollMachine.restore(restoreJson))
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    /** Candidate rows awaiting the next [resolve], or `null` when idle. */
    val pending: List<PathRowAnchorDto>? get() = state.pending

    /** Signed placement from the last [resolve], or `null` when nothing resolved. */
    val request: PathScrollRequestDto? get() = state.request

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): PathScrollStateDto? {
        val event = PathScrollMachine.parseEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: PathScrollEvent): PathScrollStateDto? =
        synchronized(lock) {
            if (closedFlag) return null
            val next = PathScrollMachine.apply(state, event)
            state = next
            next
        }

    /** Snapshot for [saver]; encodes the last published state (defaults after close). */
    fun saveJson(): String = synchronized(lock) {
        PathScrollJson.encodeToString(PathScrollStateDto.serializer(), state)
    }

    /** Resets [state] to defaults and rejects further work; idempotent. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = PathScrollStateDto()
        }
    }

    /**
     * Variant switch / replacement: candidates are ordered branch/footer row,
     * mapped replacement row, then the remaining visible rows.
     */
    fun queueReplacement(
        messageId: String,
        branchKey: String,
        replacementId: String,
        visibleRows: List<PathRowAnchorDto>,
    ): PathScrollStateDto? = applySafely(
        PathScrollEvent.QueueReplacement(messageId, branchKey, replacementId, visibleRows),
    )

    /** Deletion: anchor the first visible row that still exists after the rebuild. */
    fun queueVisible(visibleRows: List<PathRowAnchorDto>): PathScrollStateDto? =
        applySafely(PathScrollEvent.QueueVisible(visibleRows))

    /**
     * Consume pending candidates exactly once against the rebuilt row keys.
     * Returns the new state (whose [PathScrollStateDto.request] is the signed
     * placement, or `null` when no candidate survived / nothing was pending).
     */
    fun resolve(rowKeys: List<String>): PathScrollStateDto? =
        applySafely(PathScrollEvent.Resolve(rowKeys))

    /** Forget pending candidates and the last resolved request. */
    fun clear(): PathScrollStateDto? = applySafely(PathScrollEvent.Clear)

    companion object {
        fun restore(savedJson: String?): PathScrollController = PathScrollController(savedJson)

        val saver: Saver<PathScrollController, String> = Saver(
            save = { it.saveJson() },
            restore = { PathScrollController.restore(it) },
        )
    }
}
