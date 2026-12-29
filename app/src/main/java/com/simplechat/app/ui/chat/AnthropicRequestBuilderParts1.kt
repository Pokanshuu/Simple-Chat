package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.net.DEEPSEEK_FLASH
import com.simplechat.app.net.ReplyBlocks
import com.simplechat.app.net.imageToolDefinition
import com.simplechat.app.net.imageToolInstruction
import com.simplechat.app.net.serverSearchInstruction
import com.simplechat.app.net.withTrailingTurnNote
import com.simplechat.app.net.anthropic.AnthropicMessageParam
import com.simplechat.app.net.anthropic.AnthropicRequestDefaults
import com.simplechat.app.net.anthropic.AnthropicRequest
import com.simplechat.app.net.anthropic.AnthropicThinking
import com.simplechat.app.net.anthropic.AnthropicTitle
import com.simplechat.app.net.anthropic.AnthropicTool
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put


internal val HttpLink = Regex("https?://[^\\s<>]+", RegexOption.IGNORE_CASE)

// 含附件的输入无法从请求体估算；这类会话和长正文交给独立标题流程。
internal fun titleFitsInline(system: String, messages: List<AnthropicMessageParam>): Boolean {
    val request = buildJsonObject {
        put("op", "titleFitsInline")
        put("system", system)
        put("contents", JsonArray(messages.map { it.content }))
    }
    return anthropicContentCall(request).getValue("fits").jsonPrimitive.boolean
}

/**
 * 一条 user 消息的 `content`。
 *
 * 三种形态，按"能简单就简单"排（与 OpenAI 通道的 `userContent` 同一条原则）：
 *
 * | 附件 | content |
 * |---|---|
 * | 无 | 纯字符串 |
 * | 只有文本文件 | 纯字符串（附件按定界块拼进正文） |
 * | 有图片 | 块数组：先图后文 |
 *
 * 图片走 `source.type = base64`（不是 OpenAI 的 `image_url` + data URL）：
 * 这是 Anthropic 协议的写法，也是本项目不引入 Files API 上传链路时唯一的选择。
 */
internal fun userParam(message: UiMessage, includeAttachments: Boolean = true): AnthropicMessageParam {
    val request = buildJsonObject {
        put("op", "userParam")
        put("includeAttachments", includeAttachments)
        put("content", message.content)
        put(
            "attachments",
            JsonArray(message.attachments.map { apiProfileJson.encodeToJsonElement(Attachment.serializer(), it) }),
        )
    }
    val raw = NativeCore.anthropicContentPlan(request.toString())
        ?: error("Native anthropic content returned null")
    return apiProfileJson.decodeFromString(raw)
}

/** 块数组里至少得有一块真内容，否则不发出这条消息。 */
internal fun isSendable(blocks: List<JsonElement>): Boolean = blocks.isNotEmpty()

/**
 * 一条 assistant 消息的块数组。
 *
 * [keepThinking] 只对**续写前缀**为 true：官方协议要求历史轮次的思考不回传
 * （回了既浪费 token，也可能让服务端把旧思考当成新前缀），而本轮续写必须带上
 * 思考与其签名，否则服务端没有可续的上下文。
 *
 * 文本块在遇到"要发出去的非文本块"时才切分 —— 被丢弃的搜索块不应该把
 * 两段连续正文切成两块。
 */
internal fun assistantContent(
    message: UiMessage,
    keepThinking: Boolean = false,
    /**
     * 是否允许回传 DeepSeek 扩展块（思考签名 / server_tool_use / web_fetch_tool_result）。
     *
     * 原版 Anthropic 不认识这些块（签名也不是它签的），回传只会 400；
     * 对原版目标一律退化成"一段正文"。
     */
    deepSeekBlocks: Boolean = true,
): List<JsonElement> {
    val timeline = ReplyBlocks.encode(message.timeline)
        ?.let { apiProfileJson.parseToJsonElement(it) }
        ?: JsonArray(emptyList())
    val request = buildJsonObject {
        put("op", "assistantContent")
        put("content", message.content)
        put("timeline", timeline)
        put("keepThinking", keepThinking)
        put("deepSeekBlocks", deepSeekBlocks)
    }
    val raw = NativeCore.anthropicContentPlan(request.toString())
        ?: error("Native anthropic content returned null")
    return apiProfileJson.parseToJsonElement(raw).jsonArray
}

internal fun textBlock(text: String): JsonElement? {
    val request = buildJsonObject {
        put("op", "textBlock")
        put("text", text)
    }
    val raw = NativeCore.anthropicContentPlan(request.toString())
        ?: error("Native anthropic content returned null")
    if (raw == "null") return null
    return apiProfileJson.parseToJsonElement(raw)
}

/** 读链接的 kind 字面值。集中一处，免得散落各处的字符串拼错还查不出来。 */
internal const val ReadLinkKind = "read_link"

// ══════════════════════════════════════════════════════════
//  消息序列整理（跨端点兼容）
// ══════════════════════════════════════════════════════════

/**
 * 把消息序列整理成原版 Anthropic 接受的形状：
 *
 * - 空消息丢掉（空白正文 / 空块数组都会 400）；
 * - **同角色相邻两条合并**（正文用空行连接，块数组则拼起来）；
 * - 开头的 `assistant` 丢掉（第一条必须是 user）；
 * - `latest_reminder` 是扩展角色，原样保留 —— 但**只在它后面紧跟 user 时**保留：
 *   服务端会硬校验这一条（`a 'latest_reminder' message must be immediately followed
 *   by a 'user' message`），合并 / 丢空消息之后落单的提醒宁可丢掉，也不能发出去换 400。
 *
 * 纯函数，有单测。只影响请求，不碰本地数据。
 */
/**
 * 在稳定历史的末尾打断点，让服务端下一轮能复用整段前缀。
 *
 * 纯文本内容转成单块数组（协议里 `cache_control` 只能挂在内容块上）；
 * 块数组则挂在最后一块上。易变的尾部指令（`withTrailingTurnNote` 追加的那段）在断点之后，
 * 因此不会被缓存，也不会让断点失效。
 */
internal fun withCacheBreakpoint(content: JsonElement): JsonElement {
    val request = buildJsonObject {
        put("op", "withCacheBreakpoint")
        put("value", content)
    }
    val raw = NativeCore.anthropicContentPlan(request.toString())
        ?: error("Native anthropic content returned null")
    return apiProfileJson.parseToJsonElement(raw)
}

internal fun sanitizeTurns(messages: List<AnthropicMessageParam>): List<AnthropicMessageParam> {
    if (messages.isEmpty()) return emptyList()
    val request = buildJsonObject {
        put("op", "sanitizeTurns")
        put(
            "messages",
            JsonArray(messages.map { message ->
                buildJsonObject {
                    put("role", message.role)
                    put("content", message.content)
                }
            }),
        )
    }
    val raw = NativeCore.anthropicTurnsPlan(request.toString())
        ?: error("Native anthropic turns returned null")
    return apiProfileJson.decodeFromString(raw)
}

private fun anthropicContentCall(request: JsonObject): JsonObject {
    val raw = NativeCore.anthropicContentPlan(request.toString())
        ?: error("Native anthropic content returned null")
    return apiProfileJson.parseToJsonElement(raw).jsonObject
}
