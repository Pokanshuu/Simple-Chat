package com.simplechat.app.ui.favorites

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Immutable favorites folder-sheet local state. Default wire:
 * `{"checked":[],"creating":false,"renameTargetId":null,"deleteTargetId":null,"nameError":false,"closing":false}`.
 */
@Serializable
data class FavoriteFoldersSheetStateDto(
    val checked: List<String> = emptyList(),
    val creating: Boolean = false,
    val renameTargetId: String? = null,
    val deleteTargetId: String? = null,
    val nameError: Boolean = false,
    val closing: Boolean = false,
)

/** JSON dialect for saved snapshots (explicit nulls/defaults + forward-compatible reads). */
internal val FavoriteFoldersSheetJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the folder-sheet local UI state (formerly Rust
 * `chat_ui::favorite_folders_sheet`, registry 21).
 *
 * `FavoriteFoldersSheet` used to keep six Compose fields: provisional `checked`
 * folder selection, inline `creating` dialog, `renameTarget` / `deleteTarget`
 * folder ids, `nameError` flag and the `closing` latch that makes `closeThen`
 * run once. That state now lives in pure Kotlin ([FavoriteFoldersSheetMachine]);
 * this controller is a thin Compose adapter with no native handle and no
 * native library dependency.
 *
 * Compose still resolves folder ids against the live `folders` list, owns the
 * Dialog window, runs `onCreate`/`onRename`/`onDelete`/`onApply`/`onDismiss`,
 * and passes the provisional `checked` list to apply. `seeded(selected)`
 * initializes the provisional selection (normalized: blanks dropped and
 * duplicates removed in first-seen order).
 */
class FavoriteFoldersSheetController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** True once [close] ran; never reset. */
    private var closedFlag: Boolean = false

    /** Latest immutable snapshot. */
    var state: FavoriteFoldersSheetStateDto by mutableStateOf(FavoriteFoldersSheetMachine.restore(restoreJson))
        private set

    /** `true` once [close] has been called. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    /** Provisional selection for the apply button (application order preserved). */
    val checked: List<String> get() = state.checked
    val creating: Boolean get() = state.creating
    val renameTargetId: String? get() = state.renameTargetId
    val deleteTargetId: String? get() = state.deleteTargetId
    val nameError: Boolean get() = state.nameError

    /** Exit latch; set once by [beginClosing] and used by Compose `closeThen`. */
    val closing: Boolean get() = state.closing

    /**
     * Applies one JSON event; returns `null` when closed or rejected (state
     * unchanged). A well-formed event with a blank id is a no-op returning the
     * unchanged snapshot.
     */
    fun dispatch(eventJson: String): FavoriteFoldersSheetStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val event = FavoriteFoldersSheetMachine.parseEvent(eventJson) ?: return null
        val next = FavoriteFoldersSheetMachine.apply(state, event)
        state = next
        next
    }

    /** Snapshot for [saver]; encodes the current state (defaults after close). */
    fun saveJson(): String = synchronized(lock) {
        FavoriteFoldersSheetJson.encodeToString(FavoriteFoldersSheetStateDto.serializer(), state)
    }

    /** Releases the controller and resets [state] to defaults; idempotent. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = FavoriteFoldersSheetStateDto()
        }
    }

    private fun applySafely(event: FavoriteFoldersSheetEvent): FavoriteFoldersSheetStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = FavoriteFoldersSheetMachine.apply(state, event)
        state = next
        next
    }

    /** Replace provisional selection; blanks are dropped and duplicates removed in order. */
    fun setChecked(ids: List<String>): FavoriteFoldersSheetStateDto? =
        applySafely(FavoriteFoldersSheetEvent.SetChecked(ids))

    /** Toggle one folder id (ignored when blank or closing). */
    fun toggle(id: String): FavoriteFoldersSheetStateDto? =
        applySafely(FavoriteFoldersSheetEvent.Toggle(id))

    fun openCreate(): FavoriteFoldersSheetStateDto? = applySafely(FavoriteFoldersSheetEvent.OpenCreate)

    fun closeCreate(): FavoriteFoldersSheetStateDto? = applySafely(FavoriteFoldersSheetEvent.CloseCreate)

    fun openRename(folderId: String): FavoriteFoldersSheetStateDto? =
        applySafely(FavoriteFoldersSheetEvent.OpenRename(folderId))

    fun closeRename(): FavoriteFoldersSheetStateDto? = applySafely(FavoriteFoldersSheetEvent.CloseRename)

    fun openDelete(folderId: String): FavoriteFoldersSheetStateDto? =
        applySafely(FavoriteFoldersSheetEvent.OpenDelete(folderId))

    fun closeDelete(): FavoriteFoldersSheetStateDto? = applySafely(FavoriteFoldersSheetEvent.CloseDelete)

    /** Record the latest create/rename result (shows the inline error text). */
    fun setNameError(value: Boolean): FavoriteFoldersSheetStateDto? =
        applySafely(FavoriteFoldersSheetEvent.SetNameError(value))

    /** Latch exit; further opens/toggles are ignored. */
    fun beginClosing(): FavoriteFoldersSheetStateDto? =
        applySafely(FavoriteFoldersSheetEvent.BeginClosing)

    /** Forget all sheet-local state while keeping the controller usable. */
    fun reset(): FavoriteFoldersSheetStateDto? = applySafely(FavoriteFoldersSheetEvent.Reset)

    companion object {
        fun restore(savedJson: String?): FavoriteFoldersSheetController = FavoriteFoldersSheetController(savedJson)

        /** New controller seeded with the caller's currently selected folder ids. */
        fun seeded(selected: List<String>): FavoriteFoldersSheetController {
            val normalized = FavoriteFoldersSheetMachine.normalized(
                FavoriteFoldersSheetStateDto(checked = selected),
            )
            return FavoriteFoldersSheetController(
                FavoriteFoldersSheetJson.encodeToString(FavoriteFoldersSheetStateDto.serializer(), normalized),
            )
        }

        val saver: Saver<FavoriteFoldersSheetController, String> = Saver(
            save = { it.saveJson() },
            restore = { FavoriteFoldersSheetController.restore(it) },
        )
    }
}
