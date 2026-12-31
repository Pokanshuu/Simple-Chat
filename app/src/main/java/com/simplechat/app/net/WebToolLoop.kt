package com.simplechat.app.net

import com.simplechat.app.data.apiProfileJson
import com.simplechat.core.anthropicRequestPlan
import com.simplechat.app.net.anthropic.AnthropicMessageParam
import com.simplechat.app.net.anthropic.AnthropicRequest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.*

/**
 * G14 marker appended to tool results shortened by [WebToolHistory.compactOldToolResults].
 * The model is told the evidence was compacted and can re-run the tool if needed.
 */
internal const val CompactedToolResultMarker =
    "\n…[older tool result compacted to fit the context; re-run the tool if this evidence is still needed]"

private data class CompactToolBlockRef(val messageIndex: Int, val blockIndex: Int, val text: String)

internal class WebToolHistory {
    val chat = mutableListOf<OutMessageDto>()
    val messages = mutableListOf<AnthropicMessageParam>()
    val responses = mutableListOf<JsonElement>()
    var imageOffered = false
        internal set
    var imageHandled = false
        internal set
    val webUsed: Boolean get() = webOutcome == AgentWebOutcome.EVIDENCE
    var requestState = AgentRuntimeState()
        internal set
    var round = 0
        internal set
    var phase = AgentRoundPhase.ACT
        internal set
    val textOnlyAnswer: Boolean get() = phase == AgentRoundPhase.FINAL_ANSWER
    var webOutcome = AgentWebOutcome.NOT_CALLED
        internal set
    var runtimeInstruction: String = ""
        internal set
    val transcript = AgentTranscript()

    /**
     * G14: deterministically compact older tool results in this turn's temporary
     * request history. The newest [keepLatest] results stay untouched; older ones
     * are cut to [excerptChars] + [CompactedToolResultMarker]. Only result text is
     * changed — tool_use/function_call ids, roles, ordering and pairing stay
     * intact, so all three protocols remain valid. Returns the number compacted.
     */
    fun compactOldToolResults(
        keepLatest: Int,
        excerptChars: Int,
        marker: String = CompactedToolResultMarker,
    ): Int {
        val keep = keepLatest.coerceAtLeast(0)
        val limit = excerptChars.coerceAtLeast(0)
        fun trim(text: String): String =
            if (text.length <= limit + marker.length) text else text.take(limit) + marker

        var count = 0
        // OpenAI Chat Completions: role=tool messages.
        val chatToolIndices = chat.indices.filter { chat[it].role == "tool" }
        for (index in chatToolIndices.dropLast(keep)) {
            val message = chat[index]
            val text = (message.content as? JsonPrimitive)?.contentOrNull ?: continue
            val next = trim(text)
            if (next != text) {
                chat[index] = message.copy(content = JsonPrimitive(next))
                count++
            }
        }
        // OpenAI Responses: function_call_output entries.
        val responseIndices = responses.indices.filter { index ->
            (responses[index] as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull == "function_call_output"
        }
        for (index in responseIndices.dropLast(keep)) {
            val obj = responses[index] as? JsonObject ?: continue
            val text = (obj["output"] as? JsonPrimitive)?.contentOrNull ?: continue
            val next = trim(text)
            if (next != text) {
                responses[index] = JsonObject(obj + ("output" to JsonPrimitive(next)))
                count++
            }
        }
        // Anthropic: tool_result blocks across user messages.
        val refs = mutableListOf<CompactToolBlockRef>()
        messages.forEachIndexed { messageIndex, message ->
            val blocks = message.content as? JsonArray ?: return@forEachIndexed
            blocks.forEachIndexed { blockIndex, element ->
                val obj = element as? JsonObject ?: return@forEachIndexed
                if (obj["type"]?.jsonPrimitive?.contentOrNull == "tool_result") {
                    val text = (obj["content"] as? JsonPrimitive)?.contentOrNull ?: return@forEachIndexed
                    refs += CompactToolBlockRef(messageIndex, blockIndex, text)
                }
            }
        }
        for ((messageIndex, list) in refs.dropLast(keep).groupBy { it.messageIndex }) {
            val message = messages[messageIndex]
            val blocks = (message.content as? JsonArray)?.toMutableList() ?: continue
            var changed = false
            for (ref in list) {
                val next = trim(ref.text)
                if (next == ref.text) continue
                val obj = blocks[ref.blockIndex] as? JsonObject ?: continue
                blocks[ref.blockIndex] = JsonObject(obj + ("content" to JsonPrimitive(next)))
                changed = true
                count++
            }
            if (changed) messages[messageIndex] = message.copy(content = JsonArray(blocks))
        }
        return count
    }

    /**
     * Project the request for one round.
     *
     * The per-round material (web phase instructions, runtime state, image note) used to be
     * appended to `system`. That changed the prompt prefix on every agent round and on every
     * switch toggle, so each such round re-prefilled the entire conversation instead of reusing
     * the cached prefix. It now rides on the trailing user turn, where only the last exchange is
     * new; the system string stays byte-identical for the whole turn.
     */
    fun anthropic(request: AnthropicRequest, offer: Boolean, fetch: Boolean = true, search: Boolean = true): AnthropicRequest {
        val input = buildJsonObject {
            put("op", "followUp")
            put("request", apiProfileJson.encodeToJsonElement(AnthropicRequest.serializer(), request))
            put("messages", JsonArray(messages.map {
                apiProfileJson.encodeToJsonElement(AnthropicMessageParam.serializer(), it)
            }))
            put("offer", offer)
            put("fetch", fetch)
            put("search", search)
            put("textOnlyAnswer", textOnlyAnswer)
            put("webUsed", webUsed)
            put("imageOffered", imageOffered)
            put("imageHandled", imageHandled)
            put("runtimeInstruction", runtimeInstruction)
            put("nativeSearchEnabled", requestState.nativeSearchEnabled)
            put("nativeFetchEnabled", requestState.nativeFetchEnabled)
        }
        val raw = anthropicRequestPlan(input.toString())
            ?: error("Native anthropic request returned null")
        return apiProfileJson.decodeFromString(raw)
    }
}


internal enum class AgentRoundPhase { ACT, RECOVER_SEARCH, FINAL_ANSWER }


internal enum class AgentWebOutcome { NOT_CALLED, CALLED_WITHOUT_RESULT, EMPTY, FAILED, BLOCKED, DISABLED, BUDGET_EXCEEDED, EVIDENCE }


internal fun AgentToolStatus.webOutcome() = when (this) {
    AgentToolStatus.SUCCESS -> AgentWebOutcome.EVIDENCE
    AgentToolStatus.EMPTY -> AgentWebOutcome.EMPTY
    AgentToolStatus.FAILED -> AgentWebOutcome.FAILED
    AgentToolStatus.BLOCKED, AgentToolStatus.INVALID_ARGUMENTS -> AgentWebOutcome.BLOCKED
    AgentToolStatus.DISABLED -> AgentWebOutcome.DISABLED
    AgentToolStatus.BUDGET_EXCEEDED -> AgentWebOutcome.BUDGET_EXCEEDED
}


/** Hard protocol limits. Exceeding them degrades the affected call; it never aborts the turn. */
internal const val MaxWireToolCalls = 16

internal const val MaxToolArgumentChars = 8_192


internal data class AgentToolCallWire(
    var id: String = "",
    var name: String = "",
    val args: StringBuilder = StringBuilder(),
    /** Arguments hit [MaxToolArgumentChars]; the call is answered with `invalid_arguments`. */
    var truncatedArguments: Boolean = false,
    /** The gateway reused an id that was already executed; the call is answered with `blocked`. */
    var replayed: Boolean = false,
)


/**
 * Some gateways stream the function name in fragments, others repeat the whole name on every
 * delta. Appending blindly turns `web_search` into `web_searchweb_search`, so the call is then
 * treated as an unknown tool and silently dropped.
 */

internal fun mergedToolName(current: String, chunk: String): String {
    if (chunk.isBlank()) return current
    if (current.isEmpty()) return chunk
    if (chunk == current || (chunk.length > 1 && current.endsWith(chunk))) return current
    if (chunk.startsWith(current)) return chunk
    return current + chunk
}


internal data class AgentModelTurn(
    val calls: Map<Int, AgentToolCallWire>,
    val results: Map<Int, AgentToolExecutionResult>,
    val text: String,
    val reasoning: String,
    val blocks: MutableMap<Int, JsonObject>,
    val responsesOutput: Map<Int, JsonObject>,
)


/** Protocol-specific history projection. The loop itself never builds provider messages. */
internal interface AgentModelAdapter {
    fun appendToolTurn(history: WebToolHistory, turn: AgentModelTurn)
}


internal object AnthropicAgentAdapter : AgentModelAdapter {
    override fun appendToolTurn(history: WebToolHistory, turn: AgentModelTurn) {
        /*
         * Anthropic requires the assistant's complete content array when continuing
         * tool calls in thinking mode: thinking blocks (with their signature), text
         * blocks and client tool_use blocks, in the original stream order. The agent
         * loop now fills `blocks` from the same stream; only fall back to rebuilding
         * tool_use-only content for callers that construct an AgentModelTurn by hand.
         */
        val blocks = if (turn.blocks.isNotEmpty()) {
            turn.blocks.toSortedMap().values.toList()
        } else {
            turn.calls.toSortedMap().values.map { call ->
                anthropicToolUseBlock(call)
            }
        }
        history.messages += AnthropicMessageParam("assistant", JsonArray(blocks))
        history.messages += AnthropicMessageParam("user", JsonArray(turn.calls.map { (i, call) -> buildJsonObject {
            put("type", "tool_result"); put("tool_use_id", call.id); put("content", turn.results.getValue(i).message)
            if (turn.results.getValue(i).status !in setOf(AgentToolStatus.SUCCESS, AgentToolStatus.EMPTY)) put("is_error", true)
        } }))
    }
}

/** Anthropic client `tool_use` block rebuilt from the streamed call arguments. */
internal fun anthropicToolUseBlock(call: AgentToolCallWire): JsonObject = buildJsonObject {
    put("type", "tool_use")
    put("id", call.id)
    put("name", call.name)
    put("input", runCatching { Json.parseToJsonElement(call.args.toString()).jsonObject }
        .getOrElse { JsonObject(emptyMap()) })
}


internal object ResponsesAgentAdapter : AgentModelAdapter {
    override fun appendToolTurn(history: WebToolHistory, turn: AgentModelTurn) {
        history.responses += turn.responsesOutput.values
        turn.calls.forEach { (i, call) -> history.responses += buildJsonObject {
            put("type", "function_call_output"); put("call_id", call.id)
            put("output", turn.results.getValue(i).message)
        } }
    }
}


internal object ChatCompletionsAgentAdapter : AgentModelAdapter {
    override fun appendToolTurn(history: WebToolHistory, turn: AgentModelTurn) {
        history.chat += OutMessageDto("assistant", JsonPrimitive(turn.text), toolCalls = turn.calls.values.map { call -> buildJsonObject {
            put("id", call.id); put("type", "function")
            putJsonObject("function") { put("name", call.name); put("arguments", call.args.toString()) }
        } }, reasoningContent = turn.reasoning.ifEmpty { null })
        turn.calls.forEach { (i, call) -> history.chat += OutMessageDto(
            "tool", JsonPrimitive(turn.results.getValue(i).message), toolCallId = call.id,
        ) }
    }
}


internal fun agentModelAdapter(style: ApiStyle): AgentModelAdapter = when (style) {
    ApiStyle.ANTHROPIC -> AnthropicAgentAdapter
    ApiStyle.OPENAI_RESPONSES -> ResponsesAgentAdapter
    ApiStyle.OPENAI -> ChatCompletionsAgentAdapter
}
