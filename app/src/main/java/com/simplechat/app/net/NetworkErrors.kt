package com.simplechat.app.net

import androidx.annotation.StringRes
import com.simplechat.app.R
import com.simplechat.app.data.Res
import com.simplechat.app.data.apiProfileJson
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
import javax.net.ssl.SSLException
import kotlinx.serialization.Serializable

/**
 * 网络异常 / HTTP 状态码 → **用户能懂、也知道下一步做什么**的一句话。
 *
 * ### 职责边界（P1-2，见 docs/ERROR-POLICY.md）
 *
 * **Rust `chat-core::error_rules` 是共享规则的唯一来源**（经 `net_policy` FFI）：
 * - HTTP 状态码 → 类别（[httpStatusRes] 用的 `netHttpStatusCategory`）；
 * - 服务商原文关键词表与优先级 → 类别（[providerHintRes] 用的 `netProviderHint`）；
 * - 4xx/关键词 → 是否可「去附件/去工具再试」（[canRetryWithoutAttachmentsAndTools]）；
 * - 空消息拒绝 / 明文拒绝 / 旧版英文网络原文识别；
 * - 300 UTF-16 单元截断与省略号、提示合并去重；
 * - `httpErrorText` / `serverErrorText` 的分支决策（返回 JSON 计划）。
 *
 * **宿主（本文件）只保留**：
 * - 异常类型 → 类别（`UnknownHostException` / 超时 / SSL / 通用 `IOException`；
 *   明文拒绝的消息判定仍来自 Rust），因为异常类型是 JVM 侧事实；
 * - 类别 → 当前语言资源 ID（`@StringRes`），以及按类别取文案；
 * - 用当前语言文案渲染 Rust 计划（例如「原文与已本地化的状态/服务商提示完全相同
 *   就不再重复」这一比较必须在拿到本地化文本后进行）；
 * - 异常原文进日志、`Res.get` 落成文字。
 *
 * 这里**没有**关键词表、4xx 表或重试规则的 Kotlin 副本；Rust 的决策表与
 * 单测在 `crates/chat-core/src/error_rules.rs`，FFI 契约在
 * `crates/chat-core-ffi/src/net_policy.rs`。
 *
 * ### 原则
 *
 * 1. 已知的失败类型 → 一句**说清怎么办**的中文（[networkFailureRes] / [httpStatusRes]）；
 * 2. 服务端自己报的原因（`No available channel for model ...`、`Authentication Fails` 等）
 *    → 先按关键字翻成人话（[providerHintRes]），原文仍收进括号，诊断信息不丢；
 * 3. 都认不出来 → 原文或带状态码的兜底句，至少让人知道是哪一层出的问题；
 * 4. 原始异常文本一律进日志，不丢弃 —— 排查时还要靠它。
 */
@StringRes
internal fun networkFailureRes(error: Throwable): Int = when (error) {
    is UnknownHostException -> R.string.error_network_offline
    is SocketTimeoutException -> R.string.error_network_timeout
    // OkHttp 对"读超时 / 连接被对端关掉"统一抛 InterruptedIOException
    is InterruptedIOException -> R.string.error_network_timeout
    is SSLException -> R.string.error_network_insecure
    /*
     * 明文被系统拦下（issue #17）：`CLEARTEXT communication to <host> not permitted
     * by network security policy`。这类失败**一个字节都没发出去**，与"网络抖动"
     * 完全不是一回事；重试多少次都一样，所以必须说清是地址的 scheme 问题。
     *
     * 清单里已通过 `network_security_config` 放行（端点由用户自填，见该文件注释）；
     * 这里留着是为了设备策略再次收紧时不再把用户指去"重试"。
     */
    is IOException -> if (isCleartextRefusal(error.message)) {
        R.string.error_network_cleartext
    } else {
        // 包括 `stream was reset: INTERNAL_ERROR`：HTTP/2 流被服务端/中间层重置
        R.string.error_network_interrupted
    }
    else -> R.string.error_network
}

/**
 * OkHttp 的明文拒绝文案：`CLEARTEXT communication ... not permitted ...`。
 *
 * 纯字符串判定在 Rust（`error_rules::is_cleartext_refusal`，大小写不敏感、
 * `"cleartext"` + `"not permitted"` 两个子串）；这里只是 FFI 薄适配。
 */
internal fun isCleartextRefusal(message: String?): Boolean = netIsCleartextRefusal(message)

/** 类别 → 资源 ID；状态码 → 类别的关键词表在 Rust `error_rules::http_status_category`。 */
@StringRes
private fun httpStatusResForCategory(category: String): Int? = when (category) {
    "badRequest" -> R.string.error_http_bad_request
    "timeout" -> R.string.error_network_timeout
    "unsupportedFile" -> R.string.service_file_format
    "fileExpired" -> R.string.service_file_expired
    "unauthorized" -> R.string.error_http_unauthorized
    "paymentRequired" -> R.string.error_http_payment_required
    "forbidden" -> R.string.error_http_forbidden
    "notFound" -> R.string.error_http_not_found
    "tooLarge" -> R.string.error_http_too_large
    "rateLimited" -> R.string.error_http_rate_limited
    "serverBusy" -> R.string.error_server_busy
    else -> null
}

/** 常见的 HTTP 状态码给一句人话；没覆盖到返回 null（交给服务端文案 / 兜底句）。 */
@StringRes
internal fun httpStatusRes(code: Int): Int? =
    netHttpStatusCategory(code)?.let(::httpStatusResForCategory)

/**
 * 服务商（OpenCode Zen / 自建中转等上游）在响应体里自报的失败原因 → 一句「下一步做什么」。
 *
 * 关键词表、大小写/trim 规则与优先级（内容风险 > DeepSeek 功能不可用 > 文件 >
 * 参数 > 鉴权 > 通道 > 模型 > 额度 > 限流 > 体积 > 上下文 > 空消息 > 通用 400）
 * 全部在 Rust `error_rules::provider_hint`；这里只把类别映射成资源 ID。
 *
 * 原文上屏等于让用户对着英文猜；所以先按关键字翻成人话，原文再由 [httpErrorText]
 * 收进括号里留给排查。
 */
@StringRes
private fun providerHintResForCategory(category: String): Int? = when (category) {
    "contentRisk" -> R.string.error_provider_content_risk
    "deepseekFlashFeature" -> R.string.error_deepseek_flash_feature
    "fileExpired" -> R.string.service_file_expired
    "fileFormat" -> R.string.service_file_format
    "badRequest" -> R.string.error_http_bad_request
    "unauthorized" -> R.string.error_http_unauthorized
    "providerAuth" -> R.string.error_provider_auth
    "noChannel" -> R.string.error_provider_no_channel
    "modelNotFound" -> R.string.error_provider_model_not_found
    "quota" -> R.string.error_provider_quota
    "rateLimit" -> R.string.error_provider_rate_limit
    "tooLarge" -> R.string.error_http_too_large
    "contextLength" -> R.string.error_provider_context_length
    "emptyMessages" -> R.string.error_provider_empty_messages
    else -> null
}

/** 服务商原文 → 资源 ID；关键词表在 Rust `error_rules::provider_hint`。 */
@StringRes
internal fun providerHintRes(serverMessage: String?): Int? =
    netProviderHint(serverMessage)?.let(::providerHintResForCategory)

/**
 * Retry only request-content/tool incompatibilities, never credentials,
 * configuration, or transport errors.
 *
 * Rust `error_rules::can_retry_without_attachments_and_tools` owns the 4xx
 * gate, fatal-keyword vetoes and optional-feature list; this is a thin FFI
 * adapter.
 */
internal fun canRetryWithoutAttachmentsAndTools(code: Int?, serverMessage: String?): Boolean =
    netCanRetryWithoutAttachmentsAndTools(code, serverMessage)

/** 空消息拒绝判定在 Rust `error_rules::is_empty_messages_rejection`。 */
internal fun isEmptyMessagesRejection(message: String?): Boolean =
    netIsEmptyMessagesRejection(message)

/** `httpErrorText` / `serverErrorText` 的 Rust 计划（字段见 `error_rules::ErrorTextPlan`）。 */
@Serializable
private data class ErrorTextPlan(
    val kind: String,
    val code: Int = 0,
    val status: String? = null,
    val provider: String? = null,
    val raw: String? = null,
    val rawAbbreviated: String? = null,
)

private fun decodeErrorTextPlan(raw: String): ErrorTextPlan =
    apiProfileJson.decodeFromString(ErrorTextPlan.serializer(), raw)

/**
 * HTTP 失败最终给用户的那句话。
 *
 * 分支选择（401/鉴权、400/422 参数详情、服务商提示、状态码/原文兜底、长请求包裹）
 * 全在 Rust `error_rules::http_error_plan`；本函数只按计划取当前语言文案：
 *
 * 1. 认得上游原因时三段（去重后拼接）：状态码提示 + 服务商提示 + 括号里的原文；
 * 2. 映射到 `unauthorized` / `parameterDetail` 时使用对应模板；
 * 3. 认不出任何模式时保持原行为：状态码提示 → 服务端原文 → 带状态码的兜底句。
 *
 * 「原文与提示文字完全一样就不再重复」用的是**本地化之后**的提示文本，所以
 * 这一步必须在宿主比较；截断后的原文（`rawAbbreviated`）与完整原文（`raw`）
 * 都由 Rust 计划给出。
 */
internal fun httpErrorText(code: Int, serverMessage: String?, largeRequest: Boolean = false): String {
    val plan = decodeErrorTextPlan(netHttpErrorPlan(code, serverMessage, largeRequest))
    return when (plan.kind) {
        "unauthorized" -> Res.get(R.string.error_http_unauthorized)
        "parameterDetail" ->
            Res.get(R.string.error_parameter_detail, code, plan.rawAbbreviated.orEmpty()) + " " +
                Res.get(R.string.error_http_bad_request)
        "providerHint" -> {
            val statusHint = plan.status?.let(::httpStatusResForCategory)?.let { Res.get(it) }
            val providerHint = plan.provider?.let(::providerHintResForCategory)?.let { Res.get(it) }
            if (providerHint == null) {
                // Unreachable for a well-formed plan; keep the old raw fallback rather than crash.
                plan.raw ?: Res.get(R.string.error_http_status, code)
            } else {
                val rawDetail = plan.raw
                    ?.takeIf { it != statusHint && it != providerHint }
                    ?.let { Res.get(R.string.error_provider_raw, plan.rawAbbreviated.orEmpty()) }
                composeProviderErrorText(
                    statusHint = statusHint,
                    providerHint = providerHint,
                    rawDetail = rawDetail,
                    separator = Res.get(R.string.error_provider_separator),
                )
            }
        }
        "largeRequest" -> {
            val inner = plan.status?.let(::httpStatusResForCategory)?.let { Res.get(it) }
                ?: plan.raw
                ?: Res.get(R.string.error_http_status, code)
            Res.get(R.string.error_large_request_interrupted, inner)
        }
        "statusOrRaw" ->
            plan.status?.let(::httpStatusResForCategory)?.let { Res.get(it) }
                ?: plan.raw
                ?: Res.get(R.string.error_http_status, code)
        else -> Res.get(R.string.error_http_status, code)
    }
}

/**
 * 拼接逻辑本身不碰 Android 资源，拆出来给 JVM 单测用。
 *
 * 规则在 Rust `error_rules::compose_provider_error_text`（非空提示去重后用
 * `separator` 连接，`rawDetail` 直接追加、不再加分隔符）；本函数是 FFI 薄适配。
 * [httpErrorText] 要 `Res.get` 取当前语言文案，纯 JVM 单测没有 Resources
 * （见 `data/AppText.kt` 的说明），所以资源之外的两块（拼接 / 截断）单独钉住。
 */
internal fun composeProviderErrorText(
    statusHint: String?,
    providerHint: String,
    rawDetail: String?,
    separator: String,
): String = netComposeProviderErrorText(statusHint, providerHint, rawDetail, separator)

/**
 * 服务端原文超过 300 字符就截断并加省略号；别把代理对（emoji）截成半个。
 *
 * 规则在 Rust `error_rules::abbreviate_provider_message`（UTF-16 单元计数、
 * 高代理位回退、Kotlin `trimEnd()`）。
 */
internal fun abbreviateProviderMessage(message: String): String =
    netAbbreviateProviderMessage(message)

/**
 * 流内错误（服务端在 SSE 里直接给的错误对象）→ 人话。
 *
 * 与 [httpErrorText] 的区别：这里**没有 HTTP 状态码**可用，只有服务端原文。
 * 分支决策（空白 → 网络错误；认不出 → 原样；无效 Key → 鉴权；否则服务商提示 +
 * 原文）在 Rust `error_rules::server_error_plan`；本函数只取资源并拼接。
 */
internal fun serverErrorText(serverMessage: String?): String {
    val plan = decodeErrorTextPlan(netServerErrorPlan(serverMessage))
    return when (plan.kind) {
        "network" -> Res.get(R.string.error_network)
        "raw" -> plan.raw.orEmpty()
        "unauthorized" -> Res.get(R.string.error_http_unauthorized)
        "providerHint" -> {
            val providerHint = plan.provider?.let(::providerHintResForCategory)?.let { Res.get(it) }
            if (providerHint == null) {
                plan.raw.orEmpty()
            } else {
                composeProviderErrorText(
                    statusHint = null,
                    providerHint = providerHint,
                    rawDetail = Res.get(R.string.error_provider_raw, plan.rawAbbreviated.orEmpty()),
                    separator = Res.get(R.string.error_provider_separator),
                )
            }
        }
        else -> plan.raw.orEmpty()
    }
}

/**
 * 这段文字像不像**系统/网络层抛出的英文原文**。
 *
 * 用途只有一个：旧版本把异常 `message` 原样落库了，历史消息读回来时据此翻成人话
 * （见 `data.storedErrorText`）。判断在 Rust `error_rules::is_raw_network_error`，
 * 这里只是 FFI 薄适配。
 */
internal fun isRawNetworkError(text: String?): Boolean = netIsRawNetworkError(text)

/** 网络异常落成文字（供流式客户端在 `catch (IOException)` 里用）。 */
internal fun Throwable.networkText(largeRequestBeforeResponse: Boolean = false, receivedHeaders: Boolean = false): String {
    val hint = Res.get(networkFailureRes(this))
    return if (needsLargeRequestHint(this, largeRequestBeforeResponse)) {
        Res.get(if (receivedHeaders) R.string.error_large_stream_before_reply else R.string.error_large_send_before_reply)
    } else hint
}

/**
 * 「长请求在收到响应前断开」的额外提示只适用于普通传输中断：
 * 需要是 `IOException` 且不是 DNS / TLS / 连接被拒（那三类有各自的文案）。
 * 这是 JVM 异常类型判断，留宿主。
 */
internal fun needsLargeRequestHint(error: Throwable, largeRequestBeforeResponse: Boolean): Boolean =
    largeRequestBeforeResponse && error is IOException &&
        error !is UnknownHostException && error !is SSLException && error !is java.net.ConnectException
