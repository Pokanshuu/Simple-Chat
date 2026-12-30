package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.net.ModelInfo
import com.simplechat.app.net.ReasoningWire
import com.simplechat.core.chatModelsDispatch
import com.simplechat.core.chatModelsRestore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

@Serializable
data class ModelInfoDto(
    val id: String,
    val displayName: String = id,
    val supportsVision: Boolean = false,
    val supportsThinking: Boolean = false,
    val contextWindow: Int = 128000,
    val maxOutputTokens: Int? = null,
    val effortLevels: List<String>? = null,
    val reasoningWire: String = "DEEPSEEK",
    val completionTokenField: Boolean = false,
)

@Serializable
data class ChatModelsStateDto(val models: List<ModelInfoDto> = emptyList())

@Serializable
private data class SetModelsEvent(val type: String = "setModels", val models: List<ModelInfoDto>)

/**
 * Available model catalog snapshot owned by Rust (`chat_runtime::p13_states::chat_models_state`).
 * Kotlin still builds catalogs from settings; Rust owns the list and
 * normalizes display names/blank ids.
 *
 * The controller holds the last canonical snapshot string; restore/dispatch go
 * through the generated UniFFI bindings (`chatModelsRestore` /
 * `chatModelsDispatch`); the snapshot is held locally with no legacy native gate.
 */
internal val ChatModelsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatModelsStateController(
    restoreJson: String? = null,
    initial: List<ModelInfo>? = null,
) : Closeable {
    private val lock = Any()
    private var snapshotJson: String? = null

    var state: ChatModelsStateDto by mutableStateOf(ChatModelsStateDto())
        private set

    init {
        val restored = chatModelsRestore(restoreJson)
        state = ChatModelsJson.decodeFromString(ChatModelsStateDto.serializer(), restored)
        snapshotJson = restored
        if (restoreJson == null && initial != null) setModels(initial)
    }

    val models: List<ModelInfo>
        get() = state.models.map { dto ->
            ModelInfo(
                id = dto.id,
                displayName = dto.displayName,
                supportsVision = dto.supportsVision,
                supportsThinking = dto.supportsThinking,
                contextWindow = dto.contextWindow,
                maxOutputTokens = dto.maxOutputTokens,
                effortLevels = dto.effortLevels,
                reasoningWire = runCatching { ReasoningWire.valueOf(dto.reasoningWire) }.getOrDefault(ReasoningWire.DEEPSEEK),
                completionTokenField = dto.completionTokenField,
            )
        }

    private fun dispatch(eventJson: String): ChatModelsStateDto? = synchronized(lock) {
        val current = snapshotJson ?: return@synchronized null
        val next = chatModelsDispatch(current, eventJson) ?: return@synchronized null
        val decoded = ChatModelsJson.decodeFromString(ChatModelsStateDto.serializer(), next)
        snapshotJson = next
        state = decoded
        decoded
    }

    fun setModels(value: List<ModelInfo>) {
        val items = value.map { m ->
            ModelInfoDto(
                id = m.id,
                displayName = m.displayName,
                supportsVision = m.supportsVision,
                supportsThinking = m.supportsThinking,
                contextWindow = m.contextWindow,
                maxOutputTokens = m.maxOutputTokens,
                effortLevels = m.effortLevels,
                reasoningWire = m.reasoningWire.name,
                completionTokenField = m.completionTokenField,
            )
        }
        dispatch(ChatModelsJson.encodeToString(SetModelsEvent(models = items)))
    }

    fun clear() {
        dispatch(buildJsonObject { put("type", "reset") }.toString())
    }

    override fun close() {
        synchronized(lock) { snapshotJson = null }
    }
}
