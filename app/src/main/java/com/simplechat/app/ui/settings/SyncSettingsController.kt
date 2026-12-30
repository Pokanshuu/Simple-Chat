package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** WebDAV account field whose text-input dialog is open. Wire id mirrors the old Rust `SyncField`. */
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

/** Snapshot of the WebDAV sync settings sheet targets. */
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
 * Compose-facing holder for WebDAV sync-page sheet targets (formerly Rust
 * `chat_ui::sync_settings`).
 *
 * The state machine lives in Kotlin ([SyncSettingsStateMachine.kt]): the
 * controller owns which account-field editor dialog is open (`editing`) and
 * whether the "clear sync account" confirmation is showing (`confirmClear`);
 * the two are mutually exclusive. Field values, password handling, coordinator
 * status, text input and store writes remain with Compose / `SyncCoordinator`.
 *
 * The controller keeps no native handle; [close] is a pure Kotlin lifecycle
 * flag that clears the targets like the old handle release did.
 */
class SyncSettingsController(restoreJson: String? = null) : Closeable {
    /** Latest snapshot. Corrupt/incompatible restore JSON falls back to defaults. */
    var state: SyncSettingsStateDto by mutableStateOf(
        if (restoreJson == null) {
            SyncSettingsStateDto()
        } else {
            decodeSyncSettingsState(restoreJson) ?: SyncSettingsStateDto()
        },
    )
        private set

    private var isClosed = false

    val closed: Boolean get() = isClosed

    val editing: SyncField? get() = SyncField.fromWire(state.editing)
    val confirmClear: Boolean get() = state.confirmClear

    /**
     * Applies one JSON event (`editField` / `closeField` / `requestClear` /
     * `dismissClear` / `reset` / `close`) and publishes the result. Malformed
     * events return `null` without changing [state].
     */
    fun dispatch(eventJson: String): SyncSettingsStateDto? {
        if (isClosed) return null
        val event = parseSyncSettingsEvent(eventJson) ?: return null
        return publish(event)
    }

    private fun publish(event: SyncSettingsEvent): SyncSettingsStateDto? {
        if (isClosed) return null
        val next = state.apply(event)
        state = next
        return next
    }

    /** Open the text-input dialog for [field]; closes any clear-confirmation. */
    fun editField(field: SyncField): SyncSettingsStateDto? = publish(SyncSettingsEvent.EditField(field))

    /** Dismiss the field dialog (confirmation state untouched). */
    fun closeField(): SyncSettingsStateDto? = publish(SyncSettingsEvent.CloseField)

    /** Open the clear-account confirmation; closes any field editor. */
    fun requestClear(): SyncSettingsStateDto? = publish(SyncSettingsEvent.RequestClear)

    /** Dismiss the clear-account confirmation. */
    fun dismissClear(): SyncSettingsStateDto? = publish(SyncSettingsEvent.DismissClear)

    /** Clear both targets while keeping the controller usable. */
    fun reset(): SyncSettingsStateDto? = publish(SyncSettingsEvent.Reset)

    fun saveJson(): String = SyncSettingsJson.encodeToString(SyncSettingsStateDto.serializer(), state)

    /** Stops accepting events and clears both targets. Idempotent. */
    override fun close() {
        isClosed = true
        state = SyncSettingsStateDto()
    }

    companion object {
        fun restore(savedJson: String?): SyncSettingsController = SyncSettingsController(savedJson)

        val saver: Saver<SyncSettingsController, String> = Saver(
            save = { it.saveJson() },
            restore = { SyncSettingsController.restore(it) },
        )
    }
}
