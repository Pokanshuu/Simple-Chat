package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import com.simplechat.app.net.DeepSeekAsr
import com.simplechat.app.net.DeepSeekTts
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Official TTS/ASR API-key snapshots owned by Rust
 * (`chat_ui::chat_voice_keys_state`). Kotlin still decides availability from
 * provider/endpoint/key and wraps the stored key back into
 * `DeepSeekTts.Config` / `DeepSeekAsr.Config` for the speech layer.
 */
@Serializable
data class ChatVoiceKeysStateDto(
    val officialTtsApiKey: String? = null,
    val officialAsrApiKey: String? = null,
)

internal val ChatVoiceKeysJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatVoiceKeysStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var handle: Long = 0L

    var state: ChatVoiceKeysStateDto by mutableStateOf(ChatVoiceKeysStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatVoiceKeysStateController requires the Rust android_bridge library, but NativeCore.enabled is false"
        }
        val created = NativeCore.chatVoiceNew(restoreJson)
        check(created != 0L) { "NativeCore.chatVoiceNew returned an invalid handle (0)" }
        try {
            val snapshot = NativeCore.chatVoiceSnapshot(created)
                ?: error("NativeCore.chatVoiceSnapshot returned null for a fresh handle")
            state = ChatVoiceKeysJson.decodeFromString(ChatVoiceKeysStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatVoiceFree(created)
            throw failure
        }
        handle = created
    }

    val officialTts: DeepSeekTts.Config?
        get() = state.officialTtsApiKey?.let { DeepSeekTts.Config(it) }

    internal val officialAsr: DeepSeekAsr.Config?
        get() = state.officialAsrApiKey?.let { DeepSeekAsr.Config(it) }

    private fun set(eventType: String, value: String?) {
        val event = buildJsonObject {
            put("type", eventType)
            if (value == null) put("value", JsonNull) else put("value", value)
        }.toString()
        synchronized(lock) {
            val current = handle
            if (current == 0L) return
            val snapshot = NativeCore.chatVoiceDispatch(current, event) ?: return
            state = ChatVoiceKeysJson.decodeFromString(ChatVoiceKeysStateDto.serializer(), snapshot)
        }
    }

    fun setOfficialTts(config: DeepSeekTts.Config?) = set("setOfficialTtsApiKey", config?.apiKey)
    internal fun setOfficialAsr(config: DeepSeekAsr.Config?) = set("setOfficialAsrApiKey", config?.apiKey)

    override fun close() {
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) NativeCore.chatVoiceFree(current)
    }
}
