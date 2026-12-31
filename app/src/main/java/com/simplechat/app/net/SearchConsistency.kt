package com.simplechat.app.net

import com.simplechat.core.searchClaimsIsOff
import com.simplechat.core.searchDeniesCapability
import com.simplechat.core.searchHasSuccessfulWebSearch
import com.simplechat.core.searchIsWithheldAnswer
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * P2-5 web-search consistency guards. The regex tables, success criterion and
 * withheld-notice rule live in Rust `chat_runtime::search_consistency` (FFI
 * `net_policy.rs`); this file only maps reply blocks to the compact wire form
 * and keeps the persisted stop-reason marker used by the host.
 */

internal fun claimsSearchIsOff(text: String): Boolean = searchClaimsIsOff(text)

/** Detect an explicit capability denial, not an ordinary statement that a query found nothing. */
internal fun deniesSearchCapability(text: String): Boolean = searchDeniesCapability(text)

/** Only treat non-empty successful search results as proof that this turn had web access. */
internal fun hasSuccessfulWebSearch(blocks: List<ReplyBlock>): Boolean {
    val payload = buildJsonArray {
        blocks.forEach { block ->
            if (block is ReplyBlock.SearchResult) {
                add(buildJsonObject {
                    put("type", "search_result")
                    put("failed", block.failed)
                    put("resultCount", block.results.size)
                })
            } else {
                add(buildJsonObject { put("type", "other") })
            }
        }
    }
    return searchHasSuccessfulWebSearch(payload.toString())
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
internal fun isWithheldSearchAnswer(content: String, stopReason: String?): Boolean =
    searchIsWithheldAnswer(content, stopReason)
