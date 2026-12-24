package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Which settings dialog target Rust holds (`chat_ui::settings_dialogs`).
 * Profiles/presets are resolved by id from the stored lists; the staged
 * DeepSeek share `File` + parsed `Preview` (whose `ShareStream` owns an import
 * plan) remains a Compose asset, referenced here by its staged path.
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

/** JSON dialect for Rust `chat_ui::settings_dialogs` snapshots. */
internal val SettingsDialogsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around Rust settings-dialog selection
 * (`chat_ui::settings_dialogs`, the 24th independent UI registry).
 *
 * Rust stores only the open dialog kind and stable ids/simple fields.
 * `SettingsScreen` projects the snapshot to its sealed `SettingsDialog` UI
 * model: profile/preset ids resolve against `stored`/`presets`, and a
 * `deepSeekSharePreview` target is shown only while the staged share asset is
 * present. The actual dialogs, requests, file mutations and import work remain
 * at their call sites.
 */
class SettingsDialogsController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: SettingsDialogsStateDto by mutableStateOf(SettingsDialogsStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "SettingsDialogsController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Settings dialog selection lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.settingsDialogsNew(restoreJson)
        check(created != 0L) {
            "NativeCore.settingsDialogsNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.settingsDialogsSnapshot(created)
                ?: error("NativeCore.settingsDialogsSnapshot returned null for a fresh handle")
            state = SettingsDialogsJson.decodeFromString(SettingsDialogsStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.settingsDialogsFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** Current open dialog target, if any. */
    val dialog: SettingsDialogDto?
        get() = state.dialog

    fun dispatch(eventJson: String): SettingsDialogsStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.settingsDialogsDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = SettingsDialogsJson.decodeFromString(SettingsDialogsStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    private fun open(eventJson: String): SettingsDialogsStateDto? = dispatch(eventJson)

    private fun openSimple(kind: String): SettingsDialogsStateDto? = open(
        buildJsonObject {
            put("type", "open")
            put("dialog", buildJsonObject { put("kind", kind) })
        }.toString(),
    )

    private fun openWithField(kind: String, fieldName: String, value: String): SettingsDialogsStateDto? = open(
        buildJsonObject {
            put("type", "open")
            put("dialog", buildJsonObject { put("kind", kind); put(fieldName, value) })
        }.toString(),
    )

    fun showProvider(): SettingsDialogsStateDto? = openSimple("provider")
    fun showBaseUrl(): SettingsDialogsStateDto? = openSimple("baseUrl")
    fun showModel(): SettingsDialogsStateDto? = openSimple("model")
    fun showModelManual(): SettingsDialogsStateDto? = openSimple("modelManual")
    fun showModelCapabilities(): SettingsDialogsStateDto? = openSimple("modelCapabilities")
    fun showModelCapability(field: String): SettingsDialogsStateDto? = openWithField("modelCapability", "field", field)
    fun showApiKey(): SettingsDialogsStateDto? = openSimple("apiKey")
    fun showDeleteAll(): SettingsDialogsStateDto? = openSimple("deleteAll")
    fun showDeepSeekShareLink(): SettingsDialogsStateDto? = openSimple("deepSeekShareLink")
    fun showImportMode(): SettingsDialogsStateDto? = openSimple("importMode")
    fun showApiStyle(): SettingsDialogsStateDto? = openSimple("apiStyle")
    fun showLocation(): SettingsDialogsStateDto? = openSimple("location")

    /** Rename (profileId != null) / create / copy-current with optional profile id. */
    fun showApiProfileName(profileId: String? = null, copyCurrent: Boolean = false): SettingsDialogsStateDto? = open(
        buildJsonObject {
            put("type", "open")
            put("dialog", buildJsonObject {
                put("kind", "apiProfileName")
                put("profileId", profileId?.let(::JsonPrimitive) ?: JsonNull)
                put("copyCurrent", copyCurrent)
            })
        }.toString(),
    )

    fun showDeleteApiProfile(profileId: String): SettingsDialogsStateDto? = openWithField("deleteApiProfile", "profileId", profileId)

    /** Staged DeepSeek share file path; the parsed Preview asset stays in Compose. */
    fun showDeepSeekSharePreview(filePath: String): SettingsDialogsStateDto? = openWithField("deepSeekSharePreview", "filePath", filePath)

    /** Edit [presetId], or create a new preset when null. */
    fun showPresetEditor(presetId: String? = null): SettingsDialogsStateDto? = open(
        buildJsonObject {
            put("type", "open")
            put("dialog", buildJsonObject {
                put("kind", "presetEditor")
                put("presetId", presetId?.let(::JsonPrimitive) ?: JsonNull)
            })
        }.toString(),
    )

    fun showDeletePreset(presetId: String): SettingsDialogsStateDto? = openWithField("deletePreset", "presetId", presetId)

    /** Close any open dialog. */
    fun dismiss(): SettingsDialogsStateDto? = dispatch("""{"type":"dismiss"}""")

    /** Clear the open target while keeping the handle usable (alias of dismiss). */
    fun reset(): SettingsDialogsStateDto? = dispatch("""{"type":"reset"}""")

    /** Authoritative Rust snapshot for [saver]; falls back to last state after close. */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.settingsDialogsSnapshot(current) else null
        snapshot ?: SettingsDialogsJson.encodeToString(SettingsDialogsStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = SettingsDialogsStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.settingsDialogsFree(current)
        }
    }

    companion object {
        fun restore(savedJson: String?): SettingsDialogsController = SettingsDialogsController(savedJson)

        val saver: Saver<SettingsDialogsController, String> = Saver(
            save = { it.saveJson() },
            restore = { SettingsDialogsController.restore(it) },
        )
    }
}
