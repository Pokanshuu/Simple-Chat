package com.simplechat.app.ui.chat

import com.simplechat.app.R
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.Diagnostics
import kotlinx.coroutines.Dispatchers
import com.simplechat.app.data.Res
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.MessageContent
import com.simplechat.app.net.ModelInfo
import com.simplechat.app.net.OutMessageDto
import com.simplechat.app.net.StreamEvent
import com.simplechat.app.net.isOfficialDeepSeekEndpoint
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.simplechat.app.net.diagnosticToken

// ChatViewModel 上下文压缩的远程附件/摘要请求实现（internal 扩展函数；由 ChatViewModelPartsCompaction.kt 调用）。

private const val MaxCompactionAttachmentDigestChars = 12_000

/**
 * 远程文档在聊天请求里能通过 `file_id` 被模型读取，但旧压缩路径只拼接文本。
 * 这里先单独把这些文件再次作为 file block 发给当前模型，产出可放入摘要输入的
 * 内容提要；失败时在创建任何 checkpoint 之前终止，原摘要和消息保持不变。
 */
internal suspend fun ChatViewModel.readRemoteAttachmentsForCompactionImpl(
    attachments: List<Attachment>,
    model: ModelInfo,
    baseUrl: String,
    apiKey: String,
    headers: Map<String, String>,
    selectedApiStyle: ApiStyle,
    contextWindow: Int,
): Map<String, String> {
    if (attachments.isEmpty()) return emptyMap()
    val result = linkedMapOf<String, String>()
    var skipped = 0

    attachments.forEachIndexed { index, attachment ->
        val fileId = attachment.fileId ?: return@forEachIndexed
        withContext(Dispatchers.Main) {
            compactionStatus = Res.get(R.string.compact_reading_attachment, index + 1, attachments.size)
        }
        val digest = try {
            summarizeRemoteAttachmentForCompactionImpl(
                attachment = attachment,
                model = model,
                baseUrl = baseUrl,
                apiKey = apiKey,
                headers = headers,
                selectedApiStyle = selectedApiStyle,
                contextWindow = contextWindow,
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            skipped++
            Diagnostics.log(
                "FILES",
                "skip compaction attachment id=${diagnosticToken(fileId)} " +
                    "error=${error.javaClass.simpleName}",
            )
            null
        }
        if (digest.isNullOrBlank()) {
            if (!digest.isNullOrEmpty()) skipped++
            return@forEachIndexed
        }
        result[fileId] = digest
    }
    if (skipped > 0) {
        withContext(Dispatchers.Main) {
            compactionStatus = Res.get(R.string.compact_attachments_skipped, skipped)
        }
    }
    return result
}

internal suspend fun ChatViewModel.summarizeRemoteAttachmentForCompactionImpl(
    attachment: Attachment,
    model: ModelInfo,
    baseUrl: String,
    apiKey: String,
    headers: Map<String, String>,
    selectedApiStyle: ApiStyle,
    contextWindow: Int,
): String {
    val system = Res.get(R.string.prompt_compact_attachment_system)
    val requestText = Res.get(R.string.prompt_compact_attachment_request)
    val maxTokens = minOf(4096, model.maxOutputTokens ?: 4096, (contextWindow / 8).coerceAtLeast(256))
    val extraInputTokens = attachmentTokenSummary(listOf(attachment)).tokens.toLong()
    val stream = if (selectedApiStyle == ApiStyle.ANTHROPIC) {
        chatApi.streamMessage(
            baseUrl = baseUrl,
            apiKey = apiKey,
            request = buildAnthropicRequest(
                model = model.id,
                systemPrompt = system,
                path = listOf(UiMessage(
                    id = "compact-attachment",
                    role = MessageRole.USER,
                    content = requestText,
                    attachments = listOf(attachment),
                )),
                searchEnabled = false,
                thinkingEnabled = false,
                requestTitle = false,
                latestReminder = null,
                maxTokens = maxTokens,
                outputLimit = model.maxOutputTokens,
                deepSeekExtensions = isOfficialDeepSeekEndpoint(baseUrl),
                allowServerTools = false,
                temperature = 0.2,
            ).copy(tools = emptyList()),
            extraHeaders = headers + mapOf("anthropic-beta" to "files-api-2025-04-14"),
            contextWindow = contextWindow,
            retryBeforeContent = false,
            extraInputTokens = extraInputTokens,
        )
    } else {
        chatApi.streamChat(
            apiStyle = selectedApiStyle,
            baseUrl = baseUrl,
            apiKey = apiKey,
            model = model,
            messages = listOf(
                OutMessageDto("system", MessageContent.text(system)),
                OutMessageDto("user", userContent(requestText, listOf(attachment))),
            ),
            thinkingEnabled = false,
            maxTokens = maxTokens,
            temperature = 0.2,
            extraHeaders = headers,
            retryBeforeContent = false,
            extraInputTokens = extraInputTokens,
        )
    }
    val output = StringBuilder()
    val completed = withTimeoutOrNull(90_000) {
        stream.collect { event ->
            when (event) {
                is StreamEvent.Content -> output.append(event.text)
                is StreamEvent.Error -> throw AppTextException(
                    R.string.compact_attachment_unreadable,
                    attachment.name,
                )
                else -> Unit
            }
        }
        true
    } ?: false
    if (!completed) throw AppTextException(R.string.compact_attachment_unreadable, attachment.name)
    return output.toString().trim().take(MaxCompactionAttachmentDigestChars)
}

internal suspend fun ChatViewModel.executeCompactionSummaryRequestImpl(
    material: String,
    attachments: List<Attachment>,
    maxTokens: Int,
    systemPrompt: String,
    supplement: String,
    model: ModelInfo,
    baseUrl: String,
    apiKey: String,
    headers: Map<String, String>,
    selectedApiStyle: ApiStyle,
): String {
    val body = if (attachments.isNotEmpty() && supplement.isNotBlank()) {
        material + "\n\n" + supplement
    } else {
        material
    }
    val extraInputTokens = attachmentTokenSummary(attachments).tokens.toLong()
    val stream = if (selectedApiStyle == ApiStyle.ANTHROPIC) {
        chatApi.streamMessage(
            baseUrl = baseUrl,
            apiKey = apiKey,
            request = buildAnthropicRequest(
                model = model.id,
                systemPrompt = systemPrompt,
                path = listOf(UiMessage(
                    id = "compact",
                    role = MessageRole.USER,
                    content = body,
                    attachments = attachments,
                )),
                searchEnabled = false,
                thinkingEnabled = false,
                requestTitle = false,
                latestReminder = null,
                maxTokens = maxTokens,
                outputLimit = model.maxOutputTokens,
                deepSeekExtensions = isOfficialDeepSeekEndpoint(baseUrl),
                temperature = 0.3,
            ).copy(tools = emptyList()),
            extraHeaders = headers +
                if (attachments.isNotEmpty()) mapOf("anthropic-beta" to "files-api-2025-04-14") else emptyMap(),
            contextWindow = model.contextWindow,
            retryBeforeContent = false,
            extraInputTokens = extraInputTokens,
        )
    } else {
        chatApi.streamChat(
            apiStyle = selectedApiStyle,
            baseUrl = baseUrl,
            apiKey = apiKey,
            model = model,
            messages = listOf(
                OutMessageDto("system", MessageContent.text(systemPrompt)),
                OutMessageDto("user", userContent(body, attachments)),
            ),
            thinkingEnabled = false,
            maxTokens = maxTokens,
            temperature = 0.3,
            extraHeaders = headers,
            retryBeforeContent = false,
            extraInputTokens = extraInputTokens,
        )
    }
    return collectCompactionSummary(
        stream,
        maxChars = com.simplechat.app.data.MaxCompactionSummaryChars,
    ) { reason, chars, thinking ->
        android.util.Log.i(
            "SimpleChat/Compaction",
            "protocol=$selectedApiStyle end=$reason textChars=$chars " +
                "thinkingChars=$thinking maxTokens=$maxTokens files=${attachments.size}",
        )
    }
}
