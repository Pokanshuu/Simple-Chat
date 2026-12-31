package com.simplechat.app.data.archive

import com.simplechat.app.data.BackupFile
import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.data.import.decodeOwnBackupFilePlan
import com.simplechat.core.ownBackupArchivePlan
import com.simplechat.core.ownBackupArchiveReadPlan
import com.simplechat.core.ownBackupDocumentName
import com.simplechat.core.ownBackupFileJson
import com.simplechat.core.ownBackupFilePlan
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 「所有对话」的 **ZIP 归档**。
 *
 * ### 为什么在 JSON 之外再加一个 ZIP
 * 单文件 JSON 备份有个绕不开的天花板：**图片以 base64 内联在消息里**。
 * 几百张图之后，那个 JSON 会变成几十 MB，用文本编辑器打不开、用浏览器上传会超时。
 * ZIP 把这件事拆成"一份可读的 JSON + 若干独立文件"，代价只是一个压缩包。
 *
 * ### 包里的内容（刻意简单）
 * | 路径 | 内容 |
 * |---|---|
 * | `manifest.json` | 格式与版本、导出时间、数量统计 |
 * | `backup.json` | **与单文件 JSON 备份逐字同构**的 [BackupFile] |
 * | `markdown/NNNN-标题.md` | 每个会话的文稿（给人读，不参与导入） |
 *
 * ### 规则归属
 * manifest 内容/键顺序、条目顺序与路径（`manifest.json`、`backup.json`、
 * `markdown/<名>`）、文稿命名规则、manifest 路由（自有 / 旧 DeepSeek 扩展 /
 * 外来包）与 `backup.json` 的格式/版本门都在 Rust `p13_content::own_backup`
 * （`ownBackupArchivePlan` / `ownBackupArchiveReadPlan` / `ownBackupDocumentName` /
 * `ownBackupFilePlan` / `ownBackupFileJson`）。这里只保留 ZIP 读写与字节/字符串
 * 编解码；[MANIFEST] / [BACKUP] 等常量仅用于宿主按名取条目（与 Rust plan 的
 * entries 一致，测试锁定）。
 *
 * 导入端由 `ExternalBackup` 认 `manifest` 后直接读 `backup.json`。
 */
object ChatArchive {

    /** 归档格式标识。与单文件 JSON 备份的 `simplechat-backup` 刻意区分开。 */
    const val FORMAT = "simplechat-archive"

    /** 归档版本。目前只有 1。 */
    const val VERSION = 1

    const val MANIFEST = "manifest.json"
    const val BACKUP = "backup.json"
    internal const val LEGACY_DEEPSEEK_BACKUP = "user.json"
    const val MARKDOWN_DIR = "markdown"

    /** 一个会话的 Markdown 文稿，按 id 对应。 */
    data class Document(val fileName: String, val markdown: String)

    internal class StreamDocument(val fileName: String, val write: suspend (OutputStream) -> Unit)

    /** Rust `ownBackupArchivePlan` 的输出：manifest 原文 + 按写入顺序的 ZIP 条目名。 */
    @Serializable
    internal data class Plan(
        val manifest: String = "",
        val entries: List<String> = emptyList(),
    )

    /** Rust `ownBackupArchiveReadPlan` 的输出：`kind` + 应读取的备份条目名（null = 不是我们的包）。 */
    @Serializable
    internal data class ReadPlan(
        val kind: String = "invalid",
        val backupEntry: String? = null,
    )

    private fun plan(
        exportedAt: Long,
        conversationCount: Int,
        messageCount: Int,
        presetCount: Int,
        documentFileNames: List<String>,
    ): Plan {
        val request = buildJsonObject {
            put("exportedAt", exportedAt)
            put("conversationCount", conversationCount)
            put("messageCount", messageCount)
            put("presetCount", presetCount)
            put("documentFileNames", JsonArray(documentFileNames.map { JsonPrimitive(it) }))
        }.toString()
        val raw = ownBackupArchivePlan(request) ?: error("Native own backup archive plan returned null")
        return apiProfileJson.decodeFromString<Plan>(raw)
    }

    /** Writes directly to disk; neither the full backup nor the ZIP is held in a byte array. */
    internal suspend fun writeTo(
        output: OutputStream,
        exportedAt: Long,
        conversationCount: Int,
        messageCount: Int,
        presetCount: Int,
        documents: List<StreamDocument>,
        writeBackup: suspend (OutputStream) -> Unit,
    ) {
        val plan = plan(exportedAt, conversationCount, messageCount, presetCount, documents.map { it.fileName })
        check(plan.entries.size == documents.size + 2) { "Archive plan entries mismatch" }
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry(plan.entries[0]))
            zip.write(plan.manifest.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry(plan.entries[1]))
            writeBackup(zip)
            zip.closeEntry()
            documents.forEachIndexed { index, document ->
                zip.putNextEntry(ZipEntry(plan.entries[index + 2]))
                document.write(zip)
                zip.closeEntry()
            }
        }
    }

    /**
     * 打包（内存版；生产导出走 [writeTo]）。
     *
     * @param backup 完整的备份模型（与会话导出共用）
     * @param documents 各会话的 Markdown 文稿；文件名由 [documentName] 生成
     */
    fun write(backup: BackupFile, documents: List<Document>): ByteArray {
        val plan = plan(
            backup.exportedAt,
            backup.conversations.size,
            backup.conversations.sumOf { it.messages.size },
            backup.presets.size,
            documents.map { it.fileName },
        )
        check(plan.entries.size == documents.size + 2) { "Archive plan entries mismatch" }
        val backupText = ownBackupFileJson(apiProfileJson.encodeToString(BackupFile.serializer(), backup), true)
            ?: error("Native own backup export returned null")
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(plan.entries[0]))
            zip.write(plan.manifest.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry(plan.entries[1]))
            zip.write(backupText.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            documents.forEachIndexed { index, document ->
                zip.putNextEntry(ZipEntry(plan.entries[index + 2]))
                zip.write(document.markdown.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /**
     * 从 ZIP 里读出 `backup.json`；不是本应用的归档（或包损坏）时返回 null
     * （交给 Chatbox 分支）。
     *
     * 只认 `manifest.format` / 旧 DeepSeek 扩展标记，**不猜内容**：猜错会把一份
     * Chatbox 包当成自己的。路由在 Rust `ownBackupArchiveReadPlan`；`backup.json`
     * 的格式/版本门与字段缺省在 `ownBackupFilePlan`。
     */
    internal fun readBackupJson(readEntry: (String) -> ByteArray?): BackupFile? {
        val manifestBytes = readEntry(MANIFEST) ?: return null
        val route = runCatching {
            apiProfileJson.decodeFromString<ReadPlan>(ownBackupArchiveReadPlan(manifestBytes.decodeToString()))
        }.getOrNull() ?: return null
        val entry = route.backupEntry ?: return null
        val backupBytes = readEntry(entry) ?: return null
        val text = runCatching { backupBytes.decodeToString() }.getOrNull() ?: return null
        val filePlan = decodeOwnBackupFilePlan(ownBackupFilePlan(text)) ?: return null
        return if (filePlan.gate.ok) filePlan.file else null
    }

    /**
     * 文稿文件名：`NNNN-标题.md`。
     *
     * 规则在 Rust `ownBackupDocumentName`：过滤文件系统不认识的字符
     * （`/ \ : * ? " < > |` 与 ISO 控制字符）、去首尾空白与 `.`、截断到 60 个
     * UTF-16 单元、空/全 `_` 兜底 `conversation`、序号补零到 4 位。
     */
    fun documentName(index: Int, title: String): String = ownBackupDocumentName(index.toLong(), title)
}
