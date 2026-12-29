package com.simplechat.app.data.import

import com.simplechat.app.data.ApiImage
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.BackupConversation
import com.simplechat.app.data.BackupMessage
import com.simplechat.app.data.ImportFailure
import com.simplechat.app.net.ReplyBlock
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.FilterReader
import java.io.Reader
import java.io.SequenceInputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject

/**
 * DeepSeek 官方导出的聊天记录（`deepseek_data-日期.zip`）。
 *
 * ### 格式来源
 *
 * 官方开源前端 `deepseek-ai/chat-demo`（MIT）里的 `src/services/chat/history/`，
 * 有 README + `format.ts` 逐字段定义，**不是逆出来的**。归档结构：
 *
 * ```text
 * manifest.json                                        { "export_format_version": 3 }
 * chat_sessions/{session_id}.json                      会话（含消息树）
 * chat_session_index.json                              会话索引
 * chat_sessions/{session_id}_files/{file_id}_{name}    图片原件
 * ```
 *
 * ### 解析方式：两遍流式，**没有大小上限**
 *
 * 一个会话 JSON 里，正文占了绝大部分，而"怎么摆"（父子、变体、当前分支、标题）
 * 只取决于每条消息的几个标量。所以：
 *
 * 1. **第一遍**只读标量与每条消息的 `id / parent_id / role`（外加极少数几条标题候选
 *    的开头几个字），建树、算变体与选中分支；
 * 2. **第二遍**重新流式读同一个条目，逐条解析正文 → 产出 [BackupMessage]，
 *    由调用方**边读边写库**（见 [ImportSession]）。
 *
 * 两遍都走 [JsonStream]，峰值只有"当前这一条消息"，与会话总大小无关。
 * v1.1.3 之前是"整份读成 String + 24MB 上限"，超上限的长会话只能整条丢掉 ——
 * 那正是"我最长的那几个对话导入不了"的来源。
 *
 * ### 刻意不导的内容
 *
 * - `TIP` / `CONTENT_RISK` / `PARTIAL_FILE_READ`：展示提示，本地没有对应的消息片段。
 * - 非图片附件：归档里只有元数据，没有字节，导进来会变成点不开的附件。
 */
internal object DeepSeekHistory {

    /**
     * 进度里"第一遍（建树）"占一条会话工作量的比例。
     *
     * 两遍都要把整个条目解压一遍，但第二遍还要逐条解析正文 + 写库，所以它更慢。
     * 1/4 是个经验值：只影响进度条爬升的匀称度，不影响任何正确性。
     */
    private const val Pass1Share = 0.25f

    /** 第二遍每产出这么多条消息报一次进度 —— 别让进度条一步到位，也别为每条都发一次事件。 */
    private const val ProgressEveryMessages = 50

    private const val ImportLogTag = "SimpleChat/Import"

    internal class DeepSeekStream internal constructor(
        private val zip: ZipFile,
        private val entries: List<ZipEntry>,
        private val indexTitles: Map<String, String?>,
        private val naming: ExternalBackup.ImportNaming,
        /** 归档声明的会话数：文件条目 + 索引里有但文件缺失的那些。 */
        override val expected: Int,
        override val indexVerified: Boolean,
        /** 所有会话条目的（未压缩）字节总数，只用来算进度。 */
        private val totalBytes: Long,
        private val onProgress: (Float) -> Unit,
        private val onFailure: (ImportFailure) -> Unit,
        private val onImageDropped: () -> Unit,
    ) : ImportSessionSource {
        /**
         * 逐条消费会话。**必须在 `ZipFile` 关掉之前跑完**（正文是第二遍现读的）。
         *
         * 每条会话的 [ImportSession.forEachMessage] 也要在 [block] 返回前消费完 ——
         * 同一个 ZIP 条目只在这一小段时间里被读第二遍。
         */
        override suspend fun forEachSession(block: suspend (ImportSession) -> Unit) {
            var doneBytes = 0L
            entries.forEach { entry ->
                val size = entry.size.coerceAtLeast(1L)
                var lastFraction = 0f
                /*
                 * 进度按**字节**算，而不是按"第几个会话"。
                 *
                 * 按会话数算的话，一份"1 个 60MB 的超长会话 + 9 个几十 KB 的小会话"
                 * 的归档，进度条会在第一个会话上停 60% 不动 —— 用户以为卡死了。
                 * 按字节算，第一个会话期间进度也在爬，只是慢。
                 */
                fun report(fractionInSession: Float) {
                    lastFraction = maxOf(lastFraction, fractionInSession.coerceIn(0f, 1f))
                    val done = doneBytes + (size * lastFraction).toLong()
                    onProgress((done.toFloat() / totalBytes).coerceIn(0f, 1f))
                }
                report(0f)
                val sessionId = sessionIdOf(entry.name)
                val outcome = try {
                    openSession(entry, sessionId, ::report)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    android.util.Log.w(ImportLogTag, "会话 $sessionId 读取失败", error)
                    SessionOutcome.Failed(if (error is OutOfMemoryError) ImportFailure.Reason.INSUFFICIENT_MEMORY else ImportFailure.Reason.UNREADABLE)
                }
                when (outcome) {
                    is SessionOutcome.Ready -> block(outcome.session)
                    is SessionOutcome.Failed -> onFailure(
                        ImportFailure(
                            title = indexTitles[sessionId],
                            reference = sessionId,
                            reason = outcome.reason,
                        ),
                    )
                }
                report(1f)
                doneBytes += size
            }
        }

        private sealed interface SessionOutcome {
            class Ready(val session: ImportSession) : SessionOutcome
            class Failed(val reason: ImportFailure.Reason) : SessionOutcome
        }

        private suspend fun openSession(
            entry: ZipEntry,
            sessionId: String,
            onFraction: (Float) -> Unit,
        ): SessionOutcome {
            // 第一遍：只建树，不留正文。两遍里它大约占前 1/4 的工作量
            val scan = entry.reader(zip) { bytes -> onFraction(Pass1Share * bytes / entry.size.coerceAtLeast(1).toFloat()) }
                .use { reader -> scanSession(reader) }
            onFraction(Pass1Share)
            val planned = planSession(scan, sessionId, naming)
                ?: return SessionOutcome.Failed(ImportFailure.Reason.BROKEN_TREE)
            val createdImages = linkedSetOf<String>()
            return SessionOutcome.Ready(
                ImportSession(header = planned.header, expectedMessages = planned.kept.size, repairedMessages = planned.repairs,
                    discard = { createdImages.forEach { naming.discardImage?.invoke(it) } }) { sink ->
                    // 第二遍：读一条、写一条（sink 里是带事务的数据库写入）
                    emitMessages(entry, planned, sink, onFraction, createdImages)
                },
            )
        }

        /**
         * 第二遍流式产出消息。**读一条、写一条**：`sink` 是 `suspend` 的，
         * 调用方在它里面写库，所以内存里永远只有一条消息。
         */
        private suspend fun emitMessages(
            entry: ZipEntry,
            planned: SessionPlan,
            sink: suspend (BackupMessage) -> Unit,
            onFraction: (Float) -> Unit,
            createdImages: MutableSet<String>,
        ) {
            val sessionId = planned.header.id.removePrefix(DeepSeekIdPrefix)
            val emitted = HashSet<Long>()
            val total = planned.kept.size.coerceAtLeast(1)

            /*
             * 图片按 `export_path` **用到才读**，并且同一张图只读一次：
             * 一条消息里引用两次同一张图（或两个分支引用同一张）时，既不该读两遍，
             * 也不该把"没取回"算两次 —— 那会让结果页的图片数虚高。
             */
            val images = HashMap<String, Attachment?>()
            suspend fun imageOf(ref: ImageRef): Attachment? {
                val path = ref.path
                if (images.containsKey(path)) return images[path]
                val image = readImage(path, ref.name)
                image?.path?.let { createdImages += it }
                if (image == null) onImageDropped()
                images[path] = image
                return image
            }

            entry.reader(zip) { bytes -> onFraction(Pass1Share + (1 - Pass1Share) * bytes / entry.size.coerceAtLeast(1).toFloat()) }.use { reader ->
                val stream = JsonStream(reader)
                stream.beginObject()
                while (stream.hasNextField()) {
                    if (stream.fieldName() != "messages") {
                        stream.skipValue()
                        continue
                    }
                    if (stream.valueKind() == 'n') { stream.skipValue(); continue }
                    stream.beginArray()
                    while (stream.hasNextArrayElement()) {
                        val parsed = readDeepSeekMessage(stream)
                        check(parsed.number in planned.kept) { "Unplanned message ${parsed.number}" }
                        check(emitted.add(parsed.number)) { "Duplicate message ${parsed.number}" }
                        // 图片在这里**先读完**：toBackupMessage 保持纯函数，
                        // 读 ZIP 条目（阻塞 IO）只发生在这个挂起上下文里
                        val attachments = parsed.images.mapNotNull { imageOf(it) }
                        val message = checkNotNull(toBackupMessage(parsed, planned, sessionId, attachments))
                        sink(message)
                        if (emitted.size % ProgressEveryMessages == 0) {
                            onFraction(Pass1Share + (1f - Pass1Share) * emitted.size / total)
                        }
                    }
                }
            }
            check(emitted.size == planned.kept.size) { "Message reconciliation failed: ${emitted.size}/${planned.kept.size}" }
            onFraction(1f)
        }

        /**
         * 读一张图片并转成我们的附件。
         *
         * 宽高从字节里现算（[imageSizeOf]），不信任导出的元数据：归档里 `width` / `height`
         * 允许为 null，而且同一个文件在不同版本里写没写也不一定。
         * MIME 按**真实内容**取（[ApiImage]）：服务端只看内容，写错了不会报错，
         * 只会在发送时被拒。
         */
        private suspend fun readImage(path: String, name: String?): Attachment? {
            val entry = zip.getEntry(path) ?: return null
            naming.storeImageStream?.let { store ->
                val activeContext = currentCoroutineContext()
                zip.getInputStream(entry).buffered(DeepSeekBufferChunk).use { input ->
                    val prefixBuffer = ByteArray(DeepSeekBufferChunk)
                    var used = 0
                    while (used < prefixBuffer.size) {
                        activeContext.ensureActive()
                        val count = input.read(prefixBuffer, used, prefixBuffer.size - used)
                        if (count < 0) break
                        used += count
                    }
                    if (used == 0) return null
                    val prefix = if (used == prefixBuffer.size) prefixBuffer else prefixBuffer.copyOf(used)
                    val size = imageSizeOf(prefix)
                    val mime = ApiImage.mediaTypeOf(prefix, declared = null)
                    val combined = SequenceInputStream(ByteArrayInputStream(prefix), input)
                    val cancellable = object : FilterInputStream(combined) {
                        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                            activeContext.ensureActive()
                            return super.read(bytes, offset, length)
                        }
                    }
                    val stored = store(cancellable, mime)
                    return Attachment(
                        kind = Attachment.Kind.IMAGE,
                        name = name ?: size?.let { naming.imageName(it.first, it.second) } ?: naming.imageFallbackName(),
                        mime = mime, data = "", width = size?.first ?: 0, height = size?.second ?: 0, path = stored,
                    )
                }
            }
            /*
             * 有界读取，但只挡"异常的单张"（[DeepSeekMaxSingleImageBytes]，64MB）。
             *
             * 早先这里有两个配额（单张 6MB、单次导入 24MB），那是**内联存库**时代的
             * 妥协：附件与正文在同一行，而 CursorWindow 只有 2MB。字节落盘之后
             * 行里只剩文件名，这两个配额就没有存在理由了 —— 现在只留一个防呆上限，
             * 挡住"条目本身坏掉、size 是天文数字"的情况。
             */
            val bytes = runCatching { zip.readBounded(entry, DeepSeekMaxSingleImageBytes) }.getOrNull()
                ?: return null
            if (bytes.isEmpty()) return null
            val size = imageSizeOf(bytes)
            val mime = ApiImage.mediaTypeOf(bytes, declared = null)
            // 落盘：字节进 filesDir，行里只留文件名（见 AttachmentFiles）
            val stored = naming.storeImage?.invoke(bytes, mime)
            return Attachment(
                kind = Attachment.Kind.IMAGE,
                name = name ?: size?.let { naming.imageName(it.first, it.second) } ?: naming.imageFallbackName(),
                mime = mime,
                data = if (stored != null) "" else Base64.getEncoder().encodeToString(bytes),
                width = size?.first ?: 0,
                height = size?.second ?: 0,
                path = stored,
            )
        }
    }

    // ══════════════════════════════════════════════════════
    //  对外入口（实现见同包拆分文件）
    // ══════════════════════════════════════════════════════

    /** 这份 ZIP 是不是 DeepSeek 导出（看 `manifest.json`，读不出来时退一步看目录形状）。 */
    fun detect(zip: ZipFile): Boolean = detectDeepSeekArchive(zip)

    /**
     * 打开归档，拿到**懒**产出的会话序列。
     *
     * 调用方必须在 `ZipFile` 关闭之前把会话消费完（第二遍读正文还在用这个 ZIP）。
     *
     * @param onFailure 单条会话没能导入时回调 —— 结果页据此对账（见 `ImportReport`）。
     * @param onImageDropped 图片原件取不回来时回调（归档里缺条目 / 读取失败）。
     */
    fun open(
        zip: ZipFile,
        naming: ExternalBackup.ImportNaming,
        onProgress: (Float) -> Unit = {},
        onFailure: (ImportFailure) -> Unit = {},
        onImageDropped: () -> Unit = {},
        parsedManifest: JsonObject? = null,
    ): DeepSeekStream? = openDeepSeekArchive(
        zip = zip,
        naming = naming,
        onProgress = onProgress,
        onFailure = onFailure,
        onImageDropped = onImageDropped,
        parsedManifest = parsedManifest,
    )

    /** 第一遍：流式扫一遍会话，只留下"建树/算标题"需要的东西（实现在 [DeepSeekHistoryScan.kt] 的 scanDeepSeekSession）。 */
    internal fun scanSession(reader: Reader): SessionScan = scanDeepSeekSession(reader)

    /** 一条会话的**计划**：见 [SessionPlan]（实现在 [DeepSeekHistoryPlan.kt] 的 planDeepSeekSession）。 */
    internal fun planSession(
        scan: SessionScan,
        sessionId: String,
        naming: ExternalBackup.ImportNaming,
    ): SessionPlan? = planDeepSeekSession(scan, sessionId, naming)

    /** 把消息树线性化成"当前这一条分支"（只用来判选中版本与标题）。 */
    internal fun branchOf(byNumber: Map<Long, LightMessage>, currentId: Long?): List<Long> =
        deepSeekBranchOf(byNumber, currentId)

    /** 一条消息 → 我们能存/能显示的 [BackupMessage]（纯函数，图片已由调用方读好）。 */
    internal fun toBackupMessage(
        message: ParsedMessage,
        planned: SessionPlan,
        sessionId: String,
        attachments: List<Attachment>,
    ): BackupMessage? = toDeepSeekBackupMessage(message, planned, sessionId, attachments)

    private suspend fun ZipEntry.reader(zip: ZipFile, onBytes: (Long) -> Unit = {}): Reader {
        val activeContext = currentCoroutineContext()
        val input = object : FilterInputStream(zip.getInputStream(this)) {
            var consumed = 0L
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                activeContext.ensureActive()
                val count = super.read(bytes, offset, length)
                if (count > 0) { consumed += count; onBytes(consumed) }
                return count
            }
        }
        return object : FilterReader(input.reader(Charsets.UTF_8)) {
            override fun read(chars: CharArray, offset: Int, length: Int): Int {
                activeContext.ensureActive()
                return super.read(chars, offset, length)
            }
        }
    }

    /**
     * 一条消息的**紧凑**形式（第二遍解析出来、立刻映射，不留 `JsonObject` 树）。
     *
     * 字段刻意只留"进数据库/进界面"需要的那几样：多余的字段留在原文里不发散，
     * 这样几十万条消息的会话也不会因为解析而膨胀。
     */
    internal data class ImageRef(val path: String, val name: String?)

    internal data class ParsedMessage(
        val number: Long,
        val parentNumber: Long?,
        val role: String?,
        val status: String?,
        val insertedAt: String?,
        /** `REQUEST` 片段拼接（用户提问）。 */
        val request: String,
        /** `RESPONSE` 片段拼接（模型正文）。 */
        val response: String,
        /** `TEMPLATE_RESPONSE` 片段拼接（超时 / 内容过滤那类服务端模板）。 */
        val template: String,
        /** 思考片段：正文 + 耗时（毫秒）。 */
        val thinks: List<Pair<String, Long>>,
        /** 图片原件的 ZIP 条目名（`export_path`），按出现顺序。 */
        val images: List<ImageRef>,
        val timeline: List<ReplyBlock>,
    )

    /** 一条会话第一遍读出来的东西：顶层标量原文 + 每条消息的骨架。 */
    internal class SessionScan(
        val header: Map<String, String>,
        val messages: List<LightMessage>,
    )

    /**
     * 一条消息的骨架。
     *
     * [requestHead] 只在 [TitleCandidateBudget] 条以内的消息上出现，且已截断 ——
     * 它只为"没有标题时拿首条提问当标题"存在，不是正文。
     */
    internal class LightMessage(
        val number: Long,
        val parentNumber: Long?,
        val role: String?,
        val requestHead: String?,
    )

    /**
     * 一条会话的**计划**：哪些消息留下、各自的变体号、哪条是选中的版本、标题是什么。
     *
     * 这一层是纯函数（有单测）：导入最容易错、错了又最难看出来的就是这些关系 ——
     * 变体号错一条，界面上 `‹ 2/3 ›` 就指错人；选中分支错一条，打开会话看到的
     * 就不是用户当时那一版。
     */
    internal class SessionPlan(
        val header: BackupConversation,
        /** 保留下来的消息 → 父亲号码（null = 根）。 */
        val kept: Map<Long, Long?>,
        val variantIndex: Map<Long, Int>,
        /** 被选中的版本（每个父亲下一条）。 */
        val active: Set<Long>,
        /** 会话自身的创建时间（消息缺时间时兜底）。 */
        val createdAt: Long,
        val repairs: Int = 0,
    )
}
