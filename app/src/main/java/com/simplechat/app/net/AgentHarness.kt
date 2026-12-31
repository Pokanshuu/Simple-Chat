package com.simplechat.app.net

import com.simplechat.core.agentSearchRouteResolve
import com.simplechat.core.webSearchStatePlan
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal enum class AgentSearchRoute {
    UNAVAILABLE, INDEPENDENT, FLASH_NATIVE, FLASH_BRIDGE, RESPONSES_NATIVE, AUTOMATIC;

    val client: Boolean get() = this == INDEPENDENT || this == FLASH_BRIDGE
    val native: Boolean get() = this == FLASH_NATIVE || this == RESPONSES_NATIVE

    companion object {
        fun resolve(baseUrl: String, modelId: String, style: ApiStyle, imageTool: Boolean, independent: Boolean): AgentSearchRoute {
            return AgentSearchRoute.valueOf(
                agentSearchRouteResolve(
                    baseUrl, modelId, style.name, imageTool, independent,
                ),
            )
        }
    }
}

/**
 * 动态联网状态（Rust `chat_ui::web_search_state`）：自动搜索、手动开关与路由支持的同源
 * **实时**判定。联网是高频控制，不再读取会话冻结快照；显示、可拨性与请求准入都按当前
 * 模型 / 协议 / profile / 开关重算。
 */
internal data class WebSearchState(
    val automatic: Boolean,
    val supports: Boolean,
    val liveSwitch: Boolean,
    val effective: Boolean,
    val canToggle: Boolean,
)

internal fun webSearchPlan(
    baseUrl: String,
    modelId: String,
    apiStyle: ApiStyle,
    hasConfiguredSearchApi: Boolean,
    manualSwitch: Boolean,
    activeProfileId: String,
    routeProfileId: String,
): WebSearchState {
    val request = buildJsonObject {
        put("baseUrl", baseUrl)
        put("modelId", modelId)
        put("apiStyle", apiStyle.name)
        put("hasConfiguredSearchApi", hasConfiguredSearchApi)
        put("manualSwitch", manualSwitch)
        put("activeProfileId", activeProfileId)
        put("routeProfileId", routeProfileId)
    }
    val value = webSearchStatePlan(request.toString())
    return WebSearchState(
        automatic = value.automatic,
        supports = value.supports,
        liveSwitch = value.liveSwitch,
        effective = value.effective,
        canToggle = value.canToggle,
    )
}

internal fun diagnosticToken(value: String?): String = value?.takeIf {
    it.length <= 128 && it.all { char -> char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-_.:/" }
} ?: "-"

/** The deliberately small tool surface exposed by chat turns. */
internal enum class AgentToolId {
    WEB_SEARCH,
    WEB_FETCH,
    IMAGE_GENERATION,
}

internal data class AgentToolRegistration(
    val id: AgentToolId,
    val wireNames: Set<String>,
    val enabled: Boolean,
)

/** Registry boundary for future skills, memory, worldbook and external tools. */
internal class AgentToolRegistry private constructor(
    private val registrations: List<AgentToolRegistration>,
) {
    fun isEnabled(name: String): Boolean = registrations.any { it.enabled && name in it.wireNames }

    fun registration(name: String): AgentToolRegistration? = registrations.firstOrNull { name in it.wireNames }

    fun enabled(): List<AgentToolRegistration> = registrations.filter { it.enabled }

    companion object {
        fun forCapabilities(capabilities: AgentCapabilities): AgentToolRegistry = AgentToolRegistry(listOf(
            AgentToolRegistration(AgentToolId.WEB_SEARCH, setOf(IndependentSearchName), capabilities.webSearch),
            AgentToolRegistration(AgentToolId.WEB_FETCH, setOf(IndependentFetchName), capabilities.webFetch),
            AgentToolRegistration(AgentToolId.IMAGE_GENERATION, setOf(imageToolDefinition.name), capabilities.imageGeneration),
        ))
    }
}

internal data class AgentCapabilities(
    val webSearch: Boolean = false,
    val webFetch: Boolean = false,
    val imageGeneration: Boolean = false,
) {
    fun exposes(tool: AgentToolId): Boolean = when (tool) {
        AgentToolId.WEB_SEARCH -> webSearch
        AgentToolId.WEB_FETCH -> webFetch
        AgentToolId.IMAGE_GENERATION -> imageGeneration
    }
}

internal data class AgentRuntimeState(
    val webConfigured: Boolean = false,
    val webFetchEnabled: Boolean = false,
    val imageConfigured: Boolean = false,
    val imageExposed: Boolean = false,
    val clientSearchEnabled: Boolean = false,
    val webSwitchOn: Boolean = false,
    val nativeSearchEnabled: Boolean = false,
    val nativeFetchEnabled: Boolean = false,
    val automaticSearchEnabled: Boolean = false,
    /**
     * This turn already spent its web budget. Tools are no longer offered, but the capability
     * exists — reporting it as `unavailable` makes the model tell users it cannot search at all.
     */
    val webBudgetExhausted: Boolean = false,
) {
    val webEnabled: Boolean get() = clientSearchEnabled || nativeSearchEnabled || automaticSearchEnabled

    val capabilities: AgentCapabilities
        get() = AgentCapabilities(
            webSearch = clientSearchEnabled,
            webFetch = webFetchEnabled,
            imageGeneration = imageExposed,
        )

    fun instruction(): String = agentCapabilityInstruction(
        webConfigured, webEnabled, webFetchEnabled || nativeFetchEnabled, imageConfigured, imageExposed, webSwitchOn,
        webBudgetExhausted,
    )
}

internal data class AgentHarnessPolicy(
    val maxRounds: Int = 4,
    val maxWebRounds: Int = 2,
    val maxImageCalls: Int = 1,
    val maxToolCallsPerRound: Int = 4,
)

/**
 * G14 per-round tool budget from the shared Rust `toolTurnBudget` op:
 * - [allowTools] false withdraws every tool for the rest of the turn;
 * - [resultCharBudget] caps the evidence text of each tool result in this round
 *   (host-side trim; 2000..12000 chars, 12000 when the window is unknown).
 * - [maxToolCallsThisRound] caps how many tool calls may execute in this round
 *   (0 when tools are withheld, 1..4 as the remaining budget tightens; 4 when
 *   the window is unknown).
 * - [turnResultCharBudget] is the cumulative evidence budget for the whole turn
 *   (4000..24000 chars); the agent loop subtracts each executed result and stops
 *   further calls when it is exhausted. [Int.MAX_VALUE] = unknown window / legacy
 *   no cumulative cap.
 * - [compactToolHistory] asks the loop to deterministically shorten older tool
 *   results (keeping [keepRecentToolResults] newest intact; older ones cut to
 *   [oldToolResultCharLimit] chars + marker) before the next request.
 */
internal data class ToolTurnBudget(
    val allowTools: Boolean = true,
    val resultCharBudget: Int = DefaultToolResultCharBudget,
    val maxToolCallsThisRound: Int = 4,
    val turnResultCharBudget: Int = Int.MAX_VALUE,
    val compactToolHistory: Boolean = false,
    val keepRecentToolResults: Int = 2,
    val oldToolResultCharLimit: Int = 600,
)

internal enum class AgentTranscriptKind {
    MODEL_TURN,
    TOOL_CALL,
    TOOL_RESULT,
    STATE_CHANGE,
}

internal data class AgentTranscriptEvent(
    val kind: AgentTranscriptKind,
    val round: Int,
    val toolId: String? = null,
    val callId: String? = null,
    val status: String? = null,
    val detail: String = "",
)

internal enum class AgentToolStatus {
    SUCCESS,
    EMPTY,
    FAILED,
    BLOCKED,
    DISABLED,
    INVALID_ARGUMENTS,
    BUDGET_EXCEEDED,
}

internal data class AgentToolOutcome(val status: AgentToolStatus, val message: String) {
    companion object {
        fun success(message: String): AgentToolOutcome = if (message.isBlank()) {
            AgentToolOutcome(AgentToolStatus.EMPTY, "The tool returned no usable evidence.")
        } else AgentToolOutcome(AgentToolStatus.SUCCESS, message)
    }
}

/**
 * Conservative "could the next agent round offer any tool?" test from the same
 * runtime capabilities the harness consumes. Used by G4 (OpenAI history
 * reasoning guard): when tools could be offered and history lacks replayable
 * reasoning, the host disables all tools for the turn.
 */
internal fun AgentRuntimeState.mayOfferTools(): Boolean =
    webEnabled || webFetchEnabled || imageExposed || nativeFetchEnabled || nativeSearchEnabled

internal data class AgentToolExecutionResult(
    val toolId: AgentToolId?,
    val status: AgentToolStatus,
    val message: String,
    val consumedImageCall: Boolean = false,
)

internal fun AgentToolExecutionResult.isUsableEvidence(): Boolean =
    status == AgentToolStatus.SUCCESS && message.isNotBlank()

/** Executes registered tools without exposing provider protocol details to the loop. */
internal class AgentToolExecutor(
    private val harness: AgentHarness,
    private val webAllowed: Boolean,
    private val imageAllowed: Boolean,
    private val session: WebResearchSession?,
    private val nativeSearch: (suspend (String) -> AgentToolOutcome)?,
    private val nativeFetch: (suspend (String) -> AgentToolOutcome)?,
    private val generateImage: (suspend (ImageToolInvocation) -> AgentToolOutcome)?,
    private val stillEnabled: (String) -> Boolean = { true },
) {
    private var imageCallConsumed = false

    suspend fun execute(name: String, arguments: String): AgentToolExecutionResult {
        val toolId = harness.toolId(name)
        if (toolId == null) return AgentToolExecutionResult(null, AgentToolStatus.BLOCKED, "Unknown tool is not registered.")
        if (!harness.knownTool(name) || !stillEnabled(name)) {
            return AgentToolExecutionResult(toolId, AgentToolStatus.DISABLED, disabledMessage(toolId))
        }
        return when (toolId) {
            AgentToolId.IMAGE_GENERATION -> {
                if (imageCallConsumed) {
                    AgentToolExecutionResult(toolId, AgentToolStatus.BUDGET_EXCEEDED, "The image tool budget is exhausted for this turn.")
                } else if (!imageAllowed || generateImage == null) {
                    AgentToolExecutionResult(toolId, AgentToolStatus.DISABLED, "Image tool is disabled for this turn. No image was generated.")
                } else {
                    val invocation = parseImageToolInvocation(arguments)
                        ?: return AgentToolExecutionResult(toolId, AgentToolStatus.INVALID_ARGUMENTS, "Invalid image tool arguments. No image was generated.")
                    imageCallConsumed = true
                    try {
                        val outcome = generateImage(invocation)
                        AgentToolExecutionResult(toolId, outcome.status, outcome.message, consumedImageCall = true)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        AgentToolExecutionResult(toolId, AgentToolStatus.FAILED, "Image generation failed. No image was attached. Tell the user they can retry.", consumedImageCall = true)
                    }
                }
            }
            AgentToolId.WEB_SEARCH, AgentToolId.WEB_FETCH -> {
                if (!webAllowed) AgentToolExecutionResult(toolId, AgentToolStatus.DISABLED, "This web tool is disabled for this turn. No web request was made.")
                else runWeb(name, arguments, toolId)
            }
        }
    }

    private suspend fun runWeb(name: String, arguments: String, toolId: AgentToolId): AgentToolExecutionResult {
        val parameter = if (name == IndependentSearchName) "query" else "url"
        val value = webToolArgument(arguments, parameter)
            ?: return AgentToolExecutionResult(toolId, AgentToolStatus.INVALID_ARGUMENTS, "Invalid tool arguments: supply $parameter.")
        return try {
            val outcome = when {
                session != null -> session.execute(name, arguments)
                name == IndependentSearchName && nativeSearch != null -> nativeSearch(ServiceApi.query(value))
                name == IndependentFetchName && nativeFetch != null -> nativeFetch(value)
                else -> AgentToolOutcome(AgentToolStatus.FAILED, "No executor is available for this web tool.")
            }
            AgentToolExecutionResult(toolId, outcome.status, outcome.message)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            AgentToolExecutionResult(toolId, AgentToolStatus.FAILED, "Web tool failed. No evidence was obtained.")
        }
    }

    private fun disabledMessage(toolId: AgentToolId): String = when (toolId) {
        AgentToolId.IMAGE_GENERATION -> "Image tool is disabled for this turn. No image was generated."
        AgentToolId.WEB_SEARCH, AgentToolId.WEB_FETCH -> "This web tool is disabled for this turn. No web request was made."
    }
}

/** Ephemeral per-turn audit trail; persistence can be added without changing the loop API. */
internal class AgentTranscript {
    private val entries = mutableListOf<AgentTranscriptEvent>()
    val events: List<AgentTranscriptEvent> get() = entries.toList()

    fun add(event: AgentTranscriptEvent) {
        entries += event
    }
}

/**
 * Whether a search-switch flip should abort and resend the in-flight request.
 *
 * Only "off → on" matters (turning it off is handled by the executor refusing the call), and only
 * while nothing visible has been produced: retracting text the user already read is worse than
 * finishing the turn and letting the next round see the new state.
 */
internal fun shouldRestartForSearchSwitch(
    startedEnabled: Boolean,
    currentEnabled: Boolean,
    canSearch: Boolean,
    bodyCommitted: Boolean,
    toolCalled: Boolean,
): Boolean = canSearch && !startedEnabled && currentEnabled && !bodyCommitted && !toolCalled

/** Runtime guard shared by tool exposure and execution. */
internal class AgentHarness(    private val capabilities: AgentCapabilities,
    val policy: AgentHarnessPolicy = AgentHarnessPolicy(),
) {
    private val registry = AgentToolRegistry.forCapabilities(capabilities)

    fun canOfferWeb(round: Int): Boolean =
        (capabilities.webSearch || capabilities.webFetch) && round < policy.maxWebRounds

    fun canOfferImage(imageCalls: Int): Boolean =
        capabilities.imageGeneration && imageCalls < policy.maxImageCalls

    fun knownTool(name: String): Boolean = registry.isEnabled(name)

    fun toolId(name: String): AgentToolId? = when (name) {
        IndependentSearchName -> AgentToolId.WEB_SEARCH
        IndependentFetchName -> AgentToolId.WEB_FETCH
        imageToolDefinition.name -> AgentToolId.IMAGE_GENERATION
        else -> null
    }
}
