package com.simplechat.app.ui.chat

import com.simplechat.core.TextChunksSession
import com.simplechat.core.TextLayoutException
import com.simplechat.core.textChunks as nativeTextChunks

/**
 * 把长文本切成若干块，每块单独渲染成一个 `Text`。
 *
 * 单个 `Text` 的布局高度有上限（约 5 屏）；远超时下半部分命中测试失效。
 * 切法：优先在换行处断开，一行本身超过上限时硬切，且不拆开代理对。
 * 块本身的边界换行由"下一块另起一个 `Text`"承担，空行留在下一块开头，
 * 因此叠放后的行结构与整段一次渲染完全一致；块不以换行结尾。
 *
 * 分块规则在 Rust `chat_runtime::text_layout::text_chunks`（FFI `textChunks`）；
 * 本函数只做 FFI 薄适配，并把 Rust 的 `InvalidMaxChars` 映射回调用方约定的
 * `IllegalArgumentException("maxChars must be >= 2")`（旧 `require(maxChars >= 2)`）。
 */
internal fun textChunks(text: String, maxChars: Int = TEXT_CHUNK_MAX_CHARS): List<String> =
    try {
        nativeTextChunks(text, maxChars)
    } catch (_: TextLayoutException) {
        throw IllegalArgumentException("maxChars must be >= 2")
    }

/**
 * 单块的字数上限（UTF-16 单元）。
 *
 * 实测单个 `Text` 大约到 5 屏才开始点不动；这里取 2000 字，留有数量级余量，
 * 20 万字 = 100 块，排版数量级仍可接受。这是平台展示默认值（Compose `Text`
 * 的高度/命中约束）；分块算法只认调用方传入的 `maxChars`，下限 2 由 Rust 校验。
 */
internal const val TEXT_CHUNK_MAX_CHARS = 2000

/**
 * 流式长文本的增量分块缓存。
 *
 * 流式文本只追加，前面已封口的块不会变，每次只为未封口的尾巴重切 ——
 * 单次分块成本 O(单块上限)，与全文长度无关；整段被替换时缓存自动作废。
 *
 * 封口块与尾块的判定、UTF-16 边界、非前缀替换的 reset 与已上报计数都在 Rust
 * `chat_runtime::text_layout::ChunksSession`（FFI 对象 `TextChunksSession`）；
 * 本类只维护 Compose 展示用的块列表、关闭状态，并在关闭时释放原生会话。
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
        if (closed) return
        closed = true
        session.close()
    }
}

/**
 * 增量分块会话的薄适配：`advance` 的状态与算法由 Rust `TextChunksSession` 持有
 * （`source`、已封口块、`sealedStart`、`reported`、非前缀替换 reset），这里只把
 * `TextChunksAdvance` 记录映射成本类的 `Advance`，并把非法上限映射成
 * `IllegalArgumentException`（沿用旧构造器行为）。
 */
internal class ChunksSession(maxChars: Int) {
    data class Advance(
        val reset: Boolean,
        /** Chunks newly sealed since the previous call. */
        val newlySealed: List<String>,
        /** The still-growing tail (at most `maxChars` units, may be empty). */
        val tail: String,
    )

    private val native: TextChunksSession = try {
        TextChunksSession(maxChars)
    } catch (_: TextLayoutException) {
        throw IllegalArgumentException("maxChars must be >= 2")
    }

    fun advance(text: String): Advance {
        val result = native.advance(text)
        return Advance(reset = result.reset, newlySealed = result.newlySealed, tail = result.tail)
    }

    fun close() {
        native.close()
    }
}
