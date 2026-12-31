package com.simplechat.app.ui.chat

import androidx.lifecycle.viewModelScope
import com.simplechat.app.R
import com.simplechat.app.data.BackgroundGeneration
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.Res
import com.simplechat.app.data.derivedTitle
import com.simplechat.app.data.userMessage
import com.simplechat.app.db.MessageDeletionScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// ChatViewModel 的「消息操作：重试 / 重新生成 / 续写 / 编辑 / 删除 / 变体 / 导出 / 草稿 / 记忆预取」实现（internal 扩展函数；公开入口见 ChatViewModel.kt）。

// ── 消息操作：重新生成 / 重试 / 编辑 / 删除 / 切版本 ──────────

internal data class MemoryPrefetch(val conversationId: String, val query: String, val text: String)

internal fun ChatViewModel.retryMessageImpl(target: UiMessage, omitAttachmentsAndTools: Boolean = false) {
    if (isStreaming || switching || target.role != MessageRole.ASSISTANT) return
    if ((target.imageGeneration || target.imageRequest != null) && !omitAttachmentsAndTools) { regenerateImpl(target); return }
    val conversationId = currentConversationId ?: return
    viewModelScope.launch {
        if (!sendMutex.tryLock()) return@launch
        try {
            if (conversationId != currentConversationId || isStreaming || switching) return@launch
            /*
             * 重试是**原地**重来：boundary 不会掉出路径，摘要却描述的是旧回复。
             * 不先失效的话，这一轮会带着旧摘要、却根本不发被重试的那条消息。
             */
            invalidateCompactionCoveringImpl(conversationId, target.id)
            repository.resetForRetry(target.id, settings.model.id)
            // 同 id 重来：上一轮的手动展开状态不能继承到新一轮。
            clearThinkingOverrideImpl(target.id)
            reloadPathImpl(conversationId)
            startStreamImpl(conversationId, target.id, omitAttachmentsAndTools = omitAttachmentsAndTools)
        } finally {
            sendMutex.unlock()
        }
    }
}

internal fun ChatViewModel.regenerateImpl(target: UiMessage) {
    if (target.imageGeneration || target.imageRequest != null) {
        val parent = messages.firstOrNull { it.id == target.parentId && it.role == MessageRole.USER } ?: return
        val request = target.imageRequest
        val referenceSource = request?.referenceMessageId?.let { id -> messages.firstOrNull { it.id == id } }
        generateImageImpl(request?.prompt ?: parent.content, retryParentId = parent.id,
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
    if (compacting) cancelCompactionImpl()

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
            reloadPathImpl(conversationId)
            startStreamImpl(conversationId, fresh.id)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            banner = Res.get(R.string.error_send_failed, error.userMessage())
        } finally {
            sendMutex.unlock()
        }
    }
}

internal fun ChatViewModel.continueMessageImpl(target: UiMessage) {
    if (target.imageGeneration || isStreaming || !supportsContinuation) return
    val conversationId = currentConversationId ?: return
    val index = messages.indexOfFirst { it.id == target.id }
    if (index < 0) return
    if (!canContinueReply(target, isLastOnPath = index == messages.lastIndex)) return
    if (compacting) cancelCompactionImpl()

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
            startStreamImpl(conversationId, target.id, prefix = current)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            banner = Res.get(R.string.error_send_failed, error.userMessage())
        } finally {
            sendMutex.unlock()
        }
    }
}

internal fun ChatViewModel.editMessageImpl(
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
    if (compacting) cancelCompactionImpl()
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
            invalidateCompactionCoveringImpl(conversationId, target.id)
            repository.editMessageInPlace(
                id = target.id,
                content = text,
                attachments = kept,
                timeline = finalTimeline,
                reasoning = finalReasoning,
            )
            if (generation != switchGeneration || conversationId != currentConversationId) return@launch
            onPersisted()
            reloadPathImpl(conversationId)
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

        reloadPathImpl(conversationId)
        // 新回复永远从空思维链开始：AI 续写的旧链挂在上一行修改后的 AI 版本上；用户编辑不沿用旧链。
        startStreamImpl(conversationId, replyId)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            banner = Res.get(R.string.error_send_failed, error.userMessage())
        } finally { sendMutex.unlock() }
    }
}

internal suspend fun ChatViewModel.exportCurrentConversationImpl(): String? =
    currentConversationId?.let { repository.exportConversation(it) }

internal suspend fun ChatViewModel.exportCurrentConversationMarkdownImpl(): String? =
    currentConversationId?.let { repository.exportConversationMarkdown(it) }

internal suspend fun ChatViewModel.exportConversationFileImpl(file: java.io.File, conversationId: String, markdown: Boolean) {
    if (markdown) repository.exportMarkdown(file, conversationId)
    else repository.exportBackup(file, onlyConversation = conversationId)
}

// ── 未发送的输入草稿 ──────────────────────────────────

internal suspend fun ChatViewModel.loadDraftImpl(key: String): String? = repository.findDraft(key)

internal suspend fun ChatViewModel.saveDraftImpl(key: String, text: String) {
    repository.saveDraft(key, text)
    scheduleMemoryPrefetchImpl(key, text)
}

/**
 * 预取跨对话记忆。
 *
 * 检索本身有约 1s 的预算（扫描 + 按会话载入），放在发送链路上就是首 token 前的串行等待；
 * 改到输入停手时算，等于免费。只认"同一会话 + 同一句话"的快照，换会话或改字都会自然失效。
 */
internal fun ChatViewModel.scheduleMemoryPrefetchImpl(conversationId: String, draft: String) {
    val query = draft.trim()
    if (query.isEmpty() || conversationId.isBlank()) return
    // 预取只是提前算，不能绕过准入：契约/全局/会话任一不允许就不做无用检索。
    // 发送时仍会按当时门控再判一次（见 memoryInjectionPlan）。
    val allowed = crossChatMemoryAllowed(
        globalEnabled = stored.crossChatMemory,
        conversationEnabled = if (currentConversationId == conversationId) conversationMemoryEnabled else true,
        contract = memoryContractOf(agentSession, agentSessionInvalid),
        limit = stored.crossChatMemoryLimit,
    )
    if (!allowed) return
    if (memoryPrefetch?.let { it.conversationId == conversationId && it.query == query } == true) return
    memoryPrefetchJob?.cancel()
    memoryPrefetchJob = viewModelScope.launch {
        val route = stored
        val text = runCatching { crossChatMemoryForImpl(route, conversationId, query) }.getOrElse { "" }
        if (text.isNotBlank()) memoryPrefetch = MemoryPrefetch(conversationId, query, text)
    }
}

internal fun ChatViewModel.prefetchedMemoryImpl(conversationId: String, question: String): String? =
    memoryPrefetch
        ?.takeIf { it.conversationId == conversationId && it.query == question.trim() }
        ?.text

internal suspend fun ChatViewModel.clearDraftImpl(key: String) = repository.clearDraft(key)

internal fun ChatViewModel.deleteMessageImpl(
    target: UiMessage,
    scope: MessageDeletionScope = MessageDeletionScope.CURRENT_KEEP_BRANCHES,
    onReplacement: (String?) -> Unit = {},
) {
    mutateMessageHistoryImpl(setOf(target.id), onReplacement = onReplacement) { conversationId ->
        repository.deleteMessages(conversationId, setOf(target.id), scope) to null
    }
}

internal fun ChatViewModel.refreshRestoredMessagesImpl(conversationId: String) {
    if (currentConversationId != conversationId) return
    viewModelScope.launch {
        sendMutex.lock()
        try {
            if (currentConversationId == conversationId && !isStreaming && !switching) reloadPathImpl(conversationId)
        } finally {
            sendMutex.unlock()
        }
    }
}

internal fun ChatViewModel.deleteSelectedVersionsImpl(messageIds: List<String>, onReplacement: (String?) -> Unit = {}) {
    val ids = messageIds.toSet()
    // 提示文案用**真实**移入回收站的行数：一条回复可能有多个生成版本，
    // 勾选数（界面上能看到的那些）不等于真正删掉的行数。
    mutateMessageHistoryImpl(
        ids,
        onReplacement = onReplacement,
        successBanner = { trashed -> Res.get(R.string.share_delete_done, trashed) },
    ) { conversationId ->
        repository.deleteMessageVersions(conversationId, ids) to null
    }
}

internal fun ChatViewModel.mutateMessageHistoryImpl(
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
            if (compacting) cancelCompactionImpl()
            val (trashed, replacementId) = delete(conversationId)
            if (generation != switchGeneration) return@launch
            // 摘要行可能被 deleteMessageVersions 一并删掉；reloadPath 会按新路径重选。
            reloadPathImpl(conversationId) { onReplacement(replacementId) }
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

internal fun ChatViewModel.forkFromImpl(target: UiMessage) {
    if (isStreaming) return
    viewModelScope.launch {
        val newId = repository.forkConversation(target.id) ?: return@launch
        openConversationImpl(newId)
    }
}

internal fun ChatViewModel.switchVariantImpl(target: UiMessage, variantIndex: Int, onReplacement: (String) -> Unit = {}) {
    if (isStreaming || switching) return
    val conversationId = currentConversationId ?: return
    if (variantIndex !in 0 until target.variantCount) return
    val generation = switchGeneration
    viewModelScope.launch {
        if (!sendMutex.tryLock()) return@launch
        try {
            if (generation != switchGeneration || isStreaming || switching || messages.none { it.id == target.id }) return@launch
            if (compacting) cancelCompactionImpl()
            val replacementId = repository.activateVariantAt(conversationId, target.parentId, variantIndex) ?: return@launch
            if (generation != switchGeneration) return@launch
            reloadPathImpl(conversationId) { onReplacement(replacementId) }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            if (generation == switchGeneration) banner = error.userMessage()
        } finally {
            sendMutex.unlock()
        }
    }
}

internal fun ChatViewModel.stopImpl() {
    if (!isStreaming) return
    if (compacting) cancelCompactionImpl()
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

internal fun ChatViewModel.conversationTitleImpl(): String {
    currentConversationTitle?.let { return it }
    val first = messages.firstOrNull { it.role == MessageRole.USER }?.content
    return derivedTitle(first.orEmpty(), Res.get(R.string.conversation_default_title))
}
