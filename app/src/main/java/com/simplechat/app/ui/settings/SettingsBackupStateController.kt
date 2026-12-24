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

/** Rust snapshot for `chat_ui::settings_backup_state`. */
@Serializable
data class SettingsBackupStateDto(
    val message: String? = null,
    val importReading: Boolean = false,
    val archiveSaving: Boolean = false,
)

internal val SettingsBackupStateJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around Rust settings backup/import/export feedback
 * (`chat_ui::settings_backup_state`, the 31st stateful registry).
 *
 * Rust owns the result/error message, the "streaming picked backup file"
 * reading flag and the "copying prepared archive to destination" saving flag.
 * SAF launchers, temp file assets (`pendingImport/pendingShare/pendingArchive`),
 * progress `StateFlow`s, repository I/O and all UI/labels stay with Compose.
 */
class SettingsBackupStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    private var handle: Long = 0L

    var state: SettingsBackupStateDto by mutableStateOf(SettingsBackupStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "SettingsBackupStateController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Backup feedback state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.settingsBackupStateNew(restoreJson)
        check(created != 0L) {
            "NativeCore.settingsBackupStateNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.settingsBackupStateSnapshot(created)
                ?: error("NativeCore.settingsBackupStateSnapshot returned null for a fresh handle")
            state = SettingsBackupStateJson.decodeFromString(SettingsBackupStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.settingsBackupStateFree(created)
            throw failure
        }
        handle = created
    }

    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val message: String? get() = state.message
    val importReading: Boolean get() = state.importReading
    val archiveSaving: Boolean get() = state.archiveSaving

    fun dispatch(eventJson: String): SettingsBackupStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.settingsBackupStateDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = SettingsBackupStateJson.decodeFromString(SettingsBackupStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Start streaming a picked backup file: reading=true, message cleared. */
    fun beginImport(): SettingsBackupStateDto? = dispatch("""{"type":"beginImport"}""")

    /**
     * Finish streaming/import setup: reading=false; a non-blank [error] sets
     * the message atomically, while null/blank keeps the current message.
     */
    fun finishImport(error: String? = null): SettingsBackupStateDto? = dispatch(
        buildJsonObject {
            put("type", "finishImport")
            put("error", error?.let(::JsonPrimitive) ?: JsonNull)
        }.toString(),
    )

    /** Export preparation prologue: archiveSaving=false, message cleared. */
    fun beginExportPrepare(): SettingsBackupStateDto? = dispatch("""{"type":"beginExportPrepare"}""")

    /** Copy coroutine starts writing the prepared archive. */
    fun startArchiveSave(): SettingsBackupStateDto? = dispatch("""{"type":"startArchiveSave"}""")

    /** Copy coroutine finished (success/error/cancel); keeps the message. */
    fun finishArchiveSave(): SettingsBackupStateDto? = dispatch("""{"type":"finishArchiveSave"}""")

    /** Set a result/error message (blank clears it). */
    fun setMessage(message: String): SettingsBackupStateDto? = dispatch(
        buildJsonObject {
            put("type", "setMessage")
            put("message", message)
        }.toString(),
    )

    /** Clear the result/error message. */
    fun clearMessage(): SettingsBackupStateDto? = dispatch("""{"type":"clearMessage"}""")

    /** Clear all backup feedback while keeping the handle usable. */
    fun reset(): SettingsBackupStateDto? = dispatch("""{"type":"reset"}""")

    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.settingsBackupStateSnapshot(current) else null
        snapshot ?: SettingsBackupStateJson.encodeToString(SettingsBackupStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = SettingsBackupStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.settingsBackupStateFree(current)
        }
    }

    companion object {
        fun restore(savedJson: String?): SettingsBackupStateController = SettingsBackupStateController(savedJson)

        val saver: Saver<SettingsBackupStateController, String> = Saver(
            save = { it.saveJson() },
            restore = { SettingsBackupStateController.restore(it) },
        )
    }
}
