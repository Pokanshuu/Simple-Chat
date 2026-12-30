package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.core.chatPresetsDispatch
import com.simplechat.core.chatPresetsRestore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

@Serializable
data class PresetDto(val id: String, val name: String, val content: String)

@Serializable
data class ChatPresetsStateDto(val presets: List<PresetDto> = emptyList())

@Serializable
private data class SetPresetsEvent(val type: String = "setPresets", val presets: List<PresetDto>)

/**
 * Preset prompt list snapshot owned by Rust (`chat_runtime::p13_states::chat_presets_state`).
 * Room remains the source of truth; Kotlin observes and publishes the list.
 *
 * The controller holds the last canonical snapshot string; restore/dispatch go
 * through the generated UniFFI bindings (`chatPresetsRestore` /
 * `chatPresetsDispatch`); the snapshot is held locally with no legacy native gate.
 */
internal val ChatPresetsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatPresetsStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var snapshotJson: String? = null

    var state: ChatPresetsStateDto by mutableStateOf(ChatPresetsStateDto())
        private set

    init {
        val restored = chatPresetsRestore(restoreJson)
        state = ChatPresetsJson.decodeFromString(ChatPresetsStateDto.serializer(), restored)
        snapshotJson = restored
    }

    val presets: List<Preset>
        get() = state.presets.map { Preset(id = it.id, name = it.name, content = it.content) }

    private fun dispatch(eventJson: String): ChatPresetsStateDto? = synchronized(lock) {
        val current = snapshotJson ?: return@synchronized null
        val next = chatPresetsDispatch(current, eventJson) ?: return@synchronized null
        val decoded = ChatPresetsJson.decodeFromString(ChatPresetsStateDto.serializer(), next)
        snapshotJson = next
        state = decoded
        decoded
    }

    fun setPresets(value: List<Preset>) {
        val items = value.map { PresetDto(it.id, it.name, it.content) }
        dispatch(ChatPresetsJson.encodeToString(SetPresetsEvent(presets = items)))
    }

    fun clear() {
        dispatch(buildJsonObject { put("type", "reset") }.toString())
    }

    override fun close() {
        synchronized(lock) { snapshotJson = null }
    }
}
