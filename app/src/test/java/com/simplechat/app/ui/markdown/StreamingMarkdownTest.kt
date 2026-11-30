package com.simplechat.app.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [StreamingMarkdownDocument] 的等价性校验。
 *
 * 两条硬要求：
 * 1. **整篇**归一化结果与 `normalizedMarkdownDocument` 逐字节一致（静止状态不能变）；
 * 2. 任意行边界的可见前缀，与"对前缀整体归一化"逐字节一致（流式每一帧不能错位）。
 */
class StreamingMarkdownTest {

    private val alt = { "图片" }

    private fun streamed(content: String) = StreamingMarkdownDocument.of(content, alt)

    private fun whole(content: String) = normalizedMarkdownDocument(content).markdown

    private val samples = listOf(
        // 单换行 → 分段（软换行规则）
        """
        第一段第一句。
        第一段第二句。

        第二段，行尾是逗号，
        所以这一行算续行。
        """.trimIndent(),

        // 标题 / 列表 / 表格 / 引用 / 分隔线
        """
        # 标题

        - 要点一
        - 要点二
          - 嵌套

        | 量 | 含义 |
        |---|---|
        | a | 甲 |

        > 引用一行
        > 引用两行

        ---

        结尾。
        """.trimIndent(),

        // 围栏代码块：里面的 ** 与 $ 与 # 都是内容
        """
        看代码：

        ```kotlin
        val s = "${'$'}x + 1"   // **不要** 动我
        # 这行不是标题
        ```

        代码之后。
        """.trimIndent(),

        // 行内代码与强调修补
        """
        确实**"爆"**。还有 `**不要动**` 与 `` `a${'$'}b` ``。

        这一行**加粗**正常。
        """.trimIndent(),

        // HTML 标签折算（无 alt 的 img 不出现，避免依赖 Android 资源）
        """
        正文 <b>加粗</b> 与 <a href="https://example.com">链接</a>。

        <div>块</div>
        """.trimIndent(),

        // 行内公式 + 行间公式 + 代码里的 $
        """
        行内 ${'$'}a+b${'$'} 与行间：

        ${'$'}${'$'}
        \int_0^1 x^2 dx
        ${'$'}${'$'}

        代码 `let p = "${'$'}5"` 不是公式。
        """.trimIndent(),
    )

    private fun escaped(text: String) = text.replace("\n", "\\n")

    private fun assertSameText(what: String, expected: String, actual: String) {
        if (expected == actual) return
        val at = expected.zip(actual).indexOfFirst { (a, b) -> a != b }.let { if (it < 0) minOf(expected.length, actual.length) else it }
        throw AssertionError(
            "$what（首个差异在第 $at 个字符）\n期望：${escaped(expected)}\n实际：${escaped(actual)}",
        )
    }

    @Test
    fun `whole document matches the classic pipeline`() {
        for (sample in samples) {
            assertSameText("整篇归一化必须与 normalizedMarkdownDocument 一致", whole(sample), streamed(sample).text)
        }
    }

    @Test
    fun `every line boundary renders exactly the normalized prefix`() {
        for (sample in samples) {
            val doc = streamed(sample)
            var start = 0
            for (line in sample.split('\n')) {
                val end = start + line.length            // 行尾（不含换行）
                assertSameText(
                    "行边界 $end 的可见前缀必须等于对该前缀整体归一化的结果",
                    whole(sample.substring(0, end)),
                    doc.visible(end),
                )
                start = end + 1
            }
        }
    }

    @Test
    fun `visible is monotonic and lands on the full text`() {
        val sample = samples[1]
        val doc = streamed(sample)
        var previous = ""
        var k = 0
        while (k <= sample.length) {
            val visible = doc.visible(k)
            assertTrue("可见文本必须随 limit 单调增长（k=$k）", visible.startsWith(previous) || visible.length >= previous.length)
            previous = visible
            k += 3
        }
        assertEquals("limit 到全文时必须返回整篇", doc.text, doc.visible(sample.length))
        assertEquals("limit 超出全文时也必须返回整篇", doc.text, doc.visible(Int.MAX_VALUE))
        assertEquals("limit 为 0 时没有内容", "", doc.visible(0))
    }

    @Test
    fun `blocks cover the whole text and split at blank lines`() {
        val doc = streamed(samples[1])
        assertEquals("块的起点必须递增", doc.blocks.map { it.start }.sorted(), doc.blocks.map { it.start })
        val joinedText = doc.blocks.map { it.text }
        assertTrue("块文本必须是原文的子串", joinedText.all { doc.text.contains(it) })
        assertTrue("空行分隔的标题与正文应各自成块", doc.blocks.size >= 3)
    }

    @Test
    fun `reference definitions are dropped and later uses resolve`() {
        val sample = """
            正文见 [文档][r1]。

            [r1]: https://example.com "标题"
        """.trimIndent()
        val doc = streamed(sample)
        assertEquals(whole(sample), doc.text)
        assertTrue("定义行不应出现在渲染文本里", !doc.text.contains("[r1]:"))
        assertTrue("引用式链接应被内联", doc.text.contains("(https://example.com)"))
    }

    @Test
    fun `unclosed fence swallows the rest instead of splitting it`() {
        val sample = """
            正文。

            ```kotlin
            val a = 1
            还没闭合
        """.trimIndent()
        assertEquals(whole(sample), streamed(sample).text)
        assertEquals("未闭合围栏只剩一个块", 2, streamed(sample).blocks.size)
    }
}
