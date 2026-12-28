package com.simplechat.app.ui.chat

import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.net.AgentSearchRoute
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.FunctionDefinitionDto
import com.simplechat.app.net.WebToolHistory
import com.simplechat.app.net.imageToolDefinition
import com.simplechat.app.net.imageToolInstruction
import com.simplechat.app.net.mentionsRecentGeneratedImage
import com.simplechat.app.net.serverSearchInstruction
import com.simplechat.app.net.supportsOpenAiSearchTool
import com.simplechat.app.net.webToolInstruction
import com.simplechat.app.net.webTools
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * 下一轮请求里，除「会话正文 / 附件 / 记忆」之外还要占上下文的工具开销。
 *
 * 以前上下文统计只数了会回传的 `read_link` 工具块，漏掉了每次请求都随体发送的：
 * - 工具声明（`tools` 数组里的函数名、说明、参数 schema）；
 * - 工具使用说明（生图 / 联网 / 读链 / 运行时工具状态）；
 * - 当前这一轮 agent 循环里产生的临时工具调用与结果（见 [liveToolHistoryTokens]）。
 *
 * 路由、图片/搜索/客户端工具准入统一来自 [resolveTurnToolPolicy]（与真实 startStream 同一份），
 * 本文件只把政策翻译成 token 估算，不参与实际请求构造，也不用于计费。
 * 文案与 schema 取自真实常量，避免两处手写漂移。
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
 * [webSwitchOn] 是用户当前的联网开关。这里按正常首轮（未降级、无续写）取
 * [TurnToolPolicy.runtimeState]；每轮预算消耗造成的动态撤回仍由真实 loop 处理。
 */
internal fun estimateToolContext(
    messages: List<UiMessage>,
    settings: ConversationSettings,
    route: StoredSettings,
    apiStyle: ApiStyle,
    webSwitchOn: Boolean,
    webSearchAllowed: Boolean = true,
    imageGenerationAllowed: Boolean = true,
): ToolContextEstimate {
    if (messages.isEmpty()) return ToolContextEstimate()
    val latestUser = messages.lastOrNull { it.role == MessageRole.USER } ?: return ToolContextEstimate()
    val latestQuestion = latestUser.content

    // 与真实 startStream 共用同一份纯策略解析；本函数不再复制路由、图片能力、工具开关条件。
    val explicitReference = mentionsRecentGeneratedImage(latestQuestion)
    val previousImage = recentGeneratedImage(messages, latestUser.id, explicitReference)
    val intent = TurnIntentContext(
        question = latestQuestion,
        hasAttachedImages = latestUser.attachments.any { it.isImage },
        hasPreviousGeneratedImage = previousImage != null,
        allowClientTools = true,
        webSearchAllowed = webSearchAllowed,
        imageGenerationAllowed = imageGenerationAllowed,
    )
    val policy = resolveTurnToolPolicy(settings, route, apiStyle, intent)
    val runtime = policy.runtimeState(webSwitchOn = webSwitchOn, textOnly = false)
    val offerWeb = runtime.clientSearchEnabled || runtime.webFetchEnabled
    val runtimeInstructionTokens = TokenEstimate.of(runtime.instruction())

    var declarationTokens = 0
    var instructionTokens = runtimeInstructionTokens

    when (policy.apiStyle) {
        ApiStyle.ANTHROPIC -> {
            val thinkingEnabled = settings.thinkingEnabled

            // 官方 Flash 的内置工具：按当前开关与生图态过滤后仍保留的那部分才真正发出。
            val flashSearchTool = policy.flashExtensions && policy.searchRoute == AgentSearchRoute.FLASH_NATIVE &&
                webSwitchOn && (!policy.imageToolEnabled || thinkingEnabled)
            if (flashSearchTool) {
                declarationTokens += serverToolTokens("deepseek_web_search")
                instructionTokens += TokenEstimate.of(serverSearchInstruction)
            }
            if (policy.flashExtensions && runtime.nativeFetchEnabled && !policy.imageToolEnabled) {
                declarationTokens += serverToolTokens("deepseek_read_url")
            }
            if (policy.imageToolEnabled) {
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
            val flashSearchTool = policy.flashExtensions && policy.searchRoute == AgentSearchRoute.FLASH_NATIVE &&
                webSwitchOn && (!policy.imageToolEnabled || settings.thinkingEnabled)
            val openAiSearchEnabled = policy.apiStyle == ApiStyle.OPENAI_RESPONSES &&
                policy.searchRoute == AgentSearchRoute.RESPONSES_NATIVE && webSwitchOn &&
                supportsOpenAiSearchTool(policy.baseUrl, policy.wireModelId, policy.apiStyle)

            if (flashSearchTool) declarationTokens += serverToolTokens("deepseek_web_search")
            if (policy.flashExtensions && runtime.nativeFetchEnabled && !policy.imageToolEnabled) {
                declarationTokens += serverToolTokens("deepseek_read_url")
            }
            if (policy.imageToolEnabled) {
                declarationTokens += functionToolTokens(imageToolDefinition)
                instructionTokens += TokenEstimate.of(imageToolInstruction)
            }
            if (openAiSearchEnabled) declarationTokens += serverToolTokens("web_search")
            if (offerWeb) {
                webTools(true, fetch = runtime.webFetchEnabled, search = runtime.clientSearchEnabled)
                    .forEach { declarationTokens += functionToolTokens(it) }
                instructionTokens += TokenEstimate.of(webToolInstruction)
            }
            if (flashSearchTool || openAiSearchEnabled || policy.automaticSearch) {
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
    val request = buildJsonObject {
        put("op", "liveToolHistoryTokens")
        put("chat", JsonArray(history.chat.map { message ->
            buildJsonObject {
                put("role", message.role)
                put("content", message.content.toString())
                message.toolCalls?.let { calls ->
                    put("toolCalls", JsonArray(calls.map { JsonPrimitive(it.toString()) }))
                }
                message.toolCallId?.let { put("toolCallId", it) }
                message.reasoningContent?.let { put("reasoning", it) }
            }
        }))
        put("messages", JsonArray(history.messages.map { message ->
            buildJsonObject {
                put("role", message.role)
                put("content", message.content.toString())
            }
        }))
        put("responses", JsonArray(history.responses.map { JsonPrimitive(it.toString()) }))
    }
    val raw = NativeCore.toolPolicyPlan(request.toString())
        ?: error("Native tool policy returned null")
    return apiProfileJson.parseToJsonElement(raw).jsonObject.getValue("tokens").jsonPrimitive.int
}
