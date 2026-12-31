package com.simplechat.app.data.import

import com.simplechat.app.data.Attachment
import com.simplechat.app.data.BackupConversation
import com.simplechat.app.data.BackupFavorite
import com.simplechat.app.data.BackupFavoriteFolder
import com.simplechat.app.data.BackupFile
import com.simplechat.app.data.BackupMessage
import com.simplechat.app.data.BackupPreset
import com.simplechat.app.data.ImportFailure
import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.data.backupJson
import com.simplechat.core.ownBackupAttachmentPlan
import com.simplechat.core.ownBackupHeaderPlan
import com.simplechat.core.ownBackupMessagePlan
import com.simplechat.core.ownBackupSessionHeaderPlan
import java.io.File
import java.io.Reader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 自有备份（`simplechat-backup` v2 JSON / `simplechat-archive` v1 ZIP）的**流式 IO 包装**。
 *
 * 格式/版本门、顶层字段缺省、会话/消息/附件映射、图片内联/落盘决策全部在 Rust
 * `p13_content::own_backup`（`ownBackupHeaderPlan` / `ownBackupSessionHeaderPlan` /
 * `ownBackupAttachmentPlan` / `ownBackupMessagePlan`）。这里只保留：JsonStream
 * 流式扫描、临时文件、图片字节落盘、进度/失败回调、`Backup*` 模型装配；没有规则
 * fallback。旧 `open` 的错误文案由 Rust gate 给出。
 */
internal class OwnBackupStream private constructor(
    private val openReader: () -> Reader,
    private val scratch: File,
    override val expected: Int,
    override val presets: List<BackupPreset>,
    override val favoriteFolders: List<BackupFavoriteFolder>,
    override val favorites: List<BackupFavorite>,
    private val onFailure: (ImportFailure) -> Unit,
    private val naming: ExternalBackup.ImportNaming,
    private val onProgress: (Float) -> Unit,
) : ImportSessionSource {
    override val indexVerified = true

    override suspend fun forEachSession(block: suspend (ImportSession) -> Unit) {
        openReader().buffered().use { reader ->
            val stream = JsonStream(reader)
            stream.beginObject()
            var position = 0
            while (stream.hasNextField()) {
                if (stream.fieldName() != "conversations") { stream.skipValue(); continue }
                stream.beginArray()
                while (stream.hasNextArrayElement()) {
                    currentCoroutineContext().ensureActive()
                    position++
                    val file = File.createTempFile("conversation-import-", ".json", scratch)
                    try {
                        file.writer(Charsets.UTF_8).buffered().use { stream.copyValueTo(it) }
                        val session = try { openSession(file) }
                        catch (error: CancellationException) { throw error }
                        catch (error: Exception) {
                            onFailure(ImportFailure(null, "conversation-$position", ImportFailure.Reason.UNREADABLE,
                                "${error.javaClass.simpleName}: ${error.message}"))
                            null
                        }
                        if (session != null) block(session)
                        onProgress((position.toFloat() / expected.coerceAtLeast(1)).coerceAtMost(0.99f))
                    } finally { file.delete() }
                }
            }
        }
    }

    private fun openSession(file: File): ImportSession {
        val createdImages = linkedSetOf<String>()
        var count = 0
        // 第一遍只取会话头（messages 由第二遍逐条流式读）：原始 JSON 交给 Rust 规范化。
        val headerFields = StringBuilder("{")
        var firstField = true
        file.reader(Charsets.UTF_8).buffered().use { reader ->
            val stream = JsonStream(reader)
            stream.beginObject()
            while (stream.hasNextField()) {
                val name = stream.fieldName()
                if (name == "messages") {
                    stream.beginArray()
                    while (stream.hasNextArrayElement()) { stream.skipValue(); count++ }
                } else {
                    if (!firstField) headerFields.append(',')
                    firstField = false
                    headerFields.append(JsonPrimitive(name).toString()).append(':')
                    stream.copyValueTo(headerFields)
                }
            }
        }
        headerFields.append('}')
        val header = ownBackupSessionHeaderPlan(headerFields.toString())
            ?.let { runCatching { apiProfileJson.decodeFromString<BackupConversation>(it) }.getOrNull() }
            ?: error("Invalid own backup session")
        return ImportSession(header, expectedMessages = count, discard = {
            createdImages.forEach { naming.discardImage?.invoke(it) }
        }) { sink ->
            file.reader(Charsets.UTF_8).buffered().use { reader ->
                val stream = JsonStream(reader)
                stream.beginObject()
                while (stream.hasNextField()) {
                    if (stream.fieldName() != "messages") { stream.skipValue(); continue }
                    stream.beginArray()
                    while (stream.hasNextArrayElement()) {
                        currentCoroutineContext().ensureActive()
                        val message = readMessage(stream, createdImages)
                        sink(message)
                    }
                }
            }
        }
    }

    /**
     * 读一条消息：非 attachments 字段按原始 JSON 片段交给 Rust；附件逐个过
     * `ownBackupAttachmentPlan`（需要落盘的立即注册 path，解码/后续失败时由
     * [ImportSession.discard] 清理），最后整条消息由 `ownBackupMessagePlan` 规范化。
     */
    private fun readMessage(stream: JsonStream, createdImages: MutableSet<String>): BackupMessage {
        val fields = StringBuilder("{")
        var firstField = true
        val attachments = mutableListOf<String>()
        stream.beginObject()
        while (stream.hasNextField()) {
            val name = stream.fieldName()
            if (name != "attachments") {
                if (!firstField) fields.append(',')
                firstField = false
                fields.append(JsonPrimitive(name).toString()).append(':')
                stream.copyValueTo(fields)
                continue
            }
            stream.beginArray()
            while (stream.hasNextArrayElement()) {
                attachments += readAttachment(stream, createdImages)
            }
        }
        if (!firstField) fields.append(',')
        fields.append("\"attachments\":[").append(attachments.joinToString(",")).append("]}")
        val raw = ownBackupMessagePlan(fields.toString()) ?: error("Invalid own backup message")
        return apiProfileJson.decodeFromString<BackupMessage>(raw)
    }

    /** 附件：`data` 流进临时文件；内联/落盘由 Rust 决定，落盘路径立即登记用于回滚。 */
    private fun readAttachment(stream: JsonStream, createdImages: MutableSet<String>): String {
        val metadata = linkedMapOf<String, JsonElement>()
        var dataFile: File? = null
        try {
            stream.beginObject()
            while (stream.hasNextField()) {
                val key = stream.fieldName()
                if (key == "data") {
                    dataFile = File.createTempFile("attachment-import-", ".data", scratch)
                    dataFile.writer(Charsets.UTF_8).buffered().use { stream.copyStringTo(it) }
                    metadata[key] = JsonPrimitive("")
                } else metadata[key] = readField(stream)
            }
            val request = buildJsonObject {
                put("attachment", JsonObject(metadata))
                put("dataPresent", dataFile != null)
                put("dataNonEmpty", (dataFile?.length() ?: 0L) > 0L)
                put("canStoreImages", naming.storeImageStream != null)
            }
            val plan = ownBackupAttachmentPlan(request.toString())
                ?.let { runCatching { apiProfileJson.decodeFromString<OwnBackupAttachmentPlan>(it) }.getOrNull() }
                ?: error("Invalid own backup attachment")
            val data = dataFile
            if (plan.action == "store") {
                val store = naming.storeImageStream ?: error("Attachment store is unavailable")
                check(data != null) { "Attachment data is missing" }
                val path = java.util.Base64.getMimeDecoder().wrap(data.inputStream().buffered()).use {
                    store.invoke(it, plan.attachment.mime)
                }
                // Register immediately: decoding a later field/message may fail.
                // Paths already present in a backup were not created by this import.
                createdImages += path
                return backupJson.encodeToJsonElement(Attachment.serializer(), plan.attachment.copy(data = "", path = path)).toString()
            }
            val inline = plan.attachment.copy(data = data?.readText(Charsets.UTF_8) ?: "")
            return backupJson.encodeToJsonElement(Attachment.serializer(), inline).toString()
        } finally { dataFile?.delete() }
    }

    /** Avoid retaining both escaped JSON and a decoded copy of a multi-megabyte body. */
    private fun readField(stream: JsonStream): JsonElement =
        if (stream.valueKind() == '"') JsonPrimitive(stream.textValue())
        else backupJson.parseToJsonElement(stream.captureValue())

    companion object {
        /**
         * 非 ZIP 文件的 format 探测：流式扫顶层，只把 `format` 的值交给 Rust gate
         *（其余字段 skip；仍会走完整个顶层以确认 JSON 结构完整，这样截断/坏 JSON
         * 不会被误判成自有备份）。判定交给 Rust（`format` 必须是 `simplechat-backup`）；
         * 版本门在 [open] 里做。非 JSON / 坏 JSON / 读失败一律返回 false（调用方据此
         * 走外部备份分支），不向上抛异常。
         */
        fun isOwnFormat(openReader: () -> Reader): Boolean {
            val probe = StringBuilder("{\"format\":")
            var found = false
            try {
                openReader().buffered().use { reader ->
                    val stream = JsonStream(reader)
                    stream.beginObject()
                    while (stream.hasNextField()) {
                        val name = stream.fieldName()
                        if (!found && name == "format") {
                            stream.copyValueTo(probe)
                            found = true
                        } else {
                            stream.skipValue()
                        }
                    }
                }
            } catch (_: Exception) {
                // 探测只是路由：不是合法 JSON（或读不出来）就不当自有备份。
                return false
            }
            if (!found) return false
            probe.append('}')
            return decodeOwnBackupHeaderPlan(ownBackupHeaderPlan(probe.toString()))?.gate?.ok == true
        }

        fun open(openReader: () -> Reader, scratch: File, naming: ExternalBackup.ImportNaming = ExternalBackup.ImportNaming(), onProgress: (Float) -> Unit = {}, onFailure: (ImportFailure) -> Unit): OwnBackupStream {
            // 流式扫顶层：conversations 只计数；其余字段原样拼成 header 交给 Rust
            // （presets/favoriteFolders/favorites 的缺省与校验在 Rust）。
            var count = 0
            val header = StringBuilder("{")
            var firstField = true
            openReader().buffered().use { reader ->
                val stream = JsonStream(reader)
                stream.beginObject()
                while (stream.hasNextField()) {
                    val name = stream.fieldName()
                    when (name) {
                        "conversations" -> {
                            stream.beginArray()
                            while (stream.hasNextArrayElement()) { stream.skipValue(); count++ }
                        }
                        "format", "version", "exportedAt", "presets", "favoriteFolders", "favorites" -> {
                            if (!firstField) header.append(',')
                            firstField = false
                            header.append(JsonPrimitive(name).toString()).append(':')
                            stream.copyValueTo(header)
                        }
                        // 旧 open 对其它顶层字段直接 skip；不把未知大字段带进 plan。
                        else -> stream.skipValue()
                    }
                }
            }
            header.append(",\"conversationCount\":").append(count).append('}')
            val plan = decodeOwnBackupHeaderPlan(ownBackupHeaderPlan(header.toString()))
                ?: error("Invalid backup header")
            plan.gate.failure()?.let { error(it) }
            return OwnBackupStream(
                openReader, scratch, plan.conversationCount, plan.presets, plan.favoriteFolders, plan.favorites,
                onFailure, naming, onProgress,
            )
        }
    }
}

/** Rust `ownBackupHeaderPlan` / `ownBackupFilePlan` 的 gate：`ok=false` 时带旧 `OwnBackupStream.open` 文案。 */
@Serializable
internal data class OwnBackupGate(
    val ok: Boolean,
    val errorKind: String? = null,
    val errorMessage: String? = null,
)

/** Rust `ownBackupHeaderPlan` 的输出：gate + 顶层字段（已补缺省）。 */
@Serializable
internal data class OwnBackupHeaderPlan(
    val gate: OwnBackupGate,
    val format: String? = null,
    val version: Long = 0L,
    val exportedAt: Long? = null,
    val conversationCount: Int = 0,
    val presets: List<BackupPreset> = emptyList(),
    val favoriteFolders: List<BackupFavoriteFolder> = emptyList(),
    val favorites: List<BackupFavorite> = emptyList(),
)

/** Rust `ownBackupFilePlan` 的输出：gate 不通过时 `file` 为 null。 */
@Serializable
internal data class OwnBackupFilePlan(
    val gate: OwnBackupGate,
    val file: BackupFile? = null,
)

/** Rust `ownBackupAttachmentPlan` 的输出：`action = store | inline`，`data` 占位为空串。 */
@Serializable
internal data class OwnBackupAttachmentPlan(
    val action: String,
    val attachment: Attachment,
)

/** Gate 失败时抛给调用方的原文（旧 `OwnBackupStream.open` 的两种 message）；通过则 null。 */
internal fun OwnBackupGate.failure(): String? =
    if (ok) null else (errorMessage ?: "Unrecognized backup format")

internal fun decodeOwnBackupHeaderPlan(raw: String?): OwnBackupHeaderPlan? =
    raw?.let { runCatching { apiProfileJson.decodeFromString<OwnBackupHeaderPlan>(it) }.getOrNull() }

internal fun decodeOwnBackupFilePlan(raw: String?): OwnBackupFilePlan? =
    raw?.let { runCatching { apiProfileJson.decodeFromString<OwnBackupFilePlan>(it) }.getOrNull() }
