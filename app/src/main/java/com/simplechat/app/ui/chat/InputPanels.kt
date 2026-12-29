package com.simplechat.app.ui.chat

import dev.simpleui.android.restingSurfaceClip
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.vectorResource
import androidx.compose.runtime.rememberUpdatedState
import com.simplechat.app.ui.theme.floatingGlassBackground
import com.simplechat.app.ui.theme.GlassForeground
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.simplechat.app.data.InterfaceControl
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import com.simplechat.app.R
import com.simplechat.app.ui.common.ContainerShape
import com.simplechat.app.ui.common.FoldAnimMs
import com.simplechat.app.ui.common.InputSurfaceBorderAlpha
import com.simplechat.app.ui.common.MotionDurationMs
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.surfaceShadow
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.db.CompactionEntity
import com.simplechat.app.net.ModelInfo
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.theme.tokens.AppTheme
import com.simplechat.app.data.Pricing
import com.simplechat.app.ui.common.AppSlider
import com.simplechat.app.ui.common.AppSwitch
import com.simplechat.app.ui.common.CapsuleButton
import com.simplechat.app.ui.common.LoadingIndicator
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.SegmentedSwitch
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.floatingPanelSurface
import kotlin.math.roundToInt



/**
 * 面板展开：先快后慢。
 *
 * 300ms 的 `FastOutSlowIn` 是"慢-快-慢"，对从 0 长到 360dp 的抽屉来说，
 * 起手那一下会先迟疑再窜出去。这里换成 ease-out：一按下去就动，
 * 剩下的一点高度慢慢收住。
 */

internal val PanelOpenEasing = CubicBezierEasing(0.215f, 0.61f, 0.355f, 1f)


/** 输入栏与面板之间的间距；它属于容器，不属于面板投影。 */
internal val PanelTopGap = 10.dp

internal val InputPanelContentInset = dev.simpleui.android.UiGrid.spaceLg


/**
 * 面板内容区里的子卡片 / 行 / 输入框 / 导航行共用的圆角。
 *
 * 统一使用 [SoftShape]（14dp）。AttachmentTile 仍保留既有的
 * `container(24dp) - 16dp = 8dp` 同心内圆角实现。
 */

@Composable
@ReadOnlyComposable
internal fun panelItemShape(): Shape = SoftShape


/** 面板里的行/列表项使用平台 Compose 点击反馈。 */
@Composable
internal fun Modifier.flatRowClick(
    ink: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
): Modifier = clickable(enabled = enabled, onClick = onClick)


/** 输入栏下方的面板容器。输入栏会上移，和选图面板一致。 */
@Composable
fun InputPanel(
    visible: Boolean,
    modifier: Modifier = Modifier,
    pageKey: Any = Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = AppTheme.tokens.shapes.containerShape
    val surface = floatingPanelSurface(InterfaceControl.INPUT_PANEL)
    // 面板自己的投影也做淡入，和输入栏投影的淡出对得上
    val shadowStrength by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "inputPanelShadow",
    )

    /*
     * 投影挂在 AnimatedVisibility **外面**。
     *
     * `expandVertically` / `shrinkVertically` 默认 `clip = true`：面板收起时只会
     * 保留和当前高度一样大的绘制区域，画在形状外的投影会被一条硬边切掉，
     * 面板展开时底部那道最明显的影子正好首当其冲。把投影移到外层 Box 后，
     * 它照常跟着高度动画，但不再受面板裁剪。
     *
     * 顶部 10dp 间距也放进 AnimatedVisibility 内部：留在外面的话，
     * 收起动画结束时整块容器连同间距一起被移除，输入栏会在最后一帧
     * 突然往下掉 10dp —— 就是"快收完了又顿一下"的来源。
     */
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .surfaceShadow(
                shape = shape,
                spec = AppTheme.tokens.shadow.panel,
                opacity = surface.alpha * shadowStrength,
                topInset = PanelTopGap,
            ),
    ) {
        AnimatedVisibility(
            visible = visible,
            // 展开是一整块 360dp 高的面板，用转场同档的 300ms；220ms 会显得"啪"地弹出来
            enter = expandVertically(tween(MotionDurationMs, easing = PanelOpenEasing)) +
                fadeIn(tween(MotionDurationMs, easing = PanelOpenEasing)),
            exit = shrinkVertically(tween(FoldAnimMs, easing = MotionEasing)) +
                fadeOut(tween(FoldAnimMs, easing = MotionEasing)),
        ) {
            GlassForeground(InterfaceControl.INPUT_PANEL) {
                val colors = LocalChatColors.current
                Column(Modifier.fillMaxWidth().padding(top = PanelTopGap)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .restingSurfaceClip(shape, surface)
                            // 悬浮玻璃（docs/32 §32.3.3），与输入栏同一个值、同一套下限
                            .floatingGlassBackground(colors.card, InterfaceControl.INPUT_PANEL, surface)
                            .border(
                                1.dp,
                                colors.outline.copy(alpha = colors.outline.alpha * InputSurfaceBorderAlpha),
                                shape,
                            )
                            .heightIn(max = 360.dp)
                            .verticalScroll(androidx.compose.runtime.key(pageKey) { rememberScrollState() })
                            .padding(InputPanelContentInset),
                    ) {
                        content()
                    }
                }
            }
        }
    }
}


/** Keep a single scroll container and material while changing tools. The outgoing
 * page survives the exit animation, but its scroll position does not leak into the next. */

@Composable
internal fun ComposerToolPanel(
    panel: InputPanelState,
    gpt: Boolean,
    onNavigate: (InputPanelState) -> Unit,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(InputPanelState) -> Unit,
) {
    var previous by remember { mutableStateOf(panel) }
    if (panel != InputPanelState.NONE) androidx.compose.runtime.SideEffect { previous = panel }
    val page = if (panel == InputPanelState.NONE) previous else panel
    val dismiss by rememberUpdatedState(onDismiss)
    InputPanel(visible = panel != InputPanelState.NONE, pageKey = page) {
        if (gpt) {
            // Dismiss only from the grab handle; long settings lists retain native scroll.
            Box(Modifier.fillMaxWidth().height(24.dp).pointerInput(Unit) {
                var delta = 0f
                detectVerticalDragGestures(
                    onDragStart = { delta = 0f },
                    onVerticalDrag = { change, dy -> change.consume(); delta += dy },
                    onDragEnd = { if (delta > 32.dp.toPx()) dismiss() },
                )
            }, contentAlignment = Alignment.TopCenter) {
                Box(Modifier.size(38.dp, 4.dp).clip(PillShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .22f)))
            }
            if (page == InputPanelState.THINKING || page == InputPanelState.STATS || page == InputPanelState.SETTINGS) {
                AppMenuItem(stringResource(R.string.action_back), AppIcons.ChevronLeft) {
                    onNavigate(InputPanelState.ATTACH)
                }
            }
        }
        content(page)
    }
}


/** 面板内的小节标题。 */
@Composable
fun PanelSectionTitle(
    text: String,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
) {
    val colors = LocalChatColors.current
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = colors.processText,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}


@Composable
internal fun PanelDivider(modifier: Modifier = Modifier) {
    val colors = LocalChatColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(colors.divider),
    )
}


// ══════════════════════════════════════════════════════════
//  面板一：思考档位 + 模型列表
// ══════════════════════════════════════════════════════════

/**
 * 思考档位与强度**合并为一个滑块**（3 档）：
 *
 * ```
 * 关闭  ────  high  ────  max
 * ```
 *
 * 滑到最左即关闭。这比「开关 + 强度」两个控件更省一次操作，
 * 也与服务端语义一致 —— `thinking.type` 与 `reasoning_effort` 本就是一件事。
 */
