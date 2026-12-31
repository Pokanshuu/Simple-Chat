package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.net.ReplyBlocks
import com.simplechat.core.anthropicContentPlan
import com.simplechat.core.contextStatsDerive
import com.simplechat.core.contextStatsPlan
import com.simplechat.core.contextSystemPresetPlan
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * 上下文进度条的语义分段。
 *
 * 前八项是实际占用；后三项是展示用的预留 / 可用空间。
 * [ContextStats.usedTokens] 永远只累加实际占用项，因此预留段不会污染圆环或使用率。
 *
 * 分段集合、顺序与数值由 Rust `p13_content::context_stats` 计算（`contextStatsPlan`
 * / `contextStatsDerive`）；本文件只保留枚举/展示分组映射与输入收集用的辅助函数。
 */
enum class ContextSegmentKind {
    SYSTEM_PROMPT,
    PRESETS,
    COMPACTED_HISTORY,
    MESSAGES,
    ATTACHMENTS,
    TOOL_DECLARATIONS,
    TOOL_HISTORY,
    MEMORY,
    MEMORY_RESERVE,
    AUTO_COMPACT_RESERVE,
    FREE_SPACE,
}

/**
 * 已占用类别（相对展示用预留）。Rust 的 plan / derive 输出会为每个 segment
 * 标注 `used`；直接构造 `ContextSegment` 时（快照 DTO 映射、设备回归）用这份
 * 静态枚举映射兜底，与 Rust 的 used 集合由契约测试锁定一致。
 */
internal val UsedContextSegmentKinds = setOf(
    ContextSegmentKind.SYSTEM_PROMPT,
    ContextSegmentKind.PRESETS,
    ContextSegmentKind.COMPACTED_HISTORY,
    ContextSegmentKind.MESSAGES,
    ContextSegmentKind.ATTACHMENTS,
    ContextSegmentKind.TOOL_DECLARATIONS,
    ContextSegmentKind.TOOL_HISTORY,
    ContextSegmentKind.MEMORY,
)

data class ContextSegment(
    val kind: ContextSegmentKind,
    val tokens: Int,
    val isUsed: Boolean = kind in UsedContextSegmentKinds,
)

/**
 * Where a used-context bucket shows up in the breakdown.
 *
 * Mirrors the reference panel's split: configuration that is the same (or nearly
 * the same) on every request, versus content accumulated by this conversation.
 * Reserves and free space belong to neither group. The sorted membership is
 * produced by Rust (`groups.config` / `groups.session`).
 */
enum class ContextSegmentGroup {
    CONFIG,
    SESSION,
}

/** 上下文进入警告 / 危险态的已用比例（兜底基准；实际比例由 Rust 结合自动压缩预留推导）。 */
const val ContextWarningRatio = 0.6f
const val ContextDangerRatio = 0.9f

/** 一组已用类别的展示顺序（按 token 降序；同值保持固定请求顺序），由 Rust 计算。 */
data class ContextStatsGroups(
    val config: List<ContextSegment> = emptyList(),
    val session: List<ContextSegment> = emptyList(),
) {
    fun of(group: ContextSegmentGroup): List<ContextSegment> = when (group) {
        ContextSegmentGroup.CONFIG -> config
        ContextSegmentGroup.SESSION -> session
    }
}

/** `ContextStats` 的派生字段；Rust `context_stats_derive` 输出，随模型实例缓存。 */
data class ContextStatsDerived(
    val ratio: Float = 0f,
    val percent: Int = 0,
    val autoCompactThresholdTokens: Int = 0,
    val autoCompactRemainingTokens: Int = 0,
    val warningRatio: Float = ContextWarningRatio,
    val dangerRatio: Float = ContextDangerRatio,
    val freeTokens: Int = 0,
    val segments: List<ContextSegment> = emptyList(),
    val usageCacheHitRatio: Float? = null,
    val groups: ContextStatsGroups = ContextStatsGroups(),
)

// ---------------------------------------------------------------------------
// Context stats FFI adapters
// ---------------------------------------------------------------------------

@Serializable
private data class ContextStatsPlanDto(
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
    val ratio: Float = 0f,
    val percent: Int = 0,
    val autoCompactThresholdTokens: Int = 0,
    val autoCompactRemainingTokens: Int = 0,
    val warningRatio: Float = ContextWarningRatio,
    val dangerRatio: Float = ContextDangerRatio,
    val freeTokens: Int = 0,
    val segments: List<ContextSegmentPlanDto> = emptyList(),
    val usageCacheHitRatio: Float? = null,
    val groups: ContextGroupsPlanDto = ContextGroupsPlanDto(),
)

@Serializable
private data class ContextSegmentPlanDto(
    val kind: String,
    val tokens: Int,
    val used: Boolean = true,
)

@Serializable
private data class ContextGroupsPlanDto(
    val config: List<ContextSegmentDto> = emptyList(),
    val session: List<ContextSegmentDto> = emptyList(),
)

@Serializable
private data class ContextStatsDerivedDto(
    val ratio: Float = 0f,
    val percent: Int = 0,
    val autoCompactThresholdTokens: Int = 0,
    val autoCompactRemainingTokens: Int = 0,
    val warningRatio: Float = ContextWarningRatio,
    val dangerRatio: Float = ContextDangerRatio,
    val freeTokens: Int = 0,
    val segments: List<ContextSegmentPlanDto> = emptyList(),
    val usageCacheHitRatio: Float? = null,
    val groups: ContextGroupsPlanDto = ContextGroupsPlanDto(),
)

private fun ContextSegmentDto.toSegment(): ContextSegment = ContextSegment(
    kind = runCatching { ContextSegmentKind.valueOf(kind) }.getOrDefault(ContextSegmentKind.MESSAGES),
    tokens = tokens,
)

private fun ContextSegmentPlanDto.toSegment(): ContextSegment = ContextSegment(
    kind = runCatching { ContextSegmentKind.valueOf(kind) }.getOrDefault(ContextSegmentKind.MESSAGES),
    tokens = tokens,
    isUsed = used,
)

private fun ContextStatsDerivedDto.toModel(): ContextStatsDerived = ContextStatsDerived(
    ratio = ratio,
    percent = percent,
    autoCompactThresholdTokens = autoCompactThresholdTokens,
    autoCompactRemainingTokens = autoCompactRemainingTokens,
    warningRatio = warningRatio,
    dangerRatio = dangerRatio,
    freeTokens = freeTokens,
    segments = segments.map { it.toSegment() },
    usageCacheHitRatio = usageCacheHitRatio,
    groups = ContextStatsGroups(
        config = groups.config.map { it.toSegment() },
        session = groups.session.map { it.toSegment() },
    ),
)

/**
 * Ask Rust to derive the display/derived stats for a base [ContextStats].
 *
 * Inputs are the base snapshot fields plus the base warning/danger parameters
 * (the Kotlin constants). One FFI call, cached on the model instance.
 */
internal fun contextStatsDerivedFromBase(
    usedTokens: Int,
    windowTokens: Int,
    usagePromptTokens: Int,
    usageCacheHitTokens: Int,
    breakdown: List<ContextSegment>,
    memoryReserveTokens: Int,
    autoCompactReserveTokens: Int,
): ContextStatsDerived {
    val request = buildJsonObject {
        put("usedTokens", usedTokens)
        put("windowTokens", windowTokens)
        put("usagePromptTokens", usagePromptTokens)
        put("usageCacheHitTokens", usageCacheHitTokens)
        put("breakdown", JsonArray(breakdown.map { segment ->
            buildJsonObject {
                put("kind", segment.kind.name)
                put("tokens", segment.tokens)
            }
        }))
        put("memoryReserveTokens", memoryReserveTokens)
        put("autoCompactReserveTokens", autoCompactReserveTokens)
        put("baseWarningRatio", ContextWarningRatio)
        put("baseDangerRatio", ContextDangerRatio)
    }
    val raw = contextStatsDerive(request.toString())
        ?: error("Native context stats derive returned null")
    return apiProfileJson.decodeFromString(ContextStatsDerivedDto.serializer(), raw).toModel()
}

/**
 * Parse the complete `contextStatsPlan` JSON into the model.
 *
 * The plan already carries every derived field, so no second `derive` call is
 * needed on the compute path. Rust returning `null` is a programming error
 * (malformed internal request); there is no Kotlin fallback.
 */
internal fun contextStatsFromPlanJson(raw: String): ContextStats {
    val dto = apiProfileJson.decodeFromString(ContextStatsPlanDto.serializer(), raw)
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
        breakdown = dto.breakdown.map { it.toSegment() },
        memoryReserveTokens = dto.memoryReserveTokens,
        autoCompactReserveTokens = dto.autoCompactReserveTokens,
        unknownAttachmentCount = dto.unknownAttachmentCount,
        statsDerived = ContextStatsDerived(
            ratio = dto.ratio,
            percent = dto.percent,
            autoCompactThresholdTokens = dto.autoCompactThresholdTokens,
            autoCompactRemainingTokens = dto.autoCompactRemainingTokens,
            warningRatio = dto.warningRatio,
            dangerRatio = dto.dangerRatio,
            freeTokens = dto.freeTokens,
            segments = dto.segments.map { it.toSegment() },
            usageCacheHitRatio = dto.usageCacheHitRatio,
            groups = ContextStatsGroups(
                config = dto.groups.config.map { it.toSegment() },
                session = dto.groups.session.map { it.toSegment() },
            ),
        ),
    )
}

/**
 * Map a Rust-owned snapshot DTO back into the model. The snapshot keeps only
 * base fields, so the derived values are recomputed once here through
 * `context_stats_derive` (and cached by the caller) — not on every property read.
 */
internal fun contextStatsFromDto(dto: ContextStatsDto): ContextStats {
    val breakdown = dto.breakdown.map { it.toSegment() }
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
        breakdown = breakdown,
        memoryReserveTokens = dto.memoryReserveTokens,
        autoCompactReserveTokens = dto.autoCompactReserveTokens,
        unknownAttachmentCount = dto.unknownAttachmentCount,
        statsDerived = contextStatsDerivedFromBase(
            usedTokens = dto.usedTokens,
            windowTokens = dto.windowTokens,
            usagePromptTokens = dto.usagePromptTokens,
            usageCacheHitTokens = dto.usageCacheHitTokens,
            breakdown = breakdown,
            memoryReserveTokens = dto.memoryReserveTokens,
            autoCompactReserveTokens = dto.autoCompactReserveTokens,
        ),
    )
}

// ---------------------------------------------------------------------------
// System / preset split (shared by request assembly, preview and stats)
// ---------------------------------------------------------------------------

internal data class SystemPresetPlan(
    val presetContents: List<String>,
    val presetPromptText: String,
    val composedSystemPrompt: String,
    val banEnglishPrompt: String,
)

/**
 * Rust `context_system_preset_plan` (`prompt_assembly::system_preset_plan`):
 * single implementation of "which presets are enabled, in what order, how the
 * system prompt is composed and what the canonical ban-English prompt is".
 * Used by [ConversationSettings.enabledPresetContents],
 * [ConversationSettings.composedSystemPrompt], request assembly, prompt preview
 * and the context breakdown so they cannot drift.
 */
internal fun systemPresetPlan(settings: ConversationSettings, presets: List<Preset>): SystemPresetPlan {
    val request = buildJsonObject {
        put("presets", JsonArray(presets.map { preset ->
            buildJsonObject {
                put("id", preset.id)
                put("content", preset.content)
            }
        }))
        put("enabledPresetIds", JsonArray(settings.enabledPresetIds.map { JsonPrimitive(it) }))
        put("systemPrompt", settings.systemPrompt)
        put("banEnglishThinking", settings.banEnglishThinking)
    }
    val raw = contextSystemPresetPlan(request.toString())
        ?: error("Native system/preset plan returned null")
    val value = apiProfileJson.parseToJsonElement(raw).jsonObject
    return SystemPresetPlan(
        presetContents = value.getValue("presetContents").jsonArray.map { it.jsonPrimitive.content },
        presetPromptText = value.getValue("presetPromptText").jsonPrimitive.content,
        composedSystemPrompt = value.getValue("composedSystemPrompt").jsonPrimitive.content,
        banEnglishPrompt = value.getValue("banEnglishPrompt").jsonPrimitive.content,
    )
}

// ---------------------------------------------------------------------------
// Input-collection helpers still hosted on Android
// ---------------------------------------------------------------------------

/**
 * 历史里回传的工具块 token 数。
 *
 * 自“历史只发送最终回答文本”起，跨轮历史不回放 thinking / 搜索 / signed read_link 等
 * 任何工具块（见 Rust `anthropic_request` 与 `outgoingToolHistoryTokens`），结果恒为 0。
 * 保留 FFI 适配用于统计契约；当前轮内尚未落库的临时工具历史由 `liveToolHistoryTokens`
 * 单独计量，仍会出现在上下文统计里。
 */
internal fun outgoingToolHistoryTokens(
    messages: List<UiMessage>,
    allowedModel: String?,
): Int {
    val relevant = messages.filter { it.role == MessageRole.ASSISTANT && it.timeline.isNotEmpty() }
    if (relevant.isEmpty()) return 0
    val request = buildJsonObject {
        put("op", "outgoingToolHistoryTokens")
        allowedModel?.let { put("allowedModel", it) }
        put(
            "history",
            JsonArray(relevant.map { message ->
                buildJsonObject {
                    message.model?.let { put("model", it) }
                    put("timelineJson", ReplyBlocks.encode(message.timeline) ?: "[]")
                }
            }),
        )
    }
    val raw = anthropicContentPlan(request.toString())
        ?: error("Native anthropic content returned null")
    return apiProfileJson.parseToJsonElement(raw).jsonObject.getValue("tokens").jsonPrimitive.int
}

/** Attachments retained on this device. Remote-only file references are context, not local content. */
internal fun locallyStoredAttachmentTokens(messages: List<UiMessage>): Int =
    attachmentTokenSummary(
        messages.flatMap { message ->
            message.attachments.filter { attachment ->
                attachment.isAvailableLocally
            }
        },
    ).tokens

private val Attachment.isAvailableLocally: Boolean
    get() = fileId.isNullOrBlank() || data.isNotBlank()
