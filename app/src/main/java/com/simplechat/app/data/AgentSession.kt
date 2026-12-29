package com.simplechat.app.data

import com.simplechat.core.agentSessionEncode
import com.simplechat.core.agentSessionParse
import com.simplechat.core.agentSessionPlan
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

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

@Serializable
private data class AgentSessionParseResult(
    val status: String,
    val reason: String? = null,
    val snapshot: AgentSessionSnapshot? = null,
)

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

        /** Rust owns the canonical encoder (always schemaVersion=1 + explicit tool set). */
        fun encode(value: AgentSessionSnapshot): String =
            agentSessionEncode(codec.encodeToString(serializer(), value), System.currentTimeMillis())

        /**
         * 新建会话时冻结工具契约。Rust `agent_session_plan` 按当前端点/模型/协议、
         * 手动联网开关、搜索 API 配置、图片路由与跨会话记忆开关计算 enabledToolIds；
         * Kotlin 只传入原始状态并解码快照。
         */
        fun freeze(
            providerId: String,
            baseUrl: String,
            modelId: String,
            apiStyle: String,
            webSearch: Boolean,
            hasConfiguredSearchApi: Boolean,
            crossChatMemory: Boolean,
            imageGenEnabled: Boolean,
            nativeResponsesEnabled: Boolean,
        ): AgentSessionSnapshot {
            val request = buildJsonObject {
                put("providerId", providerId)
                put("baseUrl", baseUrl)
                put("modelId", modelId)
                put("apiStyle", apiStyle)
                put("webSearch", webSearch)
                put("hasConfiguredSearchApi", hasConfiguredSearchApi)
                put("crossChatMemory", crossChatMemory)
                put("imageGenEnabled", imageGenEnabled)
                put("nativeResponsesEnabled", nativeResponsesEnabled)
                put("nowMillis", System.currentTimeMillis())
            }
            val raw = agentSessionPlan(request.toString())
            return codec.decodeFromString(serializer(), raw)
        }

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
        /** Validation/parse lives in Rust (`chat_ui::agent_session`); Kotlin maps the result. */
        fun parse(value: String?): AgentSessionRead {
            val raw = agentSessionParse(value.orEmpty(), System.currentTimeMillis())
            val result = runCatching { codec.decodeFromString(AgentSessionParseResult.serializer(), raw) }.getOrNull()
                ?: return AgentSessionRead.Invalid("invalid_snapshot")
            return when (result.status) {
                "legacy" -> AgentSessionRead.Legacy
                "valid" -> result.snapshot?.let { AgentSessionRead.Valid(it) }
                    ?: AgentSessionRead.Invalid("invalid_snapshot")
                else -> AgentSessionRead.Invalid(result.reason ?: "invalid_snapshot")
            }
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
