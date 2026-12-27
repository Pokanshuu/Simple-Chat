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
 * ChatViewModel boolean flags owned by Rust (`chat_ui::chat_flags_state`):
 * pendingMemoryEnabled, openedMemoryEnabled, agentSessionInvalid,
 * autoReadAloud, timeAwareness, holdToTalk. Surrounding persistence/side
 * effects stay in Kotlin; Rust owns the stored flags and transitions.
 */
@Serializable
data class ChatFlagsStateDto(
    val pendingMemoryEnabled: Boolean = true,
    val openedMemoryEnabled: Boolean = true,
    val agentSessionInvalid: Boolean = false,
    val autoReadAloud: Boolean = false,
    val timeAwareness: Boolean = true,
    val holdToTalk: Boolean = true,
)

internal val ChatFlagsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatFlagsStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var handle: Long = 0L

    var state: ChatFlagsStateDto by mutableStateOf(ChatFlagsStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatFlagsStateController requires the Rust android_bridge library, but NativeCore.enabled is false"
        }
        val created = NativeCore.chatFlagsNew(restoreJson)
        check(created != 0L) { "NativeCore.chatFlagsNew returned an invalid handle (0)" }
        try {
            val snapshot = NativeCore.chatFlagsSnapshot(created)
                ?: error("NativeCore.chatFlagsSnapshot returned null for a fresh handle")
            state = ChatFlagsJson.decodeFromString(ChatFlagsStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatFlagsFree(created)
            throw failure
        }
        handle = created
    }

    val pendingMemoryEnabled: Boolean get() = state.pendingMemoryEnabled
    val openedMemoryEnabled: Boolean get() = state.openedMemoryEnabled
    val agentSessionInvalid: Boolean get() = state.agentSessionInvalid
    val autoReadAloud: Boolean get() = state.autoReadAloud
    val timeAwareness: Boolean get() = state.timeAwareness
    val holdToTalk: Boolean get() = state.holdToTalk

    private fun set(eventType: String, value: Boolean) {
        val event = buildJsonObject { put("type", eventType); put("value", value) }.toString()
        synchronized(lock) {
            val current = handle
            if (current == 0L) return
            val snapshot = NativeCore.chatFlagsDispatch(current, event) ?: return
            state = ChatFlagsJson.decodeFromString(ChatFlagsStateDto.serializer(), snapshot)
        }
    }

    fun setPendingMemoryEnabled(value: Boolean) = set("setPendingMemoryEnabled", value)
    fun setOpenedMemoryEnabled(value: Boolean) = set("setOpenedMemoryEnabled", value)
    fun setAgentSessionInvalid(value: Boolean) = set("setAgentSessionInvalid", value)
    fun setAutoReadAloud(value: Boolean) = set("setAutoReadAloud", value)
    fun setTimeAwareness(value: Boolean) = set("setTimeAwareness", value)
    fun setHoldToTalk(value: Boolean) = set("setHoldToTalk", value)

    override fun close() {
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) NativeCore.chatFlagsFree(current)
    }
}
