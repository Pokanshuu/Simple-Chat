package com.simplechat.app.ui.markdown

import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.TextUnit
import androidx.compose.runtime.staticCompositionLocalOf
import com.hrm.latex.renderer.measure.rememberLatexMeasurer
import com.hrm.latex.renderer.model.LatexConfig
import com.hrm.latex.renderer.model.LatexTheme
import com.mikepenz.markdown.model.markdownAnnotator
import com.mikepenz.markdown.model.markdownInlineContent
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import org.intellij.markdown.MarkdownElementTypes

internal data class InlineMathDocument(val markdown: String, val formulas: Map<String, ContentSegment.Formula>) {
    private val tokens = formulas.keys.firstOrNull()?.dropLastWhile(Char::isDigit)?.let { prefix ->
        Regex("\u0060($prefix\\d+(?: $prefix\\d+)*)\u0060")
    }

    fun forBlock(text: String): InlineMathDocument {
        val entries = tokens?.findAll(text)?.flatMap { it.groupValues[1].split(' ').asSequence() }
            ?.mapNotNull { id -> formulas[id]?.let { id to it } }?.toMap().orEmpty()
        return InlineMathDocument(text, entries)
    }

    fun tokenRanges(text: String): List<IntRange> = tokens?.findAll(text)?.map { it.range }?.toList().orEmpty()

    fun restore(text: String): String = tokens?.replace(text) { match ->
        val ids = match.groupValues[1].split(' ')
        if (ids.all(formulas::containsKey)) ids.joinToString("") { formulas.getValue(it).source } else match.value
    } ?: text
}

/** Keep inline spans inside their original paragraph; only explicit display math splits a block. */
internal fun displayMathSegments(source: String): List<ContentSegment> {
    if (source.isEmpty()) return emptyList()
    if (!source.contains("$$") && !source.contains("\\[") && !source.contains("\\begin{")) return listOf(ContentSegment.Text(source))
    return buildList {
        val paragraph = StringBuilder()
        fun flush() {
            if (paragraph.isEmpty()) return
            add(ContentSegment.Text(paragraph.toString()))
            paragraph.clear()
        }
        for (segment in splitMath(source)) {
            when (segment) {
                is ContentSegment.Text -> paragraph.append(segment.text)
                is ContentSegment.Formula -> if (segment.display) {
                    flush()
                    add(segment)
                } else {
                    paragraph.append(segment.source)
                }
            }
        }
        flush()
    }
}

/** 一段内容在原文里占多少个 UTF-16 字符（[ContentSegment.Formula.source] 含定界符）。 */
internal val ContentSegment.sourceLength: Int
    get() = when (this) {
        is ContentSegment.Text -> text.length
        is ContentSegment.Formula -> source.length
    }

/** 原文里对应的那一段文字：公式取含定界符的原文，而不是 TeX 本体。 */
internal val ContentSegment.visibleSource: String
    get() = when (this) {
        is ContentSegment.Text -> text
        is ContentSegment.Formula -> source
    }

/**
 * 把 [displayMathSegments] 的结果按"可见前缀"截断。
 *
 * ### 为什么可以只切、不必每帧重算
 *
 * `displayMathSegments` **保持长度**：各段的 [sourceLength] 依次相加等于原文长度
 * （`Formula.source` 带定界符，见 [splitMath]）。所以"可见前 k 个字符"落在第几段、
 * 段内切到第几字，都能直接算出来。
 *
 * 而重算的代价很高：`splitMath` 为了排除代码块里的 `$`，会跑一遍完整的 GFM 解析
 * （见 `mathExcludedRanges`）。流式时 reveal 每帧推进几十个字符，整篇重解析是纯浪费 ——
 * 之前的实现正是每帧都把整篇切了一遍。
 *
 * ### 截断的段一律降级成 [ContentSegment.Text]
 *
 * 半个 `$$a+b` 还没闭合，本来就不该渲染成公式 —— 这与"对前缀重新切分"得到的结论一致
 * （见 `RevealSegmentsTest` 的逐前缀校验）。
 *
 * @param limit 本帧可见的字符数；调用方保证它是原文的前缀长度。
 */
internal fun revealSegments(segments: List<ContentSegment>, limit: Int): List<ContentSegment> {
    if (limit <= 0) return emptyList()
    if (segments.sumOf { it.sourceLength } <= limit) return segments
    val out = ArrayList<ContentSegment>(segments.size)
    var shown = 0
    for (segment in segments) {
        if (shown >= limit) break
        val length = segment.sourceLength
        if (shown + length <= limit) {
            out += segment
        } else {
            out += ContentSegment.Text(segment.visibleSource.substring(0, limit - shown))
        }
        shown += length
    }
    return out
}

/** Replace only closed inline math with AST-safe tokens, preserving surrounding Markdown containers. */
internal fun inlineMathDocument(source: String): InlineMathDocument {
    val segments = splitMath(source)
    if (segments.none { it is ContentSegment.Formula && !it.display }) return InlineMathDocument(source, emptyMap())
    var prefix = "SCMATH"
    while (source.contains(prefix)) prefix += "X"
    val formulas = linkedMapOf<String, ContentSegment.Formula>()
    val markdown = buildString {
        var inToken = false
        for (segment in segments) {
            if (segment is ContentSegment.Formula && !segment.display) {
                // Adjacent code-span markers would form a single longer backtick run.
                append(if (inToken) ' ' else '`')
                val id = "$prefix${formulas.size}"
                formulas[id] = segment
                append(id)
                inToken = true
            } else {
                if (inToken) append('`')
                inToken = false
                append(when (segment) {
                    is ContentSegment.Text -> segment.text
                    is ContentSegment.Formula -> segment.source
                })
            }
        }
        if (inToken) append('`')
    }
    return InlineMathDocument(markdown, formulas)
}

internal val LocalInlineMathDocument = staticCompositionLocalOf<InlineMathDocument?> { null }

/** The Markdown engine lays out text and formulas in one paragraph, including inside lists and quotes. */
@Composable
internal fun rememberInlineMath(
    document: InlineMathDocument,
    maxWidth: Int,
    fontSize: TextUnit = MaterialTheme.typography.bodyLarge.fontSize,
): Pair<com.mikepenz.markdown.model.MarkdownAnnotator,
    com.mikepenz.markdown.model.MarkdownInlineContent> {
    val dark = LocalIsDarkTheme.current
    val color = MaterialTheme.colorScheme.onBackground
    val fonts = LocalMarkdownExport.current?.fonts
    val config = remember(dark, color, fonts, fontSize) { LatexConfig(fontSize = fontSize, fontFamilies = fonts,
        theme = if (dark) LatexTheme.dark(color = color) else LatexTheme.light(color = color)) }
    val measurer = rememberLatexMeasurer(config)
    val density = LocalDensity.current
    val presentations = remember(document.formulas) { document.formulas.mapValues { prepareLatexPresentation(it.value.tex) } }
    val measured = remember(presentations, measurer, config, dark, density) {
        presentations.mapNotNull { (id, presentation) ->
            measurer.inlinePresentation(presentation, config, dark, color, density)?.let { id to it }
        }.toMap()
    }
    val exporting = fonts != null
    val inline = remember(measured, maxWidth, density, exporting) {
        measured.mapValues { (_, formula) -> formula.fitWidth(maxWidth, density, exporting) }
    }
    val annotator = remember(document, inline) { markdownAnnotator { content, child ->
        if (child.type != MarkdownElementTypes.CODE_SPAN) false else {
            val tokens = content.substring(child.startOffset, child.endOffset).trim('`').split(' ')
            if (!tokens.all(document.formulas::containsKey)) false else {
                for (token in tokens) {
                    val formula = document.formulas.getValue(token)
                    if (inline.containsKey(token)) {
                        // Compose placeholders cannot cross paragraph boundaries.
                        appendInlineContent(token, formula.source.lineSequence().joinToString(" "))
                    } else append(formula.source)
                }
                true
            }
        }
    } }
    return annotator to markdownInlineContent(inline)
}
