package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Chat loading-word indicator state (formerly owned by Rust
 * `chat_ui::chat_loading_state`): `loadingMessageId` + `loadingPhrase` pair.
 * Kotlin only picks/localizes the phrase and renders it; the pure-Kotlin
 * [ChatLoadingMachine] owns the stored pair and its transitions.
 */
@Serializable
data class ChatLoadingStateDto(
    val loadingMessageId: String? = null,
    val loadingPhrase: String? = null,
)

internal val ChatLoadingJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the chat loading-word indicator (formerly Rust
 * `chat_ui::chat_loading_state`).
 *
 * [showLoading] stores a `(messageId, phrase)` pair; a blank id or phrase clears
 * both halves. [clearLoading] clears the pair, [reset] returns to defaults and
 * [close] releases the controller. Phrase text stays chosen/localized in
 * Kotlin/Compose, and the existing call sites keep their timing.
 */
class ChatLoadingStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest snapshot; corrupt restore JSON starts from defaults. */
    var state: ChatLoadingStateDto by mutableStateOf(ChatLoadingMachine.restore(restoreJson))
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    val loadingMessageId: String? get() = state.loadingMessageId
    val loadingPhrase: String? get() = state.loadingPhrase

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ChatLoadingStateDto? {
        val event = ChatLoadingMachine.parseEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: ChatLoadingEvent): ChatLoadingStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = ChatLoadingMachine.apply(state, event)
        state = next
        next
    }

    fun showLoading(messageId: String, phrase: String) {
        applySafely(ChatLoadingEvent.ShowLoading(messageId = messageId, phrase = phrase))
    }

    fun clearLoading() {
        applySafely(ChatLoadingEvent.ClearLoading)
    }

    /** Reset the loading pair to defaults while keeping the controller usable. */
    fun reset() {
        applySafely(ChatLoadingEvent.Reset)
    }

    /** Snapshot for save/restore; encodes the current state (defaults after close). */
    fun saveJson(): String = synchronized(lock) {
        ChatLoadingJson.encodeToString(ChatLoadingStateDto.serializer(), state)
    }

    /** Current snapshot, or `null` once [close] ran. */
    fun snapshot(): ChatLoadingStateDto? = synchronized(lock) {
        if (closedFlag) null else state
    }

    /** Releases the controller and resets [state] to defaults; idempotent. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = ChatLoadingStateDto()
        }
    }
}
