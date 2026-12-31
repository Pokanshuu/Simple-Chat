package com.simplechat.app.data.import

import com.simplechat.app.R
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.ImportFailure
import com.simplechat.app.data.apiProfileJson
import com.simplechat.core.deepseekArchivePlan
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * P0-3：DeepSeek 官方 ZIP 的 **宿主 IO + FFI 薄适配**。
 *
 * 版本门、`manifest` 损坏/缺失时的目录形状兜底、会话条目谓词
 * （`chat_sessions/<id>.json` 且不跨目录）、索引两种形状（数组 /
 * `{"sessions":[...]}`）、索引排序与缺失对账都在 Rust
 * `p13_content::deepseek_archive::archive`（FFI `deepseekArchivePlan`）。这里只
 * 读 ZIP 条目名、`manifest.json`（64KB 有界）与 `chat_session_index.json` 文本，
 * 把状态码映射回现有本地化文案，并组装流式导入器。
 */

const val DeepSeekSessionPrefix = "chat_sessions/"

/** 这份 ZIP 是不是 DeepSeek 导出（认清单一来源：Rust `deepseekArchivePlan`）。 */
internal fun detectDeepSeekArchive(zip: ZipFile): Boolean =
    planArchive(zip, readManifestRaw(zip, null), includeIndex = false).detected

private fun entryNames(zip: ZipFile): List<String> = zip.entries().asSequence()
    .filter { !it.isDirectory }
    .map { it.name }
    .toList()

private fun readManifestRaw(zip: ZipFile, parsedManifest: JsonObject?): String? {
    if (parsedManifest != null) return parsedManifest.toString()
    val entry = zip.getEntry("manifest.json") ?: return null
    return runCatching { zip.readBounded(entry, 64 * 1024)?.decodeToString() }.getOrNull()
}

private fun readIndexRaw(zip: ZipFile): String? {
    val entry = zip.getEntry("chat_session_index.json") ?: return null
    return runCatching {
        zip.getInputStream(entry).reader(Charsets.UTF_8).use { it.readText() }
    }.getOrNull()
}

private fun planArchive(
    zip: ZipFile,
    manifestRaw: String?,
    includeIndex: Boolean,
): DeepSeekArchivePlanDto {
    val request = buildJsonObject {
        put("manifestRaw", manifestRaw?.let(::JsonPrimitive) ?: JsonNull)
        put("indexRaw", if (includeIndex) readIndexRaw(zip)?.let(::JsonPrimitive) ?: JsonNull else JsonNull)
        put("entries", JsonArray(entryNames(zip).map(::JsonPrimitive)))
    }
    val raw = deepseekArchivePlan(request.toString())
        ?: error("Native DeepSeek archive plan returned null")
    return apiProfileJson.decodeFromString<DeepSeekArchivePlanDto>(raw)
}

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
    val rawManifest = readManifestRaw(zip, parsedManifest)
    val plan = planArchive(zip, rawManifest, includeIndex = true)
    when (plan.open) {
        "damaged" -> throw AppTextException(R.string.err_archive_damaged)
        "unrecognised" -> throw AppTextException(R.string.err_unrecognised_file)
        "unsupported" -> throw AppTextException(
            R.string.err_deepseek_version,
            plan.version?.toInt() ?: 0,
            plan.expectedVersion,
        )
        "ok" -> {}
        else -> return null
    }

    val sessionEntries = plan.sessionEntries.mapNotNull { zip.getEntry(it) }
    // 总字节数只用于进度；给 0 的话下面会退化成"按会话数"，这里至少保底 1
    val totalBytes = sessionEntries.sumOf { it.size.coerceAtLeast(1L) }.coerceAtLeast(1L)

    /*
     * 对账的第一半：索引里有、文件却没有的会话。
     *
     * 这不是"猜"——索引是归档自己写的清单，清单上有而磁盘上没有，就是丢了。
     * 报出来，用户才知道该重新导出，而不是以为我们的导入漏了。
     */
    plan.missing.forEach { missing ->
        onFailure(ImportFailure(
            title = missing.title,
            reference = missing.id,
            reason = ImportFailure.Reason.MISSING_ENTRY,
        ))
    }

    return DeepSeekHistory.DeepSeekStream(
        zip = zip,
        entries = sessionEntries,
        indexTitles = plan.indexTitles,
        naming = naming,
        expected = plan.expected,
        indexVerified = plan.indexVerified,
        totalBytes = totalBytes,
        onProgress = onProgress,
        onFailure = onFailure,
        onImageDropped = onImageDropped,
    )
}

internal fun sessionIdOf(entryName: String): String =
    entryName.removePrefix(DeepSeekSessionPrefix).removeSuffix(".json")
