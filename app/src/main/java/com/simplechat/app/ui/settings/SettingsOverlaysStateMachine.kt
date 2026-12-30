package com.simplechat.app.ui.settings

/**
 * Pure Kotlin settings overlay state machine (formerly Rust
 * `chat_ui::settings_overlays`).
 *
 * `SettingsScreen` owns two `rememberSaveable` overlay targets: the custom
 * theme editor page and the "icon changed, restart to apply" confirmation.
 * The two overlays are mutually exclusive: opening one closes the other.
 * Restoring a conflicting snapshot keeps the more substantial custom theme
 * editor and drops the restart confirmation.
 */

/** One overlay intent (formerly `chat_ui::settings_overlays::SettingsOverlaysEvent`). */
internal sealed interface SettingsOverlaysEvent {
    data object OpenThemeEditor : SettingsOverlaysEvent
    data object CloseThemeEditor : SettingsOverlaysEvent
    data object OpenIconRestart : SettingsOverlaysEvent
    data object CloseIconRestart : SettingsOverlaysEvent
    data object Reset : SettingsOverlaysEvent
    data object Close : SettingsOverlaysEvent
}

/** Overlays are mutually exclusive; a conflicting state keeps the theme editor. */
internal fun SettingsOverlaysStateDto.normalized(): SettingsOverlaysStateDto =
    if (themeEditorOpen) copy(iconRestartOpen = false) else this

/** Invariant: the theme editor and the restart confirmation are never both open. */
internal fun SettingsOverlaysStateDto.invariantsHold(): Boolean = !(themeEditorOpen && iconRestartOpen)

/** Pure transition: `open*` closes the other overlay, `close*` clears only itself. */
internal fun SettingsOverlaysStateDto.apply(event: SettingsOverlaysEvent): SettingsOverlaysStateDto {
    val base = normalized()
    val next = when (event) {
        SettingsOverlaysEvent.OpenThemeEditor -> SettingsOverlaysStateDto(
            themeEditorOpen = true,
            iconRestartOpen = false,
        )
        SettingsOverlaysEvent.CloseThemeEditor -> base.copy(themeEditorOpen = false)
        SettingsOverlaysEvent.OpenIconRestart -> SettingsOverlaysStateDto(
            themeEditorOpen = false,
            iconRestartOpen = true,
        )
        SettingsOverlaysEvent.CloseIconRestart -> base.copy(iconRestartOpen = false)
        SettingsOverlaysEvent.Reset,
        SettingsOverlaysEvent.Close,
        -> SettingsOverlaysStateDto()
    }
    return next.normalized()
}

/**
 * Parses one event JSON object (`{"type":"openThemeEditor"}`, ...). Unit
 * events ignore unknown fields; malformed JSON, non-object shapes and unknown
 * types return `null`.
 */
internal fun parseSettingsOverlaysEvent(eventJson: String): SettingsOverlaysEvent? {
    val obj = parseSettingsJsonObject(eventJson) ?: return null
    return when (obj.stringField("type")) {
        "openThemeEditor" -> SettingsOverlaysEvent.OpenThemeEditor
        "closeThemeEditor" -> SettingsOverlaysEvent.CloseThemeEditor
        "openIconRestart" -> SettingsOverlaysEvent.OpenIconRestart
        "closeIconRestart" -> SettingsOverlaysEvent.CloseIconRestart
        "reset" -> SettingsOverlaysEvent.Reset
        "close" -> SettingsOverlaysEvent.Close
        else -> null
    }
}

/**
 * Decodes a saved snapshot. Blank input, `{}` and the default snapshot restore
 * defaults; wrong field types and non-object JSON return `null`. Unknown
 * fields are ignored; a conflicting snapshot is normalized (theme editor wins).
 */
internal fun decodeSettingsOverlaysState(savedJson: String): SettingsOverlaysStateDto? {
    if (savedJson.trim().isEmpty()) return SettingsOverlaysStateDto()
    val obj = parseSettingsJsonObject(savedJson) ?: return null
    val themeEditorOpen = obj.booleanFieldOrDefault("themeEditorOpen", false) ?: return null
    val iconRestartOpen = obj.booleanFieldOrDefault("iconRestartOpen", false) ?: return null
    return SettingsOverlaysStateDto(
        themeEditorOpen = themeEditorOpen,
        iconRestartOpen = iconRestartOpen,
    ).normalized()
}
