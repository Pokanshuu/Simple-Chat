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

/** Rust snapshot for `chat_ui::chat_transients`. */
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
 * Compose-facing wrapper around Rust chat-screen transient targets/feedback
 * (`chat_ui::chat_transients`, the 32nd stateful UI registry).
 *
 * Rust owns the image-reference picker owner key, the conversation export
 * hint text and the conversation wallpaper editor visibility. The picker
 * launcher, reference image list, export file I/O, wallpaper editor UI and all
 * rendering stay with Compose. Use through `rememberSaveable(saver = ...)` so
 * `referencePickerOwner` survives Activity recreation like before.
 */
class ChatTransientController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    private var handle: Long = 0L

    var state: ChatTransientsStateDto by mutableStateOf(ChatTransientsStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatTransientController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Chat transient state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.chatTransientsNew(restoreJson)
        check(created != 0L) {
            "NativeCore.chatTransientsNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.chatTransientsSnapshot(created)
                ?: error("NativeCore.chatTransientsSnapshot returned null for a fresh handle")
            state = ChatTransientsJson.decodeFromString(ChatTransientsStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatTransientsFree(created)
            throw failure
        }
        handle = created
    }

    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val referencePickerOwner: String? get() = state.referencePickerOwner
    val exportHint: String? get() = state.exportHint
    val wallpaperEditorOpen: Boolean get() = state.wallpaperEditorOpen

    fun dispatch(eventJson: String): ChatTransientsStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.chatTransientsDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ChatTransientsJson.decodeFromString(ChatTransientsStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    private fun messageEvent(type: String, key: String, message: String): ChatTransientsStateDto? = dispatch(
        buildJsonObject {
            put("type", type)
            put(key, message)
        }.toString(),
    )

    /** Record which composer owns the pending photo-picker result (blank clears). */
    fun beginReferencePick(owner: String): ChatTransientsStateDto? =
        messageEvent("beginReferencePick", "owner", owner)

    /** Photo picker returned/cancelled: clear the owner before processing. */
    fun finishReferencePick(): ChatTransientsStateDto? = dispatch("""{"type":"finishReferencePick"}""")

    /** Show a conversation-export result/error hint (blank clears). */
    fun showExportHint(message: String): ChatTransientsStateDto? =
        messageEvent("showExportHint", "message", message)

    /** Clear the export hint when starting another export. */
    fun clearExportHint(): ChatTransientsStateDto? = dispatch("""{"type":"clearExportHint"}""")

    fun openWallpaperEditor(): ChatTransientsStateDto? = dispatch("""{"type":"openWallpaperEditor"}""")

    fun closeWallpaperEditor(): ChatTransientsStateDto? = dispatch("""{"type":"closeWallpaperEditor"}""")

    /** Clear all chat transient targets/feedback while keeping the handle usable. */
    fun reset(): ChatTransientsStateDto? = dispatch("""{"type":"reset"}""")

    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.chatTransientsSnapshot(current) else null
        snapshot ?: ChatTransientsJson.encodeToString(ChatTransientsStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = ChatTransientsStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.chatTransientsFree(current)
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
