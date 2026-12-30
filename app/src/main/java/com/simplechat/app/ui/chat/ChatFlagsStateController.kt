package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.core.chatFlagsDispatch
import com.simplechat.core.chatFlagsRestore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * ChatViewModel boolean flags owned by Rust (`chat_runtime::p13_states::chat_flags_state`):
 * pendingMemoryEnabled and openedMemoryEnabled. Round 176 removed the TTS,
 * time-awareness and hold-to-talk mirrors; those values are read from the
 * Rust-owned stored-settings snapshot instead.
 *
 * The controller holds the last canonical snapshot string; restore/dispatch go
 * through the generated UniFFI bindings (`chatFlagsRestore` /
 * `chatFlagsDispatch`); the snapshot is held locally with no legacy native gate.
 */
@Serializable
data class ChatFlagsStateDto(
    val pendingMemoryEnabled: Boolean = true,
    val openedMemoryEnabled: Boolean = true,
)

internal val ChatFlagsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatFlagsStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var snapshotJson: String? = null

    var state: ChatFlagsStateDto by mutableStateOf(ChatFlagsStateDto())
        private set

    init {
        val restored = chatFlagsRestore(restoreJson)
        state = ChatFlagsJson.decodeFromString(ChatFlagsStateDto.serializer(), restored)
        snapshotJson = restored
    }

    val pendingMemoryEnabled: Boolean get() = state.pendingMemoryEnabled
    val openedMemoryEnabled: Boolean get() = state.openedMemoryEnabled

    private fun set(eventType: String, value: Boolean) {
        val event = buildJsonObject { put("type", eventType); put("value", value) }.toString()
        synchronized(lock) {
            val current = snapshotJson ?: return
            val next = chatFlagsDispatch(current, event) ?: return
            val decoded = ChatFlagsJson.decodeFromString(ChatFlagsStateDto.serializer(), next)
            snapshotJson = next
            state = decoded
        }
    }

    fun setPendingMemoryEnabled(value: Boolean) = set("setPendingMemoryEnabled", value)
    fun setOpenedMemoryEnabled(value: Boolean) = set("setOpenedMemoryEnabled", value)

    override fun close() {
        synchronized(lock) { snapshotJson = null }
    }
}
