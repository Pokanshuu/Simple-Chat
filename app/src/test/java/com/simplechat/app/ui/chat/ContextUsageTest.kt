package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.net.ModelInfo
import com.simplechat.app.net.ReplyBlock
import com.simplechat.core.contextStatsDerive
import com.simplechat.core.contextStatsPlan
import com.simplechat.core.contextSystemPresetPlan
import com.simplechat.core.tokenEstimateFromWeight
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 上下文统计口径的 JVM 契约测试。
 *
 * 规则本体（权重取整、+8/消息、system/preset 拆分、breakdown 顺序与清零、
 * usedTokens 对账、预留/阈值/预警/危险、segments/free、分组排序、cache-hit 比例、
 * 压缩节省与本地合计）在 Rust `chat-runtime::p13_content::context_stats` 的单测里
 * 逐条钉住；这里通过 **UniFFI 真实导出**（`contextStatsPlan` / `contextStatsDerive` /
 * `contextSystemPresetPlan` / `tokenEstimateFromWeight`）走一遍 JSON 往返，校验
 * Kotlin 适配层（输入收集 → plan、DTO/直接构造 → derive）与结果模型一致，并保留
 * 仍由平台负责的输入收集（工具历史、压缩候选、附件本地估算、阈值函数）。
 */
class ContextUsageTest {

    private fun planStats(block: JsonObjectBuilder.() -> Unit): ContextStats {
        val raw = contextStatsPlan(buildJsonObject(block).toString())
            ?: error("contextStatsPlan returned null")
        return contextStatsFromPlanJson(raw)
    }

    private fun planWithBasics(
        windowTokens: Int = 10_000,
        autoCompactReserveTokens: Int = 0,
        block: JsonObjectBuilder.() -> Unit,
    ): ContextStats = planStats {
        put("windowTokens", windowTokens)
        put("autoCompactReserveTokens", autoCompactReserveTokens)
        block()
    }

    @Test
    fun `used segments preserve request order and skip empty categories`() {
        val stats = planWithBasics(windowTokens = 1_000) {
            put("systemPromptWeight", 1_440) // 120
            put("messageWeight", 10_800) // 900
            put("attachmentTokens", 200)
            put("toolDeclarationTokens", 40)
        }

        assertEquals(
            listOf(
                ContextSegmentKind.SYSTEM_PROMPT,
                ContextSegmentKind.MESSAGES,
                ContextSegmentKind.ATTACHMENTS,
                ContextSegmentKind.TOOL_DECLARATIONS,
            ),
            stats.breakdown.map { it.kind },
        )
        assertTrue(stats.breakdown.all { it.isUsed })
        // Used (1260) exceeds the window, so there is no free-space segment.
        assertEquals(stats.breakdown, stats.segments)
        assertEquals(1_260, stats.usedTokens)
        assertEquals(1f, stats.ratio)
        assertEquals(100, stats.percent)
    }

    @Test
    fun `per-turn notes fold into system prompt and memory stays separate`() {
        val stats = planWithBasics {
            put("systemPromptWeight", 120) // 10
            put("runtimeWeight", 60) // 5
            put("messageWeight", 240) // 20
            put("toolDeclarationTokens", 30)
            put("memoryWeight", 480) // 40
        }

        assertEquals(
            listOf(
                ContextSegmentKind.SYSTEM_PROMPT,
                ContextSegmentKind.MESSAGES,
                ContextSegmentKind.TOOL_DECLARATIONS,
                ContextSegmentKind.MEMORY,
            ),
            stats.breakdown.map { it.kind },
        )
        assertTrue(stats.breakdown.all { it.isUsed })
        assertEquals(15, stats.breakdown.first { it.kind == ContextSegmentKind.SYSTEM_PROMPT }.tokens)
        assertEquals(40, stats.breakdown.first { it.kind == ContextSegmentKind.MEMORY }.tokens)
        assertEquals(105, stats.usedTokens)
    }

    @Test
    fun `system presets tools and history are separate buckets with one stable total`() {
        val stats = planWithBasics(windowTokens = 100_000) {
            put("systemPromptWeight", 300) // 25 full; minus 25 preset => 0
            put("presetWeight", 300) // 25
            put("runtimeWeight", 60) // 5 -> SYSTEM_PROMPT = 5
            put("summaryWeight", 60) // 5
            put("messageWeight", 240) // 20
            put("attachmentTokens", 7)
            put("toolDeclarationTokens", 3)
            put("toolHistoryTokens", 4)
            put("memoryWeight", 24) // 2
        }

        assertEquals(
            listOf(
                ContextSegmentKind.SYSTEM_PROMPT,
                ContextSegmentKind.PRESETS,
                ContextSegmentKind.COMPACTED_HISTORY,
                ContextSegmentKind.MESSAGES,
                ContextSegmentKind.ATTACHMENTS,
                ContextSegmentKind.TOOL_DECLARATIONS,
                ContextSegmentKind.TOOL_HISTORY,
                ContextSegmentKind.MEMORY,
            ),
            stats.breakdown.map { it.kind },
        )
        assertTrue(stats.breakdown.all { it.isUsed })
        assertEquals(71, stats.usedTokens)
        assertEquals(5, stats.breakdown.first { it.kind == ContextSegmentKind.SYSTEM_PROMPT }.tokens)
        assertEquals(25, stats.breakdown.first { it.kind == ContextSegmentKind.PRESETS }.tokens)
        // Request/display order is preserved in breakdown and in the used part of segments.
        assertEquals(stats.breakdown, stats.segments.filter { it.isUsed })
        assertEquals(
            listOf(
                ContextSegmentKind.PRESETS,
                ContextSegmentKind.SYSTEM_PROMPT,
                ContextSegmentKind.TOOL_DECLARATIONS,
            ),
            stats.usedForGroup(ContextSegmentGroup.CONFIG).map { it.kind },
        )
        assertEquals(
            listOf(
                ContextSegmentKind.MESSAGES,
                ContextSegmentKind.ATTACHMENTS,
                ContextSegmentKind.COMPACTED_HISTORY,
                ContextSegmentKind.TOOL_HISTORY,
                ContextSegmentKind.MEMORY,
            ),
            stats.usedForGroup(ContextSegmentGroup.SESSION).map { it.kind },
        )
    }

    @Test
    fun `presets are split out of the composed system prompt using the same rule as requests`() {
        val presets = listOf(
            Preset("p1", "Fiction", "You are a fiction writer."),
            Preset("p2", "Prose", "You are a prose writer."),
            Preset("p3", "Blank", "  "),
            Preset("p4", "Unused", "This one is off."),
        )
        val settings = ConversationSettings(
            systemPrompt = "Stay in character.",
            enabledPresetIds = listOf("p1", "p2", "p3"),
            banEnglishThinking = true,
            model = ModelInfo(id = "test-model"),
        )

        assertEquals(
            listOf("You are a fiction writer.", "You are a prose writer."),
            settings.enabledPresetContents(presets),
        )
        val systemPlan = systemPresetPlan(settings, presets)
        val composed = settings.composedSystemPrompt(presets)
        assertTrue(composed.startsWith("You are a fiction writer.\n\nYou are a prose writer."))
        assertTrue(composed.contains("Stay in character."))
        assertTrue(composed.contains(systemPlan.banEnglishPrompt))
        assertEquals(systemPlan.banEnglishPrompt, systemPlan.composedSystemPrompt.substringAfterLast("\n\n"))
        assertFalse(composed.contains("This one is off."))

        // The same split feeds stats: presets keep their own bucket and are
        // subtracted from the full system weight (rounded by Rust).
        assertEquals(settings.enabledPresetContents(presets), systemPlan.presetContents)
        assertEquals(settings.composedSystemPrompt(presets), systemPlan.composedSystemPrompt)
        assertEquals("You are a fiction writer.\n\nYou are a prose writer.", systemPlan.presetPromptText)

        val presetWeight = TokenEstimate.weight(systemPlan.presetPromptText)
        val systemPromptWeight = TokenEstimate.weight(composed)
        val stats = planWithBasics {
            put("systemPromptWeight", systemPromptWeight)
            put("presetWeight", presetWeight)
            put("outgoingMessageCount", 0)
        }
        val presetTokens = TokenEstimate.of(systemPlan.presetPromptText)
        assertEquals(presetTokens, stats.breakdown.first { it.kind == ContextSegmentKind.PRESETS }.tokens)
        assertEquals(
            TokenEstimate.fromWeight(systemPromptWeight) - presetTokens,
            stats.breakdown.first { it.kind == ContextSegmentKind.SYSTEM_PROMPT }.tokens,
        )
        assertEquals(
            TokenEstimate.fromWeight(systemPromptWeight),
            stats.breakdown.first { it.kind == ContextSegmentKind.PRESETS }.tokens +
                stats.breakdown.first { it.kind == ContextSegmentKind.SYSTEM_PROMPT }.tokens,
        )
    }

    @Test
    fun `grouped breakdown sorts each group by tokens and keeps reserves out`() {
        val stats = planWithBasics(windowTokens = 1_000, autoCompactReserveTokens = 100) {
            put("systemPromptWeight", 600) // 50 full; minus 20 preset => 30
            put("presetWeight", 240) // 20
            put("toolDeclarationTokens", 15)
            put("messageWeight", 480) // 40
            put("attachmentTokens", 10)
            put("outgoingMessageCount", 0)
        }

        assertEquals(
            listOf(
                ContextSegmentKind.SYSTEM_PROMPT,
                ContextSegmentKind.PRESETS,
                ContextSegmentKind.TOOL_DECLARATIONS,
            ),
            stats.usedForGroup(ContextSegmentGroup.CONFIG).map { it.kind },
        )
        assertEquals(
            listOf(ContextSegmentKind.MESSAGES, ContextSegmentKind.ATTACHMENTS),
            stats.usedForGroup(ContextSegmentGroup.SESSION).map { it.kind },
        )
        val groupedKinds = stats.usedForGroup(ContextSegmentGroup.CONFIG).map { it.kind } +
            stats.usedForGroup(ContextSegmentGroup.SESSION).map { it.kind }
        assertFalse(ContextSegmentKind.AUTO_COMPACT_RESERVE in groupedKinds)
        assertFalse(ContextSegmentKind.FREE_SPACE in groupedKinds)
        assertEquals(
            listOf(
                ContextSegmentKind.SYSTEM_PROMPT,
                ContextSegmentKind.PRESETS,
                ContextSegmentKind.MESSAGES,
                ContextSegmentKind.ATTACHMENTS,
                ContextSegmentKind.TOOL_DECLARATIONS,
                ContextSegmentKind.AUTO_COMPACT_RESERVE,
                ContextSegmentKind.FREE_SPACE,
            ),
            stats.segments.map { it.kind },
        )
        assertEquals(115, stats.segments.filter { it.isUsed }.sumOf { it.tokens })
        assertEquals(785, stats.freeTokens)
    }

    @Test
    fun `reserve and free space do not affect used percentage`() {
        val stats = planWithBasics(windowTokens = 100, autoCompactReserveTokens = 20) {
            put("messageWeight", 720) // 60
            put("outgoingMessageCount", 0)
        }

        assertEquals(0.6f, stats.ratio)
        assertEquals(60, stats.percent)
        assertEquals(20, stats.freeTokens)
        assertEquals(80, stats.autoCompactThresholdTokens)
        assertEquals(20, stats.autoCompactRemainingTokens)
        assertEquals(0.8f, stats.warningRatio)
        assertEquals(0.9f, stats.dangerRatio)
        assertEquals(
            listOf(
                ContextSegmentKind.MESSAGES,
                ContextSegmentKind.AUTO_COMPACT_RESERVE,
                ContextSegmentKind.FREE_SPACE,
            ),
            stats.segments.map { it.kind },
        )
        assertEquals(60, stats.segments.filter { it.isUsed }.sumOf { it.tokens })

        // Snapshot restore / direct construction path: derive once from base fields.
        val direct = ContextStats(
            usedTokens = 60,
            windowTokens = 100,
            messageCount = 3,
            totalTokens = 60,
            compactedTokenSaving = 0,
            avgTtftMs = null,
            avgTps = null,
            totalThinkingSeconds = null,
            hasCompaction = false,
            breakdown = listOf(ContextSegment(ContextSegmentKind.MESSAGES, 60)),
            autoCompactReserveTokens = 20,
        )
        assertEquals(stats.ratio, direct.ratio)
        assertEquals(stats.percent, direct.percent)
        assertEquals(stats.freeTokens, direct.freeTokens)
        assertEquals(stats.autoCompactThresholdTokens, direct.autoCompactThresholdTokens)
        assertEquals(stats.autoCompactRemainingTokens, direct.autoCompactRemainingTokens)
        assertEquals(stats.warningRatio, direct.warningRatio)
        assertEquals(stats.dangerRatio, direct.dangerRatio)
        assertEquals(stats.segments, direct.segments)
        assertEquals(stats.usedForGroup(ContextSegmentGroup.SESSION), direct.usedForGroup(ContextSegmentGroup.SESSION))
    }

    @Test
    fun `auto compact remaining clamps at zero`() {
        val under = planWithBasics(windowTokens = 1_000, autoCompactReserveTokens = 900) {
            put("messageWeight", 816) // 68
            put("outgoingMessageCount", 0)
        }
        assertEquals(100, under.autoCompactThresholdTokens)
        assertEquals(32, under.autoCompactRemainingTokens)

        val over = planWithBasics(windowTokens = 1_000, autoCompactReserveTokens = 900) {
            put("messageWeight", 1_320) // 110
            put("outgoingMessageCount", 0)
        }
        assertEquals(100, over.autoCompactThresholdTokens)
        assertEquals(0, over.autoCompactRemainingTokens)

        val wide = planWithBasics(windowTokens = 1_000_000, autoCompactReserveTokens = 32_000) {
            put("outgoingMessageCount", 0)
        }
        assertEquals(968_000, wide.autoCompactThresholdTokens)
        assertEquals(968_000, wide.autoCompactRemainingTokens)
    }

    @Test
    fun `auto compact slider percentages are thresholds while the default reserves 32k`() {
        assertEquals(32_000, autoCompactThresholdTokensForSetting(modelWindow = 128_000, settingPercent = 25))
        assertEquals(64_000, autoCompactThresholdTokensForSetting(modelWindow = 128_000, settingPercent = 50))
        assertEquals(96_000, autoCompactThresholdTokensForSetting(modelWindow = 128_000, settingPercent = 100))
        assertEquals(968_000, autoCompactThresholdTokensForSetting(modelWindow = 1_000_000, settingPercent = 100))
        assertEquals(96_000, autoCompactReserveTokens(modelWindow = 128_000, settingPercent = 25))
        assertEquals(64_000, autoCompactReserveTokens(modelWindow = 128_000, settingPercent = 50))
        assertEquals(32_000, autoCompactReserveTokens(modelWindow = 128_000, settingPercent = 100))

        // The plan derives the same reserve/threshold from the persisted setting.
        val defaultStats = planStats {
            put("windowTokens", 128_000)
            put("autoCompactThresholdPercent", 100)
            put("outgoingMessageCount", 0)
        }
        assertEquals(32_000, defaultStats.autoCompactReserveTokens)
        assertEquals(96_000, defaultStats.autoCompactThresholdTokens)
        assertEquals(96_000, defaultStats.autoCompactRemainingTokens)
        val economyStats = planStats {
            put("windowTokens", 128_000)
            put("autoCompactThresholdPercent", 25)
            put("outgoingMessageCount", 0)
        }
        assertEquals(96_000, economyStats.autoCompactReserveTokens)
        assertEquals(32_000, economyStats.autoCompactThresholdTokens)
    }

    @Test
    fun `lower threshold moves warning and danger colors earlier`() {
        fun stats(reserve: Int) = planWithBasics(windowTokens = 128_000, autoCompactReserveTokens = reserve) {
            put("outgoingMessageCount", 0)
        }

        val economy = stats(96_000)
        val balanced = stats(64_000)
        val default = stats(32_000)
        assertEquals(0.25f, economy.warningRatio)
        assertEquals(0.5f, balanced.warningRatio)
        assertEquals(0.75f, default.warningRatio)
        assertEquals(0.625f, economy.dangerRatio)
        assertEquals(0.875f, default.dangerRatio)
        assertTrue(economy.warningRatio < balanced.warningRatio)
        assertTrue(balanced.warningRatio < default.warningRatio)
        assertTrue(economy.dangerRatio < default.dangerRatio)
        // No reserve: fixed fallbacks (already covered by the Rust unit tests).
        val noReserve = stats(0)
        assertEquals(ContextWarningRatio, noReserve.warningRatio)
        assertEquals(ContextDangerRatio, noReserve.dangerRatio)
    }

    @Test
    fun `tool history token count is zero because history only replays final text`() {
        val message = UiMessage(
            id = "assistant",
            role = MessageRole.ASSISTANT,
            content = "answer",
            model = "deepseek-flash",
            timeline = listOf(
                ReplyBlock.SearchResult("search", "search", results = emptyList()),
                ReplyBlock.ToolUse("unsigned", "fetch", ReadLinkKind, "read_link", url = "https://unsigned.example"),
                ReplyBlock.FetchResult(
                    toolUseId = "unsigned",
                    kind = ReadLinkKind,
                    url = "https://unsigned.example",
                ),
                ReplyBlock.ToolUse("signed", "fetch", ReadLinkKind, "read_link", url = "https://signed.example"),
                ReplyBlock.FetchResult(
                    toolUseId = "signed",
                    kind = ReadLinkKind,
                    url = "https://signed.example",
                    title = "Signed page",
                    signature = "signature",
                ),
            ),
        )

        val tokens = outgoingToolHistoryTokens(listOf(message), allowedModel = "deepseek-flash")

        // Signed read-link blocks are no longer replayed in cross-turn history.
        assertEquals(0, tokens)
        assertEquals(0, outgoingToolHistoryTokens(listOf(message), allowedModel = "other-model"))
        assertEquals(0, outgoingToolHistoryTokens(listOf(message), allowedModel = null))
        // The plan's TOOL_HISTORY bucket follows the same zero-history rule.
        val stats = planWithBasics {
            put("toolHistoryTokens", tokens)
            put("outgoingMessageCount", 0)
        }
        assertEquals(0, stats.breakdown.firstOrNull { it.kind == ContextSegmentKind.TOOL_HISTORY }?.tokens ?: 0)
    }

    @Test
    fun `compaction candidates start after the active summary boundary`() {
        val messages = listOf(
            UiMessage("u1", MessageRole.USER, "one"),
            UiMessage("a1", MessageRole.ASSISTANT, "two"),
            UiMessage("u2", MessageRole.USER, "three"),
        )
        val compaction = com.simplechat.app.db.CompactionEntity(
            id = "summary",
            conversationId = "conversation",
            throughMessageId = "a1",
            summary = "summary",
            createdAt = 1,
            updatedAt = 1,
        )

        assertEquals(listOf("u2"), compactionCandidates(messages, compaction).map { it.id })
        assertFalse(hasCompactableHistory(messages, compaction, modelWindow = 1_000_000))
    }

    @Test
    fun `local totals include inline and locally copied attachments but not remote-only files`() {
        val messages = listOf(
            UiMessage(
                "local",
                MessageRole.USER,
                "",
                attachments = listOf(
                    Attachment(Attachment.Kind.TEXT, "copy.txt", data = "local copy"),
                    Attachment(Attachment.Kind.IMAGE, "inline.png", mime = "image/png", data = "base64"),
                ),
            ),
            UiMessage(
                "remote",
                MessageRole.USER,
                "",
                attachments = listOf(
                    Attachment(Attachment.Kind.TEXT, "remote.json", data = "", fileId = "file-1"),
                ),
            ),
        )

        assertEquals(
            com.simplechat.app.data.TokenEstimate.of("local copy") + ImageTokenUpperBound,
            locallyStoredAttachmentTokens(messages),
        )
    }

    @Test
    fun `plan and derive agree on totals usage and snapshot restore`() {
        // No explicit reserve override: the plan derives the default 32k reserve
        // from the 100 sentinel, exactly like the settings slider does.
        val stats = planStats {
            put("windowTokens", 128_000)
            put("autoCompactThresholdPercent", 100)
            put("systemPromptWeight", 360) // 30 full; minus 20 preset => 10
            put("presetWeight", 240) // 20
            put("runtimeWeight", 60) // 5
            put("summaryWeight", 120) // 10
            put("messageWeight", 4_800) // 400
            put("outgoingMessageCount", 3) // + 24
            put("attachmentTokens", 1_024)
            put("toolDeclarationTokens", 40)
            put("toolHistoryTokens", 7)
            put("memoryWeight", 24) // 2
            put("totalContentWeight", 6_000) // 500
            put("localAttachmentTokens", 1_024)
            put("compactedCoveredWeight", 2_400) // 200
            put("compactedCoveredAttachmentTokens", 5)
            put("avgTtftMs", 420)
            put("avgTps", 37.5)
            put("totalThinkingSeconds", 12)
            put("hasCompaction", true)
            put("usageReplies", 3)
            put("usagePromptTokens", 900)
            put("usageCompletionTokens", 300)
            put("usageCacheHitTokens", 200)
        }

        assertEquals(1_542, stats.usedTokens)
        assertEquals(1_524, stats.totalTokens)
        assertEquals(195, stats.compactedTokenSaving)
        assertEquals(1, stats.percent)
        assertEquals(0.75f, stats.warningRatio)
        assertEquals(0.875f, stats.dangerRatio)
        assertEquals(94_458, stats.freeTokens)
        assertEquals(94_458, stats.autoCompactRemainingTokens)
        assertEquals(420L, stats.avgTtftMs)
        assertEquals(37.5f, stats.avgTps)
        assertEquals(12L, stats.totalThinkingSeconds)
        assertTrue(stats.hasCompaction)
        assertEquals(3, stats.usageReplies)
        assertEquals(900, stats.usagePromptTokens)
        assertEquals(300, stats.usageCompletionTokens)
        assertEquals(200, stats.usageCacheHitTokens)
        assertTrue(kotlin.math.abs(stats.usageCacheHitRatio!! - 200f / 900f) < 1e-6f)

        // Snapshot restore path: base DTO → derive (what the controller does once).
        val restored = contextStatsFromDto(
            ContextStatsDto(
                usedTokens = stats.usedTokens,
                windowTokens = stats.windowTokens,
                messageCount = stats.messageCount,
                totalTokens = stats.totalTokens,
                compactedTokenSaving = stats.compactedTokenSaving,
                avgTtftMs = stats.avgTtftMs,
                avgTps = stats.avgTps,
                totalThinkingSeconds = stats.totalThinkingSeconds,
                hasCompaction = stats.hasCompaction,
                usageReplies = stats.usageReplies,
                usagePromptTokens = stats.usagePromptTokens,
                usageCompletionTokens = stats.usageCompletionTokens,
                usageCacheHitTokens = stats.usageCacheHitTokens,
                breakdown = stats.breakdown.map { ContextSegmentDto(it.kind.name, it.tokens) },
                memoryReserveTokens = stats.memoryReserveTokens,
                autoCompactReserveTokens = stats.autoCompactReserveTokens,
                unknownAttachmentCount = stats.unknownAttachmentCount,
            ),
        )
        assertEquals(stats, restored)
        assertEquals(stats.usedForGroup(ContextSegmentGroup.CONFIG), restored.usedForGroup(ContextSegmentGroup.CONFIG))
        assertEquals(stats.usedForGroup(ContextSegmentGroup.SESSION), restored.usedForGroup(ContextSegmentGroup.SESSION))
    }

    @Test
    fun `cache hit ratio is null without reported hits and clamps at one`() {
        val noHit = planWithBasics {
            put("usageReplies", 2)
            put("usagePromptTokens", 900)
            put("usageCacheHitTokens", 0)
            put("outgoingMessageCount", 0)
        }
        assertNull(noHit.usageCacheHitRatio)

        val noPrompt = planWithBasics {
            put("usageReplies", 2)
            put("usagePromptTokens", 0)
            put("usageCacheHitTokens", 100)
            put("outgoingMessageCount", 0)
        }
        assertNull(noPrompt.usageCacheHitRatio)

        val clamped = planWithBasics {
            put("usageReplies", 1)
            put("usagePromptTokens", 100)
            put("usageCacheHitTokens", 500)
            put("outgoingMessageCount", 0)
        }
        assertEquals(1f, clamped.usageCacheHitRatio)
    }

    @Test
    fun `controller caches derived stats and recomputes them once on snapshot restore`() {
        val initial = planWithBasics(windowTokens = 128_000) {
            put("autoCompactThresholdPercent", 100)
            put("systemPromptWeight", 600) // 50 full; minus 20 preset => 30
            put("presetWeight", 240) // 20
            put("messageWeight", 960) // 80
            put("outgoingMessageCount", 2) // + 16
            put("usagePromptTokens", 900)
            put("usageCacheHitTokens", 200)
        }
        val controller = ChatContextStatsStateController(initial = initial)
        try {
            assertEquals(initial, controller.stats)
            val snapshotJson = ChatContextStatsJson.encodeToString(
                ContextStatsDto.serializer(),
                controller.state,
            )
            val restored = ChatContextStatsStateController(restoreJson = snapshotJson)
            try {
                assertEquals(initial.usedTokens, restored.stats.usedTokens)
                assertEquals(initial.ratio, restored.stats.ratio)
                assertEquals(initial.warningRatio, restored.stats.warningRatio)
                assertEquals(initial.segments, restored.stats.segments)
                assertEquals(
                    initial.usedForGroup(ContextSegmentGroup.CONFIG),
                    restored.stats.usedForGroup(ContextSegmentGroup.CONFIG),
                )
                assertEquals(initial.usageCacheHitRatio, restored.stats.usageCacheHitRatio)
                // Reading derived properties repeatedly returns the same cached model object.
                assertTrue(restored.stats === restored.stats)
            } finally {
                restored.close()
            }
        } finally {
            controller.close()
        }
    }

    @Test
    fun `FFI contracts reject malformed input and round weights`() {
        assertNull(contextStatsPlan("not json"))
        assertNull(contextStatsPlan("[]"))
        assertNull(contextStatsPlan("""{"windowTokens":"128000"}"""))
        assertNull(contextStatsDerive("""{"breakdown":[{"kind":"NOT_A_KIND","tokens":1}]}"""))
        // Legacy host-supplied ban text is ignored; the canonical Rust prompt wins.
        val canonicalBan = systemPresetPlan(
            ConversationSettings(model = ModelInfo(id = "test-model"), banEnglishThinking = true),
            emptyList(),
        ).banEnglishPrompt
        val legacy = kotlinx.serialization.json.Json.parseToJsonElement(
            contextSystemPresetPlan("""{"banEnglishThinking":true,"banEnglishPrompt":" "}""")!!
        ).let { it as kotlinx.serialization.json.JsonObject }
        assertEquals(canonicalBan, legacy.getValue("banEnglishPrompt").let { it as kotlinx.serialization.json.JsonPrimitive }.content)
        assertEquals(canonicalBan, legacy.getValue("composedSystemPrompt").let { it as kotlinx.serialization.json.JsonPrimitive }.content)
        assertNull(contextSystemPresetPlan("[]"))
        assertEquals(0, tokenEstimateFromWeight(0))
        assertEquals(1, tokenEstimateFromWeight(6))
        assertEquals(2, tokenEstimateFromWeight(18))
        assertEquals(1, tokenEstimateFromWeight(-6))
        // Zero plan: zeroed stats with fallback warning/danger ratios.
        val zero = planStats { }
        assertEquals(0, zero.usedTokens)
        assertEquals(0, zero.autoCompactReserveTokens)
        assertEquals(0f, zero.ratio)
        assertEquals(0, zero.percent)
        assertEquals(ContextWarningRatio, zero.warningRatio)
        assertEquals(ContextDangerRatio, zero.dangerRatio)
        assertTrue(zero.segments.isEmpty())
    }
}
