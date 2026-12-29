package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.apiProfileJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal data class CrossChatMemoryPlan(
    val earlyResult: CrossChatMemory.Result? = null,
    val queryTokens: Int = 0,
)

/** Thin JNI handle over Rust `cross_chat_memory::Session`. */
internal class CrossChatMemorySession(query: String, limit: Int) {
    private val handle: Long = NativeCore.crossChatMemoryNew(buildJsonObject {
        put("query", query)
        put("limit", limit)
    }.toString())

    init { check(handle != 0L) { "Native cross-chat memory unavailable" } }

    fun plan(): CrossChatMemoryPlan {
        val result = call("plan") {}
        if (result["early"]?.jsonPrimitive?.boolean == true) {
            return CrossChatMemoryPlan(earlyResult = decodeResult(result.getValue("result").jsonObject))
        }
        return CrossChatMemoryPlan(queryTokens = result.getValue("queryTokens").jsonPrimitive.int)
    }

    fun add(ref: CrossChatMemory.SessionRef, messages: List<CrossChatMemory.Message>, timeLabel: String) {
        call("add") {
            put("id", ref.id)
            put("title", ref.title)
            put("updatedAt", ref.updatedAt)
            put("timeLabel", timeLabel)
            put("messages", JsonArray(messages.map { message ->
                buildJsonObject {
                    put("role", message.role)
                    put("content", message.content)
                }
            }))
        }
    }

    fun finish(candidateCount: Int, budgetHit: Boolean, nowMillis: Long): CrossChatMemory.Result =
        decodeResult(call("finish") {
            put("candidateCount", candidateCount)
            put("budgetHit", budgetHit)
            put("nowMillis", nowMillis)
        })

    fun close() = NativeCore.crossChatMemoryFree(handle)

    private fun call(op: String, body: JsonObjectBuilder.() -> Unit): JsonObject {
        val request = buildJsonObject {
            put("op", op)
            body()
        }
        val raw = NativeCore.crossChatMemoryCall(handle, request.toString())
            ?: error("Native cross-chat memory returned null")
        return apiProfileJson.parseToJsonElement(raw).jsonObject
    }
}

private fun decodeResult(json: JsonObject): CrossChatMemory.Result = CrossChatMemory.Result(
    text = json.getValue("text").jsonPrimitive.content,
    queryTokens = json.getValue("queryTokens").jsonPrimitive.int,
    candidates = json.getValue("candidates").jsonPrimitive.int,
    picked = json.getValue("picked").jsonPrimitive.int,
    fallback = json.getValue("fallback").jsonPrimitive.boolean,
    reason = json.getValue("reason").jsonPrimitive.content,
)

internal fun tokenizeCrossChatMemory(text: String, filter: Set<String>? = null): MutableSet<String> {
    val request = buildJsonObject {
        put("op", "tokenize")
        put("text", text)
        filter?.let { tokens -> put("filter", JsonArray(tokens.map(::JsonPrimitive))) }
    }
    val raw = NativeCore.crossChatMemoryPlan(request.toString())
        ?: error("Native cross-chat memory tokenizer returned null")
    return apiProfileJson.parseToJsonElement(raw).jsonObject.getValue("tokens").jsonArray
        .map { it.jsonPrimitive.content }
        .toMutableSet()
}
