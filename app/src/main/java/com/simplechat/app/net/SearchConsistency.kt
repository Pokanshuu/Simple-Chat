package com.simplechat.app.net

private val staleSearchOffClaim = Regex(
    "(?:联网|联网搜索|网络搜索|智能搜索|搜索)(?:功能|开关)?[^\\n。！？]{0,16}(?:已关闭|被关闭|是关闭|仍关闭|处于关闭|没有打开|未开启)|" +
        "(?:关闭了|关掉了|未开启|没有打开)[^\\n。！？]{0,10}(?:联网搜索|智能搜索|网络搜索|搜索功能)|" +
        "\\b(?:web search|search|browsing)(?: feature)? (?:is|remains|has been) (?:still )?(?:off|disabled|turned off)\\b",
    RegexOption.IGNORE_CASE,
)

internal fun claimsSearchIsOff(text: String): Boolean = staleSearchOffClaim.containsMatchIn(text)

private val searchCapabilityDenial = Regex(
    "(?:没有|無|未提供|未接入|不具备|不具備).{0,16}(?:搜索|搜尋|联网|網絡|網路|上网|网页).{0,10}(?:工具|能力|功能)|" +
        "(?:不能|无法|無法|沒法|没法|搜不了|不能够|不能夠).{0,10}(?:搜索|搜尋|联网|網絡|網路|上网|浏览网页)|" +
        "\\b(?:I (?:do not|don't|cannot|can't) (?:have|access)|I (?:cannot|can't))\\b.{0,40}\\b(?:web|internet|online|search)\\b|" +
        "\\b(?:no|without) (?:web|internet|online|search) (?:search )?(?:tool|access|capability)\\b",
    RegexOption.IGNORE_CASE,
)

/** Detect an explicit capability denial, not an ordinary statement that a query found nothing. */
internal fun deniesSearchCapability(text: String): Boolean = searchCapabilityDenial.containsMatchIn(text)

/** Only treat non-empty successful search results as proof that this turn had web access. */
internal fun hasSuccessfulWebSearch(blocks: List<ReplyBlock>): Boolean = blocks.any {
    it is ReplyBlock.SearchResult && !it.failed && it.results.isNotEmpty()
}

/**
 * 联网一致性守卫拦截答复时写入的 stopReason。
 *
 * 被拦截后落库的正文是本地提示（“本轮已成功联网搜索…没有显示这段回答”），
 * 不是模型输出；它只用于展示，绝不能再作为 assistant 历史回传给模型。
 */
internal const val SEARCH_CONTRADICTION_STOP_REASON = "search_contradiction"

/**
 * 这条历史是不是「被联网守卫拦截后的本地提示」。
 *
 * 新记录靠 [SEARCH_CONTRADICTION_STOP_REASON] 标记；旧版本没有标记，按中英文
 * 守卫文案前缀识别（旧会话无需迁移，下一次发送即自动从上下文剔除）。
 */
internal fun isWithheldSearchAnswer(content: String, stopReason: String?): Boolean {
    if (stopReason == SEARCH_CONTRADICTION_STOP_REASON) return true
    val text = content.trim()
    return text.startsWith("本轮已成功联网搜索，结果和来源显示在上方，但模型给出了") ||
        text.startsWith("Web search succeeded this turn; results and sources are shown above, but the model incorrectly claimed")
}
