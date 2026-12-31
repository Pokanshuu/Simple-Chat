package com.simplechat.app.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchConsistencyTest {
    @Test fun detectsStaleClaimsThatWebSearchIsOff() {
        listOf(
            "联网搜索功能已关闭。",
            "当前搜索处于关闭状态",
            "我已经关闭了联网搜索",
            "Web search is disabled in this chat.",
            "search has been turned off",
        ).forEach { assertTrue(it, claimsSearchIsOff(it)) }
        listOf(
            "联网搜索功能正常。",
            "搜索到 3 条结果。",
            "Search results are shown above.",
        ).forEach { assertFalse(it, claimsSearchIsOff(it)) }
    }

    @Test fun detectsChineseAndEnglishCapabilityDenials() {
        listOf(
            "我在这个对话里没有搜索或联网工具，所以搜不了。",
            "当前模型不能联网搜索。",
            "I don't have access to web search in this chat.",
            "There is no web search tool available.",
        ).forEach { assertTrue(it, deniesSearchCapability(it)) }
    }

    @Test fun doesNotTreatEmptySearchResultsOrNormalLimitationsAsCapabilityDenials() {
        listOf(
            "这次没有搜索到相关结果。",
            "搜索结果没有提供下周天气的准确数据。",
            "我无法确认这个预测是否准确。",
            "联网搜索结果如下。",
        ).forEach { assertFalse(it, deniesSearchCapability(it)) }
    }

    @Test fun onlyNonEmptySuccessfulSearchResultsProveSearchWasUsed() {
        val success = ReplyBlock.SearchResult("tool", "search", listOf(WebSource("https://example.org")))
        assertTrue(hasSuccessfulWebSearch(listOf(success)))
        assertFalse(hasSuccessfulWebSearch(listOf(success.copy(results = emptyList()))))
        assertFalse(hasSuccessfulWebSearch(listOf(success.copy(failed = true))))
    }

    @Test fun withheldSearchNoticeIsRecognizedByMarkerOrLegacyLocalizedText() {
        val zh = "本轮已成功联网搜索，结果和来源显示在上方，但模型给出了“无法搜索”的矛盾说明。为避免误导，我没有显示这段回答。请重试，或根据上方来源查看结果。"
        val en = "Web search succeeded this turn; results and sources are shown above, but the model incorrectly claimed it could not search. That contradictory answer was withheld to avoid misleading you. Retry or review the sources above."
        assertTrue(isWithheldSearchAnswer(zh, null))
        assertTrue(isWithheldSearchAnswer(en, null))
        assertTrue(isWithheldSearchAnswer("anything", SEARCH_CONTRADICTION_STOP_REASON))
        assertFalse(isWithheldSearchAnswer("正常回答", null))
        assertFalse(isWithheldSearchAnswer("正常回答", "end_turn"))
        assertFalse(isWithheldSearchAnswer("本轮已成功联网搜索的成果如下。", null))
    }
}
