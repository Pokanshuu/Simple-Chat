package com.simplechat.app.ui.chat

import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.simplechat.app.R
import com.simplechat.core.ConversationRuntime
import com.simplechat.core.SettingsCore
import com.simplechat.core.SettingsException
import com.simplechat.core.TurnOutcome
import com.simplechat.core.TurnRequest
import com.simplechat.core.TurnSeed
import com.simplechat.app.data.ApiKey
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.BackgroundGeneration
import com.simplechat.app.data.ImageRequest
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.ChatRepository
import com.simplechat.app.data.Diagnostics
import com.simplechat.app.data.CompactionCheckpoint
import com.simplechat.app.data.compactionFingerprint
import com.simplechat.app.ui.markdown.warmMarkdownCache
import kotlinx.coroutines.Dispatchers
import com.simplechat.app.data.Res
import com.simplechat.app.data.nativeImageAdapter
import com.simplechat.app.data.imageAspectRatios
import com.simplechat.app.data.imageSizeForRatio
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.data.AgentSessionRead
import com.simplechat.app.data.AgentSessionSnapshot
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.data.TITLE_MAX_TOKENS
import com.simplechat.app.data.TitlePlanAction
import com.simplechat.app.data.isAutoTitle
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.data.cleanGeneratedTitle
import com.simplechat.app.data.createLatestReminder
import com.simplechat.app.data.derivedTitle
import com.simplechat.app.data.planTitleGeneration
import com.simplechat.app.data.shouldRequestServerTitle
import com.simplechat.app.data.titleSystemPrompt
import com.simplechat.app.data.userMessage
import com.simplechat.app.db.CompactionEntity
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.db.DraftEntity
import com.simplechat.app.db.MessageDeletionScope
import com.simplechat.app.net.ChatApi
import com.simplechat.app.net.DEEPSEEK_FLASH
import com.simplechat.app.net.ImageGenerationApi
import com.simplechat.app.net.DeepSeekAsr
import com.simplechat.app.net.DeepSeekTts
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.MessageContent
import com.simplechat.app.net.ModelCatalog
import com.simplechat.app.net.ModelInfo
import com.simplechat.app.net.ModelCapabilityOverride
import com.simplechat.app.net.OutMessageDto
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.net.RemoteModelMetadata
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.StreamEvent
import com.simplechat.app.net.ServiceApi
import com.simplechat.app.net.anthropic.AnthropicRequest
import com.simplechat.app.net.headersFor
import com.simplechat.app.net.isOfficialDeepSeekEndpoint
import com.simplechat.app.net.serverErrorText
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import com.simplechat.app.net.ImageToolCall
import com.simplechat.app.net.WebResearchSession
import com.simplechat.app.net.AgentRuntimeState
import com.simplechat.app.net.shouldRestartForSearchSwitch
import com.simplechat.app.net.AgentSearchRoute
import com.simplechat.app.net.webSearchPlan
import com.simplechat.app.net.AgentToolOutcome
import com.simplechat.app.net.AgentToolStatus
import com.simplechat.app.net.diagnosticToken
import com.simplechat.app.net.effectiveModelId
import com.simplechat.app.net.AgentTranscript
import com.simplechat.app.net.agentLoop
import com.simplechat.app.net.ImageGenerationIntent
import com.simplechat.app.net.ImageToolOperation
import com.simplechat.app.net.blocksImageToolExecution
import com.simplechat.app.net.isExplicitImageRequest
import com.simplechat.app.net.requestsContextualImageEdit
import com.simplechat.app.net.imageGenerationIntent
import com.simplechat.app.net.mentionsRecentGeneratedImage

/**
 * 对话状态与流式调度。
 *
 * 数据流：
 * - **流式回合**的唯一真值是 `ConversationRuntime`（Rust）：SSE 事件映射成 typed
 *   `StreamDelta` 逐条 `pushStream`；16ms 事件泵只 `pollEvents` 并把 `MessageDelta`
 *   原位追加进展示缓冲（`ConversationMirror`），`MessageCommitted` 才整条替换。
 *   非流式的路径变更（打开 / 编辑 / 删除 / 分叉 / 切版本）仍由 Room 驱动，并在下一轮
 *   `beginTurn` 前用 `load` 把路径投影进 runtime。
 * - **Room** 是持久层，按 §4.4 的策略**节流 checkpoint**：
 *   流中每约 1.5s 落一次盘，流结束/中断时终写一次。
 *   若每个 token 都回写 Room，一次 2000 字回复就是 2000 次磁盘事务。
 *
 * 其他关键点：
 * - **无全量 patch**：流式热路径只传增量（无 `chatMessagesDispatch`、无每 16ms 回传
 *   整条消息 JSON）；16ms 事件泵按帧合并展示更新，整条提交只发生在 begin / finish。
 * - **非阻塞取消**：Stop 只 `cancelTurn` + 取消网络协程；收尾 `finishTurn(Cancelled)`
 *   提交已收到的部分内容。
 * - **不发送 `reasoning_content`**：本期不带 `tools`，官方明确无需回传（§11.1）。
 */
class ChatViewModel(
    private val chatApi: ChatApi,
    private val settingsStore: SettingsStore,
    private val repository: ChatRepository,
    private val openCodeSessionId: String,
    private val savedState: SavedStateHandle? = null,
) : ViewModel() {

    /** Kotlin-owned notice state (formerly chat_ui::chat_notices); see ChatNoticesController. */
    private val chatNotices = ChatNoticesController()
    /** Kotlin-owned loading-word indicator state (formerly chat_ui::chat_loading_state). */
    private val chatLoading = ChatLoadingStateController()
    /** Rust-owned boolean flags (chat_ui::chat_flags_state). */
    private val chatFlags = ChatFlagsStateController()
    /** Rust-owned active frozen agent-session snapshot (+ former agentSessionInvalid flag). */
    private val chatAgentSession = ChatAgentSessionStateController()
    /** Rust-owned transient usage/optimistic-search state (chat_ui::chat_transient_state). */
    private val chatTransient = ChatTransientStateController()
    /** Rust-owned active compaction snapshot (chat_ui::chat_compaction_state). */
    private val chatCompaction = ChatCompactionStateController()
    /** Rust-owned preset prompt list snapshot (chat_ui::chat_presets_state). */
    private val chatPresets = ChatPresetsStateController()
    /** Rust-owned available model catalog snapshot (chat_ui::chat_models_state). */
    private val chatModels = ChatModelsStateController(
        initial = ModelCatalog.knownModels(ProviderKind.DEEPSEEK),
    )
    /** Rust-owned conversation settings snapshot (chat_ui::chat_conversation_settings_state). */
    private val chatConversationSettings = ChatConversationSettingsStateController(
        initial = ConversationSettings(
            model = ModelCatalog.find(ProviderKind.DEEPSEEK, ProviderKind.DEEPSEEK.defaultModel),
        ),
    )
    /** Rust-owned StoredSettings root (chat-runtime::chat_stored_settings_state via UniFFI). */
    private val chatStored = SettingsCore(null)
    /** Compose observation mirror of the Rust-owned settings root, not a second owner. */
    private var chatStoredSnapshot by mutableStateOf(ChatStoredSettingsSnapshotDto())
    /**
     * Compose display buffer for the active path. During a streaming turn it is
     * fed by [ConversationRuntime] events (delta append + commit replace); path
     * edits outside a turn rebuild it from Room exactly like before.
     */
    private val chatMessages = ConversationMirror()
    /** Applies runtime events (MessageDelta / MessageCommitted / Resync) to [chatMessages]. */
    private val displayProjector = ConversationDisplayProjector(chatMessages)
    /** Canonical conversation / message / turn state for the active streaming turn. */
    private val conversationRuntime = ConversationRuntime()
    /** Turn id of the runtime turn currently being streamed (for non-blocking Stop). */
    private var activeRuntimeTurnId: String? = null
    /** Read-only Compose view of the Rust-owned settings root. */
    private val stored: StoredSettings get() = chatStoredSnapshot.settings

    internal fun observeConversationWallpaper(id: String) = repository.observeConversationWallpaper(id)

    internal suspend fun saveConversationWallpaper(id: String, wallpaper: com.simplechat.app.data.ConversationWallpaper?) =
        repository.saveConversationWallpaper(id, wallpaper)

    /** 当前已收藏消息 id；操作栏据此切换书签图标。 */
    private val chatFavorites = ChatFavoritesStateController(viewModelScope, repository)
    val favoriteMessageIds: StateFlow<Set<String>> get() = chatFavorites.messageIds

    /** messageId → favoriteId，供长按选夹时查当前归属。 */
    val favoriteIdByMessage: StateFlow<Map<String, String>> get() = chatFavorites.idByMessage

    val favoriteFolders: StateFlow<List<com.simplechat.app.db.FavoriteFolderEntity>> =
        chatFavorites.folders

    val favoriteMemberships: StateFlow<List<com.simplechat.app.db.FavoriteMembershipEntity>> =
        chatFavorites.memberships

    fun toggleFavorite(messageId: String, folderIds: List<String> = emptyList()) {
        viewModelScope.launch {
            val existing = repository.favoriteForMessage(messageId)
            if (existing != null) repository.removeFavorite(existing.id)
            else repository.favoriteMessage(messageId, folderIds)
        }
    }

    /** 收藏跳转前的可达性检查（原消息/会话还在才跳，否则让 UI 提示"已删除"）。 */
    fun canJumpToFavorite(conversationId: String, messageId: String?, onResult: (Boolean) -> Unit) {
        viewModelScope.launch { onResult(repository.canJumpToFavorite(conversationId, messageId)) }
    }

    fun setFavoriteFolders(messageId: String, folderIds: List<String>) {
        viewModelScope.launch {
            val existing = repository.favoriteForMessage(messageId)
            if (existing == null) repository.favoriteMessage(messageId, folderIds)
            else repository.setFavoriteFolders(existing.id, folderIds)
        }
    }

    /**
     * 在「选择收藏夹」面板里新建收藏夹（与收藏页同一个面板、同一个按钮，docs/47 §47.20）。
     *
     * 面板自己通过 `observeFavoriteFolders` 刷新，不需要回调里手动重拉列表。
     */
    fun createFavoriteFolder(name: String, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch { onResult(repository.createFavoriteFolder(name) != null) }
    }

    /** Read-only Compose observation mirror of the Rust-owned message list. */
    val messages: List<UiMessage> get() = chatMessages.messages
    internal val imageDrafts = mutableMapOf<String, String>()

    internal val loadingWordsUseThemeColor: Boolean
        get() = stored.loadingWordsUseThemeColor

    internal fun loadingLabelFor(messageId: String): String? =
        chatLoading.loadingPhrase.takeIf { chatLoading.loadingMessageId == messageId }

    /** 当前会话 id；为空表示尚未落库的新对话。 */
    private var activeConversationId: String? by mutableStateOf(null)
    var currentConversationId: String?
        get() = activeConversationId
        private set(value) {
            activeConversationId = value
            savedState?.set(ActiveConversationStateKey, value)
        }

    /**
     * 当前会话标题（库里的值）。
     *
     * 顶栏**必须**用它，而不是从首条用户消息推导 —— 否则用户在抽屉里
     * 重命名之后，顶栏还显示旧标题，两边对不上。
     */
    var currentConversationTitle: String? by mutableStateOf(null)
        private set

    /**
     * 「新对话」的**待用标题** —— 用户在发出第一条消息之前就起好的名。
     *
     * 那一刻会话行还不存在，库里没有地方写；这个名字与草稿同一个处境（§35），
     * 一起记在 `drafts` 表的 [DraftEntity.NewConversation] 行里，进程被杀也不丢。
     * [ensureConversation] 建会话时一并用上。
     */
    private var pendingTitle: String? = null
    private var pendingMemoryEnabled: Boolean
        get() = chatFlags.pendingMemoryEnabled
        set(value) { chatFlags.setPendingMemoryEnabled(value) }
    private var openedMemoryEnabled: Boolean
        get() = chatFlags.openedMemoryEnabled
        set(value) { chatFlags.setOpenedMemoryEnabled(value) }
    /**
     * Null means a legacy conversation; new conversations freeze this contract at creation.
     * An unreadable contract is represented by an empty-tool [AgentSessionSnapshot.failClosed]
     * instance, so every tool gate stays shut instead of falling back to "unfrozen".
     */
    private val agentSession: AgentSessionSnapshot? get() = chatAgentSession.snapshot
    val toolsFrozen: Boolean get() = agentSession != null

    /**
     * True when the current conversation has a non-blank persisted contract that could not
     * be parsed (or uses an unsupported schema). Tools are already fail-closed in that case;
     * exposed so UI/diagnostics can tell it apart from a legacy conversation.
     */
    val agentSessionInvalid: Boolean get() = chatAgentSession.invalid
    val showConversationMemorySetting: Boolean get() = stored.crossChatMemory
    val conversationMemoryEnabled: Boolean
        get() = if (currentConversationId == null) pendingMemoryEnabled else openedMemoryEnabled

    init {
        viewModelScope.launch {
            val stored = repository.findDraftTitle(DraftEntity.NewConversation)
            pendingTitle = stored
            if (currentConversationId == null && currentConversationTitle == null) {
                currentConversationTitle = stored
            }
        }
        viewModelScope.launch {
            pendingMemoryEnabled = repository.findNewConversationMemoryEnabled()
        }
        viewModelScope.launch { repository.ensureDefaultFavoriteFolder() }
    }

    /**
     * 活跃路径的**修订号**：每当路径被整段重建（换版本 / 编辑 / 删除 / 分叉）就 +1。
     *
     * 界面用它来分辨"这次列表变化是**新内容**还是**换了条分支**" ——
     * 前者要跟到底部，后者要停在原处。用 `messages.size` 分辨不出来
     * （换版本时条数常常一样）。
     */
    var pathRevision: Int by mutableStateOf(0)
        private set

    /**
     * 是否正在切换会话（已切走、新会话的内容还在读）。
     *
     * 界面用它决定何时做交叉溶解与"落到最新一条" —— 这两件事都必须
     * 等新内容就位再做，否则溶的是旧内容、滚的是旧列表。
     */
    var switching: Boolean by mutableStateOf(false)
        private set

    // ── 上下文压缩（设计文档 §9.1.1③）────────────────────
    //
    // 核心约定：**只改变发给 API 的内容，绝不删除本地消息。**
    // 被压缩掉的原文在界面上照常显示、照常可编辑、照常导出。

    /** 当前会话生效的压缩摘要。null 表示未压缩。 */
    var compaction: CompactionEntity?
        get() = chatCompaction.compaction
        private set(value) { chatCompaction.setCompaction(value) }

    /**
     * 界面上应当呈现的摘要：必须在**当前活跃路径**上且有正文。
     *
     * [compaction] 保存的是"最后选中/刚生成的那一份"；切到别的分支后它可能不生效，
     * 但摘要行仍留在库里（切回来还能用）。请求装配与统计都走 `validCompaction`，
     * 面板必须与它们一致，否则会出现"显示已压缩、实际发的是全量"。
     */
    val activeCompaction: CompactionEntity?
        get() = validCompaction(messages, compaction)

    var compacting: Boolean by mutableStateOf(false)
        private set
    var compactionStatus: String? by mutableStateOf(null)
        private set

    private var compactJob: Job? = null
    private var compactGeneration = 0L
    /** 自动压缩每次越过阈值只尝试一次；用户主动取消或清空后也保持解除状态。 */
    private var autoCompactArmed = true
    private val serviceApi = ServiceApi()
    private val attachmentSizeCache = ConcurrentHashMap<String, Long>()
    private val attachmentSizeNegativeUntil = ConcurrentHashMap<String, Long>()

    var presets: List<Preset>
        get() = chatPresets.presets
        private set(value) { chatPresets.setPresets(value) }

    var settings: ConversationSettings
        get() = chatConversationSettings.settings
        private set(value) { chatConversationSettings.setSettings(value) }

    var isStreaming: Boolean by mutableStateOf(false)
        private set

    var imageSkipNotice: String?
        get() = chatNotices.imageSkipNotice
        private set(value) { chatNotices.setImageSkipNotice(value) }
    private var skippedNoVision = 0
    private var skippedUnreadable = 0
    private var skippedUnsupportedFiles = 0

    var retrySkipNotice: String?
        get() = chatNotices.retrySkipNotice
        private set(value) { chatNotices.setRetrySkipNotice(value) }

    fun dismissRetrySkipNotice() { retrySkipNotice = null }
    fun muteRetrySkipNotice() {
        dismissRetrySkipNotice()
        viewModelScope.launch { settingsStore.muteRetrySkipNotice() }
    }

    fun dismissImageSkipNotice() { imageSkipNotice = null }
    fun neverRemindImageSkip() {
        imageSkipNotice = null
        viewModelScope.launch {
            try { settingsStore.setShowImageSkipNotice(false) }
            catch (error: kotlinx.coroutines.CancellationException) { throw error }
            catch (error: Exception) {
                banner = error.userMessage()
            }
        }
    }

    var banner: String?
        get() = chatNotices.banner
        private set(value) { chatNotices.setBanner(value) }

    var models: List<ModelInfo>
        get() = chatModels.models
        private set(value) { chatModels.setModels(value) }

    /**
     * 用户选择的朗读音色（空 = 系统默认）。
     *
     * 值归 Rust 持有的 `StoredSettings` 根快照；这里只是只读投影，
     * 设置里换音色 → 流回来 → 朗读立即生效。
     */
    val ttsVoiceName: String get() = stored.ttsVoiceName

    val readAloudEnabled: Boolean get() = stored.readAloudEnabled

    val autoReadAloud: Boolean get() = stored.autoReadAloud
    private val replyCompletions = MutableSharedFlow<CompletedReply>(extraBufferCapacity = 1)
    val completedReplies = replyCompletions.asSharedFlow()

    fun toggleAutoReadAloud() {
        val next = !autoReadAloud
        viewModelScope.launch {
            try { settingsStore.setAutoReadAloud(next) }
            catch (error: kotlinx.coroutines.CancellationException) { throw error }
            catch (error: Exception) {
                banner = error.userMessage()
            }
        }
    }

    /**
     * DeepSeek **官方** TTS 的接入参数；null = 当前服务商不支持官方朗读。
     *
     * 只有「服务商 = DeepSeek 官方 + Base URL 指向官方域 + Key 已填」才非空 ——
     * 官方 `/v1/tools/tts` 只在官方域提供。界面据此：
     * - 设置页列不列 `Stella` / `Tide` 两个官方音色；
     * - 对话页显不显示朗读按钮（用户要求：不支持的 API 直接隐藏入口）。
     */
    val officialTts: DeepSeekTts.Config?
        get() = if (DeepSeekTts.isOfficialTtsVoiceAvailable(stored.providerId, stored.apiKey)) {
            DeepSeekTts.Config(stored.apiKey)
        } else {
            null
        }

    /** 第三方声音配置（朗读页配置的），连同聊天 key / 端点一起下发给播放器。 */
    val thirdPartyVoiceApi: com.simplechat.app.data.VoiceApiConfig?
        get() = stored.voiceApi
    val thirdPartyChatKey: String get() = stored.apiKey
    val thirdPartyChatBaseUrl: String get() = stored.baseUrl

    internal val officialAsr: DeepSeekAsr.Config?
        get() = DeepSeekAsr.configFor(stored.providerId, stored.baseUrl, stored.apiKey)

    /**
     * 实际生效的协议通道。
     *
     * 由「配置的档位 + 端点」共同决定（见 `ApiStyle.resolve`）：
     * `AUTO` 时 DeepSeek 官方走扩展通道（能拿到搜索 / 引用 / 服务端标题），
     * 其余端点走 OpenAI 兼容。
     */
    val defaultThinkingActive: Boolean
        get() {
            val model = settings.model
            if (!model.supportsThinking) return false
            if (apiStyle == ApiStyle.ANTHROPIC) return com.simplechat.app.net.claudeAdaptiveModel(model.id)?.canDisableThinking == false
            return model.reasoningWire == com.simplechat.app.net.ReasoningWire.EFFORT &&
                model.effortLevels?.none { it in com.simplechat.app.net.ReasoningWire.offLevels } == true
        }

    val supportsContinuation: Boolean
        get() = apiStyle == ApiStyle.ANTHROPIC && com.simplechat.app.net.claudeAdaptiveModel(settings.model.id) == null

    val apiStyle: ApiStyle
        get() = when (chatStoredSnapshot.apiStyle) {
            "OPENAI" -> ApiStyle.OPENAI
            "OPENAI_RESPONSES" -> ApiStyle.OPENAI_RESPONSES
            else -> ApiStyle.ANTHROPIC
        }

    private fun webSearchState(routeProfileId: String = stored.activeApiProfileId) = webSearchPlan(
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
     * 自动搜索对本会话是否实际生效。
     *
     * 已冻结的会话只有快照允许 `web_search` 时才算数 —— 否则把当前 profile 切到自动搜索
     * 模型就会绕过冻结、把会话从未启用的搜索重新打开。旧会话（无快照）仍按路由判断。
     */
    val automaticWebSearch: Boolean get() = webSearchState().automatic

    val supportsWebSearch: Boolean get() = webSearchState().supports
    val attachmentSettings: StoredSettings get() = stored.copy(modelId = settings.model.id)

    /** Keep the optimistic switch until DataStore acknowledges this write or the profile changes. */
    private data class PendingSearchSwitch(val profileId: String, val enabled: Boolean, val writeId: String)
    private var pendingSearchSwitch: PendingSearchSwitch?
        get() = chatTransient.pendingSearchSwitchProfileId?.let { profileId ->
            PendingSearchSwitch(
                profileId = profileId,
                enabled = chatTransient.pendingSearchSwitchEnabled,
                writeId = chatTransient.pendingSearchSwitchWriteId ?: "",
            )
        }
        set(value) {
            if (value == null) chatTransient.clearPendingSearchSwitch()
            else chatTransient.setPendingSearchSwitch(value.profileId, value.enabled, value.writeId)
        }
    private var searchSwitchWrite: Job? = null
    val webSearch: Boolean get() = pendingSearchSwitch
        ?.takeIf { it.profileId == stored.activeApiProfileId }?.enabled ?: stored.webSearch

    /**
     * 本会话这一轮真正生效的手动联网开关，与请求装配（`startStream` 的 `liveSearchSwitch`）
     * 同源：已冻结的会话以快照为准；旧会话要求仍是发起请求时的 profile 才认当前开关。
     */
    private fun liveSearchSwitch(routeProfileId: String = stored.activeApiProfileId): Boolean =
        webSearchState(routeProfileId).liveSwitch

    /**
     * 界面上应显示的联网搜索状态（含自动搜索），与请求此刻会不会联网同源。
     *
     * 已冻结的会话换 profile 后仍以快照为准：快照允许 `web_search` 时即使新 profile 的
     * 手动开关是关的，也仍然显示为开；快照不允许时，即使旧开关/自动搜索原本是开的也显示为关。
     * UI 的输入栏激活态与思考面板开关状态都应读本属性（而不是 [webSearch] / 路由自动搜索）。
     */
    val effectiveWebSearch: Boolean
        get() = webSearchState().effective

    /**
     * 联网开关当前是否可拨动：通道支持、不是自动搜索、且该会话尚未冻结工具。
     * 与 [toggleWebSearch] 的守卫保持同一套判断；UI 的点击/开关 enabled 应读本属性。
     */
    val canToggleWebSearch: Boolean
        get() = webSearchState().canToggle

    /**
     * 思考过程展示策略（设置页「对话行为」）。
     *
     * 只影响展示：生成中看 [ThinkingDisplaySettings.effectiveDuring]，
     * 思维链收口后看 [ThinkingDisplaySettings.effectiveAfter]。
     */
    val thinkingDisplay: ThinkingDisplaySettings get() = stored.thinkingDisplay

    /**
     * 逐条手动展开状态：`messageId -> 是否展开`，归纯 Kotlin `ThinkingOverridesMachine`
     * 所有（原 Rust `chat_ui::thinking_overrides`，第 12 个有状态 UI 注册表）。
     * 插入顺序、1000 上限淘汰、清空全部在状态机；Compose 每次读 [thinkingOverrides]
     * 得到由快照派生的 LinkedHashMap。
     *
     * 纯 UI 瞬态，只活在进程内：滑出屏幕、切换会话、旋转都不丢；
     * 进程重建后回到全局策略（与流式状态不落库同一哲学，见 docs/42 §52.9）。
     */
    private val thinkingOverridesController = ThinkingOverridesController()
    val thinkingOverrides: Map<String, Boolean> get() = thinkingOverridesController.overrides

    /** 用户手动展开 / 折叠某条消息的思考面板。 */
    fun setThinkingExpanded(messageId: String, expanded: Boolean) {
        thinkingOverridesController.setExpanded(messageId, expanded)
    }

    /** 丢弃某条消息的手动状态（重试同 id 重来时调用）。 */
    fun clearThinkingOverride(messageId: String) {
        thinkingOverridesController.clear(messageId)
    }

    /** 时间感知开关：每轮在请求尾部注入当前时间上下文（docs/43）。 */
    val timeAwareness: Boolean get() = stored.timeAwareness

    /**
     * 本轮的时间事实（docs/43 §53.6.1）。
     *
     * 同一轮内的多次模型请求（Agent loop / 重试）复用同一份，避免尾注在轮次之间变化破坏缓存；
     * 新一轮开始时在 [startStream] 清空。不落库。
     */
    private var turnTimeFacts: com.simplechat.app.data.TimeFacts? = null

    /**
     * 本轮**尾部**注记：时间上下文；拿不到时退回只含日期的锚点句。
     *
     * ⚠️ 这条注记只能贴在最新 user 消息附近（OpenAI 通道是紧邻它的独立 `system`
     * 消息，Anthropic 通道追加到该 user 内容尾部）。**绝不能进 `system` 或第一条消息**：
     * 本地零点换日期会让服务端从第一个 token 起就失配，整段历史重新 prefill ——
     * 1.2.5 / 1.2.6 用户反馈的"过了零点所有缓存重新命中"就是日期被写进了头部。
     */
    private suspend fun turnTailNote(
        today: java.time.LocalDate,
        includeDate: Boolean = true,
        includeWeekday: Boolean = true,
        dateFromReminder: Boolean = false,
    ): String = com.simplechat.app.data.TimeContext.tailNote(
        facts = turnTimeFactsInternal(),
        today = today,
        includeDate = includeDate,
        includeWeekday = includeWeekday,
        dateFromReminder = dateFromReminder,
    )

    private suspend fun turnTimeFactsInternal(): com.simplechat.app.data.TimeFacts? {
        turnTimeFacts?.let { return it }
        if (!timeAwareness) return null
        val conversationId = currentConversationId ?: return null
        val now = System.currentTimeMillis()
        // 本轮正在处理的 user 消息是最新一条；它的时间由库里的 createdAt 提供。
        val lastUser = messages.lastOrNull { it.role == MessageRole.USER }
        val before = lastUser?.createdAt?.takeIf { it > 0L } ?: now
        val exclude = lastUser?.id.orEmpty()
        val lastMessageAt = runCatching {
            repository.lastMessageAtBefore(conversationId, before, exclude)
        }.getOrNull()
        val conversationStart = runCatching { repository.conversationCreatedAt(conversationId) }.getOrNull()
        val facts = com.simplechat.app.data.TimeFacts(
            nowMillis = now,
            zone = java.time.ZoneId.systemDefault(),
            cjk = Res.bool(R.bool.ui_is_cjk),
            lastMessageAtMillis = lastMessageAt,
            conversationStartMillis = conversationStart,
        )
        turnTimeFacts = facts
        return facts
    }

    /** 长按输入框开始语音输入（设置页可关）。 */
    val holdToTalk: Boolean get() = stored.holdToTalk

    /**
     * 已经向服务端要过标题的会话。
     *
     * 与 [titleGeneratedFor] 同一个作用：**每个会话只试一次**。
     * 标题不值得为它反复烧 token，兜底标题本来就是能看的。
     */
    private var serverTitleRequestedFor: String? = null

    /** 切换智能搜索（输入栏那个开关）。立即落库，下次启动保持。 */
    fun toggleWebSearch() {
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

    var refreshingModels: Boolean by mutableStateOf(false)
        private set

    var modelHint: String?
        get() = chatNotices.modelHint
        private set(value) { chatNotices.setModelHint(value) }

    private var streamJob: Job? = null
    private var streamGeneration = 0L
    private val imageGenerationApi = ImageGenerationApi()

    /** 会话切换任务；`send()` 会等它完成，避免把消息插进半成品列表。 */
    private var switchJob: Job? = null
    private val sendMutex = Mutex()

    /** 会话级设置（补充提示词 / 预设勾选）的防抖落库任务。 */
    private var settingsPersistJob: Job? = null

    /**
     * 会话标题的观察任务。
     *
     * 标题**只有库里的那一列是真相** —— 顶栏、抽屉、对话设置里的名称框
     * 都从它读。这里订阅当前会话那一行，三种改名方式（抽屉重命名 /
     * AI 起名 / 名称框）都从库流回来，不可能各说各话。
     *
     * 早先 `currentConversationTitle` 是个只在切会话时同步一次的内存副本：
     * 从抽屉改名后**顶栏停在旧标题上**，而且只有顶栏看得出来，
     * 越看越像"抽屉写错了"。
     */
    private var titleObserverJob: Job? = null

    /** 会话切换的世代号，用于丢弃过期的加载结果。 */
    private var switchGeneration = 0

    private var stoppedByUser = false
    /**
     * 上下文占用的生成侧状态（记忆注入、临时工具历史）。
     *
     * 状态机与 generation 校验都在 [ContextUsageTracker] 里；这里只保留一个普通属性，
     * 不直接读写它的内部字段也不在 `finally` 里手工清零。必须在 init 之前初始化：
     * 下面的统计协程会在当前线程同步读取 [ContextUsageTracker.state]。
     * （main d6234ea/2661b07/2cf9a85 同步）
     */
    private val contextUsageTracker = ContextUsageTracker()

    private val providerKind: ProviderKind
        get() = when (chatStoredSnapshot.providerKind) {
            "OPENCODE_GO" -> ProviderKind.OPENCODE_GO
            "CUSTOM" -> ProviderKind.CUSTOM
            else -> ProviderKind.DEEPSEEK
        }

    init {
        viewModelScope.launch {
            settingsStore.flow.collect { value ->
                applyStored(value)
            }
        }
        viewModelScope.launch {
            repository.observePresets().collect { presets = it }
        }

        /*
         * 上下文统计：消息 / 设置 / 预设 / 压缩任何一个变了就重算，
         * 但**防抖 + 后台线程**（原因见 contextStats 的说明）。
         *
         * 用 `collectLatest` + `delay` 而不是 `debounce`：后者是 FlowPreview API，
         * 而这里要的语义就是"新输入来了就取消上一次等待"，两行代码说清楚。
         *
         * ⚠️ 这个 init 块**必须声明在 `settings` 等状态之后**：Kotlin 按声明顺序
         * 初始化属性，而 `Main.immediate` 的 `launch` 会当场执行到第一个挂起点 ——
         * 放在前面会读到还没赋值的委托（真机表现为启动即 NPE）。
         */
        viewModelScope.launch {
            var weights = emptyMap<String, MessageWeight>()
            snapshotFlow {
                StatsInput(
                    messages = messages.toList(),
                    settings = settings,
                    presets = presets,
                    compaction = compaction,
                    toolHistoryModelId = toolHistoryModelId(),
                    autoCompactThresholdPercent = stored.autoCompactThresholdPercent,
                    conversationId = currentConversationId,
                    route = stored,
                    apiStyle = apiStyle,
                    webSearch = webSearch,
                    contextUsage = contextUsageTracker.state,
                    memoryEnabled = conversationMemoryEnabled,
                    webSearchAllowed = agentSession?.allows(AgentSessionSnapshot.TOOL_WEB_SEARCH) ?: true,
                    imageGenerationAllowed = agentSession?.allows(AgentSessionSnapshot.TOOL_IMAGE_GENERATION) ?: true,
                )
            }
                .collectLatest { input ->
                    delay(ContextStatsDebounceMs)
                    val (stats, currentWeights) = withContext(Dispatchers.Default) { computeContextStats(input, weights) }
                    weights = currentWeights
                    contextStats = stats
                }
        }
    }

    /**
     * 发送前自动压缩。
     *
     * 在真实请求发出前执行，这样新回复气泡已经存在，加载词可以明确显示“自动压缩中”。
     * 条件里包含“确实有可压缩的历史”，摘要本身很大或只剩最近几条时不会发起必败请求。
     */
    private suspend fun autoCompactBeforeStream(
        conversationId: String,
        replyId: String,
        generation: Int,
    ): Boolean {
        val input = StatsInput(
            messages = messages.toList(),
            settings = settings,
            presets = presets,
            compaction = compaction,
            toolHistoryModelId = toolHistoryModelId(),
            autoCompactThresholdPercent = stored.autoCompactThresholdPercent,
            conversationId = currentConversationId,
            route = stored,
            apiStyle = apiStyle,
            webSearch = webSearch,
            contextUsage = contextUsageTracker.state,
            memoryEnabled = conversationMemoryEnabled,
            webSearchAllowed = agentSession?.allows(AgentSessionSnapshot.TOOL_WEB_SEARCH) ?: true,
            imageGenerationAllowed = agentSession?.allows(AgentSessionSnapshot.TOOL_IMAGE_GENERATION) ?: true,
        )
        val stats = withContext(Dispatchers.Default) {
            computeContextStats(input, emptyMap()).first
        }
        if (stats.usedTokens < stats.autoCompactThresholdTokens) {
            autoCompactArmed = true
            return false
        }
        if (!autoCompactArmed || compacting || switching) return false
        if (currentConversationId != conversationId || generation != switchGeneration) return false
        if (!stored.hasKey && providerKind != ProviderKind.OPENCODE_GO) return false
        if (!hasCompactableHistory(
                input.messages,
                validCompaction(input.messages, input.compaction),
                stats.windowTokens,
                input.autoCompactThresholdPercent,
            )
        ) {
            return false
        }
        autoCompactArmed = false
        chatLoading.showLoading(replyId, Res.get(R.string.auto_compacting))
        startCompaction(CompactionDetailLevel.BALANCED, automatic = true)
        if (compactJob == null) {
            chatLoading.clearLoading()
            return false
        }
        isStreaming = true
        compactJob?.join()
        isStreaming = false
        return true
    }

    /** DeepSeek Flash 的官方扩展通道才会回传 read_link 工具历史。 */
    private fun toolHistoryModelId(): String? {
        val baseUrl = stored.baseUrl.ifBlank { providerKind.defaultBaseUrl }
        if (apiStyle != ApiStyle.ANTHROPIC || !isOfficialDeepSeekEndpoint(baseUrl)) return null
        return effectiveModelId(baseUrl, settings.model.id).takeIf { it == DEEPSEEK_FLASH }
    }

    /**
     * 发送前预算补上文件引用的正文成本。
     *
     * 内联附件已经由 payload 估算覆盖；`file_id` 在 payload 里只有引用，
     * 因此这里补文档正文或远程图片的视觉成本。仅限有 `file_id` 的附件，避免重复计算。
     */
    private fun outgoingAttachmentBudgetTokens(): Long {
        val active = validCompaction(messages, compaction)
        return referencedAttachmentTokenEstimate(
            orderedOutgoingMessages(messages, active)
                .flatMap { it.attachments },
        ).toLong()
    }

    private fun applyStored(value: StoredSettings) {
        // Rust owns the stored snapshot and the endpoint/catalog transition
        // state that used to live in six `previous*` fields here.
        val applied = publishStoredSettings(value) ?: return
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
    private fun publishStoredSettings(value: StoredSettings): ChatStoredSettingsSnapshotDto? =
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

    // ── 会话切换 ──────────────────────────────────────────

    /**
     * 订阅某个会话的标题。
     *
     * 这是标题**唯一的写入者**：三种改名方式都只写库，界面侧一律由这里回流。
     * 切换会话时重订（旧的取消），所以回调里再核对一次 `currentConversationId`
     * 防止快切时旧会话的标题盖上来。
     */
    private fun observeTitle(conversationId: String) {
        titleObserverJob?.cancel()
        titleObserverJob = viewModelScope.launch {
            repository.observeConversation(conversationId).collect { entity ->
                if (currentConversationId == conversationId) {
                    currentConversationTitle = entity?.title
                }
            }
        }
    }

    /**
     * 重命名当前会话（对话设置里的名称框用）。
     *
     * 只写库，**不在这里改 `currentConversationTitle`** —— 写了会变成
     * 第二个真相，而 [observeTitle] 那边马上会把库里的值送回来。
     * 名称框自身有防抖，这里按"每次调用都落库"理解即可。
     *
     * ⚠️ **会话还没建时例外**：那一刻库里没有行可写，内存里这份就是唯一的真相
     * （§35 同一个处境）。名字先当**待用标题**记下并落库，[ensureConversation]
     * 建会话时一并用上 —— 于是"发第一条消息之前起好名"就成立了。
     */
    fun renameCurrentConversation(title: String) {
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

    fun setConversationMemoryEnabled(enabled: Boolean) {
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

    /**
     * 切换会话。
     *
     * **id 与列表清空是同步做的，只有"读回来填入"这一步是异步的** ——
     * 早先整个切换都在协程里、且跨了两次挂起点，于是存在两个致命窗口：
     *
     * - `currentConversationId` 已改成新会话、但列表还是旧的 → 新消息被追加进旧列表
     * - 列表已清空、但 `addAll` 还没跑 → 新消息先入列，历史被追加到它**后面**，顺序颠倒
     *
     * 另外用 [switchGeneration] 丢弃过期结果：快速连点两个会话时，
     * 先发的那次加载不能覆盖后发的。
     */
    /**
     * 会话内搜索定位状态（当前目标 / 请求令牌 / ready / 推理命中 + 单调计数）
     * 归纯 Kotlin `ChatSearchMachine` 所有（原 Rust `chat_ui::chat_search`，第 13 个
     * 有状态 UI 注册表）。Compose 只读 [searchTarget]（由快照映射的 SearchTarget）；
     * 高亮绘制、滚动定位与 `repository.revealSearchMessage` 等副作用仍在 Kotlin。
     */
    private val searchController = ChatSearchController()
    val searchTarget: SearchTarget? get() = searchController.target

    fun markSearchReady(request: Long) {
        searchController.markReady(request)
    }

    fun dismissSearch() { searchController.dismiss() }

    /**
     * 把会话行里冻结的契约恢复成内存状态。
     *
     * - 空列 = 旧会话（v19 之前）：不冻结，继续按当前 profile 的开关走；
     * - 合法快照：按快照放行/禁用工具；
     * - 非空但坏掉 / schemaVersion 不认识：**fail-closed** —— 冻结为空工具集（界面也因此
     *   不可拨动开关），并记一条诊断。绝不能退化成 legacy，否则坏数据等于把工具全部放开。
     *
     * 库里那串坏数据原样保留（不覆盖），方便从导出/诊断里查因；分叉会原样带走它，
     * 打开分叉同样 fail-closed。
     */
    private fun restoreAgentSession(conversation: ConversationEntity) {
        val invalidReason = chatAgentSession.load(
            raw = conversation.agentSession,
            providerId = conversation.provider,
            modelId = conversation.model,
            apiStyleId = apiStyle.name,
            createdAt = conversation.createdAt,
        )
        if (invalidReason != null) {
            Diagnostics.log(
                "AGENT",
                "session_invalid conversation=${diagnosticToken(conversation.id)} " +
                    "reason=${diagnosticToken(invalidReason)} tools=disabled",
            )
        }
    }

    fun openConversation(id: String, targetMessageId: String? = null, query: String = "", reasoningMatch: Boolean = false) {
        if (id == currentConversationId && targetMessageId == null) return
        // 状态机分配单调递增的 request 令牌并安装目标；null/空白 id 清空目标但保留计数。
        searchController.request(targetMessageId, query, reasoningMatch)
        imageSkipNotice = null
        retrySkipNotice = null
        // Capture the outgoing stream job before stop() clears the field: its
        // NonCancellable finalization may still be committing the partial reply.
        val finishingStream = streamJob
        stop()
        cancelCompaction()
        switchJob?.cancel()

        val generation = ++switchGeneration
        currentConversationId = id
        // 目标会话的冻结契约要读库后才知道。加载期间（以及加载失败时）先冻结成"无工具"：
        // 沿用上一个会话的快照，可能把本会话已冻结的工具重新放开；读成功后再由
        // restoreAgentSession 覆盖成真实契约。
        chatAgentSession.failClosed(
            providerId = stored.providerId,
            modelId = settings.model.id,
            apiStyleId = apiStyle.name,
        )
        // 换会话 = 换一轮上下文：上一轮的用量与缓存命中率不再适用
        lastUsage = null
        // 标题立刻开始观察；下面那句清空只是防止旧标题残留一帧
        observeTitle(id)
        switching = true
        compaction = null
        autoCompactArmed = true
        currentConversationTitle = null

        switchJob = viewModelScope.launch {
            try {
            runCatching { finishingStream?.join() }
            val conversation = repository.findConversation(id)
            if (generation != switchGeneration) return@launch
            if (conversation == null) {
                newConversation()
                return@launch
            }
            if (targetMessageId != null && !repository.revealSearchMessage(id, targetMessageId)) {
                // 收藏指向的消息已彻底删除 / 不在可导航树里：打开会话即可，不把定位失败当加载失败。
                searchController.dismiss()
            }

            /*
             * P1-2b：上次进程被杀留下的 STREAMING 行先交给 ConversationRuntime 收尾——
             * load(turn=Cancelling) → finishTurn(Cancelled) 提交已收到的部分内容并落 Room。
             * 其它分支上的遗留流式行仍由 resolveDanglingStreams 清理。
             */
            val rawLoaded = repository.loadActivePath(id)
            val recovered = recoverDanglingTurn(id, rawLoaded)
            repository.resolveDanglingStreams(id)
            // Any remaining STREAMING row (for example an older abandoned branch)
            // was just settled by resolveDanglingStreams; reflect that in the display.
            val settled = recovered.map { message ->
                if (message.status == MessageStatus.STREAMING) message.copy(status = MessageStatus.STOPPED) else message
            }
            // The previous conversation is still visible here. Persist the metadata, but do not
            // patch that visible list by message ID before this conversation is published.
            val loaded = backfillAttachmentSizes(
                settled,
                stored,
                timeoutMillis = 5_000,
                syncVisible = false,
            )

            /*
             * 只认当前路径上生效的那份摘要。多份摘要可能来自不同分支，
             * 原先的 `lastOrNull()` 既没有排序、也不看 boundary，可能把别的分支的摘要
             * 当成当前摘要显示/使用。行本身不删：切回对应分支时还能重新选中。
             */
            val loadedCompaction = selectCompaction(loaded, repository.getCompactions(id))
            val loadedPresetIds = repository.getEnabledPresetIds(id)

            if (generation != switchGeneration) return@launch

            /*
             * ★ **先预热，再交给界面。**
             *
             * Markdown 解析是同步的（见 `MarkdownText` 的 `MarkdownStateCache`），
             * 一条长消息第一次组合会在**主线程**逐块解析 —— 五百条消息的会话里，
             * 这一步能吃掉几十毫秒，正好压在"侧边栏收起"和转圈动画上：
             * 动画自己也会卡，转圈就白转了。
             *
             * 所以把"打开就能看到的那几条"（贴底打开 = 尾部）在**后台**先解析好，
             * 再 publish 给界面。列表真正组合时只命中缓存，主线程保持空闲，
             * 转圈因此是顺的。
             */
            if (targetMessageId == null) withContext(Dispatchers.Default) {
                for (body in historyPrewarmBodies(loaded, before = loaded.size)) warmMarkdownCache(body)
            }

            if (generation != switchGeneration) return@launch

            /*
             * ⚠️ **列表是"先读回来、再整份替换"，不是"先清空"**。
             *
             * 早先是 `messages.clear()` 同步做、`addAll` 异步做 ——
             * 中间那一帧列表是空的，界面会闪一下空态（"一起创作吧"），
             * 快速连点会话时尤其明显。
             *
             * 代价是这一小段窗口里列表还是上一个会话的内容（几十毫秒）。
             * 用户在这个窗口里发消息基本不可能；真发生了也只会体现在画面上，
             * 数据是写进新会话的，下一次 reloadPath 就对齐了。
             */
            chatMessages.replaceAll(loaded)

            compaction = loadedCompaction
            openedMemoryEnabled = conversation.memoryEnabled
            restoreAgentSession(conversation)
            // 顺手填一次，避免标题晚一帧才出来；**真相仍是 observeTitle 那条流**
            currentConversationTitle = conversation.title
            settings = settings.copy(
                mode = conversation.mode.toConversationModeSafe(),
                systemPrompt = conversation.systemPrompt.orEmpty(),
                /*
                 * ⚠️ 预设挂载**必须读回来**。
                 *
                 * 先前漏了这一步：预设只在内存里活着，切走再切回来
                 * `enabledPresetIds` 就空了 —— 「最终提示词」里预设那一段
                 * 凭空消失，请求也就少发了。
                 */
                enabledPresetIds = loadedPresetIds,
            )
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                if (generation == switchGeneration) {
                    chatMessages.clear()
                    banner = Res.get(R.string.conversation_load_failed, error.userMessage())
                }
            } finally {
                if (generation == switchGeneration) switching = false
            }
        }
    }

    fun newConversation() {
        searchController.dismiss()
        stop()
        cancelCompaction()
        switchJob?.cancel()
        ++switchGeneration
        titleObserverJob?.cancel()
        currentConversationId = null
        chatAgentSession.clear()
        // 「新对话」的待用标题还在（与草稿一样，不因为点了新建就被吞掉）
        currentConversationTitle = pendingTitle
        compaction = null
        autoCompactArmed = true
        chatMessages.clear()
        banner = null
        imageSkipNotice = null
        retrySkipNotice = null
        switching = false
        settings = settings.copy(systemPrompt = "")
    }

    // ── 设置 ──────────────────────────────────────────────

    fun updateSettings(next: ConversationSettings) {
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

    fun dismissBanner() {
        banner = null
    }

    fun refreshModels() {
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

    // ── 发送 ──────────────────────────────────────────────

    fun send(prompt: String, attachments: List<Attachment> = emptyList(), onPersisted: () -> Unit = {}) {
        val text = prompt.trim()
        // 允许「只有附件、没有文字」—— 丢一张图进来说"看看这个"是最自然的用法
        if ((text.isEmpty() && attachments.isEmpty()) || isStreaming || switching) return

        if (!stored.hasKey && providerKind != ProviderKind.OPENCODE_GO) {
            banner = Res.get(R.string.error_no_api_key)
            return
        }

        /*
         * 还没选模型就发：自定义服务商的 `defaultModel` 是空串，而请求里的
         * `model` 字段一旦为空，服务端只会回一句看不懂的 400。在这里拦下来
         * 并直接说"去哪儿选"。
         */
        if (stored.modelId.isBlank()) {
            banner = Res.get(R.string.error_no_model)
            return
        }

        if (compacting) cancelCompaction()
        banner = null
        imageSkipNotice = null

        val requestedGeneration = switchGeneration
        viewModelScope.launch {
            if (!sendMutex.tryLock()) return@launch
            try {
                // 会话还在切换 → 等它读完再发，否则消息会被插进半成品列表（顺序颠倒）
                switchJob?.join()
                if (requestedGeneration != switchGeneration) return@launch
                val conversationId = ensureConversation(requestedGeneration) ?: return@launch
                val generation = requestedGeneration
                val model = settings.model.id

                val user = repository.appendUserMessage(conversationId, text, attachments)
                if (generation != switchGeneration || conversationId != currentConversationId) return@launch
                onPersisted()
                // 首条用户消息会触发库里自动命名，顶栏同步一次
                currentConversationTitle = repository.findConversation(conversationId)?.title
                if (generation != switchGeneration || conversationId != currentConversationId) return@launch
                chatMessages.append(user)

                // 回复挂在**刚发的这条**下面
                val assistantId = repository.beginAssistantMessage(
                    conversationId = conversationId,
                    parentId = user.id,
                    // 记下这条是谁写的 —— 事后换模型时，历史才分得清
                    model = model,
                )
                if (generation != switchGeneration || conversationId != currentConversationId) return@launch
                chatMessages.append(UiMessage(
                    id = assistantId,
                    role = MessageRole.ASSISTANT,
                    content = "",
                    reasoning = "",
                    status = MessageStatus.STREAMING,
                    parentId = user.id,
                    /*
                     * 这条内存对象是**手工构造**的，不走 `MessageEntity.toUi()`，
                     * 所以字段要一个个搬 —— 漏掉一个，它就会在整段流式期间缺失。
                     * （`model` 就漏过一次：库里写了、界面上看不到。）
                     *
                     * 重新生成那条路径没这个问题：它走 `reloadPath` 从库读回来。
                     */
                    model = model,
                ))

                stoppedByUser = false
                autoCompactBeforeStream(conversationId, assistantId, generation)
                if (stoppedByUser) {
                    patch(assistantId) { it.copy(status = MessageStatus.STOPPED) }
                    runCatching {
                        repository.finishMessage(
                            id = assistantId,
                            content = "",
                            reasoning = null,
                            status = MessageStatus.STOPPED,
                        )
                    }
                    return@launch
                }
                if (generation != switchGeneration || conversationId != currentConversationId) return@launch
                startStream(conversationId, assistantId)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.e("SimpleChat/Send", "Preparing message failed", error)
                banner = Res.get(R.string.error_send_failed, error.userMessage())
            } finally {
                sendMutex.unlock()
            }
        }
    }

    /**
     * 新建会话时冻结的工具契约。
     *
     * 三个工具与请求路由同源，不能各算各的：`web_search`（自动搜索或当前 profile 下手动
     * 开关实际生效）、`image_generation`（独立图片 API 或原生 Responses / Gemini 路由）与
     * `cross_chat_memory`（全局跨会话记忆开关）的判定归 Rust `agent_session_plan`。
     *
     * 只有 [agentSession] 为 null 时 [effectiveWebSearch] 才等于"此刻设置下的有效状态"，
     * 所以调用前必须先清掉旧快照（见 [ensureConversation]）。
     */
    private fun buildAgentSessionSnapshot(): AgentSessionSnapshot = AgentSessionSnapshot.freeze(
        providerId = stored.providerId,
        baseUrl = stored.baseUrl.ifBlank { providerKind.defaultBaseUrl },
        modelId = settings.model.id,
        apiStyle = apiStyle.name,
        webSearch = webSearch,
        hasConfiguredSearchApi = stored.hasConfiguredSearchApi,
        crossChatMemory = stored.crossChatMemory,
        imageGenEnabled = stored.imageGenApi.enabled,
        nativeResponsesEnabled = stored.imageGenApi.nativeResponsesEnabled,
    )

    /**
     * 取当前会话；**已被删除就当作新对话**。
     *
     * 用户在抽屉里删掉正在看的会话时，`currentConversationId` 会短暂指向
     * 一个不存在的 id —— 此时直接往它下面插消息会撞外键约束。
     * 这里顺手把内存状态清干净，界面也就自然回到空态。
     */
    private suspend fun ensureConversation(generation: Int): String? {
        val existing = currentConversationId
        val exists = existing != null && repository.findConversation(existing) != null
        if (generation != switchGeneration) return null
        if (exists) return existing

        // 走到这里要么是新对话，要么原会话已被删除：先清掉上一会话的快照，再按当前设置
        // 重新冻结 —— 否则 [effectiveWebSearch] 会读到旧快照，把旧契约写进新会话。
        chatAgentSession.clear()
        chatMessages.clear()
        compaction = null
        val memoryEnabled = pendingMemoryEnabled
        val snapshot = buildAgentSessionSnapshot()
        val id = repository.createConversation(
            mode = settings.mode,
            provider = providerKind.name,
            model = settings.model.id,
            systemPrompt = settings.systemPrompt,
            // 勾好的预设要跟着一起落库，否则第一条消息之后就再也找不回来了
            enabledPresetIds = settings.enabledPresetIds,
            // 用户在发第一条消息之前就起好了名 → 直接用它，不再让 AI 起
            title = pendingTitle ?: Res.get(R.string.conversation_default_title),
            memoryEnabled = memoryEnabled,
            agentSession = AgentSessionSnapshot.encode(snapshot),
        )
        // 建库期间用户可能已经切走：只有仍是同一世代时才把新契约放进内存，
        // 否则会覆盖刚恢复好的目标会话快照（旧代码在世代判断前就写了）。
        if (generation != switchGeneration) return null
        chatAgentSession.set(snapshot)
        if (pendingTitle != null) {
            // 名字是用户起的，`maybeGenerateTitle` 不该覆盖它
            titleGeneratedFor = id
            pendingTitle = null
            viewModelScope.launch {
                repository.saveDraftTitle(DraftEntity.NewConversation, null)
            }
        }
        openedMemoryEnabled = memoryEnabled
        currentConversationId = id
        pendingMemoryEnabled = true
        viewModelScope.launch { repository.saveNewConversationMemoryEnabled(true) }
        // 新会话刚建出来，标题也要开始观察（首条消息会触发库里自动命名）
        observeTitle(id)
        val title = repository.findConversation(id)?.title
        if (generation != switchGeneration) return null
        currentConversationTitle = title
        return id
    }

    /**
     * 从库里重新读一遍活跃路径。
     *
     * 树的增删改一律走这里，而不是在内存列表上原地修补 ——
     * 切换版本会**整段替换下游**（旧分支的子树让位给新分支的），
     * 原地修补要处理的组合太多，读一遍反而又快又不会错。
     */
    private suspend fun reloadPath(conversationId: String, beforePublish: () -> Unit = {}) {
        val generation = switchGeneration
        val path = repository.loadActivePath(conversationId)
        if (conversationId != currentConversationId || generation != switchGeneration) return
        /*
         * 路径变了，生效的摘要也可能变：分支 A 的摘要切到分支 B 后失效，
         * 切回 A 又该恢复。所以每次都按当前路径重选一份，而不是继续沿用旧引用。
         */
        val summaries = repository.getCompactions(conversationId)
        if (conversationId != currentConversationId || generation != switchGeneration) return
        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
            beforePublish()
            chatMessages.replaceAll(path)
            compaction = selectCompaction(path, summaries)
            pathRevision++
        }
    }

    // ── 上下文压缩 ────────────────────────────────────────

    /**
     * 压缩上下文：把较早的对话交给模型总结成「前情提要」。
     *
     * 三件事刻意分开：
     * - **不删本地消息** —— 压缩只影响 `buildRequestMessages()` 里挑哪些发出去
     * - **通常保留最近 6 条完整消息** —— 最近的对白是文风与语气的锚，
     *   被摘要成"他们继续交谈"会立刻丢失质感
     * - **摘要可读可改** —— AI 记错人名地名时用户能直接修正（见 [updateCompactionSummary]）
     */
    fun compactContext() {
        compactContext(CompactionDetailLevel.BALANCED)
    }

    fun compactContext(detail: CompactionDetailLevel) {
        startCompaction(detail, automatic = false)
    }

    private fun startCompaction(detail: CompactionDetailLevel, automatic: Boolean) {
        if (compacting || isStreaming || switching) return
        val conversationId = currentConversationId ?: return
        val model = settings.model
        val baseUrl = stored.baseUrl.ifBlank { providerKind.defaultBaseUrl }
        val apiKey = stored.apiKey
        val headers = providerKind.headersFor(openCodeSessionId)
        val selectedApiStyle = apiStyle
        banner = null
        imageSkipNotice = null
        compactJob = viewModelScope.launch {
            try {
                compactHistory(conversationId, model, baseUrl, apiKey, headers, selectedApiStyle, detail = detail)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                val noNewHistory = (error as? com.simplechat.app.data.AppTextException)?.text?.resId in
                    setOf(R.string.compact_no_new_history, R.string.compact_too_few)
                if (currentConversationId == conversationId && !(automatic && noNewHistory)) {
                    banner = compactionErrorText(error)
                }
            } finally {
                if (!compacting && currentConversationId == conversationId) compactJob = null
            }
        }
    }

    /**
     * 远程文档在聊天请求里能通过 `file_id` 被模型读取，但旧压缩路径只拼接文本。
     * 这里先单独把这些文件再次作为 file block 发给当前模型，产出可放入摘要输入的
     * 内容提要；失败时在创建任何 checkpoint 之前终止，原摘要和消息保持不变。
     */
    private suspend fun readRemoteAttachmentsForCompaction(
        attachments: List<Attachment>,
        model: ModelInfo,
        baseUrl: String,
        apiKey: String,
        headers: Map<String, String>,
        selectedApiStyle: ApiStyle,
        contextWindow: Int,
    ): Map<String, String> {
        if (attachments.isEmpty()) return emptyMap()
        val result = linkedMapOf<String, String>()
        var skipped = 0

        attachments.forEachIndexed { index, attachment ->
            val fileId = attachment.fileId ?: return@forEachIndexed
            withContext(Dispatchers.Main) {
                compactionStatus = Res.get(R.string.compact_reading_attachment, index + 1, attachments.size)
            }
            val digest = try {
                summarizeRemoteAttachmentForCompaction(
                    attachment = attachment,
                    model = model,
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    headers = headers,
                    selectedApiStyle = selectedApiStyle,
                    contextWindow = contextWindow,
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                skipped++
                Diagnostics.log(
                    "FILES",
                    "skip compaction attachment id=${diagnosticToken(fileId)} " +
                        "error=${error.javaClass.simpleName}",
                )
                null
            }
            if (digest.isNullOrBlank()) {
                if (!digest.isNullOrEmpty()) skipped++
                return@forEachIndexed
            }
            result[fileId] = digest
        }
        if (skipped > 0) {
            withContext(Dispatchers.Main) {
                compactionStatus = Res.get(R.string.compact_attachments_skipped, skipped)
            }
        }
        return result
    }

    private suspend fun summarizeRemoteAttachmentForCompaction(
        attachment: Attachment,
        model: ModelInfo,
        baseUrl: String,
        apiKey: String,
        headers: Map<String, String>,
        selectedApiStyle: ApiStyle,
        contextWindow: Int,
    ): String {
        val system = Res.get(R.string.prompt_compact_attachment_system)
        val requestText = Res.get(R.string.prompt_compact_attachment_request)
        val maxTokens = minOf(4096, model.maxOutputTokens ?: 4096, (contextWindow / 8).coerceAtLeast(256))
        val extraInputTokens = attachmentTokenSummary(listOf(attachment)).tokens.toLong()
        val stream = if (selectedApiStyle == ApiStyle.ANTHROPIC) {
            chatApi.streamMessage(
                baseUrl = baseUrl,
                apiKey = apiKey,
                request = buildAnthropicRequest(
                    model = model.id,
                    systemPrompt = system,
                    path = listOf(UiMessage(
                        id = "compact-attachment",
                        role = MessageRole.USER,
                        content = requestText,
                        attachments = listOf(attachment),
                    )),
                    searchEnabled = false,
                    thinkingEnabled = false,
                    requestTitle = false,
                    latestReminder = null,
                    maxTokens = maxTokens,
                    outputLimit = model.maxOutputTokens,
                    deepSeekExtensions = isOfficialDeepSeekEndpoint(baseUrl),
                    allowServerTools = false,
                    temperature = 0.2,
                ).copy(tools = emptyList()),
                extraHeaders = headers + mapOf("anthropic-beta" to "files-api-2025-04-14"),
                contextWindow = contextWindow,
                retryBeforeContent = false,
                extraInputTokens = extraInputTokens,
            )
        } else {
            chatApi.streamChat(
                apiStyle = selectedApiStyle,
                baseUrl = baseUrl,
                apiKey = apiKey,
                model = model,
                messages = listOf(
                    OutMessageDto("system", MessageContent.text(system)),
                    OutMessageDto("user", userContent(requestText, listOf(attachment))),
                ),
                thinkingEnabled = false,
                maxTokens = maxTokens,
                temperature = 0.2,
                extraHeaders = headers,
                retryBeforeContent = false,
                extraInputTokens = extraInputTokens,
            )
        }
        val output = StringBuilder()
        val completed = withTimeoutOrNull(90_000) {
            stream.collect { event ->
                when (event) {
                    is StreamEvent.Content -> output.append(event.text)
                    is StreamEvent.Error -> throw AppTextException(
                        R.string.compact_attachment_unreadable,
                        attachment.name,
                    )
                    else -> Unit
                }
            }
            true
        } ?: false
        if (!completed) throw AppTextException(R.string.compact_attachment_unreadable, attachment.name)
        return output.toString().trim().take(MaxCompactionAttachmentDigestChars)
    }

    private suspend fun executeCompactionSummaryRequest(
        material: String,
        attachments: List<Attachment>,
        maxTokens: Int,
        systemPrompt: String,
        supplement: String,
        model: ModelInfo,
        baseUrl: String,
        apiKey: String,
        headers: Map<String, String>,
        selectedApiStyle: ApiStyle,
    ): String {
        val body = if (attachments.isNotEmpty() && supplement.isNotBlank()) {
            material + "\n\n" + supplement
        } else {
            material
        }
        val extraInputTokens = attachmentTokenSummary(attachments).tokens.toLong()
        val stream = if (selectedApiStyle == ApiStyle.ANTHROPIC) {
            chatApi.streamMessage(
                baseUrl = baseUrl,
                apiKey = apiKey,
                request = buildAnthropicRequest(
                    model = model.id,
                    systemPrompt = systemPrompt,
                    path = listOf(UiMessage(
                        id = "compact",
                        role = MessageRole.USER,
                        content = body,
                        attachments = attachments,
                    )),
                    searchEnabled = false,
                    thinkingEnabled = false,
                    requestTitle = false,
                    latestReminder = null,
                    maxTokens = maxTokens,
                    outputLimit = model.maxOutputTokens,
                    deepSeekExtensions = isOfficialDeepSeekEndpoint(baseUrl),
                    temperature = 0.3,
                ).copy(tools = emptyList()),
                extraHeaders = headers +
                    if (attachments.isNotEmpty()) mapOf("anthropic-beta" to "files-api-2025-04-14") else emptyMap(),
                contextWindow = model.contextWindow,
                retryBeforeContent = false,
                extraInputTokens = extraInputTokens,
            )
        } else {
            chatApi.streamChat(
                apiStyle = selectedApiStyle,
                baseUrl = baseUrl,
                apiKey = apiKey,
                model = model,
                messages = listOf(
                    OutMessageDto("system", MessageContent.text(systemPrompt)),
                    OutMessageDto("user", userContent(body, attachments)),
                ),
                thinkingEnabled = false,
                maxTokens = maxTokens,
                temperature = 0.3,
                extraHeaders = headers,
                retryBeforeContent = false,
                extraInputTokens = extraInputTokens,
            )
        }
        return collectCompactionSummary(
            stream,
            maxChars = com.simplechat.app.data.MaxCompactionSummaryChars,
        ) { reason, chars, thinking ->
            android.util.Log.i(
                "SimpleChat/Compaction",
                "protocol=$selectedApiStyle end=$reason textChars=$chars " +
                    "thinkingChars=$thinking maxTokens=$maxTokens files=${attachments.size}",
            )
        }
    }

    private suspend fun compactHistory(
        conversationId: String,
        model: ModelInfo,
        baseUrl: String,
        apiKey: String,
        headers: Map<String, String>,
        selectedApiStyle: ApiStyle,
        requestWindow: Int? = null,
        detail: CompactionDetailLevel = CompactionDetailLevel.BALANCED,
    ): Boolean {
        val generation = switchGeneration
        val revision = pathRevision
        val operation = ++compactGeneration
        val savedCompaction = compaction
        val sourceMessages = messages.toList()
        val existing = validCompaction(sourceMessages, savedCompaction)
        val promptsByStyle = CompactionStyle.entries.associateWith { style -> Res.get(when (style) {
            CompactionStyle.CREATIVE -> R.string.prompt_compact_creative
            CompactionStyle.TECHNICAL -> R.string.prompt_compact_technical
            CompactionStyle.GENERAL -> R.string.prompt_compact_system
        }) }
        val basePrompts = CompactionPrompts(
            system = promptsByStyle.getValue(CompactionStyle.GENERAL),
            existing = Res.get(R.string.prompt_compact_existing),
            newMessages = Res.get(R.string.prompt_compact_new),
            user = Res.get(R.string.prompt_user_prefix),
            assistant = Res.get(R.string.prompt_ai_prefix),
            image = Res.get(R.string.prompt_has_image),
            unreadableAttachment = Res.get(R.string.prompt_compact_attachment_skipped),
            remoteAttachmentSupplement = Res.get(R.string.prompt_compact_attachment_supplement),
        )

        compacting = true
        compactionStatus = null

        try {
            val result = withContext(Dispatchers.Default) {
                val candidates = compactionCandidates(sourceMessages, existing)
                val regularRecentBudget = compactionRecentTokenBudget(
                    model.contextWindow,
                    requestWindow,
                    stored.autoCompactThresholdPercent,
                )
                val estimatedUncompressedTokens =
                    (existing?.summary?.let(TokenEstimate::of) ?: 0) +
                        TokenEstimate.of(settings.composedSystemPrompt(presets)) +
                        candidates.sumOf { message ->
                            TokenEstimate.of(message.content) + attachmentTokenSummary(message.attachments).tokens + 8
                        } + outgoingToolHistoryTokens(candidates, toolHistoryModelId())
                val overflowRecovery = estimatedUncompressedTokens >= minOf(model.contextWindow, requestWindow ?: model.contextWindow)
                // 已超窗口时大幅缩短保留尾部：优先把最早的约 75% 对话压进摘要，
                // 仅让最近一轮原文留在请求中，避免常规 32k 保留区继续挤爆上下文。
                val recentBudget = if (overflowRecovery) {
                    minOf(regularRecentBudget, (model.contextWindow / 4).coerceAtLeast(2_048))
                } else regularRecentBudget
                val cutIndex = compactionCutIndex(
                    candidates,
                    recentBudget,
                    keepRecentMessages = if (overflowRecovery) 2 else 6,
                    forceLatestIntoSummary = existing != null,
                )
                // 已有摘要本身也可以再次压缩。新消息不足保留门槛时一并纳入；若没有新消息，
                // 仅重写摘要并保持原 boundary，避免“再次压缩”实际什么都没做。
                if (cutIndex <= 0 && existing == null) throw com.simplechat.app.data.AppTextException(R.string.compact_too_few)
                val toSummarize = candidates.take(cutIndex)
                val style = classifyCompaction(toSummarize, existing?.summary)
                val prompts = basePrompts.copy(
                    system = promptsByStyle.getValue(style) + "\n\n" + Res.get(detail.instructionRes),
                )
                val remoteFiles = toSummarize.asSequence()
                    .flatMap { it.attachments.asSequence() }
                    .filter {
                        it.fileId != null &&
                            it.kind == Attachment.Kind.TEXT &&
                            it.data.isBlank() &&
                            !it.remoteImage
                    }
                    .distinctBy { it.fileId }
                    .toList()
                val segments = compactionSegments(toSummarize, existing?.summary, prompts)
                val fingerprint = compactionFingerprint(sequenceOf(
                    "hierarchical-compaction-v1", conversationId, model.id, model.contextWindow.toString(),
                    baseUrl, apiKey, selectedApiStyle.name, headers.toSortedMap().toString(), prompts.system,
                    existing?.throughMessageId.orEmpty(),
                ) + toSummarize.asSequence().map { it.id } + segments)
                val saved = repository.loadCompactionCheckpoint(conversationId, fingerprint)
                    ?: CompactionCheckpoint(fingerprint = fingerprint)
                val checkpoint = requestWindow?.let { saved.copy(requestWindow = minOf(saved.requestWindow, it)) } ?: saved
                val summary = compactInBatches(
                    segments, prompts, model.contextWindow, checkpoint,
                    // Other endpoints can impose lower output limits even when advertising a 1M input window.
                    harnessBudget = runCatching { java.net.URI(baseUrl).host.equals("api.deepseek.com", true) }.getOrDefault(false) &&
                        model.id in setOf("deepseek-flash", "deepseek-v4-pro", "deepseek-v4-flash", "deepseek-v4.1-flash", "deepseek-v4-flash-vision-exp"),
                    onCheckpoint = { repository.saveCompactionCheckpoint(conversationId, it) },
                    onProgress = {
                        // Log only operational metadata, never conversation content or credentials.
                        android.util.Log.i("SimpleChat/Compaction",
                            "level=${it.level} batch=${it.batch} attempt=${it.attempt} inputChars=${it.inputChars} " +
                                "processed=${it.processedChars}/${it.totalChars} window=${it.effectiveWindow} output=${it.outputTokens} recovery=${it.recovery}")
                        if (it.recovery == null) {
                            val phase = if (it.isWholeSource) Res.get(R.string.compact_whole_source) else if (it.level == 0) {
                                val percent = 100 * it.processedChars / it.totalChars.coerceAtLeast(1)
                                Res.get(R.string.compact_batch_source, percent, it.attempt)
                            } else Res.get(R.string.compact_batch_merge, it.attempt)
                            withContext(Dispatchers.Main) {
                                if (operation == compactGeneration) compactionStatus = phase
                            }
                        }
                    },
                ) { transcript, maxTokens, _ ->
                    val brief = Res.get(
                        R.string.compact_output_target,
                        (maxTokens / detail.targetDivisor).coerceIn(32, detail.targetMaxChars),
                    )
                    // Finish with the active summarization task, after the quoted history.
                    val material = transcript + "\n\n" + brief
                    val filesForBatch = remoteFiles.filter { file ->
                        val fileId = file.fileId ?: return@filter false
                        transcript.contains("file_id:$fileId")
                    }
                    try {
                        executeCompactionSummaryRequest(
                            material = material,
                            attachments = filesForBatch,
                            maxTokens = maxTokens,
                            systemPrompt = prompts.system,
                            supplement = prompts.remoteAttachmentSupplement,
                            model = model,
                            baseUrl = baseUrl,
                            apiKey = apiKey,
                            headers = headers,
                            selectedApiStyle = selectedApiStyle,
                        )
                    } catch (error: Exception) {
                        if (error is kotlinx.coroutines.CancellationException || filesForBatch.isEmpty()) throw error
                        // A file reference rejected by the endpoint must not block text-only compaction.
                        executeCompactionSummaryRequest(
                            material = material + "\n\n" + prompts.unreadableAttachment,
                            attachments = emptyList(),
                            maxTokens = maxTokens,
                            systemPrompt = prompts.system,
                            supplement = "",
                            model = model,
                            baseUrl = baseUrl,
                            apiKey = apiKey,
                            headers = headers,
                            selectedApiStyle = selectedApiStyle,
                        )
                    }
                }
                val previousSummary = existing?.summary
                if (previousSummary != null && toSummarize.isEmpty() &&
                    !compactedSummaryReduced(previousSummary, summary)
                ) {
                    throw com.simplechat.app.data.AppTextException(R.string.compact_no_progress)
                }
                (toSummarize.lastOrNull()?.id ?: checkNotNull(existing).throughMessageId) to summary
            }
            // A changed branch/edit invalidates the source snapshot, even if the chat ID matches.
            if (generation != switchGeneration || revision != pathRevision || savedCompaction != compaction || operation != compactGeneration) return false
            val entity = CompactionEntity(
                id = existing?.id ?: UUID.randomUUID().toString(),
                conversationId = conversationId,
                throughMessageId = result.first,
                summary = result.second,
                createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
            )
            repository.saveCompaction(entity)
            if (generation != switchGeneration || revision != pathRevision || operation != compactGeneration || savedCompaction != compaction) return false
            compaction = entity
            repository.deleteCompactionCheckpoint(conversationId)
            return true

        } finally {
            if (generation == switchGeneration && operation == compactGeneration) {
                compacting = false
                compactionStatus = null
            }
        }
    }

    private fun compactionErrorText(error: Exception): String {
        val detail = if (error is CompactionRequestFailure) when (error.kind) {
            CompactionFailureKind.INPUT_LIMIT -> Res.get(R.string.compact_input_rejected)
            CompactionFailureKind.TRANSIENT -> Res.get(R.string.compact_interrupted)
            CompactionFailureKind.TIMEOUT -> Res.get(R.string.compact_request_timeout)
            CompactionFailureKind.TRUNCATED -> Res.get(R.string.compact_truncated)
            CompactionFailureKind.EMPTY -> Res.get(R.string.compact_incomplete)
            CompactionFailureKind.PERMANENT -> error.event?.let {
                if (it.rawMessage != null || it.code != null) it.message else serverErrorText(it.message)
            } ?: Res.get(R.string.compact_incomplete)
        } else error.userMessage()
        val resource = (error as? com.simplechat.app.data.AppTextException)?.text?.resId
        return when (resource) {
            R.string.compact_request_cap, R.string.compact_deadline,
            R.string.compact_whole_limit, R.string.compact_whole_rejected -> detail
            else -> Res.get(R.string.compact_failed_detail, detail)
        }
    }

    /** 放弃压缩，恢复发送全部消息。**本地消息一条都没少。** */
    fun clearCompaction() {
        val active = activeCompaction ?: return
        val path = messages.toList()
        cancelCompaction()
        autoCompactArmed = false
        compaction = null
        viewModelScope.launch {
            /*
             * 同一会话可能留着多份覆盖不同分支的摘要，其中几份可能都还覆盖当前路径。
             * 放弃压缩要按**当前路径**清干净，否则下一次 reloadPath 又会选中一份，
             * 界面上的"放弃"看起来没生效。
             */
            val stale = repository.getCompactions(active.conversationId)
                .filter { validCompaction(path, it) != null }
                .map { it.id }
                .toMutableSet()
                .apply { add(active.id) }
            // 查询期间用户又发起/完成了压缩：别把新摘要一并删掉。
            if (compacting || compaction != null) return@launch
            stale.forEach { repository.deleteCompaction(it) }
            repository.deleteCompactionCheckpoint(active.conversationId)
        }
    }

    /**
     * 覆盖该消息的摘要已经过期（原文被原地改掉/重试）。
     *
     * **直接删掉**而不是留着：boundary 仍在路径上，留着就会被当作有效摘要继续发送，
     * 而它描述的是修改前的原文。删掉后请求回到全量，信息最多、不会用错。
     * 同一条消息可能被多份摘要覆盖，全部清掉；不覆盖它的摘要（别的分支、更早的
     * boundary）不动。
     */
    private suspend fun invalidateCompactionCovering(conversationId: String, messageId: String) {
        val path = messages.toList()
        val stale = repository.getCompactions(conversationId)
            .filter { compactionInvalidatedByEdit(path, it, messageId) }
        if (stale.isEmpty()) return
        stale.forEach { repository.deleteCompaction(it.id) }
        if (compaction?.let { active -> stale.any { it.id == active.id } } == true) compaction = null
        runCatching { repository.deleteCompactionCheckpoint(conversationId) }
            .onFailure { android.util.Log.w("SimpleChat/Compaction", "Stale checkpoint could not be deleted") }
    }

    /** 手工修正摘要（AI 记错人名地名时用）。 */
    fun updateCompactionSummary(text: String) {
        val active = activeCompaction ?: return
        val edited = text.trim()
        /*
         * 空摘要不是"没内容的前情提要"，而是"把前情提要删了"：
         * 一旦落库，覆盖范围内的原文会从请求里消失，摘要又没东西可发。
         * 当作误操作忽略，保留原摘要；真要恢复全量请用「放弃压缩」。
         */
        if (edited.isEmpty()) return
        /*
         * 与检查点/自动摘要共用同一个上限：超限的摘要会拖慢每一轮请求，
         * 而且下次压缩的检查点校验会直接判它无效。不落库，给出明确提示。
         */
        if (edited.length > com.simplechat.app.data.MaxCompactionSummaryChars) {
            banner = Res.get(
                R.string.compact_summary_too_long,
                com.simplechat.app.data.MaxCompactionSummaryChars,
            )
            return
        }
        cancelCompaction()
        val updated = active.copy(summary = edited, updatedAt = System.currentTimeMillis())
        compaction = updated
        viewModelScope.launch { repository.saveCompaction(updated) }
    }

    fun cancelCompaction() {
        if (compacting) autoCompactArmed = false
        compactGeneration++
        compactJob?.cancel()
        compactJob = null
        compacting = false
        compactionStatus = null
    }

    // ── 上下文统计 ────────────────────────────────────────

    /**
     * 当前会话的上下文占用与性能统计。
     *
     * ### 为什么不用 `derivedStateOf`
     *
     * 这段统计要**扫一遍全部消息的正文**来估 token。写成 `derivedStateOf` 时它依赖
     * `messages` 这个快照列表 —— 而流式期间列表每 16ms 就变一次，于是它每帧都把
     * 整条会话重新扫一遍（三十万 token 的会话 ≈ 每帧几十万字符 + 若干次全量 map）。
     * 真机表现就是：长会话里一开始生成，整个界面就发涩、滑不动。
     *
     * 现在改成 `snapshotFlow` + 防抖 + 后台线程：输入栏上那行统计晚几百毫秒更新
     * 完全无所谓，而主线程不再为它做任何与正文长度相关的工作。
     */
    /** Rust-owned context usage snapshot; Kotlin computes it off main and sends the result. */
    private val chatContextStats = ChatContextStatsStateController(initial = emptyContextStats())
    var contextStats: ContextStats
        get() = chatContextStats.stats
        private set(value) { chatContextStats.set(value) }

    /**
     * **最近一次请求**的真实用量（服务端在流末尾回报的，不是本地估算）。
     *
     * 只保留最近一次：缓存命中率说的是"这一轮的前缀有没有被复用"，
     * 跨轮聚合反而会把它稀释成一个看不出变化的平均数。
     * 切换会话时清空 —— 新会话还没发过请求，显示上一轮的数字是错的。
     */
    var lastUsage: RequestUsage?
        get() = chatTransient.usagePromptTokens?.let { prompt ->
            val completion = chatTransient.usageCompletionTokens ?: return@let null
            RequestUsage(
                promptTokens = prompt,
                completionTokens = completion,
                cacheHitTokens = chatTransient.usageCacheHitTokens,
            )
        }
        private set(value) {
            if (value == null) chatTransient.clearUsage()
            else chatTransient.setUsage(value.promptTokens, value.completionTokens, value.cacheHitTokens)
        }

    /**
     * 记录用量。
     *
     * 两个通道都是一条流里**分两次**报的（Anthropic：`message_start` 只有输入侧、
     * `message_delta` 只有输出侧；OpenAI 通道有些网关也会拆开），所以这里做合并：
     * 有值就覆盖、没值就沿用上一次，缺字段不能把已有数据冲成 0。
     */
    private fun recordUsage(event: StreamEvent.Usage) {
        val previous = lastUsage
        lastUsage = RequestUsage(
            promptTokens = event.promptTokens.takeIf { it > 0 } ?: previous?.promptTokens ?: 0,
            completionTokens = maxOf(event.completionTokens, previous?.completionTokens ?: 0),
            cacheHitTokens = event.cacheHitTokens ?: previous?.cacheHitTokens,
        )
    }

    private fun emptyContextStats() = ContextStats(
        usedTokens = 0,
        windowTokens = settings.model.contextWindow,
        messageCount = messages.size,
        totalTokens = 0,
        compactedTokenSaving = 0,
        avgTtftMs = null,
        avgTps = null,
        totalThinkingSeconds = null,
        hasCompaction = validCompaction(messages, compaction) != null,
        autoCompactReserveTokens = compactionRecentTokenBudget(
            settings.model.contextWindow,
            null,
            stored.autoCompactThresholdPercent,
        ),
    )

    /**
     * 统计的**输入快照**。
     *
     * 刻意做成一个 data class 而不是在 flow 里直接读各状态：`snapshotFlow` 用
     * `equals` 判"有没有变"，这里一次读全，语义最清楚（消息 / 设置 / 预设 / 压缩
     * 任何一项变了都要重算）。
     */
    @Immutable
    private data class StatsInput(
        val messages: List<UiMessage>,
        val settings: ConversationSettings,
        val presets: List<Preset>,
        val compaction: CompactionEntity?,
        val toolHistoryModelId: String?,
        val autoCompactThresholdPercent: Int,
        val conversationId: String?,
        val route: StoredSettings,
        val apiStyle: ApiStyle,
        val webSearch: Boolean,
        val contextUsage: TurnContextState,
        val memoryEnabled: Boolean,
        val webSearchAllowed: Boolean,
        val imageGenerationAllowed: Boolean,
    )

    private data class MessageWeight(val text: String, val weight: Long)

    private fun computeContextStats(input: StatsInput, previous: Map<String, MessageWeight>): Pair<ContextStats, Map<String, MessageWeight>> {
        val messages = input.messages
        val settings = input.settings
        val presets = input.presets
        val active = validCompaction(messages, input.compaction)

        // —— 实际会发给 API 的部分 ——
        val configuredSystem = settings.composedSystemPrompt(presets).trim()
        val routeProviderKind = runCatching { ProviderKind.valueOf(input.route.providerId) }.getOrDefault(ProviderKind.DEEPSEEK)
        val baseUrl = input.route.baseUrl.ifBlank { routeProviderKind.defaultBaseUrl }
        val wireModelId = effectiveModelId(baseUrl, settings.model.id)
        val officialDeepSeek = isOfficialDeepSeekEndpoint(baseUrl)
        val systemText = if (input.apiStyle == ApiStyle.ANTHROPIC && officialDeepSeek) {
            configuredSystem.ifBlank { DefaultSystemPrompt }
        } else {
            configuredSystem
        }
        val outgoing = orderedOutgoingMessages(messages, active)
        val weights = messages.asSequence().filter { !it.streaming }.associate { message ->
            val cached = previous[message.id]?.takeIf { it.text === message.content }
            message.id to (cached ?: MessageWeight(message.content, TokenEstimate.weight(message.content)))
        }
        // 摘要实际以「回顾提示语 + 摘要正文」的形式发送，提示语也占输入 token。
        val recapIntro = Res.get(R.string.prompt_recap_intro)
        val summaryWeight = active?.let { TokenEstimate.weight(recapIntro + it.summary) } ?: 0L
        val messageWeight = outgoing.sumOf { weights.getValue(it.id).weight }
        val attachmentSummary = attachmentTokenSummary(outgoing.flatMap { it.attachments })
        val attachmentTokens = attachmentSummary.tokens
        val toolHistoryTokens = input.toolHistoryModelId
            ?.let { outgoingToolHistoryTokens(outgoing, it) }
            ?: 0

        /*
         * 系统提示词之外，装配层还会按当前轮追加几段真实输入：
         * - 生成图说明（非视觉模型引用之前的图片时）、模型切换提示——归入「系统提示词」；
         * - 时间上下文、官方通道的日期/地点提醒——同样归入「系统提示词」。
         * 以前这些和下面的记忆、工具声明一样完全没进 usedTokens，长会话里会明显低估。
         * 官方 DeepSeek 通道在用户提示词为空时会自动补一句内置兜底提示词，它同样属于
         * 系统提示词占用，不是用户勾选的预设。
         */
        val liveLastUser = messages.lastOrNull { it.role == MessageRole.USER }
        val explicitImageReference = liveLastUser?.let { mentionsRecentGeneratedImage(it.content) } == true
        val previousGeneratedImage = liveLastUser?.let { recentGeneratedImage(messages, it.id, explicitImageReference) }
        val attachedImages = liveLastUser?.attachments?.any { it.isImage } == true
        val imageIntent = if (liveLastUser == null) ImageGenerationIntent.NONE else imageGenerationIntent(
            liveLastUser.content, attachedImages || previousGeneratedImage != null,
        )
        val discussingImage = imageIntent == ImageGenerationIntent.NONE && explicitImageReference
        val headContext = headContextForGeneratedImage(
            discussingImage && previousGeneratedImage != null && !settings.model.supportsVision,
        )
        val modelSwitchContext = modelSwitchedFrom(messages, wireModelId)?.let {
            Res.get(R.string.model_switch_context, it, wireModelId)
        }
        val systemPromptWeight = TokenEstimate.weight(systemText) +
            TokenEstimate.weight(headContext) +
            (modelSwitchContext?.let { TokenEstimate.weight(it) } ?: 0L)

        val nowMillis = System.currentTimeMillis()
        val zone = java.time.ZoneId.systemDefault()
        val cjk = Res.bool(R.bool.ui_is_cjk)
        val timeFacts = if (input.route.timeAwareness) {
            com.simplechat.app.data.TimeFacts(nowMillis = nowMillis, zone = zone, cjk = cjk)
        } else {
            null
        }
        val runtimeTexts = buildList {
            if (input.apiStyle == ApiStyle.ANTHROPIC) {
                val reminder = if (officialDeepSeek) createLatestReminder(
                    now = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(nowMillis), zone),
                    cjk = cjk,
                    region = input.route.locationRegion,
                    languageLabel = Res.get(R.string.prompt_language_name),
                ) else null
                val flashExtensions = officialDeepSeek && wireModelId == DEEPSEEK_FLASH
                val reminderAnchor = outgoing.indexOfLast { it.role == MessageRole.USER }
                if (reminder != null) {
                    // Flash 的扩展通道在已有历史时把提醒作为独立角色发；其余情况作为元数据贴在最新 user 尾部。
                    add(
                        if (flashExtensions && reminderAnchor > 0) reminder
                        else "Current chat metadata (date, weekday, location, platform, language): $reminder",
                    )
                }
                add(
                    com.simplechat.app.data.TimeContext.tailNote(
                        facts = timeFacts,
                        today = java.time.LocalDate.now(zone),
                        includeDate = !officialDeepSeek,
                        includeWeekday = !officialDeepSeek,
                        dateFromReminder = officialDeepSeek,
                    ),
                )
            } else {
                add(
                    com.simplechat.app.data.TimeContext.tailNote(
                        facts = timeFacts,
                        today = java.time.LocalDate.now(zone),
                    ),
                )
            }
        }
        val runtimeTokens = TokenEstimate.ofAll(runtimeTexts.filter { it.isNotBlank() })

        // 跨对话记忆只在它真正被拼进最新一条 user 消息时计入；未发送的预取、旧消息残留都不算。
        val latestOutgoingUserId = outgoing.lastOrNull { it.role == MessageRole.USER }?.id
        val injectedMemory = input.contextUsage.injectedMemory?.takeIf {
            it.conversationId == input.conversationId &&
                it.messageId == latestOutgoingUserId &&
                input.route.crossChatMemory && input.route.crossChatMemoryLimit > 0 && input.memoryEnabled
        }?.text
        val memoryTokens = injectedMemory?.takeIf { it.isNotBlank() }?.let {
            TokenEstimate.of(it + "\n\n")
        } ?: 0

        // 工具声明 + 工具/运行时说明 + 会回传的历史工具块 + 本轮临时工具调用。
        val toolEstimate = estimateToolContext(
            outgoing, settings, input.route, input.apiStyle, input.webSearch,
            webSearchAllowed = input.webSearchAllowed,
            imageGenerationAllowed = input.imageGenerationAllowed,
        )
        val toolTokens = toolEstimate.totalTokens + toolHistoryTokens + input.contextUsage.liveToolHistoryTokens
        val breakdown = usedContextSegments(
            systemPromptTokens = TokenEstimate.fromWeight(systemPromptWeight),
            compactedTokens = TokenEstimate.fromWeight(summaryWeight),
            messageTokens = TokenEstimate.fromWeight(messageWeight) + outgoing.size * 8,
            attachmentTokens = attachmentTokens,
            toolTokens = toolTokens,
            memoryTokens = memoryTokens,
            runtimeTokens = runtimeTokens,
        )
        val usedTokens = breakdown.sumOf { it.tokens }

        val ttfts = messages.mapNotNull { it.ttftMs }
        val tpsList = messages.mapNotNull { it.tps }
        val thinking = messages.mapNotNull { it.reasoningSeconds }

        /*
         * 服务端回报的用量：只算**有上报**的回复。老数据 tokensIn/out 为 null，
         * 不能按 0 计入 —— 否则"本会话消耗"会永远停在 0，看起来像没工作。
         */
        val usageMessages = messages.filter { it.role == MessageRole.ASSISTANT && it.tokensIn != null }

        return ContextStats(
            usedTokens = usedTokens,
            windowTokens = settings.model.contextWindow,
            messageCount = messages.size,
            totalTokens = TokenEstimate.fromWeight(weights.values.sumOf { it.weight }) +
                locallyStoredAttachmentTokens(messages),
            compactedTokenSaving = run {
                if (active == null) return@run 0
                val cut = messages.indexOfFirst { it.id == active.throughMessageId }
                if (cut < 0) return@run 0
                val covered = messages.take(cut + 1)
                TokenEstimate.fromWeight(covered.sumOf { weights[it.id]?.weight ?: TokenEstimate.weight(it.content) }) +
                    attachmentTokenSummary(covered.flatMap { it.attachments }).tokens -
                    TokenEstimate.fromWeight(summaryWeight)
            },
            avgTtftMs = ttfts.takeIf { it.isNotEmpty() }?.average()?.toLong(),
            avgTps = tpsList.takeIf { it.isNotEmpty() }?.average()?.toFloat(),
            totalThinkingSeconds = thinking.takeIf { it.isNotEmpty() }?.sum(),
            hasCompaction = active != null,
            usageReplies = usageMessages.size,
            usagePromptTokens = usageMessages.sumOf { it.tokensIn ?: 0 },
            usageCompletionTokens = usageMessages.sumOf { it.tokensOut ?: 0 },
            usageCacheHitTokens = usageMessages.sumOf { it.cacheHitTokens ?: 0 },
            breakdown = breakdown,
            autoCompactReserveTokens = compactionRecentTokenBudget(
                settings.model.contextWindow,
                null,
                input.autoCompactThresholdPercent,
            ),
            unknownAttachmentCount = attachmentSummary.unknownCount,
        ) to weights
    }

    // ── 消息操作：重新生成 / 重试 / 编辑 / 删除 / 切版本 ──────────

    /**
     * 重试一条**失败**的回复。
     *
     * 与 [regenerate] 的区别：重试是**原地**重来，不新增版本 ——
     * 重试的是同一次请求，用户看到的还应该是那一格。
     *
     * 用**当前**选的模型（顺带写回 `model`）：用户很可能就是换了模型
     * 才来点重试的。所以这里不做"沿用当初那个模型"的假设。
     */
    fun retryMessage(target: UiMessage, omitAttachmentsAndTools: Boolean = false) {
        if (isStreaming || switching || target.role != MessageRole.ASSISTANT) return
        if ((target.imageGeneration || target.imageRequest != null) && !omitAttachmentsAndTools) { regenerate(target); return }
        val conversationId = currentConversationId ?: return
        viewModelScope.launch {
            if (!sendMutex.tryLock()) return@launch
            try {
                if (conversationId != currentConversationId || isStreaming || switching) return@launch
                /*
                 * 重试是**原地**重来：boundary 不会掉出路径，摘要却描述的是旧回复。
                 * 不先失效的话，这一轮会带着旧摘要、却根本不发被重试的那条消息。
                 */
                invalidateCompactionCovering(conversationId, target.id)
                repository.resetForRetry(target.id, settings.model.id)
                // 同 id 重来：上一轮的手动展开状态不能继承到新一轮。
                clearThinkingOverride(target.id)
                reloadPath(conversationId)
                startStream(conversationId, target.id, omitAttachmentsAndTools = omitAttachmentsAndTools)
            } finally {
                sendMutex.unlock()
            }
        }
    }

    /**
     * 重新生成**指定**的 AI 回复。
     *
     * 关键：新回复加在**同一个 slot** 上成为新版本，旧版本保留可回退，
     * 且其下游消息完全不受影响（设计文档 §4.1）。
     * 早先的实现按 `loadActiveMessages().size` 算了个新 slot，
     * 于是旧回复没被替换、新回复排到了队尾 —— 表现就是"一个接一个"。
     */
    fun regenerate(target: UiMessage) {
        if (target.imageGeneration || target.imageRequest != null) {
            val parent = messages.firstOrNull { it.id == target.parentId && it.role == MessageRole.USER } ?: return
            val request = target.imageRequest
            val referenceSource = request?.referenceMessageId?.let { id -> messages.firstOrNull { it.id == id } }
            generateImage(request?.prompt ?: parent.content, retryParentId = parent.id,
                references = when {
                    request?.usesReferences == false -> emptyList()
                    request?.referenceMessageId != null -> referenceSource?.attachments.orEmpty()
                    else -> parent.attachments
                },
                retryRequest = request)
            return
        }
        if (isStreaming || target.role != MessageRole.ASSISTANT) return
        val conversationId = currentConversationId ?: return
        val index = messages.indexOfFirst { it.id == target.id }
        if (index < 0) return
        if (compacting) cancelCompaction()

        val generation = switchGeneration
        viewModelScope.launch {
            if (!sendMutex.tryLock()) return@launch
            try {
                if (generation != switchGeneration || conversationId != currentConversationId || isStreaming || switching ||
                    messages.none { it.id == target.id }
                ) return@launch
                // 挂在**被重新生成那条的父亲**下 → 成为它的兄弟，旧回答留着
                val fresh = repository.addActiveVariant(
                    conversationId = conversationId,
                    versionOf = target.id,
                    parentId = target.parentId,
                    role = MessageRole.ASSISTANT,
                    content = "",
                    reasoning = "",
                    status = MessageStatus.STREAMING,
                )
                reloadPath(conversationId)
                startStream(conversationId, fresh.id)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                banner = Res.get(R.string.error_send_failed, error.userMessage())
            } finally {
                sendMutex.unlock()
            }
        }
    }

    /**
     * 继续生成（续写）。
     *
     * 语义是「接着这条写下去」，不是"重新生成一段" —— 所以：
     * - **不新增版本**，就写在这一条里（与 [regenerate] 相反）；
     * - 已有内容一个字不动，新内容接在后面；
     * - 请求把这条 assistant 作为**末尾前缀**发出去，服务端据此续写。
     *
     * 准入规则见 [canContinueReply]：只有活跃路径的最后一条、被停止或被上限截断的
     * 扩展通道回复才允许续写。不满足就静默返回 —— 按钮本来也不该出现。
     */
    fun continueMessage(target: UiMessage) {
        if (target.imageGeneration || isStreaming || !supportsContinuation) return
        val conversationId = currentConversationId ?: return
        val index = messages.indexOfFirst { it.id == target.id }
        if (index < 0) return
        if (!canContinueReply(target, isLastOnPath = index == messages.lastIndex)) return
        if (compacting) cancelCompaction()

        val generation = switchGeneration
        viewModelScope.launch {
            if (!sendMutex.tryLock()) return@launch
            try {
                switchJob?.join()
                val currentIndex = messages.indexOfFirst { it.id == target.id }
                val current = messages.getOrNull(currentIndex)
                if (generation != switchGeneration || conversationId != currentConversationId || isStreaming || switching ||
                    current == null || !canContinueReply(current, isLastOnPath = currentIndex == messages.lastIndex)
                ) return@launch
                repository.resumeStreaming(target.id)
                patch(target.id) {
                    it.copy(
                        status = MessageStatus.STREAMING,
                        errorMessage = null,
                        stopReason = null,
                    )
                }
                startStream(conversationId, target.id, prefix = current)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                banner = Res.get(R.string.error_send_failed, error.userMessage())
            } finally {
                sendMutex.unlock()
            }
        }
    }

    /**
     * 编辑一条消息。
     *
     * [resend] 由入口明确选择，对应已经拆开的两个动作：
     *
     * - **[resend] = false（普通「编辑」的「保存」）**：**原地**改这一条，不新增版本、
     *   不碰下游，也**不发起任何生成**。普通编辑还可以同时改 AI 回复的思维过程
     *   （[editedReasoning] 非 null 表示弹窗里提供了思维过程编辑框；null 表示没动它）：
     *   正文与思考块一起更新，思考文本变了就合并成一段并清掉旧签名；清空则移除思考块。
     * - **[resend] = true（用户输入栏的发送键；AI 回复菜单的「修改并续写」）**：
     *   新版本挂在**原消息的父亲**下成为兄弟，旧的那条连同整棵子树原样留在旧分支，
     *   然后在新版本下再生成一条回复。
     *
     * 两种续写都保留旧思考链：用户消息取其下被替换的原 AI 回复，AI 回复取被编辑的它自己；
     * 沿用的思考块带 `inherited` 标记与末尾来源标记，只读展示、不回传给模型。
     * **取消/普通保存都不删任何东西。** 这正是换成树模型换来的东西。
     */
    fun editMessage(
        target: UiMessage,
        newText: String,
        resend: Boolean,
        attachments: List<Attachment>? = null,
        /** 普通编辑里用户改过的思维过程；null 表示没有这个输入框或本轮不编辑思维过程。 */
        editedReasoning: String? = null,
        onPersisted: () -> Unit = {},
    ) {
        if (isStreaming || switching) return
        val text = newText.trim()
        val kept = attachments ?: target.attachments
        if (text.isEmpty() && kept.isEmpty()) return
        val conversationId = currentConversationId ?: return
        if (compacting) cancelCompaction()
        val mode = editSaveMode(resend)

        val generation = switchGeneration
        viewModelScope.launch {
            if (!sendMutex.tryLock()) return@launch
            try {
            if (generation != switchGeneration || conversationId != currentConversationId) return@launch
            if (mode == EditSaveMode.IN_PLACE) {
                /*
                 * 「保存」：原地换文字，可选同时换思维过程。
                 *
                 * `timeline` 必须跟着换 —— 扩展通道的界面和请求都读它，只改 `content`
                 * 会出现"保存了却没变"（OpenAI 通道生效、Anthropic 通道不生效）。
                 * 没改思维过程时，原有思考 / 搜索 / 读链接块保持原序；
                 * 改了思维过程则由 rewriteTimelineReasoning 合并思考块并清旧签名。
                 */
                val submittedReasoning = editedReasoning?.trim()?.ifEmpty { null }
                val reasoningChanged = editedReasoning != null &&
                    submittedReasoning != editableReasoningOf(target)?.trim()
                val timelineWithText = rewriteTimelineText(target.timeline, text)
                val finalTimeline = if (reasoningChanged) {
                    rewriteTimelineReasoning(timelineWithText, submittedReasoning)
                } else {
                    timelineWithText
                }
                val finalReasoning = if (reasoningChanged) submittedReasoning else target.reasoning
                invalidateCompactionCovering(conversationId, target.id)
                repository.editMessageInPlace(
                    id = target.id,
                    content = text,
                    attachments = kept,
                    timeline = finalTimeline,
                    reasoning = finalReasoning,
                )
                if (generation != switchGeneration || conversationId != currentConversationId) return@launch
                onPersisted()
                reloadPath(conversationId)
                repository.touchConversation(conversationId)
                return@launch
            }
            val continuingAssistant = target.role == MessageRole.ASSISTANT
            /*
             * 只有 AI 回复的「修改并续写」保留旧思考链：取被编辑的原回复自己。
             *
             * 用户消息的「修改并发送」是新提问，新回复只展示本轮模型真正产出的思考（有则展示、
             * 没有则不展示），绝不能沿用被替换的旧 AI 回复；否则多编辑几次就会一层叠一层。
             * 旧思考末尾带「此思维沿用修改前回复」标记，只用于展示与记录，不会回传给模型。
             * （main 26879f8 同步）
             */
            val carriedThinking = inheritedThinkingForEdit(target, editedReasoning)
            val carriedReasoning = carriedThinking.joinToString("") { it.thinking }

            val fresh = repository.addActiveVariant(
                conversationId = conversationId,
                versionOf = target.id,
                parentId = target.parentId,
                role = target.role,
                content = text,
                /*
                 * 附件跟着走。改文案不该把图弄丢 —— 那是最容易让人骂街的一种丢失：
                 * 用户只想改个错别字，回头发现图没了，而且旧版本也翻不回来。
                 */
                attachments = kept,
                /*
                 * AI 回复的「修改并续写」：修改后的新版本（版本页）就带着旧思维链；
                 * 用户消息的新版本本身没有思考，随后新建的 AI 回复也不继承任何旧链。
                 */
                reasoning = if (continuingAssistant) carriedReasoning.ifEmpty { null } else null,
                timeline = if (continuingAssistant) carriedThinking else emptyList(),
                thinkingMs = if (continuingAssistant) totalThinkingMillis(carriedThinking) else null,
            )
            if (generation != switchGeneration || conversationId != currentConversationId) return@launch
            onPersisted()

            // 回复挂在**新的**这条下面
            val replyId = repository.beginAssistantMessage(
                conversationId = conversationId,
                parentId = fresh.id,
                model = settings.model.id,
            )

            reloadPath(conversationId)
            // 新回复永远从空思维链开始：AI 续写的旧链挂在上一行修改后的 AI 版本上；用户编辑不沿用旧链。
            startStream(conversationId, replyId)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                banner = Res.get(R.string.error_send_failed, error.userMessage())
            } finally { sendMutex.unlock() }
        }
    }

    /** 导出当前会话为 JSON；尚未落库的新对话返回 null。 */
    suspend fun exportCurrentConversation(): String? =
        currentConversationId?.let { repository.exportConversation(it) }

    /** 导出当前会话为 **Markdown 文稿**；尚未落库的新对话返回 null。 */
    suspend fun exportCurrentConversationMarkdown(): String? =
        currentConversationId?.let { repository.exportConversationMarkdown(it) }

    suspend fun exportConversationFile(file: java.io.File, conversationId: String, markdown: Boolean) {
        if (markdown) repository.exportMarkdown(file, conversationId)
        else repository.exportBackup(file, onlyConversation = conversationId)
    }

    // ── 未发送的输入草稿 ──────────────────────────────────

    /**
     * 读回草稿。[key] 是 `ChatScreen` 的 composer key —— 就是会话 id，
     * 还没建会话时是空串（`DraftEntity.NewConversation`）。
     */
    suspend fun loadDraft(key: String): String? = repository.findDraft(key)

    /**
     * 落草稿。空文本即删行。
     *
     * 顺手**预取跨对话记忆**：这条路径本来就是"停手 400ms 才写一次"，
     * 拿它当防抖边界，把检索藏进打字时间 —— 发送时就不用再等。
     */
    suspend fun saveDraft(key: String, text: String) {
        repository.saveDraft(key, text)
        scheduleMemoryPrefetch(key, text)
    }

    private data class MemoryPrefetch(val conversationId: String, val query: String, val text: String)

    private var memoryPrefetchJob: Job? = null
    private var memoryPrefetch: MemoryPrefetch? = null

    /**
     * 预取跨对话记忆。
     *
     * 检索本身有约 1s 的预算（扫描 + 按会话载入），放在发送链路上就是首 token 前的串行等待；
     * 改到输入停手时算，等于免费。只认"同一会话 + 同一句话"的快照，换会话或改字都会自然失效。
     */
    private fun scheduleMemoryPrefetch(conversationId: String, draft: String) {
        val query = draft.trim()
        if (query.isEmpty() || conversationId.isBlank() || !stored.crossChatMemory) return
        if (memoryPrefetch?.let { it.conversationId == conversationId && it.query == query } == true) return
        memoryPrefetchJob?.cancel()
        memoryPrefetchJob = viewModelScope.launch {
            val route = stored
            val text = runCatching { crossChatMemoryFor(route, conversationId, query) }.getOrElse { "" }
            if (text.isNotBlank()) memoryPrefetch = MemoryPrefetch(conversationId, query, text)
        }
    }

    private fun prefetchedMemory(conversationId: String, question: String): String? =
        memoryPrefetch
            ?.takeIf { it.conversationId == conversationId && it.query == question.trim() }
            ?.text

    suspend fun clearDraft(key: String) = repository.clearDraft(key)

    /** Delete one message using the chosen tree scope; default keeps downstream branches. */
    fun deleteMessage(
        target: UiMessage,
        scope: MessageDeletionScope = MessageDeletionScope.CURRENT_KEEP_BRANCHES,
        onReplacement: (String?) -> Unit = {},
    ) {
        mutateMessageHistory(setOf(target.id), onReplacement = onReplacement) { conversationId ->
            repository.deleteMessages(conversationId, setOf(target.id), scope) to null
        }
    }

    fun refreshRestoredMessages(conversationId: String) {
        if (currentConversationId != conversationId) return
        viewModelScope.launch {
            sendMutex.lock()
            try {
                if (currentConversationId == conversationId && !isStreaming && !switching) reloadPath(conversationId)
            } finally {
                sendMutex.unlock()
            }
        }
    }

    fun deleteSelectedVersions(messageIds: List<String>, onReplacement: (String?) -> Unit = {}) {
        val ids = messageIds.toSet()
        // 提示文案用**真实**移入回收站的行数：一条回复可能有多个生成版本，
        // 勾选数（界面上能看到的那些）不等于真正删掉的行数。
        mutateMessageHistory(
            ids,
            onReplacement = onReplacement,
            successBanner = { trashed -> Res.get(R.string.share_delete_done, trashed) },
        ) { conversationId ->
            repository.deleteMessageVersions(conversationId, ids) to null
        }
    }

    private fun mutateMessageHistory(
        ids: Set<String>,
        onReplacement: (String?) -> Unit = {},
        successBanner: ((Int) -> String)? = null,
        delete: suspend (String) -> Pair<Int, String?>,
    ) {
        if (isStreaming || switching || ids.isEmpty()) return
        val conversationId = currentConversationId ?: return
        val generation = switchGeneration
        viewModelScope.launch {
            if (!sendMutex.tryLock()) return@launch
            try {
                if (generation != switchGeneration || isStreaming || switching ||
                    !messages.mapTo(HashSet()) { it.id }.containsAll(ids)
                ) return@launch
                if (compacting) cancelCompaction()
                val (trashed, replacementId) = delete(conversationId)
                if (generation != switchGeneration) return@launch
                // 摘要行可能被 deleteMessageVersions 一并删掉；reloadPath 会按新路径重选。
                reloadPath(conversationId) { onReplacement(replacementId) }
                if (generation == switchGeneration) successBanner?.invoke(trashed)?.let { banner = it }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                if (generation == switchGeneration) banner = error.userMessage()
            } finally {
                sendMutex.unlock()
            }
        }
    }

    /**
     * 「从这里新建对话」（§21）。
     *
     * 把活跃路径到 [target] 为止的一段复制成一个**独立新会话**，然后打开它。
     * **原会话一个字节不动** —— 想回头，它就在列表里躺着。
     *
     * 这是**会话之间**的动作；会话**内部**的分支由「重新生成 / 编辑重发」覆盖
     * （它俩是同一个父节点下的兄弟，靠 `‹ n/m ›` 切）—— 那件事不需要再开一个入口。
     */
    fun forkFrom(target: UiMessage) {
        if (isStreaming) return
        viewModelScope.launch {
            val newId = repository.forkConversation(target.id) ?: return@launch
            openConversation(newId)
        }
    }

    /**
     * 切到同父的另一个版本。
     *
     * 路径会**整段重建** —— 旧分支的下游跟着回来，新分支的下游跟着消失。
     * 这就是"分支切换"在树模型下的天然行为。
     */
    fun switchVariant(target: UiMessage, variantIndex: Int, onReplacement: (String) -> Unit = {}) {
        if (isStreaming || switching) return
        val conversationId = currentConversationId ?: return
        if (variantIndex !in 0 until target.variantCount) return
        val generation = switchGeneration
        viewModelScope.launch {
            if (!sendMutex.tryLock()) return@launch
            try {
                if (generation != switchGeneration || isStreaming || switching || messages.none { it.id == target.id }) return@launch
                if (compacting) cancelCompaction()
                val replacementId = repository.activateVariantAt(conversationId, target.parentId, variantIndex) ?: return@launch
                if (generation != switchGeneration) return@launch
                reloadPath(conversationId) { onReplacement(replacementId) }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                if (generation == switchGeneration) banner = error.userMessage()
            } finally {
                sendMutex.unlock()
            }
        }
    }

    fun stop() {
        if (!isStreaming) return
        if (compacting) cancelCompaction()
        stoppedByUser = true
        // 非阻塞取消：只把 runtime turn 置为 Cancelling 并关闭网络协程；
        // 流协程退出时在收尾里 finishTurn(Cancelled) 提交已收到的部分内容。
        activeRuntimeTurnId?.let { turnId -> runCatching { conversationRuntime.cancelTurn(turnId) } }
        contextUsageTracker.settle(streamGeneration)
        ++streamGeneration
        isStreaming = false
        streamJob?.cancel()
        streamJob = null
        // 用户主动停止：前台服务立刻收掉，不留一条"正在生成"的通知
        BackgroundGeneration.sync(false)
    }

    private suspend fun executeImageRequest(request: ImageRequest, route: StoredSettings, references: List<Attachment>): com.simplechat.app.net.GeneratedImage {
        val config = route.imageGenApi
        val nativeAdapter = route.nativeImageAdapter(request.modelId)
        if (request.independent && (!config.enabled || config.adapter != request.adapter) ||
            !request.independent && nativeAdapter != request.adapter) {
            throw com.simplechat.app.data.AppTextException(R.string.image_model_unavailable)
        }
        val images = if (request.usesReferences) repository.materialize(references.filter { it.isImage }) else emptyList()
        if (request.usesReferences && (images.isEmpty() || images.any { it.data.isBlank() || it.remoteImage })) {
            throw com.simplechat.app.data.AppTextException(R.string.image_reference_unreadable)
        }
        val options = config.copy(
            modelId = request.modelId, size = request.size ?: config.size,
            aspectRatio = request.aspectRatio ?: config.aspectRatio,
            geminiImageSize = request.geminiImageSize ?: config.geminiImageSize,
        )
        return when {
            request.independent -> imageGenerationApi.generateIndependent(options, route.baseUrl, route.apiKey, request.prompt, images)
            request.adapter == "GEMINI" -> imageGenerationApi.generateGemini(
                options.copy(baseUrl = "", reuseChatKey = true), route.baseUrl, route.apiKey, request.prompt, images,
            )
            else -> imageGenerationApi.generateWithResponses(route.baseUrl, route.apiKey, request.modelId, request.prompt, images, request.size)
        }
    }

    fun generateImage(
        prompt: String, requestedAspectRatio: String? = null, retryParentId: String? = null,
        references: List<Attachment> = emptyList(), requestedModelId: String? = null,
        retryRequest: ImageRequest? = null, onPersisted: () -> Unit = {},
    ) {
        val description = prompt.trim()
        if (description.isEmpty() || isStreaming || switching) return
        val route = stored
        val selectedModel = retryRequest?.modelId ?: requestedModelId?.takeIf { it.isNotBlank() }
        val nativeModel = selectedModel ?: settings.model.id
        val nativeAdapter = route.nativeImageAdapter(nativeModel)
        val adapter = if (route.imageGenApi.enabled) route.imageGenApi.adapter else nativeAdapter
        val outputModel = if (route.imageGenApi.enabled) selectedModel ?: route.imageGenApi.modelId else nativeModel
        val ratio = requestedAspectRatio?.takeIf { it in imageAspectRatios(adapter, outputModel) }
        val explicitSize = imageSizeForRatio(adapter, outputModel, ratio)
        val size = explicitSize ?: route.imageGenApi.size
        val imageConfig = route.imageGenApi.copy(
            modelId = selectedModel ?: route.imageGenApi.modelId,
            size = size, aspectRatio = ratio ?: route.imageGenApi.aspectRatio,
        )
        if (retryRequest == null && !imageConfig.enabled && nativeAdapter == null) {
            banner = Res.get(R.string.image_model_unavailable)
            return
        }
        if (retryRequest == null && imageConfig.enabled && imageConfig.modelId.isBlank()) {
            banner = Res.get(R.string.error_no_model)
            return
        }
        if (!(retryRequest?.independent ?: imageConfig.enabled) && route.apiKey.isBlank()) {
            banner = Res.get(R.string.error_no_api_key)
            return
        }
        val generation = ++streamGeneration
        val viewGeneration = switchGeneration
        val imageModel = retryRequest?.modelId ?: if (imageConfig.enabled) imageConfig.modelId else nativeModel
        val request = retryRequest ?: ImageRequest(
            prompt = description, modelId = imageModel,
            adapter = if (imageConfig.enabled) imageConfig.adapter else checkNotNull(nativeAdapter),
            independent = imageConfig.enabled,
            size = if (imageConfig.enabled) size else explicitSize,
            aspectRatio = imageConfig.aspectRatio, geminiImageSize = imageConfig.geminiImageSize,
            usesReferences = references.any { it.isImage },
        )
        if (compacting) cancelCompaction()
        isStreaming = true
        BackgroundGeneration.sync(true)
        stoppedByUser = false
        banner = null
        streamJob = viewModelScope.launch {
            var replyId: String? = null
            try {
                if (!sendMutex.tryLock()) return@launch
                val id: String
                val reply: String
                try {
                    id = ensureConversation(viewGeneration) ?: return@launch
                    val parentId = retryParentId ?: repository.appendUserMessage(id, description, references).also { user ->
                        if (viewGeneration == switchGeneration) chatMessages.append(user)
                    }.id
                    ensureActive()
                    reply = repository.beginAssistantMessage(id, parentId, imageModel, imageGeneration = true, imageRequest = request)
                    replyId = reply
                    ensureActive()
                    if (viewGeneration != switchGeneration) return@launch
                    if (retryParentId != null) {
                        reloadPath(id)
                    } else chatMessages.append(UiMessage(
                        id = reply, role = MessageRole.ASSISTANT, content = "", status = MessageStatus.STREAMING,
                        parentId = parentId, model = imageModel, imageGeneration = true, imageRequest = request,
                    ))
                    onPersisted()
                } finally {
                    sendMutex.unlock()
                }
                val generated = executeImageRequest(request, route, references)
                if (generation != streamGeneration) throw kotlinx.coroutines.CancellationException("Image generation stopped")
                val attachment = repository.attachGeneratedImage(reply, generated.bytes, markDone = true)
                patch(reply) { it.copy(attachments = listOf(attachment), status = MessageStatus.DONE) }
                runCatching { repository.touchConversation(id) }
            } catch (error: kotlinx.coroutines.CancellationException) {
                replyId?.let { id ->
                    withContext(NonCancellable) {
                        val stopped = runCatching { repository.settleImageGeneration(id, MessageStatus.STOPPED) }.getOrDefault(false)
                        if (stopped) patch(id) { it.copy(status = MessageStatus.STOPPED) }
                    }
                }
                throw error
            } catch (error: Exception) {
                replyId?.let { id ->
                    val message = error.message ?: "Image generation failed"
                    val failed = runCatching { repository.settleImageGeneration(id, MessageStatus.ERROR, message) }.getOrDefault(false)
                    if (failed) patch(id) { it.copy(status = MessageStatus.ERROR, errorMessage = message) }
                } ?: run { banner = error.message ?: "Image generation failed" }
            } finally {
                if (generation == streamGeneration) {
                    isStreaming = false
                    streamJob = null
                    BackgroundGeneration.sync(false)
                }
            }
        }
    }

    /**
     * ViewModel 被回收（退出对话页 / Activity 结束）。
     *
     * 流随 `viewModelScope` 一起取消，前台服务也必须收掉 ——
     * 否则会留下一条永远"正在生成"的通知。
     */
    override fun onCleared() {
        thinkingOverridesController.close()
        searchController.close()
        chatNotices.close()
        chatLoading.close()
        chatFlags.close()
        chatAgentSession.close()
        chatContextStats.close()
        chatFavorites.close()
        chatTransient.close()
        chatCompaction.close()
        chatPresets.close()
        chatModels.close()
        chatConversationSettings.close()
        chatStored.close()
        conversationRuntime.close()
        BackgroundGeneration.sync(false)
        super.onCleared()
    }

    /**
     * 请求**还没发出去**就失败的收尾。
     *
     * 与流式里的失败走同一套表现（回复上挂红字 + 重试按钮），但不必经过网络层：
     * 空的流式气泡留在界面上等下一个 token，用户只会以为"卡住了"。
     */
    private fun rejectBeforeSend(replyId: String, message: String) {
        val conversationId = currentConversationId ?: return
        patch(replyId) { it.copy(status = MessageStatus.ERROR, errorMessage = message) }
        viewModelScope.launch {
            runCatching {
                repository.finishMessage(
                    id = replyId,
                    content = "",
                    reasoning = null,
                    status = MessageStatus.ERROR,
                    errorMessage = message,
                )
                repository.touchConversation(conversationId)
            }
        }
    }

    // ── 流式实现 ──────────────────────────────────────────

    private fun startStream(
        conversationId: String,
        replyId: String,
        prefix: UiMessage? = null,
        omitAttachmentsAndTools: Boolean = false,
    ) {
        if (conversationId != currentConversationId) return
        // 新一轮：时间上下文重新取一次（同一轮内的 Agent 多次请求复用）。
        turnTimeFacts = null
        retrySkipNotice = if (omitAttachmentsAndTools && stored.showRetrySkipNotice) Res.get(R.string.retry_skipped_notice) else null
        lastUsage = null
        /*
         * ★ **发请求之前先验 Key 的字符集。**
         *
         * `Authorization` 头只接受可见 ASCII。Key 里混进中文 / 全角 / 换行时，
         * OkHttp 抛的是 `Unexpected char 0x4f55 at 8 in Authorization value` ——
         * 码点是第一个非法字符，用户既不知道是哪个字段，也不知道该改什么。
         * 在这里先拦下，把这条回复直接标成错误，文案说清楚去哪儿改。
         */
        if (!ApiKey.isHeaderSafe(stored.apiKey)) {
            rejectBeforeSend(replyId = replyId, message = Res.get(R.string.error_api_key_chars))
            return
        }
        val generation = ++streamGeneration
        // 新 generation 才是当前 owner；旧回合任何迟到的回调/收尾都无法再写统计状态。
        contextUsageTracker.begin(generation)
        if (prefix == null) {
            val phrase = stored.loadingWords.randomOrNull() ?: Res.strings(R.array.reply_waiting_phrases).random()
            chatLoading.showLoading(replyId, phrase)
        }
        isStreaming = true
        // 生成期间把进程提到前台服务优先级：退到后台 / 熄屏也继续收
        BackgroundGeneration.sync(true)
        stoppedByUser = false
        val latestUser = messages.lastOrNull { it.role == MessageRole.USER }
        val latestQuestion = latestUser?.content.orEmpty()
        val explicitReference = mentionsRecentGeneratedImage(latestQuestion)
        val previousImage = latestUser?.let { recentGeneratedImage(messages, it.id, explicitReference) }
        val attachedImages = latestUser?.attachments.orEmpty().filter { it.isImage }
        val toolPolicy = resolveTurnToolPolicy(
            settings = settings,
            route = stored,
            apiStyle = apiStyle,
            intent = TurnIntentContext(
                question = latestQuestion,
                hasAttachedImages = attachedImages.isNotEmpty(),
                hasPreviousGeneratedImage = previousImage != null,
                allowClientTools = prefix == null && !omitAttachmentsAndTools,
                webSearchAllowed = agentSession?.allows(AgentSessionSnapshot.TOOL_WEB_SEARCH) ?: true,
                imageGenerationAllowed = agentSession?.allows(AgentSessionSnapshot.TOOL_IMAGE_GENERATION) ?: true,
            ),
        )
        val selectedApiStyle = toolPolicy.apiStyle
        val baseUrl = toolPolicy.baseUrl
        val wireModelId = toolPolicy.wireModelId
        val options = settings.copy(model = settings.model.copy(id = wireModelId))
        val routeProvider = providerKind
        val route = toolPolicy.resolvedRoute
        val imageIntent = toolPolicy.imageIntent
        val inheritedImage = previousImage.takeIf { attachedImages.isEmpty() }
        val editReferences = attachedImages.ifEmpty { inheritedImage?.attachments.orEmpty().filter { it.isImage } }
        val discussingImage = imageIntent == ImageGenerationIntent.NONE && explicitReference
        val visualFollowUp = previousImage?.attachments?.firstOrNull { it.isImage }?.takeIf {
            prefix == null && options.model.supportsVision && attachedImages.isEmpty() &&
                (discussingImage || imageIntent == ImageGenerationIntent.EDIT)
        }
        val wantsImage = imageIntent == ImageGenerationIntent.CREATE || imageIntent == ImageGenerationIntent.EDIT
        val nativeImageAdapter = toolPolicy.nativeImageAdapter
        val imageRouteAvailable = toolPolicy.imageRouteAvailable
        val nativeGeminiTurn = toolPolicy.nativeGeminiTurn
        val extended = selectedApiStyle == ApiStyle.ANTHROPIC

        // 与统计侧共用同一份工具政策；冻结快照的 web_search / image_generation 门控已传入。
        val automaticSearch = toolPolicy.automaticSearch
        val imageToolEnabled = toolPolicy.imageToolEnabled
        val searchRoute = toolPolicy.searchRoute
        val contextualEdit = requestsContextualImageEdit(latestQuestion)
        val turnId = java.util.UUID.randomUUID().toString()
        val turnDate = java.time.LocalDate.now()
        Diagnostics.log("AGENT", "turn=$turnId start profile=${diagnosticToken(route.activeApiProfileId)} " +
            "model=${diagnosticToken(wireModelId)} protocol=$selectedApiStyle route=$searchRoute " +
            "switch=${liveSearchSwitch(route.activeApiProfileId)}")
        if (imageIntent != ImageGenerationIntent.NONE || discussingImage) {
            Diagnostics.log("IMG", "intent=$imageIntent route=$imageRouteAvailable direct=$nativeGeminiTurn " +
                "tool=$imageToolEnabled references=${editReferences.size} vision=${visualFollowUp != null}")
        }
        streamJob = viewModelScope.launch {
            var runtimeTurnReady = false
            var runtimeCursor = 0L
            var runtimeSeq = 1L
            var failure: String? = null
            var cancelled = false
            var serverTitle: String? = null
            try {
            val startedAt = SystemClock.elapsedRealtime()
            var firstTokenAt: Long? = null
            var contentChars = 0
            var optionalFieldsSent = false
            var canDegrade = false
            var pendingImageTool = false
            var generatedImageAttached = false
            var imageToolFailed = false
            var imageCallHandled = false
            var agentTranscript: AgentTranscript? = null
            var agentAttempt = 0
            var imageFallback: ImageRequest? = null
            var localAnswer: String? = null
            var contextRejection: CompactionRequestFailure? = null

            /*
             * 思维链的起止时刻。
             *
             * 用来算**真实思考时长** —— 先前拿的是"整条回复的总时长"，
             * 把写正文的时间也算进了「已深度思考 N 秒」里。
             */
            var reasoningStartedAt: Long? = null
            var reasoningEndedAt: Long? = null

            var research = com.simplechat.app.net.SearchAugmentation()
            val citations = linkedMapOf<String, com.simplechat.app.net.Citation>()
            // Image-tool takeover: text produced before the tool call is removed from the
            // final content/timeline (the runtime snapshot keeps the raw concatenation).
            var preImageContent = ""
            var preImageTextBlocks = 0

            /*
             * P1-2b：流式真值归 `ConversationRuntime`（Rust）。
             *
             * - SSE 事件映射为 typed `StreamDelta` 后逐条 `pushStream`（只带本次增量）；
             * - 独立 16ms 节拍只做 `pollEvents` → 原位追加展示缓冲，不再回传整条消息；
             * - `MessageCommitted`（begin 占位 / finish 终态）才整条替换运行时字段；
             * - 1.5s checkpoint 从 runtime 的 `checkpoint()` 读内容，落 Room；
             * - Stop 只 `cancelTurn` + 取消网络协程，收尾时 `finishTurn(Cancelled)` 提交部分内容。
             */
            try {
                beginRuntimeTurn(conversationId, replyId, turnId, prefix, startedAt)
                activeRuntimeTurnId = turnId
                runtimeTurnReady = true
                displayProjector.resetTurn()
                runtimeCursor = drainRuntimeEvents(runtimeCursor, conversationId)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                failure = error.userMessage()
            }

            fun pushEvent(event: StreamEvent, now: Long) {
                if (!runtimeTurnReady) return
                val delta = event.toStreamDelta() ?: return
                val ack = runCatching {
                    conversationRuntime.pushStream(turnId, runtimeSeq, now, listOf(delta))
                }.getOrNull() ?: return
                if (ack.ignored) return
                runtimeSeq = ack.nextSeq
            }

            /** 正文（或正文块）一出现 = 思维链已经写完，思考栏当场收口。 */
            fun noteBody() {
                if (reasoningEndedAt != null) return
                val endedAt = SystemClock.elapsedRealtime()
                firstTokenAt = endedAt
                reasoningEndedAt = endedAt
                val ms = reasoningStartedAt?.let { endedAt - it }
                patch(replyId) {
                    it.copy(reasoningDone = true, reasoningSeconds = ms?.let(::thinkingSeconds) ?: prefix?.reasoningSeconds)
                }
            }

            fun noteThinking() {
                if (reasoningStartedAt == null && reasoningEndedAt == null) {
                    reasoningStartedAt = SystemClock.elapsedRealtime()
                }
            }

            /**
             * 首 token 之前把这一轮作废重来：把 runtime 的 turn 回卷到 begin 时的
             * baseline（续写种子或空），序号回到 1，并同步重置本地计时/引用/展示。
             */
            fun discardStaleSearchAnswer() {
                if (runtimeTurnReady) {
                    runCatching { conversationRuntime.resetTurn(turnId, SystemClock.elapsedRealtime()) }
                    runtimeSeq = 1
                    displayProjector.resetTurn()
                    runtimeCursor = drainRuntimeEvents(runtimeCursor, conversationId)
                }
                citations.clear()
                contentChars = 0
                firstTokenAt = null
                reasoningStartedAt = null
                reasoningEndedAt = null
                serverTitle = null
                if (!extended) {
                    patch(replyId) { message ->
                        message.copy(timeline = plainTimeline(research, "", "", citations, null, null))
                    }
                }
            }

            // 事件泵：16ms 一帧只拉 runtime 事件并原位追加展示缓冲（不再有 16ms 全量 patch）。
            val eventPump = launch {
                while (isActive) {
                    delay(EVENT_POLL_INTERVAL_MS)
                    runtimeCursor = drainRuntimeEvents(runtimeCursor, conversationId)
                }
            }

            // 1.5s checkpoint：内容取自 runtime.checkpoint()，时间线取展示缓冲（delta 投影）。
            val checkpointLoop = launch {
                while (isActive) {
                    delay(CHECKPOINT_INTERVAL_MS)
                    if (!runtimeTurnReady || !isStreaming) continue
                    val checkpoint = runCatching { conversationRuntime.checkpoint(conversationId) }.getOrNull() ?: continue
                    val message = checkpoint.messages.lastOrNull { it.id == replyId } ?: continue
                    if (message.status != com.simplechat.core.MessageStatus.STREAMING) continue
                    // Content/reasoning/timeline come from the display projection so the
                    // checkpoint is always self-consistent (e.g. image-tool takeover clears
                    // text that the raw runtime message still contains).
                    val display = currentDisplay(replyId)
                    val content = display?.content ?: message.content
                    val reasoning = display?.reasoning ?: message.reasoning.ifEmpty { null }
                    val timeline = if (extended) {
                        display?.timeline ?: decodeReplyBlocks(message.timelineJson)
                    } else {
                        plainTimeline(research, reasoning.orEmpty(), content, citations, reasoningStartedAt, reasoningEndedAt)
                    }
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching {
                            repository.checkpoint(
                                id = replyId,
                                content = content,
                                reasoning = reasoning,
                                timeline = timeline,
                            )
                        }
                    }
                }
            }

            fun sendError(event: StreamEvent.Error): String {
                val hint = com.simplechat.app.net.providerHintRes(event.rawMessage ?: event.message)
                android.util.Log.w("SimpleChat/Send", "protocol=$apiStyle http=${event.code} category=${Res.nameOrNull(hint)} retryable=${event.retryable}")
                val rejected = compactionFailure(event)
                if (rejected.kind == CompactionFailureKind.INPUT_LIMIT) contextRejection = rejected
                if (optionalFieldsSent &&
                    com.simplechat.app.net.canRetryWithoutAttachmentsAndTools(event.code, event.rawMessage ?: event.message)
                ) canDegrade = true
                return if (event.code != null) event.message else serverErrorText(event.message)
            }

            fun turnImageRequest(prompt: String, edit: Boolean): ImageRequest {
                val config = route.imageGenApi
                return ImageRequest(
                    prompt = prompt, modelId = if (config.enabled) config.modelId else options.model.id,
                    adapter = if (config.enabled) config.adapter else checkNotNull(nativeImageAdapter),
                    independent = config.enabled, size = config.size.takeIf { config.enabled },
                    aspectRatio = config.aspectRatio, geminiImageSize = config.geminiImageSize,
                    usesReferences = edit, referenceMessageId = inheritedImage?.id.takeIf { edit },
                )
            }

            suspend fun generateTurnImage(request: ImageRequest) {
                canDegrade = false
                pendingImageTool = true
                noteBody()
                val imageReferences = if (request.usesReferences) editReferences else emptyList()
                repository.markImageGeneration(replyId, request)
                patch(replyId) { it.copy(imageGeneration = true, imageRequest = request) }
                Diagnostics.log("IMG", "request adapter=${request.adapter} references=${imageReferences.size}")
                val result = executeImageRequest(request, route, imageReferences)
                ensureActive()
                val attachment = repository.attachGeneratedImage(replyId, result.bytes)
                generatedImageAttached = true
                patch(replyId) { it.copy(attachments = listOf(attachment), imageGeneration = true) }
                Diagnostics.log("IMG", "attached")
            }

            var memorySnapshot: String? = null

            /** 本轮请求开始时的搜索开关。 */
            var switchBaseline = liveSearchSwitch(route.activeApiProfileId)

            /** 已经吐出可见正文；此后的开关变化不再重发（撤回已显示内容的代价更大）。 */
            var bodyCommitted = false

            /** agentLoop 当前轮次的历史：用来判断是否已经执行过工具调用。 */
            var activeHistory: com.simplechat.app.net.WebToolHistory? = null

            fun searchSwitchFlippedBeforeBody(): Boolean = shouldRestartForSearchSwitch(
                startedEnabled = switchBaseline,
                currentEnabled = liveSearchSwitch(route.activeApiProfileId),
                canSearch = searchRoute != AgentSearchRoute.UNAVAILABLE,
                bodyCommitted = bodyCommitted,
                toolCalled = activeHistory?.transcript?.events?.any {
                    it.kind == com.simplechat.app.net.AgentTranscriptKind.TOOL_CALL
                } == true,
            )

            suspend fun streamAttempt(textOnly: Boolean) {
                /*
                 * 头部上下文只允许放**不随时间变化**的内容。
                 *
                 * 前缀缓存从第一个 token 开始匹配：这里一旦出现当天日期，本地零点
                 * 之后每个请求都会从头部失配，整段历史重新 prefill —— 用户看到的就是
                 * "过了零点所有缓存都要重新命中"（1.2.5 起的真实事故）。
                 * 日期一律走 [turnTailNote]（尾部注记，docs/43 §53.4.1）。
                 */
                val headContext = headContextForGeneratedImage(
                    discussingImage && previousImage != null && !options.model.supportsVision,
                )
                if (nativeGeminiTurn && !textOnly) {
                    generateTurnImage(turnImageRequest(latestQuestion, imageIntent == ImageGenerationIntent.EDIT || attachedImages.isNotEmpty()))
                    return
                }
                val imageTool = ImageToolCall()
                val attempt = ++agentAttempt
                var activeRound = 0
                fun agentLog(round: Int, event: String) {
                    activeRound = round
                    Diagnostics.log("AGENT", "turn=$turnId attempt=$attempt round=$round $event")
                }
                val runImageTool: (suspend (com.simplechat.app.net.ImageToolInvocation) -> AgentToolOutcome)? =
                    if (imageToolEnabled && !textOnly) { invocation ->
                        val edit = invocation.operation == ImageToolOperation.EDIT ||
                            contextualEdit && (explicitReference || editReferences.isNotEmpty())
                        when {
                            blocksImageToolExecution(latestQuestion) -> AgentToolOutcome(AgentToolStatus.BLOCKED, "No image was generated. The request was explicitly non-generative or only asked about capability.")
                            edit && editReferences.isEmpty() -> AgentToolOutcome(AgentToolStatus.INVALID_ARGUMENTS, "No image was generated. Ask the user to attach the original image.")
                            else -> {
                                // 图片工具接管：展示上撤掉工具调用前的正文/正文块（运行时快照保留原文，收尾按 pendingImageTool 过滤）。
                                runtimeCursor = drainRuntimeEvents(runtimeCursor, conversationId)
                                preImageContent += currentDisplay(replyId)?.content.orEmpty()
                                preImageTextBlocks += currentDisplay(replyId)?.timeline?.count { it is ReplyBlock.Text } ?: 0
                                patch(replyId) { message ->
                                    message.copy(
                                        content = "",
                                        timeline = if (extended) message.timeline.filterNot { it is ReplyBlock.Text } else research.blocks,
                                    )
                                }
                                try {
                                    generateTurnImage(turnImageRequest(invocation.prompt, edit))
                                    AgentToolOutcome.success("Image generated and attached to this reply by SimpleChat. No image pixels were sent to the chat model.")
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    imageToolFailed = true
                                    Diagnostics.log("IMG", "tool request failed: ${error.javaClass.simpleName}")
                                    AgentToolOutcome(AgentToolStatus.FAILED, "Image generation failed. No image was attached. Tell the user they can retry.")
                                }
                            }
                        }
                    } else null
                val webSession = if (!textOnly && prefix == null && searchRoute == AgentSearchRoute.INDEPENDENT) {
                    WebResearchSession(route.copy(baseUrl = route.baseUrl.ifBlank { routeProvider.defaultBaseUrl }), latestQuestion,
                        recentTurns = messages.filter { it.role == MessageRole.USER && it.id != latestUser?.id }
                            .takeLast(3).map { "user" to it.content.take(700) }) { blocks ->
                        runtimeCursor = drainRuntimeEvents(runtimeCursor, conversationId)
                        val added = blocks.drop(research.blocks.size)
                        research = research.copy(blocks = blocks)
                        if (extended && runtimeTurnReady && added.isNotEmpty()) {
                            runCatching { conversationRuntime.appendTurnBlocks(turnId, encodeReplyBlocks(added), SystemClock.elapsedRealtime()) }
                            patch(replyId) { it.copy(timeline = it.timeline + added) }
                        } else {
                            patch(replyId) { message ->
                                message.copy(timeline = plainTimeline(research, message.reasoning.orEmpty(), message.content, citations, reasoningStartedAt, reasoningEndedAt))
                            }
                        }
                    }
                } else null
                val nativeQueries = mutableSetOf<String>()
                val pageUrls = toolPolicy.readablePageUrls
                suspend fun lookupThroughFlash(input: String, fetch: Boolean): AgentToolOutcome {
                    return if (nativeQueries.size >= 3 || !nativeQueries.add(if (fetch) input else input.lowercase())) {
                        AgentToolOutcome(AgentToolStatus.BUDGET_EXCEEDED, "Web request already attempted or budget exhausted.")
                    } else {
                        val lookupId = "lookup-${java.util.UUID.randomUUID()}"
                        val lookupTurn = "$lookupId-turn"
                        val lookupReply = "$lookupId-reply"
                        val evidence = ConversationRuntime()
                        var lookupSeq = 1L
                        try {
                        val baseUrl = route.baseUrl.ifBlank { routeProvider.defaultBaseUrl }
                        val headers = routeProvider.headersFor(openCodeSessionId)
                        val instruction = if (fetch) "Read the supplied public URL. Return concise evidence from the page."
                            else "Use native web search for the supplied public query. Return concise evidence with source URLs."
                        val lookupRequest = buildAnthropicRequest(
                            model = options.model.id, systemPrompt = instruction,
                            path = listOf(UiMessage("web-lookup", MessageRole.USER, input)),
                            searchEnabled = !fetch, thinkingEnabled = false, requestTitle = false,
                            latestReminder = null, maxTokens = 1024, deepSeekExtensions = true,
                        )
                        var lookupFailed = false
                        var lookupStop: String? = null
                        val lookupStartedAt = SystemClock.elapsedRealtime()
                        evidence.createConversation(lookupId, "", lookupStartedAt)
                        evidence.beginTurn(
                            TurnRequest(
                                turnId = lookupTurn,
                                conversationId = lookupId,
                                messageId = lookupReply,
                                userMessage = null,
                                seed = null,
                                nowMillis = lookupStartedAt,
                            ),
                        )
                        val completed = kotlinx.coroutines.withTimeoutOrNull(35_000) {
                            agentLog(activeRound, "bridge wire protocol=ANTHROPIC tools=${lookupRequest.tools.joinToString(",") { it.name }} choice=-")
                            chatApi.streamMessage(baseUrl, route.apiKey, lookupRequest, extraHeaders = headers,
                                retryBeforeContent = false).collect { event ->
                                if (event is StreamEvent.Error) lookupFailed = true
                                if (event is StreamEvent.Stopped) lookupStop = event.reason
                                event.toStreamDelta()?.let { delta ->
                                    val ack = evidence.pushStream(lookupTurn, lookupSeq, SystemClock.elapsedRealtime(), listOf(delta))
                                    lookupSeq = ack.nextSeq
                                }
                            }
                            true
                        }
                        agentLog(activeRound, "bridge response stop=${diagnosticToken(lookupStop)} error=$lookupFailed timeout=${completed != true}")
                        val lookupSummary = evidence.finishTurn(
                            lookupTurn,
                            if (lookupFailed) TurnOutcome.Failed("lookup failed") else TurnOutcome.Completed,
                            SystemClock.elapsedRealtime(),
                        )
                        val lookupBlocks = decodeReplyBlocks(lookupSummary.snapshot.timelineJson)
                        val blocks = lookupBlocks.filter { it is ReplyBlock.ToolUse || it is ReplyBlock.SearchResult || it is ReplyBlock.FetchResult }
                        if (blocks.isNotEmpty()) {
                            runtimeCursor = drainRuntimeEvents(runtimeCursor, conversationId)
                            research = research.copy(blocks = research.blocks + blocks)
                            if (extended && runtimeTurnReady) {
                                runCatching { conversationRuntime.appendTurnBlocks(turnId, encodeReplyBlocks(blocks), SystemClock.elapsedRealtime()) }
                                patch(replyId) { it.copy(timeline = it.timeline + blocks) }
                            } else {
                                patch(replyId) { message ->
                                    message.copy(timeline = plainTimeline(research, message.reasoning.orEmpty(), message.content, citations, reasoningStartedAt, reasoningEndedAt))
                                }
                            }
                        }
                        if (completed == true && !lookupFailed && fetch &&
                            blocks.filterIsInstance<ReplyBlock.FetchResult>().any { !it.failed } && lookupSummary.snapshot.content.isNotBlank()) {
                            AgentToolOutcome.success(lookupSummary.snapshot.content.take(4000) + "\nSource: $input")
                        } else if (!fetch && completed == true && !lookupFailed && com.simplechat.app.net.hasSuccessfulWebSearch(blocks)) {
                            val sources = blocks.filterIsInstance<ReplyBlock.SearchResult>().flatMap { it.results }
                                .distinctBy { it.url }.take(12)
                            AgentToolOutcome.success(lookupSummary.snapshot.content.take(4000) + "\nSources:\n" + sources.joinToString("\n") {
                                "${it.url} ${it.title.orEmpty().take(160)} ${it.snippet.orEmpty().take(300)}"
                            })
                        } else if (completed != true || lookupFailed || blocks.any {
                                it is ReplyBlock.SearchResult && it.failed || it is ReplyBlock.FetchResult && it.failed
                            }) {
                            AgentToolOutcome(AgentToolStatus.FAILED, "The native web request failed; no evidence was obtained.")
                        } else {
                            AgentToolOutcome(AgentToolStatus.EMPTY, "The native web tool returned no usable evidence.")
                        }
                        } finally {
                            evidence.close()
                        }
                    }
                }
                val searchThroughFlash: (suspend (String) -> AgentToolOutcome)? = if (!textOnly && searchRoute == AgentSearchRoute.FLASH_BRIDGE) { query ->
                    lookupThroughFlash(query, fetch = false)
                } else null
                val fetchThroughFlash: (suspend (String) -> AgentToolOutcome)? = if (!textOnly && route.officialFlash && imageToolEnabled &&
                    webSession == null && pageUrls.isNotEmpty()) { raw ->
                    val url = com.simplechat.app.net.publicPage(raw)?.takeIf { it in pageUrls }
                    if (url == null) AgentToolOutcome(AgentToolStatus.BLOCKED, "Only public URLs supplied in the current request can be read.")
                    else lookupThroughFlash(url, fetch = true)
                } else null
                // 与统计侧共用同一份工具政策；只在每轮读取实时开关和本次是否 textOnly。
                fun runtimeState(): AgentRuntimeState = toolPolicy.runtimeState(liveSearchSwitch(route.activeApiProfileId), textOnly)
                fun resolveSearchAnswerFailure() {
                    discardStaleSearchAnswer()
                    failure = Res.get(R.string.search_answer_unresolved)
                }
                /*
                 * 记忆检索有约 1s 的预算（扫描 + 载入），放在发送链路上就是首 token 前的串行等待。
                 * 打字停手时已经预取过同一句话，就直接用那份；否则现算。
                 */
                val memoryText = memorySnapshot ?: run {
                    val prefetched = if (route.crossChatMemory && (agentSession?.allows(AgentSessionSnapshot.TOOL_CROSS_CHAT_MEMORY) ?: true)) prefetchedMemory(conversationId, latestQuestion) else null
                    (prefetched ?: if (agentSession?.allows(AgentSessionSnapshot.TOOL_CROSS_CHAT_MEMORY) != false) crossChatMemoryFor(route, conversationId, latestQuestion) else "").also { memorySnapshot = it }
                }
                contextUsageTracker.recordInjectedMemory(generation, conversationId, latestUser?.id, memoryText)
                if (extended) {
                    val request = buildAnthropicRequestNow(
                        prefix, headContext, route, options, searchRoute == AgentSearchRoute.FLASH_NATIVE && !textOnly, textOnly, memoryText,
                        today = turnDate,
                        generateImageTool = imageToolEnabled && !textOnly,
                        visualFollowUp = visualFollowUp,
                    )
                    val hasAttachments = !textOnly && request.messages.any {
                        it.role == "user" && it.content is kotlinx.serialization.json.JsonArray
                    }
                    agentLoop(
                        webSession, selectedApiStyle, runImageTool, searchThroughFlash, fetchThroughFlash,
                        runtime = ::runtimeState, onSearchAnswerRetry = ::discardStaleSearchAnswer,
                        onSearchAnswerUnresolved = ::resolveSearchAnswerFailure, observe = ::agentLog,
                    ) { history, offer, _ ->
                        activeHistory = history
                        contextUsageTracker.recordLiveToolHistory(generation, liveToolHistoryTokens(history))
                        val prepared = history.anthropic(request, offer, fetch = history.requestState.webFetchEnabled,
                            search = history.requestState.clientSearchEnabled)
                        optionalFieldsSent = prepared.tools.isNotEmpty() || prepared.title != null || hasAttachments
                        agentLog(history.round, "wire tools=${prepared.tools.joinToString(",") { it.name }} choice=-")
                        agentTranscript = history.transcript
                        imageCallHandled = imageCallHandled || history.imageHandled
                        chatApi.streamMessage(
                        baseUrl = route.baseUrl.ifBlank { routeProvider.defaultBaseUrl },
                        apiKey = route.apiKey,
                        request = prepared,
                        extraHeaders = routeProvider.headersFor(openCodeSessionId) +
                            if (!textOnly && route.supportsFileReferences && (route.filesApi.enabled || messages.any { message -> message.attachments.any { it.fileId != null } }))
                                mapOf("anthropic-beta" to "files-api-2025-04-14") else emptyMap(),
                        contextWindow = options.model.contextWindow,
                        extraInputTokens = outgoingAttachmentBudgetTokens(),
                        /*
                         * 开搜索的请求**不自动重发**：服务端可能已经真的执行过一次搜索，
                         * 重发就是重复抓取 / 重复计费。纯文本请求没有副作用，断流重发一次是安全的。
                         */
                        retryBeforeContent = !history.requestState.webEnabled && !history.requestState.nativeFetchEnabled,
                    ) }.collect { event ->
                        /*
                         * 用户在本轮请求还没吐出正文时拨开了搜索开关：丢掉这次请求、按新状态重发。
                         * 此时没有任何可见正文，重发是免费的；晚一轮生效才是"开关不实时"的来源。
                         */
                        if (!bodyCommitted && searchSwitchFlippedBeforeBody()) throw SearchSwitchFlipped()
                        val now = SystemClock.elapsedRealtime()
                        when (event) {
                            is StreamEvent.BlockStart -> {
                                if (event.block is ReplyBlock.Text) {
                                    bodyCommitted = true
                                    noteBody()
                                }
                                if (event.block is ReplyBlock.Thinking) noteThinking()
                                pushEvent(event, now)
                            }

                            is StreamEvent.TextDelta -> {
                                if (event.text.isNotEmpty()) {
                                    bodyCommitted = true
                                    noteBody()
                                    contentChars += event.text.length
                                }
                                pushEvent(event, now)
                            }

                            is StreamEvent.ThinkingDelta -> {
                                noteThinking()
                                pushEvent(event, now)
                            }

                            is StreamEvent.Title -> {
                                serverTitle = event.text
                                pushEvent(event, now)
                            }

                            is StreamEvent.CitationDelta, is StreamEvent.SignatureDelta,
                            is StreamEvent.BlockStop -> {
                                imageTool.consume(event)
                                pushEvent(event, now)
                            }

                            is StreamEvent.Stopped -> {
                                imageTool.consume(event)
                                pushEvent(event, now)
                            }

                            is StreamEvent.Usage -> {
                                recordUsage(event)
                                pushEvent(event, now)
                            }

                            is StreamEvent.ToolCallDelta -> {
                                imageTool.consume(event)
                                pushEvent(event, now)
                            }

                            StreamEvent.Done -> Unit

                            // 流内错误对象是**上游网关原文**（如 `No available channel …`）：
                            // 先翻成人话，认不出才保留原文（见 `serverErrorText`）
                            is StreamEvent.Error -> {
                                Diagnostics.log(
                                    "CHAT",
                                    "stream error code=${event.code} " +
                                        "retryable=${event.retryable} msg=${event.message.take(300)}",
                                )
                                failure = sendError(event)
                            }

                            // 块通道不该出现这两类增量；出现了说明通道配错，忽略
                            is StreamEvent.Content, is StreamEvent.Reasoning -> Unit
                        }
                    }
                } else {
                    val outgoing = buildRequestMessages(headContext, route, options, textOnly, memoryText, visualFollowUp)
                    /*
                     * 时间上下文：本轮只取一次，Agent 的多次请求复用同一份（docs/43 §53.6.1）。
                     * 它只走**尾部**注记 —— 关闭时间感知时退回日期锚点，仍然不进头部。
                     */
                    val timeNote = turnTailNote(today = turnDate)
                    val builtInFlash = route.officialFlash && !textOnly
                    val readLink = builtInFlash && HttpLink.containsMatchIn(latestQuestion)
                    val title = builtInFlash && shouldRequestTitle()
                    val search = builtInFlash && searchRoute == AgentSearchRoute.FLASH_NATIVE
                    val openAiSearch = !textOnly && searchRoute == AgentSearchRoute.RESPONSES_NATIVE
                    val hasAttachments = !textOnly && outgoing.any { it.content is kotlinx.serialization.json.JsonArray }
                    agentLoop(
                        webSession, selectedApiStyle, runImageTool, searchThroughFlash, fetchThroughFlash,
                        runtime = ::runtimeState, onSearchAnswerRetry = ::discardStaleSearchAnswer,
                        onSearchAnswerUnresolved = ::resolveSearchAnswerFailure, observe = ::agentLog,
                    ) { history, offer, onOutput ->
                        activeHistory = history
                        contextUsageTracker.recordLiveToolHistory(generation, liveToolHistoryTokens(history))
                        agentTranscript = history.transcript
                        imageCallHandled = imageCallHandled || history.imageHandled
                        chatApi.streamChat(
                        apiStyle = selectedApiStyle,
                        baseUrl = route.baseUrl.ifBlank { routeProvider.defaultBaseUrl },
                        apiKey = route.apiKey,
                        model = options.model,
                        messages = outgoing + history.chat,
                        turnContextNote = timeNote,
                        independentWeb = offer,
                        independentFetch = history.requestState.webFetchEnabled,
                        independentSearch = history.requestState.clientSearchEnabled,
                        agentStateInstruction = history.runtimeInstruction,
                        automaticWebSearchAllowed = history.requestState.automaticSearchEnabled,
                        onRequestMetadata = { tools, choice ->
                            optionalFieldsSent = tools.isNotEmpty() || hasAttachments || title && !history.textOnlyAnswer &&
                                history.chat.isEmpty() && history.responses.isEmpty()
                            agentLog(history.round, "wire tools=${tools.joinToString(",")} choice=${choice ?: "-"}")
                        },
                        /* 同 Anthropic 通道：开搜索/读链的请求不自动重发，避免重复抓取与计费。 */
                        retryBeforeContent = !history.requestState.webEnabled && !history.requestState.nativeFetchEnabled,
                        responseHistory = history.responses,
                        onResponseOutput = onOutput,
                        imageToolCompleted = history.imageHandled,
                        webToolCompleted = history.webUsed,
                        search = search && history.requestState.nativeSearchEnabled,
                        openAiSearch = openAiSearch && history.requestState.nativeSearchEnabled,
                        readLink = readLink && history.requestState.nativeFetchEnabled,
                        requestTitle = title && !history.textOnlyAnswer && history.chat.isEmpty() && history.responses.isEmpty(),
                        generateImageTool = history.imageOffered,
                        thinkingEnabled = options.thinkingEnabled,
                        reasoningEffort = options.reasoningEffort,
                        maxTokens = options.maxTokens,
                        temperature = options.temperature.toDouble(),
                        topP = options.topP.toDouble(),
                        extraHeaders = routeProvider.headersFor(openCodeSessionId),
                        extraInputTokens = outgoingAttachmentBudgetTokens(),
                    ) }.collect { event ->
                        if (!bodyCommitted && searchSwitchFlippedBeforeBody()) throw SearchSwitchFlipped()
                        val now = SystemClock.elapsedRealtime()
                        when (event) {
                            is StreamEvent.Reasoning -> {
                                // 请求档位控制发送参数，显示以服务端实际返回为准。
                                // 保留空白分片，等收到可见文字才开始计时和发布思考内容。
                                if (reasoningStartedAt == null && reasoningEndedAt == null && event.text.isNotBlank()) noteThinking()
                                pushEvent(event, now)
                            }

                            is StreamEvent.Content -> {
                                bodyCommitted = true
                                noteBody()
                                contentChars += event.text.length
                                pushEvent(event, now)
                            }

                            is StreamEvent.Title -> {
                                serverTitle = event.text
                                pushEvent(event, now)
                            }
                            is StreamEvent.CitationDelta -> {
                                citations[event.citation.url] = event.citation
                                pushEvent(event, now)
                            }

                            /* 有些网关把用量放在流末尾单独一帧 —— 这里如实收下，
                               缓存命中率就是从这里来的（见 recordUsage）。 */
                            is StreamEvent.Usage -> {
                                recordUsage(event)
                                pushEvent(event, now)
                            }

                            is StreamEvent.ToolCallDelta -> {
                                imageTool.consume(event)
                                pushEvent(event, now)
                            }

                            StreamEvent.Done -> Unit

                            // 流内错误对象是**上游网关原文**（如 `No available channel …`）：
                            // 先翻成人话，认不出才保留原文（见 `serverErrorText`）
                            is StreamEvent.Error -> {
                                Diagnostics.log(
                                    "CHAT",
                                    "stream error code=${event.code} " +
                                        "retryable=${event.retryable} msg=${event.message.take(300)}",
                                )
                                failure = sendError(event)
                            }

                            is StreamEvent.Stopped -> {
                                imageTool.consume(event)
                                pushEvent(event, now)
                            }

                            // 块级事件只属于 Anthropic 通道；这条路径上忽略
                            else -> Unit
                        }
                    }
                }
                if (imageToolEnabled && !textOnly && !imageCallHandled) {
                    if (failure == null && imageTool.endedWithoutCall) {
                        if (contextualEdit && explicitReference && editReferences.isEmpty()) {
                            localAnswer = Res.get(R.string.image_tool_reference_missing)
                        } else if (isExplicitImageRequest(latestQuestion, imageIntent)) {
                            imageFallback = turnImageRequest(latestQuestion, imageIntent == ImageGenerationIntent.EDIT)
                            localAnswer = Res.get(R.string.image_tool_not_called)
                        }
                    }
                }
            }

            var switchRestarts = 0
            suspend fun sendAttempt(textOnly: Boolean) {
                contextRejection = null
                try {
                    streamAttempt(textOnly)
                } catch (error: com.simplechat.app.data.AppTextException) {
                    if (error.text.resId != R.string.error_context_budget) throw error
                    contextRejection = CompactionRequestFailure(CompactionFailureKind.INPUT_LIMIT)
                    failure = error.userMessage()
                } catch (flipped: SearchSwitchFlipped) {
                    /*
                     * 首 token 前拨开搜索开关：撤回到本轮起点，按新状态重发一次。
                     * 只重发一次 —— 用户连续乱拨不该让请求无限循环。
                     */
                    if (switchRestarts++ > 0) throw flipped
                    switchBaseline = liveSearchSwitch(route.activeApiProfileId)
                    bodyCommitted = false
                    discardStaleSearchAnswer()
                    Diagnostics.log("AGENT", "turn=$turnId transition reason=search_switch_flip")
                    sendAttempt(textOnly)
                }
            }

            fun canRetryThisTurn(): Boolean {
                runtimeCursor = drainRuntimeEvents(runtimeCursor, conversationId)
                val live = currentDisplay(replyId)
                val liveBlank = live == null || (live.content.isBlank() && live.reasoning.isNullOrBlank() &&
                    live.timeline.none { it is ReplyBlock.Text || it is ReplyBlock.Thinking })
                return research.blocks.isEmpty() && !pendingImageTool && prefix == null && liveBlank &&
                    generation == streamGeneration && !stoppedByUser
            }

            try {
                sendAttempt(omitAttachmentsAndTools)
                var textOnly = omitAttachmentsAndTools
                if (canDegrade && !textOnly && !wantsImage && canRetryThisTurn()) {
                    textOnly = true
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    failure = null
                    research = com.simplechat.app.net.SearchAugmentation()
                    if (runtimeTurnReady) {
                        runCatching { conversationRuntime.resetTurn(turnId, SystemClock.elapsedRealtime()) }
                        runtimeSeq = 1
                        displayProjector.resetTurn()
                        runtimeCursor = drainRuntimeEvents(runtimeCursor, conversationId)
                    }
                    citations.clear()
                    patch(replyId) { it.copy(timeline = emptyList(), content = "", reasoning = null) }
                    if (route.showRetrySkipNotice) retrySkipNotice = Res.get(R.string.retry_skipped_notice)
                    Diagnostics.log("AGENT", "turn=$turnId transition reason=optional_fields_rejected")
                    sendAttempt(textOnly)
                }
                val limit = contextRejection
                if (limit != null && canRetryThisTurn()) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val recoveryWindow = minOf(options.model.contextWindow, limit.inputLimit ?: 128_000)
                    try {
                        if (compactHistory(conversationId, options.model,
                                route.baseUrl.ifBlank { routeProvider.defaultBaseUrl }, route.apiKey,
                                routeProvider.headersFor(openCodeSessionId), selectedApiStyle, recoveryWindow,
                            ) && canRetryThisTurn()
                        ) {
                            failure = null
                            if (route.showRetrySkipNotice) retrySkipNotice = Res.get(R.string.context_recovery_applied)
                            Diagnostics.log("AGENT", "turn=$turnId transition reason=context_compacted")
                            sendAttempt(textOnly)
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        failure = listOfNotNull(failure, compactionErrorText(error)).joinToString("\n")
                    }
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                cancelled = true
            } catch (t: Throwable) {
                if (!stoppedByUser) {
                    val category = (t as? com.simplechat.app.data.AppTextException)?.text?.resId
                    val http = (t as? com.simplechat.app.net.ServiceApi.HttpFailure)?.status
                    android.util.Log.w("SimpleChat/Send", "protocol=$apiStyle error=${t.javaClass.simpleName} http=$http category=${Res.nameOrNull(category)}")
                    failure = t.userMessage()
                }
            } finally {
                eventPump.cancel()
                checkpointLoop.cancel()
                contextUsageTracker.clearLiveToolHistory(generation)
            }

            val finishedAt = SystemClock.elapsedRealtime()
            agentTranscript?.let { transcript ->
                val calls = transcript.events.count { it.kind == com.simplechat.app.net.AgentTranscriptKind.TOOL_CALL }
                val results = transcript.events.count { it.kind == com.simplechat.app.net.AgentTranscriptKind.TOOL_RESULT }
                Diagnostics.log("AGENT", "turn=$turnId attempt=$agentAttempt events=${transcript.events.size} calls=$calls results=$results")
            }
            // 把流式期间尚未拉取的事件补齐再判断"无内容"。
            runtimeCursor = drainRuntimeEvents(runtimeCursor, conversationId)
            if (reasoningStartedAt != null && reasoningEndedAt == null) reasoningEndedAt = finishedAt

            /*
             * 这里**不做任何"审核/撤回"处理**。
             *
             * 客户端只负责一件事：服务端发来什么就显示什么、存什么。`stop_reason` 原样记进
             * 数据库（`stopReason`），不据此删改内容 —— 早先按 Anthropic 文档的
             * "refusal 时丢弃已下发内容"做过一次，结果是一段已经写完的回复在收尾瞬间被吞掉，
             * 用户看到的只有"写完了，然后没了"。那是数据丢失，客户端没有理由替服务端做这件事。
             */
            val preFinish = currentDisplay(replyId)
            if (failure == null && !cancelled && generation == streamGeneration &&
                !pendingImageTool && !generatedImageAttached && !imageToolFailed &&
                localAnswer == null && preFinish?.content.isNullOrBlank()
            ) {
                Diagnostics.log("CHAT", "model stream ended without answer stop=${preFinish?.stopReason}")
                failure = Res.get(R.string.error_no_content)
            }

            // 收尾：把 runtime turn 提交为完整快照（取消/失败时提交已收到的部分内容）。
            val outcomeCancelled = cancelled || generation != streamGeneration
            val runtimeOutcome: TurnOutcome = when {
                outcomeCancelled -> TurnOutcome.Cancelled
                failure != null -> TurnOutcome.Failed(failure!!)
                else -> TurnOutcome.Completed
            }
            val summary = if (runtimeTurnReady) {
                runCatching { conversationRuntime.finishTurn(turnId, runtimeOutcome, finishedAt) }.getOrNull()
            } else null
            if (activeRuntimeTurnId == turnId) activeRuntimeTurnId = null
            runtimeCursor = drainRuntimeEvents(runtimeCursor, conversationId)
            val committed = summary?.snapshot ?: currentDisplay(replyId)?.toRuntimeSnapshot()

            var contentText = committed?.content ?: ""
            var reasoningText = committed?.reasoning.orEmpty()
            var timeline: List<ReplyBlock> = if (extended) {
                committed?.timelineJson?.let(::decodeReplyBlocks)
                    ?: plainTimeline(research, reasoningText, contentText, citations, reasoningStartedAt, reasoningEndedAt)
            } else {
                plainTimeline(research, reasoningText, contentText, citations, reasoningStartedAt, reasoningEndedAt)
            }
            if (pendingImageTool || generatedImageAttached || imageToolFailed) {
                if (preImageContent.isNotEmpty() && contentText.startsWith(preImageContent)) {
                    contentText = contentText.removePrefix(preImageContent)
                }
                if (preImageTextBlocks > 0) {
                    var remaining = preImageTextBlocks
                    timeline = timeline.filter { block ->
                        if (block is ReplyBlock.Text && remaining > 0) {
                            remaining--
                            false
                        } else {
                            true
                        }
                    }
                }
            }
            val stopReason = committed?.stopReason

            val status = when {
                outcomeCancelled -> MessageStatus.STOPPED
                generatedImageAttached -> MessageStatus.DONE
                imageToolFailed -> MessageStatus.ERROR
                failure != null -> MessageStatus.ERROR
                else -> MessageStatus.DONE
            }
            if (status == MessageStatus.DONE && com.simplechat.app.net.hasSuccessfulWebSearch(timeline) &&
                com.simplechat.app.net.deniesSearchCapability(contentText)
            ) {
                Diagnostics.log("CHAT", "suppressed answer contradicting successful web search")
                contentText = Res.get(R.string.search_answer_contradicts_tool)
                timeline = timeline.filterNot { it is ReplyBlock.Text } + ReplyBlock.Text(contentText)
            }
            val ttft = firstTokenAt?.minus(startedAt)
            val seconds = (finishedAt - startedAt).coerceAtLeast(1) / 1000f
            // 粗估：中文约 1 token ≈ 1.6 字符，仅用于性能仪表展示
            val tps = if (contentChars > 0) (contentChars / 1.6f) / seconds else null
            val finalContent = when {
                generatedImageAttached -> contentText.ifBlank { Res.get(R.string.image_generated) }
                imageToolFailed -> contentText.ifBlank { Res.get(R.string.image_generate_failed) }
                pendingImageTool -> ""
                localAnswer != null && status == MessageStatus.DONE -> localAnswer.orEmpty()
                else -> contentText
            }
            val directImageRequest = imageFallback.takeIf { status == MessageStatus.DONE }
            if ((pendingImageTool && !generatedImageAttached && !imageToolFailed) || localAnswer != null) {
                timeline = timeline.filterNot { it is ReplyBlock.Text }
            }
            val finalReasoning = reasoningText
            /*
             * **真实**思考时长 = 首条思维链 → 首条正文。
             *
             * 先前用的是 `finishedAt - startedAt`，也就是"想 + 写"的总时长，
             * 却挂在「已深度思考」后面 —— 想 5 秒、写 25 秒会显示成 30 秒。
             *
             * 没等到正文就结束（用户中断 / 出错）时，用结束时刻兜底。
             *
             * 续写且这一轮没再思考时，思考时长要**沿用上一轮的值** ——
             * 否则一条「已深度思考 · 8 秒」的回复，点一下继续生成就变成"没思考过"。
             */
            val localThinkingMs = reasoningStartedAt?.let { start -> (reasoningEndedAt ?: finishedAt) - start }
            val liveThinkingMs = if (extended) totalThinkingMillis(timeline) ?: localThinkingMs else localThinkingMs
            val thinkingMs = liveThinkingMs ?: prefix?.reasoningSeconds?.times(1000)

            patch(replyId) {
                it.copy(
                    content = finalContent,
                    reasoning = finalReasoning.ifEmpty { null },
                    status = status,
                    errorMessage = failure,
                    ttftMs = ttft,
                    tps = tps,
                    reasoningSeconds = thinkingMs?.let { thinkingSeconds(it) },
                    timeline = timeline,
                    stopReason = stopReason,
                    imageRequest = directImageRequest ?: it.imageRequest,
                )
            }

            // 终写一次：即使进程被杀，内容也已落库
            val persisted = withContext(NonCancellable) {
                // Wait for any in-flight checkpoint so it cannot overwrite the final row.
                runCatching { eventPump.join() }
                runCatching { checkpointLoop.cancel(); checkpointLoop.join() }
                runCatching {
                    withContext(Dispatchers.IO) {
                        repository.finishMessage(
                            id = replyId,
                            content = finalContent,
                            reasoning = finalReasoning,
                            status = status,
                            errorMessage = failure,
                            ttftMs = ttft,
                            tps = tps,
                            thinkingMs = thinkingMs,
                            timeline = timeline,
                            stopReason = stopReason,
                            tokensIn = lastUsage?.promptTokens?.takeIf { it > 0 },
                            tokensOut = lastUsage?.completionTokens?.takeIf { it > 0 },
                            cacheHitTokens = lastUsage?.cacheHitTokens,
                            directImageRequest = directImageRequest,
                        )
                        repository.touchConversation(conversationId)
                    }
                }.onFailure { error ->
                    android.util.Log.e("SimpleChat/Save", "Reply persistence failed: ${error.javaClass.simpleName}")
                    Diagnostics.e("SAVE", "reply persistence failed", error)
                    if (conversationId == currentConversationId) {
                        banner = Res.get(R.string.reply_save_failed)
                        patch(replyId) { it.copy(status = MessageStatus.ERROR, errorMessage = Res.get(R.string.reply_save_failed)) }
                    }
                }.isSuccess
            }

            /*
             * 把这轮的用量写回内存里那条消息：落库的已是最新值，但界面统计读的是
             * 内存列表 —— 不补这一下，「本会话消耗」要等重新打开会话才会更新。
             */
            if (persisted && conversationId == currentConversationId) {
                patch(replyId) { message ->
                    message.copy(
                        tokensIn = lastUsage?.promptTokens?.takeIf { it > 0 },
                        tokensOut = lastUsage?.completionTokens?.takeIf { it > 0 },
                        cacheHitTokens = lastUsage?.cacheHitTokens,
                    )
                }
            }

            /*
             * 服务端给了标题就用它 —— 比另发一次请求让模型起名更省、更准，
             * 而且这是官方 Chat Demo 的做法（`title.enabled` 的返回值）。
             */
            val title = (serverTitle ?: committed?.title)?.trim()
            if (!title.isNullOrEmpty()) {
                withContext(NonCancellable) {
                    runCatching { repository.renameConversation(conversationId, title) }
                }
                serverTitleRequestedFor = conversationId
            }

            /*
             * 失败**不再重复弹 banner**：
             *
             * 错误已经写在这条回复的 `errorMessage` 上（消息里那行红字 + 重试按钮），
             * 再弹一条一模一样的 banner 只是噪声 —— v1.1.3 之前的截图里同一个
             * `stream was reset` 就是上下各显示一次。banner 只留给"与某条消息无关"的
             * 全局提示（未配置 Key、压缩失败等）。
             */
            if (generation == streamGeneration) {
                isStreaming = false
                streamJob = null
                contextUsageTracker.settle(generation)
                // 生成结束：前台服务退回普通优先级，通知随之消失
                BackgroundGeneration.sync(false)
                if (persisted && status == MessageStatus.DONE && conversationId == currentConversationId) {
                    replyCompletions.tryEmit(CompletedReply(conversationId, replyId))
                }
            }

            /*
             * 首轮回复落地后，用一个 **flash 档模型**给会话起个标题。
             *
             * 刻意放在这里而不是"发出去就生成"：拿到回复才知道这段在聊什么，
             * 只根据提问猜出来的标题经常跑偏。
             *
             * 扩展通道已经由服务端给了标题（[serverTitle]），就不再自己发一轮请求。
             */
            if (!pendingImageTool && generation == streamGeneration && conversationId == currentConversationId && status == MessageStatus.DONE && title.isNullOrEmpty()) {
                maybeGenerateTitle(conversationId)
            }
            } catch (fatal: Throwable) {
                if (fatal is kotlinx.coroutines.CancellationException) throw fatal
                // 收尾阶段的意外错误不能吞掉：记录并尽量让界面离开流式态。
                android.util.Log.e("SimpleChat/Send", "Stream finalization failed", fatal)
                Diagnostics.e("CHAT", "stream finalization failed", fatal)
                if (activeRuntimeTurnId == turnId) {
                    runCatching { conversationRuntime.finishTurn(turnId, TurnOutcome.Failed(fatal.userMessage()), SystemClock.elapsedRealtime()) }
                    activeRuntimeTurnId = null
                }
            } finally {
                if (activeRuntimeTurnId == turnId) activeRuntimeTurnId = null
            }
        }
    }

    // ── ConversationRuntime 接入（P1-2b）────────────────────

    /**
     * Load the runtime's canonical conversation from the displayed active path
     * and begin a turn for [replyId].
     *
     * - New / retry / regenerate turns: the display placeholder ([replyId]) is
     *   excluded and `beginTurn` inserts the empty streaming placeholder.
     * - Continuation ([prefix] != null): the existing assistant row is included
     *   and `beginTurn(seed=…)` resumes from its content / reply blocks.
     */
    private fun beginRuntimeTurn(
        conversationId: String,
        replyId: String,
        turnId: String,
        prefix: UiMessage?,
        nowMillis: Long,
    ) {
        val includeReply = prefix != null
        val path = messages.filter { includeReply || it.id != replyId }
        conversationRuntime.load(runtimeCheckpoint(conversationId, currentConversationTitle.orEmpty(), path))
        conversationRuntime.beginTurn(
            TurnRequest(
                turnId = turnId,
                conversationId = conversationId,
                messageId = replyId,
                userMessage = null,
                seed = prefix?.let { message ->
                    TurnSeed(
                        content = message.content,
                        reasoning = message.reasoning.orEmpty(),
                        timelineJson = if (message.timeline.isEmpty()) null else encodeReplyBlocks(message.timeline),
                    )
                },
                nowMillis = nowMillis,
            ),
        )
    }

    /** Pull queued runtime events and apply them to the display buffer. */
    private fun drainRuntimeEvents(cursor: Long, conversationId: String): Long {
        var current = cursor
        while (true) {
            val batch = conversationRuntime.pollEvents(current, 256)
            if (batch.events.isEmpty()) {
                current = batch.nextCursor
                break
            }
            for (event in batch.events) {
                if (displayProjector.apply(event)) resyncFromRuntime(conversationId)
            }
            current = batch.nextCursor
        }
        return current
    }

    /** Re-read the canonical messages window after a `Resync` event. */
    private fun resyncFromRuntime(conversationId: String) {
        val window = runCatching { conversationRuntime.messages(conversationId, 0, 100_000) }.getOrNull() ?: return
        displayProjector.applyWindow(window.messages)
    }

    private fun currentDisplay(id: String): UiMessage? = messages.lastOrNull { it.id == id }

    /** Plain OpenAI / Responses-channel timeline: research blocks + thinking + answer with citations. */
    private fun plainTimeline(
        research: com.simplechat.app.net.SearchAugmentation,
        reasoning: String,
        answer: String,
        citations: Map<String, com.simplechat.app.net.Citation>,
        reasoningStartedAt: Long?,
        reasoningEndedAt: Long?,
    ): List<ReplyBlock> = research.replyBlocks(reasoning, answer, reasoningStartedAt, reasoningEndedAt).map { block ->
        if (block is ReplyBlock.Text) block.copy(citations = citations.values.toList()) else block
    }

    /**
     * Reopen recovery for a dangling `STREAMING` row: restore it through
     * `ConversationRuntime.load` as `Cancelling`, commit the partial reply via
     * `finishTurn(Cancelled)`, persist it to Room and return the updated path.
     * Falls back to the untouched path (then handled by
     * `resolveDanglingStreams`) if recovery fails for any reason.
     */
    private suspend fun recoverDanglingTurn(conversationId: String, path: List<UiMessage>): List<UiMessage> {
        val index = path.indexOfLast { it.role == MessageRole.ASSISTANT && it.status == MessageStatus.STREAMING }
        if (index < 0) return path
        val dangling = path[index]
        val now = System.currentTimeMillis()
        val recoveryTurn = dangling.toRecoveryTurnCheckpoint(now)
        return try {
            conversationRuntime.load(
                runtimeCheckpoint(
                    conversationId = conversationId,
                    title = currentConversationTitle.orEmpty(),
                    path = path,
                    turn = recoveryTurn,
                ),
            )
            val summary = conversationRuntime.finishTurn(recoveryTurn.turnId, TurnOutcome.Cancelled, now)
            val snapshot = summary.snapshot
            val timeline = decodeReplyBlocks(snapshot.timelineJson)
            val reasoning = snapshot.reasoning.ifEmpty { null }
            withContext(NonCancellable) {
                runCatching {
                    repository.finishMessage(
                        id = dangling.id,
                        content = snapshot.content,
                        reasoning = reasoning,
                        status = MessageStatus.STOPPED,
                        errorMessage = snapshot.errorMessage,
                        thinkingMs = totalThinkingMillis(timeline),
                        timeline = timeline,
                        stopReason = snapshot.stopReason,
                        tokensIn = snapshot.usage?.promptTokens?.toInt()?.takeIf { it > 0 },
                        tokensOut = snapshot.usage?.completionTokens?.toInt()?.takeIf { it > 0 },
                        cacheHitTokens = snapshot.usage?.cacheHitTokens?.toInt(),
                    )
                    repository.touchConversation(conversationId)
                }.onFailure { error ->
                    Diagnostics.e("CHAT", "dangling turn persistence failed", error)
                }
            }
            // Drain the recovery commit so the runtime cursor starts clean for the next turn.
            var cursor = 0L
            while (true) {
                val batch = conversationRuntime.pollEvents(cursor, 256)
                if (batch.events.isEmpty()) break
                cursor = batch.nextCursor
            }
            path.toMutableList().also { list ->
                list[index] = dangling.mergedWith(snapshot).copy(status = MessageStatus.STOPPED)
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            Diagnostics.e("CHAT", "dangling turn recovery failed; falling back to resolveDanglingStreams", error)
            path
        }
    }

    /**
     * 组装扩展通道的请求。
     *
     * 与 [`buildRequestMessages`] 的差别不只是协议：扩展通道的 `system` 只有一个字符串，
     * 所以压缩摘要只能**拼进系统提示词**，不能像 OpenAI 通道那样再塞一条 system 消息。
     */
    private suspend fun buildAnthropicRequestNow(
        prefix: UiMessage?, headContext: String, route: StoredSettings, options: ConversationSettings,
        searchRequested: Boolean, omitAttachmentsAndTools: Boolean, memoryText: String,
        today: java.time.LocalDate = java.time.LocalDate.now(),
        generateImageTool: Boolean = false,
        visualFollowUp: Attachment? = null,
    ): AnthropicRequest {
        skippedNoVision = 0; skippedUnreadable = 0; skippedUnsupportedFiles = 0
        val active = validCompaction(messages, compaction)
        val previousModel = modelSwitchedFrom(messages, options.model.id)
        val modelSwitchContext = previousModel?.let {
            Res.get(R.string.model_switch_context, it, options.model.id)
        }
        val officialDeepSeek = isOfficialDeepSeekEndpoint(route.baseUrl)
        /*
         * 系统提示词只放**不随时间变化**的内容（用户预设、压缩摘要、模型切换说明）。
         * 日期/时刻一律走尾部注记：写进 `system` 会让服务端在本地零点之后
         * 从第一个 token 起失配，整段历史重新 prefill（1.2.5 的真实事故）。
         */
        val system = buildString {
            append(options.composedSystemPrompt(presets))
            if (headContext.isNotBlank()) appendLine().appendLine(headContext)
            if (modelSwitchContext != null) appendLine().appendLine(modelSwitchContext)
            if (active != null && active.summary.isNotBlank()) {
                if (isNotEmpty()) appendLine().appendLine()
                append(Res.get(R.string.prompt_recap_intro))
                append(active.summary)
            }
        }
        /*
         * 官方 DeepSeek 的日期与星期由 `latest_reminder` 提供（flash 走提醒消息、
         * 其余模型走尾部注记），这里只补时刻等它没有的内容；其他端点没有提醒，
         * 由注记自带日期，时间感知关闭时退回日期锚点。
         */
        val timeNote = if (officialDeepSeek) {
            turnTailNote(today = today, includeDate = false, includeWeekday = false, dateFromReminder = true)
        } else {
            turnTailNote(today = today)
        }
        val requestTitle = shouldRequestTitle()

        /*
         * 续写时把这条 assistant 从历史里摘出去：它要以**末尾前缀**的身份出现，
         * 留在历史里就是同一轮回答发了两遍，服务端会把它当成两个不同的回答。
         */
        val outgoingMessages = backfillAttachmentSizes(
            orderedOutgoingMessages(messages, active),
            route,
            timeoutMillis = 4_000,
        )
        val lastUserId = outgoingMessages.lastOrNull { it.role == MessageRole.USER }?.id
        val preparedPath = outgoingMessages
            .filter { it.id != prefix?.id }
            /*
             * 附件在这里整理：落盘字节读回内存（`toDataUrl()` / image block 只认内联），
             * 图片再按真实内容校正（见 `ApiImage`）。
             *
             * ⚠️ 不能像以前那样"条数没变就复用原对象"：落盘附件的 `data` 是空的，
             * 条数当然没变 —— 复用等于把**空图片**发出去，服务端只会回
             * `unsupported image`，而且每一轮都复现（v1.1.2 的真实事故）。
             */
            .map { message ->
                val outgoing = if (message.role != MessageRole.USER) message
                else if (omitAttachmentsAndTools) message.copy(attachments = emptyList())
                else prepareOutgoingUser(message.withVisualFollowUp(lastUserId, visualFollowUp), route, options.model)
                preserveTurnWhenAttachmentsSkipped(message, outgoing)
            }

        /*
         * 跨对话记忆：与 OpenAI 通道同一策略 —— 只拼在**最后一条 user 消息**前，
         * 历史与落库内容都不动。
         */
        val path = if (memoryText.isNotBlank() && lastUserId != null) {
            preparedPath.map { message ->
                if (message.role == MessageRole.USER && message.id == lastUserId) {
                    message.copy(content = "$memoryText\n\n${message.content}")
                } else {
                    message
                }
            }
        } else {
            preparedPath
        }

        /*
         * 官方域才发 DeepSeek 扩展字段（搜索工具 / 服务端标题 /
         * latest_reminder 角色 / thinking.type=disabled）。自建网关或 Claude 兼容中转
         * 遇到这些会 400，而不是"忽略" —— 见 `buildAnthropicRequest` 的说明。
         */
        /*
         * 时间上下文：官方 DeepSeek 的 `latest_reminder` 已带日期与星期，
         * 这里只补时刻/时区/相对间隔，避免两个日期来源打架（docs/43 §53.5.2）。
         * 注记位置由 `buildAnthropicRequest` 统一贴到**最新 user 消息**上（尾部），
         * 与 system 无关。
         */
        return buildAnthropicRequest(
            model = options.model.id,
            systemPrompt = system,
            path = path,
            searchEnabled = searchRequested,
            reasoningEffort = options.model.resolveReasoningEffort(options.reasoningEffort),
            thinkingEnabled = options.thinkingEnabled,
            requestTitle = requestTitle,
            latestReminder = latestReminder(),
            maxTokens = options.maxTokens,
            outputLimit = options.model.maxOutputTokens,
            prefix = prefix,
            deepSeekExtensions = officialDeepSeek,
            allowServerTools = !omitAttachmentsAndTools,
            includeAttachments = !omitAttachmentsAndTools,
            generateImageTool = generateImageTool,
            promptCaching = com.simplechat.app.net.supportsAnthropicPromptCaching(route.baseUrl),
            turnContextNote = timeNote,
            temperature = options.temperature.toDouble(),
            topP = options.topP.toDouble(),
        ).also { request ->
            if (request.messages.none { it.role == "user" }) throw com.simplechat.app.data.AppTextException(R.string.error_no_sendable_messages)
            if (request.title != null) serverTitleRequestedFor = currentConversationId
        }
    }

    /**
     * 本轮的时间地点提醒。
     *
     * 每次请求现算 —— "今天几号"必须跟着真实时间走，缓存一次就会在跨日之后说谎。
     */
    /**
     * 本轮的时间地点提醒。
     *
     * 时间基准与时间上下文**共用同一份** [turnTimeFacts]：同一轮里不能让
     * "今天几号"和"现在几点"来自两次 `now()` —— 跨分钟/跨天的那一帧会出现
     * 两个互相矛盾的时间来源。关闭时间感知时退回实时时钟（保持旧行为）。
     */
    private suspend fun latestReminder(): String {
        val millis = turnTimeFactsInternal()?.nowMillis ?: System.currentTimeMillis()
        val now = java.time.LocalDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(millis),
            java.time.ZoneId.systemDefault(),
        )
        return createLatestReminder(
            now = now,
            cjk = Res.bool(R.bool.ui_is_cjk),
            region = stored.locationRegion,
            languageLabel = Res.get(R.string.prompt_language_name),
        )
    }

    /**
     * 这一轮要不要请服务端顺手起个标题。
     *
     * 三条护栏与 [maybeGenerateTitle] 完全一致：只在首轮、只在标题还是兜底值、
     * 每个会话只试一次。区别只是"谁来起名"（服务端 vs 自己再发一轮请求）。
     */
    private fun shouldRequestTitle(): Boolean = shouldRequestServerTitle(
        conversationId = currentConversationId,
        requestedFor = serverTitleRequestedFor,
        messages = messages.map { it.role.name to it.content },
        currentTitle = currentConversationTitle,
        fallbackDefault = Res.get(R.string.conversation_default_title),
    )


    // ── 会话标题 ──────────────────────────────────────────

    /**
     * 已经为哪个会话生成过标题。
     *
     * 在**发请求之前**就记下来：失败不再重试。标题不值得为它反复烧 token，
     * 兜底标题本来就是能看的。
     */
    private var titleGeneratedFor: String? = null
    private var titleJob: Job? = null

    /**
     * 用 flash 档模型给会话起标题。
     *
     * 三条护栏，任何一条不满足就安静退出：
     * 1. **只在首轮**（会话里只有一条用户消息）—— 聊开了再改名字会让人莫名其妙；
     * 2. **标题还没被人改过** —— 用户自己改的名字永远优先；
     * 3. 每个会话只尝试一次。
     */
    private fun maybeGenerateTitle(conversationId: String) {
        val plan = planTitleGeneration(
            conversationId = conversationId,
            generatedFor = titleGeneratedFor,
            streaming = isStreaming,
            officialDeepSeekEndpoint = isOfficialDeepSeekEndpoint(stored.baseUrl),
            apiStyle = apiStyle.name,
            messages = messages.map { it.role.name to it.content },
            currentTitle = currentConversationTitle,
            fallbackDefault = Res.get(R.string.conversation_default_title),
            roleUserLabel = Res.get(R.string.prompt_role_user),
            roleAssistantLabel = Res.get(R.string.prompt_role_assistant),
        )
        when (plan.action) {
            TitlePlanAction.SKIP -> return
            TitlePlanAction.MARK -> {
                // 用户已经改过名（或者这就是上一轮生成的结果）→ 记录尝试，别覆盖
                titleGeneratedFor = conversationId
                return
            }
            TitlePlanAction.GENERATE -> titleGeneratedFor = conversationId
        }
        val material = plan.material
        val fallback = plan.fallback
        val model = titleModel()

        titleJob = viewModelScope.launch {
            val collected = StringBuilder()
            runCatching {
                chatApi.streamChat(
                    apiStyle = if (apiStyle == ApiStyle.OPENAI_RESPONSES) apiStyle else ApiStyle.OPENAI,
                    baseUrl = stored.baseUrl.ifBlank { providerKind.defaultBaseUrl },
                    apiKey = stored.apiKey,
                    model = model,
                    messages = listOf(
                        OutMessageDto(role = "system", content = MessageContent.text(titleSystemPrompt())),
                        OutMessageDto(role = "user", content = MessageContent.text(material)),
                    ),
                    // 起标题不需要思考，也不该等它想
                    thinkingEnabled = false,
                    maxTokens = TITLE_MAX_TOKENS,
                    temperature = 0.3,
                    extraHeaders = providerKind.headersFor(openCodeSessionId),
                ).collect { event ->
                    if (event is StreamEvent.Content) collected.append(event.text)
                }
            }

            val title = cleanGeneratedTitle(collected.toString()) ?: return@launch

            // 请求期间用户可能自己改了名 —— 落库前再确认一次
            val storedTitle = repository.findConversation(conversationId)?.title
            if (storedTitle != null && storedTitle != fallback) return@launch

            repository.renameConversation(conversationId, title)
            // 不用在这里同步顶栏：observeTitle 那条流会送回来
        }
    }

    /**
     * 起标题用哪个模型：当前服务商里**带 flash 的那个**。
     *
     * 起标题是"短、快、便宜"的活。用主力大模型既慢又贵，
     * 而且大模型更容易把标题写成一段小作文。目录里没有 flash 档就退回当前模型。
     */
    private fun titleModel(): ModelInfo {
        val catalog = models.ifEmpty { ModelCatalog.knownModels(providerKind) }
        return catalog.firstOrNull { it.id.contains("flash", ignoreCase = true) }
            ?: settings.model
    }

    /** 只替换目标那一条，其余列表项保持引用不变 —— 避免整列表重组。 */
    private inline fun patch(id: String, transform: (UiMessage) -> UiMessage) {
        val index = messages.indexOfLast { it.id == id }
        if (index >= 0) chatMessages.replace(id, transform(messages[index]))
    }

    /**
     * 构造请求用的附件：**模型不支持图片时把图片摘掉**，只留文本附件。
     *
     * 服务端对非视觉模型直接 400（`messages.N.content.0: images are not supported
     * by this model`），而历史里带图的会话很常见（导入来的、换过模型的、
     * 以前用视觉模型聊过的）。让整条对话因为一张旧图发不出去，代价太大 ——
     * 所以按模型能力过滤，并给一句普通提醒（不是错误）。
     */
    private suspend fun outgoingAttachments(attachments: List<Attachment>, route: StoredSettings, model: ModelInfo): List<Attachment> {
        if (attachments.isEmpty()) return attachments
        val compatible = if (route.supportsFileReferences) attachments else attachments.mapNotNull { file ->
            when {
                file.fileId == null -> file
                !file.remoteImage && file.data.isNotBlank() -> file.copy(fileId = null, fileEndpoint = null, fileAccount = null)
                file.remoteImage && !model.supportsVision -> { skippedNoVision++; null }
                else -> { skippedUnsupportedFiles++; null }
            }
        }
        compatible.filter { it.fileId != null }.forEach { file ->
            val endpoint = route.filesApi.endpoint(route.baseUrl, route.filesApi.filesPath)
            val chatHost = java.net.URI(route.baseUrl).host
            val fileHost = java.net.URI(endpoint).host
            val account = com.simplechat.app.data.FileApiTextCache.fingerprint(route.filesApi.key(route.apiKey))
            if (file.fileEndpoint != endpoint || chatHost != fileHost || file.fileAccount != account)
                throw com.simplechat.app.data.AppTextException(R.string.service_file_endpoint_mismatch)
        }
        var filtered = compatible
        if (!model.supportsVision) {
            filtered = compatible.filterNot { it.isImage }
            skippedNoVision += compatible.count { it.isImage }
        }
        // 字节读回 + 图片按真实内容校正（格式不收的转码、坏图丢掉）。见 ApiImage
        val (prepared, unreadable) = repository.prepareRequestAttachments(filtered)
        skippedUnreadable += unreadable
        if (stored.showImageSkipNotice) {
            imageSkipNotice = when {
                skippedUnsupportedFiles > 0 -> Res.get(R.string.attachments_skipped_unsupported, skippedUnsupportedFiles)
                skippedUnreadable > 0 -> Res.get(R.string.images_skipped_unreadable, skippedUnreadable)
                skippedNoVision > 0 -> Res.get(R.string.images_skipped_no_vision, skippedNoVision)
                else -> null
            }
        }
        return prepared
    }

    private data class AttachmentMetadataTarget(
        val endpoint: String,
        val account: String,
        val fileId: String,
    )

    private fun attachmentMetadataKey(target: AttachmentMetadataTarget): String =
        "${target.endpoint}\u0000${target.account}\u0000${target.fileId}"

    /**
     * 旧附件只存了 `file_id`，没有本地大小。打开会话 / 发送前按端点与账号分组回查元数据，
     * 并发最多 2 个；成功结果永久写回附件 JSON，失败做 10 分钟负缓存。
     *
     * 失败、超时、端点或账号不匹配都只意味着“大小未知”，不能阻塞会话打开，也不能让发送失败。
     */
    private suspend fun backfillAttachmentSizes(
        source: List<UiMessage>,
        route: StoredSettings,
        timeoutMillis: Long,
        syncVisible: Boolean = true,
    ): List<UiMessage> {
        val endpoint = runCatching {
            route.filesApi.endpoint(route.baseUrl, route.filesApi.filesPath)
        }.getOrNull() ?: return source
        val key = runCatching { route.filesApi.key(route.apiKey) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: return source
        val account = com.simplechat.app.data.FileApiTextCache.fingerprint(key)
        val targets = source.asSequence()
            .flatMap { message -> message.attachments.asSequence() }
            .filter {
                it.fileId != null &&
                    !it.isImage &&
                    !it.remoteImage &&
                    it.originalBytes <= 0
            }
            .map { AttachmentMetadataTarget(endpoint, account, checkNotNull(it.fileId)) }
            .distinctBy(::attachmentMetadataKey)
            .toList()
        if (targets.isEmpty()) return source

        val now = SystemClock.elapsedRealtime()
        val pending = targets.filter { target ->
            val key = attachmentMetadataKey(target)
            attachmentSizeCache[key] == null &&
                (attachmentSizeNegativeUntil[key] ?: 0L) <= now
        }
        if (pending.isNotEmpty()) {
            withTimeoutOrNull(timeoutMillis) {
                coroutineScope {
                    pending.chunked(2).forEach { chunk ->
                        chunk.map { target ->
                            async {
                                val result = try {
                                    Result.success(
                                        serviceApi.retrieveFile(
                                            endpoint = target.endpoint,
                                            key = key,
                                            fileId = target.fileId,
                                            anthropic = route.resolvedApiStyle == ApiStyle.ANTHROPIC,
                                        )
                                    )
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    Result.failure(error)
                                }
                                target to result
                            }
                        }.awaitAll().forEach { (target, result) ->
                            val cacheKey = attachmentMetadataKey(target)
                            val bytes = result.getOrNull()
                            if (bytes != null) {
                                attachmentSizeCache[cacheKey] = bytes
                                attachmentSizeNegativeUntil.remove(cacheKey)
                            } else {
                                attachmentSizeNegativeUntil[cacheKey] =
                                    SystemClock.elapsedRealtime() + AttachmentSizeFailureTtlMs
                                if (result.isFailure) {
                                    Diagnostics.log(
                                        "FILES",
                                        "size lookup failed id=${diagnosticToken(target.fileId)} " +
                                            "error=${result.exceptionOrNull()?.javaClass?.simpleName}",
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        val sizes = targets.mapNotNull { target ->
            attachmentSizeCache[attachmentMetadataKey(target)]?.let { attachmentMetadataKey(target) to it }
        }.toMap()
        if (sizes.isEmpty()) return source

        var changed = 0
        val updated = source.map sourceMap@ { message ->
            var messageChanged = false
            val attachments = message.attachments.map attachmentMap@ { attachment ->
                val fileId = attachment.fileId ?: return@attachmentMap attachment
                val cacheKey = attachmentMetadataKey(AttachmentMetadataTarget(endpoint, account, fileId))
                val bytes = sizes[cacheKey] ?: return@attachmentMap attachment
                if (bytes == attachment.originalBytes) return@attachmentMap attachment
                messageChanged = true
                attachment.copy(originalBytes = bytes)
            }
            if (!messageChanged) return@sourceMap message
            changed++
            repository.updateMessageAttachments(message.id, attachments)
            if (syncVisible) patch(message.id) { it.copy(attachments = attachments) }
            message.copy(attachments = attachments)
        }
        if (changed > 0) Diagnostics.log("FILES", "size metadata backfilled messages=$changed files=${sizes.size}")
        return updated
    }

    private suspend fun prepareOutgoingUser(message: UiMessage, route: StoredSettings, model: ModelInfo): UiMessage {
        val (text, attachments) = repository.prepareLongTextForRequest(message.content, message.attachments, route)
        return message.copy(content = text, attachments = outgoingAttachments(attachments, route, model))
    }

    private fun preserveTurnWhenAttachmentsSkipped(original: UiMessage, outgoing: UiMessage): UiMessage =
        if (original.role == MessageRole.USER && original.content.isBlank() && original.attachments.isNotEmpty() &&
            outgoing.attachments.isEmpty()
        ) outgoing.copy(content = Res.get(R.string.prompt_attachments_skipped)) else outgoing

    /**
     * 检索历史会话里与本轮提问相关的内容，供 [buildRequestMessages] 前置到用户消息。
     *
     * 检索失败时仍可发送；停止生成时则保留取消信号。
     */
    private suspend fun crossChatMemoryFor(route: StoredSettings, activeConversationId: String, userContent: String): String {
        if (!route.crossChatMemory || route.crossChatMemoryLimit <= 0 ||
            (currentConversationId == activeConversationId && !conversationMemoryEnabled)) {
            Diagnostics.log("MEM", "skip(disabled) limit=${route.crossChatMemoryLimit}")
            return ""
        }
        return try {
            withContext(Dispatchers.Default) { retrieveCrossChatMemory(route, activeConversationId, userContent) }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            Diagnostics.log("MEM", "skip(retrieval-failed) error=${error.javaClass.simpleName}")
            ""
        }
    }

    private suspend fun retrieveCrossChatMemory(
        route: StoredSettings,
        activeConversationId: String,
        userContent: String,
    ): String {
        if (userContent.isEmpty()) {
            Diagnostics.log("MEM", "skip(empty-query)")
            return ""
        }
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val sessions = repository.memorySessions(
            activeConversationId, CrossChatMemory.MAX_SCAN_SESSIONS, CrossChatMemory.MAX_TITLE_CHARS,
        )
            .map { CrossChatMemory.SessionRef(it.id, it.title, it.updatedAt) }
        if (sessions.isEmpty()) {
            Diagnostics.log("MEM", "skip(no-conversations)")
            return ""
        }
        val result = CrossChatMemory.build(
            query = userContent,
            currentConversationId = activeConversationId,
            limit = route.crossChatMemoryLimit,
            sessions = sessions,
            loadMessages = { id ->
                repository.memoryMessages(id, CrossChatMemory.MAX_DEPTH, CrossChatMemory.MAX_MESSAGES,
                    CrossChatMemory.MAX_BODY_CHARS).map { CrossChatMemory.Message(it.role, it.content) }
            },
        )
        val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
        Diagnostics.log(
            "MEM",
            buildString {
                append(if (result.injected) "inject" else "skip(${result.reason})")
                append(" reason=${result.reason}")
                append(" tokens=${result.queryTokens}")
                append(" candidates=${result.candidates}")
                append(" picked=${result.picked}")
                append(" fallback=${result.fallback}")
                append(" chars=${result.text.length}")
                append(" ms=$elapsed")
                append(" sessions=${sessions.size}")
                append(" limit=${route.crossChatMemoryLimit}")
            },
        )
        return result.text
    }

    private suspend fun buildRequestMessages(
        research: String, route: StoredSettings, options: ConversationSettings,
        omitAttachmentsAndTools: Boolean, memoryText: String,
        visualFollowUp: Attachment? = null,
    ): List<OutMessageDto> {
        skippedNoVision = 0; skippedUnreadable = 0; skippedUnsupportedFiles = 0
        val request = mutableListOf<OutMessageDto>()
        /*
         * 跨对话记忆只拼在**最后一条 user 消息**的发送内容前：落库消息保持原样，
         * 历史也不动（改了历史会让每轮前缀都变，缓存与可复现性一起丢）。
         */
        if (research.isNotBlank()) request += OutMessageDto("system", MessageContent.text(research))
        modelSwitchedFrom(messages, options.model.id)?.let { previousModel ->
            request += OutMessageDto("system", MessageContent.text(
                Res.get(R.string.model_switch_context, previousModel, options.model.id),
            ))
        }

        val system = options.composedSystemPrompt(presets)
        if (system.isNotBlank()) {
            request += OutMessageDto(role = "system", content = MessageContent.text(system))
        }

        /*
         * 压缩摘要以 system 身份插在最前，并跳过被它覆盖的那些 slot。
         * 这是「只改变发给 API 的内容」的落点 —— 本地消息一条没动。
         */
        val active = validCompaction(messages, compaction)
        if (active != null && active.summary.isNotBlank()) {
            request += OutMessageDto(
                role = "system",
                content = MessageContent.text(
                    Res.get(R.string.prompt_recap_intro) + active.summary,
                ),
            )
        }

        // 顺序规则见 `orderedOutgoingMessages`（纯函数，有单测钉死）
        val outgoingMessages = backfillAttachmentSizes(
            orderedOutgoingMessages(messages, active),
            route,
            timeoutMillis = 4_000,
        )
        val lastUser = outgoingMessages.lastOrNull { it.role == MessageRole.USER }
        val lastUserId = lastUser?.id
        outgoingMessages.forEach { message ->
            /*
             * 空消息不发：历史里出错/被中断的 assistant、既没正文也没附件的 user
             * 是可能存在的，而部分兼容网关对空 `content` 直接 400 ——
             * 一条空消息不值得让整段历史发不出去（见 `isSendableOutgoing`）。
             */
            val outgoing = if (message.role == MessageRole.USER) {
                if (omitAttachmentsAndTools) message.copy(attachments = emptyList())
                else prepareOutgoingUser(message.withVisualFollowUp(lastUserId, visualFollowUp), route, options.model)
            } else message
            val sendable = preserveTurnWhenAttachmentsSkipped(message, outgoing)
            if (!isSendableOutgoing(sendable)) return@forEach
            val body = if (
                memoryText.isNotBlank() && message.role == MessageRole.USER && message.id == lastUserId
            ) {
                "$memoryText\n\n${sendable.content}"
            } else {
                sendable.content
            }
            request += OutMessageDto(
                role = if (message.role == MessageRole.USER) "user" else "assistant",
                /*
                 * 只有 user 消息可能带图；组装规则见 `userContent`
                 * （无附件 → 纯字符串；只有文本附件 → 纯字符串；有图 → content 数组）。
                 *
                 * 生图结果不直接放在 assistant 消息里；需要看图时只附到本轮 user 消息。
                 */
                content = if (message.role != MessageRole.USER || sendable.attachments.isEmpty()) {
                    MessageContent.text(body)
                } else {
                    userContent(body, sendable.attachments)
                },
            )
        }

        if (request.none { it.role == "user" }) throw com.simplechat.app.data.AppTextException(R.string.error_no_sendable_messages)
        return request
    }

    /**
     * 供顶栏标题使用。
     *
     * 优先用库里的标题（用户可能重命名过）；尚未落库的新对话才从首条用户消息推导。
     */
    fun conversationTitle(): String {
        currentConversationTitle?.let { return it }
        val first = messages.firstOrNull { it.role == MessageRole.USER }?.content
        return derivedTitle(first.orEmpty(), Res.get(R.string.conversation_default_title))
    }

    companion object {
        internal const val ActiveConversationStateKey = "activeConversationId"
        /**
         * 事件泵从 `ConversationRuntime.pollEvents` 拉取增量并追加展示缓冲的间隔。
         *
         * 16ms ≈ 一帧，对齐官方 Chat Demo 的 `requestAnimationFrame` 节拍：每个 SSE 事件
         * 到来时只做一次轻量的 `pushStream`（typed 增量），展示缓冲在帧节拍上合并更新；
         * 不再有每 16ms 把累计全文回传给 Rust 的整条消息 patch。
         */
        private const val EVENT_POLL_INTERVAL_MS = 16L

        private const val CHECKPOINT_INTERVAL_MS = 1_500L

        /**
         * 会话级设置的落库防抖。
         *
         * 补充提示词是**逐字输入**的，改一次写一次库没必要；
         * 停手 400ms 再写，既跟得上手感也不会把主线程拖住。
         */
        private const val SETTINGS_PERSIST_DEBOUNCE_MS = 400L

        /**
         * 上下文统计的更新防抖。
         *
         * 统计要扫全部正文估 token；流式期间消息每 16ms 变一次，逐次重算会把主线程
         * 吃穿。输入栏上那行数字晚 250ms 更新，用户完全感知不到。
         */
        private const val ContextStatsDebounceMs = 250L
        private const val AttachmentSizeFailureTtlMs = 10 * 60 * 1000L
        private const val MaxCompactionAttachmentDigestChars = 12_000

        /**
         * 压缩用的系统提示词见 `prompt_compact_system`（`strings.xml`，随界面语言）。
         *
         * 反复强调"设定 / 情节 / 文风"三件事，是因为长篇创作里丢失它们的代价
         * 远大于丢失具体措辞 —— 措辞模型能再生成，人名地名和人物关系不能。
         */

        fun factory(
            chatApi: ChatApi,
            settingsStore: SettingsStore,
            repository: ChatRepository,
            openCodeSessionId: String,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val state = createSavedStateHandle()
                ChatViewModel(chatApi, settingsStore, repository, openCodeSessionId, state).also { viewModel ->
                    state.get<String>(ActiveConversationStateKey)?.let { viewModel.openConversation(it) }
                }
            }
        }
    }
}

private fun String.toConversationModeSafe(): ConversationMode =
    runCatching { ConversationMode.valueOf(this) }.getOrDefault(ConversationMode.CREATIVE)

/**
 * 思考耗时 → 展示用秒数。
 *
 * 四舍五入，再兜底到 1：直接截断会把 0.9 秒的思考显示成「0 秒」，
 * 看着像计时坏了。
 *
 * `internal` 是为了能单测 —— 取整边界是最容易写错、又最不容易被发现的地方。
 */
internal fun thinkingSeconds(ms: Long): Long = ((ms + 500) / 1000).coerceAtLeast(1)

/**
 * 首 token 之前搜索开关被打开 —— 这次请求作废、按新开关重发一次。
 *
 * 用异常而不是布尔返回值：抛出点在最深的流收集里，只有抛出去才能同时结束这次 HTTP 流。
 */
private class SearchSwitchFlipped : Exception("search switch changed before the answer started")

@Serializable
private data class StoredCatalogInputDto(
    val providerKind: String = "DEEPSEEK",
    val modelIds: List<String> = emptyList(),
    val modelContextWindows: Map<String, Int> = emptyMap(),
    val modelMetadata: Map<String, RemoteModelMetadata> = emptyMap(),
    val modelOverrides: Map<String, ModelCapabilityOverride> = emptyMap(),
)

@Serializable
private data class ChatStoredSettingsSnapshotDto(
    val settings: StoredSettings = StoredSettings(),
    val hasKey: Boolean = false,
    val providerKind: String = "DEEPSEEK",
    val apiStyle: String = "ANTHROPIC",
    val endpointChanged: Boolean = false,
    val catalogChanged: Boolean = false,
    val catalogInput: StoredCatalogInputDto = StoredCatalogInputDto(),
)

/** Wire dialect shared with `chat_runtime::chat_stored_settings_state`. */
private val StoredSettingsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}
