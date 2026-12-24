package com.simplechat.app.ui.settings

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

/** WebDAV account field whose text-input dialog is open. Wire matches Rust `SyncField`. */
enum class SyncField(val wire: String) {
    Server("server"),
    Username("username"),
    Password("password"),
    Root("root"),
    ;

    companion object {
        fun fromWire(value: String?): SyncField? = entries.firstOrNull { it.wire == value }
    }
}

/** Immutable Rust snapshot for `chat_ui::sync_settings`. */
@Serializable
data class SyncSettingsStateDto(
    val editing: String? = null,
    val confirmClear: Boolean = false,
)

internal val SyncSettingsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around Rust WebDAV sync-page sheet targets
 * (`chat_ui::sync_settings`, the 26th stateful UI registry).
 *
 * Rust owns which account-field editor dialog is open and whether the
 * "clear sync account" confirmation is showing; the two are mutually
 * exclusive. Field values, password storage, coordinator status, text input
 * and the actual store updates remain with Compose/`SyncCoordinator`.
 */
class SyncSettingsController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    var state: SyncSettingsStateDto by mutableStateOf(SyncSettingsStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "SyncSettingsController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Sync-page sheet state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.syncSettingsNew(restoreJson)
        check(created != 0L) {
            "NativeCore.syncSettingsNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.syncSettingsSnapshot(created)
                ?: error("NativeCore.syncSettingsSnapshot returned null for a fresh handle")
            state = SyncSettingsJson.decodeFromString(SyncSettingsStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.syncSettingsFree(created)
            throw failure
        }
        handle = created
    }

    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val editing: SyncField? get() = SyncField.fromWire(state.editing)
    val confirmClear: Boolean get() = state.confirmClear

    fun dispatch(eventJson: String): SyncSettingsStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.syncSettingsDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = SyncSettingsJson.decodeFromString(SyncSettingsStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Open the text-input dialog for [field]; closes any clear-confirmation. */
    fun editField(field: SyncField): SyncSettingsStateDto? = dispatch(
        buildJsonObject {
            put("type", "editField")
            put("field", field.wire)
        }.toString(),
    )

    /** Dismiss the field dialog (confirmation state untouched). */
    fun closeField(): SyncSettingsStateDto? = dispatch("""{"type":"closeField"}""")

    /** Open the clear-account confirmation; closes any field editor. */
    fun requestClear(): SyncSettingsStateDto? = dispatch("""{"type":"requestClear"}""")

    /** Dismiss the clear-account confirmation. */
    fun dismissClear(): SyncSettingsStateDto? = dispatch("""{"type":"dismissClear"}""")

    /** Clear both targets while keeping the handle usable. */
    fun reset(): SyncSettingsStateDto? = dispatch("""{"type":"reset"}""")

    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.syncSettingsSnapshot(current) else null
        snapshot ?: SyncSettingsJson.encodeToString(SyncSettingsStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = SyncSettingsStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.syncSettingsFree(current)
        }
    }

    companion object {
        fun restore(savedJson: String?): SyncSettingsController = SyncSettingsController(savedJson)

        val saver: Saver<SyncSettingsController, String> = Saver(
            save = { it.saveJson() },
            restore = { SyncSettingsController.restore(it) },
        )
    }
}
