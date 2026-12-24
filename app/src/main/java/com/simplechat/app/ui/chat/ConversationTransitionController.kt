package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Immutable conversation-transition snapshot owned by Rust
 * (`chat_ui::conversation_transition::ConversationTransitionState`). Default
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

/** JSON dialect shared with Rust (explicit nulls/defaults + forward-compatible reads). */
internal val ConversationTransitionJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around Rust conversation-switch transition state
 * (`chat_ui::conversation_transition`), the 23rd independent Rust UI registry.
 *
 * `ChatScreen` kept four fields around the dissolve/spinner flow:
 * `previousConversationId`, `switchingConversation`, `loadingConversation` and
 * `showLoading`. They now live in Rust:
 * - [beginConversationChange] starts the effect for a new id. Rust computes
 *   "from another conversation" from the previous id before storing it; a
 *   non-null id enters switching and is spinner-eligible only when previous
 *   was non-null. A null id clears switching/loading/show.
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

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: ConversationTransitionStateDto by mutableStateOf(ConversationTransitionStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ConversationTransitionController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Transition state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.conversationTransitionNew(restoreJson)
        check(created != 0L) {
            "NativeCore.conversationTransitionNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.conversationTransitionSnapshot(created)
                ?: error("NativeCore.conversationTransitionSnapshot returned null for a fresh handle")
            state = ConversationTransitionJson.decodeFromString(ConversationTransitionStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.conversationTransitionFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val switching: Boolean get() = state.switching
    val loading: Boolean get() = state.loading
    val showLoading: Boolean get() = state.showLoading
    val previousConversationId: String? get() = state.previousConversationId

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ConversationTransitionStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.conversationTransitionDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ConversationTransitionJson.decodeFromString(ConversationTransitionStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Authoritative Rust snapshot for [saver]; falls back to last state after close. */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.conversationTransitionSnapshot(current) else null
        snapshot ?: ConversationTransitionJson.encodeToString(ConversationTransitionStateDto.serializer(), state)
    }

    /** Releases the native handle and resets [state]; idempotent. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = ConversationTransitionStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.conversationTransitionFree(current)
        }
    }

    /** Start the switch effect for [conversationId] (`null` when there is no conversation). */
    fun beginConversationChange(conversationId: String?): ConversationTransitionStateDto? = dispatch(
        buildJsonObject {
            put("type", "beginConversationChange")
            put("conversationId", conversationId?.let(::JsonPrimitive) ?: JsonNull)
        }.toString(),
    )

    /** Finish/cancel the switch effect: clear switching, loading and showLoading. */
    fun finishConversationChange(): ConversationTransitionStateDto? = dispatch("""{"type":"finishConversationChange"}""")

    /** Delayed spinner effect result (ignored by Rust unless loading). */
    fun showSpinner(): ConversationTransitionStateDto? = dispatch("""{"type":"showSpinner"}""")

    /** Hide the spinner without ending the switch. */
    fun hideSpinner(): ConversationTransitionStateDto? = dispatch("""{"type":"hideSpinner"}""")

    /** Clear all transition state while keeping the handle usable. */
    fun reset(): ConversationTransitionStateDto? = dispatch("""{"type":"reset"}""")

    companion object {
        fun restore(savedJson: String?): ConversationTransitionController = ConversationTransitionController(savedJson)

        val saver: Saver<ConversationTransitionController, String> = Saver(
            save = { it.saveJson() },
            restore = { ConversationTransitionController.restore(it) },
        )
    }
}
