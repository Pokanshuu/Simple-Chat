package com.simplechat.app.ui.chat

import com.simplechat.app.data.CompactionCheckpoint
import com.simplechat.app.data.MaxCompactionChunkChars
import com.simplechat.app.data.MaxCompactionSummaryChars
import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.apiProfileJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal data class CompactionBatchRequestPlan(val outputTokens: Int, val end: Int)

internal data class CompactionBatchAcceptResult(val action: String, val checkpoint: CompactionCheckpoint?)

internal data class CompactionBatchFailureResult(
    val action: String,
    val changed: Boolean,
    val checkpoint: CompactionCheckpoint?,
)

internal data class CompactionBatchLevelResult(
    val action: String,
    val text: String?,
    val checkpoint: CompactionCheckpoint?,
)

/** Thin JNI handle over Rust `compaction_batch::Session`. */
internal class CompactionBatchSession(
    checkpoint: CompactionCheckpoint,
    contextWindow: Int,
    system: String,
    harnessBudget: Boolean,
) {
    private val handle: Long = NativeCore.compactionBatchNew(buildJsonObject {
        put("checkpoint", apiProfileJson.encodeToJsonElement(CompactionCheckpoint.serializer(), checkpoint))
        put("contextWindow", contextWindow)
        put("system", system)
        put("harnessBudget", harnessBudget)
        put("maxChunkChars", MaxCompactionChunkChars)
        put("maxSummaryChars", MaxCompactionSummaryChars)
    }.toString())

    init { check(handle != 0L) { "Native compaction batch session unavailable" } }

    val checkpoint: CompactionCheckpoint get() = decode(call("snapshot") {})

    fun beginLevel(totalChars: Long): Int {
        val result = call("beginLevel") { put("totalChars", totalChars) }
        if (result["error"] != null) throw IllegalArgumentException("Invalid compaction checkpoint offset")
        return result.getValue("bufferSize").jsonPrimitive.int
    }

    fun nextRequest(pending: String): CompactionBatchRequestPlan {
        val result = call("nextRequest") { put("pending", pending) }
        return CompactionBatchRequestPlan(
            outputTokens = result.getValue("outputTokens").jsonPrimitive.int,
            end = result.getValue("end").jsonPrimitive.int,
        )
    }

    fun pushSegment(segment: String): List<String> {
        val result = call("pushSegment") { put("segment", segment) }
        return result.getValue("chunks").jsonArray.map { it.jsonPrimitive.content }
    }

    fun finishChunks(): List<String> {
        val result = call("finishChunks") {}
        return result.getValue("chunks").jsonArray.map { it.jsonPrimitive.content }
    }

    fun accept(summary: String): CompactionBatchAcceptResult {
        val result = call("accept") { put("summary", summary) }
        return CompactionBatchAcceptResult(
            action = result.getValue("action").jsonPrimitive.content,
            checkpoint = result["checkpoint"]?.let(::decode),
        )
    }

    fun fail(kind: String, inputLimit: Long): CompactionBatchFailureResult {
        val result = call("fail") {
            put("kind", kind)
            put("inputLimit", inputLimit)
        }
        return CompactionBatchFailureResult(
            action = result.getValue("action").jsonPrimitive.content,
            changed = result.getValue("changed").jsonPrimitive.boolean,
            checkpoint = result["checkpoint"]?.let(::decode),
        )
    }

    fun finishLevel(): CompactionBatchLevelResult {
        val result = call("finishLevel") {}
        return CompactionBatchLevelResult(
            action = result.getValue("action").jsonPrimitive.content,
            text = result["text"]?.jsonPrimitive?.content,
            checkpoint = result["checkpoint"]?.let(::decode),
        )
    }

    fun close() = NativeCore.compactionBatchFree(handle)

    private fun call(op: String, body: JsonObjectBuilder.() -> Unit): JsonObject {
        val request = buildJsonObject {
            put("op", op)
            body()
        }
        val raw = NativeCore.compactionBatchCall(handle, request.toString())
            ?: error("Native compaction batch returned null")
        return apiProfileJson.parseToJsonElement(raw).jsonObject
    }

    private fun decode(value: JsonElement): CompactionCheckpoint =
        apiProfileJson.decodeFromString(value.toString())
}
