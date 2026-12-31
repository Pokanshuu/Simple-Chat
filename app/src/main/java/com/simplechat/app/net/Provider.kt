package com.simplechat.app.net

import androidx.annotation.StringRes
import com.simplechat.app.R
import com.simplechat.app.data.Res
import kotlinx.serialization.Serializable

/**
 * 服务商。三选一，见设计文档 §5.2。
 *
 * 统一走 OpenAI 兼容 `/chat/completions`，只做这一个适配器。
 * 默认 Base URL / 默认模型 / model listing 鉴权由 Rust `chat_core::model_registry` 拥有。
 */
enum class ProviderKind(
    @StringRes private val nameRes: Int,
) {
    DEEPSEEK(
        nameRes = R.string.provider_name_deepseek,
    ),
    OPENCODE_GO(
        nameRes = R.string.provider_name_opencode,
    ),
    CUSTOM(
        nameRes = R.string.provider_name_custom,
    ),
    ;

    /** 默认 Base URL；单一来源在 Rust `chat_core::model_registry`。 */
    val defaultBaseUrl: String get() = com.simplechat.core.providerDefaultBaseUrl(name)

    /** 默认模型 id；单一来源在 Rust。 */
    val defaultModel: String get() = com.simplechat.core.providerDefaultModel(name)

    /** 模型列表接口是否需要鉴权；单一来源在 Rust（OpenCode Go 的 `/models` 无需鉴权）。 */
    val modelListNeedsAuth: Boolean get() = com.simplechat.core.providerModelListNeedsAuth(name)

    /** 显示名，随界面语言取（`provider_name_*`）。 */
    val displayName: String get() = Res.get(nameRes)
}

/**
 * 模型能力。驱动 UI（例如不具备识图能力时不显示输入区的 ⊕）与参数条件显示（§5.4）。
 *
 * 能力不全的模型（尤其自定义端点）由用户在设置里手动勾选覆盖。
 * 推导规则单一来源在 Rust `chat_core::model_registry`；此类型只保留平台/序列化契约。
 */
@Serializable
enum class ReasoningWire {
    DEEPSEEK, EFFORT, REASONING_OBJECT, ENABLE_THINKING,
    ;

    companion object {
        /**
         * 显式关闭思考的档位。Rust 的权威集合是
         * `chat_core::model_registry::ReasoningWire::OFF_LEVELS`，`resolve/minimum/disabled`
         * 规则已经不再读取这里；保留该集合只因 UI 支持判定（ChatViewModel / InputPanels）
         * 仍在使用，待其迁入 Rust 后删除。
         */
        internal val offLevels = setOf("none", "off", "disabled")
    }
}

data class ModelInfo(
    val id: String,
    val displayName: String = id,
    val supportsVision: Boolean = false,
    val supportsThinking: Boolean = false,
    /** 上下文窗口，用于占用进度条、发送预算与压缩分批（§9.1.1③）。 */
    val contextWindow: Int = DEFAULT_CONTEXT_WINDOW,
    val maxOutputTokens: Int? = null,
    val effortLevels: List<String>? = null,
    val reasoningWire: ReasoningWire = ReasoningWire.DEEPSEEK,
    val completionTokenField: Boolean = false,
) {
    /** 输出预算钳制：规则在 Rust `clamp_output_tokens`。 */
    fun clampOutputTokens(requested: Int?): Int? =
        com.simplechat.core.clampOutputTokens(requested, maxOutputTokens)

    /** 关闭思考时要发送的 effort：规则在 Rust `disabled_reasoning_effort`。 */
    internal fun disabledReasoningEffort(): String? =
        com.simplechat.core.disabledReasoningEffort(
            id,
            supportsThinking,
            reasoningWire.name,
            effortLevels,
        )

    /** 思考开启时强制保留的最低 effort：规则在 Rust `minimum_required_effort`。 */
    internal fun minimumRequiredEffort(): String? =
        com.simplechat.core.minimumRequiredEffort(
            id,
            supportsThinking,
            reasoningWire.name,
            effortLevels,
        )

    /** 匹配最近的可选 effort（保留已选档位）：规则在 Rust `resolve_reasoning_effort`。 */
    fun resolveReasoningEffort(requested: String?): String? =
        com.simplechat.core.resolveReasoningEffort(requested, effortLevels)

    companion object {
        /** 未知模型的保守上下文窗口；单一来源在 Rust `DEFAULT_CONTEXT_WINDOW`。 */
        val DEFAULT_CONTEXT_WINDOW: Int get() = com.simplechat.core.defaultContextWindow()
    }
}

/**
 * 已知模型能力目录与推导的 Kotlin 薄适配。
 *
 * 内置表（DeepSeek 2 条 + OpenCode Go 32 条）、`allKnown` 先到先得、
 * manual > remote > baseline 合并、`pickerModels` 顺序/去重、Gemini/Claude/GPT
 * 基线规则全部在 Rust `chat_core::model_registry`；这里只做 FFI 类型映射，
 * 不保留第二套规则或 fallback。
 */
object ModelCatalog {

    fun knownModels(kind: ProviderKind): List<ModelInfo> =
        com.simplechat.core.knownModels(kind.name).map { it.toModelInfo() }

    fun find(
        kind: ProviderKind,
        modelId: String,
        contextWindows: Map<String, Int> = emptyMap(),
        metadata: Map<String, RemoteModelMetadata> = emptyMap(),
        overrides: Map<String, ModelCapabilityOverride> = emptyMap(),
    ): ModelInfo = com.simplechat.core.resolveModelInfo(
        kind.name,
        modelId,
        contextWindows,
        metadata.mapValues { it.value.toFfiModelMetadata() },
        overrides.mapValues { it.value.toFfiOverride() },
    ).toModelInfo()

    fun merge(kind: ProviderKind, remoteIds: List<String>): List<ModelInfo> =
        com.simplechat.core.mergeModels(kind.name, remoteIds).map { it.toModelInfo() }

    fun pickerModels(
        kind: ProviderKind,
        remoteIds: List<String>,
        contextWindows: Map<String, Int> = emptyMap(),
        metadata: Map<String, RemoteModelMetadata> = emptyMap(),
        overrides: Map<String, ModelCapabilityOverride> = emptyMap(),
    ): List<ModelInfo> = com.simplechat.core.pickerModels(
        kind.name,
        remoteIds,
        contextWindows,
        metadata.mapValues { it.value.toFfiModelMetadata() },
        overrides.mapValues { it.value.toFfiOverride() },
    ).map { it.toModelInfo() }
}

internal fun com.simplechat.core.ModelInfo.toModelInfo(): ModelInfo = ModelInfo(
    id = id,
    displayName = displayName,
    supportsVision = supportsVision,
    supportsThinking = supportsThinking,
    contextWindow = contextWindow,
    maxOutputTokens = maxOutputTokens,
    effortLevels = effortLevels,
    reasoningWire = ReasoningWire.valueOf(reasoningWire),
    completionTokenField = completionTokenField,
)

internal fun RemoteModelMetadata.toFfiModelMetadata(): com.simplechat.core.RemoteModelMetadata =
    com.simplechat.core.RemoteModelMetadata(
        name = name,
        supportsVision = supportsVision,
        supportsThinking = supportsThinking,
        effortLevels = effortLevels,
        reasoningWire = reasoningWire?.name,
        maxOutputTokens = maxOutputTokens,
    )

internal fun ModelCapabilityOverride.toFfiOverride(): com.simplechat.core.ModelCapabilityOverride =
    com.simplechat.core.ModelCapabilityOverride(
        vision = vision,
        thinking = thinking,
        contextWindow = contextWindow,
        reasoningWire = reasoningWire?.name,
    )

internal fun isOfficialOpenAiEndpoint(baseUrl: String): Boolean =
    com.simplechat.core.isOfficialOpenaiEndpoint(baseUrl)

/**
 * 是否需要在请求里打 `cache_control` 断点。
 *
 * 只有 `api.anthropic.com` 把提示词缓存做成**显式计费**：不打断点就没有缓存命中。
 * DeepSeek 的兼容端点走自动上下文缓存，发这个字段既无收益、多一个被网关拒绝的风险。
 */
internal fun supportsAnthropicPromptCaching(baseUrl: String): Boolean =
    com.simplechat.core.supportsAnthropicPromptCaching(baseUrl)

internal fun normalizedGeminiModel(id: String): String = com.simplechat.core.normalizedGeminiModel(id)

const val DEEPSEEK_FLASH = "deepseek-flash"
const val DEEPSEEK_PRO = "deepseek-v4-pro"

internal fun adjustableTopP(model: String, thinking: Boolean): Boolean =
    if (model == DEEPSEEK_PRO) !thinking else thinking

/** Old onboarding versions saved a gateway ID in official profiles. */
internal fun effectiveModelId(baseUrl: String, id: String): String =
    com.simplechat.core.effectiveModelId(baseUrl, id)

/** Only strip known API routes on the official host. Preserve /beta and gateway prefixes. */
internal fun officialChatRoot(baseUrl: String): String? {
    return com.simplechat.core.officialChatRoot(baseUrl)
}

/** 服务商配置。 */
data class ProviderConfig(
    val kind: ProviderKind,
    val baseUrl: String = kind.defaultBaseUrl,
    val model: ModelInfo = ModelCatalog.find(kind, kind.defaultModel),
)

/**
 * OpenCode Go 要求必填 `x-opencode-session` 请求头，否则直接 400：
 *
 * ```
 * {"error":{"type":"MissingSessionID",
 *           "message":"... Request is missing x-opencode-session and cannot be routed efficiently."}}
 * ```
 *
 * 该头用于路由与流量识别，取一个**安装级稳定标识**即可（不随请求变化）。
 * 官方另要求客户端「明确标识自身，不要用宽泛的 User-Agent」。
 */
fun ProviderKind.headersFor(sessionId: String): Map<String, String> = when (this) {
    ProviderKind.OPENCODE_GO -> mapOf("x-opencode-session" to sessionId)
    ProviderKind.DEEPSEEK, ProviderKind.CUSTOM -> emptyMap()
}

/**
 * 通信协议通道（设计文档 §5.1，v1.9 起由单通道改为双通道）。
 *
 * | 通道 | 端点 | 能拿到什么 |
 * |---|---|---|
 * | [OPENAI] | `/chat/completions` | 正文、`reasoning_content`、`reasoning_effort` 三档思考强度 |
 * | [ANTHROPIC] | `/anthropic/v1/messages` | 联网搜索、链接阅读、正文引用、服务端标题、时间地点提醒 |
 *
 * 官方 Chat Demo 的全部扩展能力只在后者上提供，而前者覆盖面更广
 * （OpenCode Go / 自建端点）。两者**并存**，由用户与端点共同决定走哪条。
 */
enum class ApiStyle {
    OPENAI,
    OPENAI_RESPONSES,
    ANTHROPIC;

    companion object {
        /**
         * 实际走哪条通道。
         *
         * `AUTO` 的判据是**端点**而不是"当前模型"：
         * - `provider = DEEPSEEK` 且 Base URL 仍指向官方端点 → 扩展通道；
         * - 其余（OpenCode Go、自建、以及把 DeepSeek 的 Base URL 改成自家网关的）→ OpenAI 兼容。
         *
         * 为什么还要看 Base URL：`provider = DEEPSEEK` 只是个"预设"，
         * 用户可以把它改成任何地址。那种情况下扩展端点不存在，猜过去就是**每一次请求都 404**，
         * 而"没拿到搜索能力"只是少个功能 —— 两害相权，默认走覆盖面最广的那条。
         * 用户确实需要扩展能力时，在设置里把通道显式设成 Anthropic 即可。
         *
         * Round 176: the rule (including the OkHttp URL subset) lives in
         * `chat_runtime::settings_routing`; this is a thin UniFFI adapter only.
         */
        fun resolve(kind: ProviderKind, configuredId: String?, baseUrl: String): ApiStyle =
            ApiStyle.valueOf(
                com.simplechat.core.apiStyleResolve(kind.name, configuredId.orEmpty(), baseUrl),
            )
    }
}

/** 拼装 `/chat/completions` 地址，兼容用户填不填 `/v1`、末尾带不带斜杠。 */
fun chatCompletionsUrl(baseUrl: String): String = com.simplechat.core.chatCompletionsUrl(baseUrl)

/** 拼装 `/models` 地址。 */
fun modelsUrl(baseUrl: String): String = com.simplechat.core.modelsUrl(baseUrl)
internal fun openAiVersionedBase(baseUrl: String): String = com.simplechat.core.openAiVersionedBase(baseUrl)

/**
 * Base URL 是否指向 **DeepSeek 官方域**。
 *
 * 官方扩展能力（Anthropic 扩展字段、服务端标题、`/v1/tools/tts` 语音）只在
 * `api.deepseek.com` 上提供；用户把 Base URL 改成自建网关后，这些字段/端点
 * 发出去只会 400 或 404。所有"要不要发官方专有东西"的判断都走这一个函数。
 */
fun isOfficialDeepSeekEndpoint(baseUrl: String): Boolean =
    com.simplechat.core.isOfficialDeepseekEndpoint(baseUrl)
