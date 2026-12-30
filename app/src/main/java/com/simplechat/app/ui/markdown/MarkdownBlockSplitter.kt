package com.simplechat.app.ui.markdown

import com.simplechat.core.renderRanges

/**
 * 把整篇 Markdown 切成「可独立渲染的块」。
 *
 * ### 为什么需要它
 *
 * 流式渲染的瓶颈不在"多久提交一次"，而在**每次提交都重解析整篇**。
 * `Markdown(content = 全文)` 只要有一个字符变了，整篇的 AST 就要重来一遍 ——
 * 一篇五千字的回复，流式期间要整篇解析几十次，每次都伴随着全篇重新排版。
 * 掉帧和"抽一下"都是从这里来的。
 *
 * 切成块之后：**已完成的块文本不再变化**，Compose 按 `key` 跳过它们的重组，
 * 解析器也就不会重解析；只有最后一块随 token 变。解析量从 O(全文) 降到 O(尾块)。
 *
 * 这本质上是**近似**"元素级渲染"：理想做法是按 Markdown 元素类型逐个渲染
 * （标题/段落/代码/表格各一个 composable）。我们改不了第三方库的解析器，
 * 但可以改**喂给它的粒度** —— 一块一次 `Markdown()`，效果同源。
 *
 * ### 与 [normalizeSoftBreaks] 的分工
 *
 * 先 normalize（把裸换行补成空行），再按**空行**切块。两者规则必须一致：
 * normalize 认为"不能插空行"的地方（围栏、表格、缩进续行），
 * 切块时也必须不切，否则同一段内容会被两种规则撕成不同的形状。
 */

/**
 * 一个可独立渲染的 Markdown 块。
 *
 * - [start]：在（已 normalize 的）原文中的起始下标。同时用作稳定 key ——
 *   追加内容时前面各块的 start 不变，Compose 就能跳过它们的重组与重解析。
 * - [text]：原文**子串**（合并同族块时也是原文连续区间），不增不删。
 *
 * 「原文子串、不增不删」这条很要紧：块间距交给外层 Column 给，
 * 不靠 markdown 的块内 padding，所以块文本必须原样。
 */
internal data class MarkdownBlock(
    val start: Int,
    val text: String,
) {
    /** 稳定 key：起始下标在追加时不变。 */
    val key: String get() = "mdblk@$start"
}

/**
 * 切块规则：
 *
 * 1. **空行**是块边界 —— 前提是**不在围栏代码块内部**。
 * 2. 围栏（``` / ~~~）内部**绝不切**：未闭合的围栏会让"剩余全部"成为一个块，
 *    这正是流式中未闭合代码块该有的行为（半截代码不会被拆成正文）。
 * 3. 相邻的**同族块**（列表↔列表、表格行↔表格行）会合并回一个块，
 *    避免把 `- a\n\n- b` 这种「松列表」拆成两个各自从 1 开始的列表。
 *
 * 复杂度 O(n)，n = 字符数。数千字在几十微秒级，扛得住每秒十几次的提交。
 *
 * 切块规则归 Rust `chat-runtime::p13_content::render_ranges`（经 UniFFI
 * `renderRanges` 调用，返回原文 UTF-16 下标区间）；Kotlin 只按区间切片。
 */
internal fun splitMarkdownBlocks(source: String): List<MarkdownBlock> {
    if (source.isEmpty()) return emptyList()
    val ranges = renderRanges(source)
    return List(ranges.size / 2) { i ->
        val start = ranges[2 * i]
        MarkdownBlock(start, source.substring(start, ranges[2 * i + 1]))
    }
}
