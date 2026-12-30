package com.simplechat.app.ui.settings

/**
 * Pure Kotlin API connection-test / service-save feedback state machine
 * (formerly Rust `chat_ui::settings_api_state`).
 *
 * Fields:
 * - `testing` — an API "test connection" request is in flight;
 * - `testResult` — the last test message (only when the profile/endpoint still
 *   matches at completion);
 * - `profileError` — a profile mutation or test exception message;
 * - `savingService` — a service page (Search/Files/Image API) is auto-saving,
 *   which blocks Back/navigation while in flight.
 *
 * The network call, store mutation, profile-staleness checks, coroutine
 * lifecycle, result formatting and rendering stay in Compose / `ChatApi` /
 * `SettingsStore`.
 */

/** One API feedback intent (formerly `chat_ui::settings_api_state::SettingsApiEvent`). */
internal sealed interface SettingsApiEvent {
    data object BeginTest : SettingsApiEvent
    data class FinishTest(val result: String? = null, val error: String? = null) : SettingsApiEvent
    data class FailProfile(val message: String) : SettingsApiEvent
    data object ClearProfileError : SettingsApiEvent
    data object ClearTestResult : SettingsApiEvent
    data object ClearFeedback : SettingsApiEvent
    data class SetSaving(val value: Boolean) : SettingsApiEvent
    data object Reset : SettingsApiEvent
    data object Close : SettingsApiEvent
}

private fun cleanApiMessage(message: String?): String? =
    message?.takeIf { it.trim().isNotEmpty() }

/** Cleans blank messages to `null`; non-blank messages are kept verbatim. */
internal fun SettingsApiStateDto.normalized(): SettingsApiStateDto = copy(
    testResult = cleanApiMessage(testResult),
    profileError = cleanApiMessage(profileError),
)

/** All flag combinations are legal; messages must be `null` or non-blank. */
internal fun SettingsApiStateDto.invariantsHold(): Boolean =
    (testResult == null || testResult.trim().isNotEmpty()) &&
        (profileError == null || profileError.trim().isNotEmpty())

/**
 * Pure transition mirroring the old assignments:
 * - `beginTest`: `testing = true`, `testResult = null`, `profileError` kept;
 * - `finishTest`: `testing = false`; a non-blank result/error sets the
 *   respective message, omitted/blank leaves it untouched (so a second finish
 *   or cancellation only clears the in-flight flag);
 * - `failProfile`: sets `profileError` (blank clears);
 * - clear events clear only their target; `setSaving` is independent;
 * - reset/close clear everything.
 */
internal fun SettingsApiStateDto.apply(event: SettingsApiEvent): SettingsApiStateDto {
    val base = normalized()
    val next = when (event) {
        SettingsApiEvent.BeginTest -> base.copy(testing = true, testResult = null)
        is SettingsApiEvent.FinishTest -> {
            var finished = base.copy(testing = false)
            cleanApiMessage(event.result)?.let { finished = finished.copy(testResult = it) }
            cleanApiMessage(event.error)?.let { finished = finished.copy(profileError = it) }
            finished
        }
        is SettingsApiEvent.FailProfile -> base.copy(profileError = cleanApiMessage(event.message))
        SettingsApiEvent.ClearProfileError -> base.copy(profileError = null)
        SettingsApiEvent.ClearTestResult -> base.copy(testResult = null)
        SettingsApiEvent.ClearFeedback -> base.copy(testResult = null, profileError = null)
        is SettingsApiEvent.SetSaving -> base.copy(savingService = event.value)
        SettingsApiEvent.Reset,
        SettingsApiEvent.Close,
        -> return SettingsApiStateDto()
    }
    return next.normalized()
}

/**
 * Parses one event JSON object. `finishTest` accepts optional string or null
 * `result`/`error`; `failProfile` requires a string `message`; `setSaving`
 * requires a boolean `value`; the rest are unit events. Unknown fields are
 * ignored; wrong types/missing required fields/unknown types/malformed JSON
 * return `null`.
 */
internal fun parseSettingsApiEvent(eventJson: String): SettingsApiEvent? {
    val obj = parseSettingsJsonObject(eventJson) ?: return null
    return when (obj.stringField("type")) {
        "beginTest" -> SettingsApiEvent.BeginTest
        "finishTest" -> {
            val result = when (val field = obj.optionalStringField("result")) {
                is OptionalStringField.Value -> field.value
                OptionalStringField.Invalid -> return null
            }
            val error = when (val field = obj.optionalStringField("error")) {
                is OptionalStringField.Value -> field.value
                OptionalStringField.Invalid -> return null
            }
            SettingsApiEvent.FinishTest(result = result, error = error)
        }
        "failProfile" -> SettingsApiEvent.FailProfile(obj.stringField("message") ?: return null)
        "clearProfileError" -> SettingsApiEvent.ClearProfileError
        "clearTestResult" -> SettingsApiEvent.ClearTestResult
        "clearFeedback" -> SettingsApiEvent.ClearFeedback
        "setSaving" -> SettingsApiEvent.SetSaving(obj.booleanField("value") ?: return null)
        "reset" -> SettingsApiEvent.Reset
        "close" -> SettingsApiEvent.Close
        else -> null
    }
}

/**
 * Decodes a saved snapshot. Blank input restores defaults; wrong field types
 * and non-object JSON return `null`. Unknown fields are ignored, missing
 * fields take defaults and blank messages are cleaned to `null`.
 */
internal fun decodeSettingsApiState(savedJson: String): SettingsApiStateDto? {
    if (savedJson.trim().isEmpty()) return SettingsApiStateDto()
    val obj = parseSettingsJsonObject(savedJson) ?: return null
    val testing = obj.booleanFieldOrDefault("testing", false) ?: return null
    val testResult = when (val field = obj.optionalStringField("testResult")) {
        is OptionalStringField.Value -> field.value
        OptionalStringField.Invalid -> return null
    }
    val profileError = when (val field = obj.optionalStringField("profileError")) {
        is OptionalStringField.Value -> field.value
        OptionalStringField.Invalid -> return null
    }
    val savingService = obj.booleanFieldOrDefault("savingService", false) ?: return null
    return SettingsApiStateDto(
        testing = testing,
        testResult = testResult,
        profileError = profileError,
        savingService = savingService,
    ).normalized()
}
