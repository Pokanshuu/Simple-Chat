package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.net.ReplyBlocks
import com.simplechat.app.net.claudeAdaptiveModel
import com.simplechat.app.net.imageToolDefinition
import com.simplechat.app.net.imageToolInstruction
import com.simplechat.app.net.serverSearchInstruction
import com.simplechat.app.net.anthropic.AnthropicRequest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put



/**
 * 把当前会话装配成 Anthropic 兼容通道的请求体。
 *
 * 与 OpenAI 通道的 `buildRequestMessages` 是**两套**，不是一份带分支的：
 * 两条协议的"消息"根本不是同一个东西 —— 一边是 `role + content`，
 * 另一边是 `role + 块数组`，而且只有后者能带思考签名、工具调用与网页结果。
 *
 * 纯函数，有单测（`AnthropicRequestBuilderTest`）。这一层错了只表现为
 * "模型答非所问 / 搜索不触发 / 400"，从界面上完全看不出是哪一环。
 *
 * 装配规则归 Rust `anthropic_request`：消息/附件块、turn 整理、工具与标题判定、
 * 提醒角色/尾部注记、缓存断点、sampling 预算一次性返回完整请求。这里只做
 * `UiMessage` 输入编码与 `AnthropicRequest` DTO 解码。
 *
 * ### 回传规则（逐条对齐官方协议）
 *
 * | 块 | 历史里回传 | 说明 |
 * |---|---|---|
 * | `text` | ✅ 拼接成一块 | citations 去掉（服务端忽略） |
 * | `thinking` | ❌ | 只有**续写**时保留本轮这一条（含签名） |
 * | `search_result` | ❌ | 历史搜索结果不回传 |
 * | `tool_use(open_page/find_in_page)` | ❌ | 边想边搜的过程不进历史 |
 * | `tool_use(read_link)` + `fetch_result` | ✅ 原样 | 服务端靠 signature 解密恢复网页正文 |
 */

internal fun buildAnthropicRequest(
    model: String,
    systemPrompt: String,
    path: List<UiMessage>,
    searchEnabled: Boolean,
    thinkingEnabled: Boolean,
    requestTitle: Boolean,
    latestReminder: String?,
    maxTokens: Int? = null,
    /** 续写：把这条 assistant 当作末尾前缀发出去，服务端据此接着写。 */
    prefix: UiMessage? = null,
    /**
     * 目标是不是 **DeepSeek 官方**的扩展协议。
     *
     * 同一条协议两边要求不同：`title` / `deepseek_*` 工具 /
     * `latest_reminder` 角色 / `thinking.type=disabled` 只有 DeepSeek 收；
     * 原版 Anthropic（含 Claude 兼容网关）遇到这些是 **400**，而它又强制要求
     * `max_tokens` 与（开启思考时）`budget_tokens`。详见 `AnthropicRequest` 的表格。
     *
     * 由装配层按「服务商 + Base URL」判定（见 `isOfficialDeepSeekEndpoint`）。
     */
    deepSeekExtensions: Boolean = true,
    allowServerTools: Boolean = true,
    includeAttachments: Boolean = true,
    /** 采样参数。原版 Anthropic 在开启思考时不允许设置温度，装配层会置空。 */
    temperature: Double? = null,
    topP: Double? = null,
    reasoningEffort: String? = null,
    outputLimit: Int? = null,
    generateImageTool: Boolean = false,
    /**
     * 是否在最后一条消息上打 `cache_control` 断点（仅原版 Anthropic 官方端点）。
     *
     * DeepSeek 的上下文缓存是自动的，发这个字段没有意义；而 `api.anthropic.com` 必须显式打断点
     * 才会计费成"缓存读"。断点打在稳定历史的末尾：下一轮的前缀（系统 + 工具 + 历史）直接命中，
     * 只有最新一轮问答需要重新 prefill。
     */
    promptCaching: Boolean = false,
    /**
     * 本轮时间上下文注记（docs/43 §53.4.2）。
     *
     * Anthropic 的 messages 不接受 system 角色，因此追加到**最新一条 user 消息**的文本尾部；
     * Rust 装配保证它追加在缓存断点之后，空串时不追加，关闭态请求逐字节不变。
     */
    turnContextNote: String = "",
): AnthropicRequest {
    val adaptive = if (deepSeekExtensions) null else claudeAdaptiveModel(model)
    val request = buildJsonObject {
        put("model", model)
        put("systemPrompt", systemPrompt)
        put("searchEnabled", searchEnabled)
        put("thinkingEnabled", thinkingEnabled)
        put("requestTitle", requestTitle)
        latestReminder?.let { put("latestReminder", it) }
        maxTokens?.let { put("maxTokens", it) }
        prefix?.let { put("prefix", encodeAnthropicRequestMessage(it)) }
        put("deepSeekExtensions", deepSeekExtensions)
        put("allowServerTools", allowServerTools)
        put("includeAttachments", includeAttachments)
        temperature?.let { put("temperature", it) }
        topP?.let { put("topP", it) }
        reasoningEffort?.let { put("reasoningEffort", it) }
        outputLimit?.let { put("outputLimit", it) }
        put("generateImageTool", generateImageTool)
        put("promptCaching", promptCaching)
        put("turnContextNote", turnContextNote)
        put("adaptivePresent", adaptive != null)
        adaptive?.let {
            put("adaptiveAcceptsTemperature", it.acceptsTemperature)
            put("adaptiveExplicitDisplay", it.explicitDisplay)
            put("adaptiveCanDisableThinking", it.canDisableThinking)
        }
        put("path", JsonArray(path.map { encodeAnthropicRequestMessage(it) }))
        put("defaultSystemPrompt", DefaultSystemPrompt)
        put("serverSearchInstruction", serverSearchInstruction)
        put("imageToolInstruction", imageToolInstruction)
        put("imageToolName", imageToolDefinition.name)
        put("imageToolDescription", imageToolDefinition.description)
        put("imageToolSchema", imageToolDefinition.parameters)
    }
    val raw = NativeCore.anthropicRequestPlan(request.toString())
        ?: error("Native anthropic request returned null")
    return apiProfileJson.decodeFromString(raw)
}

private fun encodeAnthropicRequestMessage(message: UiMessage): JsonObject = buildJsonObject {
    put("role", if (message.role == MessageRole.USER) "user" else "assistant")
    put("content", message.content)
    message.model?.let { put("model", it) }
    put("attachments", JsonArray(message.attachments.map {
        apiProfileJson.encodeToJsonElement(Attachment.serializer(), it)
    }))
    put("timeline", ReplyBlocks.encode(message.timeline)
        ?.let { apiProfileJson.parseToJsonElement(it) } ?: JsonArray(emptyList()))
}


/**
 * `system` 在协议里必填且非空，用户又可能一个预设都没配。
 * 此时用一句助手身份说明兜底 —— 与官方 Chat Demo 发给服务端的同一句。
 */

internal const val DefaultSystemPrompt = "该助手为DeepSeek，由深度求索公司创造。"
