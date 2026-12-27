package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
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
 * Preset prompt list snapshot owned by Rust (`chat_ui::chat_presets_state`).
 * Room remains the source of truth; Kotlin observes and publishes the list.
 */
internal val ChatPresetsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatPresetsStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var handle: Long = 0L

    var state: ChatPresetsStateDto by mutableStateOf(ChatPresetsStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatPresetsStateController requires the Rust android_bridge library, but NativeCore.enabled is false"
        }
        val created = NativeCore.chatPresetsNew(restoreJson)
        check(created != 0L) { "NativeCore.chatPresetsNew returned an invalid handle (0)" }
        try {
            val snapshot = NativeCore.chatPresetsSnapshot(created)
                ?: error("NativeCore.chatPresetsSnapshot returned null for a fresh handle")
            state = ChatPresetsJson.decodeFromString(ChatPresetsStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatPresetsFree(created)
            throw failure
        }
        handle = created
    }

    val presets: List<Preset>
        get() = state.presets.map { Preset(id = it.id, name = it.name, content = it.content) }

    private fun dispatch(eventJson: String): ChatPresetsStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) return@synchronized null
        val snapshot = NativeCore.chatPresetsDispatch(current, eventJson) ?: return@synchronized null
        val next = ChatPresetsJson.decodeFromString(ChatPresetsStateDto.serializer(), snapshot)
        state = next
        next
    }

    fun setPresets(value: List<Preset>) {
        val items = value.map { PresetDto(it.id, it.name, it.content) }
        dispatch(ChatPresetsJson.encodeToString(SetPresetsEvent(presets = items)))
    }

    fun clear() {
        dispatch(buildJsonObject { put("type", "reset") }.toString())
    }

    override fun close() {
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) NativeCore.chatPresetsFree(current)
    }
}
