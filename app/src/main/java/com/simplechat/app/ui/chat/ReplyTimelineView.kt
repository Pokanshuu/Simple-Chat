package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.ReplyBlocks
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put



/**
 * 把一条回复的**内容块序列**推导成界面要的东西：过程时间线 + 带引用角标的正文 + 来源表。
 *
 * 这是官方 Chat Demo `services/chat/view.ts` 的等价物，纯计算、不改动内容块
 * （块要原样回传，见 `AnthropicRequestBuilder`）。抽出成纯函数是为了能单测：
 * 这里的错法都很隐蔽 —— 角标编号错位、搜索步骤顺序颠倒、正文被吞进过程区。
 *
 * ### 为什么"正文"是**最后**那批文本块
 * 服务端把"工具调用之前的说明"也发成文本块。只有**最后一个非文本块之后**的文本
 * 才是真正的回答；之前的那些是过程性说明（"我先查一下"），要放进折叠区。
 */


/** 工具步骤的状态。 */
enum class ToolStatus { WIP, DONE, FAILED }


/** 一个可引用的来源。[index] 从 1 开始，与正文角标、来源列表的编号一致。 */
data class SourceRef(
    val index: Int,
    val url: String,
    val title: String,
    val siteName: String,
    val snippet: String?,
    val siteIcon: String?,
    val pageAge: String?,
)


/** 打开 / 阅读过的页面。 */
data class PageRef(
    val url: String,
    val title: String,
    val failed: Boolean,
)


/** 页内查找命中的关键词。 */
data class PatternRef(
    val pattern: String,
    val failed: Boolean,
)


sealed interface TimelineStep {
    /** 思考片段。相邻思考块合并成一步（共用同一个圆点与竖线）。 */
    data class Thinking(
        val key: String,
        val text: String,
        val active: Boolean,
        /** 来自被编辑替换的旧回复：只展示，不是本轮模型正在/曾经产生的思考。 */
        val inherited: Boolean = false,
    ) : TimelineStep

    /** 工具调用之前的说明文字。 */
    data class Preamble(val key: String, val markdown: String) : TimelineStep

    /** 一次搜索（普通搜索按种类聚合，边想边搜只合并相邻调用）。 */
    data class Search(
        val key: String,
        val kind: String,
        val queries: List<String>,
        val sources: List<SourceRef>,
        val status: ToolStatus,
    ) : TimelineStep

    /** 边想边搜打开的网页。 */
    data class Open(val pages: List<PageRef>) : TimelineStep

    /** 边想边搜的页内查找。 */
    data class Find(val patterns: List<PatternRef>) : TimelineStep

    /** 阅读用户消息里的链接（只展示进行态）。 */
    data class ReadLink(val links: List<PageRef>) : TimelineStep
}


data class TimelineView(
    val steps: List<TimelineStep>,
    /** 正文 markdown，引用处已插入 `[ⁿ](url)` 角标。 */
    val answer: String,
    val sources: List<SourceRef>,
    /** 思考总用时（毫秒）；有块缺起止时刻时为 null（那就不显示秒数，不编数）。 */
    val thinkingMillis: Long? = null,
) {
    val hasAnswer: Boolean get() = answer.isNotBlank()

    /** 有没有"过程"可展示（思考或工具）。 */
    val hasSteps: Boolean get() = steps.isNotEmpty()

    /** 是否包含从原回复沿用来展示的思考过程。 */
    val hasInheritedThinking: Boolean
        get() = steps.any { it is TimelineStep.Thinking && it.inherited }

    /** 是否有本轮新回复自己的思考过程。 */
    val hasFreshThinking: Boolean
        get() = steps.any { it is TimelineStep.Thinking && !it.inherited }

    /**
     * 思考用时（秒），至少 1 秒。
     *
     * **四舍五入**，与 `ChatViewModel` 里 `thinkingSeconds(ms)` 的取整规则一致 ——
     * 两条通道显示的是同一件事，取整方式不同会让人以为是两个统计口径。
     */
    fun thinkingSeconds(): Long? = thinkingMillis?.let { ((it + 500) / 1000).coerceAtLeast(1) }

    /** 搜索/打开/查找这一轮到底做了什么工具调用。 */
    val hasToolUse: Boolean
        get() = steps.any { it is TimelineStep.Search || it is TimelineStep.Open || it is TimelineStep.Find }

    /** 搜索到的网页（去重），底部汇总用。 */
    val searchResults: List<SourceRef>
        get() = steps.filterIsInstance<TimelineStep.Search>()
            .flatMap { it.sources }
            .distinctBy { it.url }
}


/** 工具的 kind 分类。 */
internal fun isDeepSearchKind(kind: String): Boolean =
    kind == "deep_search" || kind == "deep_image_search"


internal fun isImageSearchKind(kind: String): Boolean =
    kind == "image_search" || kind == "deep_image_search"

/**
 * 推导整个视图；来源编号/状态合并/步骤聚合与正文角标整理归 Rust `reply_timeline`。
 */
internal fun buildTimelineView(blocks: List<ReplyBlock>, streaming: Boolean): TimelineView {
    val timeline = ReplyBlocks.encode(blocks)
        ?.let { apiProfileJson.parseToJsonElement(it) } ?: JsonArray(emptyList())
    val request = buildJsonObject {
        put("op", "build")
        put("blocks", timeline)
        put("streaming", streaming)
    }
    val raw = NativeCore.replyTimelinePlan(request.toString())
        ?: error("Native reply timeline returned null")
    val response = apiProfileJson.parseToJsonElement(raw).jsonObject
    return TimelineView(
        steps = response.getValue("steps").jsonArray.map(::decodeTimelineStep),
        answer = response.getValue("answer").jsonPrimitive.content,
        sources = response.getValue("sources").jsonArray.map(::decodeSourceRef),
        thinkingMillis = response["thinkingMillis"]
            ?.takeIf { it !is JsonNull }?.jsonPrimitive?.long,
    )
}

private fun JsonObject.nullableString(key: String): String? =
    this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

private fun decodeSourceRef(item: JsonElement): SourceRef {
    val value = item.jsonObject
    return SourceRef(
        index = value.getValue("index").jsonPrimitive.int,
        url = value.getValue("url").jsonPrimitive.content,
        title = value.getValue("title").jsonPrimitive.content,
        siteName = value.getValue("siteName").jsonPrimitive.content,
        snippet = value.nullableString("snippet"),
        siteIcon = value.nullableString("siteIcon"),
        pageAge = value.nullableString("pageAge"),
    )
}

private fun decodePage(item: JsonElement): PageRef {
    val value = item.jsonObject
    return PageRef(
        url = value.getValue("url").jsonPrimitive.content,
        title = value.getValue("title").jsonPrimitive.content,
        failed = value.getValue("failed").jsonPrimitive.boolean,
    )
}

private fun decodePattern(item: JsonElement): PatternRef {
    val value = item.jsonObject
    return PatternRef(
        pattern = value.getValue("pattern").jsonPrimitive.content,
        failed = value.getValue("failed").jsonPrimitive.boolean,
    )
}

private fun decodeTimelineStep(item: JsonElement): TimelineStep {
    val value = item.jsonObject
    return when (value.getValue("type").jsonPrimitive.content) {
        "thinking" -> TimelineStep.Thinking(
            key = value.getValue("key").jsonPrimitive.content,
            text = value.getValue("text").jsonPrimitive.content,
            active = value.getValue("active").jsonPrimitive.boolean,
            inherited = value.getValue("inherited").jsonPrimitive.boolean,
        )
        "preamble" -> TimelineStep.Preamble(
            key = value.getValue("key").jsonPrimitive.content,
            markdown = value.getValue("markdown").jsonPrimitive.content,
        )
        "search" -> TimelineStep.Search(
            key = value.getValue("key").jsonPrimitive.content,
            kind = value.getValue("kind").jsonPrimitive.content,
            queries = value.getValue("queries").jsonArray.map { it.jsonPrimitive.content },
            sources = value.getValue("sources").jsonArray.map(::decodeSourceRef),
            status = ToolStatus.valueOf(value.getValue("status").jsonPrimitive.content),
        )
        "open" -> TimelineStep.Open(value.getValue("pages").jsonArray.map(::decodePage))
        "find" -> TimelineStep.Find(value.getValue("patterns").jsonArray.map(::decodePattern))
        "read_link" -> TimelineStep.ReadLink(value.getValue("links").jsonArray.map(::decodePage))
        else -> error("Unknown timeline step type")
    }
}

/**
 * 思考总用时（毫秒）。各思考块用时之和；有块缺少起止时刻时返回 null
 * —— 那样只能显示「已深度思考」而不能给秒数，给一个编的数是骗人。
 */
internal fun totalThinkingMillis(blocks: List<ReplyBlock>): Long? {
    var total: Long? = null
    for (block in blocks) {
        if (block !is ReplyBlock.Thinking) continue
        val start = block.startedAt ?: return null
        val end = block.endedAt ?: return null
        // Both endpoints were captured in the same stream. Never subtract wall time from them.
        total = (total ?: 0L) + (end - start).coerceAtLeast(0L)
    }
    return total
}
