package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** Snapshot of the four input-panel visibility flags (formerly Rust `chat_ui::input_panel_ui_state`). */
@Serializable
data class InputPanelUiStateDto(
    val legendExpanded: Boolean = false,
    val compactionMenuOpen: Boolean = false,
    val promptPreviewExpanded: Boolean = false,
    val exportMenuOpen: Boolean = false,
)

internal val InputPanelUiStateJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for input-panel expansion/menu visibility (formerly
 * Rust `chat_ui::input_panel_ui_state`, the 38th stateful UI registry).
 *
 * The pure-Kotlin [InputPanelUiStateController] owns the context legend
 * expanded flag, smart-compaction dropdown, prompt-preview expansion and
 * conversation-export dropdown; menu layout, animations, draft/text state,
 * list data and rendering remain Compose. Each panel composable owns its own
 * controller instance; the four flags are independent.
 */
class InputPanelUiStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    private var closedFlag = false

    var state: InputPanelUiStateDto by mutableStateOf(
        decodeInputPanelUiState(restoreJson) ?: InputPanelUiStateDto(),
    )
        private set

    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    val legendExpanded: Boolean get() = state.legendExpanded
    val compactionMenuOpen: Boolean get() = state.compactionMenuOpen
    val promptPreviewExpanded: Boolean get() = state.promptPreviewExpanded
    val exportMenuOpen: Boolean get() = state.exportMenuOpen

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): InputPanelUiStateDto? {
        val event = parseInputPanelUiStateEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: InputPanelUiStateEvent): InputPanelUiStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = state.apply(event)
        state = next
        next
    }

    /** Context-usage legend row click: invert expanded. */
    fun toggleLegend(): InputPanelUiStateDto? = applySafely(InputPanelUiStateEvent.ToggleLegend)

    fun setLegendExpanded(value: Boolean): InputPanelUiStateDto? =
        applySafely(InputPanelUiStateEvent.SetLegendExpanded(value))

    /** Smart-compaction detail dropdown open/dismiss/select-close. */
    fun setCompactionMenuOpen(value: Boolean): InputPanelUiStateDto? =
        applySafely(InputPanelUiStateEvent.SetCompactionMenuOpen(value))

    /** Prompt preview row click: invert expanded. */
    fun togglePromptPreview(): InputPanelUiStateDto? =
        applySafely(InputPanelUiStateEvent.TogglePromptPreview)

    fun setPromptPreviewExpanded(value: Boolean): InputPanelUiStateDto? =
        applySafely(InputPanelUiStateEvent.SetPromptPreviewExpanded(value))

    /** Export dropdown open/dismiss/select-close. */
    fun setExportMenuOpen(value: Boolean): InputPanelUiStateDto? =
        applySafely(InputPanelUiStateEvent.SetExportMenuOpen(value))

    fun reset(): InputPanelUiStateDto? = applySafely(InputPanelUiStateEvent.Reset)

    fun saveJson(): String = synchronized(lock) {
        InputPanelUiStateJson.encodeToString(InputPanelUiStateDto.serializer(), state)
    }

    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = InputPanelUiStateDto()
        }
    }

    companion object {
        fun restore(savedJson: String?): InputPanelUiStateController = InputPanelUiStateController(savedJson)

        val saver: Saver<InputPanelUiStateController, String> = Saver(
            save = { it.saveJson() },
            restore = { InputPanelUiStateController.restore(it) },
        )
    }
}
