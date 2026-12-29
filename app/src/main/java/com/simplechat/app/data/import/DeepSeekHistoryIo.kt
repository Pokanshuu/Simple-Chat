package com.simplechat.app.data.import

import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** 会话 id 前缀：避免与本地 / Chatbox 导入的 id 撞车。 */
internal const val DeepSeekIdPrefix = "deepseek-"

private val deepSeekJson = Json { ignoreUnknownKeys = true }

/**
 * 有界读取：超过 [limit] 直接放弃（返回 null），不会先把整块分配出来。
 *
 * 这是修 OOM 的关键 —— `readBytes()` 是按条目大小一次性分配的，
 * 而归档里完全可能存在几十兆的图片，堆里根本放不下。
 */
internal fun ZipFile.readBounded(entry: ZipEntry, limit: Int): ByteArray? {
    // 中央目录里有长度：能提前否掉就不读
    if (entry.size > limit) return null
    val expected = entry.size.coerceAtLeast(0L).toInt()
    val out = java.io.ByteArrayOutputStream(minOf(expected, limit))
    getInputStream(entry).use { input ->
        val buffer = ByteArray(DeepSeekBufferChunk)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > limit) return null
            out.write(buffer, 0, read)
        }
    }
    return out.toByteArray()
}

/** 读取用的块大小。64KB：够快，又不会自己变成一次大分配。 */
internal const val DeepSeekBufferChunk = 64 * 1024

internal fun deepSeekReadJson(zip: ZipFile, name: String): JsonObject? {
    val entry = zip.getEntry(name) ?: return null
    val text = runCatching { zip.readBounded(entry, 64 * 1024)?.decodeToString() }.getOrNull()
        ?: return null
    return runCatching { deepSeekJson.parseToJsonElement(text).jsonObject }.getOrNull()
}

/** `2026-11-11T02:33:23.270Z` → 毫秒。解析不了返回 null（由调用方兜底）。 */
internal fun deepSeekParseIso(text: String?): Long? = text?.let { value ->
    value.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 && it <= 253402300799.0 }
        ?.let { (it * 1_000).toLong() }
        ?: runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
}

internal fun deepSeekHeaderOf(raw: Map<String, String>): JsonObject? {
    if (raw.isEmpty()) return null
    val text = raw.entries.joinToString(separator = ",", prefix = "{", postfix = "}") {
        "\"${it.key}\":${it.value}"
    }
    return runCatching { deepSeekJson.parseToJsonElement(text).jsonObject }.getOrNull()
}

internal fun JsonObject.str(key: String): String? =
    runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()

internal fun JsonObject.long(key: String): Long? =
    runCatching { this[key]?.jsonPrimitive?.longOrNull }.getOrNull()

/** 单张图片上限：再大的塞进数据库只会拖垮列表滚动。 */
internal const val DeepSeekMaxSingleImageBytes = 64 * 1024 * 1024
