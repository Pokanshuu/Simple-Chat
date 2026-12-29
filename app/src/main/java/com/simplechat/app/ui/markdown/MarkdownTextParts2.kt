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
import com.simplechat.app.ui.common.styledClickable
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



internal val collapsibleCodeFence: MarkdownComponent = { model ->
    val language = remember(model.content, model.node) {
        model.node.findChildOfType(MarkdownTokenTypes.FENCE_LANG)?.let { model.nodeText(it).trim() }?.takeIf { it.isNotEmpty() }
    }
    val code = remember(model.content, model.node) {
        // A streaming fence has no end marker. The library renderer assumes
        // the last child is the closer, dropping the last line in that case.
        // Use the actual content tokens for the body, copy and fold count.
        val children = model.node.children
        val openingEnd = children.indexOfFirst { it.type == MarkdownTokenTypes.EOL }
        if (openingEnd < 0) "" else buildString {
            for (index in openingEnd + 1 until children.size) {
                val child = children[index]
                when (child.type) {
                    MarkdownTokenTypes.CODE_FENCE_END -> break
                    MarkdownTokenTypes.CODE_FENCE_CONTENT, MarkdownTokenTypes.EOL -> append(model.nodeText(child))
                }
            }
        }.replaceIndent()
    }
    if (language?.substringBefore(' ').equals("mermaid", ignoreCase = true) && LocalMarkdownExport.current == null) {
        MermaidBlock(code = code.trim())
    } else {
        CodeFenceCard(code, language, model.typography.code, stateKey = model.content)
    }
}


internal fun MarkdownComponentModel.nodeText(node: ASTNode): String {
    val start = node.startOffset.coerceIn(0, content.length)
    val end = node.endOffset.coerceIn(start, content.length)
    return content.substring(start, end)
}


internal val indentedCodeBlock: MarkdownComponent = { model ->
    MarkdownCodeBlock(content = model.content, node = model.node) { code, language, style ->
        CodeFenceCard(code, language, style, stateKey = model.content)
    }
}


/** Fenced and indented code share their frame, copy text and folding rules. */
@Composable
internal fun CodeFenceCard(code: String, language: String?, style: TextStyle, stateKey: String) {
    val exporting = LocalMarkdownExport.current != null
    val lineCount = remember(code) { code.count { it == '\n' } + 1 }
    val collapsible = !exporting && lineCount > CollapseLineThreshold
    var expanded by remember(stateKey) { mutableStateOf(false) }
    val search = LocalSearchHighlight.current
    LaunchedEffect(search?.request) {
        if (search != null && code.contains(search.query, ignoreCase = true)) expanded = true
    }

    MarkdownBlockCard {
        if (!exporting) DisableSelection {
            CodeHeader(language = language.orEmpty(), code = code, lineCount = lineCount)
        }
        Box(Modifier.fillMaxWidth().then(
            if (collapsible && !expanded) Modifier.heightIn(max = CollapsedCodeHeight).clipToBounds()
            else Modifier,
        )) {
            CodeFenceText(code, language, style, truncated = collapsible && !expanded)
        }
        if (collapsible) DisableSelection {
            CodeExpandToggle(lineCount, expanded, onToggle = { expanded = !expanded })
        }
    }
}


/** 语言标签 + 行数（左），复制（右）。 */
@Composable
internal fun CodeHeader(language: String, code: String, lineCount: Int) {
    val colors = LocalChatColors.current
    val context = LocalContext.current
    MarkdownBlockHeader {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = language.ifBlank { stringResource(R.string.md_code_label) },
                style = MaterialTheme.typography.bodySmall,
                color = colors.processText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                text = stringResource(R.string.md_line_count, lineCount),
                style = MaterialTheme.typography.bodySmall,
                color = colors.placeholder,
                maxLines = 1,
            )
        }
        CopyIconButton(32.dp, 16.dp, colors.processText, stringResource(R.string.md_copy_code)) {
            copyToClipboard(context, code)
        }
    }
}


/** 「展开全部」/「收起」。行数在顶栏里已经写着了，这里只在展开时留个"收起来"的出口。 */
@Composable
internal fun CodeExpandToggle(
    lineCount: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val colors = LocalChatColors.current

    Box(
        Modifier.fillMaxWidth().heightIn(min = 40.dp)
            .styledClickable(colors.processText, onClick = onToggle)
            .padding(horizontal = AppTheme.tokens.space.card, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (expanded) stringResource(R.string.md_collapse) else stringResource(R.string.md_expand_all, lineCount),
            style = MaterialTheme.typography.labelMedium,
            color = colors.processText,
            textAlign = TextAlign.Center,
        )
    }
}


/** 复制到系统剪贴板。用平台 API —— Compose 的剪贴板封装近年改过两轮签名。 */
internal fun copyToClipboard(context: Context, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    manager.setPrimaryClip(ClipData.newPlainText("code", text))
}
