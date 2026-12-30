package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** Snapshot of the wallpaper editor workflow state. */
@Serializable
data class WallpaperEditStateDto(
    val removed: Boolean = false,
    val saving: Boolean = false,
    val imageAction: Int = 0,
)

internal val WallpaperEditStateJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for wallpaper-editor workflow state.
 *
 * The state machine lives in Kotlin (`WallpaperEditStateMachine.kt`): the
 * controller owns `removed` / `saving` / `imageAction` and their transitions.
 * Decoded crop source/bitmap assets, `loadOriginal`, crop geometry
 * (`zoom`/`pan`/`cropChanged`), picker I/O, cropping/saving, commit and
 * rendering remain with Compose and `WallpaperFiles`.
 *
 * `imageAction` is a monotonically increasing key: picking a new image or
 * removing the wallpaper bumps it so Compose `remember(imageAction)` and
 * pointer-input keys reset crop state.
 *
 * The controller keeps no native handle; [close] is a pure Kotlin lifecycle
 * flag that resets the state like the old handle release did.
 */
internal class WallpaperEditStateController(restoreJson: String? = null) : Closeable {
    /** Latest snapshot. */
    var state: WallpaperEditStateDto by mutableStateOf(
        if (restoreJson == null) {
            WallpaperEditStateDto()
        } else {
            decodeWallpaperEditState(restoreJson) ?: WallpaperEditStateDto()
        },
    )
        private set

    private var isClosed = false

    val closed: Boolean get() = isClosed

    val removed: Boolean get() = state.removed
    val saving: Boolean get() = state.saving
    val imageAction: Int get() = state.imageAction

    /**
     * Applies one JSON event (`pickNewImage` / `removeImage` / `beginSave` /
     * `finishSave` / `reset` / `close`) and publishes the result. Malformed
     * events return `null` without changing [state].
     */
    fun dispatch(eventJson: String): WallpaperEditStateDto? {
        if (isClosed) return null
        val event = parseWallpaperEditEvent(eventJson) ?: return null
        return publish(event)
    }

    private fun publish(event: WallpaperEditEvent): WallpaperEditStateDto? {
        if (isClosed) return null
        val next = state.apply(event)
        state = next
        return next
    }

    /** A new image was decoded by the picker: clears removed and bumps the crop reset key. */
    fun pickNewImage(): WallpaperEditStateDto? = publish(WallpaperEditEvent.PickNewImage)

    /** Remove the current image (also bumps the crop reset key). */
    fun removeImage(): WallpaperEditStateDto? = publish(WallpaperEditEvent.RemoveImage)

    /** Save/crop/commit coroutine started: disables close/save. */
    fun beginSave(): WallpaperEditStateDto? = publish(WallpaperEditEvent.BeginSave)

    /** Save coroutine finished (success/cancel/failure): re-enables controls. */
    fun finishSave(): WallpaperEditStateDto? = publish(WallpaperEditEvent.FinishSave)

    fun reset(): WallpaperEditStateDto? = publish(WallpaperEditEvent.Reset)

    fun saveJson(): String = WallpaperEditStateJson.encodeToString(WallpaperEditStateDto.serializer(), state)

    /** Stops accepting events and resets the state. Idempotent. */
    override fun close() {
        isClosed = true
        state = WallpaperEditStateDto()
    }

    companion object {
        fun restore(savedJson: String?): WallpaperEditStateController = WallpaperEditStateController(savedJson)

        val saver: Saver<WallpaperEditStateController, String> = Saver(
            save = { it.saveJson() },
            restore = { WallpaperEditStateController.restore(it) },
        )
    }
}
