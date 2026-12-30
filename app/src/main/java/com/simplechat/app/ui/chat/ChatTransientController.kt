package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** Snapshot for chat-screen transient targets/feedback (formerly `chat_ui::chat_transients`). */
@Serializable
data class ChatTransientsStateDto(
    val referencePickerOwner: String? = null,
    val exportHint: String? = null,
    val wallpaperEditorOpen: Boolean = false,
)

internal val ChatTransientsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for chat-screen transient targets/feedback (formerly
 * Rust `chat_ui::chat_transients`, the 32nd stateful UI registry).
 *
 * The pure-Kotlin [ChatTransientsMachine] owns the image-reference picker
 * owner key, the conversation export hint text and the conversation wallpaper
 * editor visibility. The picker launcher, reference image list, export file
 * I/O, wallpaper editor UI and all rendering stay with Compose. Use through
 * `rememberSaveable(saver = ...)` so `referencePickerOwner` survives Activity
 * recreation like before.
 */
class ChatTransientController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest snapshot; corrupt restore JSON starts from defaults. */
    var state: ChatTransientsStateDto by mutableStateOf(ChatTransientsMachine.restore(restoreJson))
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    val referencePickerOwner: String? get() = state.referencePickerOwner
    val exportHint: String? get() = state.exportHint
    val wallpaperEditorOpen: Boolean get() = state.wallpaperEditorOpen

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ChatTransientsStateDto? {
        val event = ChatTransientsMachine.parseEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: ChatTransientEvent): ChatTransientsStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = ChatTransientsMachine.apply(state, event)
        state = next
        next
    }

    /** Record which composer owns the pending photo-picker result (blank clears). */
    fun beginReferencePick(owner: String): ChatTransientsStateDto? =
        applySafely(ChatTransientEvent.BeginReferencePick(owner))

    /** Photo picker returned/cancelled: clear the owner before processing. */
    fun finishReferencePick(): ChatTransientsStateDto? =
        applySafely(ChatTransientEvent.FinishReferencePick)

    /** Show a conversation-export result/error hint (blank clears). */
    fun showExportHint(message: String): ChatTransientsStateDto? =
        applySafely(ChatTransientEvent.ShowExportHint(message))

    /** Clear the export hint when starting another export. */
    fun clearExportHint(): ChatTransientsStateDto? = applySafely(ChatTransientEvent.ClearExportHint)

    fun openWallpaperEditor(): ChatTransientsStateDto? = applySafely(ChatTransientEvent.OpenWallpaperEditor)

    fun closeWallpaperEditor(): ChatTransientsStateDto? = applySafely(ChatTransientEvent.CloseWallpaperEditor)

    /** Clear all chat transient targets/feedback while keeping the controller usable. */
    fun reset(): ChatTransientsStateDto? = applySafely(ChatTransientEvent.Reset)

    /** Snapshot for [saver]; encodes the current state (defaults after close). */
    fun saveJson(): String = synchronized(lock) {
        ChatTransientsJson.encodeToString(ChatTransientsStateDto.serializer(), state)
    }

    /** Releases the controller and resets [state] to defaults; idempotent. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = ChatTransientsStateDto()
        }
    }

    companion object {
        fun restore(savedJson: String?): ChatTransientController = ChatTransientController(savedJson)

        val saver: Saver<ChatTransientController, String> = Saver(
            save = { it.saveJson() },
            restore = { ChatTransientController.restore(it) },
        )
    }
}
