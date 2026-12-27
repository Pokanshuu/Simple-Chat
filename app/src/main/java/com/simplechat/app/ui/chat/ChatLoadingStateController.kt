package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Chat loading-word indicator state owned by Rust (`chat_ui::chat_loading_state`):
 * `loadingMessageId` + `loadingPhrase` pair and `loadingWordsUseThemeColor`.
 * Kotlin only picks/localizes the phrase and renders it; no duplicate Compose
 * state remains in ChatViewModel.
 */
@Serializable
data class ChatLoadingStateDto(
    val loadingMessageId: String? = null,
    val loadingPhrase: String? = null,
    val loadingWordsUseThemeColor: Boolean = true,
)

internal val ChatLoadingJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatLoadingStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var handle: Long = 0L

    var state: ChatLoadingStateDto by mutableStateOf(ChatLoadingStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatLoadingStateController requires the Rust android_bridge library, but NativeCore.enabled is false"
        }
        val created = NativeCore.chatLoadingNew(restoreJson)
        check(created != 0L) { "NativeCore.chatLoadingNew returned an invalid handle (0)" }
        try {
            val snapshot = NativeCore.chatLoadingSnapshot(created)
                ?: error("NativeCore.chatLoadingSnapshot returned null for a fresh handle")
            state = ChatLoadingJson.decodeFromString(ChatLoadingStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatLoadingFree(created)
            throw failure
        }
        handle = created
    }

    val loadingMessageId: String? get() = state.loadingMessageId
    val loadingPhrase: String? get() = state.loadingPhrase
    val loadingWordsUseThemeColor: Boolean get() = state.loadingWordsUseThemeColor

    private fun dispatch(eventJson: String): ChatLoadingStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) return@synchronized null
        val snapshot = NativeCore.chatLoadingDispatch(current, eventJson) ?: return@synchronized null
        val next = ChatLoadingJson.decodeFromString(ChatLoadingStateDto.serializer(), snapshot)
        state = next
        next
    }

    fun showLoading(messageId: String, phrase: String) {
        dispatch(
            buildJsonObject {
                put("type", "showLoading")
                put("messageId", messageId)
                put("phrase", phrase)
            }.toString(),
        )
    }

    fun clearLoading() {
        dispatch(buildJsonObject { put("type", "clearLoading") }.toString())
    }

    fun setLoadingWordsUseThemeColor(value: Boolean) {
        dispatch(buildJsonObject { put("type", "setLoadingWordsUseThemeColor"); put("value", value) }.toString())
    }

    override fun close() {
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) NativeCore.chatLoadingFree(current)
    }
}
