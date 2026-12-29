package com.simplechat.app.ui.chat

/** 角标链接在正文里的占位形态，见 `buildTimelineView` 的 Rust `citationMark`。 */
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
