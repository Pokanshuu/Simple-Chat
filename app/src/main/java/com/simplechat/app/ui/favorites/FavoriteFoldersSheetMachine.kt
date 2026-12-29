package com.simplechat.app.ui.favorites

/**
 * One folder-sheet intent, ported one-for-one from the former Rust
 * `chat_ui::favorite_folders_sheet::FavoriteFoldersSheetEvent` (12 events).
 */
internal sealed interface FavoriteFoldersSheetEvent {
    /** Replace the provisional selection; blanks dropped and duplicates removed in first-seen order. */
    data class SetChecked(val ids: List<String>) : FavoriteFoldersSheetEvent

    /** Toggle one folder id in the provisional selection (ignored while closing or blank). */
    data class Toggle(val id: String) : FavoriteFoldersSheetEvent

    data object OpenCreate : FavoriteFoldersSheetEvent
    data object CloseCreate : FavoriteFoldersSheetEvent

    /** Open the rename dialog (or replace its target); blank ids are ignored while open. */
    data class OpenRename(val folderId: String) : FavoriteFoldersSheetEvent

    data object CloseRename : FavoriteFoldersSheetEvent

    /** Open the delete confirmation (or replace its target); blank ids are ignored while open. */
    data class OpenDelete(val folderId: String) : FavoriteFoldersSheetEvent

    data object CloseDelete : FavoriteFoldersSheetEvent

    /** Record the latest create/rename result. */
    data class SetNameError(val value: Boolean) : FavoriteFoldersSheetEvent

    /** Latch the exit; further opens/toggles are ignored, closes/clears still work. */
    data object BeginClosing : FavoriteFoldersSheetEvent

    /** Forget everything. */
    data object Reset : FavoriteFoldersSheetEvent

    /** Forget everything (the handle remains usable). */
    data object Close : FavoriteFoldersSheetEvent
}

/**
 * Pure folder-sheet local state machine (formerly
 * `chat_ui::favorite_folders_sheet`).
 *
 * Six fields are owned here: provisional `checked` folder ids (deduplicated,
 * non-blank, first-seen order), `creating`, `renameTargetId`, `deleteTargetId`,
 * `nameError` and the `closing` latch that makes Compose's `closeThen` run at
 * most once. Folder entity resolution, the dialog window and the
 * create/rename/delete/apply side effects stay in Compose/ViewModel.
 */
internal object FavoriteFoldersSheetMachine {
    fun defaultState(): FavoriteFoldersSheetStateDto = FavoriteFoldersSheetStateDto()

    private fun cleanId(id: String?): String? = id?.takeIf { !it.isBlank() }

    private fun cleanIds(ids: List<String>): List<String> =
        ids.filter { it.isNotBlank() }.distinct()

    /** Canonicalizes checked ids and target ids without changing flags. */
    fun normalized(state: FavoriteFoldersSheetStateDto): FavoriteFoldersSheetStateDto = state.copy(
        checked = cleanIds(state.checked),
        renameTargetId = cleanId(state.renameTargetId),
        deleteTargetId = cleanId(state.deleteTargetId),
    )

    /** Pure transition: returns the state after [event] without mutating [current]. */
    fun apply(current: FavoriteFoldersSheetStateDto, event: FavoriteFoldersSheetEvent): FavoriteFoldersSheetStateDto {
        val next = normalized(current)
        val result = when (event) {
            is FavoriteFoldersSheetEvent.SetChecked -> next.copy(checked = cleanIds(event.ids))

            is FavoriteFoldersSheetEvent.Toggle -> {
                if (next.closing) {
                    next
                } else {
                    cleanId(event.id)?.let { id ->
                        if (id in next.checked) {
                            next.copy(checked = next.checked.toMutableList().also { it.remove(id) })
                        } else {
                            next.copy(checked = next.checked + id)
                        }
                    } ?: next
                }
            }

            FavoriteFoldersSheetEvent.OpenCreate -> if (next.closing) next else next.copy(creating = true)
            FavoriteFoldersSheetEvent.CloseCreate -> next.copy(creating = false)

            is FavoriteFoldersSheetEvent.OpenRename -> {
                val id = if (next.closing) null else cleanId(event.folderId)
                if (id == null) next else next.copy(renameTargetId = id)
            }

            FavoriteFoldersSheetEvent.CloseRename -> next.copy(renameTargetId = null)

            is FavoriteFoldersSheetEvent.OpenDelete -> {
                val id = if (next.closing) null else cleanId(event.folderId)
                if (id == null) next else next.copy(deleteTargetId = id)
            }

            FavoriteFoldersSheetEvent.CloseDelete -> next.copy(deleteTargetId = null)
            is FavoriteFoldersSheetEvent.SetNameError -> next.copy(nameError = event.value)
            FavoriteFoldersSheetEvent.BeginClosing -> next.copy(closing = true)
            FavoriteFoldersSheetEvent.Reset, FavoriteFoldersSheetEvent.Close -> defaultState()
        }
        return normalized(result)
    }

    /** Parses one documented wire event (`{"type":"..."}`); malformed events return `null`. */
    fun parseEvent(eventJson: String): FavoriteFoldersSheetEvent? = try {
        val obj = parseFavoritesJsonObject(eventJson)
        when (val type = obj.requiredString("type")) {
            "setChecked" -> FavoriteFoldersSheetEvent.SetChecked(obj.requiredStringArray("ids"))
            "toggle" -> FavoriteFoldersSheetEvent.Toggle(obj.optionalStringDefaultEmpty("id"))
            "openCreate" -> FavoriteFoldersSheetEvent.OpenCreate
            "closeCreate" -> FavoriteFoldersSheetEvent.CloseCreate
            "openRename" -> FavoriteFoldersSheetEvent.OpenRename(obj.optionalStringDefaultEmpty("folderId"))
            "closeRename" -> FavoriteFoldersSheetEvent.CloseRename
            "openDelete" -> FavoriteFoldersSheetEvent.OpenDelete(obj.optionalStringDefaultEmpty("folderId"))
            "closeDelete" -> FavoriteFoldersSheetEvent.CloseDelete
            "setNameError" -> FavoriteFoldersSheetEvent.SetNameError(obj.requiredBoolean("value"))
            "beginClosing" -> FavoriteFoldersSheetEvent.BeginClosing
            "reset" -> FavoriteFoldersSheetEvent.Reset
            "close" -> FavoriteFoldersSheetEvent.Close
            else -> throw FavoritesWireException("unknown folder-sheet event type '$type'")
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Parses and normalizes a saved snapshot / seed JSON. Null, blank,
     * malformed/non-object JSON and wrong field types fall back to defaults;
     * unknown fields are ignored.
     */
    fun restore(savedJson: String?): FavoriteFoldersSheetStateDto {
        if (savedJson == null || savedJson.trim().isEmpty()) return defaultState()
        return try {
            val obj = parseFavoritesJsonObject(savedJson)
            normalized(
                FavoriteFoldersSheetStateDto(
                    checked = obj.optionalStringArray("checked"),
                    creating = obj.optionalBoolean("creating"),
                    renameTargetId = obj.optionalStringOrNull("renameTargetId"),
                    deleteTargetId = obj.optionalStringOrNull("deleteTargetId"),
                    nameError = obj.optionalBoolean("nameError"),
                    closing = obj.optionalBoolean("closing"),
                ),
            )
        } catch (_: Exception) {
            defaultState()
        }
    }

    /** Invariants: checked ids are non-blank and unique; target ids are non-blank. */
    fun invariantsHold(state: FavoriteFoldersSheetStateDto): Boolean {
        val checkedOk = state.checked.all { !it.isBlank() } &&
            state.checked.distinct().size == state.checked.size
        val targetsOk = state.renameTargetId?.let { it.isNotBlank() } ?: true
        val deleteOk = state.deleteTargetId?.let { it.isNotBlank() } ?: true
        return checkedOk && targetsOk && deleteOk
    }
}
