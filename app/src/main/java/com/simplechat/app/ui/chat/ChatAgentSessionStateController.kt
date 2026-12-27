package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.AgentSessionSnapshot
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.Closeable

@Serializable
data class ChatAgentSessionStateDto(
    val snapshot: AgentSessionSnapshot? = null,
    val invalid: Boolean = false,
    val reason: String? = null,
)

@Serializable
private data class AgentSessionLoadEvent(
    val type: String = "load",
    val raw: String,
    val providerId: String,
    val modelId: String,
    val apiStyleId: String,
    val createdAt: Long? = null,
)

@Serializable
private data class AgentSessionFailClosedEvent(
    val type: String = "failClosed",
    val providerId: String,
    val modelId: String,
    val apiStyleId: String,
    val createdAt: Long? = null,
)

@Serializable
private data class AgentSessionSetEvent(
    val type: String = "set",
    val snapshot: AgentSessionSnapshot,
)

internal val ChatAgentSessionJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Rust-owned active conversation snapshot (`chat_ui::chat_agent_session_state`).
 * Also owns the former `agentSessionInvalid` flag: the load rule decides
 * legacy/valid/fail-closed and reports the parse reason for diagnostics.
 * Kotlin keeps repository access and the UI/log side effects only.
 */
class ChatAgentSessionStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var handle: Long = 0L

    var state: ChatAgentSessionStateDto by mutableStateOf(ChatAgentSessionStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatAgentSessionStateController requires the Rust android_bridge library, but NativeCore.enabled is false"
        }
        val created = NativeCore.chatAgentSessionNew(restoreJson)
        check(created != 0L) { "NativeCore.chatAgentSessionNew returned an invalid handle (0)" }
        try {
            val snapshot = NativeCore.chatAgentSessionSnapshot(created)
                ?: error("NativeCore.chatAgentSessionSnapshot returned null for a fresh handle")
            state = ChatAgentSessionJson.decodeFromString(ChatAgentSessionStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatAgentSessionFree(created)
            throw failure
        }
        handle = created
    }

    val snapshot: AgentSessionSnapshot? get() = state.snapshot
    val invalid: Boolean get() = state.invalid

    private fun dispatch(eventJson: String): ChatAgentSessionStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) return@synchronized null
        val snapshot = NativeCore.chatAgentSessionDispatch(current, eventJson) ?: return@synchronized null
        val next = ChatAgentSessionJson.decodeFromString(ChatAgentSessionStateDto.serializer(), snapshot)
        state = next
        next
    }

    /**
     * Apply the persisted contract: legacy → null, valid → snapshot, invalid →
     * fail-closed empty tools + invalid flag. Returns the invalid reason (or null).
     */
    fun load(
        raw: String?,
        providerId: String,
        modelId: String,
        apiStyleId: String,
        createdAt: Long? = null,
    ): String? {
        dispatch(
            ChatAgentSessionJson.encodeToString(
                AgentSessionLoadEvent(
                    raw = raw.orEmpty(),
                    providerId = providerId,
                    modelId = modelId,
                    apiStyleId = apiStyleId,
                    createdAt = createdAt,
                ),
            ),
        )
        return state.reason
    }

    /** Freeze tools while the conversation contract is loading or when reading failed. */
    fun failClosed(providerId: String, modelId: String, apiStyleId: String, createdAt: Long? = null) {
        dispatch(
            ChatAgentSessionJson.encodeToString(
                AgentSessionFailClosedEvent(
                    providerId = providerId,
                    modelId = modelId,
                    apiStyleId = apiStyleId,
                    createdAt = createdAt,
                ),
            ),
        )
    }

    fun set(snapshot: AgentSessionSnapshot) {
        dispatch(ChatAgentSessionJson.encodeToString(AgentSessionSetEvent(snapshot = snapshot)))
    }

    fun clear() {
        dispatch("""{"type":"clear"}""")
    }

    override fun close() {
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) NativeCore.chatAgentSessionFree(current)
    }
}
