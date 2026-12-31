package com.simplechat.app.data

import android.util.Base64
import androidx.room.withTransaction
import com.simplechat.app.R
import com.simplechat.app.db.FavoriteEntity
import com.simplechat.app.db.FavoriteFolderEntity
import com.simplechat.app.db.FavoriteMediaEntity
import com.simplechat.app.db.FavoriteMembershipEntity
import com.simplechat.app.data.import.DeepSeekHistory
import com.simplechat.app.data.import.DeepSeekShare
import com.simplechat.app.data.import.ExternalBackup
import com.simplechat.app.data.import.ImportSession
import com.simplechat.app.data.import.ImportSessionSource
import com.simplechat.app.data.import.OwnBackupStream
import com.simplechat.app.data.import.decodeOwnBackupFilePlan
import com.simplechat.app.data.import.failure
import com.simplechat.app.data.archive.ChatArchive
import com.simplechat.core.ownBackupArchiveReadPlan
import com.simplechat.core.ownBackupFilePlan
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.jsonObject

// ChatRepository 的「导入入口与请求前置处理：外部归档识别、附件落盘、DeepSeek 分享」实现（internal 扩展函数；公开入口见 ChatRepository.kt）。

/**
 * 从 JSON 文本导入。
 *
 * - [ImportMode.MERGE]：按 `id` 去重，已存在的一律跳过。多设备汇总时不会覆盖本地改动。
 * - [ImportMode.OVERWRITE]：先清空本机会话再导入，等价于「换机恢复」。
 *
 * 预设**两种模式都不删本地已有项**，只按 id 覆盖 —— 预设是用户长期积累的资产，
 * 不该因为恢复一份旧备份就被清掉。
 */
internal suspend fun ChatRepository.importBackupImpl(text: String, mode: ImportMode): ImportReport {
    // 与文件/ZIP 导入共用 Rust 门与字段缺省（`ownBackupFilePlan`）。
    val plan = decodeOwnBackupFilePlan(ownBackupFilePlan(text))
        ?: throw AppTextException(R.string.err_unrecognised_file)
    plan.gate.failure()?.let { error(it) }
    val file = plan.file ?: throw AppTextException(R.string.err_unrecognised_file)
    return importParsed(file, mode)
}

/**
 * 从**任意**备份文件导入：认得本应用的 JSON，也认得 Chatbox 的 ZIP / JSON。
 *
 * 识别与翻译交给 `ExternalBackup`（它只做"怎么读"），
 * 落库复用下面这段（它只管"怎么写"）—— 两条路径共用一套写入逻辑，
 * 就不会出现"从 A 导入加了新字段、从 B 导入忘了加"这种分叉。
 *
 * @param scratchDir ZIP 形态要落临时文件才能读（见 `ExternalBackup.parseZip`），传 `cacheDir`。
 */
internal suspend fun ChatRepository.importExternalImpl(
    bytes: ByteArray,
    scratchDir: File,
    mode: ImportMode,
): Pair<ImportReport, String> = importExternal(ExternalBackup.parse(bytes, scratchDir), mode)

/**
 * 从**磁盘上的文件**导入 —— 大文件（几百 MB 的 DeepSeek 导出）必须走这条。
 *
 * 整包读进 `ByteArray` 会 OOM 或长时间无响应，而 `ZipFile` 只需要文件本身。
 * 调用方负责在导入结束后删掉临时文件。
 */
internal suspend fun ChatRepository.importExternalImpl(
    file: File,
    scratchDir: File,
    mode: ImportMode,
    onProgress: (Float) -> Unit = {},
): Pair<ImportReport, String> = try {
    importExternalFile(file, scratchDir, mode, onProgress)
} catch (error: AppTextException) {
    throw error
} catch (error: java.util.zip.ZipException) {
    // 包体损坏（CRC / 结构错）。给用户一句能行动的话，而不是 `Invalid CEN header`
    throw AppTextException(R.string.err_archive_damaged)
} catch (error: java.io.EOFException) {
    // 典型是 `Unexpected end of ZLIB input stream`：文件被截断（下载中断/空间不足）
    throw AppTextException(R.string.err_archive_damaged)
}

internal suspend fun ChatRepository.importExternalFile(
    file: File,
    scratchDir: File,
    mode: ImportMode,
    onProgress: (Float) -> Unit,
): Pair<ImportReport, String> {
    val isZip = file.inputStream().use { it.read() == 0x50 && it.read() == 0x4b }
    // 非 ZIP：format 探测由 Rust gate 判定（`isOwnFormat` 只流式取顶层 format，
    // 版本门在 `importOwnStream` → `open` 里做）。
    if (!isZip && runCatching { OwnBackupStream.isOwnFormat { file.reader(Charsets.UTF_8) } }.getOrDefault(false)) {
        return importOwnStream({ file.reader(Charsets.UTF_8) }, scratchDir, mode, onProgress)
    }
    if (isZip) ZipFile(file).use { zip ->
        // 自有归档的 manifest 路由（legacy DeepSeek 扩展 → user.json；simplechat-archive →
        // backup.json；其余 → 外来包）在 Rust `ownBackupArchiveReadPlan`。这里只读
        // manifest / 备份条目，并把非自有 ZIP 交给 DeepSeek / Chatbox 分支。
        val manifest = zip.getEntry(ChatArchive.MANIFEST)
        val manifestText = if (manifest != null && manifest.size in 1..65_536) {
            runCatching { zip.getInputStream(manifest).reader(Charsets.UTF_8).use { it.readText() } }.getOrNull()
        } else null
        val route = manifestText?.let { text ->
            runCatching {
                apiProfileJson.decodeFromString<ChatArchive.ReadPlan>(ownBackupArchiveReadPlan(text))
            }.getOrNull()
        }
        val ownEntry = route?.backupEntry
        if (ownEntry != null) {
            val backup = zip.getEntry(ownEntry) ?: throw AppTextException(R.string.err_archive_damaged)
            return importOwnStream({ zip.getInputStream(backup).reader(Charsets.UTF_8) }, scratchDir, mode, onProgress)
        }
        val metadata = manifestText?.let { text ->
            runCatching { backupJson.parseToJsonElement(text).jsonObject }.getOrNull()
        }
        // Keep the same ZIP open while consuming the two-pass DeepSeek importer.
        if (metadata == null || metadata["export_format_version"] != null) {
            val failures = mutableListOf<ImportFailure>()
            var droppedImages = 0
            val opened = DeepSeekHistory.open(
                zip = zip,
                parsedManifest = metadata,
                naming = importNaming(),
                onProgress = onProgress,
                onFailure = { failure ->
                    failures += failure
                    android.util.Log.w(ImportLogTag, "跳过会话 ${failure.reference}：${failure.reason}")
                },
                onImageDropped = { droppedImages++ },
            )
            if (opened != null) {
                val report = importSessions(opened, mode, failures).copy(droppedImages = droppedImages)
                val reportSaved = saveImportReport(report)
                if (report.expected == 0) throw AppTextException(R.string.err_no_sessions)
                return report to importSummary(
                    sourceName = Res.get(R.string.backup_source_deepseek),
                    report = report,
                    warnings = buildList {
                        add(AppText.of(R.string.warn_deepseek_limited))
                        if (!reportSaved) add(AppText.of(R.string.import_report_not_saved))
                    },
                )
            }
        }
    }

    return importExternal(
        ExternalBackup.parse(file, scratchDir, naming = importNaming(), onProgress = onProgress),
        mode,
    )
}

internal suspend fun ChatRepository.importOwnStream(
    reader: () -> java.io.Reader, scratch: File, mode: ImportMode, onProgress: (Float) -> Unit,
): Pair<ImportReport, String> {
    onProgress(0f)
    val failures = mutableListOf<ImportFailure>()
    val opened = OwnBackupStream.open(reader, scratch, importNaming(), onProgress) { failures += it }
    val report = importSessions(opened, mode, failures)
    val reportSaved = saveImportReport(report)
    onProgress(1f)
    return report to importSummary(Res.get(R.string.backup_source_simplechat), report,
        if (reportSaved) emptyList() else listOf(AppText.of(R.string.import_report_not_saved)))
}

/**
 * 导入时图片**落盘**：字节进 `filesDir/attachments/`，行里只留文件名。
 *
 * 内联会让"附件 + 正文"那一行超过 `CursorWindow` 的 2MB，整条会话读不出来；
 * 落盘之后导入侧的图片配额才能全部取消（见 `AttachmentFiles`）。
 */
internal fun ChatRepository.importNaming() = ExternalBackup.ImportNaming(
    storeImage = { bytes, mime -> AttachmentFiles.save(context, bytes, mime) },
    storeImageStream = { source, mime -> AttachmentFiles.save(context, source, mime) },
    discardImage = { AttachmentFiles.delete(context, it) },
)

internal fun ChatRepository.saveImportReport(report: ImportReport): Boolean = try {
    val target = File(context.filesDir, "last-import-report.json")
    // 容器里 renameTo 可能失败（跨挂载点），走带复制兜底的原子写。
    writeFileAtomically(target) { file ->
        file.writeText(backupJson.encodeToString(ImportReport.serializer(), report), Charsets.UTF_8)
    }
    true
} catch (error: Exception) {
    android.util.Log.w(ImportLogTag, "Import summary file unavailable: ${error.javaClass.simpleName}")
    false
}

internal fun ChatRepository.lastImportReportFileImpl(): File? = File(context.filesDir, "last-import-report.json").takeIf { it.isFile }

/** 把落盘附件的字节读回内存，供构造请求 / 导出备份使用（都在 IO 上做）。 */
internal suspend fun ChatRepository.materializeImpl(attachments: List<Attachment>): List<Attachment> =
    if (attachments.none { it.isStored }) attachments
    else withContext(Dispatchers.IO) { AttachmentFiles.materialize(context, attachments) }

/**
 * 构造请求前整理附件：**字节读回内存 + 图片按真实内容校正**。
 *
 * 两件事合成一个入口，是因为它们在请求链路上本来就是同一步：
 * 读字节 → 判格式 → 必要时转码 → 回 base64。为什么要按内容判断、为什么要转码，
 * 见 [ApiImage]：历史里的图片可能是服务端不认的格式，而**每一轮都会重发**，
 * 一张坏图能让整个会话永远发不出去。
 *
 * @return 可内联的附件 + 被丢掉的图片张数（损坏或解不开）。宁可少一张图，
 *   也不能让整轮请求 400 —— 丢弃数量由调用方如实告诉用户。
 */
internal suspend fun ChatRepository.prepareRequestAttachmentsImpl(
    attachments: List<Attachment>,
): Pair<List<Attachment>, Int> {
    if (attachments.isEmpty()) return attachments to 0
    return withContext(Dispatchers.IO) {
        var dropped = 0
        val prepared = attachments.mapNotNull { attachment ->
            if (!attachment.isImage) return@mapNotNull attachment
            val image = if (attachment.isStored) {
                /*
                 * 落盘图片每轮都要重新进请求。`ApiImage.prepare` 的缓存键原本是内容的 SHA-256，
                 * 也就是**每轮把整个文件读一遍**才算得出键 —— 历史里几张图就是几百毫秒。
                 * 这里传 path+size+mtime 的廉价戳：一次 stat 命中缓存，不再读文件。
                 */
                ApiImage.prepare(
                    open = { AttachmentFiles.open(context, attachment) },
                    keyHint = AttachmentFiles.storedStamp(context, attachment),
                )
            } else {
                runCatching { Base64.decode(attachment.data, Base64.NO_WRAP) }.getOrNull()?.let { ApiImage.prepare(it) }
            }
            if (image == null) {
                dropped++
                null
            } else {
                attachment.copy(mime = image.mediaType, data = image.base64, path = null)
            }
        }
        prepared to dropped
    }
}

internal suspend fun ChatRepository.prepareLongTextForRequestImpl(text: String, attachments: List<Attachment>, settings: StoredSettings) =
    fileApiTextCache.prepare(text, attachments, settings)

internal suspend fun ChatRepository.importExternal(
    parsed: ExternalBackup.Parsed,
    mode: ImportMode,
): Pair<ImportReport, String> {
    val report = importStream(
        conversationsSeq = parsed.file.conversations.asSequence(),
        presetsToWrite = parsed.file.presets,
        mode = mode,
        expected = parsed.expected,
        failures = parsed.failures,
        droppedImages = parsed.droppedImages,
    )
    importFavorites(parsed.file.favoriteFolders, parsed.file.favorites)
    return report to importSummary(
        sourceName = Res.get(parsed.source.nameRes),
        report = report,
        warnings = parsed.warnings,
    )
}

/**
 * 从解析好的备份模型落库。
 *
 * - [ImportMode.MERGE]：按 `id` 去重，已存在的一律跳过。多设备汇总时不会覆盖本地改动。
 * - [ImportMode.REPLACE_SAME]：同名先删再导。
 *
 * 预设**各模式都不删本地已有项**，只按 id 覆盖 —— 预设是用户长期积累的资产，
 * 不该因为恢复一份旧备份就被清掉。
 */
internal suspend fun ChatRepository.importParsedImpl(file: BackupFile, mode: ImportMode): ImportReport {
    val report = importStream(file.conversations.asSequence(), file.presets, mode, expected = file.conversations.size)
    importFavorites(file.favoriteFolders, file.favorites)
    return report
}

internal suspend fun ChatRepository.importFavorites(
    folders: List<BackupFavoriteFolder>,
    favoritesToImport: List<BackupFavorite>,
) {
    if (folders.isEmpty() && favoritesToImport.isEmpty()) return
    val default = ensureDefaultFavoriteFolder()
    folders.forEach { folder ->
        favoriteFolders.insertIgnore(
            FavoriteFolderEntity(folder.id, folder.name, folder.sortOrder, folder.createdAt, folder.updatedAt),
        )
    }
    favoritesToImport.forEach { backup ->
        val images = backup.attachments.mapNotNull { attachment ->
            if (!attachment.isImage) return@mapNotNull null
            val bytes = runCatching { Base64.decode(attachment.data, Base64.NO_WRAP) }.getOrNull()
            val path = bytes?.let {
                runCatching { AttachmentFiles.save(context, it.inputStream(), attachment.mime) }.getOrNull()
            }
            if (path == null) attachment.copy(data = "") else attachment.copy(data = "", path = path)
        }
        val entity = FavoriteEntity(
            id = backup.id,
            messageId = backup.messageId,
            conversationId = backup.conversationId,
            conversationTitle = backup.conversationTitle,
            role = backup.role,
            content = backup.content,
            preview = backup.preview,
            note = backup.note,
            attachments = Attachments.encode(images),
            coverImage = FavoriteContent.coverJson(images),
            imageCount = backup.imageCount.coerceAtLeast(images.size),
            attachmentNames = FavoriteContent.encodeNames(backup.attachmentNames),
            messageCreatedAt = backup.messageCreatedAt,
            createdAt = backup.createdAt,
        )
        db.withTransaction {
            if (favorites.insertIgnore(entity) != -1L) {
                val ids = backup.folderIds.ifEmpty { listOf(default) }
                ids.forEach {
                    favoriteMemberships.insertIgnore(FavoriteMembershipEntity(entity.id, it, entity.createdAt))
                }
                images.mapNotNull { it.path }.forEach {
                    favoriteMedia.insertIgnore(FavoriteMediaEntity(it, entity.id))
                }
            }
        }
    }
}

internal suspend fun ChatRepository.previewDeepSeekShareImpl(file: File, shareId: String, fallbackTitle: String): DeepSeekShare.Preview =
    DeepSeekShare.preview(file, shareId, fallbackTitle)

internal suspend fun ChatRepository.importDeepSeekShareImpl(
    stream: DeepSeekShare.ShareStream,
    onProgress: (Float) -> Unit = {},
): String = withContext(Dispatchers.IO) {
    onProgress(0f)
    stream.onProgress = onProgress
    val report = importSessions(stream, ImportMode.MERGE, mutableListOf()).copy(droppedImages = stream.attachments)
    val reportSaved = saveImportReport(report)
    onProgress(1f)
    importSummary(
        sourceName = Res.get(R.string.deepseek_share_source),
        report = report,
        warnings = buildList {
            if (!reportSaved) add(AppText.of(R.string.import_report_not_saved))
        },
    )
}

/**
 * **流式**导入：逐批取会话、逐批写库。
 *
 * 为什么不能"先建好整个 `BackupFile` 再写"：那个模型的峰值内存 = 全部会话 +
 * 全部图片 base64 之和。实测 2106 个会话 / 24535 条消息的 DeepSeek 归档解压后
 * 是几百兆，堆里放不下 —— 报错形如
 * `Failed to allocate a 893424 byte allocation with 424432 free bytes`。
 * 改成流式 + 分批事务之后，峰值只与"单条最大的会话"有关，与归档总量无关。
 *
 * ### 写库的底线：一条坏数据不许毁掉整次导入
 *
 * 一批 50 条共用**一个事务**（快）。但只要有一条写不进去，整个事务回滚 ——
 * 前面的 49 条也跟着没了，而用户看到的只是"导入失败"。所以这里在整批失败时
 * **退化成逐条重试**：坏的那条被隔离、记进 [ImportReport.failures]，其余照常入库。
 * 正常路径没有额外开销（一次事务），只有真出问题时才多花一点时间。
 */
internal suspend fun ChatRepository.importStream(
    conversationsSeq: Sequence<BackupConversation>,
    presetsToWrite: List<BackupPreset>,
    mode: ImportMode,
    expected: Int? = null,
    failures: List<ImportFailure> = emptyList(),
    droppedImages: Int = 0,
): ImportReport {
    // All formats share transactional reconciliation and collision protection.
    // The legacy adapter can still materialize one external conversation while parsing.
    val source = object : ImportSessionSource {
        override val expected = expected
        override val indexVerified: Boolean? = null
        override val presets = presetsToWrite
        override suspend fun forEachSession(block: suspend (ImportSession) -> Unit) {
            for (conversation in conversationsSeq) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                block(ImportSession(conversation.copy(messages = emptyList()),
                    expectedMessages = conversation.messages.size) { sink ->
                    conversation.messages.forEach { sink(it) }
                })
            }
        }
    }
    return importSessions(source, mode, failures.toMutableList()).copy(droppedImages = droppedImages)
}
