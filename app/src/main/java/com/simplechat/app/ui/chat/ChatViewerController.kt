package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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
 * Immutable image viewer / pending crop target (formerly owned by Rust
 * `chat_ui::chat_viewer::ChatViewerState`). Default wire:
 * `{"viewer":null,"cropIndex":null}`.
 */
@Serializable
data class ChatViewerStateDto(
    val viewer: ChatViewerTargetDto? = null,
    val cropIndex: Int? = null,
)

/** JSON dialect of saved snapshots (explicit nulls/defaults + forward-compatible reads). */
internal val ChatViewerJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the image-viewer / pending-crop target state
 * (formerly Rust `chat_ui::chat_viewer`, the 22nd independent UI registry).
 *
 * The image lists, selected `Attachment` and decoded crop `Bitmap` are assets
 * owned by Compose. The pure-Kotlin [ChatViewerMachine] owns only the target:
 * - [openMessage] / [openPending] replace [viewer] and clear any stale crop;
 * - [dismissViewer] clears the viewer;
 * - [beginCrop] moves a croppable pending viewer to [cropIndex] and clears the
 *   viewer (message viewers and image-reference pending viewers cannot crop);
 * - [finishCrop] clears [cropIndex] after confirm/dismiss/decode failure;
 * - [reset] clears both (conversation change).
 */
class ChatViewerController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest snapshot; corrupt restore JSON starts from defaults. */
    var state: ChatViewerStateDto by mutableStateOf(
        decodeChatViewerState(restoreJson) ?: ChatViewerStateDto(),
    )
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    val viewer: ChatViewerTargetDto? get() = state.viewer
    val cropIndex: Int? get() = state.cropIndex

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ChatViewerStateDto? {
        val event = parseChatViewerEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: ChatViewerEvent): ChatViewerStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = state.apply(event)
        state = next
        next
    }

    /** Snapshot for [saver]; encodes the current state. */
    fun saveJson(): String = synchronized(lock) {
        ChatViewerJson.encodeToString(ChatViewerStateDto.serializer(), state)
    }

    /** Marks the controller closed and resets [state]; idempotent. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = ChatViewerStateDto()
        }
    }

    /** Open a message image; [imageOrdinal] indexes that message's image attachments. */
    fun openMessage(messageId: String, imageOrdinal: Int): ChatViewerStateDto? =
        applySafely(ChatViewerEvent.OpenMessage(messageId, imageOrdinal))

    /** Open a composer attachment image; [allowCrop] is true for regular pending images. */
    fun openPending(imageIndex: Int, allowCrop: Boolean): ChatViewerStateDto? =
        applySafely(ChatViewerEvent.OpenPending(imageIndex, allowCrop))

    fun dismissViewer(): ChatViewerStateDto? = applySafely(ChatViewerEvent.DismissViewer)

    /** Move a croppable pending viewer to [cropIndex]; other viewer kinds are unchanged. */
    fun beginCrop(): ChatViewerStateDto? = applySafely(ChatViewerEvent.BeginCrop)

    /** Clear [cropIndex] after crop confirm/dismiss or decode failure. */
    fun finishCrop(): ChatViewerStateDto? = applySafely(ChatViewerEvent.FinishCrop)

    /** Clear viewer and crop target (conversation change), handle stays usable. */
    fun reset(): ChatViewerStateDto? = applySafely(ChatViewerEvent.Reset)

    companion object {
        fun restore(savedJson: String?): ChatViewerController = ChatViewerController(savedJson)

        val saver: Saver<ChatViewerController, String> = Saver(
            save = { it.saveJson() },
            restore = { ChatViewerController.restore(it) },
        )
    }
}
