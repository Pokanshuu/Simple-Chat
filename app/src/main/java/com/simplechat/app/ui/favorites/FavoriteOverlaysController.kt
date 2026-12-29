package com.simplechat.app.ui.favorites

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Wire DTO for the folder-management sheet target:
 * `{"kind":"manage","favoriteId":null}`, `{"kind":"batch","favoriteId":null}`
 * or `{"kind":"single","favoriteId":"f1"}`.
 */
@Serializable
data class FavoriteSheetDto(
    val kind: String = "",
    val favoriteId: String? = null,
)

/**
 * Immutable favorites dialog/sheet state. All fields are always present on the
 * wire; default:
 * `{"sheet":null,"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":null,"batchDeleteOpen":false}`.
 */
@Serializable
data class FavoriteOverlaysStateDto(
    val sheet: FavoriteSheetDto? = null,
    val filterMenuOpen: Boolean = false,
    val creatingFolder: Boolean = false,
    val noteTargetId: String? = null,
    val deleteTargetId: String? = null,
    val viewerFavoriteId: String? = null,
    val batchDeleteOpen: Boolean = false,
)

/** JSON dialect for saved snapshots (explicit nulls/defaults + forward-compatible reads). */
internal val FavoriteOverlaysJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the favorites-page modal/sheet target state
 * (formerly Rust `chat_ui::favorites_overlays`, the 20th UI state registry).
 *
 * `FavoritesScreen` used to keep seven Compose fields for the folder sheet,
 * filter menu, new-folder/note/delete/batch-delete confirmations and image
 * viewer. That state now lives in pure Kotlin ([FavoriteOverlaysMachine]);
 * this controller is a thin Compose adapter with no native handle and no
 * native library dependency. Compose still resolves favorite entities against
 * the live list, decodes the viewer's image attachments, renders the dialogs
 * and performs every VM side effect. Blank favorite ids are ignored.
 */
class FavoriteOverlaysController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** True once [close] ran; never reset. */
    private var closedFlag: Boolean = false

    /** Latest immutable snapshot. */
    var state: FavoriteOverlaysStateDto by mutableStateOf(FavoriteOverlaysMachine.restore(restoreJson))
        private set

    /** `true` once [close] has been called. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    val sheet: FavoriteSheetDto? get() = state.sheet
    val filterMenuOpen: Boolean get() = state.filterMenuOpen
    val creatingFolder: Boolean get() = state.creatingFolder
    val noteTargetId: String? get() = state.noteTargetId
    val deleteTargetId: String? get() = state.deleteTargetId
    val viewerFavoriteId: String? get() = state.viewerFavoriteId
    val batchDeleteOpen: Boolean get() = state.batchDeleteOpen

    /**
     * Applies one JSON event; returns `null` when closed or rejected (state
     * unchanged). A well-formed event whose id is blank is a no-op returning the
     * unchanged snapshot.
     */
    fun dispatch(eventJson: String): FavoriteOverlaysStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val event = FavoriteOverlaysMachine.parseEvent(eventJson) ?: return null
        val next = FavoriteOverlaysMachine.apply(state, event)
        state = next
        next
    }

    /** Snapshot for [saver]; encodes the current state (defaults after close). */
    fun saveJson(): String = synchronized(lock) {
        FavoriteOverlaysJson.encodeToString(FavoriteOverlaysStateDto.serializer(), state)
    }

    /** Releases the controller and resets [state] to defaults; idempotent. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = FavoriteOverlaysStateDto()
        }
    }

    /** Top-bar folder management (rename / delete / create). */
    fun openSheetManage(): FavoriteOverlaysStateDto? =
        applySafely(FavoriteOverlayEvent.OpenSheet(FavoriteSheetKinds.MANAGE, null))

    /** Batch add current selection to folders (only adds). */
    fun openSheetBatch(): FavoriteOverlaysStateDto? =
        applySafely(FavoriteOverlayEvent.OpenSheet(FavoriteSheetKinds.BATCH, null))

    /** Choose folders for one favorite; blank ids are ignored. */
    fun openSheetSingle(favoriteId: String): FavoriteOverlaysStateDto? =
        applySafely(FavoriteOverlayEvent.OpenSheet(FavoriteSheetKinds.SINGLE, favoriteId))

    fun closeSheet(): FavoriteOverlaysStateDto? = applySafely(FavoriteOverlayEvent.CloseSheet)

    fun openFilterMenu(): FavoriteOverlaysStateDto? = applySafely(FavoriteOverlayEvent.OpenFilterMenu)

    fun closeFilterMenu(): FavoriteOverlaysStateDto? = applySafely(FavoriteOverlayEvent.CloseFilterMenu)

    fun openCreateFolder(): FavoriteOverlaysStateDto? = applySafely(FavoriteOverlayEvent.OpenCreateFolder)

    fun closeCreateFolder(): FavoriteOverlaysStateDto? = applySafely(FavoriteOverlayEvent.CloseCreateFolder)

    fun openNote(favoriteId: String): FavoriteOverlaysStateDto? =
        applySafely(FavoriteOverlayEvent.OpenNote(favoriteId))

    fun closeNote(): FavoriteOverlaysStateDto? = applySafely(FavoriteOverlayEvent.CloseNote)

    fun openDelete(favoriteId: String): FavoriteOverlaysStateDto? =
        applySafely(FavoriteOverlayEvent.OpenDelete(favoriteId))

    fun closeDelete(): FavoriteOverlaysStateDto? = applySafely(FavoriteOverlayEvent.CloseDelete)

    fun openViewer(favoriteId: String): FavoriteOverlaysStateDto? =
        applySafely(FavoriteOverlayEvent.OpenViewer(favoriteId))

    fun closeViewer(): FavoriteOverlaysStateDto? = applySafely(FavoriteOverlayEvent.CloseViewer)

    fun openBatchDelete(): FavoriteOverlaysStateDto? = applySafely(FavoriteOverlayEvent.OpenBatchDelete)

    fun closeBatchDelete(): FavoriteOverlaysStateDto? = applySafely(FavoriteOverlayEvent.CloseBatchDelete)

    /** Forget every overlay/target while keeping the controller usable. */
    fun reset(): FavoriteOverlaysStateDto? = applySafely(FavoriteOverlayEvent.Reset)

    private fun applySafely(event: FavoriteOverlayEvent): FavoriteOverlaysStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = FavoriteOverlaysMachine.apply(state, event)
        state = next
        next
    }

    companion object {
        fun restore(savedJson: String?): FavoriteOverlaysController = FavoriteOverlaysController(savedJson)

        val saver: Saver<FavoriteOverlaysController, String> = Saver(
            save = { it.saveJson() },
            restore = { FavoriteOverlaysController.restore(it) },
        )
    }
}
