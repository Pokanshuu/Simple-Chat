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
 * ChatViewModel transient usage/optimistic-search state owned by Rust
 * (`chat_ui::chat_transient_state`): last request usage numbers and the
 * pending web-search switch intent. Kotlin still computes merges and writes
 * DataStore; Rust owns the stored snapshot.
 */
@Serializable
data class ChatTransientStateDto(
    val usagePromptTokens: Int? = null,
    val usageCompletionTokens: Int? = null,
    val usageCacheHitTokens: Int? = null,
    val pendingSearchSwitchProfileId: String? = null,
    val pendingSearchSwitchEnabled: Boolean = false,
    val pendingSearchSwitchWriteId: String? = null,
)

internal val ChatTransientJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatTransientStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var handle: Long = 0L

    var state: ChatTransientStateDto by mutableStateOf(ChatTransientStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatTransientStateController requires the Rust android_bridge library, but NativeCore.enabled is false"
        }
        val created = NativeCore.chatTransientNew(restoreJson)
        check(created != 0L) { "NativeCore.chatTransientNew returned an invalid handle (0)" }
        try {
            val snapshot = NativeCore.chatTransientSnapshot(created)
                ?: error("NativeCore.chatTransientSnapshot returned null for a fresh handle")
            state = ChatTransientJson.decodeFromString(ChatTransientStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatTransientFree(created)
            throw failure
        }
        handle = created
    }

    val usagePromptTokens: Int? get() = state.usagePromptTokens
    val usageCompletionTokens: Int? get() = state.usageCompletionTokens
    val usageCacheHitTokens: Int? get() = state.usageCacheHitTokens
    val pendingSearchSwitchProfileId: String? get() = state.pendingSearchSwitchProfileId
    val pendingSearchSwitchEnabled: Boolean get() = state.pendingSearchSwitchEnabled
    val pendingSearchSwitchWriteId: String? get() = state.pendingSearchSwitchWriteId

    private fun dispatch(eventJson: String): ChatTransientStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) return@synchronized null
        val snapshot = NativeCore.chatTransientDispatch(current, eventJson) ?: return@synchronized null
        val next = ChatTransientJson.decodeFromString(ChatTransientStateDto.serializer(), snapshot)
        state = next
        next
    }

    fun setUsage(promptTokens: Int, completionTokens: Int, cacheHitTokens: Int?) {
        val event = buildJsonObject {
            put("type", "setUsage")
            put("promptTokens", promptTokens)
            put("completionTokens", completionTokens)
            if (cacheHitTokens == null) put("cacheHitTokens", JsonNull) else put("cacheHitTokens", cacheHitTokens)
        }.toString()
        dispatch(event)
    }

    fun clearUsage() {
        dispatch(buildJsonObject { put("type", "clearUsage") }.toString())
    }

    fun setPendingSearchSwitch(profileId: String, enabled: Boolean, writeId: String) {
        dispatch(
            buildJsonObject {
                put("type", "setPendingSearchSwitch")
                put("profileId", profileId)
                put("enabled", enabled)
                put("writeId", writeId)
            }.toString(),
        )
    }

    fun clearPendingSearchSwitch() {
        dispatch(buildJsonObject { put("type", "clearPendingSearchSwitch") }.toString())
    }

    override fun close() {
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) NativeCore.chatTransientFree(current)
    }
}
