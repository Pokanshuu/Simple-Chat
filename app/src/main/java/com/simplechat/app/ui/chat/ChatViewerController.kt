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
 * Wire DTO for the image viewer target (all fields always present):
 * - message image: `source="message"`, `messageId`, `imageOrdinal` (ordinal
 *   among that message's image attachments), `imageIndex=null`, `allowCrop=false`;
 * - pending image: `source="pending"`, `imageIndex` (index into the composer's
 *   current image attachment list), `allowCrop`, `messageId/imageOrdinal=null`.
 */
@Serializable
data class ChatViewerTargetDto(
    val source: String = "",
    val messageId: String? = null,
    val imageOrdinal: Int? = null,
    val imageIndex: Int? = null,
    val allowCrop: Boolean = false,
)

/**
 * Immutable image viewer / pending crop target owned by Rust
 * (`chat_ui::chat_viewer::ChatViewerState`). Default wire:
 * `{"viewer":null,"cropIndex":null}`.
 */
@Serializable
data class ChatViewerStateDto(
    val viewer: ChatViewerTargetDto? = null,
    val cropIndex: Int? = null,
)

/** JSON dialect shared with Rust (explicit nulls/defaults + forward-compatible reads). */
internal val ChatViewerJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around the Rust chat image-viewer / pending-crop
 * target state (`chat_ui::chat_viewer`), the 22nd independent Rust UI registry.
 *
 * The image lists, selected `Attachment` and decoded crop `Bitmap` are assets
 * owned by Compose. Rust owns only the target:
 * - [openMessage] / [openPending] replace [viewer] and clear any stale crop;
 * - [dismissViewer] clears the viewer;
 * - [beginCrop] moves a croppable pending viewer to [cropIndex] and clears the
 *   viewer (message viewers and image-reference pending viewers cannot crop);
 * - [finishCrop] clears [cropIndex] after confirm/dismiss/decode failure;
 * - [reset] clears both (conversation change).
 */
class ChatViewerController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: ChatViewerStateDto by mutableStateOf(ChatViewerStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatViewerController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Viewer/crop target state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.chatViewerNew(restoreJson)
        check(created != 0L) {
            "NativeCore.chatViewerNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.chatViewerSnapshot(created)
                ?: error("NativeCore.chatViewerSnapshot returned null for a fresh handle")
            state = ChatViewerJson.decodeFromString(ChatViewerStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatViewerFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val viewer: ChatViewerTargetDto? get() = state.viewer
    val cropIndex: Int? get() = state.cropIndex

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ChatViewerStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.chatViewerDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ChatViewerJson.decodeFromString(ChatViewerStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Authoritative Rust snapshot for [saver]; falls back to last state after close. */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.chatViewerSnapshot(current) else null
        snapshot ?: ChatViewerJson.encodeToString(ChatViewerStateDto.serializer(), state)
    }

    /** Releases the native handle and resets [state]; idempotent. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = ChatViewerStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.chatViewerFree(current)
        }
    }

    /** Open a message image; [imageOrdinal] indexes that message's image attachments. */
    fun openMessage(messageId: String, imageOrdinal: Int): ChatViewerStateDto? = dispatch(
        buildJsonObject {
            put("type", "openMessage")
            put("messageId", messageId)
            put("imageOrdinal", imageOrdinal)
        }.toString(),
    )

    /** Open a composer attachment image; [allowCrop] is true for regular pending images. */
    fun openPending(imageIndex: Int, allowCrop: Boolean): ChatViewerStateDto? = dispatch(
        buildJsonObject {
            put("type", "openPending")
            put("imageIndex", imageIndex)
            put("allowCrop", allowCrop)
        }.toString(),
    )

    fun dismissViewer(): ChatViewerStateDto? = dispatch("""{"type":"dismissViewer"}""")

    /** Move a croppable pending viewer to [cropIndex]; other viewer kinds are unchanged. */
    fun beginCrop(): ChatViewerStateDto? = dispatch("""{"type":"beginCrop"}""")

    /** Clear [cropIndex] after crop confirm/dismiss or decode failure. */
    fun finishCrop(): ChatViewerStateDto? = dispatch("""{"type":"finishCrop"}""")

    /** Clear viewer and crop target (conversation change), handle stays usable. */
    fun reset(): ChatViewerStateDto? = dispatch("""{"type":"reset"}""")

    companion object {
        fun restore(savedJson: String?): ChatViewerController = ChatViewerController(savedJson)

        val saver: Saver<ChatViewerController, String> = Saver(
            save = { it.saveJson() },
            restore = { ChatViewerController.restore(it) },
        )
    }
}
