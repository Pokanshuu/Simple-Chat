package com.simplechat.app.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Result of reading the persisted agent contract.
 *
 * An absent/blank column is a legacy conversation (no contract). A non-blank value that is
 * malformed, incomplete, or written by an unsupported schema is [Invalid] — never silently
 * treated as legacy, so callers can fail closed instead of un-freezing tools.
 */
sealed interface AgentSessionRead {
    /** Column is null or blank: a conversation created before tools were frozen. */
    data object Legacy : AgentSessionRead

    data class Valid(val snapshot: AgentSessionSnapshot) : AgentSessionRead

    /** Non-blank data that cannot be trusted. Callers must disable tools and report it. */
    data class Invalid(val reason: String) : AgentSessionRead
}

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
        /** The only schema this build can honour. Any other version is rejected by [parse]. */
        const val SCHEMA_VERSION = 1

        const val TOOL_WEB_SEARCH = "web_search"
        const val TOOL_IMAGE_GENERATION = "image_generation"
        const val TOOL_CROSS_CHAT_MEMORY = "cross_chat_memory"

        private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /**
         * A contract that permits no tool, for cases where the stored contract cannot be
         * trusted (or is not loaded yet). Freezing an empty set is the fail-closed state:
         * every existing [allows] gate then refuses its tool.
         */
        fun failClosed(
            providerId: String,
            modelId: String,
            apiStyleId: String,
            createdAt: Long = System.currentTimeMillis(),
        ): AgentSessionSnapshot = AgentSessionSnapshot(
            schemaVersion = SCHEMA_VERSION,
            providerId = providerId,
            modelId = modelId,
            apiStyleId = apiStyleId,
            enabledToolIds = emptySet(),
            createdAt = createdAt,
        )

        fun encode(value: AgentSessionSnapshot): String = codec.encodeToString(serializer(), value)

        /**
         * Read a persisted contract without collapsing "no contract" and "broken contract".
         *
         * - null/blank → [AgentSessionRead.Legacy] (pre-v19 conversations)
         * - a JSON object with an explicit integer `schemaVersion == 1` and all required
         *   fields → [AgentSessionRead.Valid]
         * - malformed JSON, non-object JSON, missing required fields, a missing/non-integer
         *   `schemaVersion`, or any other version → [AgentSessionRead.Invalid]
         *
         * `schemaVersion` is required rather than defaulted: every snapshot written by
         * [encode] carries it, so a value without one cannot prove which schema it follows.
         */
        fun parse(value: String?): AgentSessionRead {
            if (value.isNullOrBlank()) return AgentSessionRead.Legacy
            val element = runCatching { codec.parseToJsonElement(value) }.getOrNull()
                ?: return AgentSessionRead.Invalid("malformed_json")
            val root = element as? JsonObject
                ?: return AgentSessionRead.Invalid("not_a_json_object")
            val version = root["schemaVersion"] as? JsonPrimitive
                ?: return AgentSessionRead.Invalid("missing_schema_version")
            // Reject `"schemaVersion": "1"` and `true`: only a JSON integer counts.
            if (version.isString) return AgentSessionRead.Invalid("invalid_schema_version")
            val number = version.intOrNull ?: return AgentSessionRead.Invalid("invalid_schema_version")
            if (number != SCHEMA_VERSION) {
                return AgentSessionRead.Invalid("unsupported_schema_version:$number")
            }
            val snapshot = runCatching { codec.decodeFromJsonElement(serializer(), root) }.getOrNull()
                ?: return AgentSessionRead.Invalid("invalid_snapshot")
            return AgentSessionRead.Valid(snapshot)
        }

        /**
         * Legacy helper that cannot tell "no contract" from "broken contract": both return
         * null. Kept so existing callers keep compiling; new code must use [parse] and fail
         * closed on [AgentSessionRead.Invalid].
         */
        @Deprecated("Use parse(): a corrupt snapshot and a legacy conversation are not the same")
        fun decode(value: String?): AgentSessionSnapshot? =
            (parse(value) as? AgentSessionRead.Valid)?.snapshot
    }
}
