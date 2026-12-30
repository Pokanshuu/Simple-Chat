package com.simplechat.app.ui.chat

/**
 * One input-panel visibility intent, ported one-for-one from the former Rust
 * `chat_ui::input_panel_ui_state::InputPanelUiEvent`.
 */
internal sealed interface InputPanelUiStateEvent {
    data object ToggleLegend : InputPanelUiStateEvent
    data class SetLegendExpanded(val value: Boolean) : InputPanelUiStateEvent
    data class SetCompactionMenuOpen(val value: Boolean) : InputPanelUiStateEvent
    data object TogglePromptPreview : InputPanelUiStateEvent
    data class SetPromptPreviewExpanded(val value: Boolean) : InputPanelUiStateEvent
    data class SetExportMenuOpen(val value: Boolean) : InputPanelUiStateEvent
    data object Reset : InputPanelUiStateEvent
    data object Close : InputPanelUiStateEvent
}

/**
 * Pure Kotlin input-panel visibility state machine (formerly
 * `chat_ui::input_panel_ui_state`).
 *
 * Four independent flags: `legendExpanded` (context-usage legend row),
 * `compactionMenuOpen` (smart-compaction dropdown), `promptPreviewExpanded`
 * (composed system-prompt preview) and `exportMenuOpen` (conversation export
 * dropdown). Every flag combination is legal. Menu positioning, animations,
 * text/draft state, list data and rendering stay in Compose; each panel
 * composable owns its own controller.
 */

/** Pure transition: returns the state after [event] without mutating [this]. */
internal fun InputPanelUiStateDto.apply(event: InputPanelUiStateEvent): InputPanelUiStateDto {
    val next = when (event) {
        InputPanelUiStateEvent.ToggleLegend -> copy(legendExpanded = !legendExpanded)
        is InputPanelUiStateEvent.SetLegendExpanded -> copy(legendExpanded = event.value)
        is InputPanelUiStateEvent.SetCompactionMenuOpen -> copy(compactionMenuOpen = event.value)
        InputPanelUiStateEvent.TogglePromptPreview -> copy(promptPreviewExpanded = !promptPreviewExpanded)
        is InputPanelUiStateEvent.SetPromptPreviewExpanded -> copy(promptPreviewExpanded = event.value)
        is InputPanelUiStateEvent.SetExportMenuOpen -> copy(exportMenuOpen = event.value)
        InputPanelUiStateEvent.Reset, InputPanelUiStateEvent.Close -> return InputPanelUiStateDto()
    }
    return next
}

/**
 * Parses one event JSON. `set*` events require a boolean `value` (quoted
 * `"true"`, numbers, `null` and missing fields are rejected); the toggles and
 * `reset`/`close` are unit events and ignore unknown fields.
 */
internal fun parseInputPanelUiStateEvent(eventJson: String): InputPanelUiStateEvent? = try {
    val obj = parseComposerJsonObject(eventJson)
    when (val type = obj.composerString("type")) {
        "toggleLegend" -> InputPanelUiStateEvent.ToggleLegend
        "setLegendExpanded" -> InputPanelUiStateEvent.SetLegendExpanded(obj.composerBoolean("value"))
        "setCompactionMenuOpen" -> InputPanelUiStateEvent.SetCompactionMenuOpen(obj.composerBoolean("value"))
        "togglePromptPreview" -> InputPanelUiStateEvent.TogglePromptPreview
        "setPromptPreviewExpanded" -> InputPanelUiStateEvent.SetPromptPreviewExpanded(obj.composerBoolean("value"))
        "setExportMenuOpen" -> InputPanelUiStateEvent.SetExportMenuOpen(obj.composerBoolean("value"))
        "reset" -> InputPanelUiStateEvent.Reset
        "close" -> InputPanelUiStateEvent.Close
        else -> throw ComposerWireException("unknown input panel event type '$type'")
    }
} catch (_: Exception) {
    null
}

/**
 * Decodes a saved snapshot. Blank/null input restores defaults; malformed JSON,
 * non-object roots and wrong field types return `null`. Unknown fields are
 * ignored and missing fields default to `false`.
 */
internal fun decodeInputPanelUiState(savedJson: String?): InputPanelUiStateDto? {
    if (savedJson == null || savedJson.trim().isEmpty()) return InputPanelUiStateDto()
    return try {
        val obj = parseComposerJsonObject(savedJson)
        InputPanelUiStateDto(
            legendExpanded = obj.composerBooleanOrDefault("legendExpanded", false),
            compactionMenuOpen = obj.composerBooleanOrDefault("compactionMenuOpen", false),
            promptPreviewExpanded = obj.composerBooleanOrDefault("promptPreviewExpanded", false),
            exportMenuOpen = obj.composerBooleanOrDefault("exportMenuOpen", false),
        )
    } catch (_: Exception) {
        null
    }
}

/** All four flags are independent; every combination is legal. */
internal fun InputPanelUiStateDto.invariantsHold(): Boolean = true
