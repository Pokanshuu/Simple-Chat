package com.simplechat.app.data.archive

import com.simplechat.app.data.*
import com.simplechat.app.db.MessageLight
import com.simplechat.app.net.ReplyBlock
import com.simplechat.core.deepseekExportIndexPlan
import com.simplechat.core.deepseekExportManifestPlan
import com.simplechat.core.deepseekExportMessagePlan
import com.simplechat.core.deepseekExportSessionPlan
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString

/**
 * Writes only the official v3 archive structure (`manifest.json` +
 * `chat_sessions/<id>.json` + `chat_session_index.json` + image files).
 *
 * 规则在 Rust `p13_content::export_formats`：
 * - 会话级 `deepseekExportSessionPlan`：session id（MD5 name UUID v3）、`number` 树编号
 *   （同角色 / assistant 根插兼容桥节点）、`current_message_id`、会话头字段顺序、
 *   `chat_session_index.json` 条目；
 * - 消息级 `deepseekExportMessagePlan`：状态映射、`fragments`（THINK/TOOL_SEARCH/
 *   TOOL_IMAGE_SEARCH/TOOL_OPEN/TOOL_FIND/READ_LINK/RESPONSE/REQUEST/TEMPLATE_RESPONSE）、
 *   `matchesAnswer` 有序正文、FILE 条目（file id / `imageName` / 路径 / 大小 / ISO 时间）
 *   与待写图片引用；
 * - `deepseekExportManifestPlan` / `deepseekExportIndexPlan`：manifest 与索引条目。
 *
 * Kotlin 只做 ZIP/IO 编排：读 light 树、逐条读消息、写 JSON 文本、按引用回读内联图片并
 * 流式写字节（每个 ZIP 条目 / 64KB 拷贝）。无 Kotlin 规则 fallback。
 */
internal object DeepSeekArchive {
    data class Session(val header: BackupConversation, val tree: List<MessageLight>)

    private data class PendingImage(
        val path: String,
        val attachmentIndex: Int,
        val storedAttachment: Attachment?,
    )

    suspend fun writeTo(output: OutputStream, sessions: List<Session>,
        attachmentSource: (Attachment) -> InputStream,
        readMessage: suspend (String) -> BackupMessage,
        onMessage: () -> Unit = {},
        storedImageSize: (Attachment) -> Long? = { null },
    ) {
        val manifest = decodeEntry(deepseekExportManifestPlan(), "manifest")
        val indexEntries = mutableListOf<String>()
        // message id → 待写图片（首次出现顺序 = 旧 `images.groupBy { it.messageId }` 的键序）
        val images = LinkedHashMap<String, MutableList<PendingImage>>()
        ZipOutputStream(output).use { zip ->
            fun entry(path: String, text: String) {
                zip.putNextEntry(ZipEntry(path))
                val writer = zip.writer(Charsets.UTF_8).buffered()
                writer.write(text)
                writer.flush()
                zip.closeEntry()
            }
            entry(manifest.entry, manifest.content)
            for (session in sessions) {
                currentCoroutineContext().ensureActive()
                val header = session.header
                val sessionRequest = DeepSeekExportSessionRequest(
                    id = header.id,
                    title = header.title,
                    pinned = header.pinned,
                    createdAt = header.createdAt,
                    updatedAt = header.updatedAt,
                    tree = session.tree.map {
                        DeepSeekExportTreeDto(it.id, it.parentId, it.role, it.active, it.createdAt)
                    },
                )
                val plan = deepseekExportSessionPlan(
                    apiProfileJson.encodeToString(DeepSeekExportSessionRequest.serializer(), sessionRequest),
                )?.let { runCatching { apiProfileJson.decodeFromString<DeepSeekExportSessionPlanDto>(it) }.getOrNull() }
                    ?: error("Invalid message tree")
                zip.putNextEntry(ZipEntry(plan.entry))
                val writer = zip.writer(Charsets.UTF_8).buffered()
                writer.write(plan.headerPrefix)
                writer.write(plan.messagesOpen)
                plan.nodes.forEachIndexed { position, node ->
                    currentCoroutineContext().ensureActive()
                    if (position > 0) writer.write(",")
                    val original = node.original
                    if (original == null) {
                        // 兼容桥节点：空内容、翻转角色，不读库、不触发 onMessage。
                        writer.write(node.bridgeMessage ?: error("Missing bridge message"))
                    } else {
                        val message = readMessage(original)
                        val messageRequest = DeepSeekExportMessageRequest(
                            sessionId = plan.sessionId,
                            number = node.number,
                            parent = node.parent,
                            message = message.toExportDto(storedImageSize),
                        )
                        val messagePlan = deepseekExportMessagePlan(
                            apiProfileJson.encodeToString(DeepSeekExportMessageRequest.serializer(), messageRequest),
                        )?.let { runCatching { apiProfileJson.decodeFromString<DeepSeekExportMessagePlanDto>(it) }.getOrNull() }
                            ?: error("Invalid DeepSeek export message: $original")
                        writer.write(messagePlan.messageJson)
                        for (ref in messagePlan.images) {
                            // 落盘图片保留轻量 Attachment（无内联字节）；内联图片不在此缓存，
                            // 写图片阶段按 messageId 重新读一次消息（与旧实现一致）。
                            val stored = if (ref.stored) message.attachments.getOrNull(ref.attachmentIndex) else null
                            images.getOrPut(ref.messageId) { mutableListOf() }
                                .add(PendingImage(ref.path, ref.attachmentIndex, stored))
                        }
                        onMessage()
                    }
                }
                writer.write(plan.entryClose)
                writer.flush()
                zip.closeEntry()
                indexEntries += plan.indexEntry
            }
            val index = deepseekExportIndexPlan(
                apiProfileJson.encodeToString(
                    DeepSeekExportIndexRequest.serializer(),
                    DeepSeekExportIndexRequest(indexEntries),
                ),
            )?.let { runCatching { apiProfileJson.decodeFromString<DeepSeekExportEntryDto>(it) }.getOrNull() }
                ?: error("Invalid DeepSeek export index")
            entry(index.entry, index.content)
            for ((messageId, refs) in images) {
                val message = if (refs.any { it.storedAttachment == null }) readMessage(messageId) else null
                for (ref in refs) {
                    currentCoroutineContext().ensureActive()
                    val attachment = ref.storedAttachment
                        ?: checkNotNull(message).attachments[ref.attachmentIndex]
                    zip.putNextEntry(ZipEntry(ref.path))
                    if (attachment.isStored) {
                        attachmentSource(attachment).use { it.copyTo(zip, 64 * 1024) }
                    } else {
                        java.util.Base64.getDecoder()
                            .wrap(attachment.data.byteInputStream(Charsets.US_ASCII))
                            .use { it.copyTo(zip, 64 * 1024) }
                    }
                    zip.closeEntry()
                }
            }
        }
    }

    private fun BackupMessage.toExportDto(
        storedImageSize: (Attachment) -> Long?,
    ): DeepSeekExportMessageDto = DeepSeekExportMessageDto(
        id = id,
        role = role,
        content = content,
        reasoning = reasoning,
        thinkingMs = thinkingMs,
        status = status,
        errorMessage = errorMessage,
        stopReason = stopReason,
        createdAt = createdAt,
        timeline = timeline,
        attachments = attachments.map { attachment ->
            DeepSeekExportAttachmentDto(
                kind = attachment.kind.name,
                name = attachment.name,
                data = attachment.data,
                width = attachment.width,
                height = attachment.height,
                path = attachment.path,
                // 旧实现只对图片附件询问 storedImageSize（且仅落盘图片有外部大小）。
                storedSize = if (attachment.isImage && attachment.isStored) storedImageSize(attachment) else null,
            )
        },
    )

    private fun decodeEntry(raw: String, what: String): DeepSeekExportEntryDto =
        runCatching { apiProfileJson.decodeFromString<DeepSeekExportEntryDto>(raw) }.getOrNull()
            ?: error("Invalid DeepSeek export $what")
}

// ── DeepSeek 导出计划的 DTO / 薄适配（规则在 Rust `p13_content::export_formats`） ──

@Serializable
private data class DeepSeekExportTreeDto(
    val id: String,
    val parentId: String,
    val role: String,
    val active: Boolean,
    val createdAt: Long,
)

@Serializable
private data class DeepSeekExportSessionRequest(
    val id: String,
    val title: String,
    val pinned: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val tree: List<DeepSeekExportTreeDto>,
)

@Serializable
private data class DeepSeekExportNodeDto(
    val number: Int,
    val parent: Int? = null,
    val original: String? = null,
    val bridgeMessage: String? = null,
)

@Serializable
private data class DeepSeekExportSessionPlanDto(
    val sessionId: String,
    val entry: String,
    val headerPrefix: String,
    val messagesOpen: String,
    val entryClose: String,
    val indexEntry: String,
    val current: Int,
    val messageCount: Int,
    val nodes: List<DeepSeekExportNodeDto>,
)

@Serializable
private data class DeepSeekExportEntryDto(
    val entry: String,
    val content: String,
)

@Serializable
private data class DeepSeekExportAttachmentDto(
    val kind: String,
    val name: String,
    val data: String,
    val width: Int,
    val height: Int,
    val path: String? = null,
    val storedSize: Long? = null,
)

@Serializable
private data class DeepSeekExportMessageDto(
    val id: String,
    val role: String,
    val content: String,
    val reasoning: String? = null,
    val thinkingMs: Long? = null,
    val status: String = "DONE",
    val errorMessage: String? = null,
    val stopReason: String? = null,
    val createdAt: Long,
    val timeline: List<ReplyBlock> = emptyList(),
    val attachments: List<DeepSeekExportAttachmentDto> = emptyList(),
)

@Serializable
private data class DeepSeekExportMessageRequest(
    val sessionId: String,
    val number: Int,
    val parent: Int? = null,
    val message: DeepSeekExportMessageDto,
)

@Serializable
private data class DeepSeekExportImageRefDto(
    val path: String,
    val messageId: String,
    val attachmentIndex: Int,
    val stored: Boolean,
)

@Serializable
private data class DeepSeekExportMessagePlanDto(
    val messageJson: String,
    val images: List<DeepSeekExportImageRefDto> = emptyList(),
)

@Serializable
private data class DeepSeekExportIndexRequest(
    val entries: List<String>,
)
