package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/** Rust snapshot for `chat_ui::input_panel_ui_state`. */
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
 * Compose-facing wrapper around Rust input-panel expansion/menu visibility
 * (`chat_ui::input_panel_ui_state`, the 38th stateful UI registry).
 *
 * Rust owns the context legend expanded flag, smart-compaction dropdown,
 * prompt-preview expansion and conversation-export dropdown; menu layout,
 * animations, draft/text state, list data and rendering remain Compose.
 */
class InputPanelUiStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    private var handle: Long = 0L

    var state: InputPanelUiStateDto by mutableStateOf(InputPanelUiStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "InputPanelUiStateController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Panel expansion state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.inputPanelUiStateNew(restoreJson)
        check(created != 0L) {
            "NativeCore.inputPanelUiStateNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.inputPanelUiStateSnapshot(created)
                ?: error("NativeCore.inputPanelUiStateSnapshot returned null for a fresh handle")
            state = InputPanelUiStateJson.decodeFromString(InputPanelUiStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.inputPanelUiStateFree(created)
            throw failure
        }
        handle = created
    }

    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val legendExpanded: Boolean get() = state.legendExpanded
    val compactionMenuOpen: Boolean get() = state.compactionMenuOpen
    val promptPreviewExpanded: Boolean get() = state.promptPreviewExpanded
    val exportMenuOpen: Boolean get() = state.exportMenuOpen

    fun dispatch(eventJson: String): InputPanelUiStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.inputPanelUiStateDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = InputPanelUiStateJson.decodeFromString(InputPanelUiStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    private fun setBoolean(type: String, key: String, value: Boolean): InputPanelUiStateDto? = dispatch(
        buildJsonObject {
            put("type", type)
            put(key, value)
        }.toString(),
    )

    /** Context-usage legend row click: invert expanded. */
    fun toggleLegend(): InputPanelUiStateDto? = dispatch("""{"type":"toggleLegend"}""")

    fun setLegendExpanded(value: Boolean): InputPanelUiStateDto? =
        setBoolean("setLegendExpanded", "value", value)

    /** Smart-compaction detail dropdown open/dismiss/select-close. */
    fun setCompactionMenuOpen(value: Boolean): InputPanelUiStateDto? =
        setBoolean("setCompactionMenuOpen", "value", value)

    /** Prompt preview row click: invert expanded. */
    fun togglePromptPreview(): InputPanelUiStateDto? = dispatch("""{"type":"togglePromptPreview"}""")

    fun setPromptPreviewExpanded(value: Boolean): InputPanelUiStateDto? =
        setBoolean("setPromptPreviewExpanded", "value", value)

    /** Export dropdown open/dismiss/select-close. */
    fun setExportMenuOpen(value: Boolean): InputPanelUiStateDto? =
        setBoolean("setExportMenuOpen", "value", value)

    fun reset(): InputPanelUiStateDto? = dispatch("""{"type":"reset"}""")

    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.inputPanelUiStateSnapshot(current) else null
        snapshot ?: InputPanelUiStateJson.encodeToString(InputPanelUiStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = InputPanelUiStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.inputPanelUiStateFree(current)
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
