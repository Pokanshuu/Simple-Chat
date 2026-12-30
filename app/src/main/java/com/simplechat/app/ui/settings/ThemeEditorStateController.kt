package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.FontSlot
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** Snapshot of the custom theme editor's navigation/preview state. */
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

internal fun editTabFromWire(wire: String): EditTab = editTabWireOrNull(wire) ?: EditTab.ADJUST

internal fun TextPane.wireName(): String = when (this) {
    TextPane.SIZE -> "size"
    TextPane.USER -> "user"
    TextPane.ASSISTANT -> "assistant"
    TextPane.UI -> "ui"
}

internal fun textPaneFromWire(wire: String): TextPane = textPaneWireOrNull(wire) ?: TextPane.ASSISTANT

internal fun FontSlot.wireName(): String = when (this) {
    FontSlot.UI -> "ui"
    FontSlot.USER -> "user"
    FontSlot.ASSISTANT -> "assistant"
}

internal fun fontSlotFromWire(wire: String?): FontSlot? = fontSlotWireOrNull(wire)

/**
 * Compose-facing holder for custom-theme-editor navigation/preview state.
 *
 * The state machine lives in Kotlin (`ThemeEditorStateMachine.kt`): the
 * controller owns preview dark/light, active edit tab, typography sub-pane,
 * pending font-import slot and font-library dialog visibility. `TypographyDraft`,
 * imported fonts, document picker/import I/O, preview rendering and dialogs
 * remain with Compose / `SettingsStore` / font helpers.
 *
 * `initialDark` / `initialTab` only seed a *fresh* controller; a non-null
 * [restoreJson] always wins, so Activity recreation keeps the edited tab and
 * pending font-import slot. A fresh [initialDark] `true` seeds the preview to
 * dark, and a later [setDark] call re-syncs it to the system theme.
 *
 * The controller keeps no native handle; [close] is a pure Kotlin lifecycle
 * flag that resets the state like the old handle release did.
 */
internal class ThemeEditorStateController(
    initialDark: Boolean = false,
    initialTab: EditTab = EditTab.ADJUST,
    restoreJson: String? = null,
) : Closeable {
    /** Latest snapshot. */
    var state: ThemeEditorStateDto by mutableStateOf(
        if (restoreJson == null) {
            var initial = ThemeEditorStateDto()
            if (initialDark) initial = initial.copy(dark = true)
            if (initialTab != EditTab.ADJUST) initial = initial.copy(mainTab = initialTab.wireName())
            initial
        } else {
            decodeThemeEditorState(restoreJson) ?: ThemeEditorStateDto()
        },
    )
        private set

    private var isClosed = false

    val closed: Boolean get() = isClosed

    val dark: Boolean get() = state.dark
    val mainTab: EditTab get() = editTabFromWire(state.mainTab)
    val textPane: TextPane get() = textPaneFromWire(state.textPane)
    val importSlot: FontSlot? get() = fontSlotFromWire(state.importSlot)
    val managing: Boolean get() = state.managing

    /**
     * Applies one JSON event (`setDark` / `selectTab` / `selectTextPane` /
     * `beginFontImport` / `finishFontImport` / `openFontManager` /
     * `closeFontManager` / `reset` / `close`) and publishes the result.
     * Malformed events return `null` without changing [state].
     */
    fun dispatch(eventJson: String): ThemeEditorStateDto? {
        if (isClosed) return null
        val event = parseThemeEditorEvent(eventJson) ?: return null
        return publish(event)
    }

    private fun publish(event: ThemeEditorEvent): ThemeEditorStateDto? {
        if (isClosed) return null
        val next = state.apply(event)
        state = next
        return next
    }

    fun setDark(value: Boolean): ThemeEditorStateDto? = publish(ThemeEditorEvent.SetDark(value))

    fun selectTab(tab: EditTab): ThemeEditorStateDto? = publish(ThemeEditorEvent.SelectTab(tab))

    fun selectTextPane(pane: TextPane): ThemeEditorStateDto? = publish(ThemeEditorEvent.SelectTextPane(pane))

    /** Record which font slot is awaiting the document picker result. */
    fun beginFontImport(slot: FontSlot): ThemeEditorStateDto? = publish(ThemeEditorEvent.BeginFontImport(slot))

    /** Picker returned/cancelled: clear the pending slot before importing. */
    fun finishFontImport(): ThemeEditorStateDto? = publish(ThemeEditorEvent.FinishFontImport)

    fun openFontManager(): ThemeEditorStateDto? = publish(ThemeEditorEvent.OpenFontManager)
    fun closeFontManager(): ThemeEditorStateDto? = publish(ThemeEditorEvent.CloseFontManager)

    fun reset(): ThemeEditorStateDto? = publish(ThemeEditorEvent.Reset)

    fun saveJson(): String = ThemeEditorStateJson.encodeToString(ThemeEditorStateDto.serializer(), state)

    /** Stops accepting events and resets the state. Idempotent. */
    override fun close() {
        isClosed = true
        state = ThemeEditorStateDto()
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
