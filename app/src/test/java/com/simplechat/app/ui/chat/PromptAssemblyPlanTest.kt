package com.simplechat.app.ui.chat

import com.simplechat.app.net.OpenAiInstructionsRequest
import com.simplechat.app.net.buildOpenAiInstructionsPlan
import com.simplechat.app.net.imageAnswerInstruction
import com.simplechat.app.net.imageToolInstruction
import com.simplechat.app.net.serverSearchInstruction
import com.simplechat.app.net.webAnswerInstruction
import com.simplechat.app.net.webToolInstruction
import com.simplechat.core.promptInstructionsPlan
import com.simplechat.core.promptPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P0-5 FFI 契约：提示词/请求装配规则的唯一来源是 Rust
 * `chat_runtime::prompt_assembly`；Kotlin 只负责把宿主收集/本地化的输入
 * 序列化、把计划 JSON 映射回 DTO。规则本体（新行布局、空白规则、记忆目标、
 * 尾部注记分支、指令顺序与插入位置）在 Rust 单测里逐条钉住。
 */
class PromptAssemblyPlanTest {

    private fun message(
        id: String,
        role: String,
        content: String,
        sendable: Boolean = true,
        hasAttachments: Boolean = false,
    ) = PromptMessageInput(id, role, content, sendable, hasAttachments)

    @Test
    fun `G10 memory history replays saved prefixes and keeps earlier turns byte-stable`() {
        val second = buildPromptPlan(
            PromptPlanRequest(
                protocol = "OPENAI",
                memoryText = "M2",
                memoryHistory = listOf(PromptMemoryHistoryInput("u1", "M1")),
                messages = listOf(
                    message("u1", "user", "first"),
                    message("a1", "assistant", "answer"),
                    message("u2", "user", "second"),
                ),
            )
        )
        assertEquals("M1\n\nfirst", second.messages[0].text)
        assertEquals("M2\n\nsecond", second.messages[2].text)
        assertEquals(
            listOf(PromptMemoryPrefix("u1", "M1\n\n"), PromptMemoryPrefix("u2", "M2\n\n")),
            second.memoryPrefixes,
        )

        // Next turn: u1/u2 keep the exact text they were sent with; only u3 gets M3.
        val third = buildPromptPlan(
            PromptPlanRequest(
                protocol = "ANTHROPIC",
                memoryText = "M3",
                memoryHistory = listOf(
                    PromptMemoryHistoryInput("u1", "M1"),
                    PromptMemoryHistoryInput("u2", "M2"),
                ),
                messages = listOf(
                    message("u1", "user", "first"),
                    message("a1", "assistant", "answer"),
                    message("u2", "user", "second"),
                    message("a2", "assistant", "reply"),
                    message("u3", "user", "third"),
                ),
            )
        )
        assertEquals(second.messages[0].text, third.messages[0].text)
        assertEquals(second.messages[2].text, third.messages[2].text)
        assertEquals("M3\n\nthird", third.messages[4].text)
        assertEquals("u3", third.memoryMessageId)
        assertEquals("M3\n\n", third.memoryPrefix)
        assertEquals(
            listOf(
                PromptMemoryPrefix("u1", "M1\n\n"),
                PromptMemoryPrefix("u2", "M2\n\n"),
                PromptMemoryPrefix("u3", "M3\n\n"),
            ),
            third.memoryPrefixes,
        )

        // Retry after memory changed: the active latest user takes the current text,
        // not the older saved entry.
        val retry = buildPromptPlan(
            PromptPlanRequest(
                protocol = "ANTHROPIC",
                memoryText = "M-new",
                memoryHistory = listOf(PromptMemoryHistoryInput("u2", "M2")),
                messages = listOf(
                    message("u1", "user", "first"),
                    message("a1", "assistant", "answer"),
                    message("u2", "user", "second"),
                ),
            )
        )
        assertEquals("M-new\n\nsecond", retry.messages[2].text)
        assertEquals("M-new\n\n", retry.memoryPrefix)
    }

    @Test
    fun `anthropic plan composes system tail note and memory target`() {
        val plan = buildPromptPlan(
            PromptPlanRequest(
                protocol = "ANTHROPIC",
                presets = listOf(PromptPresetInput("p1", "Preset")),
                enabledPresetIds = listOf("p1"),
                systemPrompt = "Sys",
                banEnglishThinking = true,
                headContext = "HEAD",
                modelSwitchContext = "SWITCH",
                recapIntro = "RECAP:",
                summary = "SUMMARY",
                officialDeepSeek = true,
                memoryText = "MEMORY",
                messages = listOf(
                    message("u1", "user", "first"),
                    message("a1", "assistant", "answer"),
                    message("u2", "user", "second"),
                ),
            )
        )
        // Canonical ban prompt comes from Rust; Kotlin has no text copy.
        assertEquals(134, plan.banEnglishPrompt.length)
        assertEquals(
            "Preset\n\nSys\n\n${plan.banEnglishPrompt}\nHEAD\n\nSWITCH\n\n\nRECAP:SUMMARY",
            plan.anthropicSystem,
        )
        assertEquals(listOf("Preset"), plan.presetContents)
        assertEquals("Preset", plan.presetPromptText)
        assertEquals(PromptTailNote(false, false, true), plan.tailNote)
        assertEquals("u2", plan.memoryMessageId)
        assertEquals("MEMORY\n\n", plan.memoryPrefix)
        assertEquals("MEMORY\n\nsecond", plan.messages[2].text)
        assertTrue(plan.hasUser)
    }

    @Test
    fun `openai plan orders system blocks and filters outgoing messages`() {
        val plan = buildPromptPlan(
            PromptPlanRequest(
                protocol = "OPENAI",
                presets = listOf(PromptPresetInput("p1", "Preset")),
                enabledPresetIds = listOf("p1"),
                systemPrompt = "Sys",
                research = "  RESEARCH  ",
                modelSwitchContext = "SWITCH",
                recapIntro = "RECAP:",
                summary = "SUMMARY",
                memoryText = "MEMORY",
                messages = listOf(
                    message("u1", "user", "first"),
                    message("a1", "assistant", "answer"),
                    message("u2", "user", "second", hasAttachments = true),
                    message("a2", "assistant", "", sendable = false),
                ),
            )
        )
        assertEquals(
            listOf("research" to "  RESEARCH  ", "modelSwitch" to "SWITCH", "system" to "Preset\n\nSys", "recap" to "RECAP:SUMMARY"),
            plan.systemBlocks.map { it.kind to it.text },
        )
        assertTrue(plan.systemBlocks.all { it.role == "system" })
        assertEquals(
            listOf(
                PromptMessagePlan("u1", "user", "first", false),
                PromptMessagePlan("a1", "assistant", "answer", false),
                PromptMessagePlan("u2", "user", "MEMORY\n\nsecond", true),
            ),
            plan.messages,
        )
        assertTrue(plan.hasUser)
        assertEquals(PromptTailNote(true, true, false), plan.tailNote)

        // The latest user is unsendable: memory targets it, but it is filtered
        // out and no earlier user message gets the prefix.
        val unsendable = buildPromptPlan(
            PromptPlanRequest(
                protocol = "OPENAI",
                memoryText = "MEMORY",
                messages = listOf(
                    message("u1", "user", "first"),
                    message("u2", "user", "", sendable = false),
                ),
            )
        )
        assertEquals("u2", unsendable.memoryMessageId)
        assertEquals(listOf("u1"), unsendable.messages.map { it.id })
        assertFalse(unsendable.messages[0].text.contains("MEMORY"))

        // Assistant-only outgoing path fails the user check in Kotlin callers.
        val noUser = buildPromptPlan(
            PromptPlanRequest(
                protocol = "OPENAI",
                messages = listOf(message("a1", "assistant", "answer")),
            )
        )
        assertFalse(noUser.hasUser)
    }

    @Test
    fun `tail note branch follows protocol and official deepseek`() {
        fun flags(protocol: String, official: Boolean) = buildPromptPlan(
            PromptPlanRequest(protocol = protocol, officialDeepSeek = official)
        ).tailNote
        assertEquals(PromptTailNote(false, false, true), flags("ANTHROPIC", true))
        assertEquals(PromptTailNote(true, true, false), flags("ANTHROPIC", false))
        assertEquals(PromptTailNote(true, true, false), flags("OPENAI", true))
        assertEquals(PromptTailNote(true, true, false), flags("OPENAI_RESPONSES", true))
    }

    @Test
    fun `FFI rejects malformed requests and adapter surfaces null plans`() {
        assertNull(promptPlan("not json"))
        assertNull(promptPlan("[]"))
        assertNull(promptPlan("""{"protocol":"GEMINI"}"""))
        assertNull(promptInstructionsPlan("not json"))
        assertNull(promptInstructionsPlan("[]"))
        val failed = runCatching {
            buildPromptPlan(PromptPlanRequest(protocol = "GEMINI"))
        }
        assertTrue(failed.isFailure)
        // Valid empty flags still produce a plan (empty instruction list).
        val emptyPlan = buildOpenAiInstructionsPlan(OpenAiInstructionsRequest(roles = emptyList()))
        assertTrue(emptyPlan.instructions.isEmpty())
        assertEquals(0, emptyPlan.insertIndex)
    }

    @Test
    fun `instruction plan adapter preserves Rust order and insertion index`() {
        val plan = buildOpenAiInstructionsPlan(
            OpenAiInstructionsRequest(
                roles = listOf("system", "user", "assistant", "user"),
                independentWeb = false,
                webToolCompleted = true,
                imageToolCompleted = true,
                agentStateInstruction = "STATE",
                generateImageTool = true,
                serverSearchEnabled = true,
                automaticSearch = false,
                turnContextNote = "NOTE",
            )
        )
        assertEquals(
            listOf(
                webAnswerInstruction,
                imageAnswerInstruction,
                "STATE",
                imageToolInstruction,
                serverSearchInstruction,
                "NOTE",
            ),
            plan.instructions,
        )
        assertEquals(3, plan.insertIndex)

        // independentWeb replaces webAnswer; automatic search alone adds the
        // server-search instruction; blank state/note are omitted.
        val partial = buildOpenAiInstructionsPlan(
            OpenAiInstructionsRequest(
                roles = listOf("user", "assistant"),
                independentWeb = true,
                webToolCompleted = true,
                agentStateInstruction = "   ",
                automaticSearch = true,
                turnContextNote = " ",
            )
        )
        assertEquals(listOf(webToolInstruction, serverSearchInstruction), partial.instructions)
        assertEquals(0, partial.insertIndex)

        // No user message: insert at the end; empty flags still report position.
        val noUser = buildOpenAiInstructionsPlan(
            OpenAiInstructionsRequest(roles = listOf("assistant"), turnContextNote = "NOTE")
        )
        assertEquals(listOf("NOTE"), noUser.instructions)
        assertEquals(1, noUser.insertIndex)
        val empty = buildOpenAiInstructionsPlan(OpenAiInstructionsRequest(roles = listOf("user", "assistant", "user")))
        assertEquals(emptyList<String>(), empty.instructions)
        assertEquals(2, empty.insertIndex)
    }
}
