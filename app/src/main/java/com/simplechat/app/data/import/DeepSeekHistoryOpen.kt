package com.simplechat.app.data.import

import com.simplechat.app.R
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.ImportFailure
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull

/** 认得的是第 3 版；别的版本不猜。 */
private const val FORMAT_VERSION = 3

private const val MANIFEST = "manifest.json"
private const val INDEX = "chat_session_index.json"
private const val SESSIONS = "chat_sessions/"

/** 这份 ZIP 是不是 DeepSeek 导出（看 `manifest.json`，读不出来时退一步看目录形状）。 */
internal fun detectDeepSeekArchive(zip: ZipFile): Boolean {
    val manifest = deepSeekReadJson(zip, MANIFEST)
    if (manifest != null) return manifest["export_format_version"] != null
    /*
     * manifest 读不出来（包被截断 / 数据区损坏）时退一步看**目录形状**。
     *
     * 不退这一步的后果很糟：包走到 Chatbox 分支，最后抛一句英文的
     * `Unexpected end of ZLIB input stream`（v1.1.3 之前多位用户的真实反馈），
     * 用户既不知道发生了什么，也不知道该重下文件。
     */
    return hasSessionEntries(zip)
}

/** 归档里有没有"会话 JSON"这种条目 —— 只用于判断形状，不读内容。 */
private fun hasSessionEntries(zip: ZipFile): Boolean = runCatching {
    sessionEntriesOf(zip).isNotEmpty()
}.getOrDefault(false)

private fun sessionEntriesOf(zip: ZipFile): List<ZipEntry> = zip.entries().asSequence()
    .filter { !it.isDirectory && it.name.startsWith(SESSIONS) && it.name.endsWith(".json") }
    // 图片目录 `chat_sessions/{id}_files/` 里的东西不在这里（它们不叫 .json）
    .filter { !it.name.removePrefix(SESSIONS).contains('/') }
    .toList()

/**
 * 打开归档，拿到**懒**产出的会话序列。
 *
 * 调用方必须在 `ZipFile` 关闭之前把会话消费完（第二遍读正文还在用这个 ZIP）。
 *
 * @param onFailure 单条会话没能导入时回调 —— 结果页据此对账（见 `ImportReport`）。
 * @param onImageDropped 图片原件取不回来时回调（归档里缺条目 / 读取失败）。
 */
internal fun openDeepSeekArchive(
    zip: ZipFile,
    naming: ExternalBackup.ImportNaming,
    onProgress: (Float) -> Unit = {},
    onFailure: (ImportFailure) -> Unit = {},
    onImageDropped: () -> Unit = {},
    parsedManifest: JsonObject? = null,
): DeepSeekHistory.DeepSeekStream? {
    val manifest = parsedManifest ?: deepSeekReadJson(zip, MANIFEST) ?: run {
        /*
         * manifest 读不出来但形状对得上 → 归档**不完整**。
         *
         * 不返回 null：那样会被当成"不是这份格式"，最后给用户一句英文的
         * `Unexpected end of ZLIB input stream`。这里直接给一句人能看懂、
         * 也知道下一步该干什么的话（v1.1.3 之前多位用户的真实反馈）。
         */
        if (hasSessionEntries(zip)) throw AppTextException(R.string.err_archive_damaged)
        return null
    }
    val rawVersion = manifest["export_format_version"] ?: return null
    val version = (rawVersion as? kotlinx.serialization.json.JsonPrimitive)?.intOrNull
        ?: throw AppTextException(R.string.err_unrecognised_file)
    if (version != FORMAT_VERSION) {
        throw AppTextException(R.string.err_deepseek_version, version, FORMAT_VERSION)
    }

    /*
     * 索引有两个用途：顺序（用户在 DeepSeek 里看到的顺序）与**标题**。
     *
     * 标题的用处不止排序：某条会话的文件缺失/损坏时，索引里还留着它的名字 ——
     * 结果页就能说"少了《示例会话》"，而不是干巴巴一个"1 个未能导入"。
     *
     * ⚠️ 索引文件在**真实导出**里是一个 JSON **数组**（`[{id,title,pinned,
     * message_count,inserted_at,updated_at}, …]`），而我们最早的测试样本
     * 用的是 `{"sessions":[…]}`。只认后者时，真实归档的索引从来没被读到：
     * 顺序退化成 ZIP 条目顺序、缺失条目的对账也整个失效（两件事都不报错，
     * 只是"看起来没问题"）。两种形状都认。
     */
    val indexRead = readIndex(zip)
    val indexEntries = indexRead.entries
    val indexIds = indexEntries.mapNotNull { it.str("id") }.distinct()
    val indexTitles = indexEntries
        .mapNotNull { entry -> entry.str("id")?.let { id -> id to entry.str("title") } }
        .toMap()
    val rank = indexIds.withIndex().associate { (position, id) -> id to position }

    val sessionEntries = sessionEntriesOf(zip)
        .sortedBy { entry -> rank[sessionIdOf(entry.name)] ?: Int.MAX_VALUE }
    // 总字节数只用于进度；给 0 的话下面会退化成"按会话数"，这里至少保底 1
    val totalBytes = sessionEntries.sumOf { it.size.coerceAtLeast(1L) }.coerceAtLeast(1L)

    /*
     * 对账的第一半：索引里有、文件却没有的会话。
     *
     * 这不是"猜"——索引是归档自己写的清单，清单上有而磁盘上没有，就是丢了。
     * 报出来，用户才知道该重新导出，而不是以为我们的导入漏了。
     */
    val presentIds = sessionEntries.map { sessionIdOf(it.name) }.toHashSet()
    val missingIds = indexIds.filterNot { it in presentIds }
    missingIds.forEach { id ->
        onFailure(ImportFailure(title = indexTitles[id], reference = id, reason = ImportFailure.Reason.MISSING_ENTRY))
    }
    // 声明数 = 归档里的文件 + 清单上有但文件缺失的（文件多于索引时以文件为准）
    val expected = presentIds.size + missingIds.size

    return DeepSeekHistory.DeepSeekStream(
        zip = zip,
        entries = sessionEntries,
        indexTitles = indexTitles,
        naming = naming,
        expected = expected,
        indexVerified = indexRead.verified,
        totalBytes = totalBytes,
        onProgress = onProgress,
        onFailure = onFailure,
        onImageDropped = onImageDropped,
    )
}

internal fun sessionIdOf(entryName: String): String =
    entryName.removePrefix(SESSIONS).removeSuffix(".json")

/**
 * 读会话索引。**数组**（真实导出）与 `{"sessions":[…]}`（早期样本）两种形状都认。
 *
 * 读不出来就返回空表：索引只用于"顺序 + 对账"，缺了不影响导入本身 ——
 * 不能因为一个可选文件把整份归档判死。
 */
private class IndexRead(val entries: List<JsonObject>, val verified: Boolean)

private fun readIndex(zip: ZipFile): IndexRead {
    val entry = zip.getEntry(INDEX) ?: return IndexRead(emptyList(), false)
    return try {
        val entries = ArrayList<JsonObject>()
        zip.getInputStream(entry).reader(Charsets.UTF_8).use { reader ->
            val stream = JsonStream(reader)
            fun readEntries() {
                stream.beginArray()
                while (stream.hasNextArrayElement()) {
                    val fields = linkedMapOf<String, String>()
                    stream.beginObject()
                    while (stream.hasNextField()) {
                        val name = stream.fieldName()
                        if (name == "id" || name == "title") fields[name] = stream.captureValue()
                        else stream.skipValue()
                    }
                    entries += checkNotNull(deepSeekHeaderOf(fields))
                }
            }
            when (stream.valueKind()) {
                '[' -> readEntries()
                '{' -> {
                    var found = false
                    stream.beginObject()
                    while (stream.hasNextField()) {
                        if (stream.fieldName() == "sessions") { readEntries(); found = true }
                        else stream.skipValue()
                    }
                    check(found) { "Missing sessions array" }
                }
                else -> error("Unsupported index")
            }
        }
        IndexRead(entries, true)
    } catch (error: Exception) {
        IndexRead(emptyList(), false)
    }
}
