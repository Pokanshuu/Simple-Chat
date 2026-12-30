package com.simplechat.app.ui.settings

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * Pure Kotlin service-API page workflow state machine (formerly Rust
 * `chat_ui::service_form_state`).
 *
 * Fields:
 * - `testing` — image API "test connection" in flight;
 * - `testStatus` — last test result (`message` + `failed`), cleared when the
 *   connection inputs change, a new test starts, or a blank status finishes;
 * - `pickingModel` / `editingModel` / `editingKey` — the model picker, manual
 *   model-id and API-key dialogs (mutually exclusive; editing model can return
 *   to the picker; opening any one closes the others);
 * - `error` — validation/save error message (blank clears);
 * - `errorAttempt` — monotonic failure counter, so repeating the same Back
 *   error still re-triggers scrolling; only `FailBack` increments it (saturating
 *   at `Int.MAX_VALUE`), `clearError` and `reset` keep it;
 * - `backInProgress` — automatic save on Back is running (guards double Back;
 *   cleared on failure/cancellation, kept on success until the page finishes).
 *
 * Draft text, secrets, store writes, network calls, formatted error strings and
 * rendering stay in Compose / `SettingsStore` / `ImageGenerationApi`.
 *
 * Wire contract (locked by the former Rust tests):
 * - default: `{"testing":false,"testStatus":null,"pickingModel":false,"editingModel":false,"editingKey":false,"error":null,"errorAttempt":0,"backInProgress":false}`;
 * - events are internally tagged with `type`: `beginTest`,
 *   `finishTest{status?}`, `clearTestStatus`, `openModelPicker`,
 *   `closeModelPicker`, `openManualModel`, `closeManualModelToPicker`,
 *   `finishManualModel`, `openKeyEditor`, `closeKeyEditor`, `beginBack`,
 *   `failBack{message}`, `cancelBack`, `clearError`, `reset`, `close`;
 * - unknown event fields are ignored, but wrong types, missing required
 *   fields, unknown event types and malformed JSON are rejected (`null`);
 * - restore rejects non-object JSON, wrong field types (including string
 *   booleans/numbers and explicit `null` for non-nullable fields), negative or
 *   non-integer `errorAttempt`; unknown fields are ignored and missing fields
 *   take their default.
 *
 * Restore repairs conflicting snapshots deterministically: the dialog
 * precedence is `editingModel` > `pickingModel` > `editingKey`, and a finished
 * `testStatus` wins over a stale `testing=true` flag.
 */

/** One service-form intent (formerly `chat_ui::service_form_state::ServiceFormEvent`). */
internal sealed interface ServiceFormEvent {
    data object BeginTest : ServiceFormEvent
    data class FinishTest(val status: ServiceTestStatusDto? = null) : ServiceFormEvent
    data object ClearTestStatus : ServiceFormEvent
    data object OpenModelPicker : ServiceFormEvent
    data object CloseModelPicker : ServiceFormEvent
    data object OpenManualModel : ServiceFormEvent
    data object CloseManualModelToPicker : ServiceFormEvent
    data object FinishManualModel : ServiceFormEvent
    data object OpenKeyEditor : ServiceFormEvent
    data object CloseKeyEditor : ServiceFormEvent
    data object BeginBack : ServiceFormEvent
    data class FailBack(val message: String) : ServiceFormEvent
    data object CancelBack : ServiceFormEvent
    data object ClearError : ServiceFormEvent
    data object Reset : ServiceFormEvent
    data object Close : ServiceFormEvent
}

private fun cleanServiceFormMessage(message: String?): String? =
    message?.takeIf { it.trim().isNotEmpty() }

/** A blank status message drops the whole result; `failed` is kept verbatim otherwise. */
private fun cleanServiceTestStatus(status: ServiceTestStatusDto?): ServiceTestStatusDto? =
    status?.takeIf { it.message.trim().isNotEmpty() }

/**
 * Repairs every cross-field invariant:
 * - blank `error` / `testStatus.message` become `null`;
 * - the three dialogs are mutually exclusive (`editingModel` > `pickingModel` >
 *   `editingKey`);
 * - a finished status cannot coexist with an in-flight test (`testing` cleared).
 */
internal fun ServiceFormStateDto.normalized(): ServiceFormStateDto {
    var next = copy(
        error = cleanServiceFormMessage(error),
        testStatus = cleanServiceTestStatus(testStatus),
    )
    if (next.editingModel) {
        next = next.copy(pickingModel = false, editingKey = false)
    } else if (next.pickingModel) {
        next = next.copy(editingKey = false)
    }
    if (next.testing && next.testStatus != null) next = next.copy(testing = false)
    return next
}

/** Checks the invariants documented on the state machine. */
internal fun ServiceFormStateDto.invariantsHold(): Boolean {
    val dialogsExclusive = listOf(pickingModel, editingModel, editingKey).count { it } <= 1
    val errorClean = error == null || error.trim().isNotEmpty()
    val statusClean = testStatus == null || testStatus.message.trim().isNotEmpty()
    return dialogsExclusive && errorClean && statusClean && !(testing && testStatus != null)
}

/**
 * Pure transition mirroring the former Rust assignments:
 * - `beginTest`: starts a test, clears any finished status (keeps error/attempt/back);
 * - `finishTest`: clears `testing`; a non-blank status replaces `testStatus`,
 *   an omitted/blank one keeps the existing status (cancellation only clears
 *   the in-flight flag);
 * - dialog events keep the three targets exclusive; closing returns to the
 *   picker where the old UI did;
 * - `failBack`: sets `error` (blank clears), bumps `errorAttempt` and clears
 *   `backInProgress`; `cancelBack` only clears `backInProgress`; `clearError`
 *   only clears `error` and keeps the counter;
 * - `reset`/`close` clear everything.
 */
internal fun ServiceFormStateDto.apply(event: ServiceFormEvent): ServiceFormStateDto {
    val base = normalized()
    val next = when (event) {
        ServiceFormEvent.BeginTest -> base.copy(testing = true, testStatus = null)
        is ServiceFormEvent.FinishTest -> {
            val cleaned = cleanServiceTestStatus(event.status)
            if (cleaned == null) base.copy(testing = false) else base.copy(testing = false, testStatus = cleaned)
        }
        ServiceFormEvent.ClearTestStatus -> base.copy(testStatus = null)
        ServiceFormEvent.OpenModelPicker -> base.copy(pickingModel = true, editingModel = false, editingKey = false)
        ServiceFormEvent.CloseModelPicker -> base.copy(pickingModel = false)
        ServiceFormEvent.OpenManualModel -> base.copy(pickingModel = false, editingModel = true, editingKey = false)
        ServiceFormEvent.CloseManualModelToPicker -> base.copy(editingModel = false, pickingModel = true, editingKey = false)
        ServiceFormEvent.FinishManualModel -> base.copy(editingModel = false)
        ServiceFormEvent.OpenKeyEditor -> base.copy(editingKey = true, pickingModel = false, editingModel = false)
        ServiceFormEvent.CloseKeyEditor -> base.copy(editingKey = false)
        ServiceFormEvent.BeginBack -> base.copy(backInProgress = true)
        is ServiceFormEvent.FailBack -> base.copy(
            error = cleanServiceFormMessage(event.message),
            errorAttempt = if (base.errorAttempt == Int.MAX_VALUE) Int.MAX_VALUE else base.errorAttempt + 1,
            backInProgress = false,
        )
        ServiceFormEvent.CancelBack -> base.copy(backInProgress = false)
        ServiceFormEvent.ClearError -> base.copy(error = null)
        ServiceFormEvent.Reset, ServiceFormEvent.Close -> return ServiceFormStateDto()
    }
    return next.normalized()
}

/** Result of reading `status`/`testStatus`: absent or `null`, or a parsed status, or invalid. */
private sealed interface ParsedServiceTestStatus {
    data class Value(val status: ServiceTestStatusDto?) : ParsedServiceTestStatus
    data object Invalid : ParsedServiceTestStatus
}

/** `TestStatus` has no serde defaults: both `message` (string) and `failed` (bool) are required. */
private fun parseServiceTestStatusObject(value: JsonObject): ServiceTestStatusDto? {
    val message = value.stringField("message") ?: return null
    val failed = value.booleanField("failed") ?: return null
    return ServiceTestStatusDto(message = message, failed = failed)
}

private fun parseServiceTestStatusField(element: JsonElement?): ParsedServiceTestStatus {
    if (element == null || element is JsonNull) return ParsedServiceTestStatus.Value(null)
    val value = element as? JsonObject ?: return ParsedServiceTestStatus.Invalid
    val status = parseServiceTestStatusObject(value) ?: return ParsedServiceTestStatus.Invalid
    return ParsedServiceTestStatus.Value(status)
}

/**
 * Parses one event JSON object. `finishTest` accepts an optional `status`
 * (absent or `null` = cancellation; an object requires a string `message` and
 * a boolean `failed`); `failBack` requires a string `message`; the rest are
 * unit events. Unknown extra fields are ignored; unknown types, missing or
 * wrongly typed fields (`"true"`, `1`, ...) and malformed/non-object JSON
 * return `null`.
 */
internal fun parseServiceFormEvent(eventJson: String): ServiceFormEvent? {
    val obj = parseSettingsJsonObject(eventJson) ?: return null
    return when (obj.stringField("type")) {
        "beginTest" -> ServiceFormEvent.BeginTest
        "finishTest" -> {
            val status = when (val parsed = parseServiceTestStatusField(obj["status"])) {
                is ParsedServiceTestStatus.Value -> parsed.status
                ParsedServiceTestStatus.Invalid -> return null
            }
            ServiceFormEvent.FinishTest(status)
        }
        "clearTestStatus" -> ServiceFormEvent.ClearTestStatus
        "openModelPicker" -> ServiceFormEvent.OpenModelPicker
        "closeModelPicker" -> ServiceFormEvent.CloseModelPicker
        "openManualModel" -> ServiceFormEvent.OpenManualModel
        "closeManualModelToPicker" -> ServiceFormEvent.CloseManualModelToPicker
        "finishManualModel" -> ServiceFormEvent.FinishManualModel
        "openKeyEditor" -> ServiceFormEvent.OpenKeyEditor
        "closeKeyEditor" -> ServiceFormEvent.CloseKeyEditor
        "beginBack" -> ServiceFormEvent.BeginBack
        "failBack" -> ServiceFormEvent.FailBack(obj.stringField("message") ?: return null)
        "cancelBack" -> ServiceFormEvent.CancelBack
        "clearError" -> ServiceFormEvent.ClearError
        "reset" -> ServiceFormEvent.Reset
        "close" -> ServiceFormEvent.Close
        else -> null
    }
}

/**
 * Strictly decodes a saved snapshot.
 *
 * Blank input restores defaults. Non-object JSON, wrong field types (string
 * booleans/numbers, explicit `null` for non-nullable fields, arrays for
 * objects), negative/fractional/out-of-range `errorAttempt` and a `testStatus`
 * object missing `message`/`failed` return `null`. Unknown fields are ignored,
 * missing fields take defaults, and cross-field conflicts/blanks are repaired
 * by [normalized].
 */
internal fun decodeServiceFormState(savedJson: String): ServiceFormStateDto? {
    if (savedJson.isBlank()) return ServiceFormStateDto()
    val obj = parseSettingsJsonObject(savedJson) ?: return null
    val testing = obj.booleanFieldOrDefault("testing", false) ?: return null
    val testStatus = when (val parsed = parseServiceTestStatusField(obj["testStatus"])) {
        is ParsedServiceTestStatus.Value -> parsed.status
        ParsedServiceTestStatus.Invalid -> return null
    }
    val pickingModel = obj.booleanFieldOrDefault("pickingModel", false) ?: return null
    val editingModel = obj.booleanFieldOrDefault("editingModel", false) ?: return null
    val editingKey = obj.booleanFieldOrDefault("editingKey", false) ?: return null
    val error = when (val field = obj.optionalStringField("error")) {
        is OptionalStringField.Value -> field.value
        OptionalStringField.Invalid -> return null
    }
    val errorAttempt = obj.strictIntFieldOrDefault("errorAttempt", 0) ?: return null
    val backInProgress = obj.booleanFieldOrDefault("backInProgress", false) ?: return null
    return ServiceFormStateDto(
        testing = testing,
        testStatus = testStatus,
        pickingModel = pickingModel,
        editingModel = editingModel,
        editingKey = editingKey,
        error = error,
        errorAttempt = errorAttempt,
        backInProgress = backInProgress,
    ).normalized()
}
