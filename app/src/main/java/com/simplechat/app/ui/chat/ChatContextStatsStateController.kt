package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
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
 * Rust-owned `contextStats` snapshot (`chat_ui::chat_context_stats_state`).
 * Token estimation remains a debounced background compute in Kotlin; the
 * completed snapshot and its segment-kind validation live in Rust.
 */
class ChatContextStatsStateController(
    restoreJson: String? = null,
    initial: ContextStats? = null,
) : Closeable {
    private val lock = Any()
    private var handle: Long = 0L

    var state: ContextStatsDto by mutableStateOf(ContextStatsDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatContextStatsStateController requires the Rust android_bridge library, but NativeCore.enabled is false"
        }
        val created = NativeCore.chatContextStatsNew(restoreJson)
        check(created != 0L) { "NativeCore.chatContextStatsNew returned an invalid handle (0)" }
        try {
            val snapshot = NativeCore.chatContextStatsSnapshot(created)
                ?: error("NativeCore.chatContextStatsSnapshot returned null for a fresh handle")
            state = ChatContextStatsJson.decodeFromString(ContextStatsDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatContextStatsFree(created)
            throw failure
        }
        handle = created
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
            val current = handle
            if (current == 0L) return
            val snapshot = NativeCore.chatContextStatsDispatch(current, eventJson) ?: return
            state = ChatContextStatsJson.decodeFromString(ContextStatsDto.serializer(), snapshot)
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
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) NativeCore.chatContextStatsFree(current)
    }
}
