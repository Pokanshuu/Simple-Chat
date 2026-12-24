package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.FontSlot
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/** Rust snapshot for `chat_ui::theme_editor_state`. */
@Serializable
data class ThemeEditorStateDto(
    val dark: Boolean = false,
    val mainTab: String = "adjust",
    val textPane: String = "assistant",
    val importSlot: String? = null,
    val managing: Boolean = false,
)

internal val ThemeEditorStateJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

internal fun EditTab.wireName(): String = when (this) {
    EditTab.CROP -> "crop"
    EditTab.ADJUST -> "adjust"
    EditTab.TEXT -> "text"
    EditTab.EFFECTS -> "effects"
}

internal fun editTabFromWire(wire: String): EditTab = when (wire) {
    "crop" -> EditTab.CROP
    "text" -> EditTab.TEXT
    "effects" -> EditTab.EFFECTS
    else -> EditTab.ADJUST
}

internal fun TextPane.wireName(): String = when (this) {
    TextPane.SIZE -> "size"
    TextPane.USER -> "user"
    TextPane.ASSISTANT -> "assistant"
    TextPane.UI -> "ui"
}

internal fun textPaneFromWire(wire: String): TextPane = when (wire) {
    "size" -> TextPane.SIZE
    "user" -> TextPane.USER
    "ui" -> TextPane.UI
    else -> TextPane.ASSISTANT
}

internal fun FontSlot.wireName(): String = when (this) {
    FontSlot.UI -> "ui"
    FontSlot.USER -> "user"
    FontSlot.ASSISTANT -> "assistant"
}

internal fun fontSlotFromWire(wire: String?): FontSlot? = when (wire) {
    "ui" -> FontSlot.UI
    "user" -> FontSlot.USER
    "assistant" -> FontSlot.ASSISTANT
    else -> null
}

/**
 * Compose-facing wrapper around Rust custom-theme-editor navigation/preview
 * state (`chat_ui::theme_editor_state`, the 35th stateful UI registry).
 *
 * Rust owns preview dark/light, active edit tab, typography sub-pane, pending
 * font-import slot and font-library dialog visibility. `TypographyDraft`,
 * imported fonts, document picker/import I/O, preview rendering and dialogs
 * remain with Compose / `SettingsStore` / font helpers.
 */
internal class ThemeEditorStateController(
    initialDark: Boolean = false,
    initialTab: EditTab = EditTab.ADJUST,
    restoreJson: String? = null,
) : Closeable {
    private val lock = Any()

    private var handle: Long = 0L

    var state: ThemeEditorStateDto by mutableStateOf(ThemeEditorStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ThemeEditorStateController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Theme editor state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.themeEditorStateNew(restoreJson)
        check(created != 0L) {
            "NativeCore.themeEditorStateNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.themeEditorStateSnapshot(created)
                ?: error("NativeCore.themeEditorStateSnapshot returned null for a fresh handle")
            state = ThemeEditorStateJson.decodeFromString(ThemeEditorStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.themeEditorStateFree(created)
            throw failure
        }
        handle = created
        if (restoreJson == null) {
            if (initialDark) setDark(true)
            if (initialTab != EditTab.ADJUST) selectTab(initialTab)
        }
    }

    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val dark: Boolean get() = state.dark
    val mainTab: EditTab get() = editTabFromWire(state.mainTab)
    val textPane: TextPane get() = textPaneFromWire(state.textPane)
    val importSlot: FontSlot? get() = fontSlotFromWire(state.importSlot)
    val managing: Boolean get() = state.managing

    fun dispatch(eventJson: String): ThemeEditorStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.themeEditorStateDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ThemeEditorStateJson.decodeFromString(ThemeEditorStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    fun setDark(value: Boolean): ThemeEditorStateDto? = dispatch(
        buildJsonObject {
            put("type", "setDark")
            put("value", value)
        }.toString(),
    )

    fun selectTab(tab: EditTab): ThemeEditorStateDto? = dispatch(
        buildJsonObject {
            put("type", "selectTab")
            put("tab", tab.wireName())
        }.toString(),
    )

    fun selectTextPane(pane: TextPane): ThemeEditorStateDto? = dispatch(
        buildJsonObject {
            put("type", "selectTextPane")
            put("pane", pane.wireName())
        }.toString(),
    )

    /** Record which font slot is awaiting the document picker result. */
    fun beginFontImport(slot: FontSlot): ThemeEditorStateDto? = dispatch(
        buildJsonObject {
            put("type", "beginFontImport")
            put("slot", slot.wireName())
        }.toString(),
    )

    /** Picker returned/cancelled: clear the pending slot before importing. */
    fun finishFontImport(): ThemeEditorStateDto? = dispatch("""{"type":"finishFontImport"}""")

    fun openFontManager(): ThemeEditorStateDto? = dispatch("""{"type":"openFontManager"}""")
    fun closeFontManager(): ThemeEditorStateDto? = dispatch("""{"type":"closeFontManager"}""")

    fun reset(): ThemeEditorStateDto? = dispatch("""{"type":"reset"}""")

    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.themeEditorStateSnapshot(current) else null
        snapshot ?: ThemeEditorStateJson.encodeToString(ThemeEditorStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = ThemeEditorStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.themeEditorStateFree(current)
        }
    }

    companion object {
        fun restore(savedJson: String?): ThemeEditorStateController =
            ThemeEditorStateController(restoreJson = savedJson)

        val saver: Saver<ThemeEditorStateController, String> = Saver(
            save = { it.saveJson() },
            restore = { ThemeEditorStateController.restore(it) },
        )
    }
}
