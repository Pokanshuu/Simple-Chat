package com.simplechat.app.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * SSE 行解析器。
 *
 * 刻意做成**纯函数、无 IO**：SSE 是整条链路里最容易出边界问题的一环
 * （心跳、注释、分片、脏数据、`[DONE]`、流中错误对象），
 * 抽出来才能用单测穷举，而不是靠联调碰运气。见 `SseLineParserTest`。
 */
internal class SseLineParser(private val json: Json) {

    sealed interface Result {
        /** 解析出若干事件。 */
        data class Events(val events: List<StreamEvent>) : Result

        /** 收到 `[DONE]`，流正常结束。 */
        data object Done : Result

        /** 空行、心跳注释、未知字段 —— 忽略。 */
        data object Ignore : Result
    }

    fun parse(line: String): Result {
        // 空行
        if (line.isEmpty()) return Result.Ignore
        // SSE 注释/心跳，例如 ": keep-alive"
        if (line.startsWith(":")) return Result.Ignore
        // 只处理 data 字段；event: / id: / retry: 本项目不使用
        if (!line.startsWith(DATA_PREFIX)) return Result.Ignore

        val data = line.substring(DATA_PREFIX.length).trim()
        if (data.isEmpty()) return Result.Ignore
        if (data == DONE) return Result.Done

        // 唯一实现：chat-core-ffi 的 UniFFI `decodePayload`（脏数据由 Rust 静默丢弃）。
        return Result.Events(decodeNativeEvents(data))
    }

    private fun extractErrorMessage(obj: JsonObject): String? =
        (obj["error"] as? JsonObject)
            ?.get("message")
            ?.let { it as? JsonPrimitive }
            ?.contentOrNull
            ?.takeIf { it.isNotBlank() }

    /** 从非 2xx 响应体里提取可读错误信息。 */
    fun parseErrorMessage(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val obj = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
        return obj?.let { extractErrorMessage(it) } ?: raw.take(MAX_RAW_ERROR_LENGTH)
    }

    private companion object {
        const val DATA_PREFIX = "data:"
        const val DONE = "[DONE]"
        const val MAX_RAW_ERROR_LENGTH = 300
    }
}

/** Chat Completions nests the citation payload. Responses puts the same fields on the annotation. */
internal fun citationEvents(annotations: JsonElement?): List<StreamEvent.CitationDelta> =
    (annotations as? JsonArray).orEmpty().mapNotNull { value ->
        val annotation = value as? JsonObject ?: return@mapNotNull null
        if ((annotation["type"] as? JsonPrimitive)?.contentOrNull != "url_citation") return@mapNotNull null
        val fields = annotation["url_citation"] as? JsonObject ?: annotation
        val url = (fields["url"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        if (!url.startsWith("https://") && !url.startsWith("http://")) return@mapNotNull null
        StreamEvent.CitationDelta(0, Citation(url, (fields["title"] as? JsonPrimitive)?.contentOrNull))
    }
