package com.simplechat.app.ui.chat

import android.os.SystemClock
import com.simplechat.app.R
import com.simplechat.core.ConversationRuntime
import com.simplechat.core.TurnOutcome
import com.simplechat.core.TurnRequest
import com.simplechat.app.data.ImageRequest
import com.simplechat.app.data.Diagnostics
import com.simplechat.app.data.Res
import com.simplechat.app.data.nativeImageAdapter
import com.simplechat.app.data.userMessage
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.StreamEvent
import com.simplechat.app.net.headersFor
import com.simplechat.app.net.serverErrorText
import java.util.UUID
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import com.simplechat.app.net.ImageToolCall
import com.simplechat.app.net.WebResearchSession
import com.simplechat.app.net.WebToolHistory
import com.simplechat.app.net.AgentRuntimeState
import com.simplechat.app.net.mayOfferTools
import com.simplechat.app.net.shouldRestartForSearchSwitch
import com.simplechat.app.net.AgentSearchRoute
import com.simplechat.app.net.AgentToolOutcome
import com.simplechat.app.net.AgentToolStatus
import com.simplechat.app.net.DefaultToolResultCharBudget
import com.simplechat.app.net.ToolTurnBudget
import com.simplechat.app.net.diagnosticToken
import com.simplechat.app.net.agentLoop
import com.simplechat.app.net.ImageGenerationIntent
import com.simplechat.app.net.ImageToolOperation
import com.simplechat.app.net.blocksImageToolExecution
import com.simplechat.app.net.isExplicitImageRequest

// ChatViewModel 流式回合的「单次请求尝试 + Agent 工具循环」实现（internal 扩展函数，StreamTurn 的成员扩展）。

/**
 * 首 token 之前把这一轮作废重来：把 runtime 的 turn 回卷到 begin 时的
 * baseline（续写种子或空），序号回到 1，并同步重置本地计时/引用/展示。
 */
internal fun StreamTurn.discardStaleSearchAnswer() {
    if (runtimeTurnReady) {
        runCatching { host.conversationRuntime.resetTurn(turnId, SystemClock.elapsedRealtime()) }
        runtimeSeq = 1
        host.displayProjector.resetTurn()
        runtimeCursor = host.drainRuntimeEventsImpl(runtimeCursor, conversationId)
    }
    citations.clear()
    contentChars = 0
    firstTokenAt = null
    reasoningStartedAt = null
    reasoningEndedAt = null
    serverTitle = null
    if (!extended) {
        host.patch(replyId) { message ->
            message.copy(timeline = host.plainTimelineImpl(research, "", "", citations, null, null))
        }
    }
}

internal suspend fun StreamTurn.streamAttempt(textOnly: Boolean) {
    fun pushEvent(event: StreamEvent, now: Long) {
        if (!runtimeTurnReady) return
        val delta = event.toStreamDelta() ?: return
        val ack = runCatching {
            host.conversationRuntime.pushStream(turnId, runtimeSeq, now, listOf(delta))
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
        host.patch(replyId) {
            it.copy(reasoningDone = true, reasoningSeconds = ms?.let(::thinkingSeconds) ?: prefix?.reasoningSeconds)
        }
    }

    fun noteThinking() {
        if (reasoningStartedAt == null && reasoningEndedAt == null) {
            reasoningStartedAt = SystemClock.elapsedRealtime()
        }
    }

    fun sendError(event: StreamEvent.Error): String {
        val hint = com.simplechat.app.net.providerHintRes(event.rawMessage ?: event.message)
        android.util.Log.w("SimpleChat/Send", "protocol=${host.apiStyle} http=${event.code} category=${Res.nameOrNull(hint)} retryable=${event.retryable}")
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
        host.repository.markImageGeneration(replyId, request)
        host.patch(replyId) { it.copy(imageGeneration = true, imageRequest = request) }
        Diagnostics.log("IMG", "request adapter=${request.adapter} references=${imageReferences.size}")
        val result = host.executeImageRequestImpl(request, route, imageReferences)
        scope.ensureActive()
        val attachment = host.repository.attachGeneratedImage(replyId, result.bytes)
        generatedImageAttached = true
        host.patch(replyId) { it.copy(attachments = listOf(attachment), imageGeneration = true) }
        Diagnostics.log("IMG", "attached")
    }

    fun searchSwitchFlippedBeforeBody(): Boolean = shouldRestartForSearchSwitch(
        startedEnabled = switchBaseline,
        currentEnabled = host.liveSearchSwitchImpl(route.activeApiProfileId),
        canSearch = searchRoute != AgentSearchRoute.UNAVAILABLE,
        bodyCommitted = bodyCommitted,
        toolCalled = activeHistory?.transcript?.events?.any {
            it.kind == com.simplechat.app.net.AgentTranscriptKind.TOOL_CALL
        } == true,
    )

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
                    runtimeCursor = host.drainRuntimeEventsImpl(runtimeCursor, conversationId)
                    preImageContent += host.currentDisplayImpl(replyId)?.content.orEmpty()
                    preImageTextBlocks += host.currentDisplayImpl(replyId)?.timeline?.count { it is ReplyBlock.Text } ?: 0
                    host.patch(replyId) { message ->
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
            recentTurns = host.messages.filter { it.role == MessageRole.USER && it.id != latestUser?.id }
                .takeLast(3).map { "user" to it.content.take(700) }) { blocks ->
            runtimeCursor = host.drainRuntimeEventsImpl(runtimeCursor, conversationId)
            val added = blocks.drop(research.blocks.size)
            research = research.copy(blocks = blocks)
            if (extended && runtimeTurnReady && added.isNotEmpty()) {
                runCatching { host.conversationRuntime.appendTurnBlocks(turnId, encodeReplyBlocks(added), SystemClock.elapsedRealtime()) }
                host.patch(replyId) { it.copy(timeline = it.timeline + added) }
            } else {
                host.patch(replyId) { message ->
                    message.copy(timeline = host.plainTimelineImpl(research, message.reasoning.orEmpty(), message.content, citations, reasoningStartedAt, reasoningEndedAt))
                }
            }
        }
    } else null
    val nativeQueries = mutableSetOf<String>()
    val pageUrls = toolPolicy.readablePageUrls
    /*
     * G14: per-result char cap from the shared Rust `toolTurnBudget` op for the
     * current round. The agent loop's turnBudget callback updates it at the start
     * of each round; before the first round / unknown windows it stays at the
     * legacy 12000-char cap. Native Flash lookups also respect the tighter cap.
     */
    var liveToolResultCharBudget = DefaultToolResultCharBudget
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
            val headers = routeProvider.headersFor(host.openCodeSessionId)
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
                host.chatApi.streamMessage(baseUrl, route.apiKey, lookupRequest, extraHeaders = headers,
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
                runtimeCursor = host.drainRuntimeEventsImpl(runtimeCursor, conversationId)
                research = research.copy(blocks = research.blocks + blocks)
                if (extended && runtimeTurnReady) {
                    runCatching { host.conversationRuntime.appendTurnBlocks(turnId, encodeReplyBlocks(blocks), SystemClock.elapsedRealtime()) }
                    host.patch(replyId) { it.copy(timeline = it.timeline + blocks) }
                } else {
                    host.patch(replyId) { message ->
                        message.copy(timeline = host.plainTimelineImpl(research, message.reasoning.orEmpty(), message.content, citations, reasoningStartedAt, reasoningEndedAt))
                    }
                }
            }
            if (completed == true && !lookupFailed && fetch &&
                blocks.filterIsInstance<ReplyBlock.FetchResult>().any { !it.failed } && lookupSummary.snapshot.content.isNotBlank()) {
                AgentToolOutcome.success(lookupSummary.snapshot.content.take(minOf(4000, liveToolResultCharBudget)) + "\nSource: $input")
            } else if (!fetch && completed == true && !lookupFailed && com.simplechat.app.net.hasSuccessfulWebSearch(blocks)) {
                val sources = blocks.filterIsInstance<ReplyBlock.SearchResult>().flatMap { it.results }
                    .distinctBy { it.url }.take(12)
                AgentToolOutcome.success(lookupSummary.snapshot.content.take(minOf(4000, liveToolResultCharBudget)) + "\nSources:\n" + sources.joinToString("\n") {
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
        val url = com.simplechat.core.publicUrl(raw)?.takeIf { it in pageUrls }
        if (url == null) AgentToolOutcome(AgentToolStatus.BLOCKED, "Only public URLs supplied in the current request can be read.")
        else lookupThroughFlash(url, fetch = true)
    } else null
    // 与统计侧共用同一份工具政策；只在每轮读取实时开关和本次是否 textOnly。
    fun runtimeState(): AgentRuntimeState = toolPolicy.runtimeState(host.liveSearchSwitchImpl(route.activeApiProfileId), textOnly)
    /*
     * G14: in-turn tool budget. `contextStats.usedTokens` is the prompt estimate
     * before this turn; `liveToolHistoryTokens(history)` is the tool history
     * accumulated inside this turn. Rust decides whether another round may
     * still offer tools (10% window reserve) and the per-result character cap
     * (`resultCharBudget`, 2000..12000) — iOS uses the same toolPolicyPlan op.
     */
    val toolBudgetWindowTokens = host.contextStats.windowTokens
    val toolBudgetBaseTokens = host.contextStats.usedTokens
    val turnBudget: (WebToolHistory) -> ToolTurnBudget = { history ->
        toolTurnBudget(
            windowTokens = toolBudgetWindowTokens,
            usedTokens = toolBudgetBaseTokens,
            liveToolHistoryTokens = liveToolHistoryTokens(history),
        ).also { liveToolResultCharBudget = it.resultCharBudget }
    }
    fun resolveSearchAnswerFailure() {
        discardStaleSearchAnswer()
        failure = Res.get(R.string.search_answer_unresolved)
    }
    /*
     * 记忆检索有约 1s 的预算（扫描 + 载入），放在发送链路上就是首 token 前的串行等待。
     * 打字停手时已经预取过同一句话，就直接用那份；否则现算。
     *
     * 预取只是缓存：发送时要用**此刻**的门控（契约 ∧ 全局 ∧ 会话 ∧ 上限）重新判定，
     * 否则“预取后关掉会话/全局记忆再发送”仍会把旧记忆塞进请求。判定与界面、现取路径
     * 共用 [crossChatMemoryAllowed]；本轮内多次尝试复用第一次的结果（请求稳定）。
     */
    val memoryText = memorySnapshot ?: run {
        val memoryAllowed = crossChatMemoryAllowed(
            globalEnabled = route.crossChatMemory,
            conversationEnabled = if (host.currentConversationId == conversationId) host.conversationMemoryEnabled else true,
            contract = memoryContractOf(host.agentSession, host.agentSessionInvalid),
            limit = route.crossChatMemoryLimit,
        )
        val prefetched = if (memoryAllowed) host.prefetchedMemoryImpl(conversationId, latestQuestion) else null
        val text = when (memoryInjectionPlan(memoryAllowed, prefetched != null)) {
            MemoryInjectionPlan.SKIP -> ""
            MemoryInjectionPlan.USE_PREFETCHED -> prefetched.orEmpty()
            MemoryInjectionPlan.RETRIEVE -> host.crossChatMemoryForImpl(route, conversationId, latestQuestion)
        }
        text.also { memorySnapshot = it }
    }
    host.contextUsageTracker.recordInjectedMemory(generation, conversationId, latestUser?.id, memoryText)
    /*
     * G10: replay the memory saved for earlier user messages so their content stays
     * identical across turns (the previous exchange remains in the prompt-cache
     * prefix). The latest user always takes the current memoryText; after this
     * turn it is persisted for replay once it becomes historical.
     */
    val memoryHistory = host.memoryReplayHistoryImpl(conversationId)
    host.rememberInjectedMemoryImpl(conversationId, latestUser?.id, memoryText)
    if (extended) {
        val request = host.buildAnthropicRequestNowImpl(
            prefix, headContext, route, options, searchRoute == AgentSearchRoute.FLASH_NATIVE && !textOnly, textOnly, memoryText,
            today = turnDate,
            generateImageTool = imageToolEnabled && !textOnly,
            visualFollowUp = visualFollowUp,
            memoryHistory = memoryHistory,
        )
        val hasAttachments = !textOnly && request.messages.any {
            it.role == "user" && it.content is kotlinx.serialization.json.JsonArray
        }
        agentLoop(
            webSession, selectedApiStyle, runImageTool, searchThroughFlash, fetchThroughFlash,
            runtime = ::runtimeState, onSearchAnswerRetry = { discardStaleSearchAnswer() },
            onSearchAnswerUnresolved = ::resolveSearchAnswerFailure, observe = ::agentLog,
            turnBudget = turnBudget,
        ) { history, offer, _ ->
            activeHistory = history
            host.contextUsageTracker.recordLiveToolHistory(generation, liveToolHistoryTokens(history))
            val prepared = history.anthropic(request, offer, fetch = history.requestState.webFetchEnabled,
                search = history.requestState.clientSearchEnabled)
            // 主请求恒不请求内联 title（requestTitle=false），title 字段不会再出现。
            optionalFieldsSent = prepared.tools.isNotEmpty() || hasAttachments
            agentLog(history.round, "wire tools=${prepared.tools.joinToString(",") { it.name }} choice=-")
            agentTranscript = history.transcript
            imageCallHandled = imageCallHandled || history.imageHandled
            host.chatApi.streamMessage(
            baseUrl = route.baseUrl.ifBlank { routeProvider.defaultBaseUrl },
            apiKey = route.apiKey,
            request = prepared,
            extraHeaders = routeProvider.headersFor(host.openCodeSessionId) +
                if (!textOnly && route.supportsFileReferences && (route.filesApi.enabled || host.messages.any { message -> message.attachments.any { it.fileId != null } }))
                    mapOf("anthropic-beta" to "files-api-2025-04-14") else emptyMap(),
            contextWindow = options.model.contextWindow,
            extraInputTokens = host.outgoingAttachmentBudgetTokensImpl(),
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
                    host.recordUsageImpl(event)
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
        val baseRuntime = runtimeState()
        val toolsWouldBeOffered = !textOnly && baseRuntime.mayOfferTools()
        val outgoing = host.buildRequestMessagesImpl(
            headContext, route, options, textOnly, memoryText, visualFollowUp,
            apiStyle = selectedApiStyle,
            toolsWouldBeOffered = toolsWouldBeOffered,
            memoryHistory = memoryHistory,
        )
        /*
         * G4 (OpenAI Chat Completions + tools + thinking) lives in Rust
         * `prompt_assembly::plan`: it extracted replayable reasoning from the
         * sendable assistant history, attached `reasoningContent` only when replay
         * is safe, and returned `toolsDisabled` when any sendable assistant lacks
         * reasoning. The host only honors the guard (banner + no tools this turn).
         */
        if (outgoing.g4ToolsDisabled) {
            host.banner = Res.get(R.string.openai_tools_disabled_missing_reasoning)
        }
        // Disabling every capability makes the harness offer no tools for all
        // rounds of this turn (including route-native tools); the next turn
        // re-evaluates the guard from history again.
        val loopRuntime: () -> AgentRuntimeState = if (outgoing.g4ToolsDisabled) {
            { AgentRuntimeState() }
        } else {
            { runtimeState() }
        }
        /*
         * 时间上下文：本轮只取一次，Agent 的多次请求复用同一份（docs/43 §53.6.1）。
         * 它只走**尾部**注记 —— 关闭时间感知时退回日期锚点，仍然不进头部。
         */
        val timeNote = host.turnTailNoteImpl(today = turnDate)
        val builtInFlash = route.officialFlash && !textOnly
        val readLink = builtInFlash && HttpLink.containsMatchIn(latestQuestion)
        val search = builtInFlash && searchRoute == AgentSearchRoute.FLASH_NATIVE
        val openAiSearch = !textOnly && searchRoute == AgentSearchRoute.RESPONSES_NATIVE
        val hasAttachments = !textOnly && outgoing.messages.any { it.content is kotlinx.serialization.json.JsonArray }
        agentLoop(
            webSession, selectedApiStyle, runImageTool, searchThroughFlash, fetchThroughFlash,
            runtime = loopRuntime, onSearchAnswerRetry = { discardStaleSearchAnswer() },
            onSearchAnswerUnresolved = ::resolveSearchAnswerFailure, observe = ::agentLog,
            turnBudget = turnBudget,
        ) { history, offer, onOutput ->
            activeHistory = history
            host.contextUsageTracker.recordLiveToolHistory(generation, liveToolHistoryTokens(history))
            agentTranscript = history.transcript
            imageCallHandled = imageCallHandled || history.imageHandled
            host.chatApi.streamChat(
            apiStyle = selectedApiStyle,
            baseUrl = route.baseUrl.ifBlank { routeProvider.defaultBaseUrl },
            apiKey = route.apiKey,
            model = options.model,
            messages = outgoing.messages + history.chat,
            turnContextNote = timeNote,
            independentWeb = offer,
            independentFetch = history.requestState.webFetchEnabled,
            independentSearch = history.requestState.clientSearchEnabled,
            agentStateInstruction = history.runtimeInstruction,
            automaticWebSearchAllowed = history.requestState.automaticSearchEnabled,
            onRequestMetadata = { tools, choice ->
                // 主请求不再携带内联 `title` 扩展；标题在首轮收尾后本地生成（docs/TITLE-GENERATION.md）。
                optionalFieldsSent = tools.isNotEmpty() || hasAttachments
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
            generateImageTool = history.imageOffered,
            thinkingEnabled = options.thinkingEnabled,
            reasoningEffort = options.reasoningEffort,
            maxTokens = options.maxTokens,
            temperature = options.temperature.toDouble(),
            topP = options.topP.toDouble(),
            extraHeaders = routeProvider.headersFor(host.openCodeSessionId),
            extraInputTokens = host.outgoingAttachmentBudgetTokensImpl(),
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
                    host.recordUsageImpl(event)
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
