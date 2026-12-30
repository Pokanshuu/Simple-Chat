package com.simplechat.app.ui.chat

import androidx.lifecycle.viewModelScope
import com.simplechat.app.R
import com.simplechat.core.SettingsException
import com.simplechat.app.data.Diagnostics
import com.simplechat.app.data.Res
import com.simplechat.app.data.AgentSessionSnapshot
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.userMessage
import com.simplechat.app.db.DraftEntity
import com.simplechat.app.net.ModelCatalog
import com.simplechat.app.net.ModelCapabilityOverride
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.net.RemoteModelMetadata
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.simplechat.app.net.webSearchPlan

// ChatViewModel 的「设置 / 开关 / 收藏 / 搜索与标题观察」实现（internal 扩展函数；公开入口见 ChatViewModel.kt）。

// ── 设置 ──────────────────────────────────────────────

/**
 * 会话级设置的落库防抖。
 *
 * 补充提示词是**逐字输入**的，改一次写一次库没必要；
 * 停手 400ms 再写，既跟得上手感也不会把主线程拖住。
 */
private const val SETTINGS_PERSIST_DEBOUNCE_MS = 400L

@Serializable
internal data class StoredCatalogInputDto(
    val providerKind: String = "DEEPSEEK",
    val modelIds: List<String> = emptyList(),
    val modelContextWindows: Map<String, Int> = emptyMap(),
    val modelMetadata: Map<String, RemoteModelMetadata> = emptyMap(),
    val modelOverrides: Map<String, ModelCapabilityOverride> = emptyMap(),
)

@Serializable
internal data class ChatStoredSettingsSnapshotDto(
    val settings: StoredSettings = StoredSettings(),
    val hasKey: Boolean = false,
    val providerKind: String = "DEEPSEEK",
    val apiStyle: String = "ANTHROPIC",
    val endpointChanged: Boolean = false,
    val catalogChanged: Boolean = false,
    val catalogInput: StoredCatalogInputDto = StoredCatalogInputDto(),
)

/** Wire dialect shared with `chat_runtime::chat_stored_settings_state`. */
internal val StoredSettingsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

internal fun ChatViewModel.toggleFavoriteImpl(messageId: String, folderIds: List<String> = emptyList()) {
    viewModelScope.launch {
        val existing = repository.favoriteForMessage(messageId)
        if (existing != null) repository.removeFavorite(existing.id)
        else repository.favoriteMessage(messageId, folderIds)
    }
}

internal fun ChatViewModel.canJumpToFavoriteImpl(conversationId: String, messageId: String?, onResult: (Boolean) -> Unit) {
    viewModelScope.launch { onResult(repository.canJumpToFavorite(conversationId, messageId)) }
}

internal fun ChatViewModel.setFavoriteFoldersImpl(messageId: String, folderIds: List<String>) {
    viewModelScope.launch {
        val existing = repository.favoriteForMessage(messageId)
        if (existing == null) repository.favoriteMessage(messageId, folderIds)
        else repository.setFavoriteFolders(existing.id, folderIds)
    }
}

internal fun ChatViewModel.createFavoriteFolderImpl(name: String, onResult: (Boolean) -> Unit = {}) {
    viewModelScope.launch { onResult(repository.createFavoriteFolder(name) != null) }
}

internal fun ChatViewModel.dismissRetrySkipNoticeImpl() { retrySkipNotice = null }

internal fun ChatViewModel.muteRetrySkipNoticeImpl() {
    dismissRetrySkipNoticeImpl()
    viewModelScope.launch { settingsStore.muteRetrySkipNotice() }
}

internal fun ChatViewModel.dismissImageSkipNoticeImpl() { imageSkipNotice = null }

internal fun ChatViewModel.neverRemindImageSkipImpl() {
    imageSkipNotice = null
    viewModelScope.launch {
        try { settingsStore.setShowImageSkipNotice(false) }
        catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (error: Exception) {
            banner = error.userMessage()
        }
    }
}

internal fun ChatViewModel.toggleAutoReadAloudImpl() {
    val next = !autoReadAloud
    viewModelScope.launch {
        try { settingsStore.setAutoReadAloud(next) }
        catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (error: Exception) {
            banner = error.userMessage()
        }
    }
}

internal fun ChatViewModel.webSearchStateImpl(routeProfileId: String = stored.activeApiProfileId) = webSearchPlan(
    baseUrl = stored.baseUrl.ifBlank { providerKind.defaultBaseUrl },
    modelId = settings.model.id,
    apiStyle = apiStyle,
    hasConfiguredSearchApi = stored.hasConfiguredSearchApi,
    manualSwitch = webSearch,
    activeProfileId = stored.activeApiProfileId,
    routeProfileId = routeProfileId,
    snapshotAllowsWebSearch = agentSession?.allows(AgentSessionSnapshot.TOOL_WEB_SEARCH),
)

/**
 * 本会话这一轮真正生效的手动联网开关，与请求装配（`startStream` 的 `liveSearchSwitch`）
 * 同源：已冻结的会话以快照为准；旧会话要求仍是发起请求时的 profile 才认当前开关。
 */
internal fun ChatViewModel.liveSearchSwitchImpl(routeProfileId: String = stored.activeApiProfileId): Boolean =
    webSearchStateImpl(routeProfileId).liveSwitch

internal fun ChatViewModel.setThinkingExpandedImpl(messageId: String, expanded: Boolean) {
    thinkingOverridesController.setExpanded(messageId, expanded)
}

internal fun ChatViewModel.clearThinkingOverrideImpl(messageId: String) {
    thinkingOverridesController.clear(messageId)
}

internal fun ChatViewModel.toggleWebSearchImpl() {
    // 通道不支持 / 自动搜索 / 会话已冻结工具时不该有入口；这里再挡一道，避免其它路径把它打开。
    // 与 UI 读的 [canToggleWebSearch] 同源，显示可点就一定点得动，反之亦然。
    if (!canToggleWebSearch) return
    val intent = PendingSearchSwitch(stored.activeApiProfileId, !webSearch, java.util.UUID.randomUUID().toString())
    pendingSearchSwitch = intent
    val previous = searchSwitchWrite
    searchSwitchWrite = viewModelScope.launch {
        previous?.join()
        try {
            settingsStore.setWebSearch(intent.enabled, intent.profileId, intent.writeId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (pendingSearchSwitch == intent) pendingSearchSwitch = null
            Diagnostics.log("AGENT", "search_switch_write_failed error=${error.javaClass.simpleName}")
        }
    }
}

internal fun ChatViewModel.applyStoredImpl(value: StoredSettings) {
    // Rust owns the stored snapshot and the endpoint/catalog transition
    // state that used to live in six `previous*` fields here.
    val applied = publishStoredSettingsImpl(value) ?: return
    val current = applied.settings
    val kind = providerKind
    /*
     * 模型列表有两个来源，都要跟：**端点换了**（服务商 / Base URL）要换一份，
     * **拉取结果变了**（设置页测试连接、或本页刷新）要跟着更新。
     *
     * 用 [ModelCatalog.pickerModels] 而不是 `knownModels`：自定义端点的内置
     * 目录是空的，早先它会把拉到的模型列表整个抹掉 —— 于是"拉取成功"之后
     * 一进设置、或重启一次，列表就空了。
     */
    if (applied.catalogChanged) {
        val catalog = applied.catalogInput
        models = ModelCatalog.pickerModels(kind, catalog.modelIds, catalog.modelContextWindows,
            catalog.modelMetadata, catalog.modelOverrides)
        // 端点换了，上一轮的"已拉取 N 个"不再成立；只是列表更新则保留提示
        if (applied.endpointChanged) modelHint = null
    }
    val pendingSwitch = pendingSearchSwitch
    if (pendingSwitch != null && (pendingSwitch.profileId != current.activeApiProfileId ||
            pendingSwitch.writeId == current.webSearchWriteId)) {
        pendingSearchSwitch = null
    }
    settings = settings.copy(banEnglishThinking = current.banEnglishThinking)
    // TTS/voice/time/thinking/style values are read-only projections of the
    // Rust-owned stored snapshot; no per-controller mirror assignment here.
    if (!current.showImageSkipNotice) imageSkipNotice = null
    settings = settings.copy(
        model = ModelCatalog.find(kind, current.modelId, current.modelContextWindows, current.modelMetadata, current.modelOverrides),
        reasoningLevel = runCatching { ReasoningLevel.valueOf(current.reasoningLevelId) }
            .getOrDefault(ReasoningLevel.OFF),
        temperature = current.temperature,
        topP = current.topP,
        maxTokens = current.maxTokens.takeIf { it > 0 },
    )
}

/**
 * Publish the latest `StoredSettings` root and mirror the Rust-recomputed
 * snapshot (`hasKey` / endpoint / catalog transitions / catalogInput).
 * The UniFFI object owns the snapshot; this only observes it for Compose.
 */
internal fun ChatViewModel.publishStoredSettingsImpl(value: StoredSettings): ChatStoredSettingsSnapshotDto? =
    try {
        val raw = chatStored.publishStoredSettings(
            StoredSettingsJson.encodeToString(StoredSettings.serializer(), value),
        )
        val next = StoredSettingsJson.decodeFromString(ChatStoredSettingsSnapshotDto.serializer(), raw)
        chatStoredSnapshot = next
        next
    } catch (_: SettingsException) {
        null
    }

internal fun ChatViewModel.renameCurrentConversationImpl(title: String) {
    val conversationId = currentConversationId
    if (conversationId == null) {
        val clean = title.trim().takeIf { it.isNotBlank() }
        pendingTitle = clean
        currentConversationTitle = clean
        viewModelScope.launch {
            repository.saveDraftTitle(DraftEntity.NewConversation, clean)
        }
        return
    }
    viewModelScope.launch { repository.renameConversation(conversationId, title) }
}

internal fun ChatViewModel.setConversationMemoryEnabledImpl(enabled: Boolean) {
    if (switching) return
    val id = currentConversationId
    if (id == null) {
        pendingMemoryEnabled = enabled
        viewModelScope.launch { repository.saveNewConversationMemoryEnabled(enabled) }
    } else {
        openedMemoryEnabled = enabled
        viewModelScope.launch { repository.setConversationMemoryEnabled(id, enabled) }
    }
}

internal fun ChatViewModel.markSearchReadyImpl(request: Long) {
    searchController.markReady(request)
}

internal fun ChatViewModel.dismissSearchImpl() { searchController.dismiss() }

internal fun ChatViewModel.updateSettingsImpl(next: ConversationSettings) {
    val previous = settings
    val profileId = stored.activeApiProfileId
    settings = next
    viewModelScope.launch {
        if (next.model.id != previous.model.id) settingsStore.setModel(next.model.id, profileId)
        if (next.reasoningLevel != previous.reasoningLevel) {
            settingsStore.setReasoningLevel(next.reasoningLevel.name, profileId)
        }
        if (next.temperature != previous.temperature) settingsStore.setTemperature(next.temperature, profileId)
        if (next.topP != previous.topP) settingsStore.setTopP(next.topP, profileId)
        if (next.maxTokens != previous.maxTokens) settingsStore.setMaxTokens(next.maxTokens ?: 0, profileId)
    }

    /*
     * 会话级的项（补充提示词 / 预设勾选）要落到**这个会话**上。
     *
     * 补充提示词是逐字输入的，不能每敲一个字写一次库 —— 做成防抖：
     * 停手 400ms 后写一次最新的。
     *
     * 值在**进入协程前**就取好：中途切了会话的话，`settings` 已经变成
     * 另一个会话的内容，那时再读就会把 A 的设置写进 B。
     */
    val conversationId = currentConversationId
    if (conversationId != null &&
        (next.systemPrompt != previous.systemPrompt ||
            next.enabledPresetIds != previous.enabledPresetIds)
    ) {
        val prompt = next.systemPrompt
        val presetIds = next.enabledPresetIds
        settingsPersistJob?.cancel()
        settingsPersistJob = viewModelScope.launch {
            delay(SETTINGS_PERSIST_DEBOUNCE_MS)
            repository.setConversationSettings(conversationId, prompt, presetIds)
        }
    }
}

internal fun ChatViewModel.dismissBannerImpl() {
    banner = null
}

internal fun ChatViewModel.refreshModelsImpl() {
    if (refreshingModels) return
    refreshingModels = true
    modelHint = null
    val source = stored
    val kind = runCatching { ProviderKind.valueOf(source.providerId) }.getOrDefault(ProviderKind.DEEPSEEK)
    val profile = source.apiProfiles.firstOrNull { it.id == source.activeApiProfileId }
    viewModelScope.launch {
        try {
            val result = chatApi.fetchModelCatalog(
                baseUrl = source.baseUrl.ifBlank { kind.defaultBaseUrl },
                apiKey = if (kind.modelListNeedsAuth) source.apiKey else "",
                apiStyle = source.resolvedApiStyle,
            )
            if (stored.activeApiProfileId != source.activeApiProfileId || stored.baseUrl != source.baseUrl ||
                stored.providerId != source.providerId || stored.apiKey != source.apiKey || stored.apiStyleId != source.apiStyleId) {
                return@launch
            }
            result.onSuccess { catalog ->
                modelHint = Res.get(R.string.models_fetched, catalog.ids.size)
            }
            result.onFailure { error ->
                modelHint = Res.get(R.string.models_fetch_failed, error.userMessage()) +
                    if (!stored.hasKey) Res.get(R.string.models_fetch_needs_key) else ""
            }
            // 落库：设置页的「模型」选择器读的是这份，重启后也还在
            result.getOrNull()?.let { catalog ->
                settingsStore.updateApiProfile(source.activeApiProfileId) { current ->
                    if (profile != null && current.baseUrl == profile.baseUrl && current.providerId == profile.providerId &&
                        current.apiKeyEncrypted == profile.apiKeyEncrypted && current.apiStyleId == profile.apiStyleId) {
                        current.copy(modelIds = catalog.ids, modelContextWindows = catalog.contextWindows, modelMetadata = catalog.metadata)
                    } else current
                }
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            if (stored.activeApiProfileId == source.activeApiProfileId && stored.baseUrl == source.baseUrl &&
                stored.providerId == source.providerId && stored.apiKey == source.apiKey && stored.apiStyleId == source.apiStyleId) {
                modelHint = Res.get(R.string.models_fetch_failed, error.userMessage()) +
                    if (!stored.hasKey) Res.get(R.string.models_fetch_needs_key) else ""
            }
        } finally {
            refreshingModels = false
        }
    }
}

/** Keep the optimistic switch until DataStore acknowledges this write or the profile changes. */
internal data class PendingSearchSwitch(val profileId: String, val enabled: Boolean, val writeId: String)
