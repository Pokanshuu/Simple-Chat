package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Immutable conversation-transition snapshot (formerly owned by Rust
 * `chat_ui::conversation_transition::ConversationTransitionState`). Default
 * wire:
 * `{"switching":false,"loading":false,"showLoading":false,"previousConversationId":null}`.
 */
@Serializable
data class ConversationTransitionStateDto(
    val switching: Boolean = false,
    val loading: Boolean = false,
    val showLoading: Boolean = false,
    val previousConversationId: String? = null,
)

/** JSON dialect of saved snapshots (explicit nulls/defaults + forward-compatible reads). */
internal val ConversationTransitionJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the conversation-switch transition state (formerly
 * Rust `chat_ui::conversation_transition`, the 23rd independent UI registry).
 *
 * `ChatScreen` kept four fields around the dissolve/spinner flow:
 * `previousConversationId`, `switchingConversation`, `loadingConversation` and
 * `showLoading`. They now live in the pure-Kotlin [ConversationTransitionMachine]
 * behind this controller:
 * - [beginConversationChange] starts the effect for a new id. The machine
 *   computes "from another conversation" from the previous id before storing
 *   it; a non-null id enters switching and is spinner-eligible only when
 *   previous was non-null. A null id clears switching/loading/show/previous.
 * - [finishConversationChange] clears switching/loading/show (effect finished
 *   or cancelled); the previous id survives.
 * - [showSpinner] is accepted only while loading (the delayed spinner effect
 *   calls it after `SpinnerDelayMs`); [hideSpinner] hides it immediately.
 * - [reset] clears everything.
 *
 * Compose still runs the dissolve `Animatable`, scrolls/measures the list,
 * owns the delay, and renders the spinner. Follow loops must read [switching]
 * live (delegated/derived), never as a captured plain value.
 */
class ConversationTransitionController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest snapshot; corrupt restore JSON starts from defaults. */
    var state: ConversationTransitionStateDto by mutableStateOf(
        decodeConversationTransitionState(restoreJson) ?: ConversationTransitionStateDto(),
    )
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    val switching: Boolean get() = state.switching
    val loading: Boolean get() = state.loading
    val showLoading: Boolean get() = state.showLoading
    val previousConversationId: String? get() = state.previousConversationId

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ConversationTransitionStateDto? {
        val event = parseConversationTransitionEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: ConversationTransitionEvent): ConversationTransitionStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = state.apply(event)
        state = next
        next
    }

    /** Snapshot for [saver]; encodes the current state. */
    fun saveJson(): String = synchronized(lock) {
        ConversationTransitionJson.encodeToString(ConversationTransitionStateDto.serializer(), state)
    }

    /** Marks the controller closed and resets [state]; idempotent. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = ConversationTransitionStateDto()
        }
    }

    /** Start the switch effect for [conversationId] (`null` when there is no conversation). */
    fun beginConversationChange(conversationId: String?): ConversationTransitionStateDto? =
        applySafely(ConversationTransitionEvent.BeginConversationChange(conversationId))

    /** Finish/cancel the switch effect: clear switching, loading and showLoading. */
    fun finishConversationChange(): ConversationTransitionStateDto? =
        applySafely(ConversationTransitionEvent.FinishConversationChange)

    /** Delayed spinner effect result (ignored unless loading). */
    fun showSpinner(): ConversationTransitionStateDto? =
        applySafely(ConversationTransitionEvent.ShowSpinner)

    /** Hide the spinner without ending the switch. */
    fun hideSpinner(): ConversationTransitionStateDto? =
        applySafely(ConversationTransitionEvent.HideSpinner)

    /** Clear all transition state while keeping the controller usable. */
    fun reset(): ConversationTransitionStateDto? = applySafely(ConversationTransitionEvent.Reset)

    companion object {
        fun restore(savedJson: String?): ConversationTransitionController = ConversationTransitionController(savedJson)

        val saver: Saver<ConversationTransitionController, String> = Saver(
            save = { it.saveJson() },
            restore = { ConversationTransitionController.restore(it) },
        )
    }
}
