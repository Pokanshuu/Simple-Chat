package com.simplechat.app.ui.settings

/**
 * Pure Kotlin settings backup/import/export feedback state (formerly Rust
 * `chat_ui::settings_backup_state`).
 *
 * Fields:
 * - `message` — result/error text for Data / Diagnostics pages and imports,
 *   exports, DeepSeek-share import and "delete all"; blank clears it;
 * - `importReading` — the picked backup file is being streamed into a staged
 *   temp file (blocks Back / other imports / exports);
 * - `archiveSaving` — a prepared archive is being copied to the user-chosen
 *   document destination.
 *
 * Progress flows, pending temp files (`pendingImport/pendingShare/
 * pendingArchive`), SAF/system launchers, repository I/O, coroutine scopes and
 * all labels stay in Compose / repositories.
 *
 * Wire contract (locked by the former Rust tests):
 * - default: `{"message":null,"importReading":false,"archiveSaving":false}`;
 * - events: `beginImport`, `finishImport{error?}`, `beginExportPrepare`,
 *   `startArchiveSave`, `finishArchiveSave`, `setMessage{message}`,
 *   `clearMessage`, `reset`, `close`;
 * - `finishImport` error is optional (absent/`null` keeps the existing
 *   message); `setMessage` requires a string message (blank clears);
 * - unknown event fields are ignored; wrong types, missing required fields,
 *   unknown types and malformed/non-object JSON are rejected (`null`);
 * - restore rejects non-object JSON and wrong types (including string
 *   booleans/numbers and explicit `null` for the two flags), ignores unknown
 *   fields, defaults missing fields and cleans blank messages to `null`.
 */

/** One backup-feedback intent (formerly `chat_ui::settings_backup_state::SettingsBackupEvent`). */
internal sealed interface SettingsBackupEvent {
    data object BeginImport : SettingsBackupEvent
    data class FinishImport(val error: String? = null) : SettingsBackupEvent
    data object BeginExportPrepare : SettingsBackupEvent
    data object StartArchiveSave : SettingsBackupEvent
    data object FinishArchiveSave : SettingsBackupEvent
    data class SetMessage(val message: String) : SettingsBackupEvent
    data object ClearMessage : SettingsBackupEvent
    data object Reset : SettingsBackupEvent
    data object Close : SettingsBackupEvent
}

private fun cleanBackupMessage(message: String?): String? =
    message?.takeIf { it.trim().isNotEmpty() }

/** Only the message is normalized; the two flags are independent booleans. */
internal fun SettingsBackupStateDto.normalized(): SettingsBackupStateDto =
    copy(message = cleanBackupMessage(message))

/** `message` is either `null` or non-blank. */
internal fun SettingsBackupStateDto.invariantsHold(): Boolean =
    message == null || message.trim().isNotEmpty()

/**
 * Pure transition:
 * - `beginImport`: reading=true, message=null (clears a previous result);
 * - `finishImport`: reading=false; a non-blank error sets the message, while
 *   omitted/blank keeps it (cancellation/finally only clears reading);
 * - `beginExportPrepare`: archiveSaving=false, message=null (the old
 *   prepareExport prologue; saving is marked only when the copy starts);
 * - `startArchiveSave`: archiveSaving=true; `finishArchiveSave`: false (keeps
 *   the result message, so success/error text survives);
 * - `setMessage`: sets the message (blank clears); `clearMessage` clears it;
 * - `reset`/`close`: everything back to defaults.
 */
internal fun SettingsBackupStateDto.apply(event: SettingsBackupEvent): SettingsBackupStateDto {
    val base = normalized()
    val next = when (event) {
        SettingsBackupEvent.BeginImport -> base.copy(importReading = true, message = null)
        is SettingsBackupEvent.FinishImport -> {
            val error = cleanBackupMessage(event.error)
            base.copy(importReading = false, message = error ?: base.message)
        }
        SettingsBackupEvent.BeginExportPrepare -> base.copy(archiveSaving = false, message = null)
        SettingsBackupEvent.StartArchiveSave -> base.copy(archiveSaving = true)
        SettingsBackupEvent.FinishArchiveSave -> base.copy(archiveSaving = false)
        is SettingsBackupEvent.SetMessage -> base.copy(message = cleanBackupMessage(event.message))
        SettingsBackupEvent.ClearMessage -> base.copy(message = null)
        SettingsBackupEvent.Reset, SettingsBackupEvent.Close -> return SettingsBackupStateDto()
    }
    return next.normalized()
}

/**
 * Parses one event JSON object. `finishImport` accepts an optional string or
 * `null` `error`; `setMessage` requires a string `message`; the rest are unit
 * events. Unknown extra fields are ignored; wrong types (`7`, `false`,
 * `"true"` for booleans), missing required fields, unknown types and
 * malformed/non-object JSON return `null`.
 */
internal fun parseSettingsBackupEvent(eventJson: String): SettingsBackupEvent? {
    val obj = parseSettingsJsonObject(eventJson) ?: return null
    return when (obj.stringField("type")) {
        "beginImport" -> SettingsBackupEvent.BeginImport
        "finishImport" -> {
            val error = when (val field = obj.optionalStringField("error")) {
                is OptionalStringField.Value -> field.value
                OptionalStringField.Invalid -> return null
            }
            SettingsBackupEvent.FinishImport(error)
        }
        "beginExportPrepare" -> SettingsBackupEvent.BeginExportPrepare
        "startArchiveSave" -> SettingsBackupEvent.StartArchiveSave
        "finishArchiveSave" -> SettingsBackupEvent.FinishArchiveSave
        "setMessage" -> SettingsBackupEvent.SetMessage(obj.stringField("message") ?: return null)
        "clearMessage" -> SettingsBackupEvent.ClearMessage
        "reset" -> SettingsBackupEvent.Reset
        "close" -> SettingsBackupEvent.Close
        else -> null
    }
}

/**
 * Strictly decodes a saved snapshot.
 *
 * Blank input restores defaults. Non-object JSON, wrong field types (string
 * booleans/numbers, explicit `null` for `importReading`/`archiveSaving`, a
 * number or boolean for `message`) return `null`. Unknown fields are ignored,
 * missing fields take defaults and blank messages are cleaned to `null`.
 */
internal fun decodeSettingsBackupState(savedJson: String): SettingsBackupStateDto? {
    if (savedJson.isBlank()) return SettingsBackupStateDto()
    val obj = parseSettingsJsonObject(savedJson) ?: return null
    val message = when (val field = obj.optionalStringField("message")) {
        is OptionalStringField.Value -> field.value
        OptionalStringField.Invalid -> return null
    }
    val importReading = obj.booleanFieldOrDefault("importReading", false) ?: return null
    val archiveSaving = obj.booleanFieldOrDefault("archiveSaving", false) ?: return null
    return SettingsBackupStateDto(
        message = message,
        importReading = importReading,
        archiveSaving = archiveSaving,
    ).normalized()
}
