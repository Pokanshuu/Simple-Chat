package com.simplechat.app.ui.common

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import dev.simpleui.android.rememberLiquidControlPress
import dev.simpleui.android.controlPress
import dev.simpleui.android.controlThumb
import dev.simpleui.android.recordControlScene
import dev.simpleui.android.neutralMenuSelectionFill
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.rememberBackdropSource
import com.simplechat.app.ui.theme.rememberLiveBlurAvailable
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.key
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.tokens.AppTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Bound the wait for an asynchronous controlled `selected` callback. */
private const val PendingCommitTimeoutMs = 2_000L

/**
 * 分段控件：选中指示器为可拖动的滑动胶囊。
 *
 * 选中底是中性半透明遮罩，只有文字用重点色。按住时指示器变为液态玻璃，
 * 左右拖动有阻尼，松手选中最近的一段。页内短标签可用 [compact] 降低视觉高度。
 *
 * @param options 选项列表
 * @param selected 当前选中项
 * @param label 选项文案
 * @param icon 选项图标（可为空）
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
    require(options.isNotEmpty()) { "SegmentedSwitch 至少需要一个选项" }

    val colors = LocalChatColors.current
    val density = LocalDensity.current
    val glassPress = rememberLiquidControlPress()
    val glassTrack = rememberBackdropSource(glassPress != null && rememberLiveBlurAvailable())
    val parentScene = LocalBackdropSource.current?.scene
    val pill = RoundedCornerShape(percent = 50)
    // The track is neutral paper, not the gray of a field. Depth is in
    // the broad outer shadow; do not add a contact layer or a stroke.
    val trackFill = colors.card.copy(alpha = .80f)
    val trackShadow = AppTheme.tokens.shadow.panel.copy(
        elevation = 18.dp,
        ambient = AppTheme.tokens.shadow.panel.ambient.copy(alpha = .04f),
        spot = AppTheme.tokens.shadow.panel.spot.copy(alpha = .05f),
        contactElevation = 0.dp,
    )
    val foreground = MaterialTheme.colorScheme.onSurface
    val indicatorFill = neutralMenuSelectionFill()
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
        delay(PendingCommitTimeoutMs)
        // A rejected/forgotten commit must not pin the indicator forever.
        if (pendingTarget == target) pendingTarget = null
    }

    // Keep a single animation for following and settling, so release starts at
    // the rendered position, not at the input target a few frames ahead of it.
    val indicator by key(segmentWidthPx) {
        animateFloatAsState(
            targetValue = visualDrag ?: (pendingIndex ?: selectedIndex) * segmentWidthPx,
            animationSpec = when {
                glassPress != null && visualDrag != null -> spring(1f, 1764f)
                glassPress != null -> spring(.84f, 700f)
                visualDrag != null -> snap()
                else -> tween(220)
            },
            label = "segmentPosition",
        )
    }
    val currentIndicator by rememberUpdatedState(indicator)

    Box(
        modifier = modifier.fillMaxWidth().height(height)
            .controlPress(glassPress)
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
        // Sample only the stationary track and its backdrop. The glass never
        // samples the layer recording itself or the text above it.
        Box(Modifier.matchParentSize()
            .surfaceShadow(pill, trackShadow)
            .then(glassTrack?.scene?.let { Modifier.recordControlScene(it, parentScene) } ?: Modifier)
            .background(trackFill, pill))
        Box(Modifier.fillMaxWidth().fillMaxHeight().padding(inset)) {
            if (segmentWidthPx > 0f) {
                Box(
                    Modifier.fillMaxWidth(1f / options.size).fillMaxHeight()
                        .offset { IntOffset(indicator.roundToInt(), 0) }
                        .then(if (glassPress != null) Modifier.controlThumb(indicatorFill, glassTrack?.scene ?: parentScene, glassPress)
                            else Modifier.background(indicatorFill, pill)),
                )
            }

            // ── 选项行 ─────────────────────────────────────
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight().selectableGroup(),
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
                            .selectable(selected = isSelected, role = Role.Tab, interactionSource = null,
                                indication = dev.simpleui.android.styledIndication(MaterialTheme.colorScheme.onSurface), onClick = {
                                    // A direct tap supersedes any earlier drag hold.
                                    pendingTarget = null
                                    commit(option)
                                }),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        icon(option)?.let {
                            Icon(
                                imageVector = it,
                                contentDescription = null,
                                tint = foreground,
                                modifier = Modifier.size(17.dp),
                            )
                            Box(Modifier.size(6.dp))
                        }
                        Text(
                            text = label(option),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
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
