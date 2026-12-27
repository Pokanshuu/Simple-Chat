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
 * ChatViewModel scalar runtime flags owned by Rust (`chat_ui::chat_runtime_state`):
 * pathRevision, switching, compacting, compactionStatus, isStreaming,
 * refreshingModels. Kotlin only performs the surrounding side effects and
 * publishes the snapshot; no duplicate Compose state remains.
 */
@Serializable
data class ChatRuntimeStateDto(
    val pathRevision: Int = 0,
    val switching: Boolean = false,
    val compacting: Boolean = false,
    val compactionStatus: String? = null,
    val isStreaming: Boolean = false,
    val refreshingModels: Boolean = false,
)

internal val ChatRuntimeJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatRuntimeStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var handle: Long = 0L

    var state: ChatRuntimeStateDto by mutableStateOf(ChatRuntimeStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatRuntimeStateController requires the Rust android_bridge library, but NativeCore.enabled is false"
        }
        val created = NativeCore.chatRuntimeNew(restoreJson)
        check(created != 0L) { "NativeCore.chatRuntimeNew returned an invalid handle (0)" }
        try {
            val snapshot = NativeCore.chatRuntimeSnapshot(created)
                ?: error("NativeCore.chatRuntimeSnapshot returned null for a fresh handle")
            state = ChatRuntimeJson.decodeFromString(ChatRuntimeStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatRuntimeFree(created)
            throw failure
        }
        handle = created
    }

    val pathRevision: Int get() = state.pathRevision
    val switching: Boolean get() = state.switching
    val compacting: Boolean get() = state.compacting
    val compactionStatus: String? get() = state.compactionStatus
    val isStreaming: Boolean get() = state.isStreaming
    val refreshingModels: Boolean get() = state.refreshingModels

    private fun dispatch(eventJson: String): ChatRuntimeStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) return@synchronized null
        val snapshot = NativeCore.chatRuntimeDispatch(current, eventJson) ?: return@synchronized null
        val next = ChatRuntimeJson.decodeFromString(ChatRuntimeStateDto.serializer(), snapshot)
        state = next
        next
    }

    fun setPathRevision(value: Int) {
        dispatch(buildJsonObject { put("type", "setPathRevision"); put("value", value) }.toString())
    }

    fun setSwitching(value: Boolean) {
        dispatch(buildJsonObject { put("type", "setSwitching"); put("value", value) }.toString())
    }

    fun setCompacting(value: Boolean) {
        dispatch(buildJsonObject { put("type", "setCompacting"); put("value", value) }.toString())
    }

    fun setStreaming(value: Boolean) {
        dispatch(buildJsonObject { put("type", "setStreaming"); put("value", value) }.toString())
    }

    fun setRefreshingModels(value: Boolean) {
        dispatch(buildJsonObject { put("type", "setRefreshingModels"); put("value", value) }.toString())
    }

    fun setCompactionStatus(message: String?) {
        val event = if (message == null) {
            buildJsonObject { put("type", "setCompactionStatus"); put("message", "") }
        } else {
            buildJsonObject { put("type", "setCompactionStatus"); put("message", message) }
        }
        dispatch(event.toString())
    }

    override fun close() {
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) NativeCore.chatRuntimeFree(current)
    }
}
