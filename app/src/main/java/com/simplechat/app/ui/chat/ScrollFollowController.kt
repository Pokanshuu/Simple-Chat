package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Immutable scroll follow-intent snapshot (formerly owned by Rust
 * `chat_ui::scroll_follow::ScrollFollowState`): `{"detached":false}`.
 */
@Serializable
data class ScrollFollowStateDto(
    val detached: Boolean = false,
)

/** JSON dialect of saved snapshots (explicit defaults + forward-compatible reads). */
internal val ScrollFollowJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the chat scroll follow-intent (formerly Rust
 * `chat_ui::scroll_follow`, the 18th independent UI state registry).
 *
 * `ChatScreen` used to keep `var detached` beside the `LazyListState`.
 * `detached` is an intent ("the user deliberately left the bottom"), not a
 * scroll position: while following it stays false even when layout is
 * mid-scroll, and streamed content must not pull the list back once detached.
 * The pure-Kotlin [ScrollFollowMachine] owns that state behind this controller.
 *
 * Compose still owns the `LazyListState`, performs the actual scrolls, calls
 * the stateless `follow_action` math, decides layout positions and renders the
 * back-to-bottom affordance. The controller is recreated with the list
 * instance; [close] releases it.
 */
class ScrollFollowController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest snapshot; corrupt restore JSON starts from defaults. */
    var state: ScrollFollowStateDto by mutableStateOf(ScrollFollowMachine.restore(restoreJson))
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    /** `true` when the user deliberately left the bottom and auto-follow is off. */
    val detached: Boolean get() = state.detached

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ScrollFollowStateDto? {
        val event = ScrollFollowMachine.parseEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: ScrollFollowEvent): ScrollFollowStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = ScrollFollowMachine.apply(state, event)
        state = next
        next
    }

    /** User left the bottom / began drag, fold, selection or jump; stop auto-follow. */
    fun detach(): ScrollFollowStateDto? = applySafely(ScrollFollowEvent.Detach)

    /** User returned to the bottom; resume auto-follow. */
    fun follow(): ScrollFollowStateDto? = applySafely(ScrollFollowEvent.Follow)

    /** Return to defaults (new conversation / fresh list instance), controller stays usable. */
    fun reset(): ScrollFollowStateDto? = applySafely(ScrollFollowEvent.Reset)

    /** Snapshot for [saver]; encodes the current state (defaults after close). */
    fun saveJson(): String = synchronized(lock) {
        ScrollFollowJson.encodeToString(ScrollFollowStateDto.serializer(), state)
    }

    /** Releases the controller and resets [state] to defaults; idempotent. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = ScrollFollowStateDto()
        }
    }

    companion object {
        fun restore(savedJson: String?): ScrollFollowController = ScrollFollowController(savedJson)

        val saver: Saver<ScrollFollowController, String> = Saver(
            save = { it.saveJson() },
            restore = { ScrollFollowController.restore(it) },
        )
    }
}
