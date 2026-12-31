package com.simplechat.app.ui.chat

import android.os.SystemClock
import com.simplechat.app.R
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.Diagnostics
import kotlinx.coroutines.Dispatchers
import com.simplechat.app.data.Res
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ModelInfo
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.simplechat.app.net.diagnosticToken

// ChatViewModel 的「附件整理 / 大小回填 / 跨会话记忆检索」实现（internal 扩展函数；由请求装配调用）。

private const val AttachmentSizeFailureTtlMs = 10 * 60 * 1000L

internal data class AttachmentMetadataTarget(
    val endpoint: String,
    val account: String,
    val fileId: String,
)

/**
 * 构造请求用的附件：**模型不支持图片时把图片摘掉**，只留文本附件。
 *
 * 服务端对非视觉模型直接 400（`messages.N.content.0: images are not supported
 * by this model`），而历史里带图的会话很常见（导入来的、换过模型的、
 * 以前用视觉模型聊过的）。让整条对话因为一张旧图发不出去，代价太大 ——
 * 所以按模型能力过滤，并给一句普通提醒（不是错误）。
 */
internal suspend fun ChatViewModel.outgoingAttachmentsImpl(attachments: List<Attachment>, route: StoredSettings, model: ModelInfo): List<Attachment> {
    if (attachments.isEmpty()) return attachments
    val compatible = if (route.supportsFileReferences) attachments else attachments.mapNotNull { file ->
        when {
            file.fileId == null -> file
            !file.remoteImage && file.data.isNotBlank() -> file.copy(fileId = null, fileEndpoint = null, fileAccount = null)
            file.remoteImage && !model.supportsVision -> { skippedNoVision++; null }
            else -> { skippedUnsupportedFiles++; null }
        }
    }
    compatible.filter { it.fileId != null }.forEach { file ->
        val endpoint = route.filesApi.endpoint(route.baseUrl, route.filesApi.filesPath)
        val chatHost = java.net.URI(route.baseUrl).host
        val fileHost = java.net.URI(endpoint).host
        val account = com.simplechat.app.data.FileApiTextCache.fingerprint(route.filesApi.key(route.apiKey))
        if (file.fileEndpoint != endpoint || chatHost != fileHost || file.fileAccount != account)
            throw com.simplechat.app.data.AppTextException(R.string.service_file_endpoint_mismatch)
    }
    var filtered = compatible
    if (!model.supportsVision) {
        filtered = compatible.filterNot { it.isImage }
        skippedNoVision += compatible.count { it.isImage }
    }
    // 字节读回 + 图片按真实内容校正（格式不收的转码、坏图丢掉）。见 ApiImage
    val (prepared, unreadable) = repository.prepareRequestAttachments(filtered)
    skippedUnreadable += unreadable
    if (stored.showImageSkipNotice) {
        imageSkipNotice = when {
            skippedUnsupportedFiles > 0 -> Res.get(R.string.attachments_skipped_unsupported, skippedUnsupportedFiles)
            skippedUnreadable > 0 -> Res.get(R.string.images_skipped_unreadable, skippedUnreadable)
            skippedNoVision > 0 -> Res.get(R.string.images_skipped_no_vision, skippedNoVision)
            else -> null
        }
    }
    return prepared
}

internal fun ChatViewModel.attachmentMetadataKeyImpl(target: AttachmentMetadataTarget): String =
    "${target.endpoint}\u0000${target.account}\u0000${target.fileId}"

/**
 * 旧附件只存了 `file_id`，没有本地大小。打开会话 / 发送前按端点与账号分组回查元数据，
 * 并发最多 2 个；成功结果永久写回附件 JSON，失败做 10 分钟负缓存。
 *
 * 失败、超时、端点或账号不匹配都只意味着“大小未知”，不能阻塞会话打开，也不能让发送失败。
 */
internal suspend fun ChatViewModel.backfillAttachmentSizesImpl(
    source: List<UiMessage>,
    route: StoredSettings,
    timeoutMillis: Long,
    syncVisible: Boolean = true,
): List<UiMessage> {
    val endpoint = runCatching {
        route.filesApi.endpoint(route.baseUrl, route.filesApi.filesPath)
    }.getOrNull() ?: return source
    val key = runCatching { route.filesApi.key(route.apiKey) }.getOrNull()
        ?.takeIf { it.isNotBlank() } ?: return source
    val account = com.simplechat.app.data.FileApiTextCache.fingerprint(key)
    val targets = source.asSequence()
        .flatMap { message -> message.attachments.asSequence() }
        .filter {
            it.fileId != null &&
                !it.isImage &&
                !it.remoteImage &&
                it.originalBytes <= 0
        }
        .map { AttachmentMetadataTarget(endpoint, account, checkNotNull(it.fileId)) }
        .distinctBy(::attachmentMetadataKeyImpl)
        .toList()
    if (targets.isEmpty()) return source

    val now = SystemClock.elapsedRealtime()
    val pending = targets.filter { target ->
        val key = attachmentMetadataKeyImpl(target)
        attachmentSizeCache[key] == null &&
            (attachmentSizeNegativeUntil[key] ?: 0L) <= now
    }
    if (pending.isNotEmpty()) {
        withTimeoutOrNull(timeoutMillis) {
            coroutineScope {
                pending.chunked(2).forEach { chunk ->
                    chunk.map { target ->
                        async {
                            val result = try {
                                Result.success(
                                    serviceApi.retrieveFile(
                                        endpoint = target.endpoint,
                                        key = key,
                                        fileId = target.fileId,
                                        anthropic = route.resolvedApiStyle == ApiStyle.ANTHROPIC,
                                    )
                                )
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                Result.failure(error)
                            }
                            target to result
                        }
                    }.awaitAll().forEach { (target, result) ->
                        val cacheKey = attachmentMetadataKeyImpl(target)
                        val bytes = result.getOrNull()
                        if (bytes != null) {
                            attachmentSizeCache[cacheKey] = bytes
                            attachmentSizeNegativeUntil.remove(cacheKey)
                        } else {
                            attachmentSizeNegativeUntil[cacheKey] =
                                SystemClock.elapsedRealtime() + AttachmentSizeFailureTtlMs
                            if (result.isFailure) {
                                Diagnostics.log(
                                    "FILES",
                                    "size lookup failed id=${diagnosticToken(target.fileId)} " +
                                        "error=${result.exceptionOrNull()?.javaClass?.simpleName}",
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val sizes = targets.mapNotNull { target ->
        attachmentSizeCache[attachmentMetadataKeyImpl(target)]?.let { attachmentMetadataKeyImpl(target) to it }
    }.toMap()
    if (sizes.isEmpty()) return source

    var changed = 0
    val updated = source.map sourceMap@ { message ->
        var messageChanged = false
        val attachments = message.attachments.map attachmentMap@ { attachment ->
            val fileId = attachment.fileId ?: return@attachmentMap attachment
            val cacheKey = attachmentMetadataKeyImpl(AttachmentMetadataTarget(endpoint, account, fileId))
            val bytes = sizes[cacheKey] ?: return@attachmentMap attachment
            if (bytes == attachment.originalBytes) return@attachmentMap attachment
            messageChanged = true
            attachment.copy(originalBytes = bytes)
        }
        if (!messageChanged) return@sourceMap message
        changed++
        repository.updateMessageAttachments(message.id, attachments)
        if (syncVisible) patch(message.id) { it.copy(attachments = attachments) }
        message.copy(attachments = attachments)
    }
    if (changed > 0) Diagnostics.log("FILES", "size metadata backfilled messages=$changed files=${sizes.size}")
    return updated
}

internal suspend fun ChatViewModel.prepareOutgoingUserImpl(message: UiMessage, route: StoredSettings, model: ModelInfo): UiMessage {
    val (text, attachments) = repository.prepareLongTextForRequest(message.content, message.attachments, route)
    return message.copy(content = text, attachments = outgoingAttachmentsImpl(attachments, route, model))
}

internal fun ChatViewModel.preserveTurnWhenAttachmentsSkippedImpl(original: UiMessage, outgoing: UiMessage): UiMessage =
    if (original.role == MessageRole.USER && original.content.isBlank() && original.attachments.isNotEmpty() &&
        outgoing.attachments.isEmpty()
    ) outgoing.copy(content = Res.get(R.string.prompt_attachments_skipped)) else outgoing

/**
 * 检索历史会话里与本轮提问相关的内容，供 [buildRequestMessages] 前置到用户消息。
 *
 * 准入与界面/预取共用 [crossChatMemoryAllowed]：契约允许（legacy 视为允许）∧
 * 全局 `route.crossChatMemory` ∧ 当前会话 `memoryEnabled` ∧ `limit > 0`。
 * 预取和这里都在“发送/调用时”判定，不信任预取时的旧结论。
 *
 * 检索失败时仍可发送；停止生成时则保留取消信号。
 */
internal suspend fun ChatViewModel.crossChatMemoryForImpl(route: StoredSettings, activeConversationId: String, userContent: String): String {
    val conversationEnabled = if (currentConversationId == activeConversationId) conversationMemoryEnabled else true
    val contract = memoryContractOf(agentSession, agentSessionInvalid)
    if (!crossChatMemoryAllowed(
            globalEnabled = route.crossChatMemory,
            conversationEnabled = conversationEnabled,
            contract = contract,
            limit = route.crossChatMemoryLimit,
        )
    ) {
        Diagnostics.log(
            "MEM",
            "skip(disabled) limit=${route.crossChatMemoryLimit} global=${route.crossChatMemory} " +
                "conversation=$conversationEnabled contract=$contract",
        )
        return ""
    }
    return try {
        withContext(Dispatchers.Default) { retrieveCrossChatMemoryImpl(route, activeConversationId, userContent) }
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (error: Exception) {
        Diagnostics.log("MEM", "skip(retrieval-failed) error=${error.javaClass.simpleName}")
        ""
    }
}

internal suspend fun ChatViewModel.retrieveCrossChatMemoryImpl(
    route: StoredSettings,
    activeConversationId: String,
    userContent: String,
): String {
    if (userContent.isEmpty()) {
        Diagnostics.log("MEM", "skip(empty-query)")
        return ""
    }
    val startedAt = android.os.SystemClock.elapsedRealtime()
    val sessions = repository.memorySessions(
        activeConversationId, CrossChatMemory.MAX_SCAN_SESSIONS, CrossChatMemory.MAX_TITLE_CHARS,
    )
        .map { CrossChatMemory.SessionRef(it.id, it.title, it.updatedAt) }
    if (sessions.isEmpty()) {
        Diagnostics.log("MEM", "skip(no-conversations)")
        return ""
    }
    val result = CrossChatMemory.build(
        query = userContent,
        currentConversationId = activeConversationId,
        limit = route.crossChatMemoryLimit,
        sessions = sessions,
        loadMessages = { id ->
            repository.memoryMessages(id, CrossChatMemory.MAX_DEPTH, CrossChatMemory.MAX_MESSAGES,
                CrossChatMemory.MAX_BODY_CHARS).map { CrossChatMemory.Message(it.role, it.content) }
        },
    )
    val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
    Diagnostics.log(
        "MEM",
        buildString {
            append(if (result.injected) "inject" else "skip(${result.reason})")
            append(" reason=${result.reason}")
            append(" tokens=${result.queryTokens}")
            append(" candidates=${result.candidates}")
            append(" picked=${result.picked}")
            append(" fallback=${result.fallback}")
            append(" chars=${result.text.length}")
            append(" ms=$elapsed")
            append(" sessions=${sessions.size}")
            append(" limit=${route.crossChatMemoryLimit}")
        },
    )
    return result.text
}
