package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Immutable scroll follow-intent snapshot owned by Rust
 * (`chat_ui::scroll_follow::ScrollFollowState`): `{"detached":false}`.
 */
@Serializable
data class ScrollFollowStateDto(
    val detached: Boolean = false,
)

/** JSON dialect shared with Rust (explicit defaults + forward-compatible reads). */
internal val ScrollFollowJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around the Rust chat scroll follow-intent
 * (`chat_ui::scroll_follow`), the 18th independent Rust UI state registry.
 *
 * `ChatScreen` used to keep `var detached` beside the `LazyListState`.
 * `detached` is an intent ("the user deliberately left the bottom"), not a
 * scroll position: while following it stays false even when layout is
 * mid-scroll, and streamed content must not pull the list back once detached.
 * The state now lives in Rust: this controller owns one native handle, forwards
 * detach/follow/reset intents and publishes the returned snapshot.
 *
 * Compose still owns the `LazyListState`, performs the actual scrolls, calls
 * Rust `message_list::follow_action` for stateless follow math, decides
 * layout positions and renders the back-to-bottom affordance. The controller
 * is recreated with the list instance; [close] releases its handle.
 */
class ScrollFollowController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: ScrollFollowStateDto by mutableStateOf(ScrollFollowStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ScrollFollowController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Scroll follow state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.scrollFollowNew(restoreJson)
        check(created != 0L) {
            "NativeCore.scrollFollowNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.scrollFollowSnapshot(created)
                ?: error("NativeCore.scrollFollowSnapshot returned null for a fresh handle")
            state = ScrollFollowJson.decodeFromString(ScrollFollowStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.scrollFollowFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** `true` when the user deliberately left the bottom and auto-follow is off. */
    val detached: Boolean get() = state.detached

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ScrollFollowStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.scrollFollowDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ScrollFollowJson.decodeFromString(ScrollFollowStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Authoritative Rust snapshot for [saver]; falls back to last state after close. */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.scrollFollowSnapshot(current) else null
        snapshot ?: ScrollFollowJson.encodeToString(ScrollFollowStateDto.serializer(), state)
    }

    /** Releases the native handle and resets [state]; idempotent. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = ScrollFollowStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.scrollFollowFree(current)
        }
    }

    /** User left the bottom / began drag, fold, selection or jump; stop auto-follow. */
    fun detach(): ScrollFollowStateDto? = dispatch("""{"type":"detach"}""")

    /** User returned to the bottom; resume auto-follow. */
    fun follow(): ScrollFollowStateDto? = dispatch("""{"type":"follow"}""")

    /** Return to defaults (new conversation / fresh list instance), handle stays usable. */
    fun reset(): ScrollFollowStateDto? = dispatch("""{"type":"reset"}""")

    companion object {
        fun restore(savedJson: String?): ScrollFollowController = ScrollFollowController(savedJson)

        val saver: Saver<ScrollFollowController, String> = Saver(
            save = { it.saveJson() },
            restore = { ScrollFollowController.restore(it) },
        )
    }
}
