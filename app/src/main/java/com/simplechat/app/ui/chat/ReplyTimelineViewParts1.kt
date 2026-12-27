package com.simplechat.app.ui.chat

import com.simplechat.app.net.IndependentFetchName
import com.simplechat.app.net.IndependentSearchKind
import com.simplechat.app.net.IndependentSearchName
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.WebSource



internal val NumericMarkdownLink = Regex("\\[(\\d+)]\\((https?://[^\\s)]+)\\)")

/** Convert explicit numeric links only when they point to an independent-search source. */
internal fun linkKnownSources(markdown: String, registry: SourceRegistry, independentUrls: Set<String>): String {
    if (independentUrls.isEmpty() || !NumericMarkdownLink.containsMatchIn(markdown)) return markdown
    val known = registry.list.asSequence().filter { it.url in independentUrls }.associateBy { it.url }
    val lines = markdown.split('\n')
    var inFence = false
    val fence = Regex("^\\s*(```+|~~~+)")
    return lines.map { line ->
        if (fence.containsMatchIn(line)) {
            inFence = !inFence
            line
        } else if (inFence) {
            line
        } else {
            val codeRanges = Regex("`+[^`]*`+").findAll(line).map { it.range }.toList()
            NumericMarkdownLink.replace(line) { match ->
                if (codeRanges.any { match.range.first in it }) return@replace match.value
                val url = match.groupValues[2]
                val source = known[url] ?: return@replace match.value
                citationMark(source.index)
            }
        }
    }.joinToString("\n")
}

/**
 * 正文里的引用角标：`[N](#cite-N)`，渲染时画成小胶囊（见 `CitationChipPainter`）。
 *
 * 先写成**页内锚点**而不是真实 URL，因为 markdown 的链接目标遇到 `)`、空格、中文
 * 会被截断，一次搜索就能把整段正文的排版搞乱。真正的 URL 在渲染前由
 * [resolveCitationLinks] 换进去 —— 那一步只做字符串替换，不参与解析。
 *
 * 链接文字只放**纯数字**：胶囊的绘制靠"链接文字全是数字"认出角标，
 * 不必在 URL 上做记号（那会改坏真实链接）。前面那个细空格（U+2009）
 * 是胶囊与前文 / 相邻胶囊之间的留白，胶囊的左右内边距就画在它里面。
 */
internal fun citationMark(index: Int): String = " [$index](#cite-$index)"

/** 角标链接在正文里的占位形态，见 [citationMark]。 */
internal val CitationHref = Regex("""\(#cite-(\d+)\)""")

/**
 * 把正文里的角标占位换成真实 URL。
 *
 * URL 做最小转义：只处理会打断 markdown 链接语法的字符。不整体 `encode` ——
 * 那会把中文路径也编码掉，点开反而可能 404。
 */
internal fun resolveCitationLinks(markdown: String, sources: List<SourceRef>): String {
    if (sources.isEmpty() || !markdown.contains("#cite-")) return markdown
    val byIndex = sources.associateBy { it.index }
    return CitationHref.replace(markdown) { match ->
        val index = match.groupValues[1].toIntOrNull()
        val url = byIndex[index]?.url ?: return@replace match.value
        "(${escapeHref(url)})"
    }
}

internal fun escapeHref(url: String): String = url
    .replace("(", "%28")
    .replace(")", "%29")
    .replace(" ", "%20")
    .replace("\n", "")

internal fun statusOf(result: Any?, streaming: Boolean): ToolStatus = when {
    result == null -> if (streaming) ToolStatus.WIP else ToolStatus.FAILED
    result is ReplyBlock.SearchResult -> if (result.failed) ToolStatus.FAILED else ToolStatus.DONE
    result is ReplyBlock.FetchResult -> if (result.failed) ToolStatus.FAILED else ToolStatus.DONE
    else -> ToolStatus.DONE
}

internal fun mergeStatus(a: ToolStatus, b: ToolStatus): ToolStatus = when {
    a == ToolStatus.WIP || b == ToolStatus.WIP -> ToolStatus.WIP
    a == ToolStatus.FAILED && b == ToolStatus.FAILED -> ToolStatus.FAILED
    else -> ToolStatus.DONE
}

/** 来源登记：同一 URL 只编号一次，编号按首次出现顺序。 */
internal class SourceRegistry {

    val list = mutableListOf<SourceRef>()
    private val indexByUrl = mutableMapOf<String, Int>()

    fun add(source: WebSource): Int {
        indexByUrl[source.url]?.let { at ->
            // 同一网页可能先被打开、或先返回不完整元数据；后到的补齐，不覆盖已有信息
            val existing = list[at]
            list[at] = existing.copy(
                title = existing.title.takeIf { it != existing.url }
                    ?: source.title?.trim()?.takeIf { it.isNotEmpty() } ?: existing.title,
                siteName = existing.siteName.takeIf { it != siteNameOf(existing.url) }
                    ?: source.siteName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: siteNameOf(source.url),
                snippet = existing.snippet ?: source.snippet?.trim()?.takeIf { it.isNotEmpty() },
                siteIcon = existing.siteIcon ?: source.siteIcon?.trim()?.takeIf { it.isNotEmpty() },
                pageAge = existing.pageAge ?: source.pageAge,
            )
            return existing.index
        }
        val ref = SourceRef(
            index = list.size + 1,
            url = source.url,
            title = source.title?.trim()?.takeIf { it.isNotEmpty() } ?: source.url,
            siteName = source.siteName?.trim().orEmpty().ifEmpty { siteNameOf(source.url) },
            snippet = source.snippet?.trim()?.takeIf { it.isNotEmpty() },
            siteIcon = source.siteIcon?.trim()?.takeIf { it.isNotEmpty() },
            pageAge = source.pageAge,
        )
        indexByUrl[source.url] = list.size
        list += ref
        return ref.index
    }

    /** 只带 url 与标题的引用（正文角标只要这两项）。 */
    fun add(url: String, title: String?): Int = add(WebSource(url = url, title = title))

    fun refFor(source: WebSource): SourceRef {
        add(source)
        return list[indexByUrl.getValue(source.url)]
    }
}

/** 站点名兜底：注册域名去掉 `www.`。 */
internal fun siteNameOf(url: String): String = runCatching {
    java.net.URI(url).host.orEmpty().removePrefix("www.")
}.getOrDefault("")
