package com.simplechat.app.ui.chat

import androidx.lifecycle.viewModelScope
import com.simplechat.app.R
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.Res
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.TITLE_MAX_TOKENS
import com.simplechat.app.data.TitlePlanAction
import com.simplechat.app.data.cleanGeneratedTitle
import com.simplechat.app.data.createLatestReminder
import com.simplechat.app.data.planTitleGeneration
import com.simplechat.app.data.shouldRequestServerTitle
import com.simplechat.app.data.titleSystemPrompt
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.MessageContent
import com.simplechat.app.net.ModelCatalog
import com.simplechat.app.net.ModelInfo
import com.simplechat.app.net.OutMessageDto
import com.simplechat.app.net.StreamEvent
import com.simplechat.app.net.anthropic.AnthropicRequest
import com.simplechat.app.net.headersFor
import com.simplechat.app.net.isOfficialDeepSeekEndpoint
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
        turnTailNoteImpl(today = today, includeDate = false, includeWeekday = false, dateFromReminder = true)
    } else {
        turnTailNoteImpl(today = today)
    }
    val requestTitle = shouldRequestTitleImpl()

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
 * 这一轮要不要请服务端顺手起个标题。
 *
 * 三条护栏与 [maybeGenerateTitle] 完全一致：只在首轮、只在标题还是兜底值、
 * 每个会话只试一次。区别只是"谁来起名"（服务端 vs 自己再发一轮请求）。
 */
internal fun ChatViewModel.shouldRequestTitleImpl(): Boolean = shouldRequestServerTitle(
    conversationId = currentConversationId,
    requestedFor = serverTitleRequestedFor,
    messages = messages.map { it.role.name to it.content },
    currentTitle = currentConversationTitle,
    fallbackDefault = Res.get(R.string.conversation_default_title),
)

/**
 * 用 flash 档模型给会话起标题。
 *
 * 三条护栏，任何一条不满足就安静退出：
 * 1. **只在首轮**（会话里只有一条用户消息）—— 聊开了再改名字会让人莫名其妙；
 * 2. **标题还没被人改过** —— 用户自己改的名字永远优先；
 * 3. 每个会话只尝试一次。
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
    val model = titleModelImpl()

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
internal fun ChatViewModel.titleModelImpl(): ModelInfo {
    val catalog = models.ifEmpty { ModelCatalog.knownModels(providerKind) }
    return catalog.firstOrNull { it.id.contains("flash", ignoreCase = true) }
        ?: settings.model
}

internal suspend fun ChatViewModel.buildRequestMessagesImpl(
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
    val outgoingMessages = backfillAttachmentSizesImpl(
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
            else prepareOutgoingUserImpl(message.withVisualFollowUp(lastUserId, visualFollowUp), route, options.model)
        } else message
        val sendable = preserveTurnWhenAttachmentsSkippedImpl(message, outgoing)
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
