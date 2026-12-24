package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** Rust snapshot for `chat_ui::wallpaper_edit_state`. */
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
 * Compose-facing wrapper around Rust wallpaper-editor workflow state
 * (`chat_ui::wallpaper_edit_state`, the 37th stateful UI registry).
 *
 * Rust owns removed/saving/imageAction and their transitions. Decoded crop
 * source/bitmap assets, `loadOriginal`, crop geometry (zoom/pan/cropChanged),
 * picker I/O, cropping/saving, commit and rendering remain with Compose and
 * `WallpaperFiles`.
 */
internal class WallpaperEditStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    private var handle: Long = 0L

    var state: WallpaperEditStateDto by mutableStateOf(WallpaperEditStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "WallpaperEditStateController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Wallpaper edit state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.wallpaperEditStateNew(restoreJson)
        check(created != 0L) {
            "NativeCore.wallpaperEditStateNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.wallpaperEditStateSnapshot(created)
                ?: error("NativeCore.wallpaperEditStateSnapshot returned null for a fresh handle")
            state = WallpaperEditStateJson.decodeFromString(WallpaperEditStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.wallpaperEditStateFree(created)
            throw failure
        }
        handle = created
    }

    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val removed: Boolean get() = state.removed
    val saving: Boolean get() = state.saving
    val imageAction: Int get() = state.imageAction

    fun dispatch(eventJson: String): WallpaperEditStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.wallpaperEditStateDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = WallpaperEditStateJson.decodeFromString(WallpaperEditStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** A new image was decoded by the picker: clears removed and bumps the crop reset key. */
    fun pickNewImage(): WallpaperEditStateDto? = dispatch("""{"type":"pickNewImage"}""")

    /** Remove the current image (also bumps the crop reset key). */
    fun removeImage(): WallpaperEditStateDto? = dispatch("""{"type":"removeImage"}""")

    /** Save/crop/commit coroutine started: disables close/save. */
    fun beginSave(): WallpaperEditStateDto? = dispatch("""{"type":"beginSave"}""")

    /** Save coroutine finished (success/cancel/failure): re-enables controls. */
    fun finishSave(): WallpaperEditStateDto? = dispatch("""{"type":"finishSave"}""")

    fun reset(): WallpaperEditStateDto? = dispatch("""{"type":"reset"}""")

    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.wallpaperEditStateSnapshot(current) else null
        snapshot ?: WallpaperEditStateJson.encodeToString(WallpaperEditStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = WallpaperEditStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.wallpaperEditStateFree(current)
        }
    }

    companion object {
        fun restore(savedJson: String?): WallpaperEditStateController = WallpaperEditStateController(savedJson)

        val saver: Saver<WallpaperEditStateController, String> = Saver(
            save = { it.saveJson() },
            restore = { WallpaperEditStateController.restore(it) },
        )
    }
}
