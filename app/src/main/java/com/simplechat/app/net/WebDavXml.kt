package com.simplechat.app.net

import com.simplechat.app.data.apiProfileJson
import com.simplechat.core.davJoinPath
import com.simplechat.core.davNormalizeEtag
import com.simplechat.core.davNormalizePath
import com.simplechat.core.davParseHttpDate
import com.simplechat.core.davParseMultistatus
import com.simplechat.core.davRelativePath
import com.simplechat.core.davShardFileName as nativeDavShardFileName
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * WebDAV 协议里的纯规则（docs/40 §50.8.1）。
 *
 * PROPFIND 解析、远端路径/ETag/HTTP 日期归 Rust `webdav_rules`；
 * 这里保留 DTO、异常与 UniFFI 适配。协议细节错在这里只会表现为"同步莫名其妙不生效"。
 */
internal data class DavEntry(
    /** 相对同步根目录的路径（不含前导 `/`）。 */
    val path: String,
    /** 归一化后的 ETag；服务器没给或格式不认识时为 null。 */
    val etag: String?,
    val isDirectory: Boolean,
    val size: Long,
    val lastModifiedMillis: Long?,
)

/** XML 解析失败（服务器返回错误页 / 非 WebDAV 服务）。 */
internal class DavParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * 解析 WebDAV `multistatus`：不依赖命名空间前缀，按 local name 找响应/属性，
 * 仅保留查询目录下的条目；目录自身与父目录项被跳过。
 */
internal fun parseDavMultistatus(xml: String, basePath: String): List<DavEntry> {
    if (xml.isBlank()) throw DavParseException("empty response")
    val raw = davParseMultistatus(xml, basePath)
        ?: throw DavParseException("invalid multistatus xml")
    return apiProfileJson.parseToJsonElement(raw).jsonArray.map { element ->
        val value = element.jsonObject
        DavEntry(
            path = value.getValue("path").jsonPrimitive.content,
            etag = value["etag"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content,
            isDirectory = value.getValue("isDirectory").jsonPrimitive.boolean,
            size = value.getValue("size").jsonPrimitive.long,
            lastModifiedMillis = value["lastModifiedMillis"]
                ?.takeIf { it !is JsonNull }?.jsonPrimitive?.long,
        )
    }
}

/** 把 href（绝对 URL / `/SimpleChat/x` / 已编码路径）换算成相对 basePath 的路径；不在 base 下返回 null。 */
internal fun relativeDavPath(href: String, basePath: String): String? =
    davRelativePath(href, basePath)

/** 归一化远端路径：剥协议/主机、合并连续 `/`、去首尾 `/`。 */
internal fun normalizeDavPath(raw: String): String = davNormalizePath(raw)

/** 拼远端路径：每段去首尾 `/` 后拼接（首段可能是绝对 URL）。 */
internal fun joinDavPath(vararg segments: String): String =
    davJoinPath(segments.toList())

/** 归一化 ETag：去弱校验前缀与双引号、统一小写；空值返回 null。 */
internal fun normalizeDavEtag(raw: String?): String? = raw?.let { davNormalizeEtag(it) }

/** 会话 id → SHA-256 十六进制 `.json` 文件名。 */
internal fun davShardFileName(conversationId: String): String =
    nativeDavShardFileName(conversationId)

/** HTTP 日期（RFC 1123，GMT/UTC）→ epoch 毫秒；解析失败返回 null。 */
internal fun parseHttpDateMillis(raw: String): Long? = davParseHttpDate(raw)
