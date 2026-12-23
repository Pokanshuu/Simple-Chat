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
 * Immutable chat one-shot signal counters owned by Rust
 * (`chat_ui::chat_signals::ChatSignalsState`). Default wire:
 * `{"composerNudge":0,"hideKeyboardTick":0,"searchPlacementReset":0}`.
 */
@Serializable
data class ChatSignalsStateDto(
    val composerNudge: Long = 0,
    val hideKeyboardTick: Long = 0,
    val searchPlacementReset: Long = 0,
)

/** JSON dialect shared with Rust (explicit defaults + forward-compatible reads). */
internal val ChatSignalsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around Rust chat one-shot UI signals
 * (`chat_ui::chat_signals`), the 19th independent Rust UI state registry.
 *
 * `ChatScreen` kept `composerNudge`, `hideKeyboardTick` and
 * `searchPlacementReset` as Compose counters. They are effect triggers /
 * generations, not content:
 * - [nudgeComposer] increments `composerNudge`; Compose plays the input-bar
 *   bump animation keyed on it;
 * - [hideKeyboard] increments `hideKeyboardTick`; Compose clears focus/hides
 *   the keyboard keyed on it;
 * - [resetSearchPlacement] increments the generation passed to `MessageList`
 *   so search-reserved spacing is recomputed.
 *
 * This controller owns one native handle and forwards those intents; Compose
 * still performs every animation, focus/keyboard and layout side effect.
 */
class ChatSignalsController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: ChatSignalsStateDto by mutableStateOf(ChatSignalsStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatSignalsController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Chat signal counters live in Rust and are not duplicated in Kotlin."
        }
        val created = NativeCore.chatSignalsNew(restoreJson)
        check(created != 0L) {
            "NativeCore.chatSignalsNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.chatSignalsSnapshot(created)
                ?: error("NativeCore.chatSignalsSnapshot returned null for a fresh handle")
            state = ChatSignalsJson.decodeFromString(ChatSignalsStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatSignalsFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val composerNudge: Long get() = state.composerNudge
    val hideKeyboardTick: Long get() = state.hideKeyboardTick
    val searchPlacementReset: Long get() = state.searchPlacementReset

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ChatSignalsStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.chatSignalsDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ChatSignalsJson.decodeFromString(ChatSignalsStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Authoritative Rust snapshot for [saver]; falls back to last state after close. */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.chatSignalsSnapshot(current) else null
        snapshot ?: ChatSignalsJson.encodeToString(ChatSignalsStateDto.serializer(), state)
    }

    /** Releases the native handle and resets [state]; idempotent. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = ChatSignalsStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.chatSignalsFree(current)
        }
    }

    /** Trigger one input-bar bump animation. */
    fun nudgeComposer(): ChatSignalsStateDto? = dispatch("""{"type":"nudgeComposer"}""")

    /** Trigger one focus/keyboard dismissal. */
    fun hideKeyboard(): ChatSignalsStateDto? = dispatch("""{"type":"hideKeyboard"}""")

    /** Advance the search placement reset generation. */
    fun resetSearchPlacement(): ChatSignalsStateDto? = dispatch("""{"type":"resetSearchPlacement"}""")

    /** Zero all counters while keeping the handle usable. */
    fun reset(): ChatSignalsStateDto? = dispatch("""{"type":"reset"}""")

    companion object {
        fun restore(savedJson: String?): ChatSignalsController = ChatSignalsController(savedJson)

        val saver: Saver<ChatSignalsController, String> = Saver(
            save = { it.saveJson() },
            restore = { ChatSignalsController.restore(it) },
        )
    }
}
