package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Immutable chat one-shot signal counters (formerly owned by Rust
 * `chat_ui::chat_signals::ChatSignalsState`). Default wire:
 * `{"composerNudge":0,"hideKeyboardTick":0,"searchPlacementReset":0}`.
 */
@Serializable
data class ChatSignalsStateDto(
    val composerNudge: Long = 0,
    val hideKeyboardTick: Long = 0,
    val searchPlacementReset: Long = 0,
)

/** JSON dialect of saved snapshots (explicit defaults + forward-compatible reads). */
internal val ChatSignalsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for chat one-shot UI signals (formerly Rust
 * `chat_ui::chat_signals`, the 19th stateful UI registry).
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
 * The pure-Kotlin [ChatSignalsMachine] owns the counters and their saturation;
 * Compose still performs every animation, focus/keyboard and layout side effect.
 */
class ChatSignalsController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest snapshot; corrupt restore JSON starts from defaults. */
    var state: ChatSignalsStateDto by mutableStateOf(ChatSignalsMachine.restore(restoreJson))
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    val composerNudge: Long get() = state.composerNudge
    val hideKeyboardTick: Long get() = state.hideKeyboardTick
    val searchPlacementReset: Long get() = state.searchPlacementReset

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ChatSignalsStateDto? {
        val event = ChatSignalsMachine.parseEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: ChatSignalsEvent): ChatSignalsStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = ChatSignalsMachine.apply(state, event)
        state = next
        next
    }

    /** Trigger one input-bar bump animation. */
    fun nudgeComposer(): ChatSignalsStateDto? = applySafely(ChatSignalsEvent.NudgeComposer)

    /** Trigger one focus/keyboard dismissal. */
    fun hideKeyboard(): ChatSignalsStateDto? = applySafely(ChatSignalsEvent.HideKeyboard)

    /** Advance the search placement reset generation. */
    fun resetSearchPlacement(): ChatSignalsStateDto? =
        applySafely(ChatSignalsEvent.ResetSearchPlacement)

    /** Zero all counters while keeping the controller usable. */
    fun reset(): ChatSignalsStateDto? = applySafely(ChatSignalsEvent.Reset)

    /** Snapshot for [saver]; encodes the current state (defaults after close). */
    fun saveJson(): String = synchronized(lock) {
        ChatSignalsJson.encodeToString(ChatSignalsStateDto.serializer(), state)
    }

    /** Releases the controller and resets [state] to defaults; idempotent. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = ChatSignalsStateDto()
        }
    }

    companion object {
        fun restore(savedJson: String?): ChatSignalsController = ChatSignalsController(savedJson)

        val saver: Saver<ChatSignalsController, String> = Saver(
            save = { it.saveJson() },
            restore = { ChatSignalsController.restore(it) },
        )
    }
}
