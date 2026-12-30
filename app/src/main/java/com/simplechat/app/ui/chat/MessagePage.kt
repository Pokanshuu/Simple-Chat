package com.simplechat.app.ui.chat

internal const val MESSAGE_PAGE_CHARS = 8_000
internal const val LARGE_MESSAGE_CHARS = 128_000

internal data class MessagePage(val start: Int, val end: Int, val index: Int, val count: Int)

/**
 * 分页窗口归纯 Kotlin [TextLayoutCore]（原 Rust `text_layout`）：边界不拆代理对，
 * 跨页搜索命中保持整段可见。保留原包装签名。
 */
internal fun messagePage(
    text: String,
    requested: Int,
    matchStart: Int = -1,
    matchEnd: Int = -1,
): MessagePage = TextLayoutCore.messagePage(text, requested, matchStart, matchEnd)
