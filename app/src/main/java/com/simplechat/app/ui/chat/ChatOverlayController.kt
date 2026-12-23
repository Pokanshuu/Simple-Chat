package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Immutable chat dialog-target snapshot owned by Rust
 * (`chat_ui::chat_overlays::ChatOverlayState`). Every field is always present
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

/** JSON dialect shared with Rust (explicit nulls + defaults + forward-compatible reads). */
internal val ChatOverlayJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around Rust chat dialog targets
 * (`chat_ui::chat_overlays`), the 16th independent Rust UI state registry.
 *
 * `ChatScreen` used to keep `deleteTarget: UiMessage?`, `aiEditTarget:
 * AiEditRequest?`, `favoriteSheetMessage: UiMessage?` and
 * `pendingDeleteGroups: List<MessageShareGroup>?` in Compose and reset them by
 * hand on conversation switches and delete-lock changes. The target state now
 * lives in Rust: this controller owns one native handle, forwards show/hide
 * intents as JSON events, and publishes the returned snapshot without keeping
 * a second Kotlin state machine.
 *
 * Events (see `chat_ui::chat_overlays::ChatOverlayEvent`):
 * [showDelete]/[hideDelete], [showAiEdit]/[hideAiEdit],
 * [showFavoriteSheet]/[hideFavoriteSheet],
 * [showPendingDeleteGroups]/[hidePendingDeleteGroups], [clear], [reset].
 * Blank message ids are ignored by Rust. Compose resolves the ids against
 * `vm.messages`, computes the selected groups from the live share selection,
 * renders the dialogs/sheets and performs the side effects.
 */
class ChatOverlayController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: ChatOverlayStateDto by mutableStateOf(ChatOverlayStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatOverlayController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The chat dialog-target state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.chatOverlayNew(restoreJson)
        check(created != 0L) {
            "NativeCore.chatOverlayNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.chatOverlaySnapshot(created)
                ?: error("NativeCore.chatOverlaySnapshot returned null for a fresh handle")
            state = ChatOverlayJson.decodeFromString(ChatOverlayStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatOverlayFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val deleteMessageId: String? get() = state.deleteMessageId
    val aiEditMessageId: String? get() = state.aiEditMessageId
    val favoriteSheetMessageId: String? get() = state.favoriteSheetMessageId
    val pendingDeleteGroups: Boolean get() = state.pendingDeleteGroups

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ChatOverlayStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.chatOverlayDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ChatOverlayJson.decodeFromString(ChatOverlayStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Authoritative Rust snapshot for [saver]; falls back to last state after close. */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.chatOverlaySnapshot(current) else null
        snapshot ?: ChatOverlayJson.encodeToString(ChatOverlayStateDto.serializer(), state)
    }

    /** Releases the native handle and resets [state]; idempotent. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = ChatOverlayStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.chatOverlayFree(current)
        }
    }

    fun showDelete(messageId: String): ChatOverlayStateDto? = dispatch(
        buildJsonObject { put("type", "showDelete"); put("messageId", messageId) }.toString(),
    )

    fun hideDelete(): ChatOverlayStateDto? = dispatch("""{"type":"hideDelete"}""")

    fun showAiEdit(messageId: String): ChatOverlayStateDto? = dispatch(
        buildJsonObject { put("type", "showAiEdit"); put("messageId", messageId) }.toString(),
    )

    fun hideAiEdit(): ChatOverlayStateDto? = dispatch("""{"type":"hideAiEdit"}""")

    fun showFavoriteSheet(messageId: String): ChatOverlayStateDto? = dispatch(
        buildJsonObject { put("type", "showFavoriteSheet"); put("messageId", messageId) }.toString(),
    )

    fun hideFavoriteSheet(): ChatOverlayStateDto? = dispatch("""{"type":"hideFavoriteSheet"}""")

    fun showPendingDeleteGroups(): ChatOverlayStateDto? = dispatch("""{"type":"showPendingDeleteGroups"}""")

    fun hidePendingDeleteGroups(): ChatOverlayStateDto? = dispatch("""{"type":"hidePendingDeleteGroups"}""")

    /** Forget every target/flag (conversation change, delete lock). */
    fun clear(): ChatOverlayStateDto? = dispatch("""{"type":"clear"}""")

    /** Return to defaults while keeping the handle usable. */
    fun reset(): ChatOverlayStateDto? = dispatch("""{"type":"close"}""")

    companion object {
        fun restore(savedJson: String?): ChatOverlayController = ChatOverlayController(savedJson)

        val saver: Saver<ChatOverlayController, String> = Saver(
            save = { it.saveJson() },
            restore = { ChatOverlayController.restore(it) },
        )
    }
}
