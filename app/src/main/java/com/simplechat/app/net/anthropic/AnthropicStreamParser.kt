package com.simplechat.app.net.anthropic

import com.simplechat.app.net.Citation
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.StreamEvent
import com.simplechat.core.anthropicStreamDecodePayload
import com.simplechat.core.anthropicStreamErrorMessage
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Anthropic 兼容通道的 SSE 行解析器 **薄适配**（P0-6）。
 *
 * SSE 编排（空行/注释/`data:` 前缀/trim）留在平台；负载语义（`message_start`/
 * `message_delta`、内容块 start/delta/stop、原子服务端工具块、搜索/读链结果、
 * citations、图片工具 `tool_use` 增量、标题/停止原因、error、未知块容错、非 2xx
 * 错误文案）全部在 Rust `p13_content::anthropic_stream`，经 UniFFI
 * `anthropicStreamDecodePayload` / `anthropicStreamErrorMessage` 复用。这里只把
 * Rust 的事件 JSON 映射回 [StreamEvent] / [ReplyBlock]。
 *
 * 与 OpenAI 通道同一套原则：纯函数、无 IO，单测穷举；坏 JSON 静默跳过，
 * 但 `error` 帧必须报出来。
 */
internal class AnthropicStreamParser(
    private val json: Json,
    private val acceptImageTool: Boolean = false,
) {

    sealed interface Result {
        data class Events(val events: List<StreamEvent>) : Result

        /** `message_stop`（或网关补发的 `[DONE]`）：整条回复正常结束。 */
        data object Done : Result

        /** 空行、`event:` 行、注释、ping、未知类型、坏 JSON —— 忽略。 */
        data object Ignore : Result
    }

    fun parse(line: String): Result {
        if (line.isEmpty()) return Result.Ignore
        // SSE 注释 / 保活，例如 ": keep-alive"
        if (line.startsWith(":")) return Result.Ignore
        /*
         * `event: content_block_delta` 不消费：负载里的 `type` 与事件名恒等，
         * 只认 Rust 负载解析一处。
         */
        if (!line.startsWith(DATA_PREFIX)) return Result.Ignore

        val data = line.substring(DATA_PREFIX.length).trim()
        if (data.isEmpty()) return Result.Ignore
        val payload = anthropicStreamDecodePayload(data, acceptImageTool)
            ?: error("Native Anthropic SSE decoding failed")
        val envelope = json.parseToJsonElement(payload).jsonObject
        return when (envelope.getValue("result").jsonPrimitive.content) {
            "done" -> Result.Done
            "ignore" -> Result.Ignore
            "events" -> Result.Events(decodeAnthropicEvents(envelope.getValue("events").jsonArray))
            else -> error("Unknown native Anthropic stream result")
        }
    }

    /** 从非 2xx 响应体里提取可读错误信息（规则在 Rust `anthropicStreamErrorMessage`）。 */
    fun parseErrorMessage(raw: String?): String? =
        raw?.let { anthropicStreamErrorMessage(it) }

    private companion object {
        const val DATA_PREFIX = "data:"
    }
}

private val blockJson = Json { ignoreUnknownKeys = true }

/** 只把 Rust 事件映射回 [StreamEvent]；不做协议判断或字段优先级推断。 */
private fun decodeAnthropicEvents(events: JsonArray): List<StreamEvent> = events.map { element ->
    val event = element.jsonObject
    val value = event.getValue("value")
    when (val kind = event.getValue("kind").jsonPrimitive.content) {
        "block_start" -> {
            val data = value.jsonObject
            val index = data.getValue("index").jsonPrimitive.int()
            val block = blockJson.decodeFromString<ReplyBlock>(data.getValue("block").toString())
            StreamEvent.BlockStart(index, block)
        }
        "text_delta" -> {
            val data = value.jsonObject
            StreamEvent.TextDelta(data.getValue("index").jsonPrimitive.int(), data.getValue("text").jsonPrimitive.content)
        }
        "thinking_delta" -> {
            val data = value.jsonObject
            StreamEvent.ThinkingDelta(data.getValue("index").jsonPrimitive.int(), data.getValue("text").jsonPrimitive.content)
        }
        "signature_delta" -> {
            val data = value.jsonObject
            StreamEvent.SignatureDelta(data.getValue("index").jsonPrimitive.int(), data.getValue("signature").jsonPrimitive.content)
        }
        "citation_delta" -> {
            val data = value.jsonObject
            StreamEvent.CitationDelta(
                data.getValue("index").jsonPrimitive.int(),
                blockJson.decodeFromString<Citation>(data.getValue("citation").toString()),
            )
        }
        "block_stop" -> StreamEvent.BlockStop(value.jsonObject.getValue("index").jsonPrimitive.int())
        "tool_call_delta" -> {
            val data = value.jsonObject
            StreamEvent.ToolCallDelta(
                index = data.getValue("index").jsonPrimitive.int(),
                id = data["id"].stringOrNull(),
                name = data["name"].stringOrNull(),
                arguments = data["arguments"].stringOrNull(),
            )
        }
        "title" -> StreamEvent.Title(value.jsonPrimitive.content)
        "stopped" -> StreamEvent.Stopped(value.jsonPrimitive.content)
        "usage" -> {
            val data = value.jsonObject
            StreamEvent.Usage(
                promptTokens = data.getValue("promptTokens").jsonPrimitive.int(),
                completionTokens = data.getValue("completionTokens").jsonPrimitive.int(),
                cacheHitTokens = data["cacheHitTokens"]?.jsonPrimitive?.intOrNull,
            )
        }
        "error" -> StreamEvent.Error(value.jsonObject.getValue("message").jsonPrimitive.content)
        else -> error("Unknown native Anthropic stream event: $kind")
    }
}

private fun JsonPrimitive.int(): Int =
    intOrNull ?: error("Expected integer JSON value, got $content")

private fun JsonElement?.stringOrNull(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content
