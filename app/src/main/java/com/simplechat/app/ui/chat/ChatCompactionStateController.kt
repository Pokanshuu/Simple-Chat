package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import com.simplechat.app.db.CompactionEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

@Serializable
data class CompactionDto(
    val id: String,
    val conversationId: String,
    val throughMessageId: String,
    val summary: String,
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class ChatCompactionStateDto(val compaction: CompactionDto? = null)

@Serializable
private data class SetCompactionEvent(val type: String = "setCompaction", val compaction: CompactionDto)

/**
 * Active conversation compaction summary owned by Rust
 * (`chat_ui::chat_compaction_state`). Kotlin still runs compaction jobs and
 * persistence; Rust owns the structured snapshot and validates ids.
 */
internal val ChatCompactionJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatCompactionStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var handle: Long = 0L

    var state: ChatCompactionStateDto by mutableStateOf(ChatCompactionStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatCompactionStateController requires the Rust android_bridge library, but NativeCore.enabled is false"
        }
        val created = NativeCore.chatCompactionNew(restoreJson)
        check(created != 0L) { "NativeCore.chatCompactionNew returned an invalid handle (0)" }
        try {
            val snapshot = NativeCore.chatCompactionSnapshot(created)
                ?: error("NativeCore.chatCompactionSnapshot returned null for a fresh handle")
            state = ChatCompactionJson.decodeFromString(ChatCompactionStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatCompactionFree(created)
            throw failure
        }
        handle = created
    }

    val compaction: CompactionEntity?
        get() = state.compaction?.let { dto ->
            CompactionEntity(
                id = dto.id,
                conversationId = dto.conversationId,
                throughMessageId = dto.throughMessageId,
                summary = dto.summary,
                createdAt = dto.createdAt,
                updatedAt = dto.updatedAt,
            )
        }

    private fun dispatch(eventJson: String): ChatCompactionStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) return@synchronized null
        val snapshot = NativeCore.chatCompactionDispatch(current, eventJson) ?: return@synchronized null
        val next = ChatCompactionJson.decodeFromString(ChatCompactionStateDto.serializer(), snapshot)
        state = next
        next
    }

    fun setCompaction(value: CompactionEntity?) {
        if (value == null) {
            dispatch(buildJsonObject { put("type", "clearCompaction") }.toString())
        } else {
            val dto = CompactionDto(
                id = value.id,
                conversationId = value.conversationId,
                throughMessageId = value.throughMessageId,
                summary = value.summary,
                createdAt = value.createdAt,
                updatedAt = value.updatedAt,
            )
            dispatch(ChatCompactionJson.encodeToString(SetCompactionEvent(compaction = dto)))
        }
    }

    override fun close() {
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) NativeCore.chatCompactionFree(current)
    }
}
