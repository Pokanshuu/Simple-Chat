package com.simplechat.app.ui.chat

import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.data.nativeImageAdapter
import com.simplechat.app.net.AgentRuntimeState
import com.simplechat.app.net.AgentSearchRoute
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.DEEPSEEK_FLASH
import com.simplechat.app.net.ImageGenerationIntent
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.net.effectiveModelId
import com.simplechat.app.net.imageGenerationIntent
import com.simplechat.app.net.isOfficialDeepSeekEndpoint
import com.simplechat.app.net.isOfficialOpenAiEndpoint
import com.simplechat.app.net.publicPage
import com.simplechat.app.net.usesAutomaticOpenAiSearch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * 一次发送（或对本轮的事前估算）需要的工具/请求路由输入。
 *
 * 这些值在真实请求和上下文统计里必须完全一致，因此集中在这里解析；不要让统计层再抄一遍
 * `startStream` 的条件表达式。
 */
internal data class TurnIntentContext(
    val question: String,
    val hasAttachedImages: Boolean,
    val hasPreviousGeneratedImage: Boolean,
    /** 正常发送/估算为 true；续写前缀、`omitAttachmentsAndTools` 降级首轮为 false。 */
    val allowClientTools: Boolean = true,
    /** 冻结快照是否允许 `web_search`（旧会话为 true）；自动搜索也不得绕过冻结。 */
    val webSearchAllowed: Boolean = true,
    /** 冻结快照是否允许 `image_generation`（旧会话为 true）。 */
    val imageGenerationAllowed: Boolean = true,
)

/**
 * 某一轮的工具准入与路由结果：**纯数据、无 Compose / ViewModel / 网络依赖**。
 *
 * 真实 `ChatViewModel.startStream` 与 `RequestOverheadEstimate` 都从这里取同一份结果；
 * `WebToolLoop` 每轮还会在此之上根据本轮预算/开关动态缩权，见 [runtimeState]。
 */
internal data class TurnToolPolicy(
    val apiStyle: ApiStyle,
    val baseUrl: String,
    val wireModelId: String,
    /** `stored.copy(baseUrl = baseUrl, modelId = wireModelId)`，实际请求与统计共用。 */
    val resolvedRoute: StoredSettings,
    val imageIntent: ImageGenerationIntent,
    val nativeImageAdapter: String?,
    val imageRouteAvailable: Boolean,
    val nativeGeminiTurn: Boolean,
    val automaticSearch: Boolean,
    val imageToolEnabled: Boolean,
    val searchRoute: AgentSearchRoute,
    val officialDeepSeek: Boolean,
    val officialFlash: Boolean,
    val flashExtensions: Boolean,
    val hasUrl: Boolean,
    val readablePageUrls: Set<String>,
    /** 首轮允许建立网页搜索会话（前缀续写 / 降级重试时为 false）。 */
    val allowClientSession: Boolean,
) {
    /**
     * 与 `ChatViewModel.streamAttempt` 的 `runtimeState()` 完全同一套运行时准入推导。
     *
     * [webSwitchOn] 是当前实时开关；[textOnly] 是恢复重试时的无工具模式。
     * 注意这不等于“工具一定发出”：`WebToolLoop` 还会在首轮把图片/网页能力按预算消耗与
     * 本轮已执行次数过滤。双方共享这一层，避免两份条件漂移。
     */
    fun runtimeState(webSwitchOn: Boolean, textOnly: Boolean): AgentRuntimeState {
        val request = buildJsonObject {
            put("op", "runtimeState")
            put("allowClientSession", allowClientSession)
            put("searchRoute", searchRoute.name)
            put("officialFlash", officialFlash)
            put("imageToolEnabled", imageToolEnabled)
            put("readablePageUrls", JsonArray(readablePageUrls.map(::JsonPrimitive)))
            put("hasUrl", hasUrl)
            put("automaticSearch", automaticSearch)
            put("webSwitchOn", webSwitchOn)
            put("textOnly", textOnly)
            put("imageRouteAvailable", imageRouteAvailable)
        }
        val raw = NativeCore.toolPolicyPlan(request.toString())
            ?: error("Native tool policy returned null")
        val state = apiProfileJson.parseToJsonElement(raw).jsonObject
        return AgentRuntimeState(
            webConfigured = state.getValue("webConfigured").jsonPrimitive.boolean,
            webFetchEnabled = state.getValue("webFetchEnabled").jsonPrimitive.boolean,
            imageConfigured = state.getValue("imageConfigured").jsonPrimitive.boolean,
            imageExposed = state.getValue("imageExposed").jsonPrimitive.boolean,
            clientSearchEnabled = state.getValue("clientSearchEnabled").jsonPrimitive.boolean,
            webSwitchOn = state.getValue("webSwitchOn").jsonPrimitive.boolean,
            nativeSearchEnabled = state.getValue("nativeSearchEnabled").jsonPrimitive.boolean,
            nativeFetchEnabled = state.getValue("nativeFetchEnabled").jsonPrimitive.boolean,
            automaticSearchEnabled = state.getValue("automaticSearchEnabled").jsonPrimitive.boolean,
        )
    }
}

/**
 * 解析一轮的共享工具政策。唯一允许出现路由/工具准入条件的地方。
 *
 * 参数取发送前的设置快照；纯函数、可单测。当前模型能力、端点协议、官方域判断、图片意图、
 * 是否允许客户端工具都会在这里一次算清。
 */
internal fun resolveTurnToolPolicy(
    settings: ConversationSettings,
    route: StoredSettings,
    apiStyle: ApiStyle,
    intent: TurnIntentContext,
): TurnToolPolicy {
    val provider = runCatching { ProviderKind.valueOf(route.providerId) }.getOrDefault(ProviderKind.DEEPSEEK)
    val baseUrl = route.baseUrl.ifBlank { provider.defaultBaseUrl }
    val wireModelId = effectiveModelId(baseUrl, settings.model.id)
    val resolvedRoute = route.copy(baseUrl = baseUrl, modelId = wireModelId)
    val nativeAdapter = resolvedRoute.nativeImageAdapter(wireModelId)
    val imageRouteAvailable = if (resolvedRoute.imageGenApi.enabled) {
        resolvedRoute.imageGenApi.modelId.isNotBlank()
    } else {
        nativeAdapter != null
    }
    val imageIntent = if (intent.allowClientTools) {
        imageGenerationIntent(intent.question, intent.hasAttachedImages || intent.hasPreviousGeneratedImage)
    } else {
        ImageGenerationIntent.NONE
    }
    val wantsImage = imageIntent == ImageGenerationIntent.CREATE || imageIntent == ImageGenerationIntent.EDIT
    val nativeGeminiTurn = wantsImage && !resolvedRoute.imageGenApi.enabled && nativeAdapter == "GEMINI"
    // 与 R 版冻结会话门控保持一致：已冻结且未允许的工具不得被自动搜索/原生生图路由绕过。
    val automaticSearch = isOfficialOpenAiEndpoint(baseUrl) && usesAutomaticOpenAiSearch(wireModelId, apiStyle) &&
        intent.webSearchAllowed
    val imageToolEnabled = imageRouteAvailable && !nativeGeminiTurn && !automaticSearch &&
        intent.allowClientTools && intent.imageGenerationAllowed
    val searchRoute = AgentSearchRoute.resolve(
        baseUrl, wireModelId, apiStyle, imageToolEnabled, resolvedRoute.hasConfiguredSearchApi,
    )
    val officialDeepSeek = isOfficialDeepSeekEndpoint(baseUrl)
    return TurnToolPolicy(
        apiStyle = apiStyle,
        baseUrl = baseUrl,
        wireModelId = wireModelId,
        resolvedRoute = resolvedRoute,
        imageIntent = imageIntent,
        nativeImageAdapter = nativeAdapter,
        imageRouteAvailable = imageRouteAvailable,
        nativeGeminiTurn = nativeGeminiTurn,
        automaticSearch = automaticSearch,
        imageToolEnabled = imageToolEnabled,
        searchRoute = searchRoute,
        officialDeepSeek = officialDeepSeek,
        officialFlash = resolvedRoute.officialFlash,
        flashExtensions = officialDeepSeek && wireModelId == DEEPSEEK_FLASH,
        hasUrl = HttpLink.containsMatchIn(intent.question),
        readablePageUrls = readablePageUrls(intent.question),
        allowClientSession = intent.allowClientTools,
    )
}

/** 与 `startStream` 里 `pageUrls` 相同：最多前 6 个链接、只接受标准公共页地址。 */
private fun readablePageUrls(question: String): Set<String> =
    HttpLink.findAll(question)
        .take(6)
        .mapNotNull { publicPage(it.value.trimEnd('.', ',', '。', '，', ')', '）')) }
        .toSet()
