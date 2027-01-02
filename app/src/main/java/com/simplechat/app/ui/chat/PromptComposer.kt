package com.simplechat.app.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/*
 * B4 回迁：Simple_UI `PromptComposer.kt`（纯 Compose 布局，无 Liquid 依赖）。
 *
 * `ComposerStyle` 的持久化 id 仍是 `"SIMPLE"` / `"CHATGPT"`（只认 `"CHATGPT"`，
 * 其余回落 SIMPLE）；`InputStylePreset` 在 ui/theme/Theme.kt 里改成本地枚举的别名。
 * metrics 数值来自 Simple_UI 生成的 `CoreLiquidDefaults`（与 Simple_UI
 * `PromptComposerPolicyTest` 断言一致）：SIMPLE 12/12/26/160/32/12（四边内边距等宽；
 * 12dp 内边距 + 16dp 按钮半径 = 28dp 外框圆角，经典输入框圆按钮与角同心），
 * CHATGPT 8/4/26/168/44/6。
 */

/** Stored separately from VisualStyle. Old DeepSeek/Claude profiles share Simple's layout. */
enum class ComposerStyle {
    SIMPLE, CHATGPT;

    val metrics: ComposerMetrics get() = if (this == CHATGPT) GptMetrics else SimpleMetrics

    companion object {
        fun fromId(id: String?) = if (id == "CHATGPT") CHATGPT else SIMPLE
    }
}

@Immutable
class ComposerMetrics internal constructor(
    val inset: Int, val vertical: Int, val editorMin: Int, val editorMax: Int, val row: Int, val gap: Int,
)

private val SimpleMetrics = ComposerMetrics(inset = 12, vertical = 12, editorMin = 26, editorMax = 160, row = 32, gap = 12)
private val GptMetrics = ComposerMetrics(inset = 8, vertical = 4, editorMin = 26, editorMax = 168, row = 44, gap = 6)

/**
 * Vertical placement shared by the compact GPT editor. The field slot is
 * centred against the action row only while the layout is collapsed; once
 * expanded it returns to the normal top-aligned flow.
 */
internal fun promptComposerSlotOffset(slotHeight: Int, rowHeight: Int, stacked: Float): Int {
    val remaining = (1f - stacked.coerceIn(0f, 1f))
    return ((maxOf(slotHeight, rowHeight) - slotHeight) * .5f * remaining).roundToInt()
}

/**
 * Shared `BasicTextField` decorator for prompt editors.
 *
 * A host's placeholder must not inherit the editor's minimum height: doing so
 * leaves the text painted at the top of an invisible 26dp box even when the
 * editor slot itself is centred in the toolbar row. This decorator measures
 * the real field with the incoming constraints (so cursor/selection geometry
 * is unchanged) and measures the placeholder at its intrinsic height, then
 * centres only the placeholder vertically. Works for both Simple and GPT
 * layouts and both visual styles.
 *
 * Usage inside `BasicTextField.decorator`:
 * ```
 * PromptComposerEditorDecoration(
 *     placeholder = if (state.text.isEmpty()) ({ Text(hint) }) else null,
 * ) { inner() }
 * ```
 */
@Composable
fun PromptComposerEditorDecoration(
    modifier: Modifier = Modifier,
    placeholder: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Layout(
        content = {
            if (placeholder != null) {
                Box { placeholder() }
            }
            content()
        },
        modifier = modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        val field = measurables.last().measure(constraints)
        val hint = if (placeholder != null) {
            measurables.first().measure(constraints.copy(minWidth = 0, minHeight = 0))
        } else {
            null
        }
        val width = maxOf(constraints.minWidth, field.width, hint?.width ?: 0)
        val height = maxOf(constraints.minHeight, field.height, hint?.height ?: 0)
        layout(width, height) {
            field.placeRelative(0, 0)
            hint?.placeRelative(0, ((height - hint.height) * .5f).roundToInt())
        }
    }
}

/** The empty GPT editor shares the row with its two edge actions. When occupied,
 * keep that same editor mounted, move the controls down and give the text the
 * whole row. Optional top content stays inside the same composer and shares
 * its width. Measure actions first and leave room for the editor even when
 * the keyboard reduces the available height. */
@Composable
fun PromptComposer(
    style: ComposerStyle,
    occupied: Boolean,
    showActions: Boolean,
    editor: @Composable () -> Unit,
    actions: @Composable () -> Unit,
    topContent: (@Composable () -> Unit)? = null,
    /** Editing header above already supplies the gap; don't add a second one. */
    editingHeader: Boolean = false,
) {
    val gpt = style == ComposerStyle.CHATGPT
    val progress by animateFloatAsState(
        if (occupied || topContent != null || !gpt || !showActions) 1f else 0f,
        spring(dampingRatio = 1f, stiffness = 540f), label = "composerStack",
    )
    val metrics = style.metrics
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    Layout(content = {
        Box(Modifier.fillMaxWidth()) { editor() }
        if (showActions) Box(Modifier.fillMaxWidth()) { actions() }
        if (topContent != null) Box(Modifier.fillMaxWidth()) { topContent() }
    }, modifier = Modifier.fillMaxWidth()) { children, constraints ->
        // The host owns the width of the outer card. Apply the content cap to
        // both slots, then center them in the full width requested by the host.
        // Otherwise a fillMaxWidth toolbar measures wider than the reported
        // Layout (and Send is placed outside the interactive bounds).
        val totalWidth = constraints.maxWidth
        val width = minOf(totalWidth, 720.dp.roundToPx())
        val loose = constraints.copy(minHeight = 0, minWidth = 0, maxWidth = width)
        val bar = if (showActions) children[1].measure(loose) else null
        val row = bar?.height ?: 0
        val stacked = if (gpt && bar != null) progress.coerceIn(0f, 1f) else 1f
        val gap = if (bar != null) metrics.gap.dp.roundToPx() else 0
        val pad = if (gpt) (8.dp.toPx() * stacked + 48.dp.toPx() * (1f - stacked)).roundToInt() else 0
        // Text is not a box: the glyph's ink starts inside its line box. In the
        // classic card the toolbar circles sit on the 12dp geometric inset; the
        // text needs a slightly larger left inset (≈15.4dp ink) while its top ink
        // should sit a little closer to the edge than its left (≈14.2dp), matching
        // the optical balance of the reference. Only the editor layer moves; the
        // toolbar keeps its 12dp geometry and remains concentric with the corner.
        val opticalX = if (!gpt) (-3.7f).dp.roundToPx() else 0
        val opticalY = if (!gpt) 4.5f.dp.roundToPx() else 0
        val fieldWidth = (width - 2 * pad + opticalX).coerceAtLeast(0)
        val room = if (constraints.hasBoundedHeight) (constraints.maxHeight - row - gap).coerceAtLeast(0)
            else screenHeight.roundToPx()
        val reserveEditor = metrics.editorMin.dp.roundToPx().coerceAtMost(room)
        val header = if (topContent != null) children[if (showActions) 2 else 1].measure(
            loose.copy(maxHeight = (room - reserveEditor).coerceAtLeast(0)),
        ) else null
        val headerHeight = header?.height ?: 0
        val gapAboveEditor = when {
            headerHeight > 0 -> 8.dp.roundToPx()
            editingHeader -> 0
            gpt && bar != null -> (10.dp.toPx() * stacked).roundToInt()
            else -> 0
        }
        val top = gapAboveEditor.coerceAtMost((room - reserveEditor - headerHeight).coerceAtLeast(0))
        val fieldSpace = if (constraints.hasBoundedHeight) {
            (constraints.maxHeight - row - gap - top - headerHeight).coerceAtLeast(0)
        } else screenHeight.roundToPx()
        val field = children[0].measure(loose.copy(
            minWidth = fieldWidth, maxWidth = fieldWidth, maxHeight = fieldSpace,
        ))
        val compact = maxOf(field.height, row)
        val full = top + field.height + gap + row
        val height = (headerHeight + compact + (full - compact) * stacked).roundToInt().coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(totalWidth, height) {
            val offset = (totalWidth - width) / 2
            header?.placeRelative(offset, 0)
            field.placeRelative(
                offset + pad - opticalX,
                headerHeight + top + promptComposerSlotOffset(field.height, row, stacked) - opticalY,
            )
            bar?.placeRelative(offset, height - row)
        }
    }
}
