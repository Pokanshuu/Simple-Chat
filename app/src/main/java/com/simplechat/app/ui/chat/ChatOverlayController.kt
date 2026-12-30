package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Immutable chat dialog-target snapshot (formerly owned by Rust
 * `chat_ui::chat_overlays::ChatOverlayState`). Every field is always present
 * on the wire; default:
 * `{"deleteMessageId":null,"aiEditMessageId":null,"favoriteSheetMessageId":null,"pendingDeleteGroups":false}`.
 */
@Serializable
data class ChatOverlayStateDto(
    val deleteMessageId: String? = null,
    val aiEditMessageId: String? = null,
    val favoriteSheetMessageId: String? = null,
    val pendingDeleteGroups: Boolean = false,
)

/** JSON dialect of saved snapshots (explicit nulls/defaults + forward-compatible reads). */
internal val ChatOverlayJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the chat dialog targets (formerly Rust
 * `chat_ui::chat_overlays`, the 16th stateful UI registry).
 *
 * `ChatScreen` used to keep `deleteTarget: UiMessage?`, `aiEditTarget:
 * AiEditRequest?`, `favoriteSheetMessage: UiMessage?` and
 * `pendingDeleteGroups: List<MessageShareGroup>?` in Compose and reset them by
 * hand on conversation switches and delete-lock changes. The target state now
 * lives in the pure-Kotlin [ChatOverlaysMachine] behind this controller: it
 * owns no native handle, forwards show/hide intents as typed events (or
 * strictly-decoded JSON events through [dispatch]) and publishes the returned
 * snapshot. Blank message ids are ignored, and Compose resolves the ids against
 * `vm.messages`, computes the selected groups from the live share selection,
 * renders the dialogs/sheets and performs the side effects.
 */
class ChatOverlayController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest immutable snapshot; corrupt restore JSON starts from defaults. */
    var state: ChatOverlayStateDto by mutableStateOf(ChatOverlaysMachine.restore(restoreJson))
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    val deleteMessageId: String? get() = state.deleteMessageId
    val aiEditMessageId: String? get() = state.aiEditMessageId
    val favoriteSheetMessageId: String? get() = state.favoriteSheetMessageId
    val pendingDeleteGroups: Boolean get() = state.pendingDeleteGroups

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ChatOverlayStateDto? {
        val event = ChatOverlaysMachine.parseEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: ChatOverlayEvent): ChatOverlayStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = ChatOverlaysMachine.apply(state, event)
        state = next
        next
    }

    /** Snapshot for [saver]; encodes the current state (defaults after close). */
    fun saveJson(): String = synchronized(lock) {
        ChatOverlayJson.encodeToString(ChatOverlayStateDto.serializer(), state)
    }

    /** Releases the controller and resets [state] to defaults; idempotent. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = ChatOverlayStateDto()
        }
    }

    fun showDelete(messageId: String): ChatOverlayStateDto? =
        applySafely(ChatOverlayEvent.ShowDelete(messageId))

    fun hideDelete(): ChatOverlayStateDto? = applySafely(ChatOverlayEvent.HideDelete)

    fun showAiEdit(messageId: String): ChatOverlayStateDto? =
        applySafely(ChatOverlayEvent.ShowAiEdit(messageId))

    fun hideAiEdit(): ChatOverlayStateDto? = applySafely(ChatOverlayEvent.HideAiEdit)

    fun showFavoriteSheet(messageId: String): ChatOverlayStateDto? =
        applySafely(ChatOverlayEvent.ShowFavoriteSheet(messageId))

    fun hideFavoriteSheet(): ChatOverlayStateDto? = applySafely(ChatOverlayEvent.HideFavoriteSheet)

    fun showPendingDeleteGroups(): ChatOverlayStateDto? =
        applySafely(ChatOverlayEvent.ShowPendingDeleteGroups)

    fun hidePendingDeleteGroups(): ChatOverlayStateDto? =
        applySafely(ChatOverlayEvent.HidePendingDeleteGroups)

    /** Forget every target/flag (conversation change, delete lock). */
    fun clear(): ChatOverlayStateDto? = applySafely(ChatOverlayEvent.Clear)

    /** Return to defaults while keeping the controller usable. */
    fun reset(): ChatOverlayStateDto? = applySafely(ChatOverlayEvent.Close)

    companion object {
        fun restore(savedJson: String?): ChatOverlayController = ChatOverlayController(savedJson)

        val saver: Saver<ChatOverlayController, String> = Saver(
            save = { it.saveJson() },
            restore = { ChatOverlayController.restore(it) },
        )
    }
}
