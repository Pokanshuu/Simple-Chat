package com.simplechat.app.ui.settings

/**
 * Pure Kotlin loading-words sheet targets (formerly Rust
 * `chat_ui::loading_words_sheet`).
 *
 * Fields:
 * - `editingWord` — text-input dialog target: `null` closed, `""` add mode, a
 *   non-empty word the original being edited;
 * - `deletingWord` — delete-confirmation target word (`null` closed).
 *
 * The two dialogs are mutually exclusive: opening one closes the other.
 * Restore of a conflicting snapshot keeps the edit target and drops the delete
 * target; a blank delete target is dropped; a whitespace-only edit target
 * normalizes to `""` (add mode), while an empty edit target is meaningful and
 * preserved. Word-list data, normalization, validation, text input and
 * persistence stay in Compose / `SettingsStore`.
 *
 * Wire contract (locked by the former Rust tests):
 * - default: `{"editingWord":null,"deletingWord":null}`;
 * - events: `editWord{word}` (empty = add mode), `deleteWord{word}`,
 *   `closeEdit`, `closeDelete`, `reset`, `close`;
 * - unknown event fields are ignored; missing or wrongly typed `word`, unknown
 *   types and malformed/non-object JSON are rejected (`null`);
 * - restore rejects non-object JSON and wrong types (numbers, booleans, arrays,
 *   objects for the two string targets), ignores unknown fields, defaults
 *   missing fields and normalizes blanks/conflicts; explicit `null` is legal
 *   for either target.
 */

/** One loading-words sheet intent (formerly `chat_ui::loading_words_sheet::LoadingWordsSheetEvent`). */
internal sealed interface LoadingWordsSheetEvent {
    data class EditWord(val word: String) : LoadingWordsSheetEvent
    data class DeleteWord(val word: String) : LoadingWordsSheetEvent
    data object CloseEdit : LoadingWordsSheetEvent
    data object CloseDelete : LoadingWordsSheetEvent
    data object Reset : LoadingWordsSheetEvent
    data object Close : LoadingWordsSheetEvent
}

/** Delete targets must be non-blank; a blank word simply drops the confirmation target. */
private fun cleanDeleteWord(word: String?): String? = word?.takeIf { it.trim().isNotEmpty() }

/**
 * Empty string is the meaningful "add a new word" target; only whitespace-only
 * corruption collapses to it. Non-blank words are kept verbatim (not trimmed).
 */
private fun cleanEditWord(word: String?): String? =
    word?.let { if (it.trim().isEmpty()) "" else it }

/**
 * Repairs every invariant: blank delete target dropped, whitespace-only edit
 * target becomes `""`, and the two dialogs are exclusive (edit wins).
 */
internal fun LoadingWordsSheetStateDto.normalized(): LoadingWordsSheetStateDto {
    var next = copy(
        editingWord = cleanEditWord(editingWord),
        deletingWord = cleanDeleteWord(deletingWord),
    )
    if (next.editingWord != null) next = next.copy(deletingWord = null)
    return next
}

/** At most one target, no blank delete target and no whitespace-only edit target. */
internal fun LoadingWordsSheetStateDto.invariantsHold(): Boolean {
    val notBoth = editingWord == null || deletingWord == null
    val editValid = editingWord == null || editingWord.isEmpty() || editingWord.trim().isNotEmpty()
    val deleteValid = deletingWord == null || deletingWord.trim().isNotEmpty()
    return notBoth && editValid && deleteValid
}

/**
 * Pure transition:
 * - `editWord`: opens the editor for the word (`""` = add mode) and closes
 *   delete confirmation; whitespace-only normalizes to `""`;
 * - `deleteWord`: opens delete confirmation (blank drops it) and closes the
 *   editor;
 * - `closeEdit` / `closeDelete`: close only their own target (the other is
 *   already closed by exclusivity, so it is a no-op);
 * - `reset` / `close`: clear both.
 */
internal fun LoadingWordsSheetStateDto.apply(event: LoadingWordsSheetEvent): LoadingWordsSheetStateDto {
    val base = normalized()
    val next = when (event) {
        is LoadingWordsSheetEvent.EditWord -> LoadingWordsSheetStateDto(editingWord = event.word, deletingWord = null)
        is LoadingWordsSheetEvent.DeleteWord -> LoadingWordsSheetStateDto(editingWord = null, deletingWord = event.word)
        LoadingWordsSheetEvent.CloseEdit -> LoadingWordsSheetStateDto(editingWord = null, deletingWord = base.deletingWord)
        LoadingWordsSheetEvent.CloseDelete -> LoadingWordsSheetStateDto(editingWord = base.editingWord, deletingWord = null)
        LoadingWordsSheetEvent.Reset, LoadingWordsSheetEvent.Close -> return LoadingWordsSheetStateDto()
    }
    return next.normalized()
}

/**
 * Parses one event JSON object. `editWord` / `deleteWord` require a string
 * `word` (an empty string is valid add mode); `closeEdit`, `closeDelete`,
 * `reset` and `close` are unit events. Unknown extra fields are ignored; wrong
 * types (`7`, `false`, `null`), missing required fields, unknown types and
 * malformed/non-object JSON return `null`.
 */
internal fun parseLoadingWordsSheetEvent(eventJson: String): LoadingWordsSheetEvent? {
    val obj = parseSettingsJsonObject(eventJson) ?: return null
    return when (obj.stringField("type")) {
        "editWord" -> LoadingWordsSheetEvent.EditWord(obj.stringField("word") ?: return null)
        "deleteWord" -> LoadingWordsSheetEvent.DeleteWord(obj.stringField("word") ?: return null)
        "closeEdit" -> LoadingWordsSheetEvent.CloseEdit
        "closeDelete" -> LoadingWordsSheetEvent.CloseDelete
        "reset" -> LoadingWordsSheetEvent.Reset
        "close" -> LoadingWordsSheetEvent.Close
        else -> null
    }
}

/**
 * Strictly decodes a saved snapshot.
 *
 * Blank input restores defaults. Non-object JSON, wrong field types (numbers,
 * booleans, arrays, objects for the two string targets) return `null`; explicit
 * `null` for either target is accepted. Unknown fields are ignored, missing
 * fields take defaults, and blanks/conflicts are repaired by [normalized]
 * (conflict keeps the edit target; whitespace-only edit becomes `""`; blank
 * delete is dropped).
 */
internal fun decodeLoadingWordsSheetState(savedJson: String): LoadingWordsSheetStateDto? {
    if (savedJson.isBlank()) return LoadingWordsSheetStateDto()
    val obj = parseSettingsJsonObject(savedJson) ?: return null
    val editingWord = when (val field = obj.optionalStringField("editingWord")) {
        is OptionalStringField.Value -> field.value
        OptionalStringField.Invalid -> return null
    }
    val deletingWord = when (val field = obj.optionalStringField("deletingWord")) {
        is OptionalStringField.Value -> field.value
        OptionalStringField.Invalid -> return null
    }
    return LoadingWordsSheetStateDto(editingWord = editingWord, deletingWord = deletingWord).normalized()
}
