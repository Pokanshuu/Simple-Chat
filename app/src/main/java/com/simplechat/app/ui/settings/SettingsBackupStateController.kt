package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** Snapshot of settings backup/import/export feedback. */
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
 * Compose-facing holder for settings backup/import/export feedback (formerly
 * Rust `chat_ui::settings_backup_state`).
 *
 * The state machine lives in Kotlin ([SettingsBackupStateMachine.kt]): the
 * controller owns the result/error message, the "streaming picked backup file"
 * reading flag and the "copying prepared archive to destination" saving flag.
 * SAF launchers, temp file assets (`pendingImport/pendingShare/pendingArchive`),
 * progress `StateFlow`s, repository I/O and all UI/labels stay with Compose.
 *
 * The controller keeps no native handle; [close] is a pure Kotlin lifecycle
 * flag that clears the feedback state like the old handle release did.
 */
class SettingsBackupStateController(restoreJson: String? = null) : Closeable {
    /** Latest snapshot. Corrupt/incompatible restore JSON falls back to defaults. */
    var state: SettingsBackupStateDto by mutableStateOf(
        if (restoreJson == null) {
            SettingsBackupStateDto()
        } else {
            decodeSettingsBackupState(restoreJson) ?: SettingsBackupStateDto()
        },
    )
        private set

    private var isClosed = false

    val closed: Boolean get() = isClosed

    val message: String? get() = state.message
    val importReading: Boolean get() = state.importReading
    val archiveSaving: Boolean get() = state.archiveSaving

    /**
     * Applies one JSON event (`beginImport` / `finishImport` /
     * `beginExportPrepare` / `startArchiveSave` / `finishArchiveSave` /
     * `setMessage` / `clearMessage` / `reset` / `close`) and publishes the
     * result. Malformed events return `null` without changing [state].
     */
    fun dispatch(eventJson: String): SettingsBackupStateDto? {
        if (isClosed) return null
        val event = parseSettingsBackupEvent(eventJson) ?: return null
        return publish(event)
    }

    private fun publish(event: SettingsBackupEvent): SettingsBackupStateDto? {
        if (isClosed) return null
        val next = state.apply(event)
        state = next
        return next
    }

    /** Start streaming a picked backup file: reading=true, message cleared. */
    fun beginImport(): SettingsBackupStateDto? = publish(SettingsBackupEvent.BeginImport)

    /**
     * Finish streaming/import setup: reading=false; a non-blank [error] sets
     * the message atomically, while null/blank keeps the current message.
     */
    fun finishImport(error: String? = null): SettingsBackupStateDto? =
        publish(SettingsBackupEvent.FinishImport(error))

    /** Export preparation prologue: archiveSaving=false, message cleared. */
    fun beginExportPrepare(): SettingsBackupStateDto? = publish(SettingsBackupEvent.BeginExportPrepare)

    /** Copy coroutine starts writing the prepared archive. */
    fun startArchiveSave(): SettingsBackupStateDto? = publish(SettingsBackupEvent.StartArchiveSave)

    /** Copy coroutine finished (success/error/cancel); keeps the message. */
    fun finishArchiveSave(): SettingsBackupStateDto? = publish(SettingsBackupEvent.FinishArchiveSave)

    /** Set a result/error message (blank clears it). */
    fun setMessage(message: String): SettingsBackupStateDto? = publish(SettingsBackupEvent.SetMessage(message))

    /** Clear the result/error message. */
    fun clearMessage(): SettingsBackupStateDto? = publish(SettingsBackupEvent.ClearMessage)

    /** Clear all backup feedback while keeping the controller usable. */
    fun reset(): SettingsBackupStateDto? = publish(SettingsBackupEvent.Reset)

    fun saveJson(): String = SettingsBackupStateJson.encodeToString(SettingsBackupStateDto.serializer(), state)

    /** Stops accepting events and clears the feedback state. Idempotent. */
    override fun close() {
        isClosed = true
        state = SettingsBackupStateDto()
    }

    companion object {
        fun restore(savedJson: String?): SettingsBackupStateController = SettingsBackupStateController(savedJson)

        val saver: Saver<SettingsBackupStateController, String> = Saver(
            save = { it.saveJson() },
            restore = { SettingsBackupStateController.restore(it) },
        )
    }
}
