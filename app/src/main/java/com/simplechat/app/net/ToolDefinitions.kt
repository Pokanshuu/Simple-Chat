package com.simplechat.app.net

import com.simplechat.app.data.apiProfileJson
import com.simplechat.core.toolDefinitionsPlan
import com.simplechat.core.toolRuntimeInstruction
import com.simplechat.core.toolWebTools
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 工具声明 / 英文指令 / wire 名称的 **FFI 适配**（P0-6）。
 *
 * 唯一来源是 Rust `chat_runtime::tool_definitions`：真实请求（OpenAI / Responses /
 * Anthropic 装配）、上下文估算（`tool_context`）与运行时分发都读同一张表。
 * 这里只把表缓存成 Kotlin DTO；`webTools` 的开关筛选与 `agentCapabilityInstruction`
 * 的状态文案也由 Rust 计算。没有 Kotlin 文案/名称/schema fallback。
 */
@Serializable
internal data class ToolNames(
    val independentSearch: String,
    val independentFetch: String,
    val independentSearchKind: String,
    val generateImage: String,
    val deepseekWebSearch: String,
    val deepseekReadUrl: String,
)

@Serializable
internal data class ToolInstructions(
    val imageTool: String,
    val serverSearch: String,
    val webTarget: String,
    val webTool: String,
    val webAnswer: String,
    val imageAnswer: String,
    val textAnswerRecovery: String,
)

@Serializable
internal data class ToolDefinitionsTable(
    val names: ToolNames,
    val instructions: ToolInstructions,
    val imageTool: FunctionDefinitionDto,
    val webToolDefinitions: List<FunctionDefinitionDto>,
    val clientToolNames: List<String>,
)

private val toolTable: ToolDefinitionsTable by lazy {
    val raw = toolDefinitionsPlan("{}") ?: error("Native tool definitions returned null")
    apiProfileJson.decodeFromString<ToolDefinitionsTable>(raw)
}

internal val IndependentSearchName: String get() = toolTable.names.independentSearch
internal val IndependentFetchName: String get() = toolTable.names.independentFetch
internal val IndependentSearchKind: String get() = toolTable.names.independentSearchKind

internal val imageToolDefinition: FunctionDefinitionDto get() = toolTable.imageTool
/** 两个独立联网工具定义（search、fetch），顺序固定。 */
internal val definitions: List<FunctionDefinitionDto> get() = toolTable.webToolDefinitions
internal val clientToolNames: Set<String> get() = toolTable.clientToolNames.toSet()

internal val imageToolInstruction: String get() = toolTable.instructions.imageTool
internal val serverSearchInstruction: String get() = toolTable.instructions.serverSearch
internal val webTargetInstruction: String get() = toolTable.instructions.webTarget
internal val webToolInstruction: String get() = toolTable.instructions.webTool
internal val webAnswerInstruction: String get() = toolTable.instructions.webAnswer
internal val imageAnswerInstruction: String get() = toolTable.instructions.imageAnswer
internal val textAnswerRecoveryInstruction: String get() = toolTable.instructions.textAnswerRecovery

/** 独立联网工具按当前轮开关筛选（规则在 Rust `toolWebTools`）。 */
internal fun webTools(
    enabled: Boolean,
    fetch: Boolean = true,
    search: Boolean = true,
): List<FunctionDefinitionDto> =
    apiProfileJson.decodeFromString(toolWebTools(enabled, fetch, search))

/**
 * 本轮运行时工具状态说明（Rust `toolRuntimeInstruction`）。
 *
 * 参数与旧 Kotlin 版本一致；状态词、条件分支与拼接顺序全部在 Rust。
 */
internal fun agentCapabilityInstruction(
    webConfigured: Boolean,
    webEnabled: Boolean,
    webFetchEnabled: Boolean = webEnabled,
    imageConfigured: Boolean,
    imageExposed: Boolean,
    webSwitchOn: Boolean = webEnabled,
    webBudgetExhausted: Boolean = false,
): String {
    val request = buildJsonObject {
        put("webConfigured", webConfigured)
        put("webEnabled", webEnabled)
        put("webFetchEnabled", webFetchEnabled)
        put("imageConfigured", imageConfigured)
        put("imageExposed", imageExposed)
        put("webSwitchOn", webSwitchOn)
        put("webBudgetExhausted", webBudgetExhausted)
    }
    return toolRuntimeInstruction(request.toString())
        ?: error("Native tool runtime instruction returned null")
}
