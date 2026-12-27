package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * ChatViewModel text/identity fields owned by Rust (`chat_ui::chat_text_state`):
 * active conversation id/title, TTS voice name, third-party chat key and base
 * URL. Kotlin keeps saved-state/persistence side effects; Rust owns the values.
 */
@Serializable
data class ChatTextStateDto(
    val activeConversationId: String? = null,
    val currentConversationTitle: String? = null,
    val ttsVoiceName: String? = null,
    val thirdPartyChatKey: String? = null,
    val thirdPartyChatBaseUrl: String? = null,
)

internal val ChatTextJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatTextStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var handle: Long = 0L

    var state: ChatTextStateDto by mutableStateOf(ChatTextStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatTextStateController requires the Rust android_bridge library, but NativeCore.enabled is false"
        }
        val created = NativeCore.chatTextNew(restoreJson)
        check(created != 0L) { "NativeCore.chatTextNew returned an invalid handle (0)" }
        try {
            val snapshot = NativeCore.chatTextSnapshot(created)
                ?: error("NativeCore.chatTextSnapshot returned null for a fresh handle")
            state = ChatTextJson.decodeFromString(ChatTextStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatTextFree(created)
            throw failure
        }
        handle = created
    }

    val activeConversationId: String? get() = state.activeConversationId
    val currentConversationTitle: String? get() = state.currentConversationTitle
    val ttsVoiceName: String? get() = state.ttsVoiceName
    val thirdPartyChatKey: String? get() = state.thirdPartyChatKey
    val thirdPartyChatBaseUrl: String? get() = state.thirdPartyChatBaseUrl

    private fun set(eventType: String, value: String?) {
        val event = buildJsonObject {
            put("type", eventType)
            if (value == null) put("value", JsonNull) else put("value", value)
        }.toString()
        synchronized(lock) {
            val current = handle
            if (current == 0L) return
            val snapshot = NativeCore.chatTextDispatch(current, event) ?: return
            state = ChatTextJson.decodeFromString(ChatTextStateDto.serializer(), snapshot)
        }
    }

    fun setActiveConversationId(value: String?) = set("setActiveConversationId", value)
    fun setCurrentConversationTitle(value: String?) = set("setCurrentConversationTitle", value)
    fun setTtsVoiceName(value: String?) = set("setTtsVoiceName", value)
    fun setThirdPartyChatKey(value: String?) = set("setThirdPartyChatKey", value)
    fun setThirdPartyChatBaseUrl(value: String?) = set("setThirdPartyChatBaseUrl", value)

    override fun close() {
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) NativeCore.chatTextFree(current)
    }
}
