package com.simplechat.app.net

import com.simplechat.app.R
import com.simplechat.core.netAbbreviateProviderMessage
import com.simplechat.core.netCanRetryWithoutAttachmentsAndTools
import com.simplechat.core.netComposeProviderErrorText
import com.simplechat.core.netHttpErrorPlan
import com.simplechat.core.netHttpStatusCategory
import com.simplechat.core.netIsCleartextRefusal
import com.simplechat.core.netIsEmptyMessagesRejection
import com.simplechat.core.netIsRawNetworkError
import com.simplechat.core.netProviderHint
import com.simplechat.core.netServerErrorPlan
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 网络失败 → 一句人话的映射。
 *
 * 之前这里是把异常原文直接上屏的：用户截图里那条
 * `stream was reset: INTERNAL_ERROR` 就是 OkHttp 的 IOException 文案。
 * 现在只回资源 ID（可测），落成文字才需要 Android 资源。
 *
 * 另一类上屏原文是**服务商自报**的失败（`No available channel for model ...`、
 * `Authentication Fails (governor)`），由 [providerHintRes] 按关键字翻译。
 *
 * P1-2 后规则本体在 Rust：状态码 → 类别、关键词表与优先级、4xx 降级重试判定、
 * 截断/合并、`httpErrorText`/`serverErrorText` 分支计划全部来自
 * `chat-core::error_rules`（FFI `netPolicy`）；本文件里的函数只做异常 → 类别、
 * 类别 → 资源 ID 与按当前语言渲染计划。下面的用例既保留原断言语义（经薄适配走
 * FFI），也直接断言 FFI 契约（类别码、计划 JSON、重试矩阵、截断/合并）。
 *
 * ⚠️ [httpErrorText] 本身要 `Res.get(...)` 取当前语言文案，纯 JVM 单测里没有
 * Android Resources（见 `data/AppText.kt` 的说明），所以拆出资源之外的两块
 * [composeProviderErrorText]（拼接 / 去重）与 [abbreviateProviderMessage]（300 字截断）
 * 单独钉住；关键字 → 资源 ID 的映射由 [providerHintRes] 的用例覆盖。
 */
class NetworkErrorsTest {

    private val planJson = Json { ignoreUnknownKeys = true }

    private fun httpPlan(code: Int, message: String?, large: Boolean = false): JsonObject =
        planJson.parseToJsonElement(netHttpErrorPlan(code, message, large)).jsonObject

    private fun serverPlan(message: String?): JsonObject =
        planJson.parseToJsonElement(netServerErrorPlan(message)).jsonObject

    private fun JsonObject.optText(key: String): String? = this[key]?.jsonPrimitive?.content

    private fun JsonObject.optInt(key: String): Int? = this[key]?.jsonPrimitive?.int

    @Test fun `long input and payload errors have actionable context hints`() {
        for (message in listOf("prompt is too long: 150000 tokens", "input too long", "上下文长度超过限制", "input token limit exceeded")) {
            assertEquals(R.string.error_provider_context_length, providerHintRes(message))
        }
        for (message in listOf("Request body too large", "request_too_large", "Payload Too Large", "request size exceeds limit")) {
            assertEquals(R.string.error_http_too_large, providerHintRes(message))
        }
    }

    @Test fun `large request advice is limited to pre response interruption not DNS TLS or offline`() {
        assertTrue(needsLargeRequestHint(IOException("reset"), true))
        assertTrue(needsLargeRequestHint(SocketTimeoutException(), true))
        assertFalse(needsLargeRequestHint(IOException("reset"), false))
        assertFalse(needsLargeRequestHint(UnknownHostException(), true))
        assertFalse(needsLargeRequestHint(SSLHandshakeException("certificate"), true))
        assertFalse(needsLargeRequestHint(java.net.ConnectException(), true))
    }

    @Test
    fun `断网`() {
        assertEquals(R.string.error_network_offline, networkFailureRes(UnknownHostException("api.deepseek.com")))
    }

    @Test
    fun `超时`() {
        assertEquals(R.string.error_network_timeout, networkFailureRes(SocketTimeoutException("timeout")))
        assertEquals(R.string.error_network_timeout, networkFailureRes(InterruptedIOException("timeout")))
    }

    @Test
    fun `证书问题`() {
        assertEquals(R.string.error_network_insecure, networkFailureRes(SSLHandshakeException("bad cert")))
    }

    @Test
    fun `流被掐断也是 IOException`() {
        // OkHttp 的 HTTP/2 流重置就是这一条：`stream was reset: INTERNAL_ERROR`
        assertEquals(
            R.string.error_network_interrupted,
            networkFailureRes(IOException("stream was reset: INTERNAL_ERROR")),
        )
    }

    @Test
    fun `明文被系统拦下时说清是地址 scheme 的问题`() {
        // issue #17：OkHttp 在建连前抛 UnknownServiceException（IOException 子类），
        // 原来会被归到"连接被中断"，用户只会一直点重试。
        val blocked = java.net.UnknownServiceException(
            "CLEARTEXT communication to 127.0.0.1 not permitted by network security policy",
        )
        assertEquals(R.string.error_network_cleartext, networkFailureRes(blocked))
        assertTrue(isCleartextRefusal(blocked.message))
        assertFalse(isCleartextRefusal("stream was reset: INTERNAL_ERROR"))
        assertFalse(isCleartextRefusal(null))
    }

    @Test
    fun `其它异常走通用文案`() {
        assertEquals(R.string.error_network, networkFailureRes(IllegalStateException("boom")))
    }

    @Test
    fun `常见 HTTP 状态码各有各的说法`() {
        assertEquals(R.string.error_http_unauthorized, httpStatusRes(401))
        assertEquals(R.string.error_http_payment_required, httpStatusRes(402))
        assertEquals(R.string.error_http_forbidden, httpStatusRes(403))
        assertEquals(R.string.error_http_not_found, httpStatusRes(404))
        assertEquals(R.string.error_http_too_large, httpStatusRes(413))
        assertEquals(R.string.error_http_rate_limited, httpStatusRes(429))
        assertEquals(R.string.error_server_busy, httpStatusRes(500))
        assertEquals(R.string.error_server_busy, httpStatusRes(503))
        // 没覆盖的状态码交给服务端文案 / 兜底句，不硬编
        assertNull(httpStatusRes(418))
    }

    @Test
    fun `preserves provider diagnosis for rejected messages`() {
        assertEquals(R.string.error_provider_empty_messages,
            providerHintRes("messages: at least one message is required (request_id: example)"))
    }

    @Test fun `content risk errors are distinguished from model and endpoint errors`() {
        assertEquals(R.string.error_provider_content_risk,
            providerHintRes("Content Exists Risk (request_id: example-123)"))
        assertEquals(R.string.error_provider_content_risk, providerHintRes("content moderation rejected"))
        assertNull(providerHintRes("HTTP 400: invalid request parameter"))
    }

    @Test fun `retryable optional-feature errors are separated from setup and transport failures`() {
        assertTrue(canRetryWithoutAttachmentsAndTools(400, "Content Exists Risk"))
        assertTrue(canRetryWithoutAttachmentsAndTools(422, "deepseek_web_search is unavailable"))
        assertTrue(canRetryWithoutAttachmentsAndTools(413, "request body too large"))
        assertFalse(canRetryWithoutAttachmentsAndTools(401, "invalid api key"))
        assertFalse(canRetryWithoutAttachmentsAndTools(400, "unknown model"))
        assertFalse(canRetryWithoutAttachmentsAndTools(503, "upstream unavailable"))
        assertFalse(canRetryWithoutAttachmentsAndTools(null, "socket reset"))
    }

    // ── providerHintRes：服务商自报原因 → 人话 ──────────────────────────

    @Test
    fun `没有可用通道`() {
        // 用户反馈原文：`No available channel for model deepseek-flash`
        assertEquals(
            R.string.error_provider_no_channel,
            providerHintRes("No available channel for model deepseek-flash"),
        )
        assertEquals(R.string.error_provider_no_channel, providerHintRes("no channel available"))
        // 大小写不敏感，首尾空白不影响
        assertEquals(
            R.string.error_provider_no_channel,
            providerHintRes("  NO AVAILABLE CHANNEL FOR MODEL X  "),
        )
    }

    @Test
    fun `鉴权失败`() {
        // 用户反馈原文：`Authentication Fails (governor)`
        assertEquals(R.string.error_provider_auth, providerHintRes("Authentication Fails (governor)"))
        assertEquals(R.string.error_http_unauthorized, providerHintRes("invalid api key"))
        assertEquals(R.string.error_http_unauthorized, providerHintRes("invalid_api_key"))
        assertEquals(R.string.error_http_unauthorized, providerHintRes("Incorrect API key provided"))
        assertEquals(R.string.error_http_unauthorized, providerHintRes("API key is not valid"))
        assertEquals(R.string.error_http_unauthorized, providerHintRes("key is invalid"))
        assertEquals(R.string.error_provider_auth, providerHintRes("Authentication Fails (governor)"))
        assertEquals(R.string.error_provider_auth, providerHintRes("Unauthorized"))
    }

    @Test
    fun `额度不足`() {
        assertEquals(R.string.error_provider_quota, providerHintRes("insufficient_quota"))
        assertEquals(R.string.error_provider_quota, providerHintRes("insufficient quota"))
        // balance 单独出现不算，得带“不足”语境
        assertEquals(R.string.error_provider_quota, providerHintRes("Insufficient balance"))
        assertEquals(R.string.error_provider_quota, providerHintRes("Your balance is not enough"))
        assertEquals(R.string.error_provider_quota, providerHintRes("余额不足"))
    }

    @Test
    fun `请求太频繁`() {
        assertEquals(R.string.error_provider_rate_limit, providerHintRes("Rate limit reached for requests"))
        assertEquals(R.string.error_provider_rate_limit, providerHintRes("Too many requests"))
    }

    @Test
    fun `模型不存在`() {
        assertEquals(R.string.error_provider_model_not_found, providerHintRes("model not found"))
        assertEquals(R.string.error_provider_model_not_found, providerHintRes("model_not_found"))
        assertEquals(
            R.string.error_provider_model_not_found,
            providerHintRes("The model `deepseek-flash` does not exist"),
        )
    }

    @Test
    fun `上下文超限`() {
        assertEquals(
            R.string.error_provider_context_length,
            providerHintRes("This model's maximum context length is 65536 tokens"),
        )
        assertEquals(R.string.error_provider_context_length, providerHintRes("context length exceeded"))
    }

    @Test
    fun `普通正文不误伤`() {
        assertNull(providerHintRes(null))
        assertNull(providerHintRes(""))
        assertNull(providerHintRes("   "))
        // 正文/提示词里出现 balance 不能被当成欠费
        assertNull(providerHintRes("Please write a poem about balance"))
        assertNull(providerHintRes("Balance the budget in this chapter and keep the model town quiet"))
        // 关键词的“碎片”出现在正常句子里也不该命中
        assertNull(providerHintRes("The channel is open and the key is in the drawer"))
        assertNull(providerHintRes("Write a novel about a strict governor"))
        assertNull(providerHintRes("Context matters in this chapter"))
    }

    // ── httpErrorText 里不依赖 Android 资源的拼接 / 截断 ─────────────────

    @Test
    fun `拼接时状态码提示在前 原文进括号`() {
        assertEquals(
            "HTTP 401：服务商鉴权失败：请检查 Key（服务端原文：Authentication Fails (governor)）",
            composeProviderErrorText(
                statusHint = "HTTP 401",
                providerHint = "服务商鉴权失败：请检查 Key",
                rawDetail = "（服务端原文：Authentication Fails (governor)）",
                separator = "：",
            ),
        )
    }

    @Test
    fun `没有状态码提示时从服务商提示开始`() {
        assertEquals(
            "服务商没有这个模型，请换模型（服务端原文：model not found）",
            composeProviderErrorText(
                statusHint = null,
                providerHint = "服务商没有这个模型，请换模型",
                rawDetail = "（服务端原文：model not found）",
                separator = "：",
            ),
        )
    }

    @Test
    fun `提示文字重复时只留一段`() {
        assertEquals(
            "请求太频繁，请稍后再试",
            composeProviderErrorText(
                statusHint = "请求太频繁，请稍后再试",
                providerHint = "请求太频繁，请稍后再试",
                rawDetail = null,
                separator = "：",
            ),
        )
    }

    @Test
    fun `没有原文就不带括号`() {
        assertEquals(
            "请求太频繁，请稍后再试",
            composeProviderErrorText(
                statusHint = null,
                providerHint = "请求太频繁，请稍后再试",
                rawDetail = null,
                separator = "：",
            ),
        )
    }

    @Test
    fun `空白的状态码提示被忽略`() {
        assertEquals(
            "服务商没有这个模型",
            composeProviderErrorText(
                statusHint = "   ",
                providerHint = "服务商没有这个模型",
                rawDetail = null,
                separator = "：",
            ),
        )
    }

    @Test
    fun `原文不超过 300 字原样保留`() {
        val short = "x".repeat(300)
        assertEquals(short, abbreviateProviderMessage(short))
        assertEquals("model not found", abbreviateProviderMessage("model not found"))
    }

    @Test
    fun `原文超过 300 字截断并加省略号`() {
        val abbreviated = abbreviateProviderMessage("x".repeat(301))
        assertEquals(301, abbreviated.length) // 300 字 + 一个省略号
        assertTrue(abbreviated.endsWith("…"))
    }

    @Test
    fun `截断不留下半个 emoji`() {
        // 299 个 a + 😀（两个 char），按 char 数会正好切在代理对中间
        val message = "a".repeat(299) + "\uD83D\uDE00"
        val abbreviated = abbreviateProviderMessage(message)
        assertTrue(abbreviated.endsWith("…"))
        assertFalse(Character.isHighSurrogate(abbreviated[abbreviated.length - 2]))
    }
    // ── 旧数据里的英文原文：只翻"确定出自网络层"的那些 ──────────

    @Test
    fun `旧版本落库的网络异常原文能被识别`() {
        // v1.1.3 及以前 userMessage() 会把异常 message 原样落库（真机截图）
        assertTrue(isRawNetworkError("Software caused connection abort"))
        assertTrue(isRawNetworkError("stream was reset: INTERNAL_ERROR"))
        assertTrue(isRawNetworkError("Connection reset by peer"))
        assertTrue(isRawNetworkError("unexpected end of stream"))
        assertTrue(isRawNetworkError("Failed to connect to /10.0.2.2:11434"))
        assertTrue(isRawNetworkError("Read timed out"))
        assertTrue(isRawNetworkError("SSLHandshakeException: Trust anchor for certification path not found"))
    }

    @Test
    fun `正常文案不会被误判成网络异常`() {
        // 服务商侧的错误、用户/服务端正常写的英文都不能被翻成"网络中断"
        assertFalse(isRawNetworkError("No available channel for model deepseek-flash"))
        assertFalse(isRawNetworkError("Authentication Fails (governor)"))
        assertFalse(isRawNetworkError("Please write a poem about balance"))
        assertFalse(isRawNetworkError("这张图片不支持"))
        assertFalse(isRawNetworkError(""))
        assertFalse(isRawNetworkError(null))
    }

    // ── FFI 契约：类别表 / 重试矩阵 / 文案计划 / 截断合并（Rust 规则本体）──────

    @Test
    fun `ffi http status categories are the single source for httpStatusRes`() {
        val categories = listOf(
            400 to "badRequest",
            422 to "badRequest",
            408 to "timeout",
            415 to "unsupportedFile",
            410 to "fileExpired",
            401 to "unauthorized",
            402 to "paymentRequired",
            403 to "forbidden",
            404 to "notFound",
            413 to "tooLarge",
            429 to "rateLimited",
            500 to "serverBusy",
            503 to "serverBusy",
            599 to "serverBusy",
        )
        for ((code, category) in categories) {
            assertEquals("code $code", category, netHttpStatusCategory(code))
        }
        assertEquals(R.string.error_http_bad_request, httpStatusRes(400))
        assertEquals(R.string.error_http_bad_request, httpStatusRes(422))
        assertEquals(R.string.error_network_timeout, httpStatusRes(408))
        assertEquals(R.string.service_file_format, httpStatusRes(415))
        assertEquals(R.string.service_file_expired, httpStatusRes(410))
        assertEquals(R.string.error_server_busy, httpStatusRes(599))
        // Uncategorised statuses fall back to raw / status fallback text.
        assertNull(netHttpStatusCategory(418))
        assertNull(netHttpStatusCategory(499))
        assertNull(netHttpStatusCategory(600))
        assertNull(httpStatusRes(499))
        assertNull(httpStatusRes(600))
    }

    @Test
    fun `ffi provider hint categories drive the resource mapping`() {
        data class Case(val message: String, val category: String, val resource: Int)
        val cases = listOf(
            Case("Content Exists Risk", "contentRisk", R.string.error_provider_content_risk),
            Case(
                "The server-side tool calls (deepseek_web_search, deepseek_read_url) and the title generation feature are unavailable for model deepseek-v4-pro. Please use deepseek-flash instead.",
                "deepseekFlashFeature",
                R.string.error_deepseek_flash_feature,
            ),
            Case("File does not exist", "fileExpired", R.string.service_file_expired),
            Case("password-protected document", "fileFormat", R.string.service_file_format),
            Case("invalid purpose parameter", "badRequest", R.string.error_http_bad_request),
            Case("invalid api key", "unauthorized", R.string.error_http_unauthorized),
            Case("Authentication Fails (governor)", "providerAuth", R.string.error_provider_auth),
            Case("No available channel for model deepseek-flash", "noChannel", R.string.error_provider_no_channel),
            Case("model not found", "modelNotFound", R.string.error_provider_model_not_found),
            Case("insufficient_quota", "quota", R.string.error_provider_quota),
            Case("Too many requests", "rateLimit", R.string.error_provider_rate_limit),
            Case("request body too large", "tooLarge", R.string.error_http_too_large),
            Case("prompt is too long", "contextLength", R.string.error_provider_context_length),
            Case("messages: at least one message is required", "emptyMessages", R.string.error_provider_empty_messages),
        )
        for (case in cases) {
            assertEquals(case.message, case.category, netProviderHint(case.message))
            assertEquals(case.message, case.resource, providerHintRes(case.message))
        }
        // Priority is Rust-owned: content risk > key/auth > channel > model >
        // quota > rate > payload > context > empty messages > bad request.
        assertEquals("contentRisk", netProviderHint("Content Exists Risk: invalid api key"))
        assertEquals("unauthorized", netProviderHint("unknown model: invalid api key"))
        assertEquals("providerAuth", netProviderHint("Authentication Fails because quota exceeded"))
        assertEquals("noChannel", netProviderHint("No available channel and model not found"))
        assertEquals("modelNotFound", netProviderHint("model not found: insufficient quota"))
        assertEquals("quota", netProviderHint("quota exceeded and too many requests"))
        assertEquals("rateLimit", netProviderHint("rate limit reached and payload too large"))
        assertEquals("tooLarge", netProviderHint("payload too large and context length exceeded"))
        assertEquals("contextLength", netProviderHint("context length exceeded: invalid_request_error"))
        assertEquals(
            "emptyMessages",
            netProviderHint("invalid_request_error: messages: at least one message is required"),
        )
        assertEquals("badRequest", netProviderHint("purpose: invalid_request_error"))
        assertNull(providerHintRes("Please write a poem about balance"))
        assertNull(netProviderHint("   "))
        assertNull(netProviderHint(null))
    }

    @Test
    fun `ffi retry policy covers the 4xx matrix and fatal vetoes`() {
        val cases: List<Triple<Int?, String?, Boolean>> = listOf(
            Triple(400, "Content Exists Risk", true),
            Triple(422, "deepseek_web_search is unavailable", true),
            Triple(413, "request body too large", true),
            Triple(400, "content moderation rejected", true),
            Triple(400, "server-side tool calls are unavailable", true),
            Triple(400, "tool is not supported", true),
            Triple(400, "unsupported tool", true),
            Triple(400, "file_id is stale", true),
            Triple(400, "files api rejected", true),
            Triple(400, "unsupported image", true),
            Triple(400, "images are not supported", true),
            Triple(400, "file format", true),
            Triple(400, "unsupported file", true),
            Triple(400, "payload too large", true),
            Triple(400, "request body too large", true),
            Triple(400, "request_too_large", true),
            Triple(499, "unsupported tool", true),
            Triple(401, "invalid api key", false),
            Triple(401, "Content Exists Risk", false),
            Triple(403, "Content Exists Risk", false),
            Triple(408, "Content Exists Risk", false),
            Triple(429, "Content Exists Risk", false),
            Triple(500, "Content Exists Risk", false),
            Triple(503, "upstream unavailable", false),
            Triple(399, "unsupported tool", false),
            Triple(600, "unsupported tool", false),
            Triple(null, "Content Exists Risk", false),
            Triple(400, "invalid api key while using unsupported tool", false),
            Triple(400, "Authentication Fails: unsupported image", false),
            Triple(400, "insufficient quota: file format", false),
            Triple(400, "context length exceeded while using file_id", false),
            Triple(400, "unknown model with server-side tool calls", false),
            Triple(413, "too big for us", false),
            Triple(400, null, false),
            Triple(400, "", false),
            Triple(400, "   ", false),
        )
        for ((code, message, expected) in cases) {
            val label = "$code / $message"
            assertEquals(label, expected, netCanRetryWithoutAttachmentsAndTools(code, message))
            assertEquals(label, expected, canRetryWithoutAttachmentsAndTools(code, message))
        }
    }

    @Test
    fun `ffi http error plans select the old httpErrorText branches`() {
        // 401 or invalid-key hint → unauthorized, no raw.
        httpPlan(401, "whatever").let { plan ->
            assertEquals("unauthorized", plan.optText("kind"))
            assertEquals(401, plan.optInt("code"))
            assertNull(plan["raw"])
            assertNull(plan["status"])
            assertNull(plan["provider"])
        }
        httpPlan(400, "invalid api key").let { plan ->
            assertEquals("unauthorized", plan.optText("kind"))
            assertEquals(400, plan.optInt("code"))
        }
        // No provider hint + 400/422 + raw → parameter detail.
        httpPlan(400, "bad request body").let { plan ->
            assertEquals("parameterDetail", plan.optText("kind"))
            assertEquals(400, plan.optInt("code"))
            assertEquals("bad request body", plan.optText("raw"))
            assertEquals("bad request body", plan.optText("rawAbbreviated"))
            assertNull(plan["status"])
            assertNull(plan["provider"])
        }
        httpPlan(422, "bad request body", large = true).let { plan ->
            assertEquals("parameterDetail", plan.optText("kind"))
            assertEquals(422, plan.optInt("code"))
        }
        // Provider hint: badRequest status is omitted; other statuses stay.
        httpPlan(422, "context length exceeded").let { plan ->
            assertEquals("providerHint", plan.optText("kind"))
            assertNull(plan["status"])
            assertEquals("contextLength", plan.optText("provider"))
            assertEquals("context length exceeded", plan.optText("raw"))
        }
        httpPlan(403, "No available channel for model deepseek-flash").let { plan ->
            assertEquals("providerHint", plan.optText("kind"))
            assertEquals("forbidden", plan.optText("status"))
            assertEquals("noChannel", plan.optText("provider"))
            assertEquals("No available channel for model deepseek-flash", plan.optText("raw"))
            assertEquals(
                "No available channel for model deepseek-flash",
                plan.optText("rawAbbreviated"),
            )
        }
        httpPlan(400, "purpose").let { plan ->
            assertEquals("providerHint", plan.optText("kind"))
            assertNull(plan["status"])
            assertEquals("badRequest", plan.optText("provider"))
        }
        // 400/422 without raw → status fallback; unknown status → raw or fallback.
        httpPlan(400, null).let { plan ->
            assertEquals("statusOrRaw", plan.optText("kind"))
            assertEquals("badRequest", plan.optText("status"))
            assertNull(plan["raw"])
        }
        httpPlan(400, "   ").let { plan ->
            assertEquals("statusOrRaw", plan.optText("kind"))
            assertEquals("badRequest", plan.optText("status"))
            assertNull(plan["raw"])
        }
        httpPlan(418, "  teapot  ").let { plan ->
            assertEquals("statusOrRaw", plan.optText("kind"))
            assertNull(plan["status"])
            assertEquals("teapot", plan.optText("raw"))
            assertEquals("teapot", plan.optText("rawAbbreviated"))
        }
        httpPlan(503, null, large = true).let { plan ->
            assertEquals("largeRequest", plan.optText("kind"))
            assertEquals("serverBusy", plan.optText("status"))
            assertNull(plan["raw"])
        }
        httpPlan(500, "upstream broken", large = true).let { plan ->
            assertEquals("largeRequest", plan.optText("kind"))
            assertEquals("serverBusy", plan.optText("status"))
            assertEquals("upstream broken", plan.optText("raw"))
        }
        // A provider hint wins over the large-request wrapper.
        httpPlan(500, "no available channel", large = true).let { plan ->
            assertEquals("providerHint", plan.optText("kind"))
            assertEquals("serverBusy", plan.optText("status"))
            assertEquals("noChannel", plan.optText("provider"))
        }
        // Long raw: full text for equality checks, 300-unit form for display.
        val longRaw = "x".repeat(301)
        httpPlan(400, longRaw).let { plan ->
            assertEquals(longRaw, plan.optText("raw"))
            assertEquals("x".repeat(300) + "…", plan.optText("rawAbbreviated"))
        }
        // Surrogate pair at the cut is never split.
        httpPlan(400, "a".repeat(299) + "\uD83D\uDE00").let { plan ->
            assertEquals("a".repeat(299) + "…", plan.optText("rawAbbreviated"))
        }
    }

    @Test
    fun `ffi server error plans select the old serverErrorText branches`() {
        serverPlan(null).let { plan ->
            assertEquals("network", plan.optText("kind"))
            assertEquals(0, plan.optInt("code"))
            assertNull(plan["raw"])
        }
        serverPlan(" \t\u00A0 ").let { plan ->
            assertEquals("network", plan.optText("kind"))
            assertNull(plan["raw"])
        }
        serverPlan("  odd upstream text  ").let { plan ->
            assertEquals("raw", plan.optText("kind"))
            assertEquals("odd upstream text", plan.optText("raw"))
            assertEquals("odd upstream text", plan.optText("rawAbbreviated"))
        }
        serverPlan("invalid api key").let { plan ->
            assertEquals("unauthorized", plan.optText("kind"))
            assertEquals("invalid api key", plan.optText("raw"))
        }
        serverPlan("No available channel for model deepseek-flash").let { plan ->
            assertEquals("providerHint", plan.optText("kind"))
            assertNull(plan["status"])
            assertEquals("noChannel", plan.optText("provider"))
            assertEquals("No available channel for model deepseek-flash", plan.optText("raw"))
        }
        // Unknown long text stays complete in `raw` (host returns it unchanged).
        val longRaw = "z".repeat(301)
        serverPlan(longRaw).let { plan ->
            assertEquals(longRaw, plan.optText("raw"))
            assertEquals("z".repeat(300) + "…", plan.optText("rawAbbreviated"))
        }
    }

    @Test
    fun `ffi abbreviation composition and raw predicates are the shared rules`() {
        assertEquals("model not found", netAbbreviateProviderMessage("model not found"))
        assertEquals("x".repeat(300) + "…", netAbbreviateProviderMessage("x".repeat(301)))
        assertEquals("a".repeat(299) + "…", netAbbreviateProviderMessage("a".repeat(299) + "\uD83D\uDE00"))
        // Kotlin trimEnd after the cut (NBSP trims, U+0085 does not).
        assertEquals("a".repeat(299) + "…", netAbbreviateProviderMessage("a".repeat(299) + "\u00A0b"))
        assertEquals("a".repeat(299) + "\u0085…", netAbbreviateProviderMessage("a".repeat(299) + "\u0085b"))

        assertEquals(
            "HTTP 401：服务商鉴权失败：请检查 Key（服务端原文：Authentication Fails (governor)）",
            netComposeProviderErrorText(
                "HTTP 401",
                "服务商鉴权失败：请检查 Key",
                "（服务端原文：Authentication Fails (governor)）",
                "：",
            ),
        )
        assertEquals(
            "请求太频繁，请稍后再试",
            netComposeProviderErrorText(
                "请求太频繁，请稍后再试",
                "请求太频繁，请稍后再试",
                null,
                "：",
            ),
        )
        assertEquals(
            "服务商没有这个模型（服务端原文：model not found）",
            netComposeProviderErrorText(
                "   ",
                "服务商没有这个模型",
                "（服务端原文：model not found）",
                "：",
            ),
        )

        assertTrue(netIsRawNetworkError("stream was reset: INTERNAL_ERROR"))
        assertFalse(netIsRawNetworkError("No available channel for model deepseek-flash"))
        assertFalse(netIsRawNetworkError(null))
        assertTrue(netIsCleartextRefusal("CLEARTEXT communication to 127.0.0.1 not permitted by network security policy"))
        assertFalse(netIsCleartextRefusal("stream was reset: INTERNAL_ERROR"))
        assertFalse(netIsCleartextRefusal(null))
        assertTrue(netIsEmptyMessagesRejection("Messages: At Least One Message Is Required"))
        assertFalse(netIsEmptyMessagesRejection("model not found"))
        assertFalse(netIsEmptyMessagesRejection(null))
    }
}
