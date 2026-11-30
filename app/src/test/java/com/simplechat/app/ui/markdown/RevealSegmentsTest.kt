package com.simplechat.app.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `revealSegments` 的等价性校验：**流式每帧只切片**，结果必须与"对前缀重新切分"逐字一致。
 *
 * 这条性质是整个优化的地基：只要它成立，就不必每帧重跑 `splitMath`
 * （那里面有一次完整的 GFM 解析，见 `MathSplit.kt` 的 `mathExcludedRanges`）。
 */
class RevealSegmentsTest {

    private fun joined(segments: List<ContentSegment>): String =
        segments.joinToString("") { it.visibleSource }

    private val small = buildString {
        appendLine("开头一段正文，包含行内公式 \$a+b\$ 与 **粗体**。")
        appendLine()
        appendLine("$$")
        appendLine("\\int_0^1 x^2 dx")
        appendLine("$$")
        appendLine()
        appendLine("中间 `code` 与 [链接](https://example.com)。")
        appendLine()
        appendLine("\\[ e^{i\\pi} + 1 = 0 \\]")
        appendLine()
        appendLine("---- 结尾 ----")
    }

    private val withFences = buildString {
        appendLine("# 标题")
        appendLine()
        appendLine("```kotlin")
        appendLine("val price = \"\$5 和 \$10\"  // 代码块里的 \$ 不是公式")
        appendLine("```")
        appendLine()
        repeat(6) { i ->
            appendLine("第 $i 段：正文 \$x_$i^2\$ 与 code `` `a\$b` ``，行间：")
            appendLine()
            appendLine("$$\\sum_{k=0}^{$i} k = \\frac{$i($i+1)}{2}$$")
            appendLine()
            appendLine("- 列表项 \$y_$i\$，引用式链接 [文档][r$i]。")
            appendLine()
            appendLine("[r$i]: https://example.com/$i \"标题\"")
            appendLine()
        }
        appendLine("结尾没有换行")
    }

    private fun segmentsKeepLength(source: String) {
        val segments = displayMathSegments(source)
        assertEquals(
            "各段长度之和必须等于原文长度（切分保持长度，才谈得上按字符切片）",
            source.length,
            segments.sumOf { it.sourceLength },
        )
        assertEquals("拼回去必须逐字等于原文", source, joined(segments))
    }

    private fun everyPrefixKeepsText(source: String, step: Int) {
        val segments = displayMathSegments(source)
        var k = 0
        while (k <= source.length) {
            val visible = revealSegments(segments, k)
            assertEquals(
                "limit=$k 时显示的文字必须正好是原文的前 $k 个字符",
                source.substring(0, k),
                joined(visible),
            )
            assertEquals(
                "limit=$k 时不应留下任何超出可见范围的内容",
                k,
                visible.sumOf { it.sourceLength },
            )
            k += step
        }
        assertEquals("limit 超过总长时必须原样返回", segments, revealSegments(segments, source.length))
        assertEquals("limit 超过总长时必须原样返回", segments, revealSegments(segments, source.length + 999))
        assertTrue("limit<=0 时没有可见内容", revealSegments(segments, 0).isEmpty())
    }

    @Test
    fun `segments keep the source length and text`() {
        segmentsKeepLength(small)
        segmentsKeepLength(withFences)
        segmentsKeepLength("")
        segmentsKeepLength("没有公式也没有代码的一行")
    }

    @Test
    fun `every prefix of a short document reveals exactly its own text`() {
        everyPrefixKeepsText(small, step = 1)
    }

    @Test
    fun `every prefix of a fenced document reveals exactly its own text`() {
        everyPrefixKeepsText(withFences, step = 7)
    }

    @Test
    fun `a half revealed formula is plain text, not a formula`() {
        val segments = displayMathSegments(small)
        val full = small.length
        val open = small.indexOf("$$")
        val inside = open + 4

        val cut = revealSegments(segments, inside)
        assertTrue("切在公式中间时不能再出现公式段", cut.none { it is ContentSegment.Formula })
        assertTrue("半个公式必须原样留在文字里", joined(cut).endsWith(small.substring(open, inside)))

        val beforeFormula = revealSegments(segments, open)
        assertTrue("公式之前还没有任何公式段", beforeFormula.none { it is ContentSegment.Formula })
        assertEquals("公式之前的文字一个字都不能多", small.substring(0, open), joined(beforeFormula))

        assertTrue("整篇可见时公式段要回来", revealSegments(segments, full).any { it is ContentSegment.Formula })
    }

    @Test
    fun `documents without display math need no slicing`() {
        val source = "只有行内 \$a+b\$ 与代码 `\$x` 的一段。"
        val segments = displayMathSegments(source)
        assertEquals(1, segments.size)
        assertTrue(segments.single() is ContentSegment.Text)
        assertEquals(source.substring(0, 5), joined(revealSegments(segments, 5)))
        assertEquals(source, joined(revealSegments(segments, source.length)))
    }
}
