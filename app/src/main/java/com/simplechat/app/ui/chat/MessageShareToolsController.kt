package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** Snapshot of the share/export workflow state (formerly Rust `chat_ui::message_share_tools`). */
@Serializable
data class MessageShareToolsStateDto(
    val busy: Boolean = false,
    val hint: String? = null,
    val preview: Boolean = false,
    val generatedWallpaper: Boolean = false,
    val imageMode: String = "long",
    val hideBranding: Boolean = false,
    val personalizedChoice: Boolean? = null,
)

internal val MessageShareToolsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the message-share workflow state (formerly Rust
 * `chat_ui::message_share_tools`, the 33rd stateful UI registry).
 *
 * The pure-Kotlin [MessageShareToolsMachine] behind this controller owns
 * busy/hint/preview/generatedWallpaper/imageMode/hideBranding/
 * personalizedChoice; the actual copy/share/save I/O, temp file assets
 * (`markdownFile`, `images`, `imageDocument`), SAF launchers, style resolution
 * and rendering remain with Compose and the share helpers. Restore through
 * `rememberSaveable` keeps image options/preview hints across Activity
 * recreation like the old saveable selections.
 *
 * Async export call sites report results through [ShareExportRunner] (an
 * `OperationGate` ticket per request) so stale callbacks/finally blocks never
 * clear a newer busy flag or overwrite newer results/hints.
 */
internal class MessageShareToolsController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    private var closedFlag = false

    var state: MessageShareToolsStateDto by mutableStateOf(
        decodeMessageShareToolsState(restoreJson) ?: MessageShareToolsStateDto(),
    )
        private set

    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    val busy: Boolean get() = state.busy
    val hint: String? get() = state.hint
    val preview: Boolean get() = state.preview
    val generatedWallpaper: Boolean get() = state.generatedWallpaper
    val imageMode: ShareImageMode
        get() = when (state.imageMode) {
            "pages" -> ShareImageMode.PAGES
            else -> ShareImageMode.LONG
        }
    val hideBranding: Boolean get() = state.hideBranding
    val personalizedChoice: Boolean? get() = state.personalizedChoice

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): MessageShareToolsStateDto? {
        val event = parseMessageShareToolsEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: MessageShareToolsEvent): MessageShareToolsStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = state.apply(event)
        state = next
        next
    }

    /** Start a share/copy/save/export operation: busy=true, stale hint cleared. */
    fun beginExport(): MessageShareToolsStateDto? = applySafely(MessageShareToolsEvent.BeginExport)

    /** Finish the operation: busy=false, keeps any hint set by the block. */
    fun finishExport(): MessageShareToolsStateDto? = applySafely(MessageShareToolsEvent.FinishExport)

    /** Set a result/error hint (blank clears it). */
    fun setHint(message: String): MessageShareToolsStateDto? =
        applySafely(MessageShareToolsEvent.SetHint(message))

    /** Show the generated image preview, recording whether wallpaper was embedded. */
    fun showPreview(generatedWallpaper: Boolean): MessageShareToolsStateDto? =
        applySafely(MessageShareToolsEvent.ShowPreview(generatedWallpaper))

    /** Hide the preview dialog without disturbing hints/options. */
    fun closePreview(): MessageShareToolsStateDto? = applySafely(MessageShareToolsEvent.ClosePreview)

    fun setImageMode(mode: ShareImageMode): MessageShareToolsStateDto? =
        applySafely(
            MessageShareToolsEvent.SetImageMode(
                if (mode == ShareImageMode.PAGES) ShareImageModeWire.PAGES else ShareImageModeWire.LONG,
            ),
        )

    fun setHideBranding(value: Boolean): MessageShareToolsStateDto? =
        applySafely(MessageShareToolsEvent.SetHideBranding(value))

    /** Explicit personalized-style choice; `null` falls back to stored setting. */
    fun setPersonalizedChoice(value: Boolean?): MessageShareToolsStateDto? =
        applySafely(MessageShareToolsEvent.SetPersonalizedChoice(value))

    /** Clear all workflow state while keeping the controller usable. */
    fun reset(): MessageShareToolsStateDto? = applySafely(MessageShareToolsEvent.Reset)

    fun saveJson(): String = synchronized(lock) {
        MessageShareToolsJson.encodeToString(MessageShareToolsStateDto.serializer(), state)
    }

    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = MessageShareToolsStateDto()
        }
    }

    companion object {
        fun restore(savedJson: String?): MessageShareToolsController = MessageShareToolsController(savedJson)

        val saver: Saver<MessageShareToolsController, String> = Saver(
            save = { it.saveJson() },
            restore = { MessageShareToolsController.restore(it) },
        )
    }
}
