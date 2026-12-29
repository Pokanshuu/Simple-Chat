package com.simplechat.app.ui.markdown

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.Text
import com.simplechat.app.ui.common.SimpleDialogTextAction
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import com.simplechat.app.R
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalDensity
import com.hrm.latex.renderer.measure.rememberLatexMeasurer
import com.hrm.latex.renderer.model.LatexConfig
import com.hrm.latex.renderer.model.LatexTheme
import com.simplechat.app.ui.theme.LocalIsDarkTheme

/**
 * 带公式渲染的正文：按 [splitMath] 把内容切成文本段与公式段，交替渲染。
 *
 * - 文本段交给 [MarkdownText]（原有的一整套 Markdown / 代码块 / 流式渲染都不变）
 * - 公式段交给 `latex-renderer`（Compose 原生 Canvas 渲染，**不用 WebView**）
 *
 * ### 为什么不用 WebView + KaTeX
 * 每个公式一个 WebView 实例，在长消息列表里滚动会明显掉帧 —— 而那正是本项目
 * 要解决的第一个问题（见 PRD「轻量流畅是第一要义」）。原生 Canvas 渲染没有这层开销。
 *
 * 行内公式由 Markdown 的 AnnotatedString 与原生 InlineTextContent 连续排版，
 * 保留引用、列表、标题和标点。只有显式行间公式作为独立公式块渲染。
 */
@Composable
fun MarkdownWithMath(
    content: String,
    modifier: Modifier = Modifier,
    streaming: Boolean = false,
) {
    // 一个回复共用同一条显示进度。公式闭合或插入新段落时继续沿用这条进度。
    val revealed = rememberSmoothReveal(streaming = streaming, value = content, markdownLinks = true)
    /*
     * 切分只在 **content 变化时**做一次，reveal 每帧只把结果按可见长度截断。
     *
     * `displayMathSegments` 内部要跑一遍完整的 GFM 解析（为了跳过代码块里的 `$`），
     * 长回复上是毫秒级；而 reveal 每帧只推进几十个字符。原先 `remember(revealed)`
     * 让这遍解析跟着帧率跑，等于每帧重解析整篇。现在每来一个 token 才切一次。
     */
    val segments = remember(content) { displayMathSegments(content) }
    val visible = remember(segments, revealed.length) { revealSegments(segments, revealed.length) }
    if (visible.none { it is ContentSegment.Formula }) {
        // 长正文的流式中途走逐行增量路径：整篇归一化只做一次，每帧只裁可见前缀。
        if (streaming && content.length >= StreamingMarkdownMinChars) {
            StreamingMarkdownText(content = content, limit = revealed.length, modifier = modifier)
        } else {
            MarkdownText(
                content = revealed,
                modifier = modifier,
                streaming = streaming,
            )
        }
        return
    }

    val fontSize = MaterialTheme.typography.bodyLarge.fontSize
    val categoryTextColor = com.simplechat.app.ui.theme.LocalTypographyTextColor.current
    /*
     * 公式主题：**透明底 + 正文色**。
     *
     * ⚠️ 不能用库的 `LatexTheme.material3()` —— 那个会把 `colorScheme.surface`
     * 当作公式画布底色（浅色下是纯白、深色下是卡片灰），于是每段公式后面
     * 拖着一整条色块（真机反馈的灰底就是这么来的）。官方 KaTeX 是透明底。
     *
     * 也不能用 `LatexTheme.auto()`：它按**系统**深浅色选色板，而本项目允许
     * 强制浅色 / 深色，两者可能不一致 —— 会出现"深色页面上一段黑公式"。
     */
    val dark = LocalIsDarkTheme.current
    val textColor = categoryTextColor ?: MaterialTheme.colorScheme.onBackground
    val latexTheme = remember(dark, textColor) {
        if (dark) LatexTheme.dark(color = textColor) else LatexTheme.light(color = textColor)
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        visible.forEachIndexed { index, segment ->
            when (segment) {
                is ContentSegment.Text -> MarkdownText(
                    content = segment.text,
                    streaming = streaming && index == visible.lastIndex,
                )

                is ContentSegment.Formula -> CompatibleFormula(segment, LatexConfig(fontSize = fontSize, theme = latexTheme))
            }
        }
    }
}

@Composable
private fun CompatibleFormula(segment: ContentSegment.Formula, config: LatexConfig) {
    if (LocalMarkdownExport.current != null) {
        ExportFormula(segment.tex, segment.source, config.fontSize)
        return
    }
    val prepared by produceState<LatexPresentation?>(null, segment.tex) {
        value = withContext(Dispatchers.Default) { prepareLatexPresentation(segment.tex) }
    }
    val presentation = prepared
    var sourceVisible by remember(segment.source) { mutableStateOf(false) }
    val dark = LocalIsDarkTheme.current
    val color = MaterialTheme.colorScheme.onBackground
    val density = LocalDensity.current
    val measurer = rememberLatexMeasurer(config)
    val inline = remember(measurer, presentation, config, dark, color, density) {
        presentation?.let { measurer.inlinePresentation(it, config, dark, color, density) }
    }
    val style = MaterialTheme.typography.bodyLarge
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        if (presentation?.simplified == true && inline != null) DisableSelection {
            SimpleDialogTextAction(
                text = stringResource(if (sourceVisible) R.string.latex_show_rendered else R.string.latex_compatible_source),
                ink = MaterialTheme.colorScheme.primary,
                onClick = { sourceVisible = !sourceVisible },
                style = MaterialTheme.typography.labelLarge,
            )
        }
        if (inline != null && !sourceVisible) {
            FormulaInlineText(inline, segment.source, style, Modifier.horizontalScroll(rememberScrollState()))
        } else {
            if (presentation != null && inline == null) DisableSelection {
                Text(stringResource(R.string.latex_source_fallback), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(segment.source, style = style.copy(fontFamily = FontFamily.Monospace))
        }
    }
}
