package com.simplechat.app.ui.chat

import com.simplechat.core.ConversationRuntime
import com.simplechat.core.TurnOutcome
import com.simplechat.core.TurnRequest
import com.simplechat.core.TurnSeed
import com.simplechat.app.data.Diagnostics
import com.simplechat.app.data.userMessage
import com.simplechat.app.net.ReplyBlock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

// ChatViewModel 的「ConversationRuntime 接入：回合开始 / 事件拉取 / 重开恢复」实现（internal 扩展函数；由流式实现调用）。

/**
 * 思考耗时 → 展示用秒数。
 *
 * 四舍五入，再兜底到 1：直接截断会把 0.9 秒的思考显示成「0 秒」，
 * 看着像计时坏了。
 *
 * `internal` 是为了能单测 —— 取整边界是最容易写错、又最不容易被发现的地方。
 */
internal fun thinkingSeconds(ms: Long): Long = ((ms + 500) / 1000).coerceAtLeast(1)

/** 只替换目标那一条，其余列表项保持引用不变 —— 避免整列表重组。 */
internal inline fun ChatViewModel.patch(id: String, transform: (UiMessage) -> UiMessage) {
    val index = messages.indexOfLast { it.id == id }
    if (index >= 0) chatMessages.replace(id, transform(messages[index]))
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
internal fun ChatViewModel.beginRuntimeTurnImpl(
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
internal fun ChatViewModel.drainRuntimeEventsImpl(cursor: Long, conversationId: String): Long {
    var current = cursor
    while (true) {
        val batch = conversationRuntime.pollEvents(current, 256)
        if (batch.events.isEmpty()) {
            current = batch.nextCursor
            break
        }
        for (event in batch.events) {
            if (displayProjector.apply(event)) resyncFromRuntimeImpl(conversationId)
        }
        current = batch.nextCursor
    }
    return current
}

/** Re-read the canonical messages window after a `Resync` event. */
internal fun ChatViewModel.resyncFromRuntimeImpl(conversationId: String) {
    val window = runCatching { conversationRuntime.messages(conversationId, 0, 100_000) }.getOrNull() ?: return
    displayProjector.applyWindow(window.messages)
}

internal fun ChatViewModel.currentDisplayImpl(id: String): UiMessage? = messages.lastOrNull { it.id == id }

/** Plain OpenAI / Responses-channel timeline: research blocks + thinking + answer with citations. */
internal fun ChatViewModel.plainTimelineImpl(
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
internal suspend fun ChatViewModel.recoverDanglingTurnImpl(conversationId: String, path: List<UiMessage>): List<UiMessage> {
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
