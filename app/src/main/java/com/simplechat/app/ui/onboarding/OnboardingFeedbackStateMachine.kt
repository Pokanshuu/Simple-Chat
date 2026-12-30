package com.simplechat.app.ui.onboarding

import com.simplechat.app.ui.settings.OptionalStringField
import com.simplechat.app.ui.settings.booleanFieldOrDefault
import com.simplechat.app.ui.settings.optionalStringField
import com.simplechat.app.ui.settings.parseSettingsJsonObject
import com.simplechat.app.ui.settings.stringField

/**
 * Pure Kotlin onboarding async feedback (formerly Rust
 * `chat_ui::onboarding_feedback`).
 *
 * Fields:
 * - `busy` — key verification / backup file reading / import is in flight
 *   (disables Back and wizard actions, shows verifying/reading state);
 * - `error` — local key-format validation message, rejected-key message or
 *   import error shown on the wizard (blank clears).
 *
 * The actual network call, file picker/staging, import progress flow,
 * temporary `pendingFile` asset, localized message strings and rendering stay
 * in Compose / `ChatApi` / `ChatRepository`.
 *
 * Wire contract (locked by the former Rust tests):
 * - default: `{"busy":false,"error":null}`;
 * - events: `begin` (busy=true, error=null), `finish{error?}` (busy=false; only
 *   a non-blank error sets the message, omitted/null/blank keeps the existing
 *   message), `failLocal{message}` (sets error without touching busy; blank
 *   clears), `clearError`, `cancel` (busy=false, keeps error), `reset`,
 *   `close`;
 * - unknown event fields are ignored; wrong types (`7`, `false`, `"true"`),
 *   missing required fields, unknown types and malformed/non-object JSON are
 *   rejected (`null`);
 * - restore rejects non-object JSON and wrong types (string booleans/numbers,
 *   explicit `null` for `busy`, a number/boolean for `error`), ignores unknown
 *   fields, defaults missing fields and cleans blank messages to `null`.
 */

/** One onboarding-feedback intent (formerly `chat_ui::onboarding_feedback::OnboardingFeedbackEvent`). */
internal sealed interface OnboardingFeedbackEvent {
    data object Begin : OnboardingFeedbackEvent
    data class Finish(val error: String? = null) : OnboardingFeedbackEvent
    data class FailLocal(val message: String) : OnboardingFeedbackEvent
    data object ClearError : OnboardingFeedbackEvent
    data object Cancel : OnboardingFeedbackEvent
    data object Reset : OnboardingFeedbackEvent
    data object Close : OnboardingFeedbackEvent
}

private fun cleanFeedbackMessage(message: String?): String? =
    message?.takeIf { it.trim().isNotEmpty() }

/** Only blank messages are cleaned; `busy` is an independent boolean. */
internal fun OnboardingFeedbackStateDto.normalized(): OnboardingFeedbackStateDto =
    copy(error = cleanFeedbackMessage(error))

/** `error` is either `null` or non-blank. */
internal fun OnboardingFeedbackStateDto.invariantsHold(): Boolean =
    error == null || error.trim().isNotEmpty()

/**
 * Pure transition:
 * - `begin`: busy=true, error=null (a new attempt clears the previous message);
 * - `finish`: busy=false; a non-blank error sets the message, omitted/blank
 *   keeps the existing message (old `finally { busy = false }` semantics);
 * - `failLocal`: sets error (blank clears) and never touches busy;
 * - `clearError`: clears only the message;
 * - `cancel`: busy=false, keeps any error (cancelling the import-mode dialog);
 * - `reset`/`close`: both back to defaults.
 */
internal fun OnboardingFeedbackStateDto.apply(event: OnboardingFeedbackEvent): OnboardingFeedbackStateDto {
    val base = normalized()
    val next = when (event) {
        OnboardingFeedbackEvent.Begin -> base.copy(busy = true, error = null)
        is OnboardingFeedbackEvent.Finish -> {
            val error = cleanFeedbackMessage(event.error)
            base.copy(busy = false, error = error ?: base.error)
        }
        is OnboardingFeedbackEvent.FailLocal -> base.copy(error = cleanFeedbackMessage(event.message))
        OnboardingFeedbackEvent.ClearError -> base.copy(error = null)
        OnboardingFeedbackEvent.Cancel -> base.copy(busy = false)
        OnboardingFeedbackEvent.Reset, OnboardingFeedbackEvent.Close -> return OnboardingFeedbackStateDto()
    }
    return next.normalized()
}

/**
 * Parses one event JSON object. `finish` accepts an optional string or `null`
 * `error`; `failLocal` requires a string `message`; the rest are unit events.
 * Unknown extra fields are ignored; wrong types, missing required fields,
 * unknown types and malformed/non-object JSON return `null`.
 */
internal fun parseOnboardingFeedbackEvent(eventJson: String): OnboardingFeedbackEvent? {
    val obj = parseSettingsJsonObject(eventJson) ?: return null
    return when (obj.stringField("type")) {
        "begin" -> OnboardingFeedbackEvent.Begin
        "finish" -> {
            val error = when (val field = obj.optionalStringField("error")) {
                is OptionalStringField.Value -> field.value
                OptionalStringField.Invalid -> return null
            }
            OnboardingFeedbackEvent.Finish(error)
        }
        "failLocal" -> OnboardingFeedbackEvent.FailLocal(obj.stringField("message") ?: return null)
        "clearError" -> OnboardingFeedbackEvent.ClearError
        "cancel" -> OnboardingFeedbackEvent.Cancel
        "reset" -> OnboardingFeedbackEvent.Reset
        "close" -> OnboardingFeedbackEvent.Close
        else -> null
    }
}

/**
 * Strictly decodes a saved snapshot.
 *
 * Blank input restores defaults. Non-object JSON, wrong field types (string
 * booleans/numbers, explicit `null` for `busy`, a number/boolean/array for
 * `error`) return `null`. Unknown fields are ignored, missing fields take
 * defaults and blank messages are cleaned to `null`.
 */
internal fun decodeOnboardingFeedbackState(savedJson: String): OnboardingFeedbackStateDto? {
    if (savedJson.isBlank()) return OnboardingFeedbackStateDto()
    val obj = parseSettingsJsonObject(savedJson) ?: return null
    val busy = obj.booleanFieldOrDefault("busy", false) ?: return null
    val error = when (val field = obj.optionalStringField("error")) {
        is OptionalStringField.Value -> field.value
        OptionalStringField.Invalid -> return null
    }
    return OnboardingFeedbackStateDto(busy = busy, error = error).normalized()
}
