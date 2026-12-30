package com.simplechat.app.ui.settings

/**
 * Pure Kotlin settings feedback / deep-link marker state machine (formerly
 * Rust `chat_ui::settings_feedback_state`).
 *
 * Fields:
 * - `loadingWordsError` — last loading-words load/save error (`null` none;
 *   cleared on successful save);
 * - `speechError` — TTS engine/synthesis error shown on the voice page
 *   (`null` none; cleared when playback starts, read-aloud turns off, the
 *   voice page loads, or the user selects/previews/stops a voice);
 * - `deepLinkKey` — last handled deep-link marker (`root` / `image_api` /
 *   `api_profiles`; `rememberSaveable` through the controller Saver).
 *
 * The deep-link marker is seeded to the entry key when the controller is fresh
 * so the first composition never sees a mismatch and never resets a restored
 * page. `SettingsScreen`'s effect only navigates when a *later* entry key
 * differs from `deepLinkKey`. TTS/player, voice lists, loading-words lists/save
 * I/O and page rendering stay in Compose.
 */

internal const val SETTINGS_DEEP_LINK_ROOT = "root"
internal const val SETTINGS_DEEP_LINK_IMAGE_API = "image_api"
internal const val SETTINGS_DEEP_LINK_API_PROFILES = "api_profiles"

/** Whether [key] is one of the three accepted deep-link wire keys. */
internal fun isSettingsDeepLinkKey(key: String): Boolean =
    key == SETTINGS_DEEP_LINK_ROOT ||
        key == SETTINGS_DEEP_LINK_IMAGE_API ||
        key == SETTINGS_DEEP_LINK_API_PROFILES

/** One feedback intent (formerly `chat_ui::settings_feedback_state::SettingsFeedbackEvent`). */
internal sealed interface SettingsFeedbackEvent {
    data class FailLoadingWords(val message: String) : SettingsFeedbackEvent
    data object ClearLoadingWordsError : SettingsFeedbackEvent
    data class ShowSpeechError(val message: String) : SettingsFeedbackEvent
    data object ClearSpeechError : SettingsFeedbackEvent
    data class RememberDeepLink(val key: String) : SettingsFeedbackEvent
    data object Reset : SettingsFeedbackEvent
    data object Close : SettingsFeedbackEvent
}

private fun cleanFeedbackMessage(message: String?): String? =
    message?.takeIf { it.trim().isNotEmpty() }

/** Cleans blank error strings to `null`; non-blank messages are kept verbatim. */
internal fun SettingsFeedbackStateDto.normalized(): SettingsFeedbackStateDto = copy(
    loadingWordsError = cleanFeedbackMessage(loadingWordsError),
    speechError = cleanFeedbackMessage(speechError),
)

/** Invariants: no blank error strings and a known deep-link marker. */
internal fun SettingsFeedbackStateDto.invariantsHold(): Boolean =
    (loadingWordsError == null || loadingWordsError.trim().isNotEmpty()) &&
        (speechError == null || speechError.trim().isNotEmpty()) &&
        isSettingsDeepLinkKey(deepLinkKey)

/** Pure transition; blank failure messages clear, other fields stay independent. */
internal fun SettingsFeedbackStateDto.apply(event: SettingsFeedbackEvent): SettingsFeedbackStateDto {
    val base = normalized()
    val next = when (event) {
        is SettingsFeedbackEvent.FailLoadingWords -> base.copy(
            loadingWordsError = cleanFeedbackMessage(event.message),
        )
        SettingsFeedbackEvent.ClearLoadingWordsError -> base.copy(loadingWordsError = null)
        is SettingsFeedbackEvent.ShowSpeechError -> base.copy(
            speechError = cleanFeedbackMessage(event.message),
        )
        SettingsFeedbackEvent.ClearSpeechError -> base.copy(speechError = null)
        is SettingsFeedbackEvent.RememberDeepLink -> base.copy(
            deepLinkKey = if (isSettingsDeepLinkKey(event.key)) event.key else SETTINGS_DEEP_LINK_ROOT,
        )
        SettingsFeedbackEvent.Reset,
        SettingsFeedbackEvent.Close,
        -> return SettingsFeedbackStateDto()
    }
    return next.normalized()
}

/**
 * Parses one event JSON object:
 * `{"type":"failLoadingWords","message":"..."}`, `{"type":"clearLoadingWordsError"}`,
 * `{"type":"showSpeechError","message":"..."}`, `{"type":"clearSpeechError"}`,
 * `{"type":"rememberDeepLink","key":"root|image_api|api_profiles"}`,
 * `{"type":"reset"}` and `{"type":"close"}`. Missing/wrong-typed `message`,
 * missing/unknown `key`, unknown types, malformed JSON and non-object shapes
 * return `null`. Unknown fields on valid events are ignored.
 */
internal fun parseSettingsFeedbackEvent(eventJson: String): SettingsFeedbackEvent? {
    val obj = parseSettingsJsonObject(eventJson) ?: return null
    return when (obj.stringField("type")) {
        "failLoadingWords" -> SettingsFeedbackEvent.FailLoadingWords(
            obj.stringField("message") ?: return null,
        )
        "clearLoadingWordsError" -> SettingsFeedbackEvent.ClearLoadingWordsError
        "showSpeechError" -> SettingsFeedbackEvent.ShowSpeechError(
            obj.stringField("message") ?: return null,
        )
        "clearSpeechError" -> SettingsFeedbackEvent.ClearSpeechError
        "rememberDeepLink" -> {
            val key = obj.stringField("key") ?: return null
            if (!isSettingsDeepLinkKey(key)) return null
            SettingsFeedbackEvent.RememberDeepLink(key)
        }
        "reset" -> SettingsFeedbackEvent.Reset
        "close" -> SettingsFeedbackEvent.Close
        else -> null
    }
}

/**
 * Decodes a saved snapshot. Blank input restores defaults; wrong field types,
 * unknown deep-link keys and non-object JSON return `null`. Unknown fields are
 * ignored, missing fields take defaults, and blank error strings are cleaned.
 */
internal fun decodeSettingsFeedbackState(savedJson: String): SettingsFeedbackStateDto? {
    if (savedJson.trim().isEmpty()) return SettingsFeedbackStateDto()
    val obj = parseSettingsJsonObject(savedJson) ?: return null
    val loadingWordsError = when (val field = obj.optionalStringField("loadingWordsError")) {
        is OptionalStringField.Value -> field.value
        OptionalStringField.Invalid -> return null
    }
    val speechError = when (val field = obj.optionalStringField("speechError")) {
        is OptionalStringField.Value -> field.value
        OptionalStringField.Invalid -> return null
    }
    val deepLinkKey = obj.stringFieldOrDefault("deepLinkKey", SETTINGS_DEEP_LINK_ROOT) ?: return null
    if (!isSettingsDeepLinkKey(deepLinkKey)) return null
    return SettingsFeedbackStateDto(
        loadingWordsError = loadingWordsError,
        speechError = speechError,
        deepLinkKey = deepLinkKey,
    ).normalized()
}
