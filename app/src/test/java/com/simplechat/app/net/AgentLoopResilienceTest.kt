package com.simplechat.app.net

import com.simplechat.app.net.anthropic.AnthropicMessageParam
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Resilience of the agent loop against protocol drift in OpenAI-compatible gateways.
 *
 * Every case here used to end the turn with an exception or silently drop the tool call:
 * a gateway-specific stop reason, an oversized batch, a blank/replayed call id, or a repeated
 * function-name delta. The loop must degrade to a structured tool result and keep the answer.
 */
class AgentLoopResilienceTest {

    private fun runtime() = AgentRuntimeState(
        webConfigured = true, webSwitchOn = true, clientSearchEnabled = true,
    )

    @Test
    fun completeToolCallExecutesEvenWhenTheGatewayReportsAnotherStopReason() = runBlocking {
        for (reason in listOf("stop", "function_call", null)) {
            var executed = 0
            var requests = 0
            val events = agentLoop(
                session = null,
                style = ApiStyle.OPENAI,
                nativeSearch = { executed++; AgentToolOutcome.success("evidence") },
                runtime = { runtime() },
            ) { _, _, _ ->
                when (++requests) {
                    1 -> flowOf(
                        StreamEvent.ToolCallDelta(0, "call-1", IndependentSearchName, """{"query":"q"}"""),
                        StreamEvent.Stopped(reason),
                    )
                    else -> flowOf(StreamEvent.Content("answer"), StreamEvent.Stopped("stop"))
                }
            }.toList()
            assertEquals("stop reason=$reason executed", 1, executed)
            assertEquals("stop reason=$reason rounds", 2, requests)
            assertTrue("stop reason=$reason answer", events.any { it is StreamEvent.Content && it.text == "answer" })
        }
    }

    @Test
    fun refusalAndTruncationStillSkipExecution() = runBlocking {
        for (reason in listOf("refusal", "length", "max_tokens", "content_filter")) {
            var executed = 0
            agentLoop(
                session = null,
                style = ApiStyle.OPENAI,
                nativeSearch = { executed++; AgentToolOutcome.success("must not run") },
                runtime = { runtime() },
            ) { _, _, _ ->
                flowOf(
                    StreamEvent.ToolCallDelta(0, "call-1", IndependentSearchName, """{"query":"q"}"""),
                    StreamEvent.Stopped(reason),
                )
            }.toList()
            assertEquals("stop reason=$reason", 0, executed)
        }
    }

    @Test
    fun oversizedCallBatchIsTrimmedInsteadOfAbortingTheTurn() = runBlocking {
        var executed = 0
        var requests = 0
        var statuses: List<String> = emptyList()
        agentLoop(
            session = null,
            style = ApiStyle.OPENAI,
            nativeSearch = { executed++; AgentToolOutcome.success("ok") },
            runtime = { runtime() },
        ) { history, _, _ ->
            if (++requests == 1) {
                val frames = mutableListOf<StreamEvent>()
                repeat(6) { index ->
                    frames += StreamEvent.ToolCallDelta(index, "c$index", IndependentSearchName, """{"query":"q$index"}""")
                }
                frames += StreamEvent.Stopped("tool_calls")
                flowOf(*frames.toTypedArray())
            } else {
                statuses = history.transcript.events
                    .filter { it.kind == AgentTranscriptKind.TOOL_RESULT }
                    .map { checkNotNull(it.status) }
                flowOf(StreamEvent.Content("done"), StreamEvent.Stopped("stop"))
            }
        }.toList()
        // AgentHarnessPolicy.maxToolCallsPerRound == 4
        assertEquals(4, executed)
        assertEquals(2, requests)
        assertEquals(4, statuses.count { it == "success" })
        assertEquals(2, statuses.count { it == "budget_exceeded" })
    }

    @Test
    fun cumulativeTurnResultBudgetStopsFurtherCallsInTheSameRound() = runBlocking {
        var executed = 0
        var requests = 0
        var statuses: List<String> = emptyList()
        agentLoop(
            session = null,
            style = ApiStyle.OPENAI,
            nativeSearch = { executed++; AgentToolOutcome.success("x".repeat(1000)) },
            runtime = { runtime() },
            // 2500 chars for the whole turn: three 1000-char results fit (the
            // third exhausts the budget), the fourth call must not execute.
            turnBudget = {
                ToolTurnBudget(
                    allowTools = true,
                    resultCharBudget = 12_000,
                    maxToolCallsThisRound = 4,
                    turnResultCharBudget = 2_500,
                )
            },
        ) { history, _, _ ->
            if (++requests == 1) {
                val frames = mutableListOf<StreamEvent>()
                repeat(4) { index ->
                    frames += StreamEvent.ToolCallDelta(index, "c$index", IndependentSearchName, """{"query":"q$index"}""")
                }
                frames += StreamEvent.Stopped("tool_calls")
                flowOf(*frames.toTypedArray())
            } else {
                statuses = history.transcript.events
                    .filter { it.kind == AgentTranscriptKind.TOOL_RESULT }
                    .map { checkNotNull(it.status) }
                flowOf(StreamEvent.Content("done"), StreamEvent.Stopped("stop"))
            }
        }.toList()
        assertEquals(3, executed)
        assertEquals(2, requests)
        assertEquals(3, statuses.count { it == "success" })
        assertEquals(1, statuses.count { it == "budget_exceeded" })
    }

    @Test
    fun compactOldToolResultsTruncatesOlderResultsButPreservesPairing() {
        val marker = CompactedToolResultMarker
        // OpenAI Chat Completions: only the newest tool message stays intact.
        val chat = WebToolHistory()
        chat.chat += OutMessageDto("tool", JsonPrimitive("old1-" + "a".repeat(200)), toolCallId = "call-1")
        chat.chat += OutMessageDto("tool", JsonPrimitive("old2-" + "b".repeat(200)), toolCallId = "call-2")
        chat.chat += OutMessageDto("tool", JsonPrimitive("new-" + "c".repeat(200)), toolCallId = "call-3")
        assertEquals(2, chat.compactOldToolResults(keepLatest = 1, excerptChars = 10))
        val chatTexts = chat.chat.map { (it.content as JsonPrimitive).content }
        assertTrue(chatTexts[0].startsWith("old1-") && chatTexts[0].endsWith(marker))
        assertTrue(chatTexts[1].startsWith("old2-") && chatTexts[1].endsWith(marker))
        assertEquals("new-" + "c".repeat(200), chatTexts[2])
        assertEquals(listOf("call-1", "call-2", "call-3"), chat.chat.map { it.toolCallId })

        // Anthropic: assistant tool_use blocks untouched; older tool_result contents
        // shortened; tool_use_id pairing and order preserved.
        val anthropic = WebToolHistory()
        for (i in 1..3) {
            anthropic.messages += AnthropicMessageParam(
                "assistant",
                JsonArray(listOf(JsonObject(mapOf(
                    "type" to JsonPrimitive("tool_use"), "id" to JsonPrimitive("u$i"),
                    "name" to JsonPrimitive("web_search"), "input" to JsonObject(emptyMap()),
                )))),
            )
            anthropic.messages += AnthropicMessageParam(
                "user",
                JsonArray(listOf(JsonObject(mapOf(
                    "type" to JsonPrimitive("tool_result"), "tool_use_id" to JsonPrimitive("u$i"),
                    "content" to JsonPrimitive(if (i == 3) "new-" + "c".repeat(200) else "old$i-" + "x".repeat(200)),
                )))),
            )
        }
        assertEquals(2, anthropic.compactOldToolResults(keepLatest = 1, excerptChars = 10))
        val assistantIds = anthropic.messages.filter { it.role == "assistant" }
            .map { (it.content as JsonArray)[0].jsonObject["id"]!!.jsonPrimitive.content }
        assertEquals(listOf("u1", "u2", "u3"), assistantIds)
        val results = anthropic.messages.filter { it.role == "user" }.map { (it.content as JsonArray)[0].jsonObject }
        assertEquals(listOf("u1", "u2", "u3"), results.map { it["tool_use_id"]!!.jsonPrimitive.content })
        assertTrue((results[0]["content"] as JsonPrimitive).content.endsWith(marker))
        assertTrue((results[1]["content"] as JsonPrimitive).content.endsWith(marker))
        assertEquals("new-" + "c".repeat(200), (results[2]["content"] as JsonPrimitive).content)

        // OpenAI Responses: function_call_output entries; call_id stays paired.
        val responses = WebToolHistory()
        for (i in 1..3) {
            responses.responses += JsonObject(mapOf(
                "type" to JsonPrimitive("function_call_output"),
                "call_id" to JsonPrimitive("call-$i"),
                "output" to JsonPrimitive(if (i == 3) "new-" + "c".repeat(200) else "old$i-" + "x".repeat(200)),
            ))
        }
        assertEquals(2, responses.compactOldToolResults(keepLatest = 1, excerptChars = 10))
        val outputs = responses.responses.map { it.jsonObject }
        assertEquals(listOf("call-1", "call-2", "call-3"), outputs.map { it["call_id"]!!.jsonPrimitive.content })
        assertTrue((outputs[0]["output"] as JsonPrimitive).content.endsWith(marker))
        assertTrue((outputs[1]["output"] as JsonPrimitive).content.endsWith(marker))
        assertEquals("new-" + "c".repeat(200), (outputs[2]["output"] as JsonPrimitive).content)
    }

    @Test
    fun agentLoopCompactsOlderToolResultsWhenBudgetAsks() = runBlocking {
        var executed = 0
        var requests = 0
        var latestIntact = false
        var statuses: List<String> = emptyList()
        agentLoop(
            session = null,
            style = ApiStyle.OPENAI,
            nativeSearch = { executed++; AgentToolOutcome.success("r$executed:" + "x".repeat(200)) },
            runtime = { runtime() },
            turnBudget = {
                ToolTurnBudget(
                    allowTools = true,
                    resultCharBudget = 12_000,
                    maxToolCallsThisRound = 4,
                    turnResultCharBudget = Int.MAX_VALUE,
                    compactToolHistory = true,
                    keepRecentToolResults = 1,
                    oldToolResultCharLimit = 20,
                )
            },
        ) { history, _, _ ->
            if (++requests == 1) {
                val frames = mutableListOf<StreamEvent>()
                repeat(3) { index ->
                    frames += StreamEvent.ToolCallDelta(index, "c$index", IndependentSearchName, """{"query":"q$index"}""")
                }
                frames += StreamEvent.Stopped("tool_calls")
                flowOf(*frames.toTypedArray())
            } else {
                val toolMessages = history.chat.filter { it.role == "tool" }
                latestIntact = (toolMessages.last().content as? JsonPrimitive)?.content?.length == "r3:".length + 200
                statuses = history.transcript.events
                    .filter { it.kind == AgentTranscriptKind.STATE_CHANGE }
                    .mapNotNull { it.status }
                flowOf(StreamEvent.Content("done"), StreamEvent.Stopped("stop"))
            }
        }.toList()
        assertEquals(3, executed)
        assertEquals(2, requests)
        assertTrue("tool_history_compacted" in statuses)
        assertTrue("newest tool result must stay intact", latestIntact)
    }

    @Test
    fun blankAndReplayedCallIdsAreRepairedWithoutLosingTheAnswer() = runBlocking {
        var executed = 0
        var requests = 0
        agentLoop(
            session = null,
            style = ApiStyle.OPENAI,
            nativeSearch = { executed++; AgentToolOutcome.success("ok") },
            runtime = { runtime() },
        ) { history, _, _ ->
            if (++requests == 1) {
                flowOf(
                    StreamEvent.ToolCallDelta(0, "", IndependentSearchName, """{"query":"a"}"""),
                    StreamEvent.ToolCallDelta(1, "same", IndependentSearchName, """{"query":"b"}"""),
                    StreamEvent.ToolCallDelta(2, "same", IndependentSearchName, """{"query":"c"}"""),
                    StreamEvent.Stopped("tool_calls"),
                )
            } else {
                val ids = checkNotNull(history.chat.first().toolCalls)
                    .map { (it as JsonObject)["id"]!!.jsonPrimitive.content }
                assertEquals(3, ids.size)
                assertEquals(3, ids.distinct().size)
                assertTrue(ids.none { it.isBlank() })
                // The replayed call is answered, not executed.
                assertTrue(history.chat.last().content.toString().contains("Replayed"))
                flowOf(StreamEvent.Content("done"), StreamEvent.Stopped("stop"))
            }
        }.toList()
        assertEquals(2, executed)
        assertEquals(2, requests)
    }

    @Test
    fun oversizedArgumentsBecomeInvalidArgumentsInsteadOfACrash() = runBlocking {
        var executed = 0
        var requests = 0
        agentLoop(
            session = null,
            style = ApiStyle.OPENAI,
            nativeSearch = { executed++; AgentToolOutcome.success("ok") },
            runtime = { runtime() },
        ) { history, _, _ ->
            if (++requests == 1) {
                flowOf(
                    StreamEvent.ToolCallDelta(0, "big", IndependentSearchName, "{\"query\":\"" + "x".repeat(9_000) + "\"}"),
                    StreamEvent.Stopped("tool_calls"),
                )
            } else {
                assertTrue(history.chat.last().content.toString().contains("truncated"))
                flowOf(StreamEvent.Content("done"), StreamEvent.Stopped("stop"))
            }
        }.toList()
        assertEquals(0, executed)
        assertEquals(2, requests)
    }

    @Test
    fun repeatedNameDeltasDoNotTurnKnownToolsIntoUnknownOnes() = runBlocking {
        var executed = 0
        var requests = 0
        agentLoop(
            session = null,
            style = ApiStyle.OPENAI,
            nativeSearch = { executed++; AgentToolOutcome.success("ok") },
            runtime = { runtime() },
        ) { _, _, _ ->
            if (++requests == 1) {
                flowOf(
                    StreamEvent.ToolCallDelta(0, "id1", IndependentSearchName, null),
                    StreamEvent.ToolCallDelta(0, null, IndependentSearchName, null),
                    StreamEvent.ToolCallDelta(0, null, IndependentSearchName, """{"query":"q"}"""),
                    StreamEvent.Stopped("tool_calls"),
                )
            } else {
                flowOf(StreamEvent.Content("done"), StreamEvent.Stopped("stop"))
            }
        }.toList()
        assertEquals(1, executed)
        assertEquals(2, requests)
    }

    @Test
    fun toolNameFragmentsAndRepeatsBothResolveToTheWireName() {
        assertEquals("web_search", mergedToolName("web", "_search"))
        assertEquals("web_search", mergedToolName("web_search", "web_search"))
        assertEquals("web_search", mergedToolName("we", "web_search"))
        assertEquals("generate_image", mergedToolName("generate_", "image"))
    }

    @Test
    fun exhaustedWebBudgetIsReportedAsSpentNotUnavailable() {
        val instruction = agentCapabilityInstruction(
            webConfigured = true, webEnabled = false, webFetchEnabled = false,
            imageConfigured = false, imageExposed = false, webSwitchOn = true, webBudgetExhausted = true,
        )
        assertTrue(instruction.contains("web_search=used_this_turn_budget_exhausted"))
        assertFalse(instruction.contains("web_search=unavailable"))
        assertTrue(instruction.contains("budget for this turn is spent"))
    }

    @Test
    fun capabilityDenialRecoversOnceEvenWithoutSwitchPhrasing() = runBlocking {
        var requests = 0
        var retries = 0
        agentLoop(
            session = null,
            style = ApiStyle.OPENAI,
            runtime = { runtime() },
            onSearchAnswerRetry = { retries++ },
        ) { _, _, _ ->
            when (++requests) {
                1 -> flowOf(StreamEvent.Content("我没有联网能力，无法查询实时天气。"), StreamEvent.Stopped("stop"))
                else -> flowOf(StreamEvent.Content("已按当前工具完成查询。"), StreamEvent.Stopped("stop"))
            }
        }.toList()
        // Exactly one recovery round: the denial shape is broader than the switch wording.
        assertEquals(1, retries)
        assertEquals(2, requests)
    }

    @Test
    fun searchSwitchRestartOnlyAppliesBeforeAnyVisibleOutput() {
        // The user turned search on while the request was still thinking: resend with the new state.
        assertTrue(shouldRestartForSearchSwitch(false, true, true, bodyCommitted = false, toolCalled = false))
        // Turning it off is handled by the executor refusing the call, not by a resend.
        assertFalse(shouldRestartForSearchSwitch(true, false, true, bodyCommitted = false, toolCalled = false))
        // Nothing to restart when the app cannot search at all.
        assertFalse(shouldRestartForSearchSwitch(false, true, false, bodyCommitted = false, toolCalled = false))
        // Visible text or an executed tool call must never be retracted.
        assertFalse(shouldRestartForSearchSwitch(false, true, true, bodyCommitted = true, toolCalled = false))
        assertFalse(shouldRestartForSearchSwitch(false, true, true, bodyCommitted = false, toolCalled = true))
        // Unchanged state is a no-op.
        assertFalse(shouldRestartForSearchSwitch(true, true, true, bodyCommitted = false, toolCalled = false))
    }

    @Test
    fun theModelSeesTheSpentBudgetOnTheThirdRound() = runBlocking {
        var requests = 0
        agentLoop(
            session = null,
            style = ApiStyle.OPENAI,
            nativeSearch = { query -> AgentToolOutcome.success("evidence $query") },
            runtime = { runtime() },
        ) { history, offer, _ ->
            when (++requests) {
                1 -> flowOf(
                    StreamEvent.ToolCallDelta(0, "a", IndependentSearchName, """{"query":"q1"}"""),
                    StreamEvent.Stopped("tool_calls"),
                )
                2 -> flowOf(
                    StreamEvent.ToolCallDelta(0, "b", IndependentSearchName, """{"query":"q2"}"""),
                    StreamEvent.Stopped("tool_calls"),
                )
                else -> {
                    assertFalse(offer)
                    assertTrue(history.runtimeInstruction.contains("used_this_turn_budget_exhausted"))
                    flowOf(StreamEvent.Content("done"), StreamEvent.Stopped("stop"))
                }
            }
        }.toList()
        assertEquals(3, requests)
    }

    @Test
    fun anthropicToolLoopReplaysCompleteAssistantContentInStreamOrder() = runBlocking {
        var requests = 0
        var assistantBlocks: JsonArray? = null
        var toolResultId: String? = null
        agentLoop(
            session = null,
            style = ApiStyle.ANTHROPIC,
            nativeSearch = { AgentToolOutcome.success("evidence") },
            runtime = { runtime() },
        ) { history, _, _ ->
            when (++requests) {
                1 -> flowOf(
                    StreamEvent.BlockStart(0, ReplyBlock.Thinking(thinking = "")),
                    StreamEvent.ThinkingDelta(0, "plan "),
                    StreamEvent.SignatureDelta(0, "sig-1"),
                    StreamEvent.BlockStop(0),
                    StreamEvent.BlockStart(1, ReplyBlock.Text(text = "")),
                    StreamEvent.TextDelta(1, "Checking now."),
                    StreamEvent.BlockStop(1),
                    StreamEvent.ToolCallDelta(2, "call-1", IndependentSearchName, """{"query":"q"}"""),
                    StreamEvent.BlockStop(2),
                    StreamEvent.Stopped("tool_use"),
                )
                else -> {
                    val assistant = history.messages.first { it.role == "assistant" }
                    assistantBlocks = assistant.content.jsonArray
                    val results = history.messages.first { it.role == "user" }.content.jsonArray
                    toolResultId = results[0].jsonObject["tool_use_id"]?.jsonPrimitive?.content
                    flowOf(
                        StreamEvent.BlockStart(0, ReplyBlock.Text(text = "answer")),
                        StreamEvent.Stopped("end_turn"),
                        StreamEvent.Done,
                    )
                }
            }
        }.toList()

        assertEquals("tool loop must make a second request", 2, requests)
        val blocks = checkNotNull(assistantBlocks)
        assertEquals(
            listOf("thinking", "text", "tool_use"),
            blocks.map { it.jsonObject.getValue("type").jsonPrimitive.content },
        )
        val thinking = blocks[0].jsonObject
        assertEquals("plan ", thinking.getValue("thinking").jsonPrimitive.content)
        assertEquals("sig-1", thinking.getValue("signature").jsonPrimitive.content)
        assertEquals("Checking now.", blocks[1].jsonObject.getValue("text").jsonPrimitive.content)
        val toolUse = blocks[2].jsonObject
        assertEquals("tool_use", toolUse.getValue("type").jsonPrimitive.content)
        assertEquals("call-1", toolUse.getValue("id").jsonPrimitive.content)
        assertEquals(IndependentSearchName, toolUse.getValue("name").jsonPrimitive.content)
        assertEquals("q", toolUse.getValue("input").jsonObject.getValue("query").jsonPrimitive.content)
        assertEquals("call-1", toolResultId)
    }
}
