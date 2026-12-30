package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.net.ModelInfo
import com.simplechat.app.net.ReasoningWire
import com.simplechat.core.chatConversationSettingsDispatch
import com.simplechat.core.chatConversationSettingsRestore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

@Serializable
data class ConversationSettingsDto(
    val mode: String = "CREATIVE",
    val systemPrompt: String = "",
    val enabledPresetIds: List<String> = emptyList(),
    val model: ModelInfoDto = ModelInfoDto(
        id = "deepseek-chat",
        displayName = "deepseek-chat",
        supportsThinking = true,
    ),
    val reasoningLevel: String = "OFF",
    val temperature: Float = 1f,
    val topP: Float = 1f,
    val maxTokens: Int? = null,
    val banEnglishThinking: Boolean = false,
)

@Serializable
data class ChatConversationSettingsStateDto(val settings: ConversationSettingsDto = ConversationSettingsDto())

@Serializable
private data class SetConversationSettingsEvent(
    val type: String = "setSettings",
    val settings: ConversationSettingsDto,
)

/**
 * Conversation settings snapshot owned by Rust
 * (`chat_runtime::p13_states::chat_conversation_settings_state`). Kotlin persists/applies the
 * settings and builds requests; Rust owns the snapshot and enumerations.
 *
 * The controller holds the last canonical snapshot string; restore/dispatch go
 * through the generated UniFFI bindings (`chatConversationSettingsRestore` /
 * `chatConversationSettingsDispatch`); the snapshot is held locally with no legacy native gate.
 */
internal val ChatConversationSettingsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class ChatConversationSettingsStateController(
    restoreJson: String? = null,
    initial: ConversationSettings? = null,
) : Closeable {
    private val lock = Any()
    private var snapshotJson: String? = null

    var state: ChatConversationSettingsStateDto by mutableStateOf(ChatConversationSettingsStateDto())
        private set

    init {
        val restored = chatConversationSettingsRestore(restoreJson)
        state = ChatConversationSettingsJson.decodeFromString(ChatConversationSettingsStateDto.serializer(), restored)
        snapshotJson = restored
        if (restoreJson == null && initial != null) setSettings(initial)
    }

    val settings: ConversationSettings
        get() {
            val dto = state.settings
            val model = dto.model
            return ConversationSettings(
                mode = runCatching { ConversationMode.valueOf(dto.mode) }.getOrDefault(ConversationMode.CREATIVE),
                systemPrompt = dto.systemPrompt,
                enabledPresetIds = dto.enabledPresetIds,
                model = ModelInfo(
                    id = model.id,
                    displayName = model.displayName,
                    supportsVision = model.supportsVision,
                    supportsThinking = model.supportsThinking,
                    contextWindow = model.contextWindow,
                    maxOutputTokens = model.maxOutputTokens,
                    effortLevels = model.effortLevels,
                    reasoningWire = runCatching { ReasoningWire.valueOf(model.reasoningWire) }.getOrDefault(ReasoningWire.DEEPSEEK),
                    completionTokenField = model.completionTokenField,
                ),
                reasoningLevel = runCatching { ReasoningLevel.valueOf(dto.reasoningLevel) }.getOrDefault(ReasoningLevel.OFF),
                temperature = dto.temperature,
                topP = dto.topP,
                maxTokens = dto.maxTokens,
                banEnglishThinking = dto.banEnglishThinking,
            )
        }

    private fun dispatch(eventJson: String): ChatConversationSettingsStateDto? = synchronized(lock) {
        val current = snapshotJson ?: return@synchronized null
        val next = chatConversationSettingsDispatch(current, eventJson) ?: return@synchronized null
        val decoded = ChatConversationSettingsJson.decodeFromString(ChatConversationSettingsStateDto.serializer(), next)
        snapshotJson = next
        state = decoded
        decoded
    }

    fun setSettings(value: ConversationSettings) {
        val m = value.model
        val dto = ConversationSettingsDto(
            mode = value.mode.name,
            systemPrompt = value.systemPrompt,
            enabledPresetIds = value.enabledPresetIds,
            model = ModelInfoDto(
                id = m.id,
                displayName = m.displayName,
                supportsVision = m.supportsVision,
                supportsThinking = m.supportsThinking,
                contextWindow = m.contextWindow,
                maxOutputTokens = m.maxOutputTokens,
                effortLevels = m.effortLevels,
                reasoningWire = m.reasoningWire.name,
                completionTokenField = m.completionTokenField,
            ),
            reasoningLevel = value.reasoningLevel.name,
            temperature = value.temperature,
            topP = value.topP,
            maxTokens = value.maxTokens,
            banEnglishThinking = value.banEnglishThinking,
        )
        dispatch(ChatConversationSettingsJson.encodeToString(SetConversationSettingsEvent(settings = dto)))
    }

    fun clear() {
        dispatch(buildJsonObject { put("type", "reset") }.toString())
    }

    override fun close() {
        synchronized(lock) { snapshotJson = null }
    }
}
