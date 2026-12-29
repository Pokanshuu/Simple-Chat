package com.simplechat.app.net

import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class RemoteModelMetadata(
    val name: String? = null,
    val supportsVision: Boolean? = null,
    val supportsThinking: Boolean? = null,
    val effortLevels: List<String>? = null,
    val reasoningWire: ReasoningWire? = null,
    val maxOutputTokens: Int? = null,
)

@Serializable
data class ModelCapabilityOverride(
    val vision: Boolean? = null,
    val thinking: Boolean? = null,
    val contextWindow: Int? = null,
    val reasoningWire: ReasoningWire? = null,
)

@Serializable
internal data class RemoteModelCatalog(
    val ids: List<String>,
    val contextWindows: Map<String, Int>,
    val metadata: Map<String, RemoteModelMetadata>,
)

@Serializable
private data class RemoteModelCatalogEnvelope(
    val ok: Boolean,
    val catalog: RemoteModelCatalog? = null,
    val error: String? = null,
)

/**
 * 模型发现响应解析：data/models 形态、ID 顺序与上限、上下文/输出窗口取最小、
 * vision/thinking/effort/wire 元数据推导由 Rust `model_catalog` 拥有。
 */
internal fun parseRemoteModelCatalog(json: Json, raw: String): RemoteModelCatalog {
    val payload = NativeCore.modelCatalogParse(raw)
    val envelope = runCatching {
        json.decodeFromString<RemoteModelCatalogEnvelope>(payload)
    }.getOrNull() ?: error("Invalid model listing")
    if (!envelope.ok) error(envelope.error ?: "Invalid model listing")
    return envelope.catalog ?: error("Invalid model listing")
}
