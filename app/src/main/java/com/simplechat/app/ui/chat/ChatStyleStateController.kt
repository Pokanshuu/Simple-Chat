package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.ThinkingAfter
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.data.ThinkingDuring
import com.simplechat.app.net.ApiStyle
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Structured chat style state owned by Rust (`chat_ui::chat_style_state`):
 * thinking display policy (expand/during/after) and apiStyle. Kotlin still
 * persists/applies settings; Rust stores and validates the enum values.
 */
@Serializable
data class ChatStyleStateDto(
    val thinkingExpand: Boolean = false,
    val thinkingDuring: String = "FULL",
    val thinkingAfter: String = "EXPAND",
    val apiStyle: String = "ANTHROPIC",
)

internal val ChatStyleJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatStyleStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var handle: Long = 0L

    var state: ChatStyleStateDto by mutableStateOf(ChatStyleStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatStyleStateController requires the Rust android_bridge library, but NativeCore.enabled is false"
        }
        val created = NativeCore.chatStyleNew(restoreJson)
        check(created != 0L) { "NativeCore.chatStyleNew returned an invalid handle (0)" }
        try {
            val snapshot = NativeCore.chatStyleSnapshot(created)
                ?: error("NativeCore.chatStyleSnapshot returned null for a fresh handle")
            state = ChatStyleJson.decodeFromString(ChatStyleStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatStyleFree(created)
            throw failure
        }
        handle = created
    }

    val thinkingDisplay: ThinkingDisplaySettings
        get() = ThinkingDisplaySettings(
            expand = state.thinkingExpand,
            during = runCatching { ThinkingDuring.valueOf(state.thinkingDuring) }.getOrDefault(ThinkingDuring.FULL),
            after = runCatching { ThinkingAfter.valueOf(state.thinkingAfter) }.getOrDefault(ThinkingAfter.EXPAND),
        )

    val apiStyle: ApiStyle
        get() = runCatching { ApiStyle.valueOf(state.apiStyle) }.getOrDefault(ApiStyle.ANTHROPIC)

    private fun dispatch(eventJson: String): ChatStyleStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) return@synchronized null
        val snapshot = NativeCore.chatStyleDispatch(current, eventJson) ?: return@synchronized null
        val next = ChatStyleJson.decodeFromString(ChatStyleStateDto.serializer(), snapshot)
        state = next
        next
    }

    fun setThinkingDisplay(value: ThinkingDisplaySettings) {
        dispatch(
            buildJsonObject {
                put("type", "setThinkingDisplay")
                put("expand", value.expand)
                put("during", value.during.name)
                put("after", value.after.name)
            }.toString(),
        )
    }

    fun setApiStyle(value: ApiStyle) {
        dispatch(buildJsonObject { put("type", "setApiStyle"); put("value", value.name) }.toString())
    }

    override fun close() {
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) NativeCore.chatStyleFree(current)
    }
}
