package com.simplechat.app.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class ImageGenConfig(
    val enabled: Boolean = false,
    val adapter: String = "OPENAI_IMAGES",
    val reuseChatKey: Boolean = true,
    val baseUrl: String = "",
    val modelId: String = "",
    val apiKeyEncrypted: String = "",
    val nativeResponsesEnabled: Boolean = false,
    val size: String = "1024x1024",
    val aspectRatio: String = "1:1",
    val geminiImageSize: String = "1K",
    val modelIds: List<String> = emptyList(),
    val modelCatalogBase: String = "",
) {
    override fun toString() = "ImageGenConfig(enabled=$enabled, adapter=$adapter, reuseChatKey=$reuseChatKey)"

    internal fun previewAspectRatio(adapter: String): Float? {
        return NativeCore.imagePreviewAspectRatio(adapter, size, aspectRatio).takeIf { !it.isNaN() }
    }

    internal fun connectionBase(chatBaseUrl: String): String {
        val raw = requireNotNull(NativeCore.imageConnectionBase(chatBaseUrl, baseUrl, reuseChatKey)) {
            "Native image connection returned null"
        }
        val result = apiProfileJson.parseToJsonElement(raw).jsonObject
        if (result.getValue("ok").jsonPrimitive.boolean) {
            return result.getValue("url").jsonPrimitive.content
        }
        throw IllegalArgumentException(
            when (result.getValue("error").jsonPrimitive.content) {
                "credentials" -> "Image API URL must not include credentials, a query, or a fragment"
                "keyHost" -> "Use a separate key for a different image API host"
                else -> "Invalid image API URL"
            }
        )
    }

    fun key(chatKey: String): String {
        val key = if (reuseChatKey) chatKey else SecretBox.decrypt(apiKeyEncrypted)
        require(key.isNotBlank()) { "Image API key is missing" }
        require(ApiKey.isHeaderSafe(key)) { "Image API key contains invalid characters" }
        return key
    }
}

internal fun StoredSettings.nativeImageAdapter(model: String = modelId): String? {
    return NativeCore.nativeImageAdapter(
        imageGenApi.nativeResponsesEnabled,
        imageGenApi.enabled,
        model,
        resolvedApiStyle.name,
    )
}

// Official model capabilities checked 2026-11-21. Custom Images API model IDs are user-entered.
internal const val OPENAI_DEFAULT_IMAGE_MODEL = "gpt-image-2.6-sunburst"

internal fun usesGeminiInteractions(model: String): Boolean = NativeCore.usesGeminiInteractions(model)
