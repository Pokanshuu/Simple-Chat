package com.simplechat.app.ui.chat

/**
 * 把长文本切成若干块，每块单独渲染成一个 `Text`。
 *
 * ### 为什么要切
 *
 * 单个 `Text` 的**布局高度有上限**（实测约 5 屏，见 §31）。超出的部分
 * 只是被**画出来**，命中测试那里没有节点 —— 表现是"气泡上半能点、
 * 下半点不动"，长按同样没反应。
 *
 * 而 **AI 回复从来没有这个问题**：Markdown 渲染器本来就把它拆成很多个
 * 短 `Text`（一段一个）。同样的字数，拆开就没事 —— 所以这不是
 * "内容太长"的必然代价，是渲染方式的问题。
 *
 * ### 切法
 *
 * 优先在**换行处**断开；一行本身就超过上限时**硬切**（用户可能粘进一整个
 * 几十万字、中间没有任何换行的段落）。
 *
 * 块与块之间**没有额外间距**（渲染时套一个 `Arrangement.spacedBy(0)` 的 `Column`），
 * 靠换行本身分行。
 *
 * ### 关键细节：块本身**不以换行结尾**
 *
 * `Text("a\n")` 会排成**两行**（第二行是空行），所以如果块以换行结尾，
 * 每个块边界都会多出一行空白。做法是把边界处的"换行游程"整体切出去：
 * 第一个换行由**块边界**本身承担（下一块从下一行开始，恰好换行），
 * 其余换行（空行）留在下一块开头。
 *
 * 例：`"A\n\nB"` 切成 `["A", "\nB"]` —— 第一块 1 行，第二块 2 行（空行 + B），
 * 与原文整段渲染的 3 行完全一致。
 *
 * 纯 Kotlin，有单测（`StreamingTextChunksTest`）。
 */
internal fun textChunks(text: String, maxChars: Int = TEXT_CHUNK_MAX_CHARS): List<String> {
    if (text.isEmpty()) return emptyList()
    val out = mutableListOf<String>()
    var start = 0
    while (true) {
        val (chunk, next) = nextTextChunk(text, start, maxChars)
        if (chunk.isNotEmpty()) out += chunk
        if (next >= text.length) break
        start = next
    }
    return out
}

/**
 * 切出从 [start] 开始的一块，返回 `(块文本, 下一块起点)`。
 *
 * 边界处的换行**不进入**本块；下一个换行（= 块边界本身）被跳过，
 * 后续连续换行（空行）保留在下一块开头。详见 [textChunks] 的说明。
 */
internal fun nextTextChunk(text: String, start: Int, maxChars: Int): Pair<String, Int> {
    val limit = minOf(start + maxChars, text.length)
    if (limit >= text.length) return text.substring(start) to text.length
    val newline = text.lastIndexOf('\n', limit - 1)
    if (newline <= start) {
        // 窗口内没有换行（长段落）：只能硬切，行内换行由下一个 Text 重新排版。
        return text.substring(start, limit) to limit
    }
    // 把边界处的连续换行整段让出去：第一个换行就是块边界，其余是下一块开头的空行。
    var runStart = newline
    while (runStart > start && text[runStart - 1] == '\n') runStart--
    return text.substring(start, runStart) to (runStart + 1)
}

/**
 * 单块的字数上限。
 *
 * 实测单个 `Text` 大约到 **5 屏**（≈1.2 万像素、约 270 行）才开始点不动，
 * 这里取 2000 字 —— 离那个上限有**一个数量级**的余量，同时块数不会多到
 * 影响排版性能（20 万字 = 100 块，仍是可接受的数量级）。
 */
internal const val TEXT_CHUNK_MAX_CHARS = 2000

/**
 * 流式长文本的**增量分块缓存**。
 *
 * 背景：思考内容可以有上万字，流式期间每几十毫秒重来一遍；如果每次都
 * `textChunks(整段)`，等于每帧复制一遍全文（几万字 → 每帧几十 KB），
 * 再让列里所有块重新比较一遍。
 *
 * 关键事实：**流式文本只追加，前面的块边界不会变**。已经"封口"的块可以原样留着，
 * 每次只为还没封口的尾巴重新切 —— 单次成本从 O(全文) 变成 O(单块上限)，
 * 与思考有多长无关。整段被替换（重新生成 / 编辑）时缓存自动作废。
 *
 * 纯 Kotlin，有单测（`StreamingTextChunksTest`）。
 */
internal class StreamingTextChunks(private val maxChars: Int = TEXT_CHUNK_MAX_CHARS) {
    private val sealed = ArrayList<String>()
    private var sealedStart = 0
    private var source = ""

    fun chunksOf(text: String): List<String> {
        // 不是"在上一份基础上追加" → 整段换掉了，缓存作废。
        if (!text.startsWith(source)) {
            sealed.clear()
            sealedStart = 0
        }
        source = text
        // 窗口完整落在已到达文本之内 → 这一块以后不会再变，封口。
        // 与 textChunks 的分支判断保持一致（那里是 limit >= text.length 时不再切）。
        while (sealedStart + maxChars < text.length) {
            val (chunk, next) = nextTextChunk(text, sealedStart, maxChars)
            if (chunk.isNotEmpty()) sealed += chunk
            sealedStart = next
        }
        if (sealedStart >= text.length) return sealed
        // 尾巴每次重取，长度不超过 maxChars。
        return sealed + text.substring(sealedStart)
    }
}
