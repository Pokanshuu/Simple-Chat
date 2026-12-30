package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** Snapshot of the settings whole-page/dialog overlay targets. */
@Serializable
data class SettingsOverlaysStateDto(
    val themeEditorOpen: Boolean = false,
    val iconRestartOpen: Boolean = false,
)

internal val SettingsOverlaysJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for settings overlay targets.
 *
 * `SettingsScreen` keeps two `rememberSaveable` targets: the custom theme
 * editor page and the "icon changed, restart to apply" confirmation. The pure
 * state machine lives in `SettingsOverlaysStateMachine.kt`: the targets are
 * mutually exclusive (opening one closes the other) and restoring a
 * conflicting snapshot keeps the theme editor. Theme-editing state/UI, dialog
 * rendering and app-icon restart wiring remain in Compose. Use through
 * `rememberSaveable(saver = SettingsOverlaysController.saver)` so the targets
 * survive Activity recreation like the old booleans.
 *
 * The controller keeps no native handle; [close] is a pure Kotlin lifecycle
 * flag that clears the targets like the old handle release did.
 */
class SettingsOverlaysController(restoreJson: String? = null) : Closeable {
    /** Latest snapshot. */
    var state: SettingsOverlaysStateDto by mutableStateOf(
        if (restoreJson == null) {
            SettingsOverlaysStateDto()
        } else {
            decodeSettingsOverlaysState(restoreJson) ?: SettingsOverlaysStateDto()
        },
    )
        private set

    private var isClosed = false

    /** `true` once [close] has been called. */
    val closed: Boolean get() = isClosed

    val themeEditorOpen: Boolean get() = state.themeEditorOpen
    val iconRestartOpen: Boolean get() = state.iconRestartOpen

    /**
     * Applies one JSON event (`openThemeEditor` / `closeThemeEditor` /
     * `openIconRestart` / `closeIconRestart` / `reset` / `close`) and publishes
     * the result. Malformed events return `null` without changing [state].
     */
    fun dispatch(eventJson: String): SettingsOverlaysStateDto? {
        if (isClosed) return null
        val event = parseSettingsOverlaysEvent(eventJson) ?: return null
        return publish(event)
    }

    private fun publish(event: SettingsOverlaysEvent): SettingsOverlaysStateDto? {
        if (isClosed) return null
        val next = state.apply(event)
        state = next
        return next
    }

    /** Open the custom theme editor page (closes any restart confirmation). */
    fun openThemeEditor(): SettingsOverlaysStateDto? = publish(SettingsOverlaysEvent.OpenThemeEditor)

    fun closeThemeEditor(): SettingsOverlaysStateDto? = publish(SettingsOverlaysEvent.CloseThemeEditor)

    /** Open the icon-restart confirmation (closes the theme editor). */
    fun openIconRestart(): SettingsOverlaysStateDto? = publish(SettingsOverlaysEvent.OpenIconRestart)

    fun closeIconRestart(): SettingsOverlaysStateDto? = publish(SettingsOverlaysEvent.CloseIconRestart)

    /** Clear both overlay targets while keeping the controller usable. */
    fun reset(): SettingsOverlaysStateDto? = publish(SettingsOverlaysEvent.Reset)

    fun saveJson(): String = SettingsOverlaysJson.encodeToString(SettingsOverlaysStateDto.serializer(), state)

    /** Stops accepting events and clears both targets. Idempotent. */
    override fun close() {
        isClosed = true
        state = SettingsOverlaysStateDto()
    }

    companion object {
        fun restore(savedJson: String?): SettingsOverlaysController = SettingsOverlaysController(savedJson)

        val saver: Saver<SettingsOverlaysController, String> = Saver(
            save = { it.saveJson() },
            restore = { SettingsOverlaysController.restore(it) },
        )
    }
}
