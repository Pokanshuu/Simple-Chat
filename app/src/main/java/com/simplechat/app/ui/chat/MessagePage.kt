package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.apiProfileJson
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal const val MESSAGE_PAGE_CHARS = 8_000
internal const val LARGE_MESSAGE_CHARS = 128_000

internal data class MessagePage(val start: Int, val end: Int, val index: Int, val count: Int)

/** 分页窗口归 Rust `text_layout`：边界不拆代理对，跨页搜索命中保持整段可见。 */
internal fun messagePage(text: String, requested: Int, matchStart: Int = -1, matchEnd: Int = -1): MessagePage {
    val request = buildJsonObject {
        put("op", "messagePage")
        put("text", text)
        put("requested", requested)
        put("matchStart", matchStart)
        put("matchEnd", matchEnd)
    }
    val raw = requireNotNull(NativeCore.textLayoutPlan(request.toString())) {
        "Native message page returned null"
    }
    val value = apiProfileJson.parseToJsonElement(raw).jsonObject
    return MessagePage(
        start = value.getValue("start").jsonPrimitive.int,
        end = value.getValue("end").jsonPrimitive.int,
        index = value.getValue("index").jsonPrimitive.int,
        count = value.getValue("count").jsonPrimitive.int,
    )
}
