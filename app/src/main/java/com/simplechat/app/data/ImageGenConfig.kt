package com.simplechat.app.data

import com.simplechat.core.imageConnectionBase
import com.simplechat.core.imagePreviewAspectRatio
import kotlinx.serialization.Serializable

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
        return imagePreviewAspectRatio(adapter, size, aspectRatio)
    }

    internal fun connectionBase(chatBaseUrl: String): String {
        val result = imageConnectionBase(chatBaseUrl, baseUrl, reuseChatKey)
        if (result.ok) {
            return result.url ?: throw IllegalArgumentException("Invalid image API URL")
        }
        throw IllegalArgumentException(
            when (result.error) {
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
    return com.simplechat.core.nativeImageAdapter(
        imageGenApi.nativeResponsesEnabled,
        imageGenApi.enabled,
        model,
        resolvedApiStyle.name,
    )
}

internal fun usesGeminiInteractions(model: String): Boolean = com.simplechat.core.usesGeminiInteractions(model)
