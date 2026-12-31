package com.simplechat.app.ui.chat

import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.apiProfileJson
import com.simplechat.core.toolPolicyPlan
import com.simplechat.core.turnToolPolicyPlan
import com.simplechat.app.net.AgentRuntimeState
import com.simplechat.app.net.AgentSearchRoute
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ImageGenerationIntent
import com.simplechat.app.net.ToolTurnBudget
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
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
        val raw = toolPolicyPlan(request.toString())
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
 * P1-1：全部组合规则（provider 默认 base、模型别名、原生适配器、图片路由、图片意图、
 * 自动搜索、工具准入、搜索路由、官方域/Flash 判定、URL 识别与最多 6 个可读页）都在
 * Rust `chat_runtime::tool_policy::turn_tool_policy_plan`；这里只收集发送前的路由快照、
 * 问题与 intent 并映射 FFI 结果，不再保留第二套条件或 fallback。
 */
internal fun resolveTurnToolPolicyPlan(
    settings: ConversationSettings,
    route: StoredSettings,
    apiStyle: ApiStyle,
    intent: TurnIntentContext,
): TurnToolPolicy {
    val request = buildJsonObject {
        put("providerId", route.providerId)
        put("baseUrl", route.baseUrl)
        // 与旧实现一致：wire model 取当前会话模型 id（可能是旧别名），不是 route.modelId。
        put("modelId", settings.model.id)
        put("apiStyle", apiStyle.name)
        put("apiStyleId", route.apiStyleId)
        put("imageGenApi", buildJsonObject {
            put("enabled", route.imageGenApi.enabled)
            put("modelId", route.imageGenApi.modelId)
            put("nativeResponsesEnabled", route.imageGenApi.nativeResponsesEnabled)
        })
        put("searchApi", buildJsonObject {
            put("enabled", route.searchApi.enabled)
            put("reuseChatKey", route.searchApi.reuseChatKey)
            put("baseUrl", route.searchApi.baseUrl)
            put("searchPath", route.searchApi.searchPath)
        })
        // 只送“是否存在”，密钥本身不过 FFI。
        put("chatKeyPresent", route.apiKey.isNotBlank())
        put("encryptedKeyPresent", route.searchApi.apiKeyEncrypted.isNotBlank())
        put("question", intent.question)
        put("hasAttachedImages", intent.hasAttachedImages)
        put("hasPreviousGeneratedImage", intent.hasPreviousGeneratedImage)
        put("allowClientTools", intent.allowClientTools)
        put("imageGenerationAllowed", intent.imageGenerationAllowed)
    }
    val plan = turnToolPolicyPlan(request.toString())
        ?: error("Native turn tool policy returned null")
    return TurnToolPolicy(
        apiStyle = ApiStyle.valueOf(plan.apiStyle),
        baseUrl = plan.baseUrl,
        wireModelId = plan.wireModelId,
        // 纯字段映射：旧实现为 route.copy(baseUrl = baseUrl, modelId = wireModelId)。
        resolvedRoute = route.copy(baseUrl = plan.baseUrl, modelId = plan.wireModelId),
        imageIntent = ImageGenerationIntent.valueOf(plan.imageIntent),
        nativeImageAdapter = plan.nativeImageAdapter,
        imageRouteAvailable = plan.imageRouteAvailable,
        nativeGeminiTurn = plan.nativeGeminiTurn,
        automaticSearch = plan.automaticSearch,
        imageToolEnabled = plan.imageToolEnabled,
        searchRoute = AgentSearchRoute.valueOf(plan.searchRoute),
        officialDeepSeek = plan.officialDeepseek,
        officialFlash = plan.officialFlash,
        flashExtensions = plan.flashExtensions,
        hasUrl = plan.hasUrl,
        readablePageUrls = plan.readablePageUrls.toSet(),
        allowClientSession = plan.allowClientSession,
    )
}

/**
 * G11 shared image-generation admission for **all** app-initiated image paths.
 *
 * Rust `tool_policy::image_admission` (reusing `toolPolicyPlan`, op `imageAdmission`)
 * combines the frozen `image_generation` contract with the current image route:
 * - `allowExplicit`: explicit image mode / retry (contract ∧ route available);
 * - `allowAutoTool`: automatic model tool (same rule as [resolveTurnToolPolicyPlan]);
 * - `allowNativeDirect`: direct native Gemini image turn (contract ∧ Gemini route,
 *   no separate image API).
 * Swift calls the same op, so the explicit/native paths can no longer bypass the
 * frozen contract (old G11).
 */
internal data class ImageAdmission(
    val allowExplicit: Boolean,
    val allowAutoTool: Boolean,
    val allowNativeDirect: Boolean,
    val contractAllowed: Boolean,
    val routeAvailable: Boolean,
    val reason: String,
)

internal fun imageAdmissionPlan(
    settings: ConversationSettings,
    route: StoredSettings,
    apiStyle: ApiStyle,
    imageGenerationAllowed: Boolean,
): ImageAdmission {
    val request = buildJsonObject {
        put("op", "imageAdmission")
        put("providerId", route.providerId)
        put("baseUrl", route.baseUrl)
        put("modelId", settings.model.id)
        put("apiStyle", apiStyle.name)
        put("apiStyleId", route.apiStyleId)
        put("imageGenApi", buildJsonObject {
            put("enabled", route.imageGenApi.enabled)
            put("modelId", route.imageGenApi.modelId)
            put("nativeResponsesEnabled", route.imageGenApi.nativeResponsesEnabled)
        })
        put("imageGenerationAllowed", imageGenerationAllowed)
    }
    val raw = toolPolicyPlan(request.toString())
        ?: error("Native image admission plan returned null")
    val plan = apiProfileJson.parseToJsonElement(raw).jsonObject
    return ImageAdmission(
        allowExplicit = plan.getValue("allowExplicit").jsonPrimitive.boolean,
        allowAutoTool = plan.getValue("allowAutoTool").jsonPrimitive.boolean,
        allowNativeDirect = plan.getValue("allowNativeDirect").jsonPrimitive.boolean,
        contractAllowed = plan.getValue("contractAllowed").jsonPrimitive.boolean,
        routeAvailable = plan.getValue("routeAvailable").jsonPrimitive.boolean,
        reason = plan.getValue("reason").jsonPrimitive.content,
    )
}

/**
 * G14 in-turn tool budget (shared rule in Rust `tool_policy::plan` op
 * `toolTurnBudget`): before each agent round, decide whether tools may still be
 * offered given the model window, the pre-turn prompt estimate and the live
 * tool history already accumulated in this turn. The Rust rule reserves 10% of
 * the window (at least 1024 tokens) for the next model answer; an unknown
 * window (<= 0) preserves the old "allow" behaviour. It also returns
 * `resultCharBudget` (2000..12000 chars) for capping the next tool result and
 * `maxToolCallsThisRound` (0..4) for limiting how many tool calls run this round.
 * Swift calls the same `toolPolicyPlan` op — no new FFI export.
 */
internal fun toolTurnBudget(
    windowTokens: Int,
    usedTokens: Int,
    liveToolHistoryTokens: Int,
): ToolTurnBudget {
    val request = buildJsonObject {
        put("op", "toolTurnBudget")
        put("windowTokens", windowTokens)
        put("usedTokens", usedTokens)
        put("liveToolHistoryTokens", liveToolHistoryTokens)
    }
    val raw = toolPolicyPlan(request.toString())
        ?: error("Native tool budget plan returned null")
    val plan = apiProfileJson.parseToJsonElement(raw).jsonObject
    return ToolTurnBudget(
        allowTools = plan.getValue("allowTools").jsonPrimitive.boolean,
        resultCharBudget = plan.getValue("resultCharBudget").jsonPrimitive.int,
        maxToolCallsThisRound = plan.getValue("maxToolCallsThisRound").jsonPrimitive.int,
        turnResultCharBudget = plan["turnResultCharBudget"]?.jsonPrimitive?.intOrNull ?: Int.MAX_VALUE,
        compactToolHistory = plan.getValue("compactToolHistory").jsonPrimitive.boolean,
        keepRecentToolResults = plan.getValue("keepRecentToolResults").jsonPrimitive.int,
        oldToolResultCharLimit = plan.getValue("oldToolResultCharLimit").jsonPrimitive.int,
    )
}

internal fun toolTurnBudgetAllowsTools(
    windowTokens: Int,
    usedTokens: Int,
    liveToolHistoryTokens: Int,
): Boolean = toolTurnBudget(windowTokens, usedTokens, liveToolHistoryTokens).allowTools
