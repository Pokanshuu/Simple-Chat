package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/** Rust snapshot for `chat_ui::message_share_tools`. */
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
 * Compose-facing wrapper around Rust message-share workflow state
 * (`chat_ui::message_share_tools`, the 33rd stateful UI registry).
 *
 * Rust owns busy/hint/preview/generatedWallpaper/imageMode/hideBranding/
 * personalizedChoice; the actual copy/share/save I/O, temp file assets
 * (`markdownFile`, `images`, `imageDocument`), SAF launchers, style resolution
 * and rendering remain with Compose and the share helpers. Restore through
 * `rememberSaveable` keeps image options/preview hints across Activity
 * recreation like the old saveable selections.
 */
internal class MessageShareToolsController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    private var handle: Long = 0L

    var state: MessageShareToolsStateDto by mutableStateOf(MessageShareToolsStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "MessageShareToolsController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Share-tools workflow state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.messageShareToolsNew(restoreJson)
        check(created != 0L) {
            "NativeCore.messageShareToolsNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.messageShareToolsSnapshot(created)
                ?: error("NativeCore.messageShareToolsSnapshot returned null for a fresh handle")
            state = MessageShareToolsJson.decodeFromString(MessageShareToolsStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.messageShareToolsFree(created)
            throw failure
        }
        handle = created
    }

    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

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

    fun dispatch(eventJson: String): MessageShareToolsStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.messageShareToolsDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = MessageShareToolsJson.decodeFromString(MessageShareToolsStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Start a share/copy/save/export operation: busy=true, stale hint cleared. */
    fun beginExport(): MessageShareToolsStateDto? = dispatch("""{"type":"beginExport"}""")

    /** Finish the operation: busy=false, keeps any hint set by the block. */
    fun finishExport(): MessageShareToolsStateDto? = dispatch("""{"type":"finishExport"}""")

    /** Set a result/error hint (blank clears it). */
    fun setHint(message: String): MessageShareToolsStateDto? = dispatch(
        buildJsonObject {
            put("type", "setHint")
            put("message", message)
        }.toString(),
    )

    /** Show the generated image preview, recording whether wallpaper was embedded. */
    fun showPreview(generatedWallpaper: Boolean): MessageShareToolsStateDto? = dispatch(
        buildJsonObject {
            put("type", "showPreview")
            put("generatedWallpaper", generatedWallpaper)
        }.toString(),
    )

    /** Hide the preview dialog without disturbing hints/options. */
    fun closePreview(): MessageShareToolsStateDto? = dispatch("""{"type":"closePreview"}""")

    fun setImageMode(mode: ShareImageMode): MessageShareToolsStateDto? = dispatch(
        buildJsonObject {
            put("type", "setImageMode")
            put("mode", if (mode == ShareImageMode.PAGES) "pages" else "long")
        }.toString(),
    )

    fun setHideBranding(value: Boolean): MessageShareToolsStateDto? = dispatch(
        buildJsonObject {
            put("type", "setHideBranding")
            put("value", value)
        }.toString(),
    )

    /** Explicit personalized-style choice; `null` falls back to stored setting. */
    fun setPersonalizedChoice(value: Boolean?): MessageShareToolsStateDto? = dispatch(
        buildJsonObject {
            put("type", "setPersonalizedChoice")
            put("value", value?.let(::JsonPrimitive) ?: JsonNull)
        }.toString(),
    )

    /** Clear all workflow state while keeping the handle usable. */
    fun reset(): MessageShareToolsStateDto? = dispatch("""{"type":"reset"}""")

    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.messageShareToolsSnapshot(current) else null
        snapshot ?: MessageShareToolsJson.encodeToString(MessageShareToolsStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = MessageShareToolsStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.messageShareToolsFree(current)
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
