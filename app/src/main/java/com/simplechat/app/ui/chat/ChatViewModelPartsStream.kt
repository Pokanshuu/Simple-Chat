package com.simplechat.app.ui.chat

import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import com.simplechat.app.R
import com.simplechat.core.ConversationRuntime
import com.simplechat.core.TurnOutcome
import com.simplechat.app.data.ApiKey
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.BackgroundGeneration
import com.simplechat.app.data.ImageRequest
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.Diagnostics
import kotlinx.coroutines.Dispatchers
import com.simplechat.app.data.Res
import com.simplechat.app.data.nativeImageAdapter
import com.simplechat.app.data.AgentSessionSnapshot
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.userMessage
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.ServiceApi
import com.simplechat.app.net.headersFor
import java.util.UUID
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.simplechat.app.net.AgentSearchRoute
import com.simplechat.app.net.diagnosticToken
import com.simplechat.app.net.AgentTranscript
import com.simplechat.app.net.agentLoop
import com.simplechat.app.net.ImageGenerationIntent
import com.simplechat.app.net.requestsContextualImageEdit
import com.simplechat.app.net.mentionsRecentGeneratedImage
import kotlinx.coroutines.CoroutineScope

// ChatViewModel 的「流式回合调度」：startStream 入口、StreamTurn 状态持有者与重试驱动（启动/收尾详见 ChatViewModelPartsStreamAttempt.kt / StreamFinalize.kt）。

// ── 流式实现 ──────────────────────────────────────────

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
 * 首 token 之前搜索开关被打开 —— 这次请求作废、按新开关重发一次。
 *
 * 用异常而不是布尔返回值：抛出点在最深的流收集里，只有抛出去才能同时结束这次 HTTP 流。
 */
internal class SearchSwitchFlipped : Exception("search switch changed before the answer started")

internal data class StreamTurnPlan(
    val conversationId: String,
    val replyId: String,
    val prefix: UiMessage?,
    val omitAttachmentsAndTools: Boolean,
    val generation: Long,
    val latestUser: UiMessage?,
    val latestQuestion: String,
    val explicitReference: Boolean,
    val previousImage: UiMessage?,
    val attachedImages: List<Attachment>,
    val toolPolicy: TurnToolPolicy,
    val selectedApiStyle: ApiStyle,
    val baseUrl: String,
    val options: ConversationSettings,
    val routeProvider: ProviderKind,
    val route: StoredSettings,
    val imageIntent: ImageGenerationIntent,
    val inheritedImage: UiMessage?,
    val editReferences: List<Attachment>,
    val discussingImage: Boolean,
    val visualFollowUp: Attachment?,
    val wantsImage: Boolean,
    val nativeImageAdapter: String?,
    val nativeGeminiTurn: Boolean,
    val extended: Boolean,
    val imageToolEnabled: Boolean,
    val searchRoute: AgentSearchRoute,
    val contextualEdit: Boolean,
    val turnId: String,
    val turnDate: java.time.LocalDate,
)

internal fun ChatViewModel.startStreamImpl(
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
        rejectBeforeSendImpl(replyId = replyId, message = Res.get(R.string.error_api_key_chars))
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
        "switch=${liveSearchSwitchImpl(route.activeApiProfileId)}")
    if (imageIntent != ImageGenerationIntent.NONE || discussingImage) {
        Diagnostics.log("IMG", "intent=$imageIntent route=$imageRouteAvailable direct=$nativeGeminiTurn " +
            "tool=$imageToolEnabled references=${editReferences.size} vision=${visualFollowUp != null}")
    }
    val plan = StreamTurnPlan(
        conversationId = conversationId,
        replyId = replyId,
        prefix = prefix,
        omitAttachmentsAndTools = omitAttachmentsAndTools,
        generation = generation,
        latestUser = latestUser,
        latestQuestion = latestQuestion,
        explicitReference = explicitReference,
        previousImage = previousImage,
        attachedImages = attachedImages,
        toolPolicy = toolPolicy,
        selectedApiStyle = selectedApiStyle,
        baseUrl = baseUrl,
        options = options,
        routeProvider = routeProvider,
        route = route,
        imageIntent = imageIntent,
        inheritedImage = inheritedImage,
        editReferences = editReferences,
        discussingImage = discussingImage,
        visualFollowUp = visualFollowUp,
        wantsImage = wantsImage,
        nativeImageAdapter = nativeImageAdapter,
        nativeGeminiTurn = nativeGeminiTurn,
        extended = extended,
        imageToolEnabled = imageToolEnabled,
        searchRoute = searchRoute,
        contextualEdit = contextualEdit,
        turnId = turnId,
        turnDate = turnDate
    )
    val streamHost = this
    streamJob = viewModelScope.launch {
        StreamTurn(streamHost, this, plan).run()
    }
}

internal class StreamTurn(
    val host: ChatViewModel,
    val scope: CoroutineScope,
    plan: StreamTurnPlan,
) {
    // 本轮请求配置（启动前在 startStreamImpl 中固定，见 StreamTurnPlan）。
    val conversationId: String = plan.conversationId
    val replyId: String = plan.replyId
    val prefix: UiMessage? = plan.prefix
    val omitAttachmentsAndTools: Boolean = plan.omitAttachmentsAndTools
    val generation: Long = plan.generation
    val latestUser: UiMessage? = plan.latestUser
    val latestQuestion: String = plan.latestQuestion
    val explicitReference: Boolean = plan.explicitReference
    val previousImage: UiMessage? = plan.previousImage
    val attachedImages: List<Attachment> = plan.attachedImages
    val toolPolicy: TurnToolPolicy = plan.toolPolicy
    val selectedApiStyle: ApiStyle = plan.selectedApiStyle
    val baseUrl: String = plan.baseUrl
    val options: ConversationSettings = plan.options
    val routeProvider: ProviderKind = plan.routeProvider
    val route: StoredSettings = plan.route
    val imageIntent: ImageGenerationIntent = plan.imageIntent
    val inheritedImage: UiMessage? = plan.inheritedImage
    val editReferences: List<Attachment> = plan.editReferences
    val discussingImage: Boolean = plan.discussingImage
    val visualFollowUp: Attachment? = plan.visualFollowUp
    val wantsImage: Boolean = plan.wantsImage
    val nativeImageAdapter: String? = plan.nativeImageAdapter
    val nativeGeminiTurn: Boolean = plan.nativeGeminiTurn
    val extended: Boolean = plan.extended
    val imageToolEnabled: Boolean = plan.imageToolEnabled
    val searchRoute: AgentSearchRoute = plan.searchRoute
    val contextualEdit: Boolean = plan.contextualEdit
    val turnId: String = plan.turnId
    val turnDate: java.time.LocalDate = plan.turnDate

    // 原 startStream 协程体内的可变状态（逐项与原局部变量一一对应，初值不变）。
    var runtimeTurnReady = false
    var runtimeCursor = 0L
    var runtimeSeq = 1L
    var failure: String? = null
    var cancelled = false
    var serverTitle: String? = null
    var startedAt: Long = 0L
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
    var research: com.simplechat.app.net.SearchAugmentation = com.simplechat.app.net.SearchAugmentation()
    val citations: MutableMap<String, com.simplechat.app.net.Citation> = linkedMapOf()
    // Image-tool takeover: text produced before the tool call is removed from the
    // final content/timeline (the runtime snapshot keeps the raw concatenation).
    var preImageContent = ""
    var preImageTextBlocks = 0
    var memorySnapshot: String? = null
    /** 本轮请求开始时的搜索开关。 */
    var switchBaseline = false
    /** 已经吐出可见正文；此后的开关变化不再重发（撤回已显示内容的代价更大）。 */
    var bodyCommitted = false
    /** agentLoop 当前轮次的历史：用来判断是否已经执行过工具调用。 */
    var activeHistory: com.simplechat.app.net.WebToolHistory? = null
    var switchRestarts = 0
    lateinit var eventPump: Job
    lateinit var checkpointLoop: Job

    suspend fun run() {
        try {

        startedAt = SystemClock.elapsedRealtime()

        research = com.simplechat.app.net.SearchAugmentation()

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
            host.beginRuntimeTurnImpl(conversationId, replyId, turnId, prefix, startedAt)
            host.activeRuntimeTurnId = turnId
            runtimeTurnReady = true
            host.displayProjector.resetTurn()
            runtimeCursor = host.drainRuntimeEventsImpl(runtimeCursor, conversationId)
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            failure = error.userMessage()
        }

        // 事件泵：16ms 一帧只拉 runtime 事件并原位追加展示缓冲（不再有 16ms 全量 patch）。
        eventPump = scope.launch {
            while (scope.isActive) {
                delay(EVENT_POLL_INTERVAL_MS)
                runtimeCursor = host.drainRuntimeEventsImpl(runtimeCursor, conversationId)
            }
        }

        // 1.5s checkpoint：内容取自 runtime.checkpoint()，时间线取展示缓冲（delta 投影）。
        checkpointLoop = scope.launch {
            while (scope.isActive) {
                delay(CHECKPOINT_INTERVAL_MS)
                if (!runtimeTurnReady || !host.isStreaming) continue
                val checkpoint = runCatching { host.conversationRuntime.checkpoint(conversationId) }.getOrNull() ?: continue
                val message = checkpoint.messages.lastOrNull { it.id == replyId } ?: continue
                if (message.status != com.simplechat.core.MessageStatus.STREAMING) continue
                // Content/reasoning/timeline come from the display projection so the
                // checkpoint is always self-consistent (e.g. image-tool takeover clears
                // text that the raw runtime message still contains).
                val display = host.currentDisplayImpl(replyId)
                val content = display?.content ?: message.content
                val reasoning = display?.reasoning ?: message.reasoning.ifEmpty { null }
                val timeline = if (extended) {
                    display?.timeline ?: decodeReplyBlocks(message.timelineJson)
                } else {
                    host.plainTimelineImpl(research, reasoning.orEmpty(), content, citations, reasoningStartedAt, reasoningEndedAt)
                }
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching {
                        host.repository.checkpoint(
                            id = replyId,
                            content = content,
                            reasoning = reasoning,
                            timeline = timeline,
                        )
                    }
                }
            }
        }

        switchBaseline = host.liveSearchSwitchImpl(route.activeApiProfileId)

        try {
            sendAttempt(omitAttachmentsAndTools)
            var textOnly = omitAttachmentsAndTools
            if (canDegrade && !textOnly && !wantsImage && canRetryThisTurn()) {
                textOnly = true
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                failure = null
                research = com.simplechat.app.net.SearchAugmentation()
                if (runtimeTurnReady) {
                    runCatching { host.conversationRuntime.resetTurn(turnId, SystemClock.elapsedRealtime()) }
                    runtimeSeq = 1
                    host.displayProjector.resetTurn()
                    runtimeCursor = host.drainRuntimeEventsImpl(runtimeCursor, conversationId)
                }
                citations.clear()
                host.patch(replyId) { it.copy(timeline = emptyList(), content = "", reasoning = null) }
                if (route.showRetrySkipNotice) host.retrySkipNotice = Res.get(R.string.retry_skipped_notice)
                Diagnostics.log("AGENT", "turn=$turnId transition reason=optional_fields_rejected")
                sendAttempt(textOnly)
            }
            val limit = contextRejection
            if (limit != null && canRetryThisTurn()) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val recoveryWindow = minOf(options.model.contextWindow, limit.inputLimit ?: 128_000)
                try {
                    if (host.compactHistoryImpl(conversationId, options.model,
                            route.baseUrl.ifBlank { routeProvider.defaultBaseUrl }, route.apiKey,
                            routeProvider.headersFor(host.openCodeSessionId), selectedApiStyle, recoveryWindow,
                        ) && canRetryThisTurn()
                    ) {
                        failure = null
                        if (route.showRetrySkipNotice) host.retrySkipNotice = Res.get(R.string.context_recovery_applied)
                        Diagnostics.log("AGENT", "turn=$turnId transition reason=context_compacted")
                        sendAttempt(textOnly)
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    failure = listOfNotNull(failure, host.compactionErrorTextImpl(error)).joinToString("\n")
                }
            }
        } catch (t: kotlinx.coroutines.CancellationException) {
            cancelled = true
        } catch (t: Throwable) {
            if (!host.stoppedByUser) {
                val category = (t as? com.simplechat.app.data.AppTextException)?.text?.resId
                val http = (t as? com.simplechat.app.net.ServiceApi.HttpFailure)?.status
                android.util.Log.w("SimpleChat/Send", "protocol=${host.apiStyle} error=${t.javaClass.simpleName} http=$http category=${Res.nameOrNull(category)}")
                failure = t.userMessage()
            }
        } finally {
            eventPump.cancel()
            checkpointLoop.cancel()
            host.contextUsageTracker.clearLiveToolHistory(generation)
        }

        finalizeTurn()

        } catch (fatal: Throwable) {
            if (fatal is kotlinx.coroutines.CancellationException) throw fatal
            // 收尾阶段的意外错误不能吞掉：记录并尽量让界面离开流式态。
            android.util.Log.e("SimpleChat/Send", "Stream finalization failed", fatal)
            Diagnostics.e("CHAT", "stream finalization failed", fatal)
            if (host.activeRuntimeTurnId == turnId) {
                runCatching { host.conversationRuntime.finishTurn(turnId, TurnOutcome.Failed(fatal.userMessage()), SystemClock.elapsedRealtime()) }
                host.activeRuntimeTurnId = null
            }
        } finally {
            if (host.activeRuntimeTurnId == turnId) host.activeRuntimeTurnId = null
        }
    }
}

private suspend fun StreamTurn.sendAttempt(textOnly: Boolean) {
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
        switchBaseline = host.liveSearchSwitchImpl(route.activeApiProfileId)
        bodyCommitted = false
        discardStaleSearchAnswer()
        Diagnostics.log("AGENT", "turn=$turnId transition reason=search_switch_flip")
        sendAttempt(textOnly)
    }
}

private fun StreamTurn.canRetryThisTurn(): Boolean {
    runtimeCursor = host.drainRuntimeEventsImpl(runtimeCursor, conversationId)
    val live = host.currentDisplayImpl(replyId)
    val liveBlank = live == null || (live.content.isBlank() && live.reasoning.isNullOrBlank() &&
        live.timeline.none { it is ReplyBlock.Text || it is ReplyBlock.Thinking })
    return research.blocks.isEmpty() && !pendingImageTool && prefix == null && liveBlank &&
        generation == host.streamGeneration && !host.stoppedByUser
}
