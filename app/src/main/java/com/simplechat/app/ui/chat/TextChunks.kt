package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.apiProfileJson
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * 把长文本切成若干块，每块单独渲染成一个 `Text`。
 *
 * 单个 `Text` 的布局高度有上限（约 5 屏）；远超时下半部分命中测试失效。
 * 切法：优先在换行处断开，一行本身超过上限时硬切，且不拆开代理对。
 * 块本身的边界换行由"下一块另起一个 `Text`"承担，空行留在下一块开头，
 * 因此叠放后的行结构与整段一次渲染完全一致；块不以换行结尾。
 *
 * 分块规则归 Rust `text_layout`；Kotlin 只编码请求、解码块列表。
 */
internal fun textChunks(text: String, maxChars: Int = TEXT_CHUNK_MAX_CHARS): List<String> {
    if (text.isEmpty()) return emptyList()
    val request = buildJsonObject {
        put("op", "textChunks")
        put("text", text)
        put("maxChars", maxChars)
    }
    val raw = requireNotNull(NativeCore.textLayoutPlan(request.toString())) {
        "maxChars must be >= 2"
    }
    return apiProfileJson.parseToJsonElement(raw).jsonArray.map { it.jsonPrimitive.content }
}

/**
 * 单块的字数上限。
 *
 * 实测单个 `Text` 大约到 5 屏才开始点不动；这里取 2000 字，留有数量级余量，
 * 20 万字 = 100 块，排版数量级仍可接受。
 */
internal const val TEXT_CHUNK_MAX_CHARS = 2000

/**
 * 流式长文本的增量分块缓存。
 *
 * 流式文本只追加，前面已封口的块不会变，每次只为未封口的尾巴重切 ——
 * 单次成本 O(单块上限)，与全文长度无关；整段被替换时缓存自动作废。
 * 封口块与尾块的判定、UTF-16 边界归 Rust `text_layout::ChunksSession`；
 * 本类只持有句柄，接收"新封口块 + 尾巴"增量并维护已封口列表。
 */
internal class StreamingTextChunks(maxChars: Int = TEXT_CHUNK_MAX_CHARS) {
    private var handle: Long = NativeCore.textChunksNew(maxChars).also {
        check(it != 0L) { "maxChars must be >= 2" }
    }
    private val sealed = ArrayList<String>()

    fun chunksOf(text: String): List<String> {
        check(handle != 0L) { "StreamingTextChunks is closed" }
        val raw = NativeCore.textChunksCall(handle, text)
            ?: error("Native text chunker returned null")
        val response = apiProfileJson.parseToJsonElement(raw).jsonObject
        if (response.getValue("reset").jsonPrimitive.boolean) sealed.clear()
        response.getValue("sealed").jsonArray.forEach { sealed += it.jsonPrimitive.content }
        val tail = response.getValue("tail").jsonPrimitive.content
        return if (tail.isEmpty()) sealed else sealed + tail
    }

    fun close() {
        val active = handle
        if (active == 0L) return
        handle = 0L
        NativeCore.textChunksFree(active)
    }
}
