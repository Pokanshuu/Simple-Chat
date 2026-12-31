package com.simplechat.app.ui.chat

import android.os.SystemClock
import com.simplechat.app.R
import com.simplechat.core.TurnOutcome
import com.simplechat.app.data.BackgroundGeneration
import com.simplechat.app.data.Diagnostics
import kotlinx.coroutines.Dispatchers
import com.simplechat.app.data.Res
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.SEARCH_CONTRADICTION_STOP_REASON
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

// ChatViewModel 流式回合的「收尾提交 / 持久化 / 标题与流式态清理」实现（internal 扩展函数，StreamTurn 的成员扩展）。

internal suspend fun StreamTurn.finalizeTurn() {
    val finishedAt = SystemClock.elapsedRealtime()
    agentTranscript?.let { transcript ->
        val calls = transcript.events.count { it.kind == com.simplechat.app.net.AgentTranscriptKind.TOOL_CALL }
        val results = transcript.events.count { it.kind == com.simplechat.app.net.AgentTranscriptKind.TOOL_RESULT }
        Diagnostics.log("AGENT", "turn=$turnId attempt=$agentAttempt events=${transcript.events.size} calls=$calls results=$results")
    }
    // 把流式期间尚未拉取的事件补齐再判断"无内容"。
    runtimeCursor = host.drainRuntimeEventsImpl(runtimeCursor, conversationId)
    if (reasoningStartedAt != null && reasoningEndedAt == null) reasoningEndedAt = finishedAt

    /*
     * 这里**不做任何"审核/撤回"处理**。
     *
     * 客户端只负责一件事：服务端发来什么就显示什么、存什么。`stop_reason` 原样记进
     * 数据库（`stopReason`），不据此删改内容 —— 早先按 Anthropic 文档的
     * "refusal 时丢弃已下发内容"做过一次，结果是一段已经写完的回复在收尾瞬间被吞掉，
     * 用户看到的只有"写完了，然后没了"。那是数据丢失，客户端没有理由替服务端做这件事。
     */
    val preFinish = host.currentDisplayImpl(replyId)
    if (failure == null && !cancelled && generation == host.streamGeneration &&
        !pendingImageTool && !generatedImageAttached && !imageToolFailed &&
        localAnswer == null && preFinish?.content.isNullOrBlank()
    ) {
        Diagnostics.log("CHAT", "model stream ended without answer stop=${preFinish?.stopReason}")
        failure = Res.get(R.string.error_no_content)
    }

    // 收尾：把 runtime turn 提交为完整快照（取消/失败时提交已收到的部分内容）。
    val outcomeCancelled = cancelled || generation != host.streamGeneration
    val runtimeOutcome: TurnOutcome = when {
        outcomeCancelled -> TurnOutcome.Cancelled
        failure != null -> TurnOutcome.Failed(failure!!)
        else -> TurnOutcome.Completed
    }
    val summary = if (runtimeTurnReady) {
        runCatching { host.conversationRuntime.finishTurn(turnId, runtimeOutcome, finishedAt) }.getOrNull()
    } else null
    if (host.activeRuntimeTurnId == turnId) host.activeRuntimeTurnId = null
    runtimeCursor = host.drainRuntimeEventsImpl(runtimeCursor, conversationId)
    val committed = summary?.snapshot ?: host.currentDisplayImpl(replyId)?.toRuntimeSnapshot()

    var contentText = committed?.content ?: ""
    var reasoningText = committed?.reasoning.orEmpty()
    var timeline: List<ReplyBlock> = if (extended) {
        committed?.timelineJson?.let(::decodeReplyBlocks)
            ?: host.plainTimelineImpl(research, reasoningText, contentText, citations, reasoningStartedAt, reasoningEndedAt)
    } else {
        host.plainTimelineImpl(research, reasoningText, contentText, citations, reasoningStartedAt, reasoningEndedAt)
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
    var stopReason = committed?.stopReason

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
        // 这是本地守卫提示，不是模型回答：标记后历史投影会把它从上下文剔除，
        // 避免下一轮模型把「本轮已成功联网搜索…没有显示这段回答」当成自己说过的话。
        stopReason = SEARCH_CONTRADICTION_STOP_REASON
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

    host.patch(replyId) {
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
                host.repository.finishMessage(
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
                    tokensIn = host.lastUsage?.promptTokens?.takeIf { it > 0 },
                    tokensOut = host.lastUsage?.completionTokens?.takeIf { it > 0 },
                    cacheHitTokens = host.lastUsage?.cacheHitTokens,
                    directImageRequest = directImageRequest,
                )
                host.repository.touchConversation(conversationId)
            }
        }.onFailure { error ->
            android.util.Log.e("SimpleChat/Save", "Reply persistence failed: ${error.javaClass.simpleName}")
            Diagnostics.e("SAVE", "reply persistence failed", error)
            if (conversationId == host.currentConversationId) {
                host.banner = Res.get(R.string.reply_save_failed)
                host.patch(replyId) { it.copy(status = MessageStatus.ERROR, errorMessage = Res.get(R.string.reply_save_failed)) }
            }
        }.isSuccess
    }

    /*
     * 把这轮的用量写回内存里那条消息：落库的已是最新值，但界面统计读的是
     * 内存列表 —— 不补这一下，「本会话消耗」要等重新打开会话才会更新。
     */
    if (persisted && conversationId == host.currentConversationId) {
        host.patch(replyId) { message ->
            message.copy(
                tokensIn = host.lastUsage?.promptTokens?.takeIf { it > 0 },
                tokensOut = host.lastUsage?.completionTokens?.takeIf { it > 0 },
                cacheHitTokens = host.lastUsage?.cacheHitTokens,
            )
        }
    }

    /*
     * 兼容旧响应：若服务端仍在流里给了标题（`title` 事件 / 旧 committed 快照），
     * 直接采用并落库。新请求已**不再**请求官方内联 title（主请求 `requestTitle=false`，
     * 见 docs/TITLE-GENERATION.md）；正常情况下这里为空，由下面的本地生成兜底。
     */
    val title = (serverTitle ?: committed?.title)?.trim()
    if (!title.isNullOrEmpty()) {
        withContext(NonCancellable) {
            runCatching { host.repository.renameConversation(conversationId, title) }
        }
    }

    /*
     * 失败**不再重复弹 banner**：
     *
     * 错误已经写在这条回复的 `errorMessage` 上（消息里那行红字 + 重试按钮），
     * 再弹一条一模一样的 banner 只是噪声 —— v1.1.3 之前的截图里同一个
     * `stream was reset` 就是上下各显示一次。banner 只留给"与某条消息无关"的
     * 全局提示（未配置 Key、压缩失败等）。
     */
    if (generation == host.streamGeneration) {
        host.isStreaming = false
        host.streamJob = null
        host.contextUsageTracker.settle(generation)
        // 生成结束：前台服务退回普通优先级，通知随之消失
        BackgroundGeneration.sync(false)
        if (persisted && status == MessageStatus.DONE && conversationId == host.currentConversationId) {
            host.replyCompletions.tryEmit(CompletedReply(conversationId, replyId))
        }
    }

    /*
     * 首轮回复落地后，用**当前对话模型**按当前协议给会话静默起个标题
     * （不再挑 flash 档，也不再依赖官方内联 title 扩展，见 docs/TITLE-GENERATION.md）。
     *
     * 刻意放在这里而不是"发出去就生成"：拿到回复才知道这段在聊什么，
     * 只根据提问猜出来的标题经常跑偏。
     *
     * 旧服务端响应若已给了标题（[serverTitle]），就不再自己发一轮请求。
     */
    if (!pendingImageTool && generation == host.streamGeneration && conversationId == host.currentConversationId && status == MessageStatus.DONE && title.isNullOrEmpty()) {
        host.maybeGenerateTitleImpl(conversationId)
    }
}
