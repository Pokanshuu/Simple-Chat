package com.simplechat.app.ui.favorites

/** Folder-sheet flow kinds, matching the former camelCase wire names (`manage`/`batch`/`single`). */
internal object FavoriteSheetKinds {
    const val MANAGE = "manage"
    const val BATCH = "batch"
    const val SINGLE = "single"

    val ALL: List<String> = listOf(MANAGE, BATCH, SINGLE)
}

/**
 * One favorites-overlay intent, ported one-for-one from the former Rust
 * `chat_ui::favorites_overlays::FavoriteOverlayEvent` (16 events).
 */
internal sealed interface FavoriteOverlayEvent {
    /** Open/replace the folder sheet. `single` requires a non-blank favorite id. */
    data class OpenSheet(val kind: String, val favoriteId: String? = null) : FavoriteOverlayEvent

    data object CloseSheet : FavoriteOverlayEvent
    data object OpenFilterMenu : FavoriteOverlayEvent
    data object CloseFilterMenu : FavoriteOverlayEvent
    data object OpenCreateFolder : FavoriteOverlayEvent
    data object CloseCreateFolder : FavoriteOverlayEvent

    /** Open the note dialog for [favoriteId]; blank ids are ignored. */
    data class OpenNote(val favoriteId: String) : FavoriteOverlayEvent

    data object CloseNote : FavoriteOverlayEvent

    /** Open the single-delete confirmation for [favoriteId]; blank ids are ignored. */
    data class OpenDelete(val favoriteId: String) : FavoriteOverlayEvent

    data object CloseDelete : FavoriteOverlayEvent

    /** Open the image viewer for [favoriteId]; blank ids are ignored. */
    data class OpenViewer(val favoriteId: String) : FavoriteOverlayEvent

    data object CloseViewer : FavoriteOverlayEvent
    data object OpenBatchDelete : FavoriteOverlayEvent
    data object CloseBatchDelete : FavoriteOverlayEvent

    /** Forget every overlay/target. */
    data object Reset : FavoriteOverlayEvent

    /** Forget every overlay/target (kept open; the controller lifecycle close is separate). */
    data object Close : FavoriteOverlayEvent
}

/**
 * Pure favorites-overlay target state machine (formerly
 * `chat_ui::favorites_overlays`).
 *
 * Seven independent targets are owned here; Compose resolves favorite ids
 * against the live list and renders the dialogs, never storing a second copy.
 * Invariants: every present id is non-blank; a `single` sheet always carries a
 * non-blank favorite id; `manage`/`batch` sheets never carry an id.
 */
internal object FavoriteOverlaysMachine {
    fun defaultState(): FavoriteOverlaysStateDto = FavoriteOverlaysStateDto()

    private fun cleanId(id: String?): String? = id?.takeIf { !it.isBlank() }

    private fun normalizedSheet(sheet: FavoriteSheetDto?): FavoriteSheetDto? {
        val current = sheet ?: return null
        return when (current.kind) {
            FavoriteSheetKinds.SINGLE -> cleanId(current.favoriteId)?.let {
                FavoriteSheetDto(kind = FavoriteSheetKinds.SINGLE, favoriteId = it)
            }

            FavoriteSheetKinds.MANAGE, FavoriteSheetKinds.BATCH ->
                FavoriteSheetDto(kind = current.kind, favoriteId = null)

            else -> null
        }
    }

    /** Canonicalizes ids/sheet shape without changing which overlay is open. */
    fun normalized(state: FavoriteOverlaysStateDto): FavoriteOverlaysStateDto = state.copy(
        sheet = normalizedSheet(state.sheet),
        noteTargetId = cleanId(state.noteTargetId),
        deleteTargetId = cleanId(state.deleteTargetId),
        viewerFavoriteId = cleanId(state.viewerFavoriteId),
    )

    /** Pure transition: returns the state after [event] without mutating [current]. */
    fun apply(current: FavoriteOverlaysStateDto, event: FavoriteOverlayEvent): FavoriteOverlaysStateDto {
        val base = normalized(current)
        val result = when (event) {
            is FavoriteOverlayEvent.OpenSheet -> {
                val candidate = normalizedSheet(FavoriteSheetDto(kind = event.kind, favoriteId = event.favoriteId))
                if (candidate == null) base else base.copy(sheet = candidate)
            }

            FavoriteOverlayEvent.CloseSheet -> base.copy(sheet = null)
            FavoriteOverlayEvent.OpenFilterMenu -> base.copy(filterMenuOpen = true)
            FavoriteOverlayEvent.CloseFilterMenu -> base.copy(filterMenuOpen = false)
            FavoriteOverlayEvent.OpenCreateFolder -> base.copy(creatingFolder = true)
            FavoriteOverlayEvent.CloseCreateFolder -> base.copy(creatingFolder = false)

            is FavoriteOverlayEvent.OpenNote -> cleanId(event.favoriteId)?.let { base.copy(noteTargetId = it) } ?: base
            FavoriteOverlayEvent.CloseNote -> base.copy(noteTargetId = null)
            is FavoriteOverlayEvent.OpenDelete -> cleanId(event.favoriteId)?.let { base.copy(deleteTargetId = it) } ?: base
            FavoriteOverlayEvent.CloseDelete -> base.copy(deleteTargetId = null)
            is FavoriteOverlayEvent.OpenViewer -> cleanId(event.favoriteId)?.let { base.copy(viewerFavoriteId = it) } ?: base
            FavoriteOverlayEvent.CloseViewer -> base.copy(viewerFavoriteId = null)
            FavoriteOverlayEvent.OpenBatchDelete -> base.copy(batchDeleteOpen = true)
            FavoriteOverlayEvent.CloseBatchDelete -> base.copy(batchDeleteOpen = false)
            FavoriteOverlayEvent.Reset, FavoriteOverlayEvent.Close -> defaultState()
        }
        return normalized(result)
    }

    /** Parses one documented wire event (`{"type":"..."}`); malformed events return `null`. */
    fun parseEvent(eventJson: String): FavoriteOverlayEvent? = try {
        val obj = parseFavoritesJsonObject(eventJson)
        when (val type = obj.requiredString("type")) {
            "openSheet" -> {
                val kind = obj.requiredString("kind")
                if (kind !in FavoriteSheetKinds.ALL) {
                    throw FavoritesWireException("unknown sheet kind '$kind'")
                }
                FavoriteOverlayEvent.OpenSheet(kind = kind, favoriteId = obj.optionalStringOrNull("favoriteId"))
            }

            "closeSheet" -> FavoriteOverlayEvent.CloseSheet
            "openFilterMenu" -> FavoriteOverlayEvent.OpenFilterMenu
            "closeFilterMenu" -> FavoriteOverlayEvent.CloseFilterMenu
            "openCreateFolder" -> FavoriteOverlayEvent.OpenCreateFolder
            "closeCreateFolder" -> FavoriteOverlayEvent.CloseCreateFolder
            "openNote" -> FavoriteOverlayEvent.OpenNote(obj.optionalStringDefaultEmpty("favoriteId"))
            "closeNote" -> FavoriteOverlayEvent.CloseNote
            "openDelete" -> FavoriteOverlayEvent.OpenDelete(obj.optionalStringDefaultEmpty("favoriteId"))
            "closeDelete" -> FavoriteOverlayEvent.CloseDelete
            "openViewer" -> FavoriteOverlayEvent.OpenViewer(obj.optionalStringDefaultEmpty("favoriteId"))
            "closeViewer" -> FavoriteOverlayEvent.CloseViewer
            "openBatchDelete" -> FavoriteOverlayEvent.OpenBatchDelete
            "closeBatchDelete" -> FavoriteOverlayEvent.CloseBatchDelete
            "reset" -> FavoriteOverlayEvent.Reset
            "close" -> FavoriteOverlayEvent.Close
            else -> throw FavoritesWireException("unknown favorites overlay event type '$type'")
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Parses and normalizes a saved snapshot. Null, blank, malformed/non-object
     * JSON and wrong field types fall back to defaults; unknown fields are
     * ignored. A blank `single` sheet is dropped, and a `manage`/`batch` sheet
     * carrying an id is normalized to carry none.
     */
    fun restore(savedJson: String?): FavoriteOverlaysStateDto {
        if (savedJson == null || savedJson.trim().isEmpty()) return defaultState()
        return try {
            val obj = parseFavoritesJsonObject(savedJson)
            val sheet = obj.optionalObjectOrNull("sheet")?.let { sheetObj ->
                val kind = sheetObj.requiredString("kind")
                if (kind !in FavoriteSheetKinds.ALL) {
                    throw FavoritesWireException("unknown sheet kind '$kind'")
                }
                FavoriteSheetDto(kind = kind, favoriteId = sheetObj.optionalStringOrNull("favoriteId"))
            }
            normalized(
                FavoriteOverlaysStateDto(
                    sheet = sheet,
                    filterMenuOpen = obj.optionalBoolean("filterMenuOpen"),
                    creatingFolder = obj.optionalBoolean("creatingFolder"),
                    noteTargetId = obj.optionalStringOrNull("noteTargetId"),
                    deleteTargetId = obj.optionalStringOrNull("deleteTargetId"),
                    viewerFavoriteId = obj.optionalStringOrNull("viewerFavoriteId"),
                    batchDeleteOpen = obj.optionalBoolean("batchDeleteOpen"),
                ),
            )
        } catch (_: Exception) {
            defaultState()
        }
    }

    /** Invariants: present ids are non-blank; `single` carries a non-blank id; `manage`/`batch` carry none. */
    fun invariantsHold(state: FavoriteOverlaysStateDto): Boolean {
        val idsOk = listOf(state.noteTargetId, state.deleteTargetId, state.viewerFavoriteId)
            .all { id -> id == null || id.isNotBlank() }
        val sheetOk = when (val sheet = state.sheet) {
            null -> true
            else -> when (sheet.kind) {
                FavoriteSheetKinds.SINGLE -> !sheet.favoriteId.isNullOrBlank()
                FavoriteSheetKinds.MANAGE, FavoriteSheetKinds.BATCH -> sheet.favoriteId == null
                else -> false
            }
        }
        return idsOk && sheetOk
    }
}
