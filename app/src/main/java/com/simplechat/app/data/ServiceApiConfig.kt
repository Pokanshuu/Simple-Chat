package com.simplechat.app.data

import com.simplechat.core.serviceApiEndpoint

import com.simplechat.app.R
import kotlinx.serialization.Serializable

/** Stored per chat profile. Independent credentials are always encrypted at rest. */
@Serializable
data class ServiceApiConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val reuseChatKey: Boolean = true,
    val apiKeyEncrypted: String = "",
    val searchPath: String = "/v1/tools/search",
    val fetchPath: String = "/v1/tools/fetch",
    val filesPath: String = "/files",
    val count: Int = 5,
    val purpose: String = "text_recognition",
    val longTextChars: Int = 16_000,
) {
    override fun toString() = "ServiceApiConfig(enabled=$enabled, reuseChatKey=$reuseChatKey)"

    fun endpoint(chatBaseUrl: String, path: String): String {
        return serviceApiEndpoint(chatBaseUrl, baseUrl, path)
            ?: throw AppTextException(R.string.service_invalid_url)
    }

    fun key(chatKey: String): String {
        val key = if (reuseChatKey) chatKey else SecretBox.decrypt(apiKeyEncrypted)
        if (key.isBlank()) throw AppTextException(R.string.service_key_missing)
        if (!ApiKey.isHeaderSafe(key)) throw AppTextException(R.string.error_api_key_chars)
        return key
    }
}
