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
 * ChatViewModel notice/banner snapshot owned by Rust (`chat_ui::chat_notices`).
 * This is the first slice of the ChatViewModel -> Rust state migration:
 * `banner`, `imageSkipNotice`, `retrySkipNotice`, `modelHint`. Rust stores and
 * transitions the strings; Kotlin only formats/localizes messages and reads
 * the snapshot. No second copy of the values lives here.
 */
@Serializable
data class ChatNoticesStateDto(
    val banner: String? = null,
    val imageSkipNotice: String? = null,
    val retrySkipNotice: String? = null,
    val modelHint: String? = null,
)

internal val ChatNoticesJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatNoticesController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var handle: Long = 0L

    var state: ChatNoticesStateDto by mutableStateOf(ChatNoticesStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatNoticesController requires the Rust android_bridge library, but NativeCore.enabled is false"
        }
        val created = NativeCore.chatNoticesNew(restoreJson)
        check(created != 0L) { "NativeCore.chatNoticesNew returned an invalid handle (0)" }
        try {
            val snapshot = NativeCore.chatNoticesSnapshot(created)
                ?: error("NativeCore.chatNoticesSnapshot returned null for a fresh handle")
            state = ChatNoticesJson.decodeFromString(ChatNoticesStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatNoticesFree(created)
            throw failure
        }
        handle = created
    }

    val banner: String? get() = state.banner
    val imageSkipNotice: String? get() = state.imageSkipNotice
    val retrySkipNotice: String? get() = state.retrySkipNotice
    val modelHint: String? get() = state.modelHint

    private fun dispatch(eventJson: String): ChatNoticesStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) return@synchronized null
        val snapshot = NativeCore.chatNoticesDispatch(current, eventJson) ?: return@synchronized null
        val next = ChatNoticesJson.decodeFromString(ChatNoticesStateDto.serializer(), snapshot)
        state = next
        next
    }

    fun setBanner(message: String?) = setString("setBanner", "clearBanner", message)
    fun setImageSkipNotice(message: String?) = setString("setImageSkipNotice", "clearImageSkipNotice", message)
    fun setRetrySkipNotice(message: String?) = setString("setRetrySkipNotice", "clearRetrySkipNotice", message)
    fun setModelHint(message: String?) = setString("setModelHint", "clearModelHint", message)

    private fun setString(setType: String, clearType: String, message: String?) {
        val event = if (message == null) {
            buildJsonObject { put("type", clearType) }
        } else {
            buildJsonObject { put("type", setType); put("message", message) }
        }
        dispatch(event.toString())
    }

    fun clearTransient() {
        dispatch(buildJsonObject { put("type", "clearTransient") }.toString())
    }

    fun snapshot(): ChatNoticesStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) return@synchronized null
        NativeCore.chatNoticesSnapshot(current)?.let {
            ChatNoticesJson.decodeFromString(ChatNoticesStateDto.serializer(), it)
        }
    }

    override fun close() {
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) NativeCore.chatNoticesFree(current)
    }
}
