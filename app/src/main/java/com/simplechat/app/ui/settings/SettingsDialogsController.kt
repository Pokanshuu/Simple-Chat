package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Which settings dialog target is open, derived from the pure Kotlin state
 * machine in `SettingsDialogsStateMachine.kt` (formerly Rust
 * `chat_ui::settings_dialogs`). Profiles/presets are resolved by id from the
 * stored lists; the staged DeepSeek share `File` + parsed `Preview` (whose
 * `ShareStream` owns an import plan) remains a Compose asset, referenced here
 * by its staged path.
 */
@Serializable
data class SettingsDialogDto(
    val kind: String = "",
    val profileId: String? = null,
    val presetId: String? = null,
    val copyCurrent: Boolean = false,
    val field: String? = null,
    val filePath: String? = null,
)

@Serializable
data class SettingsDialogsStateDto(
    val dialog: SettingsDialogDto? = null,
)

/** JSON dialect for reading historical `chat_ui::settings_dialogs` snapshots. */
internal val SettingsDialogsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for settings-dialog selection.
 *
 * The state machine lives in Kotlin (`SettingsDialogsStateMachine.kt`): the
 * snapshot stores only the open dialog kind and stable ids/simple fields.
 * `SettingsScreen` projects the snapshot to its sealed `SettingsDialog` UI
 * model through `SettingsDialogDelegate`: profile/preset ids resolve against
 * `stored`/`presets`, and a `deepSeekSharePreview` target is shown only while
 * the staged share asset is present. When a referenced profile/preset
 * disappears the projection hides the dialog without mutating this state.
 * Only one dialog target can be open at a time (mutually exclusive by
 * construction); opening another replaces the previous target.
 *
 * The actual dialogs, requests, file mutations and import work remain at their
 * call sites. The controller keeps no native handle; [close] is a pure Kotlin
 * lifecycle flag that clears the selection like the old handle release did.
 */
class SettingsDialogsController(restoreJson: String? = null) : Closeable {
    /** Latest snapshot. */
    var state: SettingsDialogsStateDto by mutableStateOf(
        if (restoreJson == null) {
            SettingsDialogsStateDto()
        } else {
            decodeSettingsDialogsState(restoreJson) ?: SettingsDialogsStateDto()
        },
    )
        private set

    private var isClosed = false

    /** `true` once [close] has been called. */
    val closed: Boolean get() = isClosed

    /** Current open dialog target, if any. */
    val dialog: SettingsDialogDto?
        get() = state.dialog

    /**
     * Applies one JSON event (`{"type":"open","dialog":{...}}` / `dismiss` /
     * `reset` / `close`) and publishes the resulting snapshot. Malformed events
     * and unknown kinds return `null` without changing [state].
     */
    fun dispatch(eventJson: String): SettingsDialogsStateDto? {
        if (isClosed) return null
        val event = parseSettingsDialogsEvent(eventJson) ?: return null
        return publish(event)
    }

    private fun publish(event: SettingsDialogsEvent): SettingsDialogsStateDto? {
        if (isClosed) return null
        val next = state.apply(event)
        state = next
        return next
    }

    private fun open(dialog: SettingsDialogDto): SettingsDialogsStateDto? =
        publish(SettingsDialogsEvent.Open(dialog))

    fun showProvider(): SettingsDialogsStateDto? = open(SettingsDialogDto(kind = "provider"))
    fun showBaseUrl(): SettingsDialogsStateDto? = open(SettingsDialogDto(kind = "baseUrl"))
    fun showModel(): SettingsDialogsStateDto? = open(SettingsDialogDto(kind = "model"))
    fun showModelManual(): SettingsDialogsStateDto? = open(SettingsDialogDto(kind = "modelManual"))
    fun showModelCapabilities(): SettingsDialogsStateDto? = open(SettingsDialogDto(kind = "modelCapabilities"))
    fun showModelCapability(field: String): SettingsDialogsStateDto? =
        open(SettingsDialogDto(kind = "modelCapability", field = field))
    fun showApiKey(): SettingsDialogsStateDto? = open(SettingsDialogDto(kind = "apiKey"))
    fun showDeleteAll(): SettingsDialogsStateDto? = open(SettingsDialogDto(kind = "deleteAll"))
    fun showDeepSeekShareLink(): SettingsDialogsStateDto? = open(SettingsDialogDto(kind = "deepSeekShareLink"))
    fun showImportMode(): SettingsDialogsStateDto? = open(SettingsDialogDto(kind = "importMode"))
    fun showApiStyle(): SettingsDialogsStateDto? = open(SettingsDialogDto(kind = "apiStyle"))
    fun showLocation(): SettingsDialogsStateDto? = open(SettingsDialogDto(kind = "location"))

    /** Rename (profileId != null) / create / copy-current with optional profile id. */
    fun showApiProfileName(profileId: String? = null, copyCurrent: Boolean = false): SettingsDialogsStateDto? =
        open(SettingsDialogDto(kind = "apiProfileName", profileId = profileId, copyCurrent = copyCurrent))

    fun showDeleteApiProfile(profileId: String): SettingsDialogsStateDto? =
        open(SettingsDialogDto(kind = "deleteApiProfile", profileId = profileId))

    /** Staged DeepSeek share file path; the parsed Preview asset stays in Compose. */
    fun showDeepSeekSharePreview(filePath: String): SettingsDialogsStateDto? =
        open(SettingsDialogDto(kind = "deepSeekSharePreview", filePath = filePath))

    /** Edit [presetId], or create a new preset when null. */
    fun showPresetEditor(presetId: String? = null): SettingsDialogsStateDto? =
        open(SettingsDialogDto(kind = "presetEditor", presetId = presetId))

    fun showDeletePreset(presetId: String): SettingsDialogsStateDto? =
        open(SettingsDialogDto(kind = "deletePreset", presetId = presetId))

    /** Close any open dialog. */
    fun dismiss(): SettingsDialogsStateDto? = publish(SettingsDialogsEvent.Dismiss)

    /** Clear the open target while keeping the controller usable (alias of dismiss). */
    fun reset(): SettingsDialogsStateDto? = publish(SettingsDialogsEvent.Reset)

    /**
     * Snapshot to persist: canonical Rust-compatible JSON (only the fields of
     * the open variant; `{"dialog":null}` when empty). After [close] the state
     * is the default snapshot.
     */
    fun saveJson(): String = encodeSettingsDialogsState(state)

    /** Stops accepting events and clears the open target. Idempotent. */
    override fun close() {
        isClosed = true
        state = SettingsDialogsStateDto()
    }

    companion object {
        fun restore(savedJson: String?): SettingsDialogsController = SettingsDialogsController(savedJson)

        val saver: Saver<SettingsDialogsController, String> = Saver(
            save = { it.saveJson() },
            restore = { SettingsDialogsController.restore(it) },
        )
    }
}
