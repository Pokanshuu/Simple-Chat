package com.simplechat.app.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Immutable tool contract owned by one conversation. Credentials never enter this snapshot. */
@Serializable
data class AgentSessionSnapshot(
    val schemaVersion: Int = 1,
    val providerId: String,
    val modelId: String,
    val apiStyleId: String,
    val enabledToolIds: Set<String> = emptySet(),
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun allows(toolId: String): Boolean = toolId in enabledToolIds

    companion object {
        private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        fun encode(value: AgentSessionSnapshot): String = codec.encodeToString(serializer(), value)
        fun decode(value: String?): AgentSessionSnapshot? = value?.let { runCatching { codec.decodeFromString(serializer(), it) }.getOrNull() }
    }
}
