package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.db.CompactionEntity
import com.simplechat.core.chatCompactionDispatch
import com.simplechat.core.chatCompactionRestore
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
 * (`chat_runtime::p13_states::chat_compaction_state`). Kotlin still runs compaction jobs and
 * persistence; Rust owns the structured snapshot and validates ids.
 *
 * The controller holds the last canonical snapshot string; restore/dispatch go
 * through the generated UniFFI bindings (`chatCompactionRestore` /
 * `chatCompactionDispatch`); the snapshot is held locally with no legacy native gate.
 */
internal val ChatCompactionJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatCompactionStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var snapshotJson: String? = null

    var state: ChatCompactionStateDto by mutableStateOf(ChatCompactionStateDto())
        private set

    init {
        val restored = chatCompactionRestore(restoreJson)
        state = ChatCompactionJson.decodeFromString(ChatCompactionStateDto.serializer(), restored)
        snapshotJson = restored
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
        val current = snapshotJson ?: return@synchronized null
        val next = chatCompactionDispatch(current, eventJson) ?: return@synchronized null
        val decoded = ChatCompactionJson.decodeFromString(ChatCompactionStateDto.serializer(), next)
        snapshotJson = next
        state = decoded
        decoded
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
        synchronized(lock) { snapshotJson = null }
    }
}
