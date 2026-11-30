package com.simplechat.app.ui.markdown

import org.junit.Test
import kotlin.math.roundToInt

/**
 * 临时基准：量一遍 Markdown 预处理链各段在 JVM 上的耗时。
 *
 * 不是断言型测试（时序断言在 CI 上必然毛刺），只打印表格。
 * 用法：`gradlew :app:testDebugUnitTest --tests "*MarkdownChainBenchTest*" -i`
 */
class MarkdownChainBenchTest {

    private fun sample(paragraphs: Int): String = buildString {
        appendLine("# 长回复基准样本")
        appendLine()
        repeat(paragraphs) { i ->
            appendLine("## 第 $i 节")
            appendLine()
            appendLine("这是一段用于基准测试的正文，包含中文、English mixed text、数字 12345 与标点，")
            appendLine("以及**加粗**、*斜体*、`行内代码`、[行内链接](https://example.com/$i) 这类行内元素。")
            appendLine("行内公式 \$a_$i + b^2 = \\frac{c}{d}\$ 夹在句中，行间公式单独一行：")
            appendLine()
            appendLine("$$\\int_0^1 x^{$i} dx = \\frac{1}{${i + 1}}$$")
            appendLine()
            appendLine("- 要点一：列表项内容")
            appendLine("- 要点二：包含 `code` 与 **粗体**")
            appendLine("  - 嵌套一层，缩进两个空格")
            appendLine()
            appendLine("[ref$i]: https://example.com/ref/$i \"标题 $i\"")
            appendLine()
            appendLine("引用式链接见 [文档][ref$i]，还有自动链接 <https://example.com/auto>。")
            appendLine()
            appendLine("```kotlin")
            appendLine("fun section$i(x: Int): Int {")
            appendLine("    val s = \"\$x + \$i\" // 代码块里的 \$ 不是公式")
            appendLine("    return x * 2")
            appendLine("}")
            appendLine("```")
            appendLine()
        }
    }

    private data class Row(val name: String, val ms: Double)

    private fun timeMs(warmup: Int, rounds: Int, body: () -> Any?): Double {
        repeat(warmup) { body() }
        val samples = DoubleArray(rounds)
        repeat(rounds) { r ->
            val t0 = System.nanoTime()
            body()
            samples[r] = (System.nanoTime() - t0) / 1_000_000.0
        }
        return samples.sorted()[rounds / 2]
    }

    private fun bench(label: String, text: String) {
        val rows = mutableListOf<Row>()
        val imageAlt = { "图片" }

        rows += Row("resolveReferenceLinks", timeMs(5, 15) { resolveReferenceLinks(text) })
        rows += Row("fixEmphasisFlanking", timeMs(5, 15) { fixEmphasisFlanking(text) })
        rows += Row("normalizeHtml", timeMs(5, 15) { normalizeHtml(text, imageAlt) })
        rows += Row("normalizeSoftBreaks", timeMs(5, 15) { normalizeSoftBreaks(text) })
        rows += Row("normalizeListIndent", timeMs(5, 15) { normalizeListIndent(text) })
        rows += Row("splitMath", timeMs(5, 15) { splitMath(text) })
        rows += Row("streamingLinkBoundaries", timeMs(5, 15) { streamingLinkBoundaries(text) })
        rows += Row("splitMarkdownBlocks", timeMs(5, 15) { splitMarkdownBlocks(text) })
        rows += Row("full: html+soft+blocks", timeMs(5, 15) {
            splitMarkdownBlocks(normalizeSoftBreaks(normalizeHtml(text, imageAlt)))
        })
        val flavour = org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor()
        val fullSegments = displayMathSegments(text)
        rows += Row("displayMathSegments(旧/帧)", timeMs(5, 15) { displayMathSegments(text) })
        rows += Row("revealSegments(新/帧)", timeMs(5, 15) { revealSegments(fullSegments, text.length - 1) })
        rows += Row("normalizeDoc(仍/帧)", timeMs(5, 15) { normalizedMarkdownDocument(text) })
        // 后一半：整篇归一化只做一次（每 token），每帧只裁可见前缀
        val streamDoc = StreamingMarkdownDocument.of(text) { "图片" }
        rows += Row("streamDoc.of(每 token)", timeMs(3, 7) { StreamingMarkdownDocument.of(text) { "图片" } })
        rows += Row("streamDoc.visible(每帧)", timeMs(5, 15) { streamDoc.visible(text.length / 2) })
        // normalizeDoc 拆开：看这 6 ms 里谁占大头
        val inlineDoc = inlineMathDocument(text)
        rows += Row(" ├ inlineMathDocument", timeMs(5, 15) { inlineMathDocument(text) })
        rows += Row(" ├ normalizeHtml", timeMs(5, 15) { normalizeHtml(inlineDoc.markdown, imageAlt) })
        val htmlDone = normalizeHtml(inlineDoc.markdown, imageAlt)
        rows += Row(" ├ normalizeSoftBreaks", timeMs(5, 15) { normalizeSoftBreaks(htmlDone) })
        val softDone = normalizeSoftBreaks(htmlDone)
        rows += Row(" └ splitMarkdownBlocks", timeMs(5, 15) { splitMarkdownBlocks(softDone) })
        rows += Row("GFMFlavourDescriptor()", timeMs(5, 15) { org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor() })
        rows += Row("parse (shared flavour)", timeMs(5, 15) {
            org.intellij.markdown.parser.MarkdownParser(flavour).buildMarkdownTreeFromString(text)
        })
        rows += Row("parse (new flavour)", timeMs(5, 15) {
            org.intellij.markdown.parser.MarkdownParser(org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor())
                .buildMarkdownTreeFromString(text)
        })
        val formula = "\\frac{\\sqrt{a_1^2 + b_1^2}}{\\sum_{i=0}^{n} \\left( x_i - \\bar{x} \\right)^2}"
        rows += Row("prepareLatexPresentation", timeMs(5, 15) { prepareLatexPresentation(formula) })

        val total = rows.filter { it.name !in setOf("prepareLatexPresentation") && !it.name.startsWith("full") }
            .sumOf { it.ms }

        println()
        println("=== $label：${text.length} 字符，${text.count { it == '\n' } + 1} 行（每段中位数 ms）===")
        for (r in rows) {
            println("  %-26s %8.3f".format(r.name, r.ms))
        }
        println("  %-26s %8.3f".format("(各段相加)", total))
    }

    @Test
    fun `print markdown chain timings`() {
        bench("小消息 3 段", sample(3))
        bench("中消息 20 段", sample(20))
        bench("长消息 80 段", sample(80))
        println("== done ==")
    }
}
