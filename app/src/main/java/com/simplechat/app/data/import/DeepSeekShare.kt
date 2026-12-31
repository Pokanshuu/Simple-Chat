package com.simplechat.app.data.import

import com.simplechat.app.R
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.net.ChatApi
import com.simplechat.core.DeepSeekShareScanner
import com.simplechat.core.deepseekShareId
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Reads a public snapshot from the same endpoint used by the DeepSeek share
 * page.
 *
 * P0-3：下载/HTTP/大小限制留宿主；链接识别、信封校验、标题/excerpt 回退、
 * 轻量扫描与树计划在 Rust `p13_content::deepseek_archive`（FFI
 * `deepseekShareId` / `DeepSeekShareScanner`）；逐条导入复用
 * [readDeepSeekMessages]（Rust `MessageReader` SHARE 模式）。本文件不再有
 * JSON 字段/回退规则。
 */
internal object DeepSeekShare {
    private const val Host = "chat.deepseek.com"
    private const val MaxBytes = 1024L * 1024 * 1024
    private val shareId = Regex("[A-Za-z0-9_-]{1,128}")
    private val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(5, TimeUnit.MINUTES)
            .build()
    }

    fun idFromLink(text: String): String? = deepseekShareId(text)

    internal fun contentRequest(id: String): Request {
        require(shareId.matches(id))
        return Request.Builder()
            .url("https://$Host/api/v0/share/content?share_id=$id")
            .header("Accept", "application/json")
            .header("User-Agent", ChatApi.USER_AGENT)
            .build()
    }

    internal data class Preview(
        val title: String,
        val messages: Int,
        val attachments: Int,
        val excerpt: String,
        val stream: ShareStream,
    )

    suspend fun download(id: String, target: File, onProgress: (Float) -> Unit = {}) = withContext(Dispatchers.IO) {
        client.newCall(contentRequest(id)).execute().use { response ->
            when (response.code) {
                401, 403, 429 -> throw AppTextException(R.string.deepseek_share_blocked)
                404, 410 -> throw AppTextException(R.string.deepseek_share_unavailable)
            }
            if (!response.isSuccessful) throw AppTextException(R.string.deepseek_share_http_error, response.code)
            val body = response.body
            if (body.contentLength() > MaxBytes) {
                throw AppTextException(R.string.deepseek_share_too_large)
            }
            body.byteStream().use { input -> target.outputStream().buffered().use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MaxBytes) throw AppTextException(R.string.deepseek_share_too_large)
                    output.write(buffer, 0, count)
                    if (body.contentLength() > 0) onProgress(total.toFloat() / body.contentLength())
                }
                output.flush()
            } }
        }
    }

    suspend fun preview(file: File, id: String, fallbackTitle: String): Preview {
        val raw = try {
            val scanner = DeepSeekShareScanner()
            file.reader(Charsets.UTF_8).use { reader ->
                val chunks = DeepSeekChunkReader(reader)
                while (true) {
                    val chunk = chunks.next() ?: break
                    scanner.feed(chunk)
                }
            }
            scanner.finish(id, fallbackTitle, System.currentTimeMillis())
        } catch (error: AppTextException) {
            throw error
        } catch (_: com.simplechat.core.DeepSeekException.ShareUnavailable) {
            throw AppTextException(R.string.deepseek_share_unavailable)
        } catch (_: com.simplechat.core.DeepSeekException.ShareNoText) {
            throw AppTextException(R.string.deepseek_share_no_text)
        } catch (_: Exception) {
            throw AppTextException(R.string.deepseek_share_bad_format)
        }
        val root = apiProfileJson.parseToJsonElement(raw).jsonObject
        val planRaw = root.getValue("plan").toString()
        val plan = decodeDeepSeekPlan(planRaw).second
        val attachments = root.getValue("attachments").jsonPrimitive.int
        return Preview(
            title = root.getValue("title").jsonPrimitive.content,
            messages = root.getValue("messages").jsonPrimitive.int,
            attachments = attachments,
            excerpt = root.getValue("excerpt").jsonPrimitive.content,
            stream = ShareStream(file, plan, id, attachments),
        )
    }

    internal class ShareStream(
        private val file: File,
        private val plan: DeepSeekHistory.SessionPlan,
        private val id: String,
        val attachments: Int,
    ) : ImportSessionSource {
        var onProgress: (Float) -> Unit = {}
        override val expected = 1
        override val indexVerified = true
        override suspend fun forEachSession(block: suspend (ImportSession) -> Unit) {
            block(ImportSession(plan.header, expectedMessages = plan.kept.size) { sink ->
                var processed = 0
                val total = plan.kept.size.coerceAtLeast(1)
                try {
                    file.reader(Charsets.UTF_8).use { reader ->
                        readDeepSeekMessages(reader, "SHARE", plan.rawJson, "share-$id") { draft ->
                            currentCoroutineContext().ensureActive()
                            sink(draft.toBackupMessage(emptyList()))
                            processed++
                            if (processed % 50 == 0 || processed == total) {
                                onProgress(0.95f * processed / total)
                            }
                        }
                    }
                } catch (_: com.simplechat.core.DeepSeekException.ShareUnavailable) {
                    throw AppTextException(R.string.deepseek_share_unavailable)
                } catch (_: com.simplechat.core.DeepSeekException.Parse) {
                    throw AppTextException(R.string.deepseek_share_bad_format)
                }
            })
        }
    }
}
