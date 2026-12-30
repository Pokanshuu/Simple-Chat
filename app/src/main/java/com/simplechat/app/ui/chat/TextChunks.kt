package com.simplechat.app.ui.chat

/**
 * 把长文本切成若干块，每块单独渲染成一个 `Text`。
 *
 * 单个 `Text` 的布局高度有上限（约 5 屏）；远超时下半部分命中测试失效。
 * 切法：优先在换行处断开，一行本身超过上限时硬切，且不拆开代理对。
 * 块本身的边界换行由"下一块另起一个 `Text`"承担，空行留在下一块开头，
 * 因此叠放后的行结构与整段一次渲染完全一致；块不以换行结尾。
 *
 * 分块规则在纯 Kotlin [TextLayoutCore]（原 Rust `text_layout`）；这里保留
 * 原包装签名，不再经 JNI。
 */
internal fun textChunks(text: String, maxChars: Int = TEXT_CHUNK_MAX_CHARS): List<String> =
    TextLayoutCore.textChunks(text, maxChars)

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
 * 封口块与尾块的判定、UTF-16 边界归 [ChunksSession]（纯 Kotlin 对象实例，
 * 不再是跨 FFI 句柄）；本类持有该对象并维护返回给 Compose 的块列表。
 */
internal class StreamingTextChunks(maxChars: Int = TEXT_CHUNK_MAX_CHARS) {
    private val session = ChunksSession(maxChars)
    private val sealed = ArrayList<String>()
    private var closed = false

    fun chunksOf(text: String): List<String> {
        check(!closed) { "StreamingTextChunks is closed" }
        val advance = session.advance(text)
        if (advance.reset) sealed.clear()
        sealed += advance.newlySealed
        return if (advance.tail.isEmpty()) sealed.toList() else sealed + advance.tail
    }

    fun close() {
        closed = true
    }
}
