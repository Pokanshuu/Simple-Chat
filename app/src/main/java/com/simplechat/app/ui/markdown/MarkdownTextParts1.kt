package com.simplechat.app.ui.markdown

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import com.simplechat.app.ui.chat.preferHorizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import com.mikepenz.markdown.compose.LocalMarkdownInlineContent
import com.mikepenz.markdown.compose.LocalMarkdownAnnotator
import com.mikepenz.markdown.compose.LocalBulletListHandler
import com.mikepenz.markdown.compose.components.MarkdownComponent
import com.mikepenz.markdown.compose.components.MarkdownComponentModel
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownDivider
import com.mikepenz.markdown.compose.elements.MarkdownText as LibraryMarkdownText
import com.mikepenz.markdown.compose.elements.MarkdownCodeBlock
import com.mikepenz.markdown.compose.extendedspans.ExtendedSpans
import com.mikepenz.markdown.compose.extendedspans.RoundedCornerSpanPainter
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.markdownDimens
import com.mikepenz.markdown.model.markdownExtendedSpans
import com.mikepenz.markdown.model.markdownPadding
import com.mikepenz.markdown.model.parseMarkdown
import com.simplechat.app.R
import com.simplechat.app.data.LocaleHelper
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.CopyIconButton
import com.simplechat.app.ui.theme.CodeTextStyle
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.markdownBodyStyle
import com.simplechat.app.ui.theme.MarkdownHeadingStyles
import com.simplechat.app.ui.theme.MarkdownInlineCodeStyle
import com.simplechat.app.ui.theme.MarkdownTableStyle
import com.simplechat.app.ui.theme.tokens.AppTheme
import dev.simpleui.android.styledClickable
import com.simplechat.app.ui.theme.SimpleChatTypography
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.flavours.gfm.GFMElementTypes.HEADER
import org.intellij.markdown.flavours.gfm.GFMElementTypes.ROW
import org.intellij.markdown.flavours.gfm.GFMTokenTypes.CELL


@Composable
internal fun MarkdownBlockView(math: InlineMathDocument, isTail: Boolean) {
    val text = math.markdown
    val colors = LocalChatColors.current
    val scheme = MaterialTheme.colorScheme

    // 正文样式按语种分档（多语言 §4：中文两端对齐、西文左对齐）。
    // 两份样式都是常量，不产生分配；也不进参数 —— 参数变了就不会跳过重组。
    val baseBodyStyle = markdownBodyStyle(LocaleHelper.isCjkUi(LocalContext.current))
    val categoryColor = com.simplechat.app.ui.theme.LocalTypographyTextColor.current
    val bodyStyle = if (categoryColor == null) baseBodyStyle else baseBodyStyle.copy(color = categoryColor)

    // 同步解析（见 MarkdownStateCache 的说明）：高度第一次测量就是真实的。
    val state = remember(math.markdown, isTail) {
        if (isTail) parseMarkdown(math.markdown) else markdownStateOf(math.markdown)
    }
    // A code card can shrink on purpose, including when it first becomes collapsible.
    // Keeping the earlier block height would leave empty space under the folded card.
    val modifier = if (isTail && state is State.Success && remember(state) { !state.node.containsCodeFence() }) {
        Modifier.retainMinHeightWhileStreaming()
    } else {
        Modifier
    }
    if (isTail && math.formulas.isEmpty() && state is State.Success &&
        LocalSearchHighlight.current == null && LocalMarkdownExport.current == null &&
        remember(state) { isLiteralParagraph(text, state.node) }
    ) {
        StreamingProse(text = text, style = bodyStyle, color = scheme.onBackground, modifier = modifier)
        return
    }
    val inlineMath = if (math.formulas.isNotEmpty()) rememberInlineMath(math, Constraints.Infinity) else null

    /*
     * 符号与引用条的颜色跟主题走，**字号/行高必须与正文一致**：
     * 符号与正文并排放在 Row 顶部，字号不同基线就错开
     * （真机反馈：无序符号和正文不对齐、数字大一圈）。
     * 符号列的具体排版在 [MarkdownListLayout] 里，这里只提供样式。
     */
    val markerStyle = markdownMarkerStyle()
    // 引用条的颜色取自 `quote` 的 color，正文仍走 paragraph（官方就是灰竖线 + 正常正文色）
    val quoteStyle = bodyStyle.copy(color = colors.markdownQuoteBar)

    // 行内代码的胶囊形状/留白只能由 ExtendedSpans 画（SpanStyle 不支持 padding）。
    // ⚠️ 必须**每个块各建一个**：它内部持有 lastLayout 的绘制指令（可变状态），
    // 全局共用一个实例时，A 块的指令会被画到 B 块上 —— 表现就是"公式/标题后面
    // 莫名多出灰色方块"（真机反馈的浅灰 / 深灰色块）。
    val extendedSpans = markdownExtendedSpans {
        val searchPainter = rememberSearchSpanPainter()
        val citationPainter = rememberCitationChipPainter()
        val selectionPainter = rememberSelectionLayoutPainter()
        remember(searchPainter, citationPainter, selectionPainter) {
                val backgroundPainter = RoundedCornerSpanPainter(
                    cornerRadius = 3.sp,
                    /*
                     * ⚠️ 上下各留 5sp 的"负空间"（margin）把胶囊**收进文字行内**。
                     *
                     * 库给的 `box` 是**整行行框**（行高 30sp），而行内代码只有 15sp：
                     * margin 给 0 时画出来是一个比字高一倍的灰色大块（真机截图里
                     * "1.0.0" 那个方块），比没画还难看。官方 Web 的胶囊只包住字身。
                     */
                    padding = RoundedCornerSpanPainter.TextPaddingValues(horizontal = 2.sp, vertical = 0.sp),
                    topMargin = 5.sp,
                    bottomMargin = 5.sp,
                )
            ExtendedSpans(*listOfNotNull(backgroundPainter, citationPainter, searchPainter, selectionPainter).toTypedArray())
        }
    }

    CompositionLocalProvider(
        LocalBulletListHandler provides BulletMarkers,
        LocalInlineMathDocument provides math,
    ) {
        Markdown(
            state,
            // 大标题（h1–h3）上方补白：官方 32px，块间距已给 16dp，这里再补 16dp
            modifier = modifier.padding(top = headingTopGap(text)),
            colors = markdownColor(
                text = categoryColor ?: scheme.onBackground,
                codeBackground = colors.markdownCodeBlock,
                inlineCodeBackground = colors.markdownInlineCode,
                dividerColor = colors.markdownRule,
                // 官方表格没有整块底色，只有行间横线；这里也不画卡片
                tableBackground = Color.Transparent,
            ),
            /*
             * 段落间距：官方 `margin: 16px 0`（相邻段落折叠后仍是 16px）。
             *
             * 分块渲染之后这 16dp 由**外层 Column**（[MarkdownBlockColumnGap]）统一给，
             * 库自己那一层置 0 —— 两边都给就叠成 24dp，长文读起来"一段一段断开"。
             */
            padding = markdownPadding(
                block = 0.dp,
                /*
                 * 列表：块级上下留白由外层 Column 统一给（官方 ul/ol 上下 16px）；
                 * 项距、符号列宽、嵌套缩进全部由自绘列表 [MarkdownListLayout] 控制，
                 * 库这几个参数因此都置 0（留着会与自绘那份叠加）。
                 */
                list = 0.dp,
                listItemTop = 0.dp,
                listItemBottom = 0.dp,
                listIndent = 0.dp,
                codeBlock = PaddingValues(start = AppTheme.tokens.space.card, end = AppTheme.tokens.space.card, top = 8.dp, bottom = 12.dp),
                // 引用：官方 border-left 2px + padding-left 14px，没有额外上下内边距
                blockQuote = PaddingValues(start = 16.dp),
                blockQuoteText = PaddingValues(0.dp),
                blockQuoteBar = PaddingValues.Absolute(left = 0.dp, right = 0.dp),
            ),
            dimens = markdownDimens(
                dividerThickness = 1.dp,
                codeBackgroundCornerSize = AppTheme.tokens.shapes.soft,
                blockQuoteThickness = 2.dp,
                // 官方单元格 10/16 的内边距；库只支持统一值，取中间 12dp 近似
                tableCellPadding = 12.dp,
                // 列宽是库的"等宽列"参数：官方按内容宽度排，库做不到，取小一点让两列表格不发散
                tableCellWidth = 120.dp,
                tableCornerSize = 0.dp,
            ),
            extendedSpans = extendedSpans,
            annotator = inlineMath?.first ?: com.mikepenz.markdown.model.markdownAnnotator(),
            inlineContent = inlineMath?.second ?: com.mikepenz.markdown.model.markdownInlineContent(),
            animations = com.mikepenz.markdown.model.markdownAnimations { this },
            typography = markdownTypography(
                h1 = MarkdownHeadingStyles[0],
                h2 = MarkdownHeadingStyles[1],
                h3 = MarkdownHeadingStyles[2],
                h4 = MarkdownHeadingStyles[3],
                h5 = MarkdownHeadingStyles[4],
                h6 = MarkdownHeadingStyles[5],
                // 正文与流式阶段用**同一个**样式，否则定稿瞬间字号会跳一下
                text = bodyStyle,
                paragraph = bodyStyle,
                quote = quoteStyle,
                ordered = markerStyle,
                bullet = markerStyle,
                list = bodyStyle,
                table = MarkdownTableStyle,
                code = CodeTextStyle,
                inlineCode = MarkdownInlineCodeStyle,
                alertTitle = SimpleChatTypography.titleSmall,
                // 官方链接：品牌色、默认无下划线（悬停才加）。移动端没有 hover，
                // 下划线常驻会让中文正文里到处是"着重线"，很吵。
                textLink = TextLinkStyles(style = SpanStyle(color = scheme.primary)),
            ),
            components = selectionMeasuredComponents(rememberSearchableMarkdownComponents(widthAwareMathComponents(markdownComponents(
                codeFence = collapsibleCodeFence,
                codeBlock = indentedCodeBlock,
                table = adaptiveTable,
                blockQuote = continuousMarkdownQuote,
                unorderedList = markdownBulletList,
                orderedList = markdownOrderedList,
                checkbox = taskCheckbox,
                horizontalRule = spacedHorizontalRule,
            )))),
        )
    }
}


/** Lists and quotes can be narrower than the Markdown block that owns the formula map. */
internal fun widthAwareMathComponents(original: com.mikepenz.markdown.compose.components.MarkdownComponents) =
    object : com.mikepenz.markdown.compose.components.MarkdownComponents by original {
        override val text = widthAwareMath(original.text)
        override val paragraph = widthAwareMath(original.paragraph)
        override val heading1 = widthAwareMath(original.heading1)
        override val heading2 = widthAwareMath(original.heading2)
        override val heading3 = widthAwareMath(original.heading3)
        override val heading4 = widthAwareMath(original.heading4)
        override val heading5 = widthAwareMath(original.heading5)
        override val heading6 = widthAwareMath(original.heading6)
        override val setextHeading1 = widthAwareMath(original.setextHeading1)
        override val setextHeading2 = widthAwareMath(original.setextHeading2)
    }


internal fun widthAwareMath(original: MarkdownComponent): MarkdownComponent = { model ->
    val document = LocalInlineMathDocument.current
    val math = remember(document, model.content, model.node) {
        if (document == null || document.formulas.isEmpty()) null
        else document.forBlock(model.content.substring(model.node.startOffset, model.node.endOffset))
    }
    if (math == null || math.formulas.isEmpty()) original(model)
    else BoxWithConstraints {
        val inherited = LocalMarkdownInlineContent.current.inlineContent
        val exporting = LocalMarkdownExport.current != null
        val density = LocalDensity.current
        val width = constraints.maxWidth
        val fitted = remember(inherited, math.formulas.keys, width, density, exporting) {
            inherited.filterKeys(math.formulas::containsKey).mapValues { (_, formula) ->
                formula.fitWidth(width, density, exporting)
            }
        }
        val inline = com.mikepenz.markdown.model.markdownInlineContent(fitted)
        CompositionLocalProvider(LocalMarkdownInlineContent provides inline) { original(model) }
    }
}


internal fun ASTNode.containsCodeFence(): Boolean =
    type == MarkdownElementTypes.CODE_FENCE || children.any { it.containsCodeFence() }


/** 大标题上方补白（见 [MarkdownBlockView]）。 */
internal fun headingTopGap(text: String): Dp {
    val firstLine = text.trimStart()
    return if (
        firstLine.startsWith("# ") || firstLine.startsWith("## ") || firstLine.startsWith("### ")
    ) {
        16.dp
    } else {
        0.dp
    }
}


/**
 * 块间距（**外层 Column 那一层**）：块与块之间统一 16dp。
 *
 * 官方 Markdown 的段落是 `margin: 16px 0`，相邻段落折叠后仍是 16px。
 * 分块渲染之后，库内那层（`markdownPadding.block`）**置 0**，
 * 全部由这里给 —— 否则两份叠加成 24dp，长文读起来"一段一段断开"。
 *
 * 唯一例外是大标题（h1–h3）：官方上边距 32px，见 [headingTopGap] 补的那 16dp。
 */

internal val MarkdownBlockColumnGap = 16.dp


// ══════════════════════════════════════════════════════════
//  代码块：语言标签 + 复制 + 超长折叠
// ══════════════════════════════════════════════════════════

/** 超过这个行数就收起来，避免一段代码吃掉整屏。 */
internal const val CollapseLineThreshold = 20


/** 收起时代码区保留的高度（约 12 行等宽文字）。 */
internal val CollapsedCodeHeight = 300.dp


/**
 * 水平分割线：官方 `margin: 32px 0`。
 *
 * 外层 Column 已经给 16dp，块内再补 16dp —— 上下各 32dp。
 */

internal val spacedHorizontalRule: MarkdownComponent = { _ ->
    Column {
        Spacer(Modifier.height(16.dp))
        MarkdownDivider()
        Spacer(Modifier.height(16.dp))
    }
}


/** Content-sized columns share one horizontal scroller, so headers and body remain aligned. */
internal val adaptiveTable: MarkdownComponent = { model ->
    val exporting = LocalMarkdownExport.current
    val style = model.typography.table
    val header = remember(model.node) { model.node.findChildOfType(HEADER) }
    val rows = remember(model.node) { model.node.children.filter { it.type == ROW } }
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val inlineMath = LocalMarkdownInlineContent.current.inlineContent
    val columnWidths = exporting?.tableMetrics?.widths ?: remember(model.content, model.node, style, density, inlineMath) {
        val tableRows = listOfNotNull(header) + rows
        val columnCount = tableRows.maxOfOrNull { row -> row.children.count { it.type == CELL } } ?: 0
        val widths = FloatArray(columnCount) { with(density) { 88.dp.toPx() } }
        tableRows.forEach { row ->
            row.children.filter { it.type == CELL }.forEachIndexed { index, cell ->
                // Width sampling is bounded; rendering below still includes the entire cell.
                val raw = model.content.substring(cell.startOffset, cell.endOffset).take(256)
                fun textWidth(text: String): Float {
                    val measured = measurer.measure(text = text, style = style.copy(fontWeight = FontWeight.Medium),
                        softWrap = false, constraints = Constraints(maxWidth = with(density) { 320.dp.roundToPx() }))
                    return (0 until measured.lineCount).maxOfOrNull { measured.getLineRight(it) } ?: 0f
                }
                val formulaWidth = inlineMath.filterKeys { id -> id in raw }.values.sumOf {
                    with(density) { it.placeholder.width.toPx() }.toDouble()
                }.toFloat()
                val longest = maxOf(textWidth(raw), formulaWidth)
                widths[index] = maxOf(widths[index], (longest + with(density) { 24.dp.toPx() })
                    .coerceAtMost(with(density) { 320.dp.toPx() }))
            }
        }
        widths.map { with(density) { it.toDp() } }
    }
    if (exporting != null) exporting.tableMetrics.widths = columnWidths
    val totalWidth = columnWidths.fold(0.dp) { sum, width -> sum + width }
    val table: @Composable () -> Unit = {
        Column(Modifier.width(totalWidth)) {
            @Composable fun TableRow(row: ASTNode, heading: Boolean) {
                val cells = row.children.filter { it.type == CELL }
                Row {
                    columnWidths.forEachIndexed { index, width ->
                        Box(Modifier.width(width).padding(horizontal = 12.dp, vertical = 10.dp)) {
                            cells.getOrNull(index)?.let { cell ->
                                SearchMarkdownAnchor(MarkdownComponentModel(model.content, cell, model.typography)) {
                                    SearchableTableText(model.content, cell,
                                        if (heading) style.copy(fontWeight = FontWeight.Medium) else style)
                                }
                            }
                        }
                    }
                }
                MarkdownDivider()
            }
            if (exporting?.tableHeader != false) header?.let { TableRow(it, true) }
            rows.forEachIndexed { index, row ->
                if (exporting?.tableRows == null || index in exporting.tableRows) TableRow(row, false)
            }
        }
    }
    if (exporting != null) ExportFitWidth { table() }
    else Box(Modifier.fillMaxWidth().preferHorizontalScroll().horizontalScroll(rememberScrollState())) { table() }
}


/** Use the same AST annotator as the stock table, with the normal text layout/span callback. */
@Composable
internal fun SearchableTableText(content: String, cell: ASTNode, style: TextStyle) {
    val raw = content.substring(cell.startOffset, cell.endOffset)
    val document = LocalInlineMathDocument.current
    val cellMath = remember(document, raw) { document?.forBlock(raw) }
    if (cellMath == null || cellMath.formulas.isEmpty()) {
        TableCellText(content, cell, style)
    } else {
        BoxWithConstraints {
            val (annotator, inline) = rememberInlineMath(cellMath, constraints.maxWidth, style.fontSize)
            CompositionLocalProvider(LocalMarkdownInlineContent provides inline, LocalMarkdownAnnotator provides annotator) {
                TableCellText(content, cell, style)
            }
        }
    }
}


@Composable
internal fun TableCellText(content: String, cell: ASTNode, style: TextStyle) {
    val settings = annotatorSettings()
    val annotated = buildAnnotatedString {
        pushStyle(style.toSpanStyle())
        buildMarkdownAnnotatedString(content, cell, settings)
        pop()
    }
    LibraryMarkdownText(content = annotated, node = cell, style = style, sourceContent = content)
}


/**
 * 任务列表的复选框：自绘方框。
 *
 * 库的默认指示器是**等宽字体的文字** `[ ]` / `[x]` —— 与正文混排时像代码、不像勾选。
 * 这里画一个真正的方框：未勾选只有描边，勾选填主色并打勾。
 *
 * 横向位置与对齐由自绘列表的符号列给定（见 [MarkdownListLayout]），这里只画方框本身。
 */

internal val taskCheckbox: MarkdownComponent = { model ->
    TaskCheckBox(checked = model.nodeText(model.node).contains('x', ignoreCase = true))
}


@Composable
internal fun TaskCheckBox(checked: Boolean) {
    val colors = LocalChatColors.current
    val accent = MaterialTheme.colorScheme.primary
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            // 与正文首行**光学居中**：15dp 的方框是顶对齐塞进行框里的，
            // 而汉字的视觉中心比行框顶低 —— 实测差 3dp（density 3 下 9px）。
            .padding(top = 3.dp)
            .size(15.dp)
            .background(if (checked) accent else Color.Transparent, TaskBoxShape)
            .border(1.5.dp, if (checked) accent else colors.divider, TaskBoxShape),
    ) {
        if (checked) {
            Text("✓", color = Color.White, fontSize = 11.sp, lineHeight = 12.sp)
        }
    }
}


internal val TaskBoxShape = RoundedCornerShape(4.dp)
