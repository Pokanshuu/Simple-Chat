package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.core.chatContextStatsDispatch
import com.simplechat.core.chatContextStatsRestore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.Closeable

@Serializable
data class ContextSegmentDto(val kind: String, val tokens: Int)

@Serializable
data class ContextStatsDto(
    val usedTokens: Int = 0,
    val windowTokens: Int = 0,
    val messageCount: Int = 0,
    val totalTokens: Int = 0,
    val compactedTokenSaving: Int = 0,
    val avgTtftMs: Long? = null,
    val avgTps: Float? = null,
    val totalThinkingSeconds: Long? = null,
    val hasCompaction: Boolean = false,
    val usageReplies: Int = 0,
    val usagePromptTokens: Int = 0,
    val usageCompletionTokens: Int = 0,
    val usageCacheHitTokens: Int = 0,
    val breakdown: List<ContextSegmentDto> = emptyList(),
    val memoryReserveTokens: Int = 0,
    val autoCompactReserveTokens: Int = 0,
    val unknownAttachmentCount: Int = 0,
)

@Serializable
private data class SetContextStatsEvent(val type: String = "set", val stats: ContextStatsDto)

internal val ChatContextStatsJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Rust-owned `contextStats` snapshot (`chat_runtime::p13_states::chat_context_stats_state`).
 * Token estimation remains a debounced background compute in Kotlin; the
 * completed snapshot and its segment-kind validation live in Rust.
 *
 * The controller holds the last canonical snapshot string; restore/dispatch go
 * through the generated UniFFI bindings (`chatContextStatsRestore` /
 * `chatContextStatsDispatch`); the snapshot is held locally with no legacy native gate.
 */
class ChatContextStatsStateController(
    restoreJson: String? = null,
    initial: ContextStats? = null,
) : Closeable {
    private val lock = Any()
    private var snapshotJson: String? = null

    var state: ContextStatsDto by mutableStateOf(ContextStatsDto())
        private set

    init {
        val restored = chatContextStatsRestore(restoreJson)
        state = ChatContextStatsJson.decodeFromString(ContextStatsDto.serializer(), restored)
        snapshotJson = restored
        if (restoreJson == null && initial != null) set(initial)
    }

    val stats: ContextStats
        get() {
            val dto = state
            return ContextStats(
                usedTokens = dto.usedTokens,
                windowTokens = dto.windowTokens,
                messageCount = dto.messageCount,
                totalTokens = dto.totalTokens,
                compactedTokenSaving = dto.compactedTokenSaving,
                avgTtftMs = dto.avgTtftMs,
                avgTps = dto.avgTps,
                totalThinkingSeconds = dto.totalThinkingSeconds,
                hasCompaction = dto.hasCompaction,
                usageReplies = dto.usageReplies,
                usagePromptTokens = dto.usagePromptTokens,
                usageCompletionTokens = dto.usageCompletionTokens,
                usageCacheHitTokens = dto.usageCacheHitTokens,
                breakdown = dto.breakdown.map {
                    ContextSegment(
                        kind = runCatching { ContextSegmentKind.valueOf(it.kind) }
                            .getOrDefault(ContextSegmentKind.MESSAGES),
                        tokens = it.tokens,
                    )
                },
                memoryReserveTokens = dto.memoryReserveTokens,
                autoCompactReserveTokens = dto.autoCompactReserveTokens,
                unknownAttachmentCount = dto.unknownAttachmentCount,
            )
        }

    private fun dispatch(eventJson: String) {
        synchronized(lock) {
            val current = snapshotJson ?: return
            val next = chatContextStatsDispatch(current, eventJson) ?: return
            val decoded = ChatContextStatsJson.decodeFromString(ContextStatsDto.serializer(), next)
            snapshotJson = next
            state = decoded
        }
    }

    fun set(value: ContextStats) {
        val dto = ContextStatsDto(
            usedTokens = value.usedTokens,
            windowTokens = value.windowTokens,
            messageCount = value.messageCount,
            totalTokens = value.totalTokens,
            compactedTokenSaving = value.compactedTokenSaving,
            avgTtftMs = value.avgTtftMs,
            avgTps = value.avgTps,
            totalThinkingSeconds = value.totalThinkingSeconds,
            hasCompaction = value.hasCompaction,
            usageReplies = value.usageReplies,
            usagePromptTokens = value.usagePromptTokens,
            usageCompletionTokens = value.usageCompletionTokens,
            usageCacheHitTokens = value.usageCacheHitTokens,
            breakdown = value.breakdown.map { ContextSegmentDto(it.kind.name, it.tokens) },
            memoryReserveTokens = value.memoryReserveTokens,
            autoCompactReserveTokens = value.autoCompactReserveTokens,
            unknownAttachmentCount = value.unknownAttachmentCount,
        )
        dispatch(ChatContextStatsJson.encodeToString(SetContextStatsEvent(stats = dto)))
    }

    fun clear() {
        dispatch("""{"type":"reset"}""")
    }

    override fun close() {
        synchronized(lock) { snapshotJson = null }
    }
}
