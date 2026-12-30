package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * ChatViewModel notice/banner snapshot (formerly owned by Rust
 * `chat_ui::chat_notices`): `banner`, `imageSkipNotice`, `retrySkipNotice`,
 * `modelHint`. The pure-Kotlin [ChatNoticesMachine] stores and transitions the
 * strings; Kotlin only formats/localizes messages and reads the snapshot. No
 * second copy of the values lives here.
 */
@Serializable
data class ChatNoticesStateDto(
    val banner: String? = null,
    val imageSkipNotice: String? = null,
    val retrySkipNotice: String? = null,
    val modelHint: String? = null,
)

internal val ChatNoticesJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the chat notice/banner state (formerly Rust
 * `chat_ui::chat_notices`).
 *
 * Blank messages normalize to absent; non-blank messages are kept verbatim.
 * [clearTransient] clears the banner and image/retry notices but keeps an
 * already-fetched [modelHint]. Message copy stays in ViewModel/Compose and the
 * existing call sites keep their side-effect timing.
 */
class ChatNoticesController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest snapshot; corrupt restore JSON starts from defaults. */
    var state: ChatNoticesStateDto by mutableStateOf(ChatNoticesMachine.restore(restoreJson))
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    val banner: String? get() = state.banner
    val imageSkipNotice: String? get() = state.imageSkipNotice
    val retrySkipNotice: String? get() = state.retrySkipNotice
    val modelHint: String? get() = state.modelHint

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ChatNoticesStateDto? {
        val event = ChatNoticesMachine.parseEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: ChatNoticeEvent): ChatNoticesStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = ChatNoticesMachine.apply(state, event)
        state = next
        next
    }

    fun setBanner(message: String?) {
        applySafely(if (message == null) ChatNoticeEvent.ClearBanner else ChatNoticeEvent.SetBanner(message))
    }

    fun setImageSkipNotice(message: String?) {
        applySafely(
            if (message == null) ChatNoticeEvent.ClearImageSkipNotice else ChatNoticeEvent.SetImageSkipNotice(message),
        )
    }

    fun setRetrySkipNotice(message: String?) {
        applySafely(
            if (message == null) ChatNoticeEvent.ClearRetrySkipNotice else ChatNoticeEvent.SetRetrySkipNotice(message),
        )
    }

    fun setModelHint(message: String?) {
        applySafely(if (message == null) ChatNoticeEvent.ClearModelHint else ChatNoticeEvent.SetModelHint(message))
    }

    /** Conversation switch/new conversation: clear banner + image/retry notices, keep model hint. */
    fun clearTransient() {
        applySafely(ChatNoticeEvent.ClearTransient)
    }

    /** Reset every notice to absent while keeping the controller usable. */
    fun reset() {
        applySafely(ChatNoticeEvent.Reset)
    }

    /** Snapshot for save/restore; encodes the current state (defaults after close). */
    fun saveJson(): String = synchronized(lock) {
        ChatNoticesJson.encodeToString(ChatNoticesStateDto.serializer(), state)
    }

    /** Current snapshot, or `null` once [close] ran. */
    fun snapshot(): ChatNoticesStateDto? = synchronized(lock) {
        if (closedFlag) null else state
    }

    /** Releases the controller and resets [state] to defaults; idempotent. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = ChatNoticesStateDto()
        }
    }
}
