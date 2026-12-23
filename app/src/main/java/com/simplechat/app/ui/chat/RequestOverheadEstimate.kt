package com.simplechat.app.ui.chat

import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.data.nativeImageAdapter
import com.simplechat.app.net.AgentRuntimeState
import com.simplechat.app.net.AgentSearchRoute
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.DEEPSEEK_FLASH
import com.simplechat.app.net.FunctionDefinitionDto
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.net.WebToolHistory
import com.simplechat.app.net.effectiveModelId
import com.simplechat.app.net.imageToolDefinition
import com.simplechat.app.net.imageToolInstruction
import com.simplechat.app.net.isOfficialDeepSeekEndpoint
import com.simplechat.app.net.isOfficialOpenAiEndpoint
import com.simplechat.app.net.serverSearchInstruction
import com.simplechat.app.net.supportsOpenAiSearchTool
import com.simplechat.app.net.usesAutomaticOpenAiSearch
import com.simplechat.app.net.webToolInstruction
import com.simplechat.app.net.webTools

/**
 * 下一轮请求里，除「会话正文 / 附件 / 记忆」之外还要占上下文的工具开销。
 *
 * 以前上下文统计只数了会回传的 `read_link` 工具块，漏掉了每次请求都随体发送的：
 * - 工具声明（`tools` 数组里的函数名、说明、参数 schema）；
 * - 工具使用说明（生图 / 联网 / 读链 / 运行时工具状态）；
 * - 当前这一轮 agent 循环里产生的临时工具调用与结果（见 [liveToolHistoryTokens]）。
 *
 * 这里按请求装配层同样的条件推导「下一轮普通请求」会带哪些工具，只做**本地量级估算**，
 * 不参与实际请求构造，也不用于计费。文案与 schema 都取自真实常量，避免两处手写漂移。
 */
internal data class ToolContextEstimate(
    val declarationTokens: Int = 0,
    val instructionTokens: Int = 0,
) {
    val totalTokens: Int get() = declarationTokens + instructionTokens
}

/** 函数工具走 JSON 对象传输，字段名和括号也有开销；按一个很小的固定量近似。 */
private const val FunctionToolEnvelopeTokens = 20
private const val ServerToolEnvelopeTokens = 10

private fun functionToolTokens(definition: FunctionDefinitionDto): Int =
    TokenEstimate.of(definition.name) +
        TokenEstimate.of(definition.description) +
        TokenEstimate.of(definition.parameters.toString()) +
        FunctionToolEnvelopeTokens

/** 官方内置工具只有 `type` / `name` 这类短字段，不随客户端发送完整 schema。 */
private fun serverToolTokens(name: String): Int = TokenEstimate.of(name) + ServerToolEnvelopeTokens

/**
 * 估算下一轮普通请求的工具声明与说明 token。
 *
 * [messages] 传**已按压缩与活跃分支筛选后的待发消息**（`orderedOutgoingMessages` 的结果），
 * [webSwitchOn] 是用户当前的联网开关。真正的工具准入还会受本轮运行时状态、预算恢复重试等影响，
 * 这里按正常首轮（未降级、无续写）近似。
 */
internal fun estimateToolContext(
    messages: List<UiMessage>,
    settings: ConversationSettings,
    route: StoredSettings,
    apiStyle: ApiStyle,
    webSwitchOn: Boolean,
): ToolContextEstimate {
    if (messages.isEmpty()) return ToolContextEstimate()
    val latestUser = messages.lastOrNull { it.role == MessageRole.USER } ?: return ToolContextEstimate()
    val latestQuestion = latestUser.content

    val provider = runCatching { ProviderKind.valueOf(route.providerId) }.getOrDefault(ProviderKind.DEEPSEEK)
    val baseUrl = route.baseUrl.ifBlank { provider.defaultBaseUrl }
    val wireModelId = effectiveModelId(baseUrl, settings.model.id)
    val resolvedRoute = route.copy(baseUrl = baseUrl, modelId = wireModelId)
    val hasUrl = HttpLink.containsMatchIn(latestQuestion)

    val nativeAdapter = resolvedRoute.nativeImageAdapter(wireModelId)
    val imageRouteAvailable = if (resolvedRoute.imageGenApi.enabled) {
        resolvedRoute.imageGenApi.modelId.isNotBlank()
    } else {
        nativeAdapter != null
    }
    val automaticSearch = isOfficialOpenAiEndpoint(baseUrl) && usesAutomaticOpenAiSearch(wireModelId, apiStyle)
    // 统计的是「下一条普通消息」的占用：忽略上一条恰好是生图意图而走原生生图的分支。
    val imageToolEnabled = imageRouteAvailable && !automaticSearch
    val searchRoute = AgentSearchRoute.resolve(
        baseUrl, wireModelId, apiStyle, imageToolEnabled, resolvedRoute.hasConfiguredSearchApi,
    )

    /*
     * 与 ChatViewModel.startStream / WebToolLoop 第一轮相同的运行时状态推导。
     * 只有首轮准入后真正被发送的声明与说明才计费；预算重试轮撤回工具的细节不在这里模拟。
     */
    val clientSearch = webSwitchOn && (searchRoute == AgentSearchRoute.INDEPENDENT || searchRoute == AgentSearchRoute.FLASH_BRIDGE)
    val clientFetch = webSwitchOn && (
        searchRoute == AgentSearchRoute.INDEPENDENT ||
            (searchRoute == AgentSearchRoute.FLASH_BRIDGE && resolvedRoute.officialFlash && imageToolEnabled && hasUrl)
        )
    val nativeSearch = webSwitchOn && (searchRoute == AgentSearchRoute.FLASH_NATIVE || searchRoute == AgentSearchRoute.RESPONSES_NATIVE)
    val nativeFetch = webSwitchOn && resolvedRoute.officialFlash && !imageToolEnabled && hasUrl
    val offerWeb = clientSearch || clientFetch
    val runtime = AgentRuntimeState(
        webConfigured = searchRoute != AgentSearchRoute.UNAVAILABLE,
        webFetchEnabled = offerWeb && clientFetch,
        imageConfigured = imageRouteAvailable,
        imageExposed = imageToolEnabled,
        clientSearchEnabled = offerWeb && clientSearch,
        webSwitchOn = webSwitchOn,
        nativeSearchEnabled = nativeSearch,
        nativeFetchEnabled = nativeFetch,
        automaticSearchEnabled = automaticSearch,
    )
    val runtimeInstructionTokens = TokenEstimate.of(runtime.instruction())

    var declarationTokens = 0
    var instructionTokens = runtimeInstructionTokens

    when (apiStyle) {
        ApiStyle.ANTHROPIC -> {
            val deepSeekExtensions = isOfficialDeepSeekEndpoint(baseUrl)
            val flashExtensions = deepSeekExtensions && wireModelId == DEEPSEEK_FLASH
            val thinkingEnabled = settings.thinkingEnabled

            // 官方 Flash 的内置工具：按当前开关与生图态过滤后仍保留的那部分才真正发出。
            val flashSearchTool = flashExtensions && searchRoute == AgentSearchRoute.FLASH_NATIVE && webSwitchOn &&
                (!imageToolEnabled || thinkingEnabled)
            if (flashSearchTool) {
                declarationTokens += serverToolTokens("deepseek_web_search")
                instructionTokens += TokenEstimate.of(serverSearchInstruction)
            }
            if (flashExtensions && nativeFetch && !imageToolEnabled) {
                declarationTokens += serverToolTokens("deepseek_read_url")
            }
            if (imageToolEnabled) {
                declarationTokens += functionToolTokens(imageToolDefinition)
                instructionTokens += TokenEstimate.of(imageToolInstruction)
            }
            if (offerWeb) {
                webTools(true, fetch = runtime.webFetchEnabled, search = runtime.clientSearchEnabled)
                    .forEach { declarationTokens += functionToolTokens(it) }
                instructionTokens += TokenEstimate.of(webToolInstruction)
            }
        }

        ApiStyle.OPENAI, ApiStyle.OPENAI_RESPONSES -> {
            val flashExtensions = isOfficialDeepSeekEndpoint(baseUrl) && wireModelId == DEEPSEEK_FLASH
            val flashSearchTool = flashExtensions && searchRoute == AgentSearchRoute.FLASH_NATIVE && webSwitchOn &&
                (!imageToolEnabled || settings.thinkingEnabled)
            val openAiSearchEnabled = apiStyle == ApiStyle.OPENAI_RESPONSES &&
                searchRoute == AgentSearchRoute.RESPONSES_NATIVE && webSwitchOn &&
                supportsOpenAiSearchTool(baseUrl, wireModelId, apiStyle)

            if (flashSearchTool) declarationTokens += serverToolTokens("deepseek_web_search")
            if (flashExtensions && nativeFetch && !imageToolEnabled) declarationTokens += serverToolTokens("deepseek_read_url")
            if (imageToolEnabled) {
                declarationTokens += functionToolTokens(imageToolDefinition)
                instructionTokens += TokenEstimate.of(imageToolInstruction)
            }
            if (openAiSearchEnabled) declarationTokens += serverToolTokens("web_search")
            if (offerWeb) {
                webTools(true, fetch = runtime.webFetchEnabled, search = runtime.clientSearchEnabled)
                    .forEach { declarationTokens += functionToolTokens(it) }
                instructionTokens += TokenEstimate.of(webToolInstruction)
            }
            if (flashSearchTool || openAiSearchEnabled || automaticSearch) {
                instructionTokens += TokenEstimate.of(serverSearchInstruction)
            }
        }
    }

    return ToolContextEstimate(
        declarationTokens = declarationTokens,
        instructionTokens = instructionTokens,
    )
}

/**
 * agent 循环里**本轮临时**的工具调用 / 结果 token。
 *
 * 这些消息不属于本地历史（下一轮不会重发），但同一轮里工具返回后模型还要再请求一次，
 * 那次请求的输入包含 assistant 的 tool_use 与 user 的 tool_result。统计只在流式期间
 * 把这一小段加进已用量，回合结束即清空。三种协议的临时历史落在不同字段，按实际
 * 已存在的列表求值即可（同一轮只会有一个非空）。
 */
internal fun liveToolHistoryTokens(history: WebToolHistory?): Int {
    if (history == null) return 0
    var tokens = 0
    history.chat.forEach { message ->
        tokens += TokenEstimate.of(message.role) + 8
        tokens += TokenEstimate.of(message.content.toString())
        message.toolCalls?.forEach { tokens += TokenEstimate.of(it.toString()) + 4 }
        message.toolCallId?.let { tokens += TokenEstimate.of(it) + 4 }
        message.reasoningContent?.let { tokens += TokenEstimate.of(it) }
    }
    history.messages.forEach { message ->
        tokens += TokenEstimate.of(message.role) + 8
        tokens += TokenEstimate.of(message.content.toString())
    }
    history.responses.forEach { item ->
        tokens += TokenEstimate.of(item.toString()) + 6
    }
    return tokens
}
