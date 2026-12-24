package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/** Rust snapshot for `chat_ui::settings_feedback_state`. */
@Serializable
data class SettingsFeedbackStateDto(
    val loadingWordsError: String? = null,
    val speechError: String? = null,
    val deepLinkKey: String = "root",
)

internal val SettingsFeedbackStateJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

internal fun deepLinkKeyWire(key: String): String = when (key) {
    "image_api", "api_profiles" -> key
    else -> "root"
}

/**
 * Compose-facing wrapper around Rust settings feedback/navigation state
 * (`chat_ui::settings_feedback_state`, the 36th stateful UI registry).
 *
 * Rust owns the loading-words error banner, speech/TTS error banner and the
 * rememberSaveable deep-link marker; TTS/player, voice lists, loading-words
 * list/save I/O, navigation stack and page UI remain with Compose.
 */
internal class SettingsFeedbackStateController(
    initialDeepLinkKey: String = "root",
    restoreJson: String? = null,
) : Closeable {
    private val lock = Any()

    private var handle: Long = 0L

    var state: SettingsFeedbackStateDto by mutableStateOf(SettingsFeedbackStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "SettingsFeedbackStateController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Settings feedback state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.settingsFeedbackStateNew(restoreJson)
        check(created != 0L) {
            "NativeCore.settingsFeedbackStateNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.settingsFeedbackStateSnapshot(created)
                ?: error("NativeCore.settingsFeedbackStateSnapshot returned null for a fresh handle")
            state = SettingsFeedbackStateJson.decodeFromString(SettingsFeedbackStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.settingsFeedbackStateFree(created)
            throw failure
        }
        handle = created
        if (restoreJson == null) {
            val initial = deepLinkKeyWire(initialDeepLinkKey)
            if (initial != "root") rememberDeepLink(initial)
        }
    }

    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val loadingWordsError: String? get() = state.loadingWordsError
    val speechError: String? get() = state.speechError
    val deepLinkKey: String get() = state.deepLinkKey

    fun dispatch(eventJson: String): SettingsFeedbackStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.settingsFeedbackStateDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = SettingsFeedbackStateJson.decodeFromString(SettingsFeedbackStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    private fun messageEvent(type: String, message: String): SettingsFeedbackStateDto? = dispatch(
        buildJsonObject {
            put("type", type)
            put("message", message)
        }.toString(),
    )

    /** Loading-words load/save failed with [message] (blank clears). */
    fun failLoadingWords(message: String): SettingsFeedbackStateDto? =
        messageEvent("failLoadingWords", message)

    /** Loading-words save succeeded: clear only its error banner. */
    fun clearLoadingWordsError(): SettingsFeedbackStateDto? = dispatch("""{"type":"clearLoadingWordsError"}""")

    /** TTS engine/synthesis failed with [message] (blank clears). */
    fun showSpeechError(message: String): SettingsFeedbackStateDto? =
        messageEvent("showSpeechError", message)

    /** Playback started / read-aloud off / voice selected, previewed or stopped. */
    fun clearSpeechError(): SettingsFeedbackStateDto? = dispatch("""{"type":"clearSpeechError"}""")

    /** Record the deep link key already handled (root/image_api/api_profiles). */
    fun rememberDeepLink(key: String): SettingsFeedbackStateDto? = dispatch(
        buildJsonObject {
            put("type", "rememberDeepLink")
            put("key", deepLinkKeyWire(key))
        }.toString(),
    )

    fun reset(): SettingsFeedbackStateDto? = dispatch("""{"type":"reset"}""")

    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.settingsFeedbackStateSnapshot(current) else null
        snapshot ?: SettingsFeedbackStateJson.encodeToString(SettingsFeedbackStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = SettingsFeedbackStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.settingsFeedbackStateFree(current)
        }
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
