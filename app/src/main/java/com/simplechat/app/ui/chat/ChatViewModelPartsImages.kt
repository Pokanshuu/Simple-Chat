package com.simplechat.app.ui.chat

import androidx.lifecycle.viewModelScope
import com.simplechat.app.R
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.BackgroundGeneration
import com.simplechat.app.data.ImageRequest
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.Res
import com.simplechat.app.data.nativeImageAdapter
import com.simplechat.app.data.imageAspectRatios
import com.simplechat.app.data.imageSizeForRatio
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.userMessage
import com.simplechat.app.net.ProviderKind
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ChatViewModel 的「发送入口与图片生成」实现（internal 扩展函数；公开入口见 ChatViewModel.kt）。

// ── 发送 ──────────────────────────────────────────────

internal fun ChatViewModel.sendImpl(prompt: String, attachments: List<Attachment> = emptyList(), onPersisted: () -> Unit = {}) {
    val text = prompt.trim()
    // 允许「只有附件、没有文字」—— 丢一张图进来说"看看这个"是最自然的用法
    if ((text.isEmpty() && attachments.isEmpty()) || isStreaming || switching) return

    if (!stored.hasKey && providerKind != ProviderKind.OPENCODE_GO) {
        banner = Res.get(R.string.error_no_api_key)
        return
    }

    /*
     * 还没选模型就发：自定义服务商的 `defaultModel` 是空串，而请求里的
     * `model` 字段一旦为空，服务端只会回一句看不懂的 400。在这里拦下来
     * 并直接说"去哪儿选"。
     */
    if (stored.modelId.isBlank()) {
        banner = Res.get(R.string.error_no_model)
        return
    }

    if (compacting) cancelCompactionImpl()
    banner = null
    imageSkipNotice = null

    val requestedGeneration = switchGeneration
    viewModelScope.launch {
        if (!sendMutex.tryLock()) return@launch
        try {
            // 会话还在切换 → 等它读完再发，否则消息会被插进半成品列表（顺序颠倒）
            switchJob?.join()
            if (requestedGeneration != switchGeneration) return@launch
            val conversationId = ensureConversationImpl(requestedGeneration) ?: return@launch
            val generation = requestedGeneration
            val model = settings.model.id

            val user = repository.appendUserMessage(conversationId, text, attachments)
            if (generation != switchGeneration || conversationId != currentConversationId) return@launch
            onPersisted()
            // 首条用户消息会触发库里自动命名，顶栏同步一次
            currentConversationTitle = repository.findConversation(conversationId)?.title
            if (generation != switchGeneration || conversationId != currentConversationId) return@launch
            chatMessages.append(user)

            // 回复挂在**刚发的这条**下面
            val assistantId = repository.beginAssistantMessage(
                conversationId = conversationId,
                parentId = user.id,
                // 记下这条是谁写的 —— 事后换模型时，历史才分得清
                model = model,
            )
            if (generation != switchGeneration || conversationId != currentConversationId) return@launch
            chatMessages.append(UiMessage(
                id = assistantId,
                role = MessageRole.ASSISTANT,
                content = "",
                reasoning = "",
                status = MessageStatus.STREAMING,
                parentId = user.id,
                /*
                 * 这条内存对象是**手工构造**的，不走 `MessageEntity.toUi()`，
                 * 所以字段要一个个搬 —— 漏掉一个，它就会在整段流式期间缺失。
                 * （`model` 就漏过一次：库里写了、界面上看不到。）
                 *
                 * 重新生成那条路径没这个问题：它走 `reloadPath` 从库读回来。
                 */
                model = model,
            ))

            stoppedByUser = false
            autoCompactBeforeStreamImpl(conversationId, assistantId, generation)
            if (stoppedByUser) {
                patch(assistantId) { it.copy(status = MessageStatus.STOPPED) }
                runCatching {
                    repository.finishMessage(
                        id = assistantId,
                        content = "",
                        reasoning = null,
                        status = MessageStatus.STOPPED,
                    )
                }
                return@launch
            }
            if (generation != switchGeneration || conversationId != currentConversationId) return@launch
            startStreamImpl(conversationId, assistantId)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            android.util.Log.e("SimpleChat/Send", "Preparing message failed", error)
            banner = Res.get(R.string.error_send_failed, error.userMessage())
        } finally {
            sendMutex.unlock()
        }
    }
}

internal suspend fun ChatViewModel.executeImageRequestImpl(request: ImageRequest, route: StoredSettings, references: List<Attachment>): com.simplechat.app.net.GeneratedImage {
    val config = route.imageGenApi
    val nativeAdapter = route.nativeImageAdapter(request.modelId)
    if (request.independent && (!config.enabled || config.adapter != request.adapter) ||
        !request.independent && nativeAdapter != request.adapter) {
        throw com.simplechat.app.data.AppTextException(R.string.image_model_unavailable)
    }
    val images = if (request.usesReferences) repository.materialize(references.filter { it.isImage }) else emptyList()
    if (request.usesReferences && (images.isEmpty() || images.any { it.data.isBlank() || it.remoteImage })) {
        throw com.simplechat.app.data.AppTextException(R.string.image_reference_unreadable)
    }
    val options = config.copy(
        modelId = request.modelId, size = request.size ?: config.size,
        aspectRatio = request.aspectRatio ?: config.aspectRatio,
        geminiImageSize = request.geminiImageSize ?: config.geminiImageSize,
    )
    return when {
        request.independent -> imageGenerationApi.generateIndependent(options, route.baseUrl, route.apiKey, request.prompt, images)
        request.adapter == "GEMINI" -> imageGenerationApi.generateGemini(
            options.copy(baseUrl = "", reuseChatKey = true), route.baseUrl, route.apiKey, request.prompt, images,
        )
        else -> imageGenerationApi.generateWithResponses(route.baseUrl, route.apiKey, request.modelId, request.prompt, images, request.size)
    }
}

internal fun ChatViewModel.generateImageImpl(
    prompt: String, requestedAspectRatio: String? = null, retryParentId: String? = null,
    references: List<Attachment> = emptyList(), requestedModelId: String? = null,
    retryRequest: ImageRequest? = null, onPersisted: () -> Unit = {},
) {
    val description = prompt.trim()
    if (description.isEmpty() || isStreaming || switching) return
    // G11: explicit image mode and retries are gated by the frozen contract
    // (legacy sessions without a snapshot allow; a frozen snapshot must include
    // image_generation). The shared Rust rule also checks the route is available.
    val admission = explicitImageAdmission
    if (!admission.allowExplicit) {
        banner = Res.get(
            if (!admission.contractAllowed) R.string.image_generation_disabled_by_contract
            else R.string.image_model_unavailable,
        )
        return
    }
    val route = stored
    val selectedModel = retryRequest?.modelId ?: requestedModelId?.takeIf { it.isNotBlank() }
    val nativeModel = selectedModel ?: settings.model.id
    val nativeAdapter = route.nativeImageAdapter(nativeModel)
    val adapter = if (route.imageGenApi.enabled) route.imageGenApi.adapter else nativeAdapter
    val outputModel = if (route.imageGenApi.enabled) selectedModel ?: route.imageGenApi.modelId else nativeModel
    val ratio = requestedAspectRatio?.takeIf { it in imageAspectRatios(adapter, outputModel) }
    val explicitSize = imageSizeForRatio(adapter, outputModel, ratio)
    val size = explicitSize ?: route.imageGenApi.size
    val imageConfig = route.imageGenApi.copy(
        modelId = selectedModel ?: route.imageGenApi.modelId,
        size = size, aspectRatio = ratio ?: route.imageGenApi.aspectRatio,
    )
    if (retryRequest == null && !imageConfig.enabled && nativeAdapter == null) {
        banner = Res.get(R.string.image_model_unavailable)
        return
    }
    if (retryRequest == null && imageConfig.enabled && imageConfig.modelId.isBlank()) {
        banner = Res.get(R.string.error_no_model)
        return
    }
    if (!(retryRequest?.independent ?: imageConfig.enabled) && route.apiKey.isBlank()) {
        banner = Res.get(R.string.error_no_api_key)
        return
    }
    val generation = ++streamGeneration
    val viewGeneration = switchGeneration
    val imageModel = retryRequest?.modelId ?: if (imageConfig.enabled) imageConfig.modelId else nativeModel
    val request = retryRequest ?: ImageRequest(
        prompt = description, modelId = imageModel,
        adapter = if (imageConfig.enabled) imageConfig.adapter else checkNotNull(nativeAdapter),
        independent = imageConfig.enabled,
        size = if (imageConfig.enabled) size else explicitSize,
        aspectRatio = imageConfig.aspectRatio, geminiImageSize = imageConfig.geminiImageSize,
        usesReferences = references.any { it.isImage },
    )
    if (compacting) cancelCompactionImpl()
    isStreaming = true
    BackgroundGeneration.sync(true)
    stoppedByUser = false
    banner = null
    streamJob = viewModelScope.launch {
        var replyId: String? = null
        try {
            if (!sendMutex.tryLock()) return@launch
            val id: String
            val reply: String
            try {
                id = ensureConversationImpl(viewGeneration) ?: return@launch
                val parentId = retryParentId ?: repository.appendUserMessage(id, description, references).also { user ->
                    if (viewGeneration == switchGeneration) chatMessages.append(user)
                }.id
                ensureActive()
                reply = repository.beginAssistantMessage(id, parentId, imageModel, imageGeneration = true, imageRequest = request)
                replyId = reply
                ensureActive()
                if (viewGeneration != switchGeneration) return@launch
                if (retryParentId != null) {
                    reloadPathImpl(id)
                } else chatMessages.append(UiMessage(
                    id = reply, role = MessageRole.ASSISTANT, content = "", status = MessageStatus.STREAMING,
                    parentId = parentId, model = imageModel, imageGeneration = true, imageRequest = request,
                ))
                onPersisted()
            } finally {
                sendMutex.unlock()
            }
            val generated = executeImageRequestImpl(request, route, references)
            if (generation != streamGeneration) throw kotlinx.coroutines.CancellationException("Image generation stopped")
            val attachment = repository.attachGeneratedImage(reply, generated.bytes, markDone = true)
            patch(reply) { it.copy(attachments = listOf(attachment), status = MessageStatus.DONE) }
            runCatching { repository.touchConversation(id) }
        } catch (error: kotlinx.coroutines.CancellationException) {
            replyId?.let { id ->
                withContext(NonCancellable) {
                    val stopped = runCatching { repository.settleImageGeneration(id, MessageStatus.STOPPED) }.getOrDefault(false)
                    if (stopped) patch(id) { it.copy(status = MessageStatus.STOPPED) }
                }
            }
            throw error
        } catch (error: Exception) {
            replyId?.let { id ->
                val message = error.message ?: "Image generation failed"
                val failed = runCatching { repository.settleImageGeneration(id, MessageStatus.ERROR, message) }.getOrDefault(false)
                if (failed) patch(id) { it.copy(status = MessageStatus.ERROR, errorMessage = message) }
            } ?: run { banner = error.message ?: "Image generation failed" }
        } finally {
            if (generation == streamGeneration) {
                isStreaming = false
                streamJob = null
                BackgroundGeneration.sync(false)
            }
        }
    }
}

/**
 * 请求**还没发出去**就失败的收尾。
 *
 * 与流式里的失败走同一套表现（回复上挂红字 + 重试按钮），但不必经过网络层：
 * 空的流式气泡留在界面上等下一个 token，用户只会以为"卡住了"。
 */
internal fun ChatViewModel.rejectBeforeSendImpl(replyId: String, message: String) {
    val conversationId = currentConversationId ?: return
    patch(replyId) { it.copy(status = MessageStatus.ERROR, errorMessage = message) }
    viewModelScope.launch {
        runCatching {
            repository.finishMessage(
                id = replyId,
                content = "",
                reasoning = null,
                status = MessageStatus.ERROR,
                errorMessage = message,
            )
            repository.touchConversation(conversationId)
        }
    }
}
