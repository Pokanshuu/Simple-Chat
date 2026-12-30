package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** Snapshot of the settings loading-words / speech errors and deep-link marker. */
@Serializable
data class SettingsFeedbackStateDto(
    val loadingWordsError: String? = null,
    val speechError: String? = null,
    val deepLinkKey: String = SETTINGS_DEEP_LINK_ROOT,
)

internal val SettingsFeedbackStateJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/** Coerces an entry deep-link flag to one of the three accepted wire keys. */
internal fun deepLinkKeyWire(key: String): String = when (key) {
    SETTINGS_DEEP_LINK_IMAGE_API, SETTINGS_DEEP_LINK_API_PROFILES -> key
    else -> SETTINGS_DEEP_LINK_ROOT
}

/**
 * Compose-facing holder for settings feedback/navigation state.
 *
 * The state machine lives in Kotlin (`SettingsFeedbackStateMachine.kt`): the
 * controller owns the loading-words error banner, speech/TTS error banner and
 * the `rememberSaveable` deep-link marker. TTS/player, voice lists,
 * loading-words list/save I/O, navigation stack and page UI remain with
 * Compose.
 *
 * Deep-link first-frame safety: a *fresh* controller seeds [deepLinkKey] from
 * [initialDeepLinkKey] (unknown values coerce to `root`), so the initial
 * `LaunchedEffect(deepLinkKey)` comparison in `SettingsScreen` finds equal keys
 * and never navigates on the first composition. A restored snapshot (including
 * corrupt input, which falls back to defaults) always wins over
 * [initialDeepLinkKey]; only a later change of the entry key navigates.
 *
 * The controller keeps no native handle; [close] is a pure Kotlin lifecycle
 * flag that clears the state like the old handle release did.
 */
internal class SettingsFeedbackStateController(
    initialDeepLinkKey: String = SETTINGS_DEEP_LINK_ROOT,
    restoreJson: String? = null,
) : Closeable {
    /** Latest snapshot. */
    var state: SettingsFeedbackStateDto by mutableStateOf(
        if (restoreJson == null) {
            val initial = deepLinkKeyWire(initialDeepLinkKey)
            if (initial == SETTINGS_DEEP_LINK_ROOT) {
                SettingsFeedbackStateDto()
            } else {
                SettingsFeedbackStateDto(deepLinkKey = initial)
            }
        } else {
            decodeSettingsFeedbackState(restoreJson) ?: SettingsFeedbackStateDto()
        },
    )
        private set

    private var isClosed = false

    val closed: Boolean get() = isClosed

    val loadingWordsError: String? get() = state.loadingWordsError
    val speechError: String? get() = state.speechError
    val deepLinkKey: String get() = state.deepLinkKey

    /**
     * Applies one JSON event (`failLoadingWords` / `clearLoadingWordsError` /
     * `showSpeechError` / `clearSpeechError` / `rememberDeepLink` / `reset` /
     * `close`) and publishes the result. Malformed events return `null` without
     * changing [state].
     */
    fun dispatch(eventJson: String): SettingsFeedbackStateDto? {
        if (isClosed) return null
        val event = parseSettingsFeedbackEvent(eventJson) ?: return null
        return publish(event)
    }

    private fun publish(event: SettingsFeedbackEvent): SettingsFeedbackStateDto? {
        if (isClosed) return null
        val next = state.apply(event)
        state = next
        return next
    }

    /** Loading-words load/save failed with [message] (blank clears). */
    fun failLoadingWords(message: String): SettingsFeedbackStateDto? =
        publish(SettingsFeedbackEvent.FailLoadingWords(message))

    /** Loading-words save succeeded: clear only its error banner. */
    fun clearLoadingWordsError(): SettingsFeedbackStateDto? =
        publish(SettingsFeedbackEvent.ClearLoadingWordsError)

    /** TTS engine/synthesis failed with [message] (blank clears). */
    fun showSpeechError(message: String): SettingsFeedbackStateDto? =
        publish(SettingsFeedbackEvent.ShowSpeechError(message))

    /** Playback started / read-aloud off / voice selected, previewed or stopped. */
    fun clearSpeechError(): SettingsFeedbackStateDto? =
        publish(SettingsFeedbackEvent.ClearSpeechError)

    /** Record the deep link key already handled (root/image_api/api_profiles). */
    fun rememberDeepLink(key: String): SettingsFeedbackStateDto? =
        publish(SettingsFeedbackEvent.RememberDeepLink(deepLinkKeyWire(key)))

    fun reset(): SettingsFeedbackStateDto? = publish(SettingsFeedbackEvent.Reset)

    fun saveJson(): String = SettingsFeedbackStateJson.encodeToString(SettingsFeedbackStateDto.serializer(), state)

    /** Stops accepting events and clears the state. Idempotent. */
    override fun close() {
        isClosed = true
        state = SettingsFeedbackStateDto()
    }

    companion object {
        fun restore(savedJson: String?): SettingsFeedbackStateController =
            SettingsFeedbackStateController(restoreJson = savedJson)

        val saver: Saver<SettingsFeedbackStateController, String> = Saver(
            save = { it.saveJson() },
            restore = { SettingsFeedbackStateController.restore(it) },
        )
    }
}
