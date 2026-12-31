package com.simplechat.app.net

/**
 * 现代模型（Claude adaptive / GPT）基线与模型 id 归一化。
 *
 * 规则单一来源在 Rust `chat_core::model_registry` 与 `chat_runtime`；
 * 本文件只保留平台侧 `ClaudeAdaptiveModel` 契约和薄 FFI 适配。
 */

/** 平台侧视图：Rust `chat_core::model_registry::ClaudeAdaptiveModel` 的字段映射。 */
internal data class ClaudeAdaptiveModel(
    val contextWindow: Int,
    val outputTokens: Int,
    val efforts: List<String>,
    val acceptsTemperature: Boolean = false,
    val explicitDisplay: Boolean = true,
    val canDisableThinking: Boolean = true,
)

internal fun claudeAdaptiveModel(id: String): ClaudeAdaptiveModel? =
    com.simplechat.core.claudeAdaptiveModel(id)?.let { model ->
        ClaudeAdaptiveModel(
            contextWindow = model.contextWindow,
            outputTokens = model.outputTokens,
            efforts = model.efforts,
            acceptsTemperature = model.acceptsTemperature,
            explicitDisplay = model.explicitDisplay,
            canDisableThinking = model.canDisableThinking,
        )
    }

internal fun modernClaudeBaseline(id: String): ModelInfo? =
    com.simplechat.core.modernClaudeBaseline(id)?.toModelInfo()

internal fun modernGptBaseline(id: String): ModelInfo? =
    com.simplechat.core.modernGptBaseline(id)?.toModelInfo()

internal fun normalizedOpenAiModel(id: String): String = com.simplechat.core.normalizedOpenAiModel(id)

internal fun usesAutomaticOpenAiSearch(modelId: String, style: ApiStyle): Boolean =
    com.simplechat.core.usesAutomaticOpenAiSearch(modelId, style.name)

internal fun supportsOpenAiSearchTool(baseUrl: String, modelId: String, style: ApiStyle): Boolean =
    com.simplechat.core.supportsOpenAiSearchTool(baseUrl, modelId, style.name)
