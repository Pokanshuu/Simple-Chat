package com.simplechat.app.ui.chat

import com.simplechat.app.net.AgentRuntimeState
import com.simplechat.app.net.ChatApi
import com.simplechat.app.net.OutMessageDto
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.ReplyBlocks
import com.simplechat.app.net.mayOfferTools
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * G4 FFI contract: reasoning replay extraction and the missing-reasoning guard now
 * live in Rust `prompt_assembly::plan` (shared with iOS through the existing
 * `promptPlan` export). The pure-rule cases are covered by Rust unit tests; this
 * file verifies the Kotlin request/response JSON contract and the host flag.
 */
class OpenAiReplayTest {

    private fun assistant(
        id: String,
        reasoning: String? = null,
        timeline: List<ReplyBlock> = emptyList(),
        sendable: Boolean = true,
    ) = PromptMessageInput(
        id = id,
        role = "assistant",
        content = "content-$id",
        sendable = sendable,
        reasoning = reasoning,
        timeline = ReplyBlocks.encode(timeline),
    )

    private fun user(id: String, content: String = "question") = PromptMessageInput(
        id = id,
        role = "user",
        content = content,
        sendable = true,
    )

    private fun plan(
        apiStyle: String = "OPENAI",
        thinking: Boolean = true,
        tools: Boolean = true,
        messages: List<PromptMessageInput>,
    ) = buildPromptPlan(
        PromptPlanRequest(
            protocol = "OPENAI",
            messages = messages,
            apiStyle = apiStyle,
            thinkingEnabled = thinking,
            toolsWouldBeOffered = tools,
        ),
    )

    @Test
    fun planExtractsOwnThinkingOrReasoningAndFlagsMissingHistory() {
        val plan = plan(
            messages = listOf(
                user("u1"),
                assistant(
                    "a1",
                    reasoning = "legacy fallback",
                    timeline = listOf(
                        ReplyBlock.Thinking("own "),
                        ReplyBlock.Text("answer one"),
                        ReplyBlock.Thinking("chain"),
                    ),
                ),
                assistant("a2", reasoning = "fallback reasoning"),
                assistant(
                    "a3",
                    reasoning = "old chain (inherited)",
                    timeline = listOf(
                        ReplyBlock.Thinking("old chain", inherited = true),
                        ReplyBlock.Text("edited answer"),
                    ),
                ),
                assistant("a4", sendable = false),
                user("u2", "next"),
            ),
        )
        assertEquals(
            mapOf("a1" to "own chain", "a2" to "fallback reasoning"),
            plan.reasoningByMessageId,
        )
        assertEquals(listOf("a1", "a2", "a3"), plan.sendableAssistantIds)
        assertEquals(listOf("a3"), plan.missingReasoningIds)
        assertTrue("missing history must disable tools", plan.toolsDisabled)
        assertFalse("missing history must not replay partial reasoning", plan.replayReasoning)
    }

    @Test
    fun planAllowsReplayOnlyWhenEverySendableAssistantHasReasoning() {
        val plan = plan(
            messages = listOf(
                user("u1"),
                assistant("a1", reasoning = "r1"),
                assistant("a2", timeline = listOf(ReplyBlock.Thinking("r2"))),
                user("u2", "next"),
            ),
        )
        assertEquals(mapOf("a1" to "r1", "a2" to "r2"), plan.reasoningByMessageId)
        assertEquals(emptyList<String>(), plan.missingReasoningIds)
        assertFalse(plan.toolsDisabled)
        assertTrue(plan.replayReasoning)
    }

    @Test
    fun planG4IsInactiveOutsideOpenAiChatCompletionsOrWithoutThinkingTools() {
        val missing = listOf(
            user("u1"),
            assistant("a1"),
            user("u2", "next"),
        )
        for (style in listOf("OPENAI_RESPONSES", "ANTHROPIC", "")) {
            val p = plan(apiStyle = style, messages = missing)
            assertEquals("style=$style", emptyMap<String, String>(), p.reasoningByMessageId)
            assertEquals("style=$style", emptyList<String>(), p.sendableAssistantIds)
            assertEquals("style=$style", emptyList<String>(), p.missingReasoningIds)
            assertFalse("style=$style", p.toolsDisabled)
            assertFalse("style=$style", p.replayReasoning)
        }
        for ((thinking, tools) in listOf(false to true, true to false)) {
            val p = plan(thinking = thinking, tools = tools, messages = missing)
            assertEquals(emptyMap<String, String>(), p.reasoningByMessageId)
            assertEquals(emptyList<String>(), p.missingReasoningIds)
            assertFalse(p.toolsDisabled)
            assertFalse(p.replayReasoning)
        }
        // Complete history: reasoning is still available for diagnostics, but is not
        // replayed when tools are not offered on this turn.
        val complete = plan(
            thinking = true,
            tools = false,
            messages = listOf(user("u1"), assistant("a1", reasoning = "r"), user("u2")),
        )
        assertEquals(mapOf("a1" to "r"), complete.reasoningByMessageId)
        assertFalse(complete.replayReasoning)
    }

    @Test
    fun chatDtoSerializesReasoningContentOnlyWhenItIsPresent() {
        // Wire encoding is ChatApi.defaultJson(): explicitNulls = false, so a
        // cleared reasoningContent is omitted rather than sent as JSON null.
        val wireJson = ChatApi.defaultJson()
        val withReasoning = wireJson.encodeToString(
            OutMessageDto("assistant", JsonPrimitive("answer"), reasoningContent = "thought"),
        )
        assertTrue(withReasoning.contains("\"reasoning_content\":\"thought\""))
        val without = wireJson.encodeToString(
            OutMessageDto("assistant", JsonPrimitive("answer"), reasoningContent = null),
        )
        assertFalse(without.contains("reasoning_content"))
    }

    @Test
    fun runtimeCapabilitiesThatCanOfferToolsAreRecognizedConservatively() {
        assertFalse(AgentRuntimeState().mayOfferTools())
        for (state in listOf(
            AgentRuntimeState(webConfigured = true, webSwitchOn = true, clientSearchEnabled = true),
            AgentRuntimeState(webFetchEnabled = true),
            AgentRuntimeState(imageConfigured = true, imageExposed = true),
            AgentRuntimeState(nativeSearchEnabled = true),
            AgentRuntimeState(nativeFetchEnabled = true),
            AgentRuntimeState(automaticSearchEnabled = true),
        )) {
            assertTrue(state.toString(), state.mayOfferTools())
        }
        // Capability known but not exposed cannot produce a tool in this turn.
        assertFalse(AgentRuntimeState(imageConfigured = true, imageExposed = false).mayOfferTools())
    }
}
