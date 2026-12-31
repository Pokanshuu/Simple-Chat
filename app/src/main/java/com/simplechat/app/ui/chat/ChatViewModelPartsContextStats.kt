package com.simplechat.app.ui.chat

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.viewModelScope
import com.simplechat.app.R
import kotlinx.coroutines.Dispatchers
import com.simplechat.app.data.Res
import com.simplechat.app.data.AgentSessionSnapshot
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.data.createLatestReminder
import com.simplechat.app.db.CompactionEntity
import com.simplechat.app.net.DEEPSEEK_FLASH
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.net.StreamEvent
import com.simplechat.app.net.isOfficialDeepSeekEndpoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.simplechat.app.net.effectiveModelId
import com.simplechat.app.net.ImageGenerationIntent
import com.simplechat.app.net.imageGenerationIntent
import com.simplechat.app.net.mentionsRecentGeneratedImage
import com.simplechat.core.contextStatsPlan
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// ChatViewModel 的「上下文统计 / 自动压缩判定 / 模型标题辅助」实现（internal 扩展函数；公开入口见 ChatViewModel.kt）。

/**
 * 上下文统计的更新防抖。
 *
 * 统计要扫全部正文估 token；流式期间消息每 16ms 变一次，逐次重算会把主线程
 * 吃穿。输入栏上那行数字晚 250ms 更新，用户完全感知不到。
 */
private const val ContextStatsDebounceMs = 250L

internal fun ChatViewModel.initSettingsAndStatsImpl() {
    viewModelScope.launch {
        settingsStore.flow.collect { value ->
            applyStoredImpl(value)
        }
    }
    viewModelScope.launch {
        repository.observePresets().collect { presets = it }
    }
    viewModelScope.launch {
        var weights = emptyMap<String, MessageWeight>()
        snapshotFlow {
            StatsInput(
                messages = messages.toList(),
                settings = settings,
                presets = presets,
                compaction = compaction,
                toolHistoryModelId = toolHistoryModelIdImpl(),
                autoCompactThresholdPercent = stored.autoCompactThresholdPercent,
                conversationId = currentConversationId,
                route = stored,
                apiStyle = apiStyle,
                webSearch = webSearch,
                contextUsage = contextUsageTracker.state,
                memoryEnabled = conversationMemoryEnabled,
                imageGenerationAllowed = agentSession?.allows(AgentSessionSnapshot.TOOL_IMAGE_GENERATION) ?: true,
            )
        }
            .collectLatest { input ->
                delay(ContextStatsDebounceMs)
                val (stats, currentWeights) = withContext(Dispatchers.Default) { computeContextStatsImpl(input, weights) }
                weights = currentWeights
                contextStats = stats
            }
    }
}

internal fun ChatViewModel.emptyContextStatsImpl(): ContextStats {
    // 空快照也走同一套 Rust 口径：预留/阈值/预警/可用空间由 plan 一次算好。
    val request = buildJsonObject {
        put("windowTokens", settings.model.contextWindow)
        put("autoCompactThresholdPercent", stored.autoCompactThresholdPercent)
        put("messageCount", messages.size)
        put("hasCompaction", validCompaction(messages, compaction) != null)
    }
    val raw = contextStatsPlan(request.toString())
        ?: error("Native context stats plan returned null")
    return contextStatsFromPlanJson(raw)
}

internal fun ChatViewModel.computeContextStatsImpl(input: StatsInput, previous: Map<String, MessageWeight>): Pair<ContextStats, Map<String, MessageWeight>> {
    val messages = input.messages
    val settings = input.settings
    val presets = input.presets
    val active = validCompaction(messages, input.compaction)

    // —— 实际会发给 API 的部分 ——
    // 系统/预设拆分与拼装是 Rust 的单一规则（ContextUsage.systemPresetPlan）；
    // 请求构造、提示词预览和这里共用，不再在 Kotlin 各抄一份。
    val systemPlan = systemPresetPlan(settings, presets)
    val configuredSystem = systemPlan.composedSystemPrompt.trim()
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
    // 系统与预设分开计量：真实请求里启用的预设排在最前，其余系统指令在后。
    // 预设文本来自 Rust 的拆分规则；从完整系统文本的权重中扣掉预设部分（含连接词）
    // 与取整都在 contextStatsPlan 里完成，保证总数与旧口径一致。
    val presetWeight = TokenEstimate.weight(systemPlan.presetPromptText)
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
    val runtimeWeight = runtimeTexts.filter { it.isNotBlank() }.sumOf { TokenEstimate.weight(it) }

    // 跨对话记忆（G10）：最新 user 用本轮注入的记忆；历史 user 回放发送时落下的
    // 同一段记忆（repo 侧存 `memoryReplay`）。两者都按实际发送文本计入；未发送的
    // 预取不算，当前记忆开关关闭时最新 user 不再注入（历史回放保持不变）。
    val latestOutgoingUserId = outgoing.lastOrNull { it.role == MessageRole.USER }?.id
    val injectedMemory = input.contextUsage.injectedMemory?.takeIf {
        it.conversationId == input.conversationId &&
            it.messageId == latestOutgoingUserId &&
            input.route.crossChatMemory && input.route.crossChatMemoryLimit > 0 && input.memoryEnabled
    }?.text
    val replayMemory = memoryReplayHistoryImpl(input.conversationId.orEmpty())
    val memoryTexts = outgoing.filter { it.role == MessageRole.USER }.mapNotNull { message ->
        if (message.id == latestOutgoingUserId) {
            injectedMemory?.takeIf { it.isNotBlank() }
        } else {
            replayMemory[message.id]?.takeIf { it.isNotBlank() }
        }
    }
    val memoryWeight = memoryTexts.sumOf { TokenEstimate.weight(it + "\n\n") }

    // 工具声明 + 工具/运行时说明 + 会回传的历史工具块 + 本轮临时工具调用。
    val toolEstimate = estimateToolContext(
        outgoing, settings, input.route, input.apiStyle, input.webSearch,
        imageGenerationAllowed = input.imageGenerationAllowed,
    )
    val toolDeclarationTokens = toolEstimate.totalTokens
    val returnedToolHistoryTokens = toolHistoryTokens + input.contextUsage.liveToolHistoryTokens

    val ttfts = messages.mapNotNull { it.ttftMs }
    val tpsList = messages.mapNotNull { it.tps }
    val thinking = messages.mapNotNull { it.reasoningSeconds }

    // 本地总内容与压缩节省只收集原始权重；取整/折算/边界判断由 Rust plan 完成。
    val totalContentWeight = weights.values.sumOf { it.weight }
    val localAttachmentTokens = locallyStoredAttachmentTokens(messages)
    val compactedBoundaryCut = if (active == null) -1 else messages.indexOfFirst { it.id == active.throughMessageId }
    val compactedCovered = if (compactedBoundaryCut < 0) null else messages.take(compactedBoundaryCut + 1)
    val compactedCoveredWeight = compactedCovered?.sumOf { message ->
        weights[message.id]?.weight ?: TokenEstimate.weight(message.content)
    }
    val compactedCoveredAttachmentTokens = compactedCovered?.let { covered ->
        attachmentTokenSummary(covered.flatMap { it.attachments }).tokens
    } ?: 0

    /*
     * 服务端回报的用量：只算**有上报**的回复。老数据 tokensIn/out 为 null，
     * 不能按 0 计入 —— 否则"本会话消耗"会永远停在 0，看起来像没工作。
     */
    val usageMessages = messages.filter { it.role == MessageRole.ASSISTANT && it.tokensIn != null }

    // 这里只做输入收集（消息/设置/压缩/路由/用量/tracker 原始值）；预算、拆分、
    // 对账、分段与派生全部在 Rust `context_stats_plan` 完成，无 Kotlin fallback。
    val request = buildJsonObject {
        put("windowTokens", settings.model.contextWindow)
        put("autoCompactThresholdPercent", input.autoCompactThresholdPercent)
        put("memoryReserveTokens", 0)
        put("systemPromptWeight", systemPromptWeight)
        put("presetWeight", presetWeight)
        put("summaryWeight", summaryWeight)
        put("messageWeight", messageWeight)
        put("outgoingMessageCount", outgoing.size)
        put("runtimeWeight", runtimeWeight)
        put("memoryWeight", memoryWeight)
        put("attachmentTokens", attachmentTokens)
        put("toolDeclarationTokens", toolDeclarationTokens)
        put("toolHistoryTokens", returnedToolHistoryTokens)
        put("totalContentWeight", totalContentWeight)
        put("localAttachmentTokens", localAttachmentTokens)
        compactedCoveredWeight?.let { put("compactedCoveredWeight", it) }
        put("compactedCoveredAttachmentTokens", compactedCoveredAttachmentTokens)
        put("messageCount", messages.size)
        put("avgTtftMs", ttfts.takeIf { it.isNotEmpty() }?.average()?.toLong())
        put("avgTps", tpsList.takeIf { it.isNotEmpty() }?.average()?.toFloat())
        put("totalThinkingSeconds", thinking.takeIf { it.isNotEmpty() }?.sum())
        put("hasCompaction", active != null)
        put("usageReplies", usageMessages.size)
        put("usagePromptTokens", usageMessages.sumOf { it.tokensIn ?: 0 })
        put("usageCompletionTokens", usageMessages.sumOf { it.tokensOut ?: 0 })
        put("usageCacheHitTokens", usageMessages.sumOf { it.cacheHitTokens ?: 0 })
        put("unknownAttachmentCount", attachmentSummary.unknownCount)
        put("baseWarningRatio", ContextWarningRatio)
        put("baseDangerRatio", ContextDangerRatio)
    }
    val raw = contextStatsPlan(request.toString())
        ?: error("Native context stats plan returned null")
    return contextStatsFromPlanJson(raw) to weights
}

/**
 * 统计的**输入快照**。
 *
 * 刻意做成一个 data class 而不是在 flow 里直接读各状态：`snapshotFlow` 用
 * `equals` 判"有没有变"，这里一次读全，语义最清楚（消息 / 设置 / 预设 / 压缩
 * 任何一项变了都要重算）。
 */
@Immutable
internal data class StatsInput(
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
    val imageGenerationAllowed: Boolean,
)

internal data class MessageWeight(val text: String, val weight: Long)

/**
 * 发送前自动压缩。
 *
 * 在真实请求发出前执行，这样新回复气泡已经存在，加载词可以明确显示“自动压缩中”。
 * 条件里包含“确实有可压缩的历史”，摘要本身很大或只剩最近几条时不会发起必败请求。
 */
internal suspend fun ChatViewModel.autoCompactBeforeStreamImpl(
    conversationId: String,
    replyId: String,
    generation: Int,
): Boolean {
    val input = StatsInput(
        messages = messages.toList(),
        settings = settings,
        presets = presets,
        compaction = compaction,
        toolHistoryModelId = toolHistoryModelIdImpl(),
        autoCompactThresholdPercent = stored.autoCompactThresholdPercent,
        conversationId = currentConversationId,
        route = stored,
        apiStyle = apiStyle,
        webSearch = webSearch,
        contextUsage = contextUsageTracker.state,
        memoryEnabled = conversationMemoryEnabled,
        imageGenerationAllowed = agentSession?.allows(AgentSessionSnapshot.TOOL_IMAGE_GENERATION) ?: true,
    )
    val stats = withContext(Dispatchers.Default) {
        computeContextStatsImpl(input, emptyMap()).first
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
    startCompactionImpl(CompactionDetailLevel.BALANCED, automatic = true)
    if (compactJob == null) {
        chatLoading.clearLoading()
        return false
    }
    isStreaming = true
    compactJob?.join()
    isStreaming = false
    return true
}

/**
 * 跨轮历史只发送最终回答正文，不再回放 signed read_link 等工具块（见 Rust `anthropic_request`）。
 *
 * 因此跨轮工具历史 token 恒为 0；保留这个入口让统计/压缩调用方无需分支，规则由 Rust
 * `outgoingToolHistoryTokens` 与 `anthropic_request::plan` 单点决定。当前轮内尚未落库的
 * 临时工具历史仍单独由 [ContextUsageTracker.liveToolHistoryTokens] 计量。
 */
@Suppress("UNUSED_PARAMETER")
internal fun ChatViewModel.toolHistoryModelIdImpl(): String? = null

/**
 * 发送前预算补上文件引用的正文成本。
 *
 * 内联附件已经由 payload 估算覆盖；`file_id` 在 payload 里只有引用，
 * 因此这里补文档正文或远程图片的视觉成本。仅限有 `file_id` 的附件，避免重复计算。
 */
internal fun ChatViewModel.outgoingAttachmentBudgetTokensImpl(): Long {
    val active = validCompaction(messages, compaction)
    return referencedAttachmentTokenEstimate(
        orderedOutgoingMessages(messages, active)
            .flatMap { it.attachments },
    ).toLong()
}

/**
 * 记录用量。
 *
 * 两个通道都是一条流里**分两次**报的（Anthropic：`message_start` 只有输入侧、
 * `message_delta` 只有输出侧；OpenAI 通道有些网关也会拆开），所以这里做合并：
 * 有值就覆盖、没值就沿用上一次，缺字段不能把已有数据冲成 0。
 */
internal fun ChatViewModel.recordUsageImpl(event: StreamEvent.Usage) {
    val previous = lastUsage
    lastUsage = RequestUsage(
        promptTokens = event.promptTokens.takeIf { it > 0 } ?: previous?.promptTokens ?: 0,
        completionTokens = maxOf(event.completionTokens, previous?.completionTokens ?: 0),
        cacheHitTokens = event.cacheHitTokens ?: previous?.cacheHitTokens,
    )
}
