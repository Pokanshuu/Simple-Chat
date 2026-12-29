package com.simplechat.app.ui.common

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import com.simplechat.app.ui.theme.tokens.AppTheme
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Bound the wait for an asynchronous controlled `selected` callback. */
private const val PendingSegmentCommitTimeoutMs = 2_000L

/**
 * 分段控件（B1 回迁 Simple_UI `SimpleSegmentedSwitch` 的 Simple 路径）。
 *
 * 布局、拖动吸附、受控 pending 保持、指示器动画、选中语义都在本地
 * [SimpleSegmentedSwitch]；App 包装只注入主题调色板/字体/轨道纸面色与面板投影。
 *
 * @param options 选项列表
 * @param selected 当前选中项
 * @param label 选项文案
 * @param icon 选项图标（可为空）
 * @param compact true = 36dp 视觉高度；否则 46dp
 */
@Composable
fun <T> SegmentedSwitch(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    icon: (T) -> ImageVector? = { null },
    compact: Boolean = false,
) {
    val colors = LocalChatColors.current
    val pill = PillShape
    // 轨道是中性纸面，不是输入框灰底；深度在宽而淡的外投影里，不加贴边描边。
    val trackShadow = AppTheme.tokens.shadow.panel.copy(
        elevation = 18.dp,
        ambient = AppTheme.tokens.shadow.panel.ambient.copy(alpha = .04f),
        spot = AppTheme.tokens.shadow.panel.spot.copy(alpha = .05f),
        contactElevation = 0.dp,
    )
    SimpleSegmentedSwitch(
        options = options,
        selected = selected,
        onSelect = onSelect,
        label = label,
        palette = controlPalette(),
        trackFill = colors.card.copy(alpha = .80f),
        modifier = modifier,
        icon = icon,
        compact = compact,
        trackModifier = Modifier.surfaceShadow(pill, trackShadow),
        labelStyle = MaterialTheme.typography.bodyMedium,
    )
}

/** 分段控件下方的说明文字。 */
@Composable
fun SegmentCaption(text: String, modifier: Modifier = Modifier) {
    val colors = LocalChatColors.current
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = colors.placeholder,
        modifier = modifier,
    )
}

/**
 * 本地分段控件（Simple 路径）：
 * - 选中指示器是中性遮罩（`Simple_UI neutralMenuSelectionFill()` 在 Simple 下即
 *   `dark ? white : black` 的 8.5% alpha），只有选中文字用主色；
 * - 拖动时指示器跟手（`snap()`），松手吸附最近一段并提交一次；外部受控异步提交时
 *   保留 pending 目标（最长 2s），外部改选立即生效；
 * - 子项是 `Role.Tab` + `selectableGroup`，并 `mergeDescendants` 暴露标签与 tab 动作；
 * - 横向拖动由父级接管，纵向滑动留给父滚动容器。
 */
@Composable
fun <T> SimpleSegmentedSwitch(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    palette: SimpleControlPalette,
    trackFill: Color,
    modifier: Modifier = Modifier,
    icon: (T) -> ImageVector? = { null },
    compact: Boolean = false,
    trackModifier: Modifier = Modifier,
    labelStyle: TextStyle = TextStyle.Default,
) {
    require(options.isNotEmpty()) { "SimpleSegmentedSwitch requires at least one option" }

    val density = LocalDensity.current
    val pill = PillShape
    val foreground = palette.onSurface
    // Simple 路径的选中指示器：中性遮罩（LocalDarkGlass = 主题 dark）。
    val indicatorFill = (if (LocalIsDarkTheme.current) Color.White else Color.Black).copy(alpha = .085f)
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val commit by rememberUpdatedState(onSelect)
    val selectedIndex = options.indexOf(selected).coerceAtLeast(0)
    val latestIndex by rememberUpdatedState(selectedIndex)
    val inset = 3.dp
    val height = if (compact) 36.dp else 46.dp
    var trackWidthPx by remember { mutableIntStateOf(0) }
    val segmentWidthPx = (trackWidthPx - with(density) { inset.roundToPx() } * 2)
        .coerceAtLeast(0).toFloat() / options.size
    var visualDrag by remember(segmentWidthPx, options, direction) { mutableStateOf<Float?>(null) }
    // A controlled caller such as a Pager may commit asynchronously. Keep
    // showing the release target only while `selected` is still the value
    // from before the release (or has already arrived at the target); an
    // unrelated programmatic selection wins immediately.
    var pendingTarget by remember(segmentWidthPx, options, direction) { mutableStateOf<Int?>(null) }
    var pendingBase by remember(segmentWidthPx, options, direction) { mutableIntStateOf(-1) }
    val pendingIndex = pendingTarget?.takeIf { selectedIndex == pendingBase || selectedIndex == it }

    LaunchedEffect(selectedIndex) {
        // Confirmed or superseded by the control source of truth.
        pendingTarget = null
    }
    LaunchedEffect(pendingTarget) {
        val target = pendingTarget ?: return@LaunchedEffect
        delay(PendingSegmentCommitTimeoutMs)
        // A rejected/forgotten commit must not pin the indicator forever.
        if (pendingTarget == target) pendingTarget = null
    }

    // Keep a single animation for following and settling, so release starts at
    // the rendered position, not at the input target a few frames ahead of it.
    val indicator by key(segmentWidthPx) {
        animateFloatAsState(
            targetValue = visualDrag ?: (pendingIndex ?: selectedIndex) * segmentWidthPx,
            animationSpec = if (visualDrag != null) snap() else tween(220),
            label = "segmentPosition",
        )
    }
    val currentIndicator by rememberUpdatedState(indicator)

    Box(
        modifier = modifier.fillMaxWidth().height(height)
            .onSizeChanged { trackWidthPx = it.width }
            .pointerInput(segmentWidthPx, options, direction) {
                if (segmentWidthPx <= 0f) return@pointerInput
                // Child tabs handle taps. Once horizontal slop is reached this
                // parent owns the drag and the pending child tap is cancelled.
                detectHorizontalDragGestures(
                    onDragStart = {
                        pendingTarget = null
                        visualDrag = currentIndicator
                    },
                    onDragCancel = {
                        pendingTarget = null
                        visualDrag = null
                    },
                    onDragEnd = {
                        val target = ((visualDrag ?: currentIndicator) / segmentWidthPx)
                            .roundToInt().coerceIn(options.indices)
                        visualDrag = null
                        if (target != latestIndex) {
                            pendingBase = latestIndex
                            pendingTarget = target
                            // Exactly one commit per release; only the visual
                            // hold is repeated by the timeout/external guards.
                            commit(options[target])
                        }
                    },
                    onHorizontalDrag = { change, delta ->
                        change.consume()
                        visualDrag = ((visualDrag ?: currentIndicator) + delta * direction)
                            .coerceIn(0f, options.lastIndex * segmentWidthPx)
                    },
                )
            },
    ) {
        Box(
            Modifier.matchParentSize()
                .then(trackModifier)
                .background(trackFill, pill),
        )
        Box(Modifier.fillMaxWidth().fillMaxHeight().padding(inset)) {
            if (segmentWidthPx > 0f) {
                Box(
                    Modifier.fillMaxWidth(1f / options.size).fillMaxHeight()
                        .offset { IntOffset(indicator.roundToInt(), 0) }
                        .background(indicatorFill, pill),
                )
            }

            // ── Option row ──────────────────────────────────
            Row(
                modifier = Modifier.fillMaxWidth().fillMaxHeight().selectableGroup(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                options.forEach { option ->
                    val isSelected = option == selected
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(pill)
                            .selectable(
                                selected = isSelected,
                                role = Role.Tab,
                                interactionSource = null,
                                indication = styledIndication(foreground),
                                onClick = {
                                    // A direct tap supersedes any earlier drag hold.
                                    pendingTarget = null
                                    commit(option)
                                },
                            )
                            // Expose one merged, clickable tab node so accessibility
                            // services on Android 12+ see the label and its tab action
                            // together (TalkBack and UI regression drivers alike).
                            .semantics(mergeDescendants = true) {},
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        icon(option)?.let {
                            Image(
                                painter = rememberVectorPainter(it),
                                contentDescription = null,
                                modifier = Modifier.size(17.dp),
                                colorFilter = ColorFilter.tint(foreground),
                            )
                            Box(Modifier.size(6.dp))
                        }
                        BasicText(
                            text = label(option),
                            style = labelStyle.copy(
                                color = if (isSelected) palette.primary else foreground,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
