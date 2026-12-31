package com.simplechat.app.data

import kotlinx.coroutines.flow.map
import android.util.Base64
import androidx.room.withTransaction
import com.simplechat.app.R
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.db.MessageEntity
import com.simplechat.app.db.MessageTree
import com.simplechat.app.data.archive.ChatArchive
import java.io.File
import java.io.Writer
import java.io.StringWriter
import com.simplechat.app.ui.chat.UiMessage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import com.simplechat.app.data.ChatRepository.SyncConversationInfo
import com.simplechat.core.exportMarkdownFooter
import com.simplechat.core.exportMarkdownHeaderPlan
import com.simplechat.core.exportMarkdownMessagePlan
import com.simplechat.core.ownBackupFileJson

// ChatRepository 的「导出：同步分片、Markdown、DeepSeek 归档、自家备份」实现（internal 扩展函数；公开入口见 ChatRepository.kt）。

internal suspend fun ChatRepository.syncConversationInfoImpl(): List<SyncConversationInfo> = withContext(Dispatchers.IO) {
    conversations.getAllRaw().map { SyncConversationInfo(it.id, it.updatedAt, it.deletedAt != null) }
}

/**
 * 导出单个会话的同步分片。
 *
 * `exportedAt` 固定为 0：同一份内容每次导出的字节必须完全一致，否则内容哈希
 * 会把"没改过"判成"改过"，每轮同步都变成全量上传。
 */
internal suspend fun ChatRepository.exportSyncShardImpl(conversationId: String, file: File, onProgress: (Float) -> Unit = {}) {
    val row = withContext(Dispatchers.IO) { conversations.findById(conversationId) }
        ?: throw AppTextException(R.string.sync_shard_missing)
    if (row.deletedAt != null) throw AppTextException(R.string.sync_shard_trashed)
    exportBackup(file, onProgress = onProgress, onlyConversation = conversationId, exportedAt = 0L)
}

/** 导入一个同步分片：按 id 原地替换/新增（[ImportMode.SYNC_APPLY]）。 */
internal suspend fun ChatRepository.importSyncShardImpl(
    file: File,
    scratchDir: File,
    mode: ImportMode = ImportMode.SYNC_APPLY,
    onProgress: (Float) -> Unit = {},

): ImportReport {
    val (report, _) = importExternal(file, scratchDir, mode, onProgress)
    return report
}

internal suspend fun ChatRepository.exportMarkdownImpl(file: File, conversationId: String) = withContext(Dispatchers.IO) {
    db.withTransaction {
        val row = checkNotNull(conversations.findById(conversationId)) { "Conversation no longer exists" }
        val ids = visiblePathIds(conversationId)
        file.writer(Charsets.UTF_8).buffered().use { writeConversationMarkdown(row, ids, it) }
    }
}

internal suspend fun ChatRepository.exportDeepSeekArchiveImpl(file: File, onProgress: (Float) -> Unit = {}) = withContext(Dispatchers.IO) {
    db.withTransaction {
        val rows = conversations.getAllRaw()
        val headers = rows.map { it.toBackup(emptyList(), emptyList()) }
        val sessions = headers.map { com.simplechat.app.data.archive.DeepSeekArchive.Session(it, messages.getLightFor(it.id)) }
        val total = sessions.sumOf { it.tree.size }.coerceAtLeast(1)
        var written = 0
        file.outputStream().buffered().use { output ->
            com.simplechat.app.data.archive.DeepSeekArchive.writeTo(output, sessions,
                attachmentSource = { AttachmentFiles.open(context, it) },
                readMessage = { id ->
                    currentCoroutineContext().ensureActive()
                    readMessageForExport(id).toBackup()
                },
                onMessage = { onProgress(0.95f * ++written / total) },
                storedImageSize = { AttachmentFiles.storedSize(context, it) },
            )
        }
        onProgress(1f)
    }
}

/**
 * 导出为 **ZIP 归档**：`manifest.json` + `backup.json` + 每个会话的 Markdown 文稿。
 *
 * 与 [exportBackup] 是**同一份数据**的两种形态 —— 消息、附件、预设、分支一个不少，
 * 只是多了压缩外壳与可读文稿。图省事少写一套模型的收益在于：
 * 以后加字段只改一处，不会出现"JSON 备份有、ZIP 备份没有"这种分叉。
 */
internal suspend fun ChatRepository.exportArchiveImpl(file: File, onProgress: (Float) -> Unit = {}) = withContext(Dispatchers.IO) {
    // One database snapshot: concurrent sends cannot move the export's count or branch halfway through.
    db.withTransaction {
        onProgress(0f)
        val rows = conversations.getAllRaw()
        val exportedAt = System.currentTimeMillis()
        val presetRows = presets.getAll().map { it.toBackup() }
        val compactions = compactionDao.getAll().groupBy { it.conversationId }
        val headers = rows.map { row -> row.toBackup(emptyList(), getEnabledPresetIds(row.id), compactions[row.id].orEmpty()) }
        val exportIds = rows.associate { it.id to exportableIds(it.id) }
        val totalMessages = exportIds.values.sumOf { it.size }
        var written = 0
        var documentsWritten = 0
        val favoriteData = favoriteBackupData()
        val documents = rows.mapIndexed { index, row ->
            ChatArchive.StreamDocument(ChatArchive.documentName(index + 1, row.title)) { output ->
                val ids = visiblePathIds(row.id)
                writeConversationMarkdown(row, ids, output.writer(Charsets.UTF_8).buffered())
                documentsWritten++
                onProgress(0.8f + 0.2f * documentsWritten / rows.size.coerceAtLeast(1))
            }
        }
        file.outputStream().buffered().use { output ->
            ChatArchive.writeTo(
                output = output,
                exportedAt = exportedAt,
                conversationCount = rows.size,
                messageCount = totalMessages,
                presetCount = presetRows.size,
                documents = documents,
            ) { backupOutput ->
                writeBackupStream(
                    backupOutput.writer(Charsets.UTF_8).buffered(), exportedAt, headers, presetRows,
                    favoriteFolders = favoriteData.first,
                    favorites = favoriteData.second,
                    attachmentSource = { AttachmentFiles.open(context, it) },
                ) { id, sink ->
                    for (messageId in exportIds.getValue(id)) {
                        currentCoroutineContext().ensureActive()
                        val message = readMessageForExport(messageId).toBackup()
                        // Materialize only this message's images; never retain all images in the archive.
                        sink(message)
                        written++
                        onProgress(0.8f * written / totalMessages.coerceAtLeast(1))
                    }
                }
            }
        }
        check(written == totalMessages) { "Export message count changed: $written/$totalMessages" }
        onProgress(1f)
    }
}

internal suspend fun ChatRepository.readMessageForExport(id: String): MessageEntity {
    val header = checkNotNull(messages.exportHeader(id)) { "Missing export message: $id" }
    if (header.trashedAt != null || header.isDeletedNode) return header.asExportStructure()
    return restoreExportMessage(header, ExportTextChunkBytes) { start ->
        checkNotNull(messages.exportTextChunk(id, start, ExportTextChunkBytes)) { "Missing export message: $id" }
    }
}

internal suspend fun ChatRepository.exportableIds(conversationId: String): List<String> =
    MessageTree.navigable(messages.getLightFor(conversationId)).map { it.id }

internal suspend fun ChatRepository.visiblePathIds(conversationId: String): List<String> {
    val tree = MessageTree.navigable(messages.getLightFor(conversationId))
    val visible = tree.filter { it.visible }.mapTo(HashSet()) { it.id }
    return MessageTree.activePathIds(tree).filter { it in visible }
}

/** 完整的备份模型（JSON 导出与 ZIP 归档共用）。 */
internal suspend fun ChatRepository.fullBackup(): BackupFile {
    val rows = conversations.getAllRaw()
    val presetByConversation = conversationPresets.getAllRaw()
        .groupBy { it.conversationId }
    val compactionsByConversation = compactionDao.getAll().groupBy { it.conversationId }
    val (favoriteFolders, favorites) = favoriteBackupData()

    return BackupFile(
        exportedAt = System.currentTimeMillis(),
        conversations = rows.map { row ->
            row.toBackup(
                messages = exportableIds(row.id).map { readMessageForExport(it) }.withInlineAttachments(),
                presetIds = presetByConversation[row.id]
                    .orEmpty()
                    .sortedBy { it.sortOrder }
                    .map { it.presetId },
                compactions = compactionsByConversation[row.id].orEmpty(),
            )
        },
        presets = presets.getAll().map { it.toBackup() },
        favoriteFolders = favoriteFolders,
        favorites = favorites,
    )
}

/** 收藏快照与夹，供完整 JSON / ZIP 导出共用。图片在这里内联成 base64。 */
internal suspend fun ChatRepository.favoriteBackupData(): Pair<List<BackupFavoriteFolder>, List<BackupFavorite>> {
    val favoriteRows = favorites.all()
    val favoriteFolderRows = favoriteFolders.all()
    val membershipsByFavorite = favoriteMemberships.all().groupBy { it.favoriteId }
    val folders = favoriteFolderRows.map {
        BackupFavoriteFolder(it.id, it.name, it.sortOrder, it.createdAt, it.updatedAt)
    }
    val items = favoriteRows.map { favorite ->
        val images = Attachments.decode(favorite.attachments).mapNotNull { attachment ->
            if (!attachment.isImage) return@mapNotNull null
            val bytes = if (attachment.isStored) {
                AttachmentFiles.read(context, attachment.path)
            } else {
                runCatching { Base64.decode(attachment.data, Base64.NO_WRAP) }.getOrNull()
            }
            if (bytes == null) null
            else attachment.copy(data = Base64.encodeToString(bytes, Base64.NO_WRAP), path = null)
        }
        BackupFavorite(
            id = favorite.id,
            messageId = favorite.messageId,
            conversationId = favorite.conversationId,
            conversationTitle = favorite.conversationTitle,
            role = favorite.role,
            content = favorite.content,
            preview = favorite.preview,
            note = favorite.note,
            attachments = images,
            attachmentNames = FavoriteContent.decodeNames(favorite.attachmentNames),
            imageCount = favorite.imageCount,
            messageCreatedAt = favorite.messageCreatedAt,
            createdAt = favorite.createdAt,
            folderIds = membershipsByFavorite[favorite.id].orEmpty().map { it.folderId },
        )
    }
    return folders to items
}

/**
 * 导出**单个会话**。
 *
 * 复用完整备份的格式 —— 这样导出的文件仍能被「导入所有数据」读回去，
 * 不必再维护第二套解析逻辑。
 */
internal suspend fun ChatRepository.exportConversationImpl(conversationId: String): String? {
    val row = conversations.findById(conversationId) ?: return null
    val file = BackupFile(
        exportedAt = System.currentTimeMillis(),
        conversations = listOf(
            row.toBackup(
                messages = exportableIds(conversationId).map { readMessageForExport(it) }.withInlineAttachments(),
                presetIds = conversationPresets.getFor(conversationId)
                    .sortedBy { it.sortOrder }
                    .map { it.presetId },
                compactions = compactionDao.getFor(conversationId),
            ),
        ),
        // 单会话导出**不带全局预设** —— 导入方的预设库里未必有这些 id，
        // 带过去只会制造一堆孤儿项
        presets = emptyList(),
    )
    // 字段顺序/缺省值与 pretty 布局在 Rust `ownBackupFileJson`（与导出文件同一份 schema）。
    return ownBackupFileJson(apiProfileJson.encodeToString(BackupFile.serializer(), file), true)
        ?: error("Native own backup export returned null")
}

/**
 * 把当前对话导出为 **Markdown 文稿**。
 *
 * 与 [exportConversation]（JSON 备份）是两回事，**服务的是两种人**：
 *
 * | | JSON 备份 | Markdown 文稿 |
 * |---|---|---|
 * | 给谁看 | 机器 | 人 |
 * | 内容 | 全部分支、全部版本、时间戳、性能数据 | 当前分支当前选中版本的正文 |
 * | 用途 | 导入回来一模一样 | 贴进任何编辑器继续写 |
 *
 * 因此这里**刻意不做**三件事：不带分支版本、不带思考内容、不带性能数据 ——
 * 对着一份稿子，那些都是噪音。
 */
internal suspend fun ChatRepository.exportConversationMarkdownImpl(conversationId: String): String? {
    val conversation = conversations.findById(conversationId) ?: return null
    val ids = visiblePathIds(conversationId)
    if (ids.isEmpty()) return null
    val writer = StringWriter()
    writeConversationMarkdown(conversation, ids, writer)
    return writer.toString()
}

internal suspend fun ChatRepository.writeConversationMarkdown(conversation: ConversationEntity, ids: List<String>, writer: Writer) {
    val exportedAt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        .format(Date(System.currentTimeMillis()))
    // 布局/行尾/空白裁剪/占位规则在 Rust `p13_content::export_formats`
    // （`exportMarkdownHeaderPlan` / `exportMarkdownMessagePlan` /
    // `exportMarkdownFooter`）；这里只读库/格式化时间/取本地化模板并逐条消息流式写出。
    // 图片只留一行占位、不内嵌 base64（要图片原件用 JSON 备份）。
    val labels = exportMarkdownLabels()
    writer.append(markdownHeader(conversation.title, conversation.model, ids.size, exportedAt, labels))
    ids.forEach { id ->
        currentCoroutineContext().ensureActive()
        writer.append(markdownMessage(readMessageForExport(id).toUi(), labels))
    }
    writer.append(markdownFooter())
    writer.flush()
}

// ── Markdown 导出计划的 DTO / 薄适配（规则在 Rust `p13_content::export_formats`） ──

/** `export_*` 本地化标签/模板（原始资源串；`%1$s` 等占位由 Rust 填）。 */
@Serializable
internal data class ExportMarkdownLabels(
    val unknownModel: String,
    val metaTemplate: String,
    val scopeNote: String,
    val roleMe: String,
    val roleAi: String,
    val imageTemplate: String,
    val attachmentTemplate: String,
)

@Serializable
private data class ExportMarkdownHeaderRequest(
    val title: String,
    val model: String,
    val messageCount: Int,
    val exportedAt: String,
    val labels: ExportMarkdownLabels,
)

@Serializable
private data class ExportMarkdownAttachmentDto(
    val kind: String,
    val name: String,
    val width: Int,
    val height: Int,
    val data: String,
)

@Serializable
private data class ExportMarkdownMessageRequest(
    val role: String,
    val content: String,
    val attachments: List<ExportMarkdownAttachmentDto>,
    val labels: ExportMarkdownLabels,
)

/** 读取当前语言的 `export_*` 资源；时间字符串仍由宿主按本地时区/格式生成后传入。 */
internal fun exportMarkdownLabels(): ExportMarkdownLabels = ExportMarkdownLabels(
    unknownModel = Res.get(R.string.export_unknown_model),
    metaTemplate = Res.get(R.string.export_meta),
    scopeNote = Res.get(R.string.export_scope_note),
    roleMe = Res.get(R.string.export_role_me),
    roleAi = Res.get(R.string.export_role_ai),
    imageTemplate = Res.get(R.string.export_image_attachment),
    attachmentTemplate = Res.get(R.string.export_attachment),
)

/** 文稿头：`# 标题` + meta 行 + scope 行（Rust `exportMarkdownHeaderPlan`）。 */
internal fun markdownHeader(
    title: String,
    model: String,
    messageCount: Int,
    exportedAt: String,
    labels: ExportMarkdownLabels,
): String {
    val request = ExportMarkdownHeaderRequest(title, model, messageCount, exportedAt, labels)
    return exportMarkdownHeaderPlan(apiProfileJson.encodeToString(ExportMarkdownHeaderRequest.serializer(), request))
        ?: error("exportMarkdownHeaderPlan returned null")
}

/** 单条消息块（含角色行、正文裁剪、附件占位/代码块；Rust `exportMarkdownMessagePlan`）。 */
internal fun markdownMessage(message: UiMessage, labels: ExportMarkdownLabels): String {
    val request = ExportMarkdownMessageRequest(
        role = message.role.name,
        content = message.content,
        attachments = message.attachments.map { attachment ->
            ExportMarkdownAttachmentDto(
                kind = attachment.kind.name,
                name = attachment.name,
                width = attachment.width,
                height = attachment.height,
                data = attachment.data,
            )
        },
        labels = labels,
    )
    return exportMarkdownMessagePlan(apiProfileJson.encodeToString(ExportMarkdownMessageRequest.serializer(), request))
        ?: error("exportMarkdownMessagePlan returned null")
}

/** 文稿结尾 `\n---\n`（Rust `exportMarkdownFooter`）。 */
internal fun markdownFooter(): String = exportMarkdownFooter()
