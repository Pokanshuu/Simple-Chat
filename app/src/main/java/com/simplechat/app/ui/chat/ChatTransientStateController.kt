package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.core.chatTransientDispatch
import com.simplechat.core.chatTransientRestore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * ChatViewModel transient usage/optimistic-search state owned by Rust
 * (`chat_runtime::p13_states::chat_transient_state`): last request usage numbers and the
 * pending web-search switch intent. Kotlin still computes merges and writes
 * DataStore; Rust owns the stored snapshot.
 *
 * The controller holds the last canonical snapshot string; restore/dispatch go
 * through the generated UniFFI bindings (`chatTransientRestore` /
 * `chatTransientDispatch`); the snapshot is held locally with no legacy native gate.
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
    private var snapshotJson: String? = null

    var state: ChatTransientStateDto by mutableStateOf(ChatTransientStateDto())
        private set

    init {
        val restored = chatTransientRestore(restoreJson)
        state = ChatTransientJson.decodeFromString(ChatTransientStateDto.serializer(), restored)
        snapshotJson = restored
    }

    val usagePromptTokens: Int? get() = state.usagePromptTokens
    val usageCompletionTokens: Int? get() = state.usageCompletionTokens
    val usageCacheHitTokens: Int? get() = state.usageCacheHitTokens
    val pendingSearchSwitchProfileId: String? get() = state.pendingSearchSwitchProfileId
    val pendingSearchSwitchEnabled: Boolean get() = state.pendingSearchSwitchEnabled
    val pendingSearchSwitchWriteId: String? get() = state.pendingSearchSwitchWriteId

    private fun dispatch(eventJson: String): ChatTransientStateDto? = synchronized(lock) {
        val current = snapshotJson ?: return@synchronized null
        val next = chatTransientDispatch(current, eventJson) ?: return@synchronized null
        val decoded = ChatTransientJson.decodeFromString(ChatTransientStateDto.serializer(), next)
        snapshotJson = next
        state = decoded
        decoded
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
        synchronized(lock) { snapshotJson = null }
    }
}
