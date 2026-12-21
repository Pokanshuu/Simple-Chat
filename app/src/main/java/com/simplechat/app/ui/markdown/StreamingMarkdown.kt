package com.simplechat.app.ui.markdown

import com.simplechat.app.R
import com.simplechat.app.data.Res

/**
 * 流式渲染的"整篇只算一次"文档。
 *
 * ### 它解决什么
 *
 * 流式时 reveal 每帧推进几十个字符，而 `normalizedMarkdownDocument(前缀)` 会把
 * **整篇**重新走一遍：行内公式占位、引用式链接内联、强调修补、标签折算、空行折叠、软换行补空行。
 * 一帧几十个字符的增量，却要付整篇的账。
 *
 * 这里把同一套规则**逐行**执行：一行只算一次，结果按行缓存；每帧只重算"正在显示的那一行"
 * 的可见前缀（[visible]）。规则与全量版逐条对应，等价性由 `StreamingMarkdownTest` 校验。
 *
 * ### 只用在流式中途
 *
 * 定稿（`streaming = false`）仍走 [normalizedMarkdownDocument] 的原有路径，
 * 所以**静止状态的渲染与以前逐字节一致**；这里是"中途帧"的加速，不是换渲染器。
 *
 * @param inline 行内公式占位后的文档（`SCMATH*` 标记 + 公式表）
 * @param text   完成归一化的全文（各行的拼接，含补出来的空行）
 * @param blocks [text] 切好的块，供渲染按块跳过
 */
internal class StreamingMarkdownDocument private constructor(
    private val content: String,
    private val imageAlt: () -> String,
    private val refs: ReferenceDefinitions,
    private val tokenPrefix: String,
    private val formulas: MutableMap<String, ContentSegment.Formula>,
    val inline: InlineMathDocument,
    val text: String,
    val blocks: List<MarkdownBlock>,
    private val lineOriginalStart: IntArray,
    private val lineMappedStart: IntArray,
    private val lineInFence: BooleanArray,
    private val lineTokenStart: IntArray,
) {
    /**
     * 原文前 [limit] 个字符在**归一化文本**里对应到哪儿，返回那一段。
     *
     * 行边界之前的整行直接用缓存；落在行中间的那一行，把该行的可见前缀重新走一遍
     * 单行规则（公式占位 → 引用内联 → 强调修补 → 标签折算）—— 一行几十个字符，量级可以忽略。
     */
    /** 这份文档对应的原文长度：可见长度超过它时，说明还在等下一份文档。 */
    val contentLength: Int get() = content.length

    fun visible(limit: Int): String {
        val (head, partial) = visibleParts(limit)
        return head + partial
    }

    /**
     * 可见部分的**归一化偏移**（[text] 里的下标）。
     *
     * 渲染层只需要这个下标：拿它去裁 [blocks] 即可，不必每帧把整篇前缀复制一遍
     * （24 k 字符的回复每帧复制 24 k，光这一项就够吃满一帧的分配预算）。
     */
    fun visibleOffset(limit: Int): Int {
        if (limit <= 0) return 0
        if (limit >= content.length) return text.length
        val line = lineIndexAt(limit)
        val mapped = lineMappedStart[line].coerceIn(0, text.length)
        return mapped + normalizePartialLine(line, content.substring(lineOriginalStart[line], limit)).length
    }

    /** 只保留 [offset] 之前的块；跨越 offset 的那一块按 offset 截断。 */
    fun blocksUpTo(offset: Int): List<MarkdownBlock> {
        if (offset <= 0) return emptyList()
        if (offset >= text.length) return blocks
        val out = ArrayList<MarkdownBlock>(blocks.size)
        for (block in blocks) {
            if (block.start >= offset) break
            val end = block.start + block.text.length
            out += if (end <= offset) block else MarkdownBlock(block.start, block.text.substring(0, offset - block.start))
        }
        return out
    }

    /** 已提交的行 + 落在行内的可见前缀。 */
    private fun visibleParts(limit: Int): Pair<String, String> {
        if (limit <= 0) return "" to ""
        if (limit >= content.length) return text to ""
        val line = lineIndexAt(limit)
        val mapped = lineMappedStart[line].coerceIn(0, text.length)
        return text.substring(0, mapped) to normalizePartialLine(line, content.substring(lineOriginalStart[line], limit))
    }

    /** 单行的可见前缀：规则与构建时那一行一致，只是只处理前 [partial] 个字符。 */
    private fun normalizePartialLine(line: Int, partial: String): String {
        if (lineInFence[line]) return partial                       // 围栏内部原样
        if (isReferenceDefinition(partial)) return ""               // 定义行不显示
        var s = inlineTokens(partial, tokenPrefix, formulas, lineTokenStart[line]).first
        s = refs.rewrite(s)
        s = fixEmphasisFlanking(s)
        s = transformOutsideFences(s, imageAlt)
        return s
    }

    /** 原文偏移落在第几行（二分）。 */
    private fun lineIndexAt(offset: Int): Int {
        var low = 0
        var high = lineOriginalStart.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (lineOriginalStart[mid] <= offset) low = mid else high = mid - 1
        }
        return low
    }

    companion object {
        /** 逐行归一化，规则与 [normalizedMarkdownDocument] 一致（见类注释的等价性说明）。 */
        fun of(content: String, imageAlt: () -> String = { Res.get(R.string.md_image) }): StreamingMarkdownDocument {
            val lines = content.split('\n')

            // 引用定义：全量版是"先收全文定义、再改写每一行"，这里同序。
            val refs = ReferenceDefinitions()
            for (line in lines) refs.collect(line)
            val tokenPrefix = tokenPrefixFor(content)
            val formulas = LinkedHashMap<String, ContentSegment.Formula>()

            val lineOriginalStart = IntArray(lines.size)
            run {
                var acc = 0
                for (i in lines.indices) {
                    lineOriginalStart[i] = acc
                    acc += lines[i].length + 1
                }
            }

            // 第一遍：逐行归一化（公式占位 → 引用内联 → 强调修补 → 标签折算 → 折叠空行）
            // 每条记录记下"处理完这一行之后是否还在围栏里"：补软换行时要用（围栏内不补）
            val mapped = ArrayList<Triple<Int, String, Boolean>>(lines.size)
            val lineInFence = BooleanArray(lines.size)
            val lineTokenStart = IntArray(lines.size)
            var fence: String? = null
            var lastBlank = false
            var tokenId = 0
            for ((i, line) in lines.withIndex()) {
                lineInFence[i] = fence != null
                lineTokenStart[i] = tokenId
                val marker = fenceMarkerOf(line.trimStart())
                if (marker != null) {
                    when {
                        fence == null -> fence = marker
                        marker == fence -> fence = null
                    }
                    lastBlank = false
                    mapped += Triple(i, line, fence != null)
                    continue
                }
                if (fence != null) {
                    lastBlank = false
                    mapped += Triple(i, line, true)
                    continue
                }
                if (isReferenceDefinition(line)) continue           // 定义行删掉
                val tokenized = inlineTokens(line, tokenPrefix, formulas, tokenId)
                tokenId = tokenized.second
                var s = refs.rewrite(tokenized.first)
                s = fixEmphasisFlanking(s)
                s = transformOutsideFences(s, imageAlt)
                mapped += Triple(i, s, false)
            }

            // 第二遍：把每条记录摊平（标签折算是可能一行变多行的），统一折叠连续空行、
            // 补软换行，并记下每个原文行在归一化文本里的起点。
            val out = StringBuilder(content.length + 64)
            val lineMappedStart = IntArray(lines.size) { -1 }
            var emittedAny = false
            var lastEmittedBlank = false
            var previousText = ""
            var previousInFence = false
            for (entry in mapped) {
                val (originalLine, text, inFence) = entry
                var firstSubLine = true
                for (lineText in text.split('\n')) {
                    val blank = lineText.isBlank() && !inFence
                    if (blank && lastEmittedBlank) continue             // 连续空行折叠成一个
                    if (emittedAny) {
                        out.append('\n')
                        // 与 normalizeSoftBreaks 同一条规则：围栏内不补，围栏外按行尾判断
                        if (!previousInFence && !inFence && needsSoftBreak(previousText, lineText)) out.append('\n')
                    }
                    if (firstSubLine) lineMappedStart[originalLine] = out.length
                    out.append(lineText)
                    emittedAny = true
                    lastEmittedBlank = blank
                    previousText = lineText
                    previousInFence = inFence
                    firstSubLine = false
                }
            }
            val text = out.toString()
            // 没出现在 mapped 里的行（引用定义、被折叠的连续空行）：落到下一行的起点
            var next = text.length
            for (i in lines.indices.reversed()) {
                if (lineMappedStart[i] < 0) lineMappedStart[i] = next else next = lineMappedStart[i]
            }

            val inline = InlineMathDocument(text, formulas)
            return StreamingMarkdownDocument(
                content = content,
                imageAlt = imageAlt,
                refs = refs,
                tokenPrefix = tokenPrefix,
                formulas = formulas,
                inline = inline,
                text = text,
                blocks = splitMarkdownBlocks(text),
                lineOriginalStart = lineOriginalStart,
                lineMappedStart = lineMappedStart,
                lineInFence = lineInFence,
                lineTokenStart = lineTokenStart,
            )
        }

        /** 令牌前缀要避开正文里已有的字符串，规则与 [inlineMathDocument] 一致。 */
        private fun tokenPrefixFor(source: String): String {
            var prefix = "SCMATH"
            while (source.contains(prefix)) prefix += "X"
            return prefix
        }

        /**
         * 把一行的**已闭合**行内公式换成 `` `SCMATH<n>` `` 令牌。
         *
         * 与 [inlineMathDocument] 的令牌写法逐字一致（相邻公式共用一对反引号、中间一个空格），
         * 只是作用范围是一行，且编号从 [firstId] 起 —— 逐行调用时编号才能与整篇一致。
         *
         * @return 令牌化后的行，以及下一个可用编号
         */
        private fun inlineTokens(
            line: String,
            prefix: String,
            formulas: MutableMap<String, ContentSegment.Formula>,
            firstId: Int,
        ): Pair<String, Int> {
            if (line.isEmpty()) return line to firstId
            val segments = splitMath(line)
            if (segments.none { it is ContentSegment.Formula && !it.display }) return line to firstId
            val out = StringBuilder(line.length + 16)
            var inToken = false
            var id = firstId
            for (segment in segments) {
                if (segment is ContentSegment.Formula && !segment.display) {
                    // 相邻代码段标记会连成更长的反引号串，所以中间补一个空格
                    out.append(if (inToken) ' ' else '`')
                    val token = "$prefix${id++}"
                    formulas[token] = segment
                    out.append(token)
                    inToken = true
                } else {
                    if (inToken) out.append('`')
                    inToken = false
                    out.append(segment.visibleSource)
                }
            }
            if (inToken) out.append('`')
            return out.toString() to id
        }
    }
}
