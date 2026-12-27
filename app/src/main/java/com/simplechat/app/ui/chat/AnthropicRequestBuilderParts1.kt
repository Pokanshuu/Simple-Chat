package com.simplechat.app.ui.chat

import com.simplechat.app.data.ApiImage
import com.simplechat.app.data.Attachment
import com.simplechat.app.net.DEEPSEEK_FLASH
import com.simplechat.app.net.ReplyBlock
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put


internal val HttpLink = Regex("https?://[^\\s<>]+", RegexOption.IGNORE_CASE)

// 含附件的输入无法从请求体估算；这类会话和长正文交给独立标题流程。
internal fun titleFitsInline(system: String, messages: List<AnthropicMessageParam>): Boolean {
    var remaining = 8_000 - system.length
    for (message in messages) {
        val text = message.content as? JsonPrimitive ?: return false
        remaining -= text.content.length + 32
        if (remaining < 0) return false
    }
    return remaining >= 0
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
    if (!includeAttachments) {
        return AnthropicMessageParam(
            role = AnthropicMessageParam.RoleUser,
            content = JsonPrimitive(message.content),
        )
    }
    val text = bodyText(message)
    /*
     * 只发**有内容**的图片。
     *
     * 落盘附件的 `data` 默认是空的，要靠 `prepareRequestAttachments` 读回；
     * 万一某条路径漏了这一步，这里必须把空图挡掉 —— 空 base64 发上去，
     * 服务端只会回 `unsupported image`，而且整个会话每轮都会失败。
     * 少一张图 < 整个会话发不出去。
     */
    val images = message.attachments.filter { it.isImage && it.data.isNotBlank() }
    val files = message.attachments.filter { !it.fileId.isNullOrBlank() }
    if (images.isEmpty() && files.isEmpty()) {
        return AnthropicMessageParam(
            role = AnthropicMessageParam.RoleUser,
            content = JsonPrimitive(text),
        )
    }
    return AnthropicMessageParam(
        role = AnthropicMessageParam.RoleUser,
        content = buildJsonArray {
            files.forEach { file -> addJsonObject {
                put("type", if (file.remoteImage) "image" else "document")
                put("source", buildJsonObject { put("type", "file"); put("file_id", file.fileId) })
            } }
            // 先图后文：块数组是有序的，图片放在问题前面才符合"这是我看的资料"的语序
            images.forEach { image ->
                addJsonObject {
                    put("type", "image")
                    put(
                        "source",
                        buildJsonObject {
                            put("type", "base64")
                            // 协议 enum 只认四个值（见 ApiImage.legalMediaType）
                            put("media_type", ApiImage.legalMediaType(image.mime))
                            put("data", image.data)
                        },
                    )
                }
            }
            if (text.isNotBlank()) {
                addJsonObject {
                    put("type", "text")
                    put("text", text)
                }
            }
        },
    )
}

/** 正文 + 文本附件拼成的一段话（附件用定界块，模型才分得清哪段是资料）。 */
internal fun bodyText(message: UiMessage): String {
    val textFiles = message.attachments.filter { it.kind == Attachment.Kind.TEXT && it.fileId == null }
    if (textFiles.isEmpty()) return message.content
    return buildString {
        append(message.content)
        textFiles.forEach { file ->
            if (isNotEmpty()) appendLine()
            appendLine()
            append(file.toPromptBlock())
        }
    }.trim()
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
    // 没有时间线（OpenAI 通道写的、或升级前的老消息）→ 就一段正文
    if (message.timeline.isEmpty()) {
        return listOfNotNull(textBlock(message.content))
    }
    if (!deepSeekBlocks) {
        return listOfNotNull(textBlock(message.content))
    }

    val out = mutableListOf<JsonElement>()
    // 缺少有效签名的读链接：调用与结果都不回传，否则服务端解不开
    val unsigned = message.timeline
        .filterIsInstance<ReplyBlock.FetchResult>()
        .filter { it.kind == ReadLinkKind && !it.failed && it.signature.isNullOrBlank() }
        .map { it.toolUseId }
        .toSet()

    val buffer = StringBuilder()
    fun flush() {
        textBlock(buffer.toString())?.let { out += it }
        buffer.clear()
    }

    message.timeline.forEach { block ->
        when (block) {
            is ReplyBlock.Text -> buffer.append(block.text)

            is ReplyBlock.Thinking -> {
                // 沿用自旧回复的思考只用于本地展示，不属于本轮 assistant 输出；连同旧签名都不回传。
                if (block.inherited) return@forEach
                if (!keepThinking) return@forEach
                // 空白思考不改变续写位置，也不该把两段正文隔开
                if (block.thinking.isBlank()) return@forEach
                flush()
                out += buildJsonObject {
                    put("type", "thinking")
                    put("thinking", block.thinking)
                    put("signature", block.signature.orEmpty())
                }
            }

            is ReplyBlock.ToolUse -> {
                if (block.kind != ReadLinkKind || block.id in unsigned) return@forEach
                flush()
                out += buildJsonObject {
                    put("type", "server_tool_use")
                    put("id", block.id)
                    put("name", block.name)
                    put("kind", block.kind)
                    put(
                        "input",
                        buildJsonObject {
                            put("action", block.action)
                            put("url", block.url)
                        },
                    )
                }
            }

            is ReplyBlock.FetchResult -> {
                if (block.kind != ReadLinkKind || block.toolUseId in unsigned) return@forEach
                flush()
                out += buildJsonObject {
                    put("type", "web_fetch_tool_result")
                    put("tool_use_id", block.toolUseId)
                    put("kind", block.kind)
                    block.signature?.let { put("signature", it) }
                    put("content", fetchContent(block))
                }
            }

            // 搜索结果不回传
            is ReplyBlock.SearchResult -> Unit
        }
    }
    flush()
    return out
}

internal fun fetchContent(block: ReplyBlock.FetchResult): JsonElement = buildJsonObject {
    if (block.failed) {
        put("type", "web_fetch_tool_result_error")
        put("error_code", "unavailable")
        return@buildJsonObject
    }
    put("type", "web_fetch_result")
    put("url", block.url)
    put("title", block.title)
    put("published_at", block.publishedAt)
    put(
        "content",
        buildJsonObject {
            put("type", "document")
            put("title", block.title)
            // 页面正文是加密下发的，客户端只回传签名；这里只能是空串
            put(
                "source",
                buildJsonObject {
                    put("type", "text")
                    put("media_type", "text/plain")
                    put("data", "")
                },
            )
        },
    )
}

internal fun textBlock(text: String): JsonElement? {
    if (text.isEmpty()) return null
    return buildJsonObject {
        put("type", "text")
        put("text", text)
    }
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
/** `cache_control` 断点载荷（Anthropic 提示词缓存）。 */
internal val EphemeralCacheControl: JsonObject = buildJsonObject { put("type", "ephemeral") }

/**
 * 在稳定历史的末尾打断点，让服务端下一轮能复用整段前缀。
 *
 * 纯文本内容转成单块数组（协议里 `cache_control` 只能挂在内容块上）；
 * 块数组则挂在最后一块上。易变的尾部指令（`withTrailingTurnNote` 追加的那段）在断点之后，
 * 因此不会被缓存，也不会让断点失效。
 */
internal fun withCacheBreakpoint(content: JsonElement): JsonElement = when (content) {
    is JsonArray -> JsonArray(content.mapIndexed { index, block ->
        if (index != content.lastIndex) block
        else (block as? JsonObject)?.let { JsonObject(it + ("cache_control" to EphemeralCacheControl)) } ?: block
    })
    is JsonPrimitive -> JsonArray(listOf(buildJsonObject {
        put("type", "text")
        put("text", content.contentOrNull.orEmpty())
        put("cache_control", EphemeralCacheControl)
    }))
    else -> content
}

internal fun sanitizeTurns(messages: List<AnthropicMessageParam>): List<AnthropicMessageParam> {    val out = ArrayList<AnthropicMessageParam>(messages.size)
    for (message in messages) {
        if (message.role == AnthropicMessageParam.RoleReminder) {
            out += message
            continue
        }
        if (isBlankContent(message.content)) continue
        val last = out.lastOrNull()
        if (last != null && last.role == message.role && last.role != AnthropicMessageParam.RoleReminder) {
            out[out.lastIndex] = AnthropicMessageParam(
                role = message.role,
                content = mergeContent(last.content, message.content),
            )
        } else {
            out += message
        }
    }
    /*
     * 提醒角色还有一条硬约束：**后面必须紧跟一条 user**。
     * 上面丢空消息之后，提醒可能落到末尾、或落到一条 assistant 前面 —— 都是 400。
     */
    val kept = out.filterIndexed { index, message ->
        message.role != AnthropicMessageParam.RoleReminder ||
            out.getOrNull(index + 1)?.role == AnthropicMessageParam.RoleUser
    }
    // 第一条必须是 user：导入数据 / 删过消息的历史可能以 assistant 开头
    return kept.dropWhile { it.role == AnthropicMessageParam.RoleAssistant }
}

/** 这条消息有没有可发的内容（空字符串 / 空白文本块 / 空数组都算没有）。 */
internal fun isBlankContent(content: JsonElement): Boolean = when (content) {
    is JsonArray -> content.isEmpty() || content.all { block ->
        val obj = block as? JsonObject ?: return@all false
        val type = (obj["type"] as? JsonPrimitive)?.contentOrNull
        type == "text" && (obj["text"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank()
    }

    is JsonPrimitive -> !content.isString || content.content.isBlank()
    else -> true
}

/** 合并两条同角色消息的 content。 */
internal fun mergeContent(first: JsonElement, second: JsonElement): JsonElement {
    fun JsonElement.asBlocks(): JsonArray = when (this) {
        is JsonArray -> this
        else -> buildJsonArray {
            addJsonObject {
                put("type", "text")
                put("text", (this@asBlocks as? JsonPrimitive)?.contentOrNull.orEmpty())
            }
        }
    }

    if (first is JsonPrimitive && first.isString && second is JsonPrimitive && second.isString) {
        // 两条纯文本消息：空行连接，模型能看出这是两次输入
        val text = listOf(first.content, second.content)
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
        return JsonPrimitive(text)
    }
    return JsonArray(first.asBlocks() + second.asBlocks())
}
