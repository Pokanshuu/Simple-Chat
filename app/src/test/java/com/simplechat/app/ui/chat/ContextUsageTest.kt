package com.simplechat.app.ui.chat

import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.ModelInfo
import com.simplechat.app.data.Attachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextUsageTest {

    @Test
    fun `used segments preserve request order and skip empty categories`() {
        val segments = usedContextSegments(
            systemPromptTokens = 120,
            compactedTokens = 0,
            messageTokens = 900,
            attachmentTokens = 200,
            toolDeclarationTokens = 40,
        )

        assertEquals(
            listOf(
                ContextSegmentKind.SYSTEM_PROMPT,
                ContextSegmentKind.MESSAGES,
                ContextSegmentKind.ATTACHMENTS,
                ContextSegmentKind.TOOL_DECLARATIONS,
            ),
            segments.map { it.kind },
        )
        assertTrue(segments.all { it.isUsed })
    }

    @Test
    fun `per-turn notes fold into system prompt and memory stays separate`() {
        val segments = usedContextSegments(
            systemPromptTokens = 10,
            compactedTokens = 0,
            messageTokens = 20,
            attachmentTokens = 0,
            toolDeclarationTokens = 30,
            memoryTokens = 40,
            runtimeTokens = 5,
        )

        assertEquals(
            listOf(
                ContextSegmentKind.SYSTEM_PROMPT,
                ContextSegmentKind.MESSAGES,
                ContextSegmentKind.TOOL_DECLARATIONS,
                ContextSegmentKind.MEMORY,
            ),
            segments.map { it.kind },
        )
        assertTrue(segments.all { it.isUsed })
        assertEquals(15, segments.first().tokens)
        assertEquals(105, segments.sumOf { it.tokens })
    }

    @Test
    fun `system presets tools and history are separate buckets with one stable total`() {
        val segments = usedContextSegments(
            systemPromptTokens = 10,
            presetTokens = 25,
            compactedTokens = 5,
            messageTokens = 20,
            attachmentTokens = 7,
            toolDeclarationTokens = 3,
            toolHistoryTokens = 4,
            memoryTokens = 2,
            runtimeTokens = 5,
        )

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
            segments.map { it.kind },
        )
        assertTrue(segments.all { it.isUsed })
        assertEquals(81, segments.sumOf { it.tokens })
        assertEquals(15, segments.first { it.kind == ContextSegmentKind.SYSTEM_PROMPT }.tokens)
        assertEquals(25, segments.first { it.kind == ContextSegmentKind.PRESETS }.tokens)
        assertEquals(
            listOf(
                ContextSegmentKind.SYSTEM_PROMPT,
                ContextSegmentKind.PRESETS,
                ContextSegmentKind.TOOL_DECLARATIONS,
            ),
            segments.filter { it.kind.contextGroup() == ContextSegmentGroup.CONFIG }.map { it.kind },
        )
        assertEquals(
            listOf(
                ContextSegmentKind.COMPACTED_HISTORY,
                ContextSegmentKind.MESSAGES,
                ContextSegmentKind.ATTACHMENTS,
                ContextSegmentKind.TOOL_HISTORY,
                ContextSegmentKind.MEMORY,
            ),
            segments.filter { it.kind.contextGroup() == ContextSegmentGroup.SESSION }.map { it.kind },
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
        val composed = settings.composedSystemPrompt(presets)
        assertTrue(composed.startsWith("You are a fiction writer.\n\nYou are a prose writer."))
        assertTrue(composed.contains("Stay in character."))
        assertTrue(composed.contains(BAN_ENGLISH_THINKING_PROMPT))
        assertFalse(composed.contains("This one is off."))
    }

    @Test
    fun `grouped breakdown sorts each group by tokens and keeps reserves out`() {
        val stats = ContextStats(
            usedTokens = 100,
            windowTokens = 1_000,
            messageCount = 1,
            totalTokens = 100,
            compactedTokenSaving = 0,
            avgTtftMs = null,
            avgTps = null,
            totalThinkingSeconds = null,
            hasCompaction = false,
            breakdown = usedContextSegments(
                systemPromptTokens = 30,
                presetTokens = 20,
                compactedTokens = 0,
                messageTokens = 40,
                attachmentTokens = 10,
                toolDeclarationTokens = 15,
                toolHistoryTokens = 0,
            ),
            autoCompactReserveTokens = 100,
        )

        assertEquals(
            listOf(ContextSegmentKind.SYSTEM_PROMPT, ContextSegmentKind.PRESETS, ContextSegmentKind.TOOL_DECLARATIONS),
            stats.usedForGroup(ContextSegmentGroup.CONFIG).map { it.kind },
        )
        assertEquals(
            listOf(ContextSegmentKind.MESSAGES, ContextSegmentKind.ATTACHMENTS),
            stats.usedForGroup(ContextSegmentGroup.SESSION).map { it.kind },
        )
    }

    @Test
    fun `reserve and free space do not affect used percentage`() {
        val stats = ContextStats(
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

        assertEquals(0.6f, stats.ratio)
        assertEquals(60, stats.percent)
        assertEquals(20, stats.freeTokens)
        assertEquals(
            listOf(
                ContextSegmentKind.MESSAGES,
                ContextSegmentKind.AUTO_COMPACT_RESERVE,
                ContextSegmentKind.FREE_SPACE,
            ),
            stats.segments.map { it.kind },
        )
        assertEquals(60, stats.segments.filter { it.isUsed }.sumOf { it.tokens })
    }

    @Test
    fun `auto compact remaining clamps at zero`() {
        assertEquals(32, autoCompactRemainingTokens(usedTokens = 68, thresholdTokens = 100))
        assertEquals(0, autoCompactRemainingTokens(usedTokens = 110, thresholdTokens = 100))
        assertEquals(968_000, autoCompactThresholdTokens(windowTokens = 1_000_000, reserveTokens = 32_000))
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
    }

    @Test
    fun `lower threshold moves warning and danger colors earlier`() {
        fun stats(reserve: Int) = ContextStats(
            usedTokens = 0,
            windowTokens = 128_000,
            messageCount = 0,
            totalTokens = 0,
            compactedTokenSaving = 0,
            avgTtftMs = null,
            avgTps = null,
            totalThinkingSeconds = null,
            hasCompaction = false,
            autoCompactReserveTokens = reserve,
        )

        val economy = stats(96_000)
        val balanced = stats(64_000)
        val default = stats(32_000)
        assertTrue(economy.warningRatio < balanced.warningRatio)
        assertTrue(balanced.warningRatio < default.warningRatio)
        assertTrue(economy.dangerRatio < default.dangerRatio)
    }

    @Test
    fun `tool breakdown counts only signed read-link history that is sent back`() {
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

        assertTrue(tokens > 0)
        assertEquals(0, outgoingToolHistoryTokens(listOf(message), allowedModel = "other-model"))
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
}
