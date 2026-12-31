package com.simplechat.app.ui.chat

import androidx.lifecycle.viewModelScope
import com.simplechat.app.R
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.Res
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.TITLE_MAX_TOKENS
import com.simplechat.app.data.TitlePlanAction
import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.data.cleanGeneratedTitle
import com.simplechat.app.data.createLatestReminder
import com.simplechat.app.data.planTitleGeneration
import com.simplechat.app.data.titleSystemPrompt
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.MessageContent
import com.simplechat.app.net.ModelInfo
import com.simplechat.app.net.OutMessageDto
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.StreamEvent
import com.simplechat.app.net.anthropic.AnthropicRequest
import com.simplechat.app.net.effectiveModelId
import com.simplechat.app.net.headersFor
import com.simplechat.app.net.isOfficialDeepSeekEndpoint
import com.simplechat.core.promptPlan
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// ChatViewModel 的「请求装配 / 标题生成 / 续写切片」实现（internal 扩展函数；公开入口见 ChatViewModel.kt）。

/**
 * 本轮**尾部**注记：时间上下文；拿不到时退回只含日期的锚点句。
 *
 * ⚠️ 这条注记只能贴在最新 user 消息附近（OpenAI 通道是紧邻它的独立 `system`
 * 消息，Anthropic 通道追加到该 user 内容尾部）。**绝不能进 `system` 或第一条消息**：
 * 本地零点换日期会让服务端从第一个 token 起就失配，整段历史重新 prefill ——
 * 1.2.5 / 1.2.6 用户反馈的"过了零点所有缓存重新命中"就是日期被写进了头部。
 */
internal suspend fun ChatViewModel.turnTailNoteImpl(
    today: java.time.LocalDate,
    includeDate: Boolean = true,
    includeWeekday: Boolean = true,
    dateFromReminder: Boolean = false,
): String = com.simplechat.app.data.TimeContext.tailNote(
    facts = turnTimeFactsInternalImpl(),
    today = today,
    includeDate = includeDate,
    includeWeekday = includeWeekday,
    dateFromReminder = dateFromReminder,
)

internal suspend fun ChatViewModel.turnTimeFactsInternalImpl(): com.simplechat.app.data.TimeFacts? {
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

/**
 * 组装扩展通道的请求。
 *
 * 与 [`buildRequestMessages`] 的差别不只是协议：扩展通道的 `system` 只有一个字符串，
 * 所以压缩摘要只能**拼进系统提示词**，不能像 OpenAI 通道那样再塞一条 system 消息。
 */
internal suspend fun ChatViewModel.buildAnthropicRequestNowImpl(
    prefix: UiMessage?, headContext: String, route: StoredSettings, options: ConversationSettings,
    searchRequested: Boolean, omitAttachmentsAndTools: Boolean, memoryText: String,
    today: java.time.LocalDate = java.time.LocalDate.now(),
    generateImageTool: Boolean = false,
    visualFollowUp: Attachment? = null,
    /** G10: saved per-message memory texts replayed on earlier user messages. */
    memoryHistory: Map<String, String> = emptyMap(),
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
     * 顺序、分隔符、空白裁剪与尾部注记分支由 Rust `prompt_assembly::plan` 统一
     * 计算；日期/时刻文本本身仍由宿主本地化。日期写进 `system` 会让服务端在
     * 本地零点之后从第一个 token 起失配，整段历史重新 prefill（1.2.5 的真实事故）。
     */
    /*
     * 续写时把这条 assistant 从历史里摘出去：它要以**末尾前缀**的身份出现，
     * 留在历史里就是同一轮回答发了两遍，服务端会把它当成两个不同的回答。
     */
    val outgoingMessages = backfillAttachmentSizesImpl(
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
            else prepareOutgoingUserImpl(message.withVisualFollowUp(lastUserId, visualFollowUp), route, options.model)
            preserveTurnWhenAttachmentsSkippedImpl(message, outgoing)
        }

    val promptPlan = buildPromptPlan(
        PromptPlanRequest(
            protocol = "ANTHROPIC",
            presets = presets.map { PromptPresetInput(it.id, it.content) },
            enabledPresetIds = options.enabledPresetIds,
            systemPrompt = options.systemPrompt,
            banEnglishThinking = options.banEnglishThinking,
            headContext = headContext,
            modelSwitchContext = modelSwitchContext,
            recapIntro = Res.get(R.string.prompt_recap_intro),
            summary = active?.summary,
            officialDeepSeek = officialDeepSeek,
            memoryText = memoryText,
            memoryHistory = memoryHistory.map { PromptMemoryHistoryInput(it.key, it.value) },
            messages = preparedPath.map { message ->
                PromptMessageInput(
                    id = message.id,
                    role = if (message.role == MessageRole.USER) "user" else "assistant",
                    content = message.content,
                    sendable = true,
                    hasAttachments = message.role == MessageRole.USER && message.attachments.isNotEmpty(),
                )
            },
        )
    )
    val timeNote = turnTailNoteImpl(
        today = today,
        includeDate = promptPlan.tailNote.includeDate,
        includeWeekday = promptPlan.tailNote.includeWeekday,
        dateFromReminder = promptPlan.tailNote.dateFromReminder,
    )
    /*
     * 跨对话记忆（G10）：Rust `promptPlan` 给出本轮应该贴在每条 user 消息上的
     * 前缀列表 `memoryPrefixes`：历史 user 回放它们发送时落下的同一段记忆
     * （保持上一轮交换的前缀字节稳定，缓存可复用），最新 user 才用本轮记忆；
     * 落库消息与历史保持原样。这里只按 messageId 把 Rust 给出的前缀贴上。
     */
    val memoryPrefixes = promptPlan.memoryPrefixes.associate { it.messageId to it.prefix }
    val path = if (memoryPrefixes.isNotEmpty()) {
        preparedPath.map { message ->
            val prefix = memoryPrefixes[message.id]
            if (message.role == MessageRole.USER && prefix != null) {
                message.copy(content = prefix + message.content)
            } else {
                message
            }
        }
    } else {
        preparedPath
    }

    /*
     * 官方域才发 DeepSeek 扩展字段（搜索工具 / latest_reminder 角色 /
     * thinking.type=disabled）。自建网关或 Claude 兼容中转遇到这些会 400，
     * 而不是"忽略" —— 见 `buildAnthropicRequest` 的说明。
     * 官方内联标题扩展已停用：主请求恒 `requestTitle=false`，标题在回复落地后
     * 由当前对话模型本地生成（见 docs/TITLE-GENERATION.md）。
     */
    /*
     * 时间上下文：官方 DeepSeek 的 `latest_reminder` 已带日期与星期，
     * 这里只补时刻/时区/相对间隔，避免两个日期来源打架（docs/43 §53.5.2）。
     * 注记位置由 `buildAnthropicRequest` 统一贴到**最新 user 消息**上（尾部），
     * 与 system 无关。
     */
    return buildAnthropicRequest(
        model = options.model.id,
        systemPrompt = promptPlan.anthropicSystem,
        path = path,
        searchEnabled = searchRequested,
        reasoningEffort = options.model.resolveReasoningEffort(options.reasoningEffort),
        thinkingEnabled = options.thinkingEnabled,
        requestTitle = false,
        latestReminder = latestReminderImpl(),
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
internal suspend fun ChatViewModel.latestReminderImpl(): String {
    val millis = turnTimeFactsInternalImpl()?.nowMillis ?: System.currentTimeMillis()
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
 * 用**当前对话模型**给会话起标题。
 *
 * 官方内联标题扩展已停用（主请求不再带 `requestTitle`，也不请求
 * `DeepSeekTitle`/Anthropic `title`）：首轮回复落地后，按当前 profile 与当前
 * 实际生效的协议，静默发一次**最小标题请求**（见 [titleRequestChannel] /
 * [titleAnthropicRequest]，以及 `docs/TITLE-GENERATION.md`）。
 *
 * 三条护栏，任何一条不满足就安静退出：
 * 1. **只在首轮**（会话里只有一条用户消息）—— 聊开了再改名字会让人莫名其妙；
 * 2. **标题还没被人改过** —— 用户自己改的名字永远优先；
 * 3. 每个会话只尝试一次。
 *
 * 失败一律静默：任何异常、空输出、清洗后为空都保留兜底标题。
 */
internal fun ChatViewModel.maybeGenerateTitleImpl(conversationId: String) {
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
    /*
     * 标题跟着**当前对话**走：当前模型（经与服务端路由一致的 wire 归一，如官方
     * 端点把别名换成 deepseek-flash）、当前 profile 的 baseUrl/API Key/headers，
     * 按当前实际生效的协议发最小请求。当前模型可能比 flash 贵/慢，但每个会话只在
     * 首轮成功后发一次，且 max_tokens=32、不思考、不带工具/历史。
     */
    val baseUrl = stored.baseUrl.ifBlank { providerKind.defaultBaseUrl }
    val model = settings.model.copy(id = effectiveModelId(baseUrl, settings.model.id))
    val officialDeepSeek = isOfficialDeepSeekEndpoint(baseUrl)
    val requestStyle = apiStyle
    val channel = titleRequestChannel(requestStyle)
    val systemPrompt = titleSystemPrompt()

    titleJob = viewModelScope.launch {
        val collected = StringBuilder()
        runCatching {
            when (channel) {
                // OPENAI / OPENAI_RESPONSES：走实际协议，不再无条件压成 OPENAI。
                TitleRequestChannel.OPENAI -> chatApi.streamChat(
                    apiStyle = requestStyle,
                    baseUrl = baseUrl,
                    apiKey = stored.apiKey,
                    model = model,
                    messages = titleChatMessages(systemPrompt, material),
                    // 起标题不需要思考，也不该等它想
                    thinkingEnabled = false,
                    maxTokens = TITLE_MAX_TOKENS,
                    temperature = 0.3,
                    extraHeaders = providerKind.headersFor(openCodeSessionId),
                ).collect { event -> collected.append(titleTextFromEvent(event)) }

                // ANTHROPIC：最小单轮请求，不请求内联 title、不带工具/附件。
                TitleRequestChannel.ANTHROPIC -> chatApi.streamMessage(
                    baseUrl = baseUrl,
                    apiKey = stored.apiKey,
                    request = titleAnthropicRequest(model, systemPrompt, material, officialDeepSeek),
                    extraHeaders = providerKind.headersFor(openCodeSessionId),
                ).collect { event -> collected.append(titleTextFromEvent(event)) }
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

// ── 标题请求的协议选择与构造：纯函数，有单测（TitleRequestTest） ──────────

/** 标题请求实际走的通道：跟随当前对话解析后的协议，不按服务商或模型另挑通道。 */
internal enum class TitleRequestChannel { OPENAI, ANTHROPIC }

internal fun titleRequestChannel(apiStyle: ApiStyle): TitleRequestChannel = when (apiStyle) {
    ApiStyle.ANTHROPIC -> TitleRequestChannel.ANTHROPIC
    ApiStyle.OPENAI, ApiStyle.OPENAI_RESPONSES -> TitleRequestChannel.OPENAI
}

/**
 * OpenAI / Responses 标题请求的消息：只有极简 system + user 两条。
 *
 * 不带历史、工具、附件、记忆、时间注记；`streamChat` 的 `apiStyle` 由调用方传
 * 当前解析后的协议（OPENAI 或 OPENAI_RESPONSES），`thinkingEnabled=false`、
 * `maxTokens=32`、`temperature=0.3`。
 */
internal fun titleChatMessages(systemPrompt: String, material: String): List<OutMessageDto> = listOf(
    OutMessageDto(role = "system", content = MessageContent.text(systemPrompt)),
    OutMessageDto(role = "user", content = MessageContent.text(material)),
)

/**
 * Anthropic 标题请求：最小单轮，关思考/搜索/服务端工具/附件，且**不请求内联 title**。
 *
 * `deepSeekExtensions` 只按官方端点判定（决定 `thinking.type=disabled` 与采样字段），
 * 但 `allowServerTools=false` 使扩展工具不成立，请求不会带 `title` 字段，也不带
 * `deepseek_*` 工具。官方 DeepSeek Anthropic 路由与第三方 Claude 路由共用这一构造。
 */
internal fun titleAnthropicRequest(
    model: ModelInfo,
    systemPrompt: String,
    material: String,
    officialDeepSeekEndpoint: Boolean,
): AnthropicRequest = buildAnthropicRequest(
    model = model.id,
    systemPrompt = systemPrompt,
    path = listOf(UiMessage("title-user", MessageRole.USER, material)),
    searchEnabled = false,
    thinkingEnabled = false,
    requestTitle = false,
    latestReminder = null,
    maxTokens = TITLE_MAX_TOKENS,
    deepSeekExtensions = officialDeepSeekEndpoint,
    allowServerTools = false,
    includeAttachments = false,
    temperature = 0.3,
)

/**
 * 从标题请求的流事件里取正文。
 *
 * OpenAI / Responses 通道吐 [StreamEvent.Content]；Anthropic 块通道吐
 * [StreamEvent.TextDelta]（极少数服务端会把首段文本放在 `content_block_start` 的
 * [StreamEvent.BlockStart] 里），两种都要收 —— 只认 `Content` 会让 Anthropic 路由的
 * AI 标题永远为空。思考/工具/停止/错误一律不参与标题文本。
 */
internal fun titleTextFromEvent(event: StreamEvent): String = when (event) {
    is StreamEvent.Content -> event.text
    is StreamEvent.TextDelta -> event.text
    is StreamEvent.BlockStart -> (event.block as? ReplyBlock.Text)?.text.orEmpty()
    else -> ""
}

internal suspend fun ChatViewModel.buildRequestMessagesImpl(
    research: String, route: StoredSettings, options: ConversationSettings,
    omitAttachmentsAndTools: Boolean, memoryText: String,
    visualFollowUp: Attachment? = null,
    apiStyle: ApiStyle = ApiStyle.OPENAI,
    toolsWouldBeOffered: Boolean = false,
    /** G10: saved per-message memory texts replayed on earlier user messages. */
    memoryHistory: Map<String, String> = emptyMap(),
): OutgoingRequest {
    skippedNoVision = 0; skippedUnreadable = 0; skippedUnsupportedFiles = 0
    /*
     * 压缩摘要以 system 身份插在最前，并跳过被它覆盖的那些 slot。
     * 这是「只改变发给 API 的内容」的落点 —— 本地消息一条没动。
     */
    val active = validCompaction(messages, compaction)
    val modelSwitchContext = modelSwitchedFrom(messages, options.model.id)?.let { previousModel ->
        Res.get(R.string.model_switch_context, previousModel, options.model.id)
    }

    // 顺序规则见 `orderedOutgoingMessages`（纯函数，有单测钉死）
    val outgoingMessages = backfillAttachmentSizesImpl(
        orderedOutgoingMessages(messages, active),
        route,
        timeoutMillis = 4_000,
    )
    val lastUser = outgoingMessages.lastOrNull { it.role == MessageRole.USER }
    val lastUserId = lastUser?.id
    val prepared = outgoingMessages.map { message ->
        /*
         * 空消息不发：历史里出错/被中断的 assistant、既没正文也没附件的 user
         * 是可能存在的，而部分兼容网关对空 `content` 直接 400 ——
         * 一条空消息不值得让整段历史发不出去（见 `isSendableOutgoing`）。
         */
        val outgoing = if (message.role == MessageRole.USER) {
            if (omitAttachmentsAndTools) message.copy(attachments = emptyList())
            else prepareOutgoingUserImpl(message.withVisualFollowUp(lastUserId, visualFollowUp), route, options.model)
        } else message
        val sendable = preserveTurnWhenAttachmentsSkippedImpl(message, outgoing)
        PromptMessageInput(
            id = message.id,
            role = if (message.role == MessageRole.USER) "user" else "assistant",
            content = sendable.content,
            sendable = isSendableOutgoing(sendable),
            hasAttachments = message.role == MessageRole.USER && sendable.attachments.isNotEmpty(),
            /*
             * G4 inputs for the shared Rust plan: persisted reasoning plus the
             * serialized ReplyBlock timeline (own vs inherited thinking extraction
             * and the missing-reasoning guard all live in Rust now).
             */
            reasoning = if (sendable.role == MessageRole.ASSISTANT) sendable.reasoning else null,
            timeline = if (sendable.role == MessageRole.ASSISTANT) {
                com.simplechat.app.net.ReplyBlocks.encode(sendable.timeline)
            } else null,
        ) to sendable.attachments
    }
    /*
     * 系统块顺序（research → 模型切换 → 组合系统提示词 → 压缩摘要）、
     * 空消息过滤与跨对话记忆（只拼在**最后一条 user 消息**前，且仅当它可发送）
     * 全部由 Rust `prompt_assembly::plan` 决定；落库消息与历史保持原样。
     */
    val promptPlan = buildPromptPlan(
        PromptPlanRequest(
            protocol = "OPENAI",
            presets = presets.map { PromptPresetInput(it.id, it.content) },
            enabledPresetIds = options.enabledPresetIds,
            systemPrompt = options.systemPrompt,
            banEnglishThinking = options.banEnglishThinking,
            modelSwitchContext = modelSwitchContext,
            recapIntro = Res.get(R.string.prompt_recap_intro),
            summary = active?.summary,
            research = research,
            memoryText = memoryText,
            memoryHistory = memoryHistory.map { PromptMemoryHistoryInput(it.key, it.value) },
            messages = prepared.map { it.first },
            apiStyle = apiStyle.name,
            thinkingEnabled = options.thinkingEnabled,
            toolsWouldBeOffered = toolsWouldBeOffered,
        )
    )
    val sendablePrepared = prepared.filter { it.first.sendable }
    val request = mutableListOf<OutMessageDto>()
    promptPlan.systemBlocks.forEach { block ->
        request += OutMessageDto(role = block.role, content = MessageContent.text(block.text))
    }
    promptPlan.messages.forEachIndexed { index, message ->
        request += OutMessageDto(
            role = message.role,
            /*
             * 只有 user 消息可能带图；组装规则见 `userContent`
             * （无附件 → 纯字符串；只有文本附件 → 纯字符串；有图 → content 数组）。
             *
             * 生图结果不直接放在 assistant 消息里；需要看图时只附到本轮 user 消息。
             */
            content = if (message.role != "user" || !message.hasAttachments) {
                MessageContent.text(message.text)
            } else {
                userContent(message.text, sendablePrepared[index].second)
            },
            /*
             * G4 payload from the shared Rust plan. `replayReasoning` is true only
             * for OpenAI Chat Completions + thinking + tools when every sendable
             * assistant turn has replayable reasoning; otherwise this stays null
             * (omitted from wire JSON by ChatApi.defaultJson).
             */
            reasoningContent = if (message.role == "assistant" && promptPlan.replayReasoning) {
                promptPlan.reasoningByMessageId[message.id]
            } else null,
        )
    }

    if (!promptPlan.hasUser) throw com.simplechat.app.data.AppTextException(R.string.error_no_sendable_messages)
    return OutgoingRequest(
        messages = request,
        g4ToolsDisabled = promptPlan.toolsDisabled,
        missingReasoningIds = promptPlan.missingReasoningIds,
    )
}

/** Chat Completions request plus the G4 guard decision computed by Rust `promptPlan`. */
internal data class OutgoingRequest(
    val messages: List<OutMessageDto>,
    val g4ToolsDisabled: Boolean,
    val missingReasoningIds: List<String>,
)

// ---------------------------------------------------------------------------
// Prompt assembly FFI adapter (P0-5)
// ---------------------------------------------------------------------------

@Serializable
internal data class PromptPresetInput(val id: String, val content: String)

@Serializable
internal data class PromptMessageInput(
    val id: String,
    val role: String,
    val content: String,
    val sendable: Boolean,
    val hasAttachments: Boolean = false,
    val reasoning: String? = null,
    /** ReplyBlock timeline JSON; Rust extracts own (non-inherited) thinking for G4. */
    val timeline: String? = null,
)

@Serializable
internal data class PromptPlanRequest(
    val protocol: String,
    val presets: List<PromptPresetInput> = emptyList(),
    val enabledPresetIds: List<String> = emptyList(),
    val systemPrompt: String = "",
    val banEnglishThinking: Boolean = false,
    val headContext: String = "",
    val modelSwitchContext: String? = null,
    val recapIntro: String = "",
    val summary: String? = null,
    val research: String = "",
    val officialDeepSeek: Boolean = false,
    val memoryText: String = "",
    /** G10: per-message memory texts persisted from earlier turns. */
    val memoryHistory: List<PromptMemoryHistoryInput> = emptyList(),
    val messages: List<PromptMessageInput> = emptyList(),
    /** G4: `OPENAI` (Chat Completions) only; other styles leave G4 inactive. */
    val apiStyle: String = "",
    val thinkingEnabled: Boolean = false,
    val toolsWouldBeOffered: Boolean = false,
)

@Serializable
internal data class PromptSystemBlock(
    val role: String,
    val kind: String,
    val text: String,
)

@Serializable
internal data class PromptMessagePlan(
    val id: String,
    val role: String,
    val text: String,
    val hasAttachments: Boolean = false,
)

/** G10: memory text that a historical user message was sent with. */
@Serializable
internal data class PromptMemoryHistoryInput(
    val messageId: String,
    val text: String,
)

/** G10: prefix Rust applied to one user message in this plan. */
@Serializable
internal data class PromptMemoryPrefix(
    val messageId: String,
    val prefix: String,
)

@Serializable
internal data class PromptTailNote(
    val includeDate: Boolean,
    val includeWeekday: Boolean,
    val dateFromReminder: Boolean,
)

@Serializable
internal data class PromptPlan(
    val protocol: String,
    val presetContents: List<String> = emptyList(),
    val presetPromptText: String = "",
    val composedSystemPrompt: String = "",
    val banEnglishPrompt: String = "",
    val systemBlocks: List<PromptSystemBlock> = emptyList(),
    val anthropicSystem: String = "",
    val messages: List<PromptMessagePlan> = emptyList(),
    val hasUser: Boolean = false,
    val memoryMessageId: String? = null,
    val memoryPrefix: String = "",
    /** G10: every user message that received a memory prefix (history + latest). */
    val memoryPrefixes: List<PromptMemoryPrefix> = emptyList(),
    val tailNote: PromptTailNote,
    /** G4 output: assistant id → replayable reasoning (own thinking or fallback). */
    val reasoningByMessageId: Map<String, String> = emptyMap(),
    val sendableAssistantIds: List<String> = emptyList(),
    val missingReasoningIds: List<String> = emptyList(),
    val toolsDisabled: Boolean = false,
    val replayReasoning: Boolean = false,
)

/**
 * Thin Kotlin adapter over Rust `prompt_assembly::plan`. All ordering, joining,
 * blank checks, memory targeting and tail-note selection live in Rust; this
 * only serializes the host-collected/localized inputs and decodes the plan.
 */
internal fun buildPromptPlan(request: PromptPlanRequest): PromptPlan {
    val raw = promptPlan(apiProfileJson.encodeToString(request))
        ?: error("Native prompt plan returned null")
    return apiProfileJson.decodeFromString(raw)
}

/** G10: read the saved memory texts for a conversation (empty = legacy behaviour). */
internal fun ChatViewModel.memoryReplayHistoryImpl(conversationId: String): Map<String, String> =
    repository.memoryReplay.load(conversationId)

/** G10: remember the memory injected into one user message for future turns. */
internal fun ChatViewModel.rememberInjectedMemoryImpl(conversationId: String, messageId: String?, memoryText: String) {
    if (messageId != null && memoryText.isNotBlank()) {
        repository.memoryReplay.save(conversationId, messageId, memoryText)
    }
}
