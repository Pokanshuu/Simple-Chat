package com.simplechat.app.ui.chat

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.simplechat.app.R
import com.simplechat.app.data.Res
import com.simplechat.app.net.ModelInfo
import kotlinx.serialization.Serializable

/**
 * 会话模式。由「创作模式 / 扮演模式」的差异驱动系统提示词模板与空态文案。
 *
 * - [CREATIVE] 创作模式：AI 作为写作助手产出台词与正文
 * - [ROLEPLAY] 扮演模式：AI 扮演角色，以对话与动作推进剧情
 *
 * 文案（名称 / 空态标题 / 说明）随界面语言取（`mode_*`）。
 */
enum class ConversationMode(
    @StringRes private val titleRes: Int,
    @StringRes private val emptyTitleRes: Int,
    @StringRes private val captionRes: Int,
) {
    CREATIVE(
        titleRes = R.string.mode_creative_title,
        emptyTitleRes = R.string.mode_creative_empty,
        captionRes = R.string.mode_creative_caption,
    ),
    ROLEPLAY(
        titleRes = R.string.mode_roleplay_title,
        emptyTitleRes = R.string.mode_roleplay_empty,
        captionRes = R.string.mode_roleplay_caption,
    ),
    ;

    val title: String get() = Res.get(titleRes)

    val emptyTitle: String get() = Res.get(emptyTitleRes)

    val caption: String get() = Res.get(captionRes)
}

@Serializable
enum class MessageRole { USER, ASSISTANT }

/** 消息状态。真实流式需要区分「正常结束 / 用户中断 / 出错」三种终态。 */
@Serializable
enum class MessageStatus { DONE, STREAMING, STOPPED, ERROR }

/**
 * 思考档位。**开关与强度合并为一个滑块**，3 档：
 *
 * ```
 * 关闭  ────  low  ────  high  ────  max
 *  ↑ 最左即关闭
 * ```
 *
 * 支持关闭的模型才提供关闭档。必须思考的模型从其支持的最低档开始。
 */
enum class ReasoningLevel(val apiValue: String?, @StringRes private val labelRes: Int) {
    OFF(null, R.string.reasoning_off),
    MINIMAL("minimal", R.string.reasoning_minimal),
    LOW("low", R.string.reasoning_low),
    MEDIUM("medium", R.string.reasoning_medium),
    HIGH("high", R.string.reasoning_high),
    XHIGH("xhigh", R.string.reasoning_xhigh),
    MAX("max", R.string.reasoning_max),
    ULTRA("ultra", R.string.reasoning_ultra),
    ;

    /** 档位名。OFF 随界面语言，high / max 是发给 API 的字面值本身。 */
    val label: String get() = Res.get(labelRes)

    val enabled: Boolean get() = this != OFF

    companion object {
        /** 滑块档位顺序，索引即滑块位置。 */
        val sliderOrder: List<ReasoningLevel> = listOf(OFF, LOW, HIGH, MAX)

        fun forModel(model: ModelInfo): List<ReasoningLevel> {
            val advertised = model.effortLevels ?: return sliderOrder
            return listOf(OFF) + entries.filter { it.apiValue != null && it.apiValue in advertised }
        }

        fun fromSliderPosition(position: Int): ReasoningLevel =
            sliderOrder[position.coerceIn(0, sliderOrder.lastIndex)]

        fun sliderPositionOf(level: ReasoningLevel): Int =
            sliderOrder.indexOf(level).coerceAtLeast(0)
    }
}

/**
 * 预设：**一段可命名的系统提示词**。
 *
 * 刻意不做结构化字段、不兼容外部角色卡格式 —— 保持泛用性（设计文档 §9.1.1①）。
 * M4 会迁移到 Room 的 `presets` 表。
 */
@Immutable
data class Preset(
    val id: String,
    val name: String,
    val content: String,
)

/**
 * 会话级设置。驱动输入栏两个面板与请求构造。
 *
 * 参数条件化规则（设计文档 §5.4）：思考开启时 `temperature` 不生效、`top_p` 才生效。
 */
@Immutable
data class ConversationSettings(
    val mode: ConversationMode = ConversationMode.CREATIVE,
    /** 会话级补充提示词，与预设拼接后构成最终系统提示词。 */
    val systemPrompt: String = "",
    val enabledPresetIds: List<String> = emptyList(),
    val model: ModelInfo,
    /** 思考档位；[ReasoningLevel.OFF] 即关闭思考。 */
    val reasoningLevel: ReasoningLevel = ReasoningLevel.OFF,
    /** 思考模式下不生效，UI 需置灰（官方：静默忽略，不报错）。 */
    val temperature: Float = 1.0f,
    /** 仅思考模式生效，有效范围 0.95–1.0。 */
    val topP: Float = 1.0f,
    val maxTokens: Int? = null,
    /** 禁止英文内部思考：开启后在系统提示词末尾追加硬性禁令。 */
    val banEnglishThinking: Boolean = false,
) {
    /** 实际是否开启思考：模型支持且档位非 OFF。 */
    val thinkingEnabled: Boolean
        get() = model.supportsThinking && (reasoningLevel.enabled || model.minimumRequiredEffort() != null)

    val reasoningEffort: String?
        get() = if (thinkingEnabled) reasoningLevel.apiValue ?: model.minimumRequiredEffort() else null

    /**
     * Enabled preset contents, in preset-list order, with blanks removed.
     *
     * Both the real system prompt and the context breakdown call this so a preset
     * that costs tokens in the request is never silently attributed to "system".
     */
    fun enabledPresetContents(presets: List<Preset>): List<String> =
        presets.filter { it.id in enabledPresetIds && it.content.isNotBlank() }
            .map { it.content.trim() }

    /** 最终系统提示词：预设按序拼接 + 会话补充。用于预览，避免黑盒。 */
    fun composedSystemPrompt(presets: List<Preset>): String {
        val parts = buildList {
            addAll(enabledPresetContents(presets))
            if (systemPrompt.isNotBlank()) add(systemPrompt.trim())
            if (banEnglishThinking) add(BAN_ENGLISH_THINKING_PROMPT)
        }
        return parts.joinToString("\n\n")
    }
}

/**
 * 禁止英文内部思考的硬性提示词。
 *
 * 刻意写成“严禁……”的禁令而不是“请用中文思考”：对照实验里禁止句比请求句更能压住
 * 英文思维链；只约束内部思考，不强制最终回复的语言，用户用英文提问时回复仍可英文。
 * 代码标识符、报错原文、命令名、专有协议名与数学符号允许保留原文。
 */
internal const val BAN_ENGLISH_THINKING_PROMPT =
    "严禁使用英文进行任何内部思考（思维链/Reasoning）。禁止用英文列举提纲、推导公式、拆解代码路径或复核推理；" +
        "若思考中出现英文推理句，必须立即改用简体中文继续，思考全程不得夹带英文推理。" +
        "仅代码标识符、报错原文、命令名、专有协议名与数学符号可保留原文，不得生硬强译。"

/**
 * **服务端回报**的一次请求用量（不是本地估算）。
 *
 * 与 [ContextStats] 的分工：
 * - [ContextStats] 是"这条会话大概占了多少上下文"的**本地估算**，请求前就能算；
 * - 这里是服务端在流末尾回的真实数字，只有发过请求才有，也只代表**最近一次**请求。
 *
 * `cacheHitTokens` 是 prompt 缓存命中的部分：DeepSeek 的 `prompt_cache_hit_tokens`、
 * Anthropic 的 `cache_read_input_tokens`。命中率高说明前缀被服务端缓存复用，
 * 同样的上下文更便宜也更快；它对"长会话 + 固定系统提示词"这种用法最有参考价值。
 */
@Immutable
data class RequestUsage(
    /** 输入侧 token（**含**缓存命中部分）。 */
    val promptTokens: Int,
    /** 输出侧 token。 */
    val completionTokens: Int,
    /** 缓存命中的输入 token；服务端没报这个字段时为 null。 */
    val cacheHitTokens: Int? = null,
) {
    /** 缓存命中率（0..1）；服务端没报缓存信息时为 null。 */
    val cacheHitRatio: Float?
        get() = cacheHitTokens?.let { hit ->
            if (promptTokens > 0) (hit.toFloat() / promptTokens).coerceIn(0f, 1f) else null
        }
}

/**
 * 当前会话的上下文占用与性能统计。
 *
 * 所有 token 数都是**本地估算**（见 `TokenEstimate`），用于给出量级感，
 * 不用于计费。
 */
@Immutable
data class ContextStats(
    /**
     * 下一次请求实际会占用的输入 token（含系统提示词与逐轮动态上下文、摘要、
     * 未被排除的消息、附件、注入的跨对话记忆、工具声明与调用）。仍是本地估算，不用于计费。
     */
    val usedTokens: Int,
    /** 模型的上下文窗口。 */
    val windowTokens: Int,
    /** 本地消息条数。 */
    val messageCount: Int,
    /** 本地全部内容的 token（含被排除、被压缩掉的）。 */
    val totalTokens: Int,
    /** 压缩省下的 token 估算；未压缩为 0。 */
    val compactedTokenSaving: Int,
    /** 平均首字延迟。 */
    val avgTtftMs: Long?,
    /** 平均生成速度（token/秒，估算）。 */
    val avgTps: Float?,
    /** 累计思考时长（秒）。 */
    val totalThinkingSeconds: Long?,
    val hasCompaction: Boolean,
    /** 服务端回报过用量的回复条数（老数据没有用量，不计入）。 */
    val usageReplies: Int = 0,
    /** 这些回复累计的输入 token（每轮请求的 prompt 都算，含重复的上下文）。 */
    val usagePromptTokens: Int = 0,
    /** 累计输出 token。 */
    val usageCompletionTokens: Int = 0,
    /** 输入里命中缓存的部分。 */
    val usageCacheHitTokens: Int = 0,
    /** 下一次请求中，按实际发送顺序拆出的已占用类别。 */
    val breakdown: List<ContextSegment> = emptyList(),
    /** 记忆机制若开始预留容量，从这里显示；当前未预留时为 0。 */
    val memoryReserveTokens: Int = 0,
    /** 自动压缩预留。它不计入已用量，但会显示在进度条尾部。 */
    val autoCompactReserveTokens: Int = 0,
    /** 无法可靠折算 token 的远程二进制附件数；不进入已用量。 */
    val unknownAttachmentCount: Int = 0,
) {
    /** 占用比例，0f..1f。 */
    val ratio: Float
        get() = if (windowTokens <= 0) 0f else (usedTokens.toFloat() / windowTokens).coerceIn(0f, 1f)

    /** 占用百分比，整数。 */
    val percent: Int get() = (ratio * 100).toInt()

    /** 自动压缩触发点：保留区开始的位置。 */
    val autoCompactThresholdTokens: Int
        get() = autoCompactThresholdTokens(windowTokens, autoCompactReserveTokens + memoryReserveTokens)

    /** 距离自动压缩还剩多少 token；达到触发点后固定为 0。 */
    val autoCompactRemainingTokens: Int
        get() = autoCompactRemainingTokens(usedTokens, autoCompactThresholdTokens)

    /**
     * 圆环进入警告态的比例。
     *
     * 自动压缩保留区越大，触发点越靠前，环也越早变色。没有预留时沿用
     * [ContextWarningRatio] 的固定兜底。
     */
    val warningRatio: Float
        get() = if (windowTokens <= 0 || autoCompactReserveTokens <= 0) {
            ContextWarningRatio
        } else {
            (autoCompactThresholdTokens.toFloat() / windowTokens).coerceIn(0.05f, 0.95f)
        }

    /** 危险态在警告之后半程进入，保证两档颜色始终有可见区间。 */
    val dangerRatio: Float
        get() = if (autoCompactReserveTokens <= 0) {
            ContextDangerRatio
        } else {
            (warningRatio + (1f - warningRatio) * 0.5f).coerceIn(warningRatio, 0.99f)
        }

    /** 已用量之外的可用空间；预留区不算已用，也不等于空闲。 */
    val freeTokens: Int
        get() = (windowTokens - usedTokens - autoCompactReserveTokens - memoryReserveTokens)
            .coerceAtLeast(0)

    /**
     * 进度条完整分段：已用类别按请求顺序在前，灰色预留和可用空间在后。
     *
     * 这里的预留项只用于绘制，[usedTokens] / [ratio] / [percent] 均不包含它们。
     */
    val segments: List<ContextSegment>
        get() = buildList {
            addAll(breakdown.filter { it.isUsed && it.tokens > 0 })
            if (memoryReserveTokens > 0) {
                add(ContextSegment(ContextSegmentKind.MEMORY_RESERVE, memoryReserveTokens))
            }
            if (autoCompactReserveTokens > 0) {
                add(ContextSegment(ContextSegmentKind.AUTO_COMPACT_RESERVE, autoCompactReserveTokens))
            }
            if (freeTokens > 0) {
                add(ContextSegment(ContextSegmentKind.FREE_SPACE, freeTokens))
            }
        }

    /** 本会话累计用量的估算费用（元）。 */
    val usageCost: Double
        get() = com.simplechat.app.data.Pricing.cost(
            promptTokens = usagePromptTokens,
            completionTokens = usageCompletionTokens,
            cacheHitTokens = usageCacheHitTokens.takeIf { it > 0 },
        )

    /**
     * Cumulative cache-hit share across the reported requests of this conversation.
     *
     * Only meaningful when at least one hit was actually reported; providers that
     * omit cache fields leave [usageCacheHitTokens] at zero and must not show 0%.
     */
    val usageCacheHitRatio: Float?
        get() = if (usagePromptTokens > 0 && usageCacheHitTokens > 0) {
            (usageCacheHitTokens.toFloat() / usagePromptTokens).coerceIn(0f, 1f)
        } else {
            null
        }
}

/** 展示模型；M4 接入 Room 后由实体映射而来。 */
@Immutable
@Serializable
data class UiMessage(
    val id: String,
    val role: MessageRole,
    val content: String,
    /** 附件（图片 / 纯文本文件）。见 [com.simplechat.app.data.Attachment]。 */
    val attachments: List<com.simplechat.app.data.Attachment> = emptyList(),
    val reasoning: String? = null,
    val reasoningSeconds: Long? = null,
    /**
     * 思维链是否已经写完（正文已经开始）。
     *
     * 只在流式期间有意义，**不落库** —— 流式中的消息不会被重新读回来
     * （进程被杀时 `resolveDanglingStreams` 会把它们改成中断态）。
     */
    val reasoningDone: Boolean = false,
    val status: MessageStatus = MessageStatus.DONE,
    /** 失败原因，仅 [MessageStatus.ERROR] 时非空。 */
    val errorMessage: String? = null,
    /**
     * 这条由哪个模型产生（`ModelInfo.id`）。
     *
     * 只有 AI 回复有值；用户消息与 v3 以前的老数据为 null ——
     * 那时没记，界面上就**不显示**，而不是拿当前模型猜一个。
     */
    val model: String? = null,
    /** 父亲消息 id；空串表示这是当前分支的根（§17）。 */
    val parentId: String = "",
    /** 同父兄弟间的版本号，0 起。 */
    val variantIndex: Int = 0,
    /** 同父兄弟总数，用于渲染 `‹ n/m ›`。 */
    val variantCount: Int = 1,
    val deletedNavigation: Boolean = false,
    /** 首字延迟，用于性能仪表（设计文档 §9.1 P1）。 */
    val ttftMs: Long? = null,
    /** 每秒输出 token 数估算。 */
    val tps: Float? = null,
    /**
     * 内容块时间线（仅 Anthropic 兼容通道有值）。
     *
     * 空 = 这条回复没有结构（OpenAI 兼容通道、或老数据），界面走原来的
     * 「思考栏 + 正文」渲染。非空 = 按块渲染：思考 / 搜索 / 浏览网页 / 正文 + 引用角标。
     */
    val timeline: List<com.simplechat.app.net.ReplyBlock> = emptyList(),
    /**
     * 结束原因（`end_turn` / `max_tokens` / `tool_use` / `refusal`）。
     *
     * 只有 Anthropic 通道会写，**仅作为记录**：不据此删改任何已经收到的内容，
     * 也不据此否决续写。客户端只做透传 —— 服务端发来什么就显示什么、存什么。
     * （唯一用到它的是 `max_tokens`：表示"被上限截断"，可以续写。）
     */
    val stopReason: String? = null,
    /**
     * 服务端回报的用量（该条回复那一轮请求）。
     *
     * null = 老数据或服务端没报 —— 用量统计里按"未上报"处理，不按 0 计。
     */
    val tokensIn: Int? = null,
    val tokensOut: Int? = null,
    /** 输入里命中 prompt 缓存的部分。 */
    val cacheHitTokens: Int? = null,
    val imageGeneration: Boolean = false,
    val imageRequest: com.simplechat.app.data.ImageRequest? = null,
    /**
     * 消息落库时间（`createdAt`，本机时钟）。
     *
     * 只读、不参与请求构造以外的任何展示；时间上下文用它算"距上一条消息多久"。
     * 旧数据或特殊构造处为 0，时间上下文会把它当不可信并省略相对时间句。
     */
    val createdAt: Long = 0,
) {
    val streaming: Boolean get() = status == MessageStatus.STREAMING
    internal val hasReasoning: Boolean get() = !reasoning.isNullOrBlank()

    /**
     * 思维链是否**还在**生成。
     *
     * 刻意不等于 [streaming] —— 后者是"整条回复还在生成"（思维链 + 正文），
     * 而思维链结束得早得多。用错的后果：正文都快写完了，思考栏还挂在
     * 「正在思考」的尾巴模式上，看起来模型还在想。
     */
    val reasoningStreaming: Boolean
        get() = streaming && !reasoningDone && (
            // 扩展通道：只有本轮新想出来的思考才算"还在思考"；沿用的旧思考早已结束。
            timeline.any { it is com.simplechat.app.net.ReplyBlock.Thinking && !it.inherited } ||
                // OpenAI 通道 / 还未产出块：沿用旧链时 timeline 非空且只有 inherited 块，不会被误判为仍在想。
                (timeline.isEmpty() && hasReasoning)
            )
}
