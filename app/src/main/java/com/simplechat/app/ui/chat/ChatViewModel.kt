package com.simplechat.app.ui.chat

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
import com.simplechat.core.ConversationRuntime
import com.simplechat.core.SettingsCore
import com.simplechat.app.data.BackgroundGeneration
import com.simplechat.app.data.ImageRequest
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.ChatRepository
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.data.AgentSessionSnapshot
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.db.CompactionEntity
import com.simplechat.app.db.DraftEntity
import com.simplechat.app.db.MessageDeletionScope
import com.simplechat.app.net.ChatApi
import com.simplechat.app.net.ImageGenerationApi
import com.simplechat.app.net.DeepSeekAsr
import com.simplechat.app.net.DeepSeekTts
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ModelCatalog
import com.simplechat.app.net.ModelInfo
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.net.ServiceApi
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * 对话状态与流式调度。
 *
 * 拆分说明：状态字段、生命周期与公开入口保留在本类；各职责实现（压缩 / 请求装配 / 流式回合 /
 * 消息操作 / 会话切换等）位于同目录 `ChatViewModelParts*.kt`，以 `internal` 扩展函数形式委托。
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
 * - **思考回放**：Anthropic/Responses 通道按各自协议在轮内回放；OpenAI 兼容通道跨轮
 *   历史 `reasoning_content` 尚未回放（G4，见 `docs/TOOLS-CONTEXT.md`）。
 */
class ChatViewModel(
    internal val chatApi: ChatApi,
    internal val settingsStore: SettingsStore,
    internal val repository: ChatRepository,
    internal val openCodeSessionId: String,
    private val savedState: SavedStateHandle? = null,
) : ViewModel() {
    /** Kotlin-owned notice state (formerly chat_ui::chat_notices); see ChatNoticesController. */
    private val chatNotices = ChatNoticesController()
    /** Kotlin-owned loading-word indicator state (formerly chat_ui::chat_loading_state). */
    internal val chatLoading = ChatLoadingStateController()
    /** Rust-owned boolean flags (chat_ui::chat_flags_state). */
    private val chatFlags = ChatFlagsStateController()
    /** Rust-owned active frozen agent-session snapshot (+ former agentSessionInvalid flag). */
    internal val chatAgentSession = ChatAgentSessionStateController()
    /** Rust-owned transient usage/optimistic-search state (chat_ui::chat_transient_state). */
    private val chatTransient = ChatTransientStateController()
    /** Rust-owned active compaction snapshot (chat_ui::chat_compaction_state). */
    private val chatCompaction = ChatCompactionStateController()
    /** Rust-owned preset prompt list snapshot (chat_ui::chat_presets_state). */
    private val chatPresets = ChatPresetsStateController()
    /** Rust-owned available model catalog snapshot (chat_ui::chat_models_state). */
    private val chatModels = ChatModelsStateController(initial = ModelCatalog.knownModels(ProviderKind.DEEPSEEK))
    /** Rust-owned conversation settings snapshot (chat_ui::chat_conversation_settings_state). */
    private val chatConversationSettings = ChatConversationSettingsStateController(
        initial = ConversationSettings(model = ModelCatalog.find(ProviderKind.DEEPSEEK, ProviderKind.DEEPSEEK.defaultModel)),
    )
    /** Rust-owned StoredSettings root (chat-runtime::chat_stored_settings_state via UniFFI). */
    internal val chatStored = SettingsCore(null)
    /** Compose observation mirror of the Rust-owned settings root, not a second owner. */
    internal var chatStoredSnapshot by mutableStateOf(ChatStoredSettingsSnapshotDto())
    /**
     * Compose display buffer for the active path. During a streaming turn it is
     * fed by [ConversationRuntime] events (delta append + commit replace); path
     * edits outside a turn rebuild it from Room exactly like before.
     */
    internal val chatMessages = ConversationMirror()
    /** Applies runtime events (MessageDelta / MessageCommitted / Resync) to [chatMessages]. */
    internal val displayProjector = ConversationDisplayProjector(chatMessages)
    /** Canonical conversation / message / turn state for the active streaming turn. */
    internal val conversationRuntime = ConversationRuntime()
    /** Turn id of the runtime turn currently being streamed (for non-blocking Stop). */
    internal var activeRuntimeTurnId: String? = null
    /** Read-only Compose view of the Rust-owned settings root. */
    internal val stored: StoredSettings get() = chatStoredSnapshot.settings
    internal fun observeConversationWallpaper(id: String) = repository.observeConversationWallpaper(id)
    internal suspend fun saveConversationWallpaper(id: String, wallpaper: com.simplechat.app.data.ConversationWallpaper?) = repository.saveConversationWallpaper(id, wallpaper)
    /** 当前已收藏消息 id；操作栏据此切换书签图标。 */
    private val chatFavorites = ChatFavoritesStateController(viewModelScope, repository)
    val favoriteMessageIds: StateFlow<Set<String>> get() = chatFavorites.messageIds
    /** messageId → favoriteId，供长按选夹时查当前归属。 */
    val favoriteIdByMessage: StateFlow<Map<String, String>> get() = chatFavorites.idByMessage
    val favoriteFolders: StateFlow<List<com.simplechat.app.db.FavoriteFolderEntity>> = chatFavorites.folders
    val favoriteMemberships: StateFlow<List<com.simplechat.app.db.FavoriteMembershipEntity>> = chatFavorites.memberships
    fun toggleFavorite(messageId: String, folderIds: List<String> = emptyList()) = toggleFavoriteImpl(messageId, folderIds)
    /** 收藏跳转前的可达性检查（原消息/会话还在才跳，否则让 UI 提示"已删除"）。 */
    fun canJumpToFavorite(conversationId: String, messageId: String?, onResult: (Boolean) -> Unit) = canJumpToFavoriteImpl(conversationId, messageId, onResult)
    fun setFavoriteFolders(messageId: String, folderIds: List<String>) = setFavoriteFoldersImpl(messageId, folderIds)

    /**
     * 在「选择收藏夹」面板里新建收藏夹（与收藏页同一个面板、同一个按钮，docs/47 §47.20）。
     *
     * 面板自己通过 `observeFavoriteFolders` 刷新，不需要回调里手动重拉列表。
     */
    fun createFavoriteFolder(name: String, onResult: (Boolean) -> Unit = {}) = createFavoriteFolderImpl(name, onResult)
    /** Read-only Compose observation mirror of the Rust-owned message list. */
    val messages: List<UiMessage> get() = chatMessages.messages
    internal val imageDrafts = mutableMapOf<String, String>()
    internal val loadingWordsUseThemeColor: Boolean
        get() = stored.loadingWordsUseThemeColor

    internal fun loadingLabelFor(messageId: String): String? =
        chatLoading.loadingPhrase.takeIf { chatLoading.loadingMessageId == messageId }
    /** 当前会话 id；为空表示尚未落库的新对话。 */
    internal var activeConversationId: String? by mutableStateOf(null)
    var currentConversationId: String?
        get() = activeConversationId
        internal set(value) {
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
        internal set

    /**
     * 「新对话」的**待用标题** —— 用户在发出第一条消息之前就起好的名。
     *
     * 那一刻会话行还不存在，库里没有地方写；这个名字与草稿同一个处境（§35），
     * 一起记在 `drafts` 表的 [DraftEntity.NewConversation] 行里，进程被杀也不丢。
     * [ensureConversation] 建会话时一并用上。
     */
    internal var pendingTitle: String? = null
    internal var pendingMemoryEnabled: Boolean
        get() = chatFlags.pendingMemoryEnabled
        set(value) { chatFlags.setPendingMemoryEnabled(value) }
    internal var openedMemoryEnabled: Boolean
        get() = chatFlags.openedMemoryEnabled
        set(value) { chatFlags.setOpenedMemoryEnabled(value) }
    /**
     * Null means a legacy conversation; new conversations freeze this contract at creation.
     * An unreadable contract is represented by an empty-tool [AgentSessionSnapshot.failClosed]
     * instance, so every remaining gate stays shut instead of falling back to "unfrozen".
     *
     * Only `image_generation` / `cross_chat_memory` are still gated by this snapshot;
     * `web_search` is a live control and is computed from the current model / protocol /
     * profile / switch (see [effectiveWebSearch]).
     */
    internal val agentSession: AgentSessionSnapshot? get() = chatAgentSession.snapshot
    /** 会话是否带有冻结契约；仅图片/跨对话记忆仍受它约束，联网搜索已改为 live。 */
    val toolsFrozen: Boolean get() = agentSession != null

    /**
     * True when the current conversation has a non-blank persisted contract that could not
     * be parsed (or uses an unsupported schema). Tools are already fail-closed in that case;
     * exposed so UI/diagnostics can tell it apart from a legacy conversation.
     *
     * 界面通过 [agentContractRepair] 显示状态与“重建工具契约”出口；legacy 会话这里是 false。
     */
    val agentSessionInvalid: Boolean get() = chatAgentSession.invalid

    /**
     * 对话设置面板“记忆对话”一行的唯一 UI 真相（G8）：`checked` 恒等于真实准入
     * （契约允许 ∧ 全局开 ∧ 会话开）；开关只在拨动真能改变准入时可操作；阻塞时带一行
     * 简短原因。求解见 [conversationMemoryUiState]，请求侧用同一组纯函数判定，不另抄条件。
     */
    internal val conversationMemoryUi: ConversationMemoryUiState
        get() = conversationMemoryUiState(
            globalEnabled = stored.crossChatMemory,
            conversationEnabled = conversationMemoryEnabled,
            contract = memoryContractOf(agentSession, agentSessionInvalid),
            switching = switching,
        )

    /** 损坏契约的修复入口状态（G12）；legacy 与合法快照都不显示。 */
    internal val agentContractRepair: ToolContractRepairUiState
        get() = toolContractRepairUiState(
            invalid = agentSessionInvalid,
            switching = switching,
            rebuilding = rebuildingAgentSession,
        )

    /** “重建工具契约”写库期间为 true：按钮置灰，防止重复触发。 */
    internal var rebuildingAgentSession: Boolean by mutableStateOf(false)

    val conversationMemoryEnabled: Boolean
        get() = if (currentConversationId == null) pendingMemoryEnabled else openedMemoryEnabled

    init { initConversationDefaultsImpl() }

    /**
     * 活跃路径的**修订号**：每当路径被整段重建（换版本 / 编辑 / 删除 / 分叉）就 +1。
     *
     * 界面用它来分辨"这次列表变化是**新内容**还是**换了条分支**" ——
     * 前者要跟到底部，后者要停在原处。用 `messages.size` 分辨不出来
     * （换版本时条数常常一样）。
     */
    var pathRevision: Int by mutableStateOf(0)
        internal set

    /**
     * 是否正在切换会话（已切走、新会话的内容还在读）。
     *
     * 界面用它决定何时做交叉溶解与"落到最新一条" —— 这两件事都必须
     * 等新内容就位再做，否则溶的是旧内容、滚的是旧列表。
     */
    var switching: Boolean by mutableStateOf(false)
        internal set

    // ── 上下文压缩（设计文档 §9.1.1③）────────────────────
    //
    // 核心约定：**只改变发给 API 的内容，绝不删除本地消息。**
    // 被压缩掉的原文在界面上照常显示、照常可编辑、照常导出。
    /** 当前会话生效的压缩摘要。null 表示未压缩。 */
    var compaction: CompactionEntity?
        get() = chatCompaction.compaction
        internal set(value) { chatCompaction.setCompaction(value) }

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
        internal set
    var compactionStatus: String? by mutableStateOf(null)
        internal set
    internal var compactJob: Job? = null
    internal var compactGeneration = 0L
    /** 自动压缩每次越过阈值只尝试一次；用户主动取消或清空后也保持解除状态。 */
    internal var autoCompactArmed = true
    internal val serviceApi = ServiceApi()
    internal val attachmentSizeCache = ConcurrentHashMap<String, Long>()
    internal val attachmentSizeNegativeUntil = ConcurrentHashMap<String, Long>()
    var presets: List<Preset>
        get() = chatPresets.presets
        internal set(value) { chatPresets.setPresets(value) }
    var settings: ConversationSettings
        get() = chatConversationSettings.settings
        internal set(value) { chatConversationSettings.setSettings(value) }
    var isStreaming: Boolean by mutableStateOf(false)
        internal set
    var imageSkipNotice: String?
        get() = chatNotices.imageSkipNotice
        internal set(value) { chatNotices.setImageSkipNotice(value) }
    internal var skippedNoVision = 0
    internal var skippedUnreadable = 0
    internal var skippedUnsupportedFiles = 0
    var retrySkipNotice: String?
        get() = chatNotices.retrySkipNotice
        internal set(value) { chatNotices.setRetrySkipNotice(value) }
    fun dismissRetrySkipNotice() = dismissRetrySkipNoticeImpl()
    fun muteRetrySkipNotice() = muteRetrySkipNoticeImpl()
    fun dismissImageSkipNotice() = dismissImageSkipNoticeImpl()
    fun neverRemindImageSkip() = neverRemindImageSkipImpl()
    var banner: String?
        get() = chatNotices.banner
        internal set(value) { chatNotices.setBanner(value) }
    var models: List<ModelInfo>
        get() = chatModels.models
        internal set(value) { chatModels.setModels(value) }

    /**
     * 用户选择的朗读音色（空 = 系统默认）。
     *
     * 值归 Rust 持有的 `StoredSettings` 根快照；这里只是只读投影，
     * 设置里换音色 → 流回来 → 朗读立即生效。
     */
    val ttsVoiceName: String get() = stored.ttsVoiceName
    val readAloudEnabled: Boolean get() = stored.readAloudEnabled
    val autoReadAloud: Boolean get() = stored.autoReadAloud
    internal val replyCompletions = MutableSharedFlow<CompletedReply>(extraBufferCapacity = 1)
    val completedReplies = replyCompletions.asSharedFlow()
    fun toggleAutoReadAloud() = toggleAutoReadAloudImpl()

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
     * `AUTO` 时 DeepSeek 官方走扩展通道（能拿到搜索 / 引用；内联标题已停用），
     * 其余端点走 OpenAI 兼容。标题请求也跟随这里的实际协议（docs/TITLE-GENERATION.md）。
     */
    val defaultThinkingActive: Boolean
        get() {
            val model = settings.model
            if (!model.supportsThinking) return false
            if (apiStyle == ApiStyle.ANTHROPIC) return com.simplechat.app.net.claudeAdaptiveModel(model.id)?.canDisableThinking == false
            return model.reasoningWire == com.simplechat.app.net.ReasoningWire.EFFORT && model.effortLevels?.none { it in com.simplechat.app.net.ReasoningWire.offLevels } == true
        }
    val supportsContinuation: Boolean
        get() = apiStyle == ApiStyle.ANTHROPIC && com.simplechat.app.net.claudeAdaptiveModel(settings.model.id) == null
    val apiStyle: ApiStyle get() = when (chatStoredSnapshot.apiStyle) {
        "OPENAI" -> ApiStyle.OPENAI
        "OPENAI_RESPONSES" -> ApiStyle.OPENAI_RESPONSES
        else -> ApiStyle.ANTHROPIC
    }

    /**
     * 自动搜索对本会话是否实际生效。
     *
     * Live 口径：只看当前模型 / 协议是否落在自动搜索路由（官方 OpenAI + 自动搜索模型），
     * 不再读会话快照；切到自动搜索模型下一条即生效，切走下一条即失效。
     */
    val automaticWebSearch: Boolean get() = webSearchStateImpl().automatic
    val supportsWebSearch: Boolean get() = webSearchStateImpl().supports
    val attachmentSettings: StoredSettings get() = stored.copy(modelId = settings.model.id)
    /**
     * G11: shared admission for explicit image mode / retry. Requires BOTH the
     * frozen contract to allow `image_generation` and a configured image route —
     * the same Rust `imageAdmission` rule that gates the native direct path.
     */
    internal val explicitImageAdmission: ImageAdmission
        get() = imageAdmissionPlan(
            settings = settings,
            route = stored,
            apiStyle = apiStyle,
            imageGenerationAllowed = agentSession?.allows(AgentSessionSnapshot.TOOL_IMAGE_GENERATION) ?: true,
        )
    internal var pendingSearchSwitch: PendingSearchSwitch?
        get() = chatTransient.pendingSearchSwitchProfileId?.let { profileId ->
            PendingSearchSwitch(profileId = profileId, enabled = chatTransient.pendingSearchSwitchEnabled, writeId = chatTransient.pendingSearchSwitchWriteId ?: "")
        }
        set(value) {
            if (value == null) chatTransient.clearPendingSearchSwitch()
            else chatTransient.setPendingSearchSwitch(value.profileId, value.enabled, value.writeId)
        }
    internal var searchSwitchWrite: Job? = null
    val webSearch: Boolean get() = pendingSearchSwitch
        ?.takeIf { it.profileId == stored.activeApiProfileId }?.enabled ?: stored.webSearch

    /**
     * 界面上应显示的联网搜索状态（含自动搜索），与请求此刻会不会联网同源。
     *
     * 完全按当前模型 / 协议 / profile / 开关实时计算（自动搜索恒开；手动开关要求
     * profile 属于发起请求的那一个）。会话冻结快照不参与。UI 的输入栏激活态与思考面板
     * 开关状态都应读本属性（而不是 [webSearch] / 路由自动搜索）。
     */
    val effectiveWebSearch: Boolean
        get() = webSearchStateImpl().effective
    /**
     * 联网开关当前是否可拨动：当前通道/模型支持路由、且不是自动搜索（自动搜索不可关）。
     * 会话冻结快照不再禁用联网；其余工具（图片/记忆）仍按快照冻结。
     * 与 [toggleWebSearch] 的守卫保持同一套判断；UI 的点击/开关 enabled 应读本属性。
     */
    val canToggleWebSearch: Boolean
        get() = webSearchStateImpl().canToggle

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
    internal val thinkingOverridesController = ThinkingOverridesController()
    val thinkingOverrides: Map<String, Boolean> get() = thinkingOverridesController.overrides
    /** 用户手动展开 / 折叠某条消息的思考面板。 */
    fun setThinkingExpanded(messageId: String, expanded: Boolean) = setThinkingExpandedImpl(messageId, expanded)
    /** 丢弃某条消息的手动状态（重试同 id 重来时调用）。 */
    fun clearThinkingOverride(messageId: String) = clearThinkingOverrideImpl(messageId)
    /** 时间感知开关：每轮在请求尾部注入当前时间上下文（docs/43）。 */
    val timeAwareness: Boolean get() = stored.timeAwareness

    /**
     * 本轮的时间事实（docs/43 §53.6.1）。
     *
     * 同一轮内的多次模型请求（Agent loop / 重试）复用同一份，避免尾注在轮次之间变化破坏缓存；
     * 新一轮开始时在 [startStream] 清空。不落库。
     */
    internal var turnTimeFacts: com.simplechat.app.data.TimeFacts? = null
    /** 长按输入框开始语音输入（设置页可关）。 */
    val holdToTalk: Boolean get() = stored.holdToTalk

    /** 切换智能搜索（输入栏那个开关）。立即落库，下次启动保持。 */
    fun toggleWebSearch() = toggleWebSearchImpl()
    var refreshingModels: Boolean by mutableStateOf(false)
        internal set
    var modelHint: String?
        get() = chatNotices.modelHint
        internal set(value) { chatNotices.setModelHint(value) }
    internal var streamJob: Job? = null
    internal var streamGeneration = 0L
    internal val imageGenerationApi = ImageGenerationApi()
    /** 会话切换任务；`send()` 会等它完成，避免把消息插进半成品列表。 */
    internal var switchJob: Job? = null
    internal val sendMutex = Mutex()
    /** 会话级设置（补充提示词 / 预设勾选）的防抖落库任务。 */
    internal var settingsPersistJob: Job? = null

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
    internal var titleObserverJob: Job? = null
    /** 会话切换的世代号，用于丢弃过期的加载结果。 */
    internal var switchGeneration = 0
    internal var stoppedByUser = false
    /**
     * 上下文占用的生成侧状态（记忆注入、临时工具历史）。
     *
     * 状态机与 generation 校验都在 [ContextUsageTracker] 里；这里只保留一个普通属性，
     * 不直接读写它的内部字段也不在 `finally` 里手工清零。必须在 init 之前初始化：
     * 下面的统计协程会在当前线程同步读取 [ContextUsageTracker.state]。
     * （main d6234ea/2661b07/2cf9a85 同步）
     */
    internal val contextUsageTracker = ContextUsageTracker()
    internal val providerKind: ProviderKind get() = when (chatStoredSnapshot.providerKind) {
        "OPENCODE_GO" -> ProviderKind.OPENCODE_GO
        "CUSTOM" -> ProviderKind.CUSTOM
        else -> ProviderKind.DEEPSEEK
    }

    init {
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
        initSettingsAndStatsImpl()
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
    fun renameCurrentConversation(title: String) = renameCurrentConversationImpl(title)
    /**
     * 切换会话级“记忆对话”开关。与界面开关同一套准入：只有 [memoryContractOf] 允许、
     * 全局记忆已开且不在切换会话时（即 [ConversationMemoryUiState.toggleEnabled]）才接受；
     * 否则静默忽略，不写入一个不会生效的偏好。
     */
    fun setConversationMemoryEnabled(enabled: Boolean) {
        if (conversationMemoryUi.toggleEnabled) setConversationMemoryEnabledImpl(enabled)
    }
    /** 用当前模型/设置重建损坏的工具契约并持久化（G12）；语义见 [rebuildAgentSessionImpl]。 */
    fun rebuildAgentSession() = rebuildAgentSessionImpl()

    /**
     * 会话内搜索定位状态（当前目标 / 请求令牌 / ready / 推理命中 + 单调计数）
     * 归纯 Kotlin `ChatSearchMachine` 所有（原 Rust `chat_ui::chat_search`，第 13 个
     * 有状态 UI 注册表）。Compose 只读 [searchTarget]（由快照映射的 SearchTarget）；
     * 高亮绘制、滚动定位与 `repository.revealSearchMessage` 等副作用仍在 Kotlin。
     */
    internal val searchController = ChatSearchController()
    val searchTarget: SearchTarget? get() = searchController.target
    fun markSearchReady(request: Long) = markSearchReadyImpl(request)
    fun dismissSearch() = dismissSearchImpl()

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
    fun openConversation(id: String, targetMessageId: String? = null, query: String = "", reasoningMatch: Boolean = false) = openConversationImpl(id, targetMessageId, query, reasoningMatch)
    fun newConversation() = newConversationImpl()
    fun updateSettings(next: ConversationSettings) = updateSettingsImpl(next)
    fun dismissBanner() = dismissBannerImpl()
    fun refreshModels() = refreshModelsImpl()
    fun send(prompt: String, attachments: List<Attachment> = emptyList(), onPersisted: () -> Unit = {}) = sendImpl(prompt, attachments, onPersisted)

    /**
     * 压缩上下文：把较早的对话交给模型总结成「前情提要」。
     *
     * 三件事刻意分开：
     * - **不删本地消息** —— 压缩只影响 `buildRequestMessages()` 里挑哪些发出去
     * - **通常保留最近 6 条完整消息** —— 最近的对白是文风与语气的锚，
     *   被摘要成"他们继续交谈"会立刻丢失质感
     * - **摘要可读可改** —— AI 记错人名地名时用户能直接修正（见 [updateCompactionSummary]）
     */
    fun compactContext() = compactContextImpl()
    fun compactContext(detail: CompactionDetailLevel) = compactContextImpl(detail)
    /** 放弃压缩，恢复发送全部消息。**本地消息一条都没少。** */
    fun clearCompaction() = clearCompactionImpl()
    /** 手工修正摘要（AI 记错人名地名时用）。 */
    fun updateCompactionSummary(text: String) = updateCompactionSummaryImpl(text)
    fun cancelCompaction() = cancelCompactionImpl()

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
    private val chatContextStats = ChatContextStatsStateController(initial = emptyContextStatsImpl())
    var contextStats: ContextStats
        get() = chatContextStats.stats
        internal set(value) { chatContextStats.set(value) }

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
            RequestUsage(promptTokens = prompt, completionTokens = completion, cacheHitTokens = chatTransient.usageCacheHitTokens)
        }
        internal set(value) {
            if (value == null) chatTransient.clearUsage()
            else chatTransient.setUsage(value.promptTokens, value.completionTokens, value.cacheHitTokens)
        }

    /**
     * 重试一条**失败**的回复。
     *
     * 与 [regenerate] 的区别：重试是**原地**重来，不新增版本 ——
     * 重试的是同一次请求，用户看到的还应该是那一格。
     *
     * 用**当前**选的模型（顺带写回 `model`）：用户很可能就是换了模型
     * 才来点重试的。所以这里不做"沿用当初那个模型"的假设。
     */
    fun retryMessage(target: UiMessage, omitAttachmentsAndTools: Boolean = false) = retryMessageImpl(target, omitAttachmentsAndTools)

    /**
     * 重新生成**指定**的 AI 回复。
     *
     * 关键：新回复加在**同一个 slot** 上成为新版本，旧版本保留可回退，
     * 且其下游消息完全不受影响（设计文档 §4.1）。
     * 早先的实现按 `loadActiveMessages().size` 算了个新 slot，
     * 于是旧回复没被替换、新回复排到了队尾 —— 表现就是"一个接一个"。
     */
    fun regenerate(target: UiMessage) = regenerateImpl(target)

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
    fun continueMessage(target: UiMessage) = continueMessageImpl(target)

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
    ) = editMessageImpl(target, newText, resend, attachments, editedReasoning, onPersisted)
    /** 导出当前会话为 JSON；尚未落库的新对话返回 null。 */
    suspend fun exportCurrentConversation(): String? = exportCurrentConversationImpl()
    /** 导出当前会话为 **Markdown 文稿**；尚未落库的新对话返回 null。 */
    suspend fun exportCurrentConversationMarkdown(): String? = exportCurrentConversationMarkdownImpl()
    suspend fun exportConversationFile(file: java.io.File, conversationId: String, markdown: Boolean) = exportConversationFileImpl(file, conversationId, markdown)
    /**
     * 读回草稿。[key] 是 `ChatScreen` 的 composer key —— 就是会话 id，
     * 还没建会话时是空串（`DraftEntity.NewConversation`）。
     */
    suspend fun loadDraft(key: String): String? = loadDraftImpl(key)

    /**
     * 落草稿。空文本即删行。
     *
     * 顺手**预取跨对话记忆**：这条路径本来就是"停手 400ms 才写一次"，
     * 拿它当防抖边界，把检索藏进打字时间 —— 发送时就不用再等。
     */
    suspend fun saveDraft(key: String, text: String) = saveDraftImpl(key, text)
    internal var memoryPrefetchJob: Job? = null
    internal var memoryPrefetch: MemoryPrefetch? = null
    suspend fun clearDraft(key: String) = clearDraftImpl(key)
    /** Delete one message using the chosen tree scope; default keeps downstream branches. */
    fun deleteMessage(
        target: UiMessage,
        scope: MessageDeletionScope = MessageDeletionScope.CURRENT_KEEP_BRANCHES,
        onReplacement: (String?) -> Unit = {},
    ) = deleteMessageImpl(target, scope, onReplacement)
    fun refreshRestoredMessages(conversationId: String) = refreshRestoredMessagesImpl(conversationId)
    fun deleteSelectedVersions(messageIds: List<String>, onReplacement: (String?) -> Unit = {}) = deleteSelectedVersionsImpl(messageIds, onReplacement)

    /**
     * 「从这里新建对话」（§21）。
     *
     * 把活跃路径到 [target] 为止的一段复制成一个**独立新会话**，然后打开它。
     * **原会话一个字节不动** —— 想回头，它就在列表里躺着。
     *
     * 这是**会话之间**的动作；会话**内部**的分支由「重新生成 / 编辑重发」覆盖
     * （它俩是同一个父节点下的兄弟，靠 `‹ n/m ›` 切）—— 那件事不需要再开一个入口。
     */
    fun forkFrom(target: UiMessage) = forkFromImpl(target)

    /**
     * 切到同父的另一个版本。
     *
     * 路径会**整段重建** —— 旧分支的下游跟着回来，新分支的下游跟着消失。
     * 这就是"分支切换"在树模型下的天然行为。
     */
    fun switchVariant(target: UiMessage, variantIndex: Int, onReplacement: (String) -> Unit = {}) = switchVariantImpl(target, variantIndex, onReplacement)
    fun stop() = stopImpl()

    fun generateImage(
        prompt: String, requestedAspectRatio: String? = null, retryParentId: String? = null,
        references: List<Attachment> = emptyList(), requestedModelId: String? = null,
        retryRequest: ImageRequest? = null, onPersisted: () -> Unit = {},
    ) = generateImageImpl(prompt, requestedAspectRatio, retryParentId, references, requestedModelId, retryRequest, onPersisted)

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

    // ── 会话标题 ──────────────────────────────────────────

    /**
     * 已经为哪个会话生成过标题。
     *
     * 在**发请求之前**就记下来：失败不再重试。标题不值得为它反复烧 token，
     * 兜底标题本来就是能看的。
     */
    internal var titleGeneratedFor: String? = null
    internal var titleJob: Job? = null

    /**
     * 供顶栏标题使用。
     *
     * 优先用库里的标题（用户可能重命名过）；尚未落库的新对话才从首条用户消息推导。
     */
    fun conversationTitle(): String = conversationTitleImpl()

    companion object {
        internal const val ActiveConversationStateKey = "activeConversationId"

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
