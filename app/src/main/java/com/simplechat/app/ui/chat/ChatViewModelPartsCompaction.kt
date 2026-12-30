package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.lifecycle.viewModelScope
import com.simplechat.app.R
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.CompactionCheckpoint
import com.simplechat.app.data.compactionFingerprint
import kotlinx.coroutines.Dispatchers
import com.simplechat.app.data.Res
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.data.userMessage
import com.simplechat.app.db.CompactionEntity
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ModelInfo
import com.simplechat.app.net.headersFor
import com.simplechat.app.net.serverErrorText
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ChatViewModel 的「上下文压缩」编排实现（internal 扩展函数；公开入口见 ChatViewModel.kt）。

// ── 上下文压缩 ────────────────────────────────────────

internal fun ChatViewModel.compactContextImpl() {
    compactContextImpl(CompactionDetailLevel.BALANCED)
}

internal fun ChatViewModel.compactContextImpl(detail: CompactionDetailLevel) {
    startCompactionImpl(detail, automatic = false)
}

internal fun ChatViewModel.startCompactionImpl(detail: CompactionDetailLevel, automatic: Boolean) {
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
            compactHistoryImpl(conversationId, model, baseUrl, apiKey, headers, selectedApiStyle, detail = detail)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            val noNewHistory = (error as? com.simplechat.app.data.AppTextException)?.text?.resId in
                setOf(R.string.compact_no_new_history, R.string.compact_too_few)
            if (currentConversationId == conversationId && !(automatic && noNewHistory)) {
                banner = compactionErrorTextImpl(error)
            }
        } finally {
            if (!compacting && currentConversationId == conversationId) compactJob = null
        }
    }
}

internal suspend fun ChatViewModel.compactHistoryImpl(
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
                    } + outgoingToolHistoryTokens(candidates, toolHistoryModelIdImpl())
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
                    executeCompactionSummaryRequestImpl(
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
                    executeCompactionSummaryRequestImpl(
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

internal fun ChatViewModel.compactionErrorTextImpl(error: Exception): String {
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

internal fun ChatViewModel.clearCompactionImpl() {
    val active = activeCompaction ?: return
    val path = messages.toList()
    cancelCompactionImpl()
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
internal suspend fun ChatViewModel.invalidateCompactionCoveringImpl(conversationId: String, messageId: String) {
    val path = messages.toList()
    val stale = repository.getCompactions(conversationId)
        .filter { compactionInvalidatedByEdit(path, it, messageId) }
    if (stale.isEmpty()) return
    stale.forEach { repository.deleteCompaction(it.id) }
    if (compaction?.let { active -> stale.any { it.id == active.id } } == true) compaction = null
    runCatching { repository.deleteCompactionCheckpoint(conversationId) }
        .onFailure { android.util.Log.w("SimpleChat/Compaction", "Stale checkpoint could not be deleted") }
}

internal fun ChatViewModel.updateCompactionSummaryImpl(text: String) {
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
    cancelCompactionImpl()
    val updated = active.copy(summary = edited, updatedAt = System.currentTimeMillis())
    compaction = updated
    viewModelScope.launch { repository.saveCompaction(updated) }
}

internal fun ChatViewModel.cancelCompactionImpl() {
    if (compacting) autoCompactArmed = false
    compactGeneration++
    compactJob?.cancel()
    compactJob = null
    compacting = false
    compactionStatus = null
}
