package com.simplechat.app.ui.settings

import com.simplechat.app.data.FontSlot

/**
 * Pure Kotlin custom-theme-editor navigation/preview state machine (formerly
 * Rust `chat_ui::theme_editor_state`).
 *
 * Fields:
 * - `dark` — preview light/dark toggle, synced from the current theme on entry
 *   and when the system theme changes;
 * - `mainTab` — active edit tab (`adjust`/`crop`/`text`/`effects`);
 * - `textPane` — typography sub-pane (`size`/`user`/`assistant`/`ui`);
 * - `importSlot` — font slot awaiting the system document picker (nullable,
 *   restored through the Saver so a picker result after recreation still
 *   targets the right slot);
 * - `managing` — font library dialog visibility.
 *
 * `TypographyDraft`, imported fonts, wallpaper files, preview rendering and
 * document-picker I/O remain in Compose / `SettingsStore` / font helpers.
 */

/** One theme-editor intent (formerly `chat_ui::theme_editor_state::ThemeEditorEvent`). */
internal sealed interface ThemeEditorEvent {
    data class SetDark(val value: Boolean) : ThemeEditorEvent
    data class SelectTab(val tab: EditTab) : ThemeEditorEvent
    data class SelectTextPane(val pane: TextPane) : ThemeEditorEvent
    data class BeginFontImport(val slot: FontSlot) : ThemeEditorEvent
    data object FinishFontImport : ThemeEditorEvent
    data object OpenFontManager : ThemeEditorEvent
    data object CloseFontManager : ThemeEditorEvent
    data object Reset : ThemeEditorEvent
    data object Close : ThemeEditorEvent
}

/** Strict enum wire lookups used by restore/event parsing; unknown values return `null`. */
internal fun editTabWireOrNull(wire: String): EditTab? = when (wire) {
    "crop" -> EditTab.CROP
    "adjust" -> EditTab.ADJUST
    "text" -> EditTab.TEXT
    "effects" -> EditTab.EFFECTS
    else -> null
}

internal fun textPaneWireOrNull(wire: String): TextPane? = when (wire) {
    "size" -> TextPane.SIZE
    "user" -> TextPane.USER
    "assistant" -> TextPane.ASSISTANT
    "ui" -> TextPane.UI
    else -> null
}

internal fun fontSlotWireOrNull(wire: String?): FontSlot? = when (wire) {
    "ui" -> FontSlot.UI
    "user" -> FontSlot.USER
    "assistant" -> FontSlot.ASSISTANT
    else -> null
}

/** Repairs raw DTOs with unknown enum strings back to the defaults. */
internal fun ThemeEditorStateDto.normalized(): ThemeEditorStateDto = copy(
    mainTab = editTabWireOrNull(mainTab)?.wireName() ?: EditTab.ADJUST.wireName(),
    textPane = textPaneWireOrNull(textPane)?.wireName() ?: TextPane.ASSISTANT.wireName(),
    importSlot = if (importSlot == null) null else fontSlotWireOrNull(importSlot)?.wireName(),
)

/** Invariants: every enum string is a known wire value; all other fields are free. */
internal fun ThemeEditorStateDto.invariantsHold(): Boolean =
    editTabWireOrNull(mainTab) != null &&
        textPaneWireOrNull(textPane) != null &&
        (importSlot == null || fontSlotWireOrNull(importSlot) != null)

/** Pure transition; selecting modes is free and `finishFontImport` only clears the slot. */
internal fun ThemeEditorStateDto.apply(event: ThemeEditorEvent): ThemeEditorStateDto {
    val base = normalized()
    val next = when (event) {
        is ThemeEditorEvent.SetDark -> base.copy(dark = event.value)
        is ThemeEditorEvent.SelectTab -> base.copy(mainTab = event.tab.wireName())
        is ThemeEditorEvent.SelectTextPane -> base.copy(textPane = event.pane.wireName())
        is ThemeEditorEvent.BeginFontImport -> base.copy(importSlot = event.slot.wireName())
        ThemeEditorEvent.FinishFontImport -> base.copy(importSlot = null)
        ThemeEditorEvent.OpenFontManager -> base.copy(managing = true)
        ThemeEditorEvent.CloseFontManager -> base.copy(managing = false)
        ThemeEditorEvent.Reset,
        ThemeEditorEvent.Close,
        -> return ThemeEditorStateDto()
    }
    return next.normalized()
}

/**
 * Parses one event JSON object. `setDark` requires a boolean `value`,
 * `selectTab`/`selectTextPane` require known tab/pane wire values,
 * `beginFontImport` requires a known slot; the rest are unit events. Unknown
 * fields are ignored; unknown enum values, wrong types, missing fields,
 * unknown types, malformed JSON and non-object shapes return `null`.
 */
internal fun parseThemeEditorEvent(eventJson: String): ThemeEditorEvent? {
    val obj = parseSettingsJsonObject(eventJson) ?: return null
    return when (obj.stringField("type")) {
        "setDark" -> ThemeEditorEvent.SetDark(obj.booleanField("value") ?: return null)
        "selectTab" -> {
            val tab = editTabWireOrNull(obj.stringField("tab") ?: return null) ?: return null
            ThemeEditorEvent.SelectTab(tab)
        }
        "selectTextPane" -> {
            val pane = textPaneWireOrNull(obj.stringField("pane") ?: return null) ?: return null
            ThemeEditorEvent.SelectTextPane(pane)
        }
        "beginFontImport" -> {
            val slot = fontSlotWireOrNull(obj.stringField("slot")) ?: return null
            ThemeEditorEvent.BeginFontImport(slot)
        }
        "finishFontImport" -> ThemeEditorEvent.FinishFontImport
        "openFontManager" -> ThemeEditorEvent.OpenFontManager
        "closeFontManager" -> ThemeEditorEvent.CloseFontManager
        "reset" -> ThemeEditorEvent.Reset
        "close" -> ThemeEditorEvent.Close
        else -> null
    }
}

/**
 * Decodes a saved snapshot. Blank input restores defaults; wrong field types,
 * unknown enum values and non-object JSON return `null`. Unknown fields are
 * ignored and missing fields take their defaults.
 */
internal fun decodeThemeEditorState(savedJson: String): ThemeEditorStateDto? {
    if (savedJson.trim().isEmpty()) return ThemeEditorStateDto()
    val obj = parseSettingsJsonObject(savedJson) ?: return null
    val dark = obj.booleanFieldOrDefault("dark", false) ?: return null
    val mainTab = obj.stringFieldOrDefault("mainTab", "adjust") ?: return null
    if (editTabWireOrNull(mainTab) == null) return null
    val textPane = obj.stringFieldOrDefault("textPane", "assistant") ?: return null
    if (textPaneWireOrNull(textPane) == null) return null
    val importSlot = when (val field = obj.optionalStringField("importSlot")) {
        is OptionalStringField.Value -> field.value
        OptionalStringField.Invalid -> return null
    }
    if (importSlot != null && fontSlotWireOrNull(importSlot) == null) return null
    val managing = obj.booleanFieldOrDefault("managing", false) ?: return null
    return ThemeEditorStateDto(
        dark = dark,
        mainTab = mainTab,
        textPane = textPane,
        importSlot = importSlot,
        managing = managing,
    )
}
