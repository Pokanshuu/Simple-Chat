package com.simplechat.app.ui.chat

import com.simplechat.app.net.AgentRuntimeState
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ChatApi
import com.simplechat.app.net.OutMessageDto
import com.simplechat.app.net.ReplyBlock
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * G4: OpenAI-compatible Chat Completions + thinking + tools requires
 * `reasoning_content` on every historical assistant message. These tests lock
 * the replay extraction (own thinking only, never inherited) and the fallback
 * guard that disables tools instead of sending an incomplete history.
 */
class OpenAiReplayTest {

    private fun message(
        id: String,
        role: MessageRole = MessageRole.ASSISTANT,
        reasoning: String? = null,
        timeline: List<ReplyBlock> = emptyList(),
    ) = UiMessage(id = id, role = role, content = "content-$id", reasoning = reasoning, timeline = timeline)

    @Test
    fun assistantReasoningComesFromItsOwnNonInheritedThinkingBlocks() {
        val own = message(
            "a1",
            reasoning = "legacy-fallback",
            timeline = listOf(
                ReplyBlock.Thinking("first "),
                ReplyBlock.Text("answer"),
                ReplyBlock.Thinking("second"),
            ),
        )
        assertEquals("first second", replayableAssistantReasoning(own))

        // Edited-reply chain is display-only and must never be replayed.
        val onlyInherited = message(
            "a2",
            reasoning = "old chain (inherited)",
            timeline = listOf(
                ReplyBlock.Thinking("old chain", inherited = true),
                ReplyBlock.Text("edited answer"),
            ),
        )
        assertNull(replayableAssistantReasoning(onlyInherited))

        // A mixed timeline replays only what the model actually produced.
        val mixed = message(
            "a3",
            reasoning = "old chain + new chain",
            timeline = listOf(
                ReplyBlock.Thinking("old ", inherited = true),
                ReplyBlock.Thinking("new"),
            ),
        )
        assertEquals("new", replayableAssistantReasoning(mixed))
    }

    @Test
    fun reasoningFallsBackToPersistedTextOnlyWhenThereIsNoThinkingTimeline() {
        val legacy = message("a4", reasoning = "  old reasoning  ")
        assertEquals("  old reasoning  ", replayableAssistantReasoning(legacy))

        // Blank/absent reasoning is missing — caller must disable tools, not send "".
        assertNull(replayableAssistantReasoning(message("a5", reasoning = "   ")))
        assertNull(replayableAssistantReasoning(message("a6")))

        // User messages never contribute reasoning_content.
        val user = message("u1", role = MessageRole.USER, reasoning = "user text")
        assertNull(replayableAssistantReasoning(user))
    }

    @Test
    fun outgoingReasoningMapOnlyContainsAssistantMessagesWithReplayableText() {
        val map = outgoingReasoningByMessageId(
            listOf(
                message("u", role = MessageRole.USER, reasoning = "ignore"),
                message("a1", reasoning = "r1"),
                message("a2", timeline = listOf(ReplyBlock.Thinking("r2"))),
                message("a3", timeline = listOf(ReplyBlock.Thinking("old", inherited = true))),
            ),
        )
        assertEquals(mapOf("a1" to "r1", "a2" to "r2"), map)
    }

    @Test
    fun guardFiresOnlyForOpenAiChatCompletionsWithThinkingToolsAndMissingReasoning() {
        val ids = listOf("a1", "a2", "a3")
        val all = mapOf("a1" to "r1", "a2" to "r2", "a3" to "r3")
        val partial = mapOf("a1" to "r1", "a3" to "r3")

        val missing = openAiToolReplayGuard(
            apiStyle = ApiStyle.OPENAI,
            thinkingEnabled = true,
            toolsWouldBeOffered = true,
            sendableAssistantIds = ids,
            reasoningByMessageId = partial,
        )
        assertTrue(missing.toolsDisabled)
        assertEquals(listOf("a2"), missing.missingReasoningIds)

        assertFalse(
            openAiToolReplayGuard(ApiStyle.OPENAI, true, true, ids, all).toolsDisabled,
        )
        // No tools offered on this turn (e.g. text-only retry): nothing to replay.
        assertFalse(
            openAiToolReplayGuard(ApiStyle.OPENAI, true, false, ids, partial).toolsDisabled,
        )
        // Thinking disabled: reasoning_content is optional.
        assertFalse(
            openAiToolReplayGuard(ApiStyle.OPENAI, false, true, ids, partial).toolsDisabled,
        )
        // Responses and Anthropic use their own reasoning replay mechanisms.
        for (style in listOf(ApiStyle.OPENAI_RESPONSES, ApiStyle.ANTHROPIC)) {
            assertFalse(
                "style=$style",
                openAiToolReplayGuard(style, true, true, ids, partial).toolsDisabled,
            )
        }
        // New chat / only-user history: there is nothing to replay.
        assertFalse(
            openAiToolReplayGuard(ApiStyle.OPENAI, true, true, emptyList(), emptyMap()).toolsDisabled,
        )
    }

    @Test
    fun guardChecksOnlyTheSendableAssistantIdsThatSurvivePromptFiltering() {
        // A pending streaming placeholder or filtered/empty assistant message is not
        // passed in sendableAssistantIds, so its missing reasoning must not disable tools.
        val guard = openAiToolReplayGuard(
            apiStyle = ApiStyle.OPENAI,
            thinkingEnabled = true,
            toolsWouldBeOffered = true,
            sendableAssistantIds = listOf("sendable-with-reasoning"),
            reasoningByMessageId = mapOf("sendable-with-reasoning" to "r"),
        )
        assertFalse(guard.toolsDisabled)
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
}
