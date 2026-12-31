package com.simplechat.app.data.import

import androidx.annotation.StringRes
import com.simplechat.app.R
import com.simplechat.app.data.AppText
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.ApiImage
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.ImportFailure
import com.simplechat.app.data.BackupConversation
import com.simplechat.app.data.BackupFile
import com.simplechat.app.data.BackupMessage
import com.simplechat.app.data.BackupPreset
import com.simplechat.app.data.Res
import com.simplechat.app.data.archive.ChatArchive
import com.simplechat.core.ownBackupFilePlan
import java.io.File
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 识别一份外部备份，并把它翻译成**我们自己的** `BackupFile` 模型。
 *
 * ### 为什么翻译成自己的模型，而不是直接写库
 *
 * 落库那段逻辑（去重、事务、预设挂载、覆盖/合并）已经写好并且测过了。
 * 换一种备份来源，变的**只是"怎么读"**；再写一遍"怎么写"除了多一处要维护的
 * 分叉，什么也换不来。所以这里只做翻译，写完交给现成的导入器。
 *
 * ### 支持的来源
 *
 * | 来源 | 载体 | 说明 |
 * |---|---|---|
 * | 本应用 | JSON | 原样透传 |
 * | **Chatbox 完整备份（V3，当前默认）** | **ZIP**（`manifest.json` + 每会话 JSONL + 图片资源） | 见 `docs/CHATBOX-BACKUP.md` |
 * | Chatbox 完整备份（V2，1.23.x） | ZIP（`manifest.json` + 每个会话一个 JSON 条目 + 图片资源） | 见设计文档 §12.2 |
 * | Chatbox 备份（已解开的 JSON） | JSON | 有些版本导出的是单个 JSON |
 *
 * **不支持** Chatbox 的 Markdown 导出：那份格式是给人看的，
 * 靠"空行交替归属"猜角色，猜错了用户还看不出来 —— 不如直接说清楚。
 *
 * ### ⚠️ 这份格式是逆出来的，不是文档写好的
 *
 * 字段名对不上、类型猜错都**不会报错**，只会安静地导入出"一堆空对话"。
 * 所以下面每一条与真实文件的出入都有注释标明，并有单测钉住。
 * 已核实的真实结构（Chatbox 1.23.3 / formatVersion 2）：
 *
 * - 会话路径是 `sessions/<id>/session.json`（**带一层子目录**），不是 `sessions/<id>.json`；
 * - 消息**不写 `content`**，正文一律在 `contentParts[type=text]` 里；
 * - **系统提示词是一条 `role: "system"` 消息**，不存在 `session.systemPrompt`；
 * - 温度与模型在 `session.settings`（`{temperature, provider, modelId}`）；
 * - 附件图片在 ZIP 里（`resources` 条目），消息里只留一个 `storageKey`，
 *   要靠 manifest 的 `originalStorageKeys` 找回文件。
 */
object ExternalBackup {

    /** 认出来的来源，用于给用户一句准确的反馈。文案随界面语言取（见 [Source.nameRes]）。 */
    enum class Source(@StringRes val nameRes: Int) {
        SIMPLE_CHAT(R.string.backup_source_simplechat),
        CHATBOX(R.string.backup_source_chatbox),

        /** DeepSeek 官方导出的聊天记录（deepseek_data-*.zip）。 */
        DEEPSEEK(R.string.backup_source_deepseek),
    }

    /**
     * 导入途中给"从备份里长出来的条目"起名用的三句话。
     *
     * 为什么是**函数**而不是字符串：`parse` 是纯函数、有单测，而这几个名字要随
     * 界面语言取（走 [Res]）。做成 lambda 之后，默认实现只在**真被调用**时才碰
     * Android Resources —— 单测不走"导入图片 / 无名会话"那两条路，就一直是纯 JVM 的。
     */
    class ImportNaming(
        val imageName: (width: Int, height: Int) -> String =
            { w, h -> Res.get(R.string.import_image_name, w, h) },
        val imageFallbackName: () -> String =
            { Res.get(R.string.import_image_default_name) },
        val conversationFallbackTitle: () -> String =
            { Res.get(R.string.import_conversation_default) },
        /**
         * 图片字节存哪：给实现就**落盘**（返回文件名塞进 `Attachment.path`），
         * 返回 null 或没给就退回 base64 内联。
         *
         * 线上走落盘（见 `AttachmentFiles`）—— 内联会让"附件 + 正文"那一行超过
         * `CursorWindow` 的 2MB，整条会话再也读不出来。单测里给 null，保持纯函数。
         */
        val storeImage: ((bytes: ByteArray, mime: String) -> String?)? = null,
        /** Production ZIP imports copy image streams to disk without a full image byte array. */
        val storeImageStream: ((source: java.io.InputStream, mime: String) -> String)? = null,
        val discardImage: ((path: String) -> Unit)? = null,
    )

    data class Parsed(
        val source: Source,
        val file: BackupFile,
        /** 有损/跳过的部分，如实告诉用户，别让他以为"全都进来了"。 */
        val warnings: List<AppText> = emptyList(),
        /**
         * 归档**声明**的会话数（用于对账，见 [ImportReport]）。
         *
         * 默认与解析出来的条数相同 —— 那份文件本身就是清单；只有外部归档
         * （DeepSeek 的索引、Chatbox 的会话文件）才有"声明的比读出来的多"这回事。
         */
        val expected: Int = file.conversations.size,
        /** 解析阶段就没读下来的会话。 */
        val failures: List<ImportFailure> = emptyList(),
        /** 取不回来的图片张数。 */
        val droppedImages: Int = 0,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    private const val CHATBOX_FORMAT = "chatbox-backup"

    /** ZIP 的文件头。用它区分"压缩包"和"纯 JSON"，比看扩展名可靠。 */
    private const val ZIP_MAGIC_0 = 0x50.toByte() // 'P'
    private const val ZIP_MAGIC_1 = 0x4B.toByte() // 'K'

    /**
     * 解析入口。
     *
     * @param scratchDir ZIP 形态要落一个临时文件才能读（原因见 [parseZip]）。
     *   传 app 的 `cacheDir`；默认值只方便单测。
     * @param naming 导入途中给图片 / 无名会话起名的文案，见 [ImportNaming]。
     * @throws AppTextException 认不出来时抛出，`text` 是给用户看的那句话（随界面语言）。
     */
    fun parse(
        bytes: ByteArray,
        scratchDir: File = File(System.getProperty("java.io.tmpdir")),
        naming: ImportNaming = ImportNaming(),
    ): Parsed {
        if (bytes.size >= 2 && bytes[0] == ZIP_MAGIC_0 && bytes[1] == ZIP_MAGIC_1) {
            return parseZip(bytes, scratchDir, naming)
        }

        val text = bytes.decodeToString()
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: throw AppTextException(R.string.err_unrecognised_file)

        val format = root["format"]?.jsonPrimitive?.contentOrNull
        if (format == BackupFile.FORMAT) {
            // 字段缺省、必填校验与格式/版本门在 Rust `ownBackupFilePlan`；这里只解
            // 规范化后的备份模型（内存路径，不在此处落盘图片）。
            val plan = decodeOwnBackupFilePlan(ownBackupFilePlan(text))
                ?: throw AppTextException(R.string.err_unrecognised_file)
            plan.gate.failure()?.let { error(it) }
            val file = plan.file ?: throw AppTextException(R.string.err_unrecognised_file)
            return Parsed(Source.SIMPLE_CHAT, file)
        }
        if (format == CHATBOX_FORMAT) {
            // 官方 V3 只以 ZIP 发布；只拿 manifest.json 或解开的单文件没有会话正文。
            // 路由规则在 Rust（manifest layout/formatVersion），这里只做分支。
            val archive = ChatboxV3.planArchive(root, emptyList())
            if (archive.mode == "v3") {
                throw AppTextException(R.string.err_chatbox_v3_zip_only)
            }
            // 单文件形态：没有 ZIP 条目可用，图片只能放弃
            return buildParsed(
                sessions = root["sessions"].asObjectList().map { it.toString() },
                manifest = root,
                imageOf = { null },
                naming = naming,
                availableImageKeys = emptySet(),
            )
        }

        throw AppTextException(R.string.err_unrecognised_format, format ?: "null")
    }

    /**
     * 读本应用自己的 ZIP 归档（`manifest.json` + `backup.json`）。
     *
     * 返回 null 表示"不是我们的包"，调用方接着按 Chatbox 处理。
     * 同一份 `BackupFile` 模型贯穿两种导出形态，所以这里不需要任何映射。
     */
    private fun readOwnArchive(zip: ZipFile): BackupFile? =
        ChatArchive.readBackupJson { name ->
            // 读单个条目失败（包被截断）不该把整次导入变成一句英文异常：
            // 读不到就当"不是我们的归档"，交给后面的分支给出更准确的判断
            runCatching {
                zip.getEntry(name)?.let { entry -> zip.getInputStream(entry).readBytes() }
            }.getOrNull()
        }

    // ── ZIP 形态的 Chatbox 备份 ───────────────────────────
    /**
     * ZIP 形态必须用 [ZipFile]，**不能用 `ZipInputStream`**。
     *
     * Chatbox 是 JSZip 打的包，每个条目都带**数据描述符**（flag bit 3：
     * 长度写在数据**之后**）。`ZipInputStream` 只允许 DEFLATED 条目这么做，
     * 而这份包里：
     *
     * | 条目 | 压缩方式 | ZipInputStream |
     * |---|---|---|
     * | `manifest.json`、会话 JSON | DEFLATED | 能读 |
     * | 图片资源 | **STORED** | ✗ 抛 `only DEFLATED entries can have EXT descriptor` |
     *
     * 而且 `manifest.json` 恰好是**最后一个**条目 —— 顺序流必须一路跳过前面的
     * STORED 图片才能读到最后那个 manifest，于是必然抛异常。
     * `ZipFile` 走**中央目录**（长度记在那里，与描述符无关），所以稳定。
     *
     * 代价是它要一个 `File`，所以这里落一个临时文件。4MB 落一次盘，
     * 换掉一个"导入直接失败"的 bug，划算。
     */
    /**
     * 从**已经在磁盘上的文件**解析 —— 大文件必须走这条。
     *
     * 实测：228MB 的 DeepSeek 导出包，先前用 `readBytes()` 整包读进内存，
     * 结果要么 OOM、要么长时间无响应，最后什么都没发生（用户看到的就是"点了没反应"）。
     *
     * `ZipFile` 本来就是按中央目录随机访问的，文件在磁盘上就够了 ——
     * 既不需要整个包进内存，也不需要再落一份临时副本。
     */
    fun parse(
        file: File,
        scratchDir: File,
        naming: ImportNaming = ImportNaming(),
        onProgress: (Float) -> Unit = {},
    ): Parsed {
        // 只读两个字节判 ZIP 魔数，不碰包体
        val head = ByteArray(2)
        val read = runCatching { file.inputStream().use { input -> input.read(head) } }.getOrDefault(0)
        if (read >= 2 && head[0] == ZIP_MAGIC_0 && head[1] == ZIP_MAGIC_1) {
            ZipFile(file).use { zip -> return parseZip(zip, naming, onProgress) }
        }
        // 非 ZIP（单文件 JSON 备份）才整份读成文本，那种文件不会有多大
        return parse(file.readBytes(), scratchDir, naming)
    }

    private fun parseZip(bytes: ByteArray, scratchDir: File, naming: ImportNaming): Parsed {
        if (!scratchDir.exists()) scratchDir.mkdirs()
        if (!scratchDir.isDirectory) {
            throw AppTextException(R.string.err_scratch_dir, scratchDir.toString())
        }

        val temp = File.createTempFile("chatbox-import-", ".zip", scratchDir)
        return try {
            temp.writeBytes(bytes)
            ZipFile(temp).use { zip -> parseZip(zip, naming, {}) }
        } finally {
            temp.delete()
        }
    }

    /**
     * 真正的 ZIP 解析：只看中央目录，不复制、不整包读。
     *
     * ⚠️ **这里刻意不认 DeepSeek 官方导出**。
     *
     * 它单条会话可以几十 MB，必须走"两遍流式 + 边读边写库"（`DeepSeekHistory.open`
     * 产出 `ImportSession`），而这个函数返回的是**整包建好**的 `BackupFile` —— 在这里
     * 收下它，等于把几十 MB 的正文一次性攒进内存，又回到"长会话导入不了"。
     * 所以 DeepSeek 归档在 `ChatRepository.importExternal` 里就被单独接管了，
     * 根本不会走到这里。
     */
    private fun parseZip(zip: ZipFile, naming: ImportNaming, onProgress: (Float) -> Unit): Parsed {
                /*
                 * 先认**自己的**归档（`manifest.format = simplechat-archive`）：
                 * 里面就是一份完整的 `backup.json`，与单文件 JSON 备份同一套模型，
                 * 所以无需另写一套解析 —— 直接交给 [BackupFile]。
                 *
                 * 这一步必须排在 Chatbox 分支之前：两种包的 `manifest.json` 都叫这个名字，
                 * 靠 format 字段区分。
                 */
                val ours = readOwnArchive(zip)
                if (ours != null) return Parsed(Source.SIMPLE_CHAT, ours)

                val manifestEntry = zip.getEntry("manifest.json")
                    ?: throw AppTextException(R.string.err_no_manifest)

                val manifest = runCatching {
                    json.parseToJsonElement(zip.getInputStream(manifestEntry).readBytes().decodeToString())
                        .jsonObject
                }.getOrNull() ?: throw AppTextException(R.string.err_manifest_parse)

                val format = manifest["format"]?.jsonPrimitive?.contentOrNull
                if (format != CHATBOX_FORMAT) {
                    throw AppTextException(R.string.err_not_chatbox, format ?: "null")
                }

                // V2/V3 路由与入口/资源归类由 Rust `chatboxPlanArchive` 给出：
                // V3（layout=rows 或 formatVersion>=3）走 JSONL + resources.jsonl；
                // V2 继续走 sessions/**/*.json + manifest.resources。
                val entryNames = ChatboxV3.entryNames(zip)
                val archive = ChatboxV3.planArchive(manifest, entryNames)
                if (archive.mode == "v3") {
                    if (!archive.supported) {
                        throw AppTextException(
                            R.string.err_chatbox_backup_unsupported,
                            archive.formatVersionLabel,
                            archive.layoutLabel,
                        )
                    }
                    return ChatboxV3.parse(zip, archive, entryNames, naming)
                }

                // 真实路径是 sessions/<id>/session.json（带一层子目录）。保留原始文本，
                // 由 Rust 解析字段；坏 JSON 在 buildParsed 里按无效条目跳过。
                val sessions = archive.v2Sessions.mapNotNull { name ->
                    val entry = zip.getEntry(name) ?: return@mapNotNull null
                    runCatching { zip.getInputStream(entry).readBytes().decodeToString() }.getOrNull()
                }

                // storageKey → 资源。只收 kind=image，头像（kind=avatar）不是消息附件。
                val resources = indexResources(manifest)

                /*
                 * 图片：消息里只有一个 storageKey，真正的字节在 ZIP 的 resources 里。
                 * 资源 path 到 ZIP 条目名的解析（精确优先，兼容 file URL / 百分号 /
                 * 大小写 / 后缀）在 Rust `chatboxResolveResources`，这里只按解析结果读字节。
                 */
                val needed = sessions.flatMap { imageKeysOf(it) }.toSet()
                val resolved = resolveResourceEntries(entryNames, resources, needed)
                val images = needed.mapNotNull { key ->
                    val ref = resources[key] ?: return@mapNotNull null
                    val entry = resolved[key]?.let { zip.getEntry(it) } ?: return@mapNotNull null
                    // 单个图片条目读失败（包被截断）只丢这张图；数量由 Parsed.droppedImages 记账
                    val blob = runCatching { zip.getInputStream(entry).readBytes() }.getOrNull()
                        ?: return@mapNotNull null
                    key to buildImageAttachment(ref, blob, naming)
                }.toMap()

        return buildParsed(
            sessions = sessions,
            manifest = manifest,
            imageOf = images::get,
            naming = naming,
            availableImageKeys = images.keys,
        )
    }


    /** 供 UI 判断"要不要提示这是外部来源"。 */
    fun peekFormat(bytes: ByteArray): String? = runCatching {
        if (bytes.size >= 2 && bytes[0] == ZIP_MAGIC_0 && bytes[1] == ZIP_MAGIC_1) {
            CHATBOX_FORMAT
        } else {
            json.parseToJsonElement(bytes.decodeToString()).jsonObject["format"]
                ?.jsonPrimitive?.contentOrNull
        }
    }.getOrNull()
}
