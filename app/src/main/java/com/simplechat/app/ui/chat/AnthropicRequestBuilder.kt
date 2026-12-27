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
     * Anthropic 的 messages 不接受 system 角色，因此追加到**最新一条 user 消息**
     * 的文本尾部；调用点必须在 [withCacheBreakpoint] 之后追加，否则这段每轮变化的
     * 文本会被写进缓存断点里。空串时不追加，保证关闭态请求逐字节不变。
     */
    turnContextNote: String = "",
): AnthropicRequest {
    val flashExtensions = deepSeekExtensions && allowServerTools && model == DEEPSEEK_FLASH
    val messages = mutableListOf<AnthropicMessageParam>()

    path.forEach { message ->
        if (message.role == MessageRole.USER) {
            messages += userParam(message, includeAttachments)
        } else {
            val content = assistantContent(
                message,
                keepThinking = deepSeekExtensions && thinkingEnabled,
                deepSeekBlocks = flashExtensions && (message.model == null || message.model == model),
            )
            // 一条既没正文也没工具痕迹的 assistant 发出去就是空块，服务端会 400
            if (isSendable(content)) {
                messages += AnthropicMessageParam(
                    role = AnthropicMessageParam.RoleAssistant,
                    content = JsonArray(content),
                )
            }
        }
    }

    prefix?.let { tail ->
        val content = assistantContent(
            tail,
            keepThinking = deepSeekExtensions && thinkingEnabled,
            deepSeekBlocks = flashExtensions && (tail.model == null || tail.model == model),
        )
        if (isSendable(content)) {
            messages += AnthropicMessageParam(
                role = AnthropicMessageParam.RoleAssistant,
                content = JsonArray(content),
            )
        }
    }

    /*
     * 原版 Anthropic 的硬约束（DeepSeek 扩展不适用）：
     * - `max_tokens` 必填；
     * - 开启思考时 `thinking.budget_tokens` 必填（≥1024）且**必须小于** `max_tokens`；
     * - 开启思考时 `temperature` 只能为 1（干脆不发）。
     */
    var effectiveMaxTokens = if (deepSeekExtensions) {
        maxTokens?.takeIf { it > 0 }
    } else {
        maxTokens?.takeIf { it > 0 } ?: AnthropicRequestDefaults.MaxTokens
    }
    effectiveMaxTokens = effectiveMaxTokens?.let { minOf(it, outputLimit ?: it) }
    val claudeAdaptive = if (deepSeekExtensions) null else com.simplechat.app.net.claudeAdaptiveModel(model)
    val vanillaThinking = !deepSeekExtensions && claudeAdaptive == null && thinkingEnabled &&
        (outputLimit == null || outputLimit > AnthropicRequestDefaults.MinThinkingBudgetTokens)
    var thinkingBudget = AnthropicRequestDefaults.MaxThinkingBudgetTokens
    if (vanillaThinking) {
        thinkingBudget = minOf(thinkingBudget, outputLimit?.minus(1) ?: thinkingBudget)
        // 给正文留出空间：max_tokens 至少要比预算多 1024
        effectiveMaxTokens = maxOf(
            effectiveMaxTokens ?: 0,
            minOf(thinkingBudget + AnthropicRequestDefaults.MinThinkingBudgetTokens, outputLimit ?: Int.MAX_VALUE),
        )
    }

    /*
     * ★ **历史对话的跨端点兼容**（换服务商 / 换端口后继续聊）。
     *
     * 同一条历史可能先在 DeepSeek 官方聊出来，之后用户换到 Claude 兼容网关继续。
     * 原版 Anthropic 对消息序列有两条硬性要求，不满足直接 400：
     *
     * 1. 第一条必须是 `user`（导入的历史、删过消息的历史都可能以 assistant 开头）；
     * 2. `user` / `assistant` 必须**交替**（`roles must alternate between …`）。
     *    本地把两条用户消息叠在一起（删掉中间的回复）是很常见的，DeepSeek 官方
     *    端点宽松、网关就未必。
     *
     * 所以发之前按严格规则整理一遍：同角色合并（正文用空行连接）、丢掉开头的
     * assistant、丢掉空消息。**只改发给服务端的这一份，本地消息一条不动。**
     */
    val outgoingMessages = sanitizeTurns(messages).toMutableList()
    // Add metadata after merging consecutive user turns. Otherwise a reminder would
    // split them when the previous send failed, preventing the merge.
    val reminder = latestReminder?.takeIf { deepSeekExtensions && it.isNotBlank() }
    val reminderAnchor = if (reminder == null) -1 else outgoingMessages.indexOfLast {
        it.role == AnthropicMessageParam.RoleUser
    }
    // A compacted history may start with the current question. Keep its first role standard.
    val reminderAsMessage = flashExtensions && reminderAnchor > 0 && reminder != null
    if (reminder != null && reminderAsMessage) {
        outgoingMessages.add(reminderAnchor, AnthropicMessageParam(
            role = AnthropicMessageParam.RoleReminder,
            content = JsonPrimitive(reminder),
        ))
    }
    /*
     * 日期/星期**不进 system**。
     *
     * 提醒里带的日期每天都会变，而前缀缓存从第一个 token 开始匹配：写进 system
     * 就等于每天零点让所有会话的历史前缀整体失效（用户反馈的"过了零点所有缓存
     * 都要重新命中"）。不能用 `latest_reminder` 角色时（只有一轮问答、续写、
     * 非 flash 模型），这段元数据改走尾部注记，与时间上下文一起贴在最新 user 上。
     */
    val reminderNote = reminder?.takeIf { !reminderAsMessage }
        ?.let { "Current chat metadata (date, weekday, location, platform, language): $it" }
    val effectiveSystem = buildString {
        val configured = systemPrompt.trim()
        append(if (deepSeekExtensions && configured.isBlank()) DefaultSystemPrompt else configured)
    }

    val tools = buildList {
        if (flashExtensions) {
            // Flash rejects mixing the URL reader with client tools. Search may coexist in thinking mode.
            val latestUser = path.lastOrNull { it.role == MessageRole.USER }
            if (!generateImageTool && latestUser != null && HttpLink.containsMatchIn(latestUser.content)) add(AnthropicTool.ReadUrl)
            if (searchEnabled && (!generateImageTool || thinkingEnabled)) add(AnthropicTool.WebSearch)
        }
        if (generateImageTool) add(AnthropicTool(name = imageToolDefinition.name,
            description = imageToolDefinition.description, inputSchema = imageToolDefinition.parameters))
    }
    val title = if (flashExtensions && requestTitle && titleFitsInline(effectiveSystem, outgoingMessages)) AnthropicTitle() else null
    val serverSampling = tools.any { it.type != null } || title != null
    val effectiveToolSystem = buildList {
        if (tools.any { it.name == "deepseek_web_search" }) add(serverSearchInstruction)
        if (generateImageTool) add(imageToolInstruction)
    }.joinToString("\n\n").let { toolInstructions ->
        listOf(effectiveSystem, toolInstructions).filter { it.isNotBlank() }.joinToString("\n\n")
    }
    if (promptCaching && outgoingMessages.isNotEmpty()) {
        val last = outgoingMessages.lastIndex
        outgoingMessages[last] = outgoingMessages[last].copy(
            content = withCacheBreakpoint(outgoingMessages[last].content),
        )
    }
    // 时间注记必须在 cache 断点之后追加：每轮变化的文本不能进缓存前缀。
    val tailNote = listOfNotNull(reminderNote, turnContextNote.takeIf { it.isNotBlank() })
        .joinToString("\n\n")
    val messagesWithTime = withTrailingTurnNote(outgoingMessages, tailNote)
    return AnthropicRequest(
        model = model,
        system = effectiveToolSystem,
        messages = messagesWithTime,
        thinking = when {
            deepSeekExtensions && thinkingEnabled -> AnthropicThinking.Enabled
            deepSeekExtensions -> AnthropicThinking.Disabled
            claudeAdaptive != null && (thinkingEnabled || !claudeAdaptive.canDisableThinking) -> AnthropicThinking(
                "adaptive", display = "summarized".takeIf { claudeAdaptive.explicitDisplay },
            )
            claudeAdaptive != null -> AnthropicThinking.Disabled
            vanillaThinking -> AnthropicThinking.enabledWithBudget(
                thinkingBudget,
            )
            // 原版：关闭思考 = **省略这个字段**（不接受 type=disabled）
            else -> null
        },
        tools = tools,
        title = title,
        maxTokens = effectiveMaxTokens,
        // 原版 Anthropic 不允许同时改 temperature 与 top_p；这里只发 temperature
        temperature = when {
            serverSampling -> null
            deepSeekExtensions -> temperature.takeUnless { thinkingEnabled }
            claudeAdaptive != null && (!claudeAdaptive.acceptsTemperature || thinkingEnabled) -> null
            !vanillaThinking -> temperature ?: 1.0
            else -> null
        },
        topP = topP.takeIf { deepSeekExtensions && !serverSampling && com.simplechat.app.net.adjustableTopP(model, thinkingEnabled) },
        outputConfig = when {
            !thinkingEnabled -> null
            deepSeekExtensions -> reasoningEffort
            claudeAdaptive != null -> reasoningEffort
            else -> null
        }?.let { com.simplechat.app.net.anthropic.AnthropicOutputConfig(it) },
    )
}


/**
 * `system` 在协议里必填且非空，用户又可能一个预设都没配。
 * 此时用一句助手身份说明兜底 —— 与官方 Chat Demo 发给服务端的同一句。
 */

internal const val DefaultSystemPrompt = "该助手为DeepSeek，由深度求索公司创造。"
