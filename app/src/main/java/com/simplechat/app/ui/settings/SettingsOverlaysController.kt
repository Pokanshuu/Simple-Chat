package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** Rust snapshot for `chat_ui::settings_overlays`: whole-page/dialog overlay targets. */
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
 * Compose-facing wrapper around Rust settings overlay targets
 * (`chat_ui::settings_overlays`, the 27th stateful UI registry).
 *
 * `SettingsScreen` previously kept two `rememberSaveable` booleans:
 * the custom theme editor page and the "icon changed, restart to apply"
 * confirmation. Rust owns both targets (mutually exclusive; restoring a
 * conflict keeps the theme editor); theme-editing state/UI, dialog rendering
 * and app-icon restart wiring remain in Compose. Use through
 * `rememberSaveable(saver = SettingsOverlaysController.saver)` so the targets
 * survive Activity recreation like the old booleans.
 */
class SettingsOverlaysController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    var state: SettingsOverlaysStateDto by mutableStateOf(SettingsOverlaysStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "SettingsOverlaysController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Settings overlay targets live in Rust and are not duplicated in Kotlin."
        }
        val created = NativeCore.settingsOverlaysNew(restoreJson)
        check(created != 0L) {
            "NativeCore.settingsOverlaysNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.settingsOverlaysSnapshot(created)
                ?: error("NativeCore.settingsOverlaysSnapshot returned null for a fresh handle")
            state = SettingsOverlaysJson.decodeFromString(SettingsOverlaysStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.settingsOverlaysFree(created)
            throw failure
        }
        handle = created
    }

    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val themeEditorOpen: Boolean get() = state.themeEditorOpen
    val iconRestartOpen: Boolean get() = state.iconRestartOpen

    fun dispatch(eventJson: String): SettingsOverlaysStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.settingsOverlaysDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = SettingsOverlaysJson.decodeFromString(SettingsOverlaysStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Open the custom theme editor page (closes any restart confirmation). */
    fun openThemeEditor(): SettingsOverlaysStateDto? = dispatch("""{"type":"openThemeEditor"}""")

    fun closeThemeEditor(): SettingsOverlaysStateDto? = dispatch("""{"type":"closeThemeEditor"}""")

    /** Open the icon-restart confirmation (closes the theme editor). */
    fun openIconRestart(): SettingsOverlaysStateDto? = dispatch("""{"type":"openIconRestart"}""")

    fun closeIconRestart(): SettingsOverlaysStateDto? = dispatch("""{"type":"closeIconRestart"}""")

    /** Clear both overlay targets while keeping the handle usable. */
    fun reset(): SettingsOverlaysStateDto? = dispatch("""{"type":"reset"}""")

    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.settingsOverlaysSnapshot(current) else null
        snapshot ?: SettingsOverlaysJson.encodeToString(SettingsOverlaysStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = SettingsOverlaysStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.settingsOverlaysFree(current)
        }
    }

    companion object {
        fun restore(savedJson: String?): SettingsOverlaysController = SettingsOverlaysController(savedJson)

        val saver: Saver<SettingsOverlaysController, String> = Saver(
            save = { it.saveJson() },
            restore = { SettingsOverlaysController.restore(it) },
        )
    }
}
