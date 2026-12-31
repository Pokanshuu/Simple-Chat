package com.simplechat.app.net

import com.simplechat.app.net.anthropic.AnthropicMessageParam
import com.simplechat.app.net.anthropic.AnthropicRequest
import com.simplechat.app.net.anthropic.AnthropicTool
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.*



/** Only a completed tool stop can execute anything. History is ephemeral and uses the provider's tool-result role. */
internal fun agentLoop(
    session: WebResearchSession?, style: ApiStyle,
    generateImage: (suspend (ImageToolInvocation) -> AgentToolOutcome)? = null,
    nativeSearch: (suspend (String) -> AgentToolOutcome)? = null,
    nativeFetch: (suspend (String) -> AgentToolOutcome)? = null,
    runtime: () -> AgentRuntimeState = {
        AgentRuntimeState(
            webConfigured = session != null || nativeSearch != null || nativeFetch != null,
            webSwitchOn = session != null || nativeSearch != null || nativeFetch != null,
            clientSearchEnabled = session != null || nativeSearch != null,
            webFetchEnabled = session != null || nativeFetch != null,
            imageConfigured = generateImage != null,
            imageExposed = generateImage != null,
        )
    },
    onSearchAnswerRetry: (() -> Unit)? = null,
    onSearchAnswerUnresolved: (() -> Unit)? = null,
    observe: (Int, String) -> Unit = { _, _ -> },
    /**
     * G14: evaluated at the start of each round. `allowTools=false` withdraws
     * every tool for the remaining rounds (the model answers with the evidence
     * already collected); `resultCharBudget` caps this round's tool-result
     * evidence so one long page cannot consume the remaining window.
     */
    turnBudget: (WebToolHistory) -> ToolTurnBudget = { ToolTurnBudget() },
    request: (WebToolHistory, Boolean, ((Int, JsonObject) -> Unit)?) -> Flow<StreamEvent>,
): Flow<StreamEvent> = flow {
    val policy = AgentHarnessPolicy()
    val history = WebToolHistory()
    var webRounds = 0
    var retriedSearchAnswer = false
    val executedCallIds = mutableSetOf<String>()
    repeat(policy.maxRounds + 1) { round ->
        history.round = round
        if (round == policy.maxRounds) history.phase = AgentRoundPhase.FINAL_ANSWER
        val state = runtime()
        val budget = turnBudget(history)
        val budgetAllows = budget.allowTools
        session?.resultCharBudget = budget.resultCharBudget
        // G14: the shared rule also caps how many tool calls may run this round
        // under a tight window (never above the harness policy).
        val maxCallsThisRound = minOf(policy.maxToolCallsPerRound, budget.maxToolCallsThisRound.coerceAtLeast(0))
        // G14: cumulative evidence cap for the turn; Int.MAX_VALUE = legacy no cap.
        var roundResultCharsLeft = budget.turnResultCharBudget.coerceAtLeast(0)
        // G14: when the shared rule asks, shorten older tool results (newest kept
        // intact) before this round's request; pairing ids/roles/order stay unchanged.
        if (budget.compactToolHistory) {
            val compacted = history.compactOldToolResults(
                keepLatest = budget.keepRecentToolResults,
                excerptChars = budget.oldToolResultCharLimit,
            )
            if (compacted > 0) {
                history.transcript.add(AgentTranscriptEvent(
                    kind = AgentTranscriptKind.STATE_CHANGE,
                    round = round,
                    status = "tool_history_compacted",
                    detail = "$compacted older tool result(s) compacted",
                ))
            }
        }
        if (!budgetAllows) {
            history.transcript.add(AgentTranscriptEvent(
                kind = AgentTranscriptKind.STATE_CHANGE,
                round = round,
                status = "context_budget",
                detail = "Tools withheld: in-turn context budget reserve reached",
            ))
        }
        val canOfferTools = round < policy.maxRounds && !history.textOnlyAnswer && budgetAllows
        val runtimeHarness = AgentHarness(state.capabilities, policy)
        val offerWeb = canOfferTools && runtimeHarness.canOfferWeb(webRounds)
        history.imageOffered = canOfferTools && runtimeHarness.canOfferImage(if (history.imageHandled) 1 else 0)
        history.requestState = state.copy(
            automaticSearchEnabled = canOfferTools && state.automaticSearchEnabled,
            webFetchEnabled = offerWeb && state.webFetchEnabled,
            clientSearchEnabled = offerWeb && state.clientSearchEnabled,
            nativeSearchEnabled = canOfferTools && state.nativeSearchEnabled,
            nativeFetchEnabled = canOfferTools && state.nativeFetchEnabled,
            imageExposed = history.imageOffered,
            // The tools are withdrawn for budget reasons, not because the app lost the capability.
            // Saying `unavailable` here is what makes the model tell users it "has no search".
            webBudgetExhausted = webRounds >= policy.maxWebRounds,
        )
        val harness = AgentHarness(history.requestState.capabilities, policy)
        history.runtimeInstruction = history.requestState.instruction() +
            when {
                history.textOnlyAnswer -> textAnswerRecoveryInstruction
                history.phase == AgentRoundPhase.RECOVER_SEARCH -> "\n\nSearch is enabled now. Re-evaluate the unresolved user request with the tools in this request. Earlier assistant statements about the switch are historical. Preserve the user's explicit place and target date when resolving a short follow-up."
                else -> ""
            }
        history.transcript.add(AgentTranscriptEvent(
            kind = AgentTranscriptKind.STATE_CHANGE,
            round = round,
            detail = history.runtimeInstruction,
        ))
        if (history.webOutcome != AgentWebOutcome.NOT_CALLED) {
            history.runtimeInstruction += "\n\nCurrent-turn web outcome: "+history.webOutcome.name.lowercase()+". " +
                "Use only evidence actually returned for the requested target. If evidence is missing, explain the result accurately."
        }
        observe(round, "request phase=${history.phase} switch=${state.webSwitchOn} configured=${state.webConfigured} " +
            "clientSearch=${history.requestState.clientSearchEnabled} clientFetch=${history.requestState.webFetchEnabled} " +
            "nativeSearch=${history.requestState.nativeSearchEnabled} nativeFetch=${history.requestState.nativeFetchEnabled} " +
            "automatic=${history.requestState.automaticSearchEnabled} image=${history.imageOffered}")
        val calls = sortedMapOf<Int, AgentToolCallWire>()
        val text = StringBuilder(); val reasoning = StringBuilder()
        val contents = sortedMapOf<Int, JsonObject>()
        val thinkingIndices = sortedSetOf<Int>()
        val textIndices = sortedSetOf<Int>()
        val output = sortedMapOf<Int, JsonObject>()
        val parts = mutableMapOf<Int, StringBuilder>()
        val signatures = mutableMapOf<Int, StringBuilder>()
        var stop: StreamEvent.Stopped? = null
        var failed = false
        var done = false
        var nativeOutcome = AgentWebOutcome.NOT_CALLED
        var hasCitations = false
        history.transcript.add(AgentTranscriptEvent(AgentTranscriptKind.MODEL_TURN, round))
        request(history, offerWeb, if (style == ApiStyle.OPENAI_RESPONSES) ({ i, item -> output[i] = item }) else null).collect { event ->
            when (event) {
                is StreamEvent.ToolCallDelta -> {
                    /*
                     * Malformed deltas degrade one call instead of aborting the turn. The old
                     * `require` guards turned a gateway quirk (extra call, oversized arguments,
                     * out-of-range index) into a failed message even though the answer was fine.
                     */
                    if (event.index in 0..255 && (event.index in calls || calls.size < MaxWireToolCalls)) {
                        val call = calls.getOrPut(event.index) { AgentToolCallWire() }
                        event.id?.takeIf { it.isNotBlank() }?.let { call.id = it }
                        event.name?.let { chunk -> call.name = mergedToolName(call.name, chunk) }
                        event.arguments?.let { chunk ->
                            if (chunk.length > MaxToolArgumentChars - call.args.length) {
                                call.truncatedArguments = true
                            } else {
                                call.args.append(chunk)
                            }
                        }
                    }
                }
                is StreamEvent.Stopped -> stop = event
                StreamEvent.Done -> done = true
                else -> {
                    when (event) {
                        is StreamEvent.Error -> failed = true
                        is StreamEvent.Reasoning -> reasoning.append(event.text)
                        is StreamEvent.Content -> text.append(event.text)
                        is StreamEvent.CitationDelta -> hasCitations = true
                        is StreamEvent.BlockStart -> when (val block = event.block) {
                            is ReplyBlock.Thinking -> {
                                thinkingIndices += event.index
                                signatures[event.index] = StringBuilder(block.signature.orEmpty())
                                parts[event.index] = StringBuilder(block.thinking)
                            }
                            is ReplyBlock.Text -> {
                                textIndices += event.index
                                parts[event.index] = StringBuilder(block.text)
                            }
                            is ReplyBlock.SearchResult -> {
                                val outcome = when {
                                    block.failed -> AgentWebOutcome.FAILED
                                    block.results.isEmpty() -> AgentWebOutcome.EMPTY
                                    else -> AgentWebOutcome.EVIDENCE
                                }
                                observe(round, "native_result tool=web_search status=$outcome")
                                if (nativeOutcome != AgentWebOutcome.EVIDENCE) nativeOutcome = outcome
                            }
                            is ReplyBlock.FetchResult -> {
                                val outcome = if (block.failed) AgentWebOutcome.FAILED else AgentWebOutcome.EVIDENCE
                                observe(round, "native_result tool=web_fetch status=$outcome")
                                if (nativeOutcome != AgentWebOutcome.EVIDENCE) nativeOutcome = outcome
                            }
                            is ReplyBlock.ToolUse -> if (block.action in setOf("search", "open_page", "read_link", "find_in_page") && nativeOutcome == AgentWebOutcome.NOT_CALLED) {
                                nativeOutcome = AgentWebOutcome.CALLED_WITHOUT_RESULT
                            }
                        }
                        is StreamEvent.TextDelta -> parts[event.index]?.append(event.text)
                        is StreamEvent.ThinkingDelta -> parts[event.index]?.append(event.text)
                        is StreamEvent.SignatureDelta -> signatures[event.index]?.append(event.signature)
                        else -> Unit
                    }
                    emit(event)
                }
            }
        }
        // Responses server tools are output items. They never enter the client executor.
        if (style == ApiStyle.OPENAI_RESPONSES && history.requestState.nativeSearchEnabled) {
            val searches = output.values.filter { it["type"] == JsonPrimitive("web_search_call") }
            if (searches.isNotEmpty()) {
                nativeOutcome = when {
                    searches.any { it["status"] == JsonPrimitive("completed") } ->
                        if (hasCitations) AgentWebOutcome.EVIDENCE else AgentWebOutcome.CALLED_WITHOUT_RESULT
                    searches.any { it["status"] == JsonPrimitive("failed") } -> AgentWebOutcome.FAILED
                    else -> AgentWebOutcome.CALLED_WITHOUT_RESULT
                }
            }
        }
        if (history.webOutcome != AgentWebOutcome.EVIDENCE && nativeOutcome != AgentWebOutcome.NOT_CALLED) {
            history.webOutcome = nativeOutcome
        }
        observe(round, "response stop=${diagnosticToken(stop?.reason)} done=$done streamError=$failed " +
            "clientCalls=${calls.size} nativeOutcome=$nativeOutcome")
        val hasKnownCall = calls.values.any { harness.knownTool(it.name) }
        /*
         * Gateways disagree on the stop reason that accompanies a tool call: `tool_calls`,
         * `tool_use`, legacy `function_call`, or even `stop`/null. A known, complete call is the
         * authoritative signal — the old whitelist silently dropped calls on those gateways.
         * Only refusal/truncation reasons make executing a call unsafe.
         */
        val blockedByStopReason = stop?.reason in setOf("refusal", "length", "max_tokens", "content_filter")
        if (failed || !hasKnownCall || blockedByStopReason) {
            val answer = if (parts.isEmpty()) text.toString() else buildString {
                append(text)
                parts.toSortedMap().forEach { (index, part) -> if (index !in signatures) appendLine(part) }
            }
            val noAnswer = answer.isBlank()
            val current = runtime()
            if (onSearchAnswerRetry != null && !failed && !retriedSearchAnswer && !history.textOnlyAnswer &&
                round + 1 < policy.maxRounds && !history.imageHandled && webRounds == 0 && nativeOutcome == AgentWebOutcome.NOT_CALLED &&
                current.webEnabled && (claimsSearchIsOff(answer) || deniesSearchCapability(answer) || (!state.webEnabled && noAnswer)) &&
                stop?.reason !in setOf("refusal", "length", "max_tokens", "content_filter")
            ) {
                retriedSearchAnswer = true
                history.phase = AgentRoundPhase.RECOVER_SEARCH
                observe(round, "transition reason=stale_search_answer")
                history.transcript.add(AgentTranscriptEvent(AgentTranscriptKind.STATE_CHANGE, round, status = "search_answer_retry"))
                onSearchAnswerRetry()
                return@repeat
            }
            if (!failed && noAnswer && !history.imageHandled && !history.textOnlyAnswer &&
                (history.webOutcome != AgentWebOutcome.NOT_CALLED || (!state.webEnabled && !current.webEnabled)) &&
                stop?.reason !in setOf("refusal", "length", "max_tokens", "content_filter")
            ) {
                history.phase = AgentRoundPhase.FINAL_ANSWER
                observe(round, "transition reason=empty_model_answer")
                history.transcript.add(AgentTranscriptEvent(AgentTranscriptKind.STATE_CHANGE, round, status = "text_answer_recovery"))
                return@repeat
            }
            if (!failed && current.webEnabled && (history.requestState.webEnabled || retriedSearchAnswer) && claimsSearchIsOff(answer)) {
                observe(round, "transition reason=stale_search_answer_unresolved")
                onSearchAnswerUnresolved?.invoke()
            }
            stop?.let { emit(it) }
            if (done || offerWeb || history.imageOffered) emit(StreamEvent.Done)
            return@flow
        }
        /*
         * Repair ids instead of failing the turn. A blank or replayed id would produce an
         * assistant/tool_result pair the provider rejects — and the user would lose the answer
         * over a gateway bug. Repaired calls are answered with `blocked` and never executed.
         */
        val issuedIds = mutableSetOf<String>()
        calls.forEach { (index, call) ->
            if (call.id.isBlank() || call.id in executedCallIds || call.id in issuedIds) {
                if (call.id.isNotBlank()) call.replayed = true
                call.id = "call-r$round-i$index"
            }
            issuedIds += call.id
        }
        executedCallIds += issuedIds
        // Read switches again after the model response: the user may have changed them while it streamed.
        val executor = AgentToolExecutor(
            harness = harness,
            webAllowed = offerWeb,
            imageAllowed = history.imageOffered && !history.imageHandled,
            session = session,
            nativeSearch = nativeSearch,
            nativeFetch = nativeFetch,
            generateImage = generateImage,
            stillEnabled = { name -> harness.toolId(name)?.let { runtime().capabilities.exposes(it) } == true },
        )
        val results = mutableMapOf<Int, AgentToolExecutionResult>()
        val notExecuted = mutableSetOf<Int>()
        var executedThisRound = 0
        for ((index, call) in calls.entries.sortedBy { it.value.name == imageToolDefinition.name }) {
            currentCoroutineContext().ensureActive()
            history.transcript.add(AgentTranscriptEvent(
                kind = AgentTranscriptKind.TOOL_CALL,
                round = round,
                toolId = harness.toolId(call.name)?.name,
                callId = call.id,
            ))
            val executionSwitch = runtime().webSwitchOn
            val outcome = when {
                call.replayed -> {
                    notExecuted += index
                    AgentToolExecutionResult(
                        harness.toolId(call.name), AgentToolStatus.BLOCKED,
                        "Replayed tool call was ignored; no action was taken.",
                    )
                }
                call.truncatedArguments -> {
                    notExecuted += index
                    AgentToolExecutionResult(
                        harness.toolId(call.name), AgentToolStatus.INVALID_ARGUMENTS,
                        "Tool arguments exceeded the limit and were truncated; no action was taken.",
                    )
                }
                executedThisRound >= maxCallsThisRound -> {
                    notExecuted += index
                    AgentToolExecutionResult(
                        harness.toolId(call.name), AgentToolStatus.BUDGET_EXCEEDED,
                        "Too many tool calls in one round for the remaining context budget; this call was not executed.",
                    )
                }
                roundResultCharsLeft <= 0 -> {
                    notExecuted += index
                    AgentToolExecutionResult(
                        harness.toolId(call.name), AgentToolStatus.BUDGET_EXCEEDED,
                        "The in-turn tool result budget is exhausted; this call was not executed.",
                    )
                }
                else -> {
                    executedThisRound++
                    if (roundResultCharsLeft != Int.MAX_VALUE) {
                        session?.resultCharBudget = minOf(
                            budget.resultCharBudget,
                            maxOf(MinToolResultCharBudget, roundResultCharsLeft),
                        )
                    }
                    val result = executor.execute(call.name, call.args.toString())
                    if (roundResultCharsLeft != Int.MAX_VALUE) {
                        roundResultCharsLeft = (roundResultCharsLeft - result.message.length).coerceAtLeast(0)
                    }
                    result
                }
            }
            results[index] = outcome
            observe(round, "tool executionSwitch=$executionSwitch tool=${outcome.toolId ?: "unknown"} index=$index status=${outcome.status}")
            if (results.getValue(index).consumedImageCall) history.imageHandled = true
            history.transcript.add(AgentTranscriptEvent(
                kind = AgentTranscriptKind.TOOL_RESULT,
                round = round,
                toolId = harness.toolId(call.name)?.name,
                callId = call.id,
                status = results.getValue(index).status.name.lowercase(),
            ))
        }
        // Only calls that actually reached an executor consume the web budget.
        val webResults = results.entries.filter { it.key !in notExecuted }.map { it.value }
            .filter { it.toolId == AgentToolId.WEB_SEARCH || it.toolId == AgentToolId.WEB_FETCH }
        if (webResults.isNotEmpty()) webRounds++
        if (webResults.isNotEmpty() && history.webOutcome != AgentWebOutcome.EVIDENCE) {
            history.webOutcome = if (webResults.any { it.isUsableEvidence() }) AgentWebOutcome.EVIDENCE
                else webResults.last().status.webOutcome()
        }
        if (history.phase == AgentRoundPhase.RECOVER_SEARCH) history.phase = AgentRoundPhase.ACT
        val allToolsFailed = results.values.isNotEmpty() && results.values.all { !it.isUsableEvidence() }
        history.transcript.add(AgentTranscriptEvent(
            kind = AgentTranscriptKind.STATE_CHANGE,
            round = round,
            status = if (allToolsFailed) "all_tools_failed" else "tool_results_available",
            detail = "${results.size} tool result(s)",
        ))
        /*
         * G5: preserve the assistant's complete Anthropic content for the next
         * tool-loop request — thinking (+ signature), text and client tool_use in
         * stream order. Server-side web blocks are intentionally not replayed here:
         * DeepSeek's web-tools protocol treats those as within-turn server work;
         * client tool loops only require thinking/tool_use pairing.
         */
        for (index in (thinkingIndices + textIndices + calls.keys).sorted()) {
            when {
                index in thinkingIndices -> {
                    val thinking = parts[index]?.toString().orEmpty()
                    if (thinking.isNotBlank()) contents[index] = buildJsonObject {
                        put("type", "thinking")
                        put("thinking", thinking)
                        put("signature", signatures[index]?.toString().orEmpty())
                    }
                }
                index in textIndices -> {
                    val blockText = parts[index]?.toString().orEmpty()
                    if (blockText.isNotBlank()) contents[index] = buildJsonObject {
                        put("type", "text")
                        put("text", blockText)
                    }
                }
                else -> calls[index]?.let { call -> contents[index] = anthropicToolUseBlock(call) }
            }
        }
        agentModelAdapter(style).appendToolTurn(history, AgentModelTurn(
            calls = calls,
            results = results,
            text = text.toString(),
            reasoning = reasoning.toString(),
            blocks = contents,
            responsesOutput = output,
        ))
    }
}


internal fun webToolArgument(arguments: String, parameter: String): String? {
    val fields = runCatching { Json.parseToJsonElement(arguments) as? JsonObject }.getOrNull() ?: return null
    if (fields.keys != setOf(parameter)) return null
    return (fields[parameter] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
}
