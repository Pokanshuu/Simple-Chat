package com.simplechat.app.ui.chat

import com.simplechat.app.ui.theme.floatingGlassBackground
import com.simplechat.app.ui.theme.GlassForeground
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.simplechat.app.data.InterfaceControl
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.ui.common.FoldAnimMs
import com.simplechat.app.ui.common.InputSurfaceBorderAlpha
import com.simplechat.app.ui.common.MotionDurationMs
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.surfaceShadow
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.theme.tokens.AppTheme
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.common.UiGrid
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.floatingPanelSurface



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

internal val InputPanelContentInset = UiGrid.spaceLg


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


/** 面板内容区允许的最大高度；超出后由各页自己的滚动容器接管。 */
internal val InputPanelMaxHeight = 360.dp

/**
 * 输入栏下方的面板容器。输入栏会上移，和选图面板一致。
 *
 * 外壳（玻璃底、描边、投影、展开/收起）只此一份，切页时不重建；内容区由调用方
 * 负责内边距与滚动（[ComposerToolPanel] 为每一页分别提供），这样页与页之间才能
 * 平滑地交叉淡入淡出并过渡高度。
 */
@Composable
fun InputPanel(
    visible: Boolean,
    modifier: Modifier = Modifier,
    /** 面板内容区的最大高度；长页（如上下文统计）可按页放宽，其余页沿用 [InputPanelMaxHeight]。 */
    maxHeight: Dp = InputPanelMaxHeight,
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
                            .clip(shape)
                            // 悬浮玻璃（docs/32 §32.3.3），与输入栏同一个值、同一套下限
                            .floatingGlassBackground(colors.card, InterfaceControl.INPUT_PANEL, surface)
                            .border(
                                1.dp,
                                colors.outline.copy(alpha = colors.outline.alpha * InputSurfaceBorderAlpha),
                                shape,
                            )
                            // 高度上限挂在外壳上：切页时由内部 AnimatedContent 的 SizeTransform
                            // 驱动外壳高度（投影随之平滑伸缩），长页在本页的滚动容器里滚动。
                            .heightIn(max = maxHeight),
                    ) {
                        content()
                    }
                }
            }
        }
    }
}


/**
 * 输入栏下方的工具面板（经典 / 简洁共用）。
 *
 * 外壳、投影与展开/收起由 [InputPanel] 持有，切页时保持不动；只有页面内容参与
 * [AnimatedContent]：旧页淡出、新页淡入，同时用 [SizeTransform] 平滑过渡高度
 * （短页 ↔ 长页不再瞬跳）。每一页拥有自己的滚动状态 —— 新页总是从顶部开始，
 * 长页在各自的高度上限内滚动（默认 [InputPanelMaxHeight]，上下文统计页放宽），
 * 切换时不会把上一页的滚动位置带过来。
 *
 * 简洁（GPT）风格：子页（对话设置 / 思考与模型 / 上下文信息）顶部是固定的
 * 返回 + 标题头部，不再有像菜单项一样的“‹ 返回”整行；也去掉了顶部横条。
 * 经典风格：内容保持原样，仅共享同一套切页动画。
 */

@Composable
internal fun ComposerToolPanel(
    panel: InputPanelState,
    gpt: Boolean,
    onNavigate: (InputPanelState) -> Unit,
    content: @Composable ColumnScope.(InputPanelState) -> Unit,
) {
    var previous by remember { mutableStateOf(panel) }
    if (panel != InputPanelState.NONE) androidx.compose.runtime.SideEffect { previous = panel }
    val page = if (panel == InputPanelState.NONE) previous else panel
    /*
     * 上下文统计页内容最长（占用 / 统计 / 压缩），360dp 只够露出开头，用户得滚动才能
     * 看到「对话统计」。这一页把可用高度放宽到 min(520dp, 屏高 62%)（且不小于默认的
     * 360dp，横屏也不至于比其它页更矮），其余页仍是 360dp；切页时大小由 AnimatedContent
     * 的高度过渡衔接，滚动逻辑不变。
     *
     * 注意：外壳（InputPanel）只设全局上限，**每页自己**按 pageMaxHeight 收口。
     * 如果外壳上限直接跟着 page 变，离开 STATS 的那一帧上限会从 446dp 掉回 360dp，
     * 正在收缩的面板会被先硬切掉一截再继续动画（闪跳）；外壳保持全局上限后，各页
     * 目标高度不变，AnimatedContent 的 SizeTransform 可以从 446dp 一口气平滑收到
     * 171dp/360dp。
     */
    val statsPanelMaxHeight = maxOf(
        InputPanelMaxHeight,
        minOf(520.dp, LocalConfiguration.current.screenHeightDp.dp * 0.62f),
    )
    InputPanel(visible = panel != InputPanelState.NONE, maxHeight = statsPanelMaxHeight) {
        AnimatedContent(
            targetState = page,
            transitionSpec = {
                val enter = fadeIn(
                    tween(PanelPageFadeInMs, delayMillis = PanelPageFadeInDelayMs, easing = MotionEasing),
                )
                val exit = fadeOut(tween(PanelPageFadeOutMs, easing = MotionEasing))
                (enter togetherWith exit) using SizeTransform(
                    clip = true,
                    sizeAnimationSpec = { _, _ -> tween(PanelPageResizeMs, easing = PanelOpenEasing) },
                )
            },
            contentKey = { it },
            label = "composerToolPanelPage",
        ) { target ->
            // 用 target（而不是 page）取上限：退场中的旧页仍按自己的上限布局。
            val targetMaxHeight = if (target == InputPanelState.STATS) {
                statsPanelMaxHeight
            } else {
                InputPanelMaxHeight
            }
            if (gpt) {
                ConcisePanelPage(
                    page = target,
                    maxHeight = targetMaxHeight,
                    onBack = { onNavigate(InputPanelState.ATTACH) },
                    content = { content(target) },
                )
            } else {
                // 经典风格：与改造前一致的单列滚动内容，按页重置滚动位置。
                val scroll = rememberScrollState()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = targetMaxHeight)
                        .softScrollEdges(scroll, AppTheme.tokens.shapes.container)
                        .verticalScroll(scroll)
                        .padding(InputPanelContentInset),
                ) {
                    content(target)
                }
            }
        }
    }
}

/** 简洁面板切页节奏：旧页先淡出，新页稍后淡入；高度用面板展开同一档缓动。 */
private const val PanelPageFadeOutMs = 120
private const val PanelPageFadeInMs = 200
private const val PanelPageFadeInDelayMs = 60
private const val PanelPageResizeMs = 260

/**
 * 简洁面板的一页：可选的固定头部 + 独立滚动的内容区。
 *
 * 附件根页没有头部（直接是动作网格 + 工具横向菜单）；三个子页共用同一个
 * [ConcisePanelHeader]，标题与工具菜单文案取自同一组字符串。
 * 内容区用 `heightIn(max = 总上限 - 头部)`：内容短时面板收紧，超过剩余高度时
 * 在剩余空间里滚动，头部始终留在顶部（总高不超过传入的 [maxHeight]）。
 */
@Composable
private fun ConcisePanelPage(
    page: InputPanelState,
    maxHeight: Dp,
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val titleRes = gptPanelToolTitleRes(page)
    val bodyMaxHeight = if (titleRes != null) {
        maxHeight - ConcisePanelHeaderBlock
    } else {
        maxHeight
    }
    val bodyScroll = rememberScrollState()
    Column(Modifier.fillMaxWidth()) {
        if (titleRes != null) {
            ConcisePanelHeader(title = stringResource(titleRes), onBack = onBack)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = bodyMaxHeight)
                .softScrollEdges(bodyScroll, AppTheme.tokens.shapes.container)
                .verticalScroll(bodyScroll)
                .padding(
                    start = InputPanelContentInset,
                    end = InputPanelContentInset,
                    top = if (titleRes != null) 4.dp else InputPanelContentInset,
                    bottom = InputPanelContentInset,
                ),
        ) {
            content()
        }
    }
}

/**
 * Softens scrolling panel content before it reaches the rounded panel edge.
 *
 * The whole input panel is clipped to the 24dp container shape. Without this
 * mask, scrolling the context page under that edge cuts the first/last visible
 * line in half along the corner arc. Fade only while there is content beyond
 * the viewport, so a short page (or the top of a long page) is untouched.
 */
private fun Modifier.softScrollEdges(state: ScrollState, extent: Dp): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val fade = extent.toPx().coerceIn(0f, size.height / 2f)
            val topMask = Brush.verticalGradient(
                colors = listOf(Color.Black, Color.Transparent),
                startY = 0f,
                endY = fade.coerceAtLeast(1f),
            )
            val bottomMask = Brush.verticalGradient(
                colors = listOf(Color.Transparent, Color.Black),
                startY = size.height - fade,
                endY = size.height,
            )
            val bandSize = Size(size.width, fade)
            val bottomTopLeft = Offset(0f, size.height - fade)
            onDrawWithContent {
                drawContent()
                if (fade > 0f) {
                    val topRamp = (state.value / fade).coerceIn(0f, 1f)
                    if (topRamp > 0f) {
                        drawRect(
                            brush = topMask,
                            size = bandSize,
                            alpha = topRamp,
                            blendMode = BlendMode.DstOut,
                        )
                    }
                    val bottomRamp = ((state.maxValue - state.value) / fade).coerceIn(0f, 1f)
                    if (bottomRamp > 0f) {
                        drawRect(
                            brush = bottomMask,
                            topLeft = bottomTopLeft,
                            size = bandSize,
                            alpha = bottomRamp,
                            blendMode = BlendMode.DstOut,
                        )
                    }
                }
            }
        }

/**
 * 简洁子页统一头部：左侧紧凑图标返回按钮 + 页面标题。
 *
 * 视觉与设置页顶栏返回一致：32dp 圆形 tonal 底（`fieldBackground`）、onSurface
 * 图标；但整个 48dp 热区都可点（设置页的 PageHeaderAction 只有 32dp 圆面可点，
 * 这里不照搬那个限制）。热区里的圆比热区小 8dp（(48-32)/2），所以整行从内容
 * inset 减 8dp 处起排，圆面左缘就落在下方正文的左边缘（[InputPanelContentInset]
 * = 16dp）上。
 */
@Composable
private fun ConcisePanelHeader(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = ConcisePanelHeaderTop)
            .height(ConcisePanelHeaderHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ConcisePanelBackButton(onBack = onBack, modifier = Modifier.padding(start = ConcisePanelBackStartInset))
        Spacer(Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = InputPanelContentInset),
        )
    }
}

/**
 * Compact icon back button: 48dp circular touch target (the whole area is
 * clickable and labelled 返回/Back), 32dp tonal circle, 22dp chevron.
 */
@Composable
private fun ConcisePanelBackButton(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalChatColors.current
    val label = stringResource(R.string.action_back)
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onBack)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(colors.fieldBackground),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = AppIcons.ChevronLeft,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

private val ConcisePanelHeaderTop = 6.dp
private val ConcisePanelHeaderHeight = 48.dp
/** 固定在滚动区之上的部分：顶部留白 + 48dp 头部行。 */
private val ConcisePanelHeaderBlock = ConcisePanelHeaderTop + ConcisePanelHeaderHeight
/** 48dp 热区里 32dp 圆面两侧各留 8dp；让圆面左缘落在内容左边缘上。 */
private val ConcisePanelBackStartInset = (InputPanelContentInset - 8.dp).coerceAtLeast(0.dp)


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
