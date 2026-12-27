package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.VoiceApiConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

@Serializable
data class VoiceApiConfigDto(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val reuseChatKey: Boolean = true,
    val apiKeyEncrypted: String = "",
    val adapter: String = "OPENAI_TTS",
    val voices: List<String> = emptyList(),
    val customVoices: List<String> = emptyList(),
    val voiceLabels: Map<String, String> = emptyMap(),
    val model: String = "tts-1",
)

@Serializable
data class ChatThirdPartyVoiceStateDto(val thirdPartyVoiceApi: VoiceApiConfigDto? = null)

@Serializable
private data class SetThirdPartyVoiceEvent(val type: String = "setThirdPartyVoiceApi", val config: VoiceApiConfigDto)

/**
 * Third-party voice API config snapshot owned by Rust
 * (`chat_ui::chat_third_party_voice_state`). Kotlin persists encrypted config
 * and speaks to endpoints; Rust owns the snapshot/defaults/normalization.
 */
internal val ChatThirdPartyVoiceJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatThirdPartyVoiceStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var handle: Long = 0L

    var state: ChatThirdPartyVoiceStateDto by mutableStateOf(ChatThirdPartyVoiceStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatThirdPartyVoiceStateController requires the Rust android_bridge library, but NativeCore.enabled is false"
        }
        val created = NativeCore.chatThirdPartyVoiceNew(restoreJson)
        check(created != 0L) { "NativeCore.chatThirdPartyVoiceNew returned an invalid handle (0)" }
        try {
            val snapshot = NativeCore.chatThirdPartyVoiceSnapshot(created)
                ?: error("NativeCore.chatThirdPartyVoiceSnapshot returned null for a fresh handle")
            state = ChatThirdPartyVoiceJson.decodeFromString(ChatThirdPartyVoiceStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatThirdPartyVoiceFree(created)
            throw failure
        }
        handle = created
    }

    val thirdPartyVoiceApi: VoiceApiConfig?
        get() = state.thirdPartyVoiceApi?.let { dto ->
            VoiceApiConfig(
                enabled = dto.enabled,
                baseUrl = dto.baseUrl,
                reuseChatKey = dto.reuseChatKey,
                apiKeyEncrypted = dto.apiKeyEncrypted,
                adapter = dto.adapter,
                voices = dto.voices,
                customVoices = dto.customVoices,
                voiceLabels = dto.voiceLabels,
                model = dto.model,
            )
        }

    private fun dispatch(eventJson: String): ChatThirdPartyVoiceStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) return@synchronized null
        val snapshot = NativeCore.chatThirdPartyVoiceDispatch(current, eventJson) ?: return@synchronized null
        val next = ChatThirdPartyVoiceJson.decodeFromString(ChatThirdPartyVoiceStateDto.serializer(), snapshot)
        state = next
        next
    }

    fun setThirdPartyVoiceApi(value: VoiceApiConfig?) {
        if (value == null) {
            dispatch(buildJsonObject { put("type", "clearThirdPartyVoiceApi") }.toString())
        } else {
            val dto = VoiceApiConfigDto(
                enabled = value.enabled,
                baseUrl = value.baseUrl,
                reuseChatKey = value.reuseChatKey,
                apiKeyEncrypted = value.apiKeyEncrypted,
                adapter = value.adapter,
                voices = value.voices,
                customVoices = value.customVoices,
                voiceLabels = value.voiceLabels,
                model = value.model,
            )
            dispatch(ChatThirdPartyVoiceJson.encodeToString(SetThirdPartyVoiceEvent(config = dto)))
        }
    }

    override fun close() {
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) NativeCore.chatThirdPartyVoiceFree(current)
    }
}
