package com.simplechat.app.data

import com.simplechat.core.ownBackupExportConversationClose
import com.simplechat.core.ownBackupExportConversationOpen
import com.simplechat.core.ownBackupExportMessagePlan
import com.simplechat.core.ownBackupExportOpen
import com.simplechat.core.ownBackupExportTail
import java.io.InputStream
import java.io.OutputStream
import java.io.Writer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Rust `ownBackupExportMessagePlan` 的 part：`text` 或 `stream`（附件下标）二选一。 */
@Serializable
private data class OwnBackupExportPart(
    val text: String? = null,
    val stream: Int? = null,
)

@Serializable
private data class OwnBackupExportMessagePlan(
    val parts: List<OwnBackupExportPart> = emptyList(),
)

/**
 * 与单文件备份同一格式的**流式写出**，一次只编码一条消息；不关闭 [writer]。
 *
 * 顶层框架、会话头字段顺序、消息/附件字段布局与「已落盘图片改写成 base64 内联」
 * 全部由 Rust `own_backup` 的 export plan 给出（`ownBackupExportOpen` /
 * `ownBackupExportConversationOpen` / `ownBackupExportMessagePlan` /
 * `ownBackupExportConversationClose` / `ownBackupExportTail`）。这里只剩：调用方
 * 模型 → 请求 JSON、消息遍历、附件字节流式 base64、进度/取消。**没有手写的字段
 * 顺序或 JSON 转义规则。**
 */
internal suspend fun writeBackupStream(
    writer: Writer,
    exportedAt: Long,
    headers: List<BackupConversation>,
    presets: List<BackupPreset>,
    favoriteFolders: List<BackupFavoriteFolder> = emptyList(),
    favorites: List<BackupFavorite> = emptyList(),
    attachmentSource: ((Attachment) -> InputStream)? = null,
    forEachMessage: suspend (String, suspend (BackupMessage) -> Unit) -> Unit,
) {
    writer.write(ownBackupExportOpen(exportedAt))
    headers.forEachIndexed { index, header ->
        currentCoroutineContext().ensureActive()
        if (index > 0) writer.write(",")
        writer.write(
            ownBackupExportConversationOpen(backupJson.encodeToString(BackupConversation.serializer(), header))
                ?: error("Invalid backup conversation header"),
        )
        var first = true
        forEachMessage(header.id) { message ->
            currentCoroutineContext().ensureActive()
            if (!first) writer.write(",")
            first = false
            writeBackupMessage(writer, message, attachmentSource)
        }
        writer.write(ownBackupExportConversationClose())
    }
    val tail = buildJsonObject {
        put("presets", backupJson.encodeToJsonElement(ListSerializer(BackupPreset.serializer()), presets))
        put("favoriteFolders", backupJson.encodeToJsonElement(ListSerializer(BackupFavoriteFolder.serializer()), favoriteFolders))
        put("favorites", backupJson.encodeToJsonElement(ListSerializer(BackupFavorite.serializer()), favorites))
    }.toString()
    writer.write(ownBackupExportTail(tail) ?: error("Invalid backup tail"))
    writer.flush()
}

/** JsonElement holds references to the original strings; writing never builds an escaped full copy. */
internal fun writeJsonElement(writer: Writer, element: JsonElement) {
    when (element) {
        JsonNull -> writer.write("null")
        is JsonPrimitive -> if (element.isString) writeJsonString(writer, element.content) else writer.write(element.content)
        is JsonArray -> {
            writer.write("[")
            element.forEachIndexed { index, value -> if (index > 0) writer.write(","); writeJsonElement(writer, value) }
            writer.write("]")
        }
        is JsonObject -> {
            writer.write("{")
            element.entries.forEachIndexed { index, (key, value) ->
                if (index > 0) writer.write(",")
                writeJsonString(writer, key); writer.write(":"); writeJsonElement(writer, value)
            }
            writer.write("}")
        }
    }
}

private fun writeJsonString(writer: Writer, text: String) {
    writer.write("\"")
    var start = 0
    text.forEachIndexed { index, char ->
        val escape = when (char) {
            '"' -> "\\\""; '\\' -> "\\\\"; '\n' -> "\\n"; '\r' -> "\\r"; '\t' -> "\\t"
            '\b' -> "\\b"; '\u000C' -> "\\f"
            else -> if (char < ' ') "\\u" + char.code.toString(16).padStart(4, '0') else null
        }
        if (escape != null) {
            if (index > start) writer.write(text, start, index - start)
            writer.write(escape)
            start = index + 1
        }
    }
    if (start < text.length) writer.write(text, start, text.length - start)
    writer.write("\"")
}

/**
 * 写一条消息：Rust 给出有序 text/stream 片段；`stream` 片段处由宿主把该附件的
 * 原始字节用标准 base64（无换行）流式写进 JSON 字符串（旧的 `Base64.getEncoder().wrap`
 * 写法）。附件的内联/流式判定与 `path:null` 元数据都在 Rust。
 */
private fun writeBackupMessage(writer: Writer, message: BackupMessage, source: ((Attachment) -> InputStream)?) {
    val plan = ownBackupExportMessagePlan(
        backupJson.encodeToString(BackupMessage.serializer(), message),
        source != null,
    )?.let { runCatching { apiProfileJson.decodeFromString<OwnBackupExportMessagePlan>(it) }.getOrNull() }
        ?: error("Invalid backup message")
    for (part in plan.parts) {
        val streamIndex = part.stream
        if (streamIndex == null) {
            writer.write(part.text.orEmpty())
            continue
        }
        val attachment = message.attachments.getOrNull(streamIndex)
            ?: error("Missing streamed attachment $streamIndex")
        val open = checkNotNull(source) { "Attachment source is unavailable" }
        val ascii = object : OutputStream() {
            override fun write(value: Int) { writer.write(value) }
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                writer.write(String(bytes, offset, length, Charsets.US_ASCII))
            }
            override fun close() { writer.flush() }
        }
        open(attachment).use { input ->
            java.util.Base64.getEncoder().wrap(ascii).use { input.copyTo(it, 16 * 1024) }
        }
    }
}
