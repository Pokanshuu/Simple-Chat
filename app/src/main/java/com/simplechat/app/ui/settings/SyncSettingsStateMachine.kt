package com.simplechat.app.ui.settings

/**
 * Pure Kotlin WebDAV sync-settings sheet targets (formerly Rust
 * `chat_ui::sync_settings`).
 *
 * Fields:
 * - `editing` — which account-field text-input dialog is open, as the wire id
 *   `server` / `username` / `password` / `root` (exposed as [SyncField] through
 *   the controller);
 * - `confirmClear` — the "clear sync account" confirmation dialog is showing.
 *
 * The two dialogs never overlap: opening one closes the other, and a restored
 * conflicting snapshot keeps only `confirmClear`. Field values, password
 * handling, coordinator status, text input and store writes stay in Compose /
 * `SyncCoordinator` / `SettingsStore`.
 *
 * Wire contract (locked by the former Rust tests):
 * - default: `{"editing":null,"confirmClear":false}`;
 * - events: `editField{field}`, `closeField`, `requestClear`, `dismissClear`,
 *   `reset`, `close`;
 * - unknown event fields are ignored, but unknown `field` ids, missing or
 *   wrongly typed fields and malformed/non-object JSON are rejected (`null`);
 * - restore rejects non-object JSON, unknown editing ids, wrong types
 *   (including string booleans/numbers and explicit `null` fields), ignores
 *   unknown fields, defaults missing fields and repairs the conflict.
 */

/** One sync-settings intent (formerly `chat_ui::sync_settings::SyncSettingsEvent`). */
internal sealed interface SyncSettingsEvent {
    data class EditField(val field: SyncField) : SyncSettingsEvent
    data object CloseField : SyncSettingsEvent
    data object RequestClear : SyncSettingsEvent
    data object DismissClear : SyncSettingsEvent
    data object Reset : SyncSettingsEvent
    data object Close : SyncSettingsEvent
}

/** The field editor and clear-confirmation are mutually exclusive; confirmation wins. */
internal fun SyncSettingsStateDto.normalized(): SyncSettingsStateDto =
    if (confirmClear) copy(editing = null) else this

/** All ids valid (typed [SyncField] on the Rust side) and at most one dialog open. */
internal fun SyncSettingsStateDto.invariantsHold(): Boolean =
    (editing == null || SyncField.fromWire(editing) != null) && (editing == null || !confirmClear)

/**
 * Pure transition:
 * - `editField`: opens that field editor and closes the confirmation;
 * - `closeField`: closes the editor, keeps confirmation state (already exclusive);
 * - `requestClear`: opens the confirmation and closes any editor;
 * - `dismissClear`: closes the confirmation, keeps the editor (none if exclusive);
 * - `reset`/`close`: clear both.
 */
internal fun SyncSettingsStateDto.apply(event: SyncSettingsEvent): SyncSettingsStateDto {
    val base = normalized()
    val next = when (event) {
        is SyncSettingsEvent.EditField -> SyncSettingsStateDto(editing = event.field.wire, confirmClear = false)
        SyncSettingsEvent.CloseField -> SyncSettingsStateDto(editing = null, confirmClear = base.confirmClear)
        SyncSettingsEvent.RequestClear -> SyncSettingsStateDto(editing = null, confirmClear = true)
        SyncSettingsEvent.DismissClear -> SyncSettingsStateDto(editing = base.editing, confirmClear = false)
        SyncSettingsEvent.Reset, SyncSettingsEvent.Close -> return SyncSettingsStateDto()
    }
    return next.normalized()
}

/**
 * Parses one event JSON object. `editField` requires a string `field` that is
 * one of the four wire ids; `closeField` / `requestClear` / `dismissClear` /
 * `reset` / `close` are unit events. Unknown extra fields are ignored; unknown
 * types/field ids, missing or wrongly typed fields, `null` fields and
 * malformed/non-object JSON return `null`.
 */
internal fun parseSyncSettingsEvent(eventJson: String): SyncSettingsEvent? {
    val obj = parseSettingsJsonObject(eventJson) ?: return null
    return when (obj.stringField("type")) {
        "editField" -> {
            val raw = obj.stringField("field") ?: return null
            val field = SyncField.fromWire(raw) ?: return null
            SyncSettingsEvent.EditField(field)
        }
        "closeField" -> SyncSettingsEvent.CloseField
        "requestClear" -> SyncSettingsEvent.RequestClear
        "dismissClear" -> SyncSettingsEvent.DismissClear
        "reset" -> SyncSettingsEvent.Reset
        "close" -> SyncSettingsEvent.Close
        else -> null
    }
}

/**
 * Strictly decodes a saved snapshot.
 *
 * Blank input restores defaults. Non-object JSON, an unknown `editing` wire id,
 * wrong types (string booleans/numbers, explicit `null` for `editing` is legal
 * but `null` for `confirmClear` is not, arrays/objects for strings) return
 * `null`. Unknown fields are ignored, missing fields take defaults and the
 * conflicting `editing` + `confirmClear=true` pair keeps the confirmation.
 */
internal fun decodeSyncSettingsState(savedJson: String): SyncSettingsStateDto? {
    if (savedJson.isBlank()) return SyncSettingsStateDto()
    val obj = parseSettingsJsonObject(savedJson) ?: return null
    val editing = when (val field = obj.optionalStringField("editing")) {
        is OptionalStringField.Value -> field.value?.let { raw -> SyncField.fromWire(raw)?.wire ?: return null }
        OptionalStringField.Invalid -> return null
    }
    val confirmClear = obj.booleanFieldOrDefault("confirmClear", false) ?: return null
    return SyncSettingsStateDto(editing = editing, confirmClear = confirmClear).normalized()
}
