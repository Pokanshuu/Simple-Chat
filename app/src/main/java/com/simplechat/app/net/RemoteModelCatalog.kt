package com.simplechat.app.net

import com.simplechat.core.CatalogException
import com.simplechat.core.parseModelListing
import kotlinx.serialization.Serializable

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

/**
 * 模型发现响应解析：data/models 形态、ID 顺序与上限、上下文/输出窗口取最小、
 * vision/thinking/effort/wire 元数据推导由 Rust `model_catalog` 拥有，经 UniFFI
 * 生成的 Kotlin 绑定调用（与旧 JNI 共用同一个 `libandroid_bridge.so`）。
 */
internal fun parseRemoteModelCatalog(raw: String): RemoteModelCatalog {
    val catalog = try {
        parseModelListing(raw)
    } catch (_: CatalogException.InvalidListing) {
        error("Invalid model listing")
    } catch (_: CatalogException.MissingCollection) {
        error("Model listing has no data array or models collection")
    }
    return RemoteModelCatalog(
        ids = catalog.ids,
        contextWindows = catalog.contextWindows,
        metadata = catalog.metadata.associate { item ->
            item.id to RemoteModelMetadata(
                name = item.name,
                supportsVision = item.supportsVision,
                supportsThinking = item.supportsThinking,
                effortLevels = item.effortLevels,
                reasoningWire = item.reasoningWire?.let { wire ->
                    ReasoningWire.entries.firstOrNull { it.name == wire }
                },
                maxOutputTokens = item.maxOutputTokens,
            )
        },
    )
}
