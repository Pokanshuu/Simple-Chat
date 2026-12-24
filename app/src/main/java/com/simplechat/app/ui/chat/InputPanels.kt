package com.simplechat.app.ui.chat

import com.simplechat.app.ui.theme.rememberGlassPlate
import androidx.compose.runtime.CompositionLocalProvider
import com.simplechat.app.ui.theme.LocalBackdropSource
import dev.simpleui.android.restingSurfaceClip
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.CornerGeometry
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.vectorResource
import androidx.compose.runtime.rememberUpdatedState
import dev.simpleui.android.simpleRowClick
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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
private val PanelOpenEasing = CubicBezierEasing(0.215f, 0.61f, 0.355f, 1f)

/** 输入栏与面板之间的间距；它属于容器，不属于面板投影。 */
private val PanelTopGap = 10.dp
internal val InputPanelContentInset = dev.simpleui.android.UiGrid.spaceLg

/**
 * 面板内容区里的子卡片 / 行 / 输入框 / 导航行共用的圆角。
 *
 * 嵌套圆角遵循同心公式 `inner = max(outer - inset, 0)`：这些元素距面板外壳
 * 水平方向正好是 [InputPanelContentInset]（16dp），所以 Liquid 下取
 * `LiquidShape.panel(28dp) - 16dp = 12dp`，而不是外层的 18dp 软角或胶囊。
 * 这样 28dp 外角与 12dp 内角圆心重合，选中底色、按压遮罩和输入框边缘不会
 * 在面板四角处显得「比外壳还圆」。
 *
 * Simple 视觉风格保持原有 [SoftShape]（14dp）不变；Simple 下 AttachmentTile
 * 已另有 `container(24dp) - 16dp = 8dp` 的既有实现，也原样保留。
 */
@Composable
@ReadOnlyComposable
internal fun panelItemShape(): Shape =
    if (LocalVisualStyle.current == VisualStyle.LIQUID) {
        RoundedCornerShape(CornerGeometry.insetRadius(AppTheme.tokens.shapes.container, InputPanelContentInset))
    } else {
        SoftShape
    }

/** 面板里的行/列表项只做平面点击：Liquid 不画 ripple，也不给整行起玻璃。 */
@Composable
private fun Modifier.flatRowClick(
    ink: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
): Modifier =
    if (LocalVisualStyle.current == VisualStyle.LIQUID) simpleRowClick(ink, onClick, enabled)
    else clickable(enabled = enabled, onClick = onClick)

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
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID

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
                val parent = LocalBackdropSource.current
                val plate = rememberGlassPlate(surface.alpha < 1f)
                val colors = LocalChatColors.current
                Column(Modifier.fillMaxWidth().padding(top = PanelTopGap)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .restingSurfaceClip(shape, surface)
                            // 悬浮玻璃（docs/32 §32.3.3），与输入栏同一个值、同一套下限
                            .floatingGlassBackground(colors.card, InterfaceControl.INPUT_PANEL, surface, plate = plate)
                            // 半透明 Liquid 由玻璃 surface 自己负责轮廓；不能再叠一圈静止的 1dp border。
                            // 实色回退（关闭透明度）仍保留原来的关键线。
                            .then(
                                if (liquid && surface.alpha < 1f) Modifier
                                else Modifier.border(
                                    1.dp,
                                    colors.outline.copy(alpha = colors.outline.alpha * InputSurfaceBorderAlpha),
                                    shape,
                                ),
                            )
                            .heightIn(max = 360.dp)
                            .verticalScroll(androidx.compose.runtime.key(pageKey) { rememberScrollState() })
                            .padding(InputPanelContentInset),
                    ) {
                        CompositionLocalProvider(LocalBackdropSource provides (plate ?: parent)) { content() }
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
        if (gpt && page == InputPanelState.ATTACH) {
            Spacer(Modifier.height(12.dp))
            for ((next, label, icon) in listOf(
                Triple(InputPanelState.THINKING, R.string.input_thinking, ImageVector.vectorResource(R.drawable.ic_lucide_sparkles)),
                Triple(InputPanelState.SETTINGS, R.string.input_settings, ImageVector.vectorResource(R.drawable.ic_lucide_settings)),
                Triple(InputPanelState.STATS, R.string.stats_context_usage, AppIcons.Info),
            )) {
                val ink = MaterialTheme.colorScheme.onSurface
                // 这是面板里的导航行，不是按钮：只保留平面点击，不挂 controlPress/controlSurface。
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clip(panelItemShape())
                    .simpleRowClick(ink, { onNavigate(next) }).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(icon, null, Modifier.size(20.dp), tint = ink)
                    Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Icon(AppIcons.ChevronRight, null, Modifier.size(16.dp), tint = ink.copy(alpha = .55f))
                }
            }
        }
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
private fun PanelDivider(modifier: Modifier = Modifier) {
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
@Composable
fun ThinkingPanelContent(
    settings: ConversationSettings,
    onSettingsChange: (ConversationSettings) -> Unit,
    models: List<ModelInfo>,
    onRefreshModels: () -> Unit,
    refreshing: Boolean = false,
    hint: String? = null,
    /** 当前通道是否支持智能搜索；不支持时不显示这一项。 */
    showWebSearch: Boolean = false,
    webSearchEnabled: Boolean = false,
    onToggleWebSearch: () -> Unit = {},
    modifier: Modifier = Modifier,
    supportsExplicitThinkingOff: Boolean = false,
    automaticWebSearch: Boolean = false,
    toolsFrozen: Boolean = false,
    onConfigureApi: (() -> Unit)? = null,
) {
    val colors = LocalChatColors.current
    val minimumRequiredEffort = settings.model.minimumRequiredEffort()
    val availableLevels = ReasoningLevel.forModel(settings.model)
    val levels = if (minimumRequiredEffort != null) availableLevels.filter { it.enabled }.ifEmpty {
        ReasoningLevel.entries.filter { it.apiValue == minimumRequiredEffort }.ifEmpty { availableLevels }
    } else availableLevels
    val selectedLevel = if (settings.reasoningLevel in levels) settings.reasoningLevel else {
        val effort = settings.model.resolveReasoningEffort(settings.reasoningLevel.apiValue) ?: minimumRequiredEffort
        levels.firstOrNull { it.apiValue == effort } ?: levels.first()
    }
    val selectedTick = levels.indexOf(selectedLevel)
    val defaultLabel = stringResource(R.string.reasoning_default)
    val labels = levels.map { level ->
        val usesDefault = level == ReasoningLevel.OFF && !supportsExplicitThinkingOff && settings.model.effortLevels?.none {
            it in com.simplechat.app.net.ReasoningWire.offLevels
        } == true
        if (usesDefault) defaultLabel else level.label
    }
    val supportsThinking = settings.model.supportsThinking

    Column(modifier = modifier.fillMaxWidth()) {

        /*
         * ── 智能搜索 ──────────────────────────────────────
         *
         * 放在**最前面**：它是这一轮"要不要联网"的开关，与下面的思考档位同属
         * "这一条消息怎么生成"。原先它在输入栏上是个独立图标，和思考入口并排时
         * 两个都是"打开面板"的形状，功能却不同类 —— 收进同一个面板后语义就清楚了。
         */
        if (showWebSearch) {
            PanelSectionTitle(text = stringResource(R.string.web_search))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .flatRowClick(
                        MaterialTheme.colorScheme.onSurface,
                        enabled = !automaticWebSearch && !toolsFrozen,
                        onClick = onToggleWebSearch,
                    )
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.web_search),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                // 全应用同一个 AppSwitch —— 别在这里用 M3 的 Switch（52dp，比行标题还大）
                AppSwitch(
                    checked = automaticWebSearch || webSearchEnabled,
                    enabled = !automaticWebSearch && !toolsFrozen,
                    onCheckedChange = { onToggleWebSearch() },
                )
            }
            Spacer(Modifier.size(12.dp))
        }

        // ── 思考档位 ──────────────────────────────────────
        PanelSectionTitle(
            text = stringResource(R.string.input_thinking),
            trailing = {
                Text(
                    text = if (supportsThinking) labels[selectedTick] else stringResource(R.string.input_model_unsupported),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (supportsThinking) MaterialTheme.colorScheme.primary else colors.placeholder,
                )
            },
        )

        Spacer(Modifier.size(4.dp))

        // 与「字体大小」页用**同一个** AppSlider：正圆指示器、按压缩放、点击可跳档
        if (levels.size > 1) AppSlider(
            value = selectedTick.toFloat(),
            onValueChange = { raw ->
                onSettingsChange(
                    settings.copy(
                        reasoningLevel = levels[raw.roundToInt().coerceIn(levels.indices)],
                    ),
                )
            },
            valueRange = 0f..levels.lastIndex.toFloat(),
            intervals = (levels.size - 1).coerceAtLeast(0),
            enabled = supportsThinking,
            // 文案交给滑块自己排，中心才会和刻度严格对齐
            tickLabels = labels,
            selectedTick = selectedTick,
        )

        Spacer(Modifier.size(8.dp))

        Text(
            text = when {
                !supportsThinking -> stringResource(R.string.input_thinking_unsupported)
                minimumRequiredEffort != null -> stringResource(R.string.input_thinking_minimum)
                else -> stringResource(R.string.input_thinking_hint)
            },
            style = MaterialTheme.typography.labelSmall,
            color = colors.placeholder,
        )

        Spacer(Modifier.size(16.dp))
        PanelDivider()
        Spacer(Modifier.size(16.dp))

        // ── 模型列表 ──────────────────────────────────────
        PanelSectionTitle(
            text = stringResource(R.string.label_model),
            trailing = {
                CapsuleButton(
                    text = if (refreshing) stringResource(R.string.models_refreshing) else stringResource(R.string.models_refresh),
                    leadingIcon = AppIcons.Refresh,
                    enabled = !refreshing,
                    onClick = onRefreshModels,
                )
            },
        )

        hint?.let {
            Spacer(Modifier.size(6.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
            )
        }

        Spacer(Modifier.size(8.dp))

        if (models.isEmpty()) {
            Text(
                text = stringResource(R.string.models_empty),
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
            )
        } else {
            models.forEach { model ->
                ModelRow(
                    model = model,
                    selected = model.id == settings.model.id,
                    onClick = { onSettingsChange(settings.copy(model = model)) },
                )
            }
        }
        if (onConfigureApi != null) {
            CapsuleButton(stringResource(R.string.input_configure_api), onClick = onConfigureApi,
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp))
        }
    }
}

@Composable
private fun ModelRow(
    model: ModelInfo,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalChatColors.current
    val shape = panelItemShape()
    val tagVision = stringResource(R.string.model_tag_vision)
    val tagThinking = stringResource(R.string.model_tag_thinking)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .then(
                if (selected) Modifier.background(colors.capsuleSelected) else Modifier,
            )
            .flatRowClick(MaterialTheme.colorScheme.onSurface, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = model.displayName,
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    append(model.id)
                    if (model.supportsVision) append(" · $tagVision")
                    if (model.supportsThinking) append(" · $tagThinking")
                    append(" · ${model.contextWindow / 1000}K")
                },
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            Icon(
                imageVector = AppIcons.Check,
                contentDescription = stringResource(R.string.model_current),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

// ══════════════════════════════════════════════════════════
//  面板二：对话统计 + 上下文压缩
// ══════════════════════════════════════════════════════════

/**
 * 统计面板。
 *
 * 所有 token 数都是**本地估算**（`TokenEstimate`），面板里会写明 ——
 * 让用户以为这是精确值，比给个粗略值更糟。
 */
@Composable
fun ContextPanelContent(
    stats: ContextStats,
    compaction: CompactionEntity?,
    compacting: Boolean,
    onCompact: () -> Unit,
    onCompactWithDetail: (CompactionDetailLevel) -> Unit = { onCompact() },
    onCancelCompact: () -> Unit,
    onClearCompaction: () -> Unit,
    onUpdateSummary: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** 服务端回报的**最近一次**请求用量；没发过请求时为 null。 */
    usage: RequestUsage? = null,
    showUsageCost: Boolean = false,
    compactionStatus: String? = null,
) {
    val colors = LocalChatColors.current
    // 图例展开归 Rust `chat_ui::input_panel_ui_state`（第 38 个注册表）所有。
    val panelUi = remember { InputPanelUiStateController() }
    DisposableEffect(panelUi) { onDispose { panelUi.close() } }
    val legendExpanded = panelUi.legendExpanded
    val expandLabel = stringResource(R.string.context_legend_expand)
    val collapseLabel = stringResource(R.string.context_legend_collapse)

    Column(modifier = modifier.fillMaxWidth()) {

        // ── 占用 ──────────────────────────────────────────
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(panelItemShape())
                .flatRowClick(MaterialTheme.colorScheme.onSurface) { panelUi.toggleLegend() }
                .semantics {
                    contentDescription = if (legendExpanded) collapseLabel else expandLabel
                    stateDescription = if (legendExpanded) collapseLabel else expandLabel
                    role = Role.Button
                }
                .padding(vertical = 3.dp),
        ) {
            PanelSectionTitle(
                text = stringResource(R.string.stats_context_usage),
                trailing = {
                    Text(
                        text = "${stats.percent}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = when {
                            stats.ratio >= stats.dangerRatio -> colors.danger
                            stats.ratio >= stats.warningRatio -> colors.warning
                            else -> MaterialTheme.colorScheme.primary
                        },
                    )
                },
            )

            Spacer(Modifier.size(8.dp))

            SegmentedUsageBar(stats = stats)

            Spacer(Modifier.size(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            R.string.stats_tokens_estimate,
                            TokenEstimate.format(stats.usedTokens),
                            TokenEstimate.format(stats.windowTokens),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.placeholder,
                    )

                    if (stats.unknownAttachmentCount > 0) {
                        Spacer(Modifier.size(4.dp))
                        Text(
                            text = stringResource(
                                R.string.context_unknown_attachments,
                                stats.unknownAttachmentCount,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.placeholder,
                        )
                    }

                    if (stats.ratio >= stats.warningRatio) {
                        Spacer(Modifier.size(4.dp))
                        Text(
                            text = stringResource(
                                if (stats.usedTokens >= stats.windowTokens) {
                                    R.string.context_usage_overflow
                                } else {
                                    R.string.context_usage_warning
                                },
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (stats.usedTokens >= stats.windowTokens) colors.danger else colors.warning,
                        )
                    }

                    if (stats.compactedTokenSaving > 0) {
                        Spacer(Modifier.size(6.dp))
                        Text(
                            text = stringResource(
                                R.string.stats_compacted_saving,
                                TokenEstimate.format(stats.compactedTokenSaving),
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Spacer(Modifier.size(8.dp))
                Icon(
                    imageVector = if (legendExpanded) AppIcons.ChevronUp else AppIcons.ChevronDown,
                    contentDescription = null,
                    tint = if (legendExpanded) MaterialTheme.colorScheme.primary else colors.placeholder,
                    modifier = Modifier
                        .padding(bottom = 1.dp)
                        .size(16.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = legendExpanded,
            enter = fadeIn(tween(160)) + expandVertically(tween(180, easing = MotionEasing)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(160, easing = MotionEasing)),
        ) {
            ContextLegend(stats)
        }

        Spacer(Modifier.size(16.dp))
        PanelDivider()
        Spacer(Modifier.size(16.dp))

        // ── 统计 ──────────────────────────────────────────
        PanelSectionTitle(text = stringResource(R.string.stats_title))

        Spacer(Modifier.size(10.dp))

        StatRow(stringResource(R.string.stats_total_tokens), "${TokenEstimate.format(stats.totalTokens)} tokens")
        StatRow(stringResource(R.string.stats_message_count), stringResource(R.string.stats_messages, stats.messageCount))
        StatRow(
            label = stringResource(R.string.stats_avg_ttft),
            value = stats.avgTtftMs?.let { "$it ms" } ?: "—",
        )
        StatRow(
            label = stringResource(R.string.stats_avg_tps),
            value = stats.avgTps?.let { "${it.roundToInt()} tok/s" } ?: "—",
        )
        StatRow(
            label = stringResource(R.string.stats_total_thinking),
            value = stats.totalThinkingSeconds?.let { stringResource(R.string.stats_seconds, it) } ?: "—",
        )

        /*
         * 缓存命中率：**服务端回报的真实数字**，只代表最近一次请求。
         *
         * 与上面几行的口径不同 —— 那些是本地估算，这一行是服务端说的。所以措辞里
         * 明确写「最近一次」，避免被读成"这条会话的平均值"。
         * 服务端没报缓存字段（部分兼容网关）时整行不出现，不显示假的 0%。
         */
        usage?.cacheHitRatio?.let { ratio ->
            StatRow(
                label = stringResource(R.string.stats_cache_hit),
                value = stringResource(
                    R.string.stats_cache_hit_value,
                    TokenEstimate.format(usage.cacheHitTokens ?: 0),
                    TokenEstimate.format(usage.promptTokens),
                    (ratio * 100).roundToInt(),
                ),
            )
        }

        /*
         * 本会话消耗：服务端回报的 usage 逐轮累加。
         *
         * 口径与上面「最近一次」不同：这里每轮请求的 prompt 都计入（那才是真实计费，
         * 上下文每轮都要重发）。老数据没有 usage，则整块不出现，不显示一堆 0。
         */
        if (stats.usageReplies > 0) {
            StatRow(
                label = stringResource(R.string.stats_usage_requests),
                value = stringResource(R.string.stats_usage_requests_value, stats.usageReplies),
            )
            StatRow(
                label = stringResource(R.string.stats_usage_input),
                value = "${TokenEstimate.format(stats.usagePromptTokens)} tokens",
            )
            StatRow(
                label = stringResource(R.string.stats_usage_output),
                value = "${TokenEstimate.format(stats.usageCompletionTokens)} tokens",
            )
            if (stats.usageCacheHitTokens > 0) {
                StatRow(
                    label = stringResource(R.string.stats_usage_cache_hit),
                    value = "${TokenEstimate.format(stats.usageCacheHitTokens)} tokens",
                )
            }
            if (showUsageCost) {
                StatRow(
                    label = stringResource(R.string.stats_usage_cost),
                    value = Pricing.format(stats.usageCost),
                )
                Spacer(Modifier.size(4.dp))
                Text(
                    text = stringResource(R.string.stats_usage_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.placeholder,
                )
            }
        }

        Spacer(Modifier.size(16.dp))
        PanelDivider()
        Spacer(Modifier.size(16.dp))

        // ── 压缩 ──────────────────────────────────────────
        CompactionSection(
            compaction = compaction,
            compacting = compacting,
            onCompact = onCompact,
            onCompactWithDetail = onCompactWithDetail,
            onCancelCompact = onCancelCompact,
            onClearCompaction = onClearCompaction,
            onUpdateSummary = onUpdateSummary,
            compactionStatus = compactionStatus,
            autoCompactRemainingTokens = stats.autoCompactRemainingTokens,
            autoCompactThresholdReached = stats.usedTokens >= stats.autoCompactThresholdTokens,
        )
    }
}

/**
 * 分段占用条。
 *
 * 已占用类别按请求顺序排列，灰色预留和空闲空间排在后面。点击整条进度条展开图例；
 * 圆环与 `usedTokens` 仍然只看实际占用，不把预留算进去。
 */
@Composable
private fun SegmentedUsageBar(
    stats: ContextStats,
) {
    val colors = LocalChatColors.current
    val segments = stats.segments.filter { it.tokens > 0 }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(PillShape)
                .background(colors.outline),
        ) {
            segments.forEach { segment ->
                val color = contextSegmentColor(segment.kind)
                Box(
                    modifier = Modifier
                        .weight(segment.tokens.toFloat())
                        .fillMaxHeight()
                        .background(color),
                )
            }
        }
    }
}

@Composable
private fun ContextLegend(stats: ContextStats) {
    val colors = LocalChatColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
    ) {
        Text(
            text = stringResource(R.string.context_legend_title),
            style = MaterialTheme.typography.labelSmall,
            color = colors.placeholder,
        )
        Spacer(Modifier.size(4.dp))
        stats.segments.filter { it.tokens > 0 }.forEach { segment ->
            ContextLegendRow(
                segment = segment,
                windowTokens = stats.windowTokens,
            )
        }
    }
}

@Composable
private fun ContextLegendRow(segment: ContextSegment, windowTokens: Int) {
    val colors = LocalChatColors.current
    val percent = if (windowTokens <= 0) 0f else segment.tokens.toFloat() / windowTokens * 100f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(contextSegmentColor(segment.kind)),
        )
        Spacer(Modifier.size(9.dp))
        Text(
            text = contextSegmentLabel(segment.kind),
            style = MaterialTheme.typography.labelMedium,
            color = if (segment.isUsed) MaterialTheme.colorScheme.onSurface else colors.placeholder,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = TokenEstimate.format(segment.tokens),
            style = MaterialTheme.typography.labelMedium,
            color = if (segment.isUsed) MaterialTheme.colorScheme.onSurface else colors.placeholder,
            textAlign = TextAlign.End,
            modifier = Modifier.width(58.dp),
        )
        Text(
            text = formatContextPercent(percent),
            style = MaterialTheme.typography.labelMedium,
            color = if (segment.isUsed) MaterialTheme.colorScheme.onSurface else colors.placeholder,
            textAlign = TextAlign.End,
            modifier = Modifier.width(58.dp),
        )
    }
}

private fun formatContextPercent(percent: Float): String = when {
    percent <= 0f -> "0%"
    percent < 0.1f -> "<0.1%"
    percent >= 10f -> "${percent.roundToInt()}%"
    else -> "${(percent * 10f).roundToInt() / 10f}%"
}

@Composable
private fun StatRow(label: String, value: String) {
    val colors = LocalChatColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = colors.placeholder,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
internal fun CompactionSection(
    compaction: CompactionEntity?,
    compacting: Boolean,
    onCompact: () -> Unit,
    onCancelCompact: () -> Unit,
    onClearCompaction: () -> Unit,
    onUpdateSummary: (String) -> Unit,
    compactionStatus: String? = null,
    autoCompactRemainingTokens: Int? = null,
    autoCompactThresholdReached: Boolean = false,
    onCompactWithDetail: (CompactionDetailLevel) -> Unit = { onCompact() },
) {
    val colors = LocalChatColors.current
    var editing by remember { mutableStateOf(false) }
    var draft by remember(compaction?.id, compaction?.summary) { mutableStateOf(compaction?.summary.orEmpty()) }

    PanelSectionTitle(text = stringResource(R.string.compact_title))

    Spacer(Modifier.size(6.dp))

    Text(
        text = stringResource(R.string.compact_note),
        style = MaterialTheme.typography.labelSmall,
        color = colors.placeholder,
    )

    Spacer(Modifier.size(12.dp))

    when {
        // ── 正在压缩 ─────────────────────────────────────
        compacting -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LoadingIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.size(10.dp))
                Text(
                    text = compactionStatus ?: stringResource(R.string.compact_running),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                CapsuleButton(text = stringResource(R.string.action_cancel), onClick = onCancelCompact)
            }
        }

        // ── 已有摘要 ─────────────────────────────────────
        compaction != null -> {
            Text(
                text = stringResource(R.string.compact_summarized),
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
            )
            Spacer(Modifier.size(8.dp))

            if (editing) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(panelItemShape())
                        .background(colors.fieldBackground)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 260.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    )
                }
                Spacer(Modifier.size(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    CapsuleButton(
                        text = stringResource(R.string.action_cancel),
                        onClick = {
                            draft = compaction.summary
                            editing = false
                        },
                    )
                    Spacer(Modifier.size(8.dp))
                    CapsuleButton(
                        text = stringResource(R.string.action_save),
                        selected = true,
                        // 空摘要会让覆盖范围内的原文从请求里消失，又没有摘要可发。
                        enabled = draft.isNotBlank(),
                        onClick = {
                            onUpdateSummary(draft)
                            editing = false
                        },
                    )
                }
            } else {
                ReadOnlyBox(text = compaction.summary, maxHeight = 200.dp)
                Spacer(Modifier.size(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CompactionChoiceButton(
                        text = stringResource(R.string.compact_redo),
                        leadingIcon = AppIcons.Refresh,
                        onSelect = onCompactWithDetail,
                    )
                    Spacer(Modifier.weight(1f))
                    AutoCompactHint(
                        remainingTokens = autoCompactRemainingTokens,
                        thresholdReached = autoCompactThresholdReached,
                    )
                }
                Spacer(Modifier.size(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CapsuleButton(
                        text = stringResource(R.string.action_edit),
                        leadingIcon = AppIcons.Edit,
                        onClick = {
                            draft = compaction.summary
                            editing = true
                        },
                    )
                    CapsuleButton(
                        text = stringResource(R.string.compact_discard),
                        leadingIcon = AppIcons.Close,
                        onClick = onClearCompaction,
                    )
                }
            }
        }

        // ── 尚未压缩 ─────────────────────────────────────
        else -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompactionChoiceButton(
                    text = stringResource(R.string.compact_start),
                    leadingIcon = AppIcons.Collapse,
                    /*
                     * ⚠️ 这里**不要** `selected = true`。
                     *
                     * `selected` 的语义是"这个选项当前是开着的"，而这个分支的前提恰恰是
                     * **还没压缩** —— 顶着一个选中态等于告诉用户"已经压过了"。
                     * 之前它的底色是淡蓝、不扎眼；换成别的主题色之后一眼就是错的。
                     *
                     * 这一屏只有它一个按钮、下面还跟着说明，本来就是视觉重心，
                     * 不需要再借选中态来强调。
                     */
                    onSelect = onCompactWithDetail,
                )
                Spacer(Modifier.weight(1f))
                AutoCompactHint(
                    remainingTokens = autoCompactRemainingTokens,
                    thresholdReached = autoCompactThresholdReached,
                )
            }
            Spacer(Modifier.size(8.dp))
            Text(
                text = stringResource(R.string.compact_desc),
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
            )
        }
    }
}

@Composable
private fun CompactionChoiceButton(
    text: String,
    leadingIcon: ImageVector,
    onSelect: (CompactionDetailLevel) -> Unit,
) {
    // 压缩档位菜单开关归 Rust `chat_ui::input_panel_ui_state` 所有；布局/动画留 Compose。
    val panelUi = remember { InputPanelUiStateController() }
    DisposableEffect(panelUi) { onDispose { panelUi.close() } }
    val menuOpen = panelUi.compactionMenuOpen
    Box {
        CapsuleButton(
            text = text,
            leadingIcon = leadingIcon,
            trailingIcon = AppIcons.ChevronDown,
            onClick = { panelUi.setCompactionMenuOpen(true) },
        )
        AppMenu(
            expanded = menuOpen,
            onDismissRequest = { panelUi.setCompactionMenuOpen(false) },
            alignEnd = false,
        ) {
            CompactionDetailLevel.entries.forEach { detail ->
                AppMenuItem(
                    label = stringResource(detail.labelRes),
                ) {
                    panelUi.setCompactionMenuOpen(false)
                    onSelect(detail)
                }
            }
        }
    }
}

@Composable
private fun AutoCompactHint(
    remainingTokens: Int?,
    thresholdReached: Boolean,
) {
    val text = when {
        remainingTokens == null -> null
        thresholdReached || remainingTokens <= 0 -> stringResource(R.string.auto_compact_threshold_reached)
        else -> stringResource(R.string.auto_compact_remaining, TokenEstimate.format(remainingTokens))
    } ?: return
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = LocalChatColors.current.placeholder,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ReadOnlyBox(text: String, maxHeight: androidx.compose.ui.unit.Dp) {
    val colors = LocalChatColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(panelItemShape())
            .background(colors.fieldBackground)
            .heightIn(max = maxHeight)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = colors.processText,
        )
    }
}

// ══════════════════════════════════════════════════════════
//  面板四：对话设置
// ══════════════════════════════════════════════════════════

/**
 * 对话设置面板：对话模式 / 系统提示词 / 采样参数。
 *
 * 参数区严格按服务端真实行为置灰（设计文档 §5.4）：
 * `temperature` 思考模式下**静默失效**，`top_p` 反而只在思考模式下生效。
 * 这两条不说明白，用户会以为参数生效了其实没有。
 */
/**
 * 对话名称输入框。
 *
 * ### 为什么要自己存一份草稿
 *
 * 不能直接把库里的标题当输入值：那个值是**异步观察**回来的
 * （抽屉改名、AI 起名都会让 Flow 重发），而流式期间会话行还会被 checkpoint
 * 反复更新 —— 直接绑库，打字打到一半就可能被旧值盖回去。
 *
 * 所以草稿留在本地、落库走防抖；顶栏与抽屉由库那边统一同步。
 *
 * [conversationId] 只当 `remember` 的 key：换会话要换一份草稿。「新对话」时是 `null`，
 * 那一份草稿跟它的待用标题一样，都挂在还没建的那个会话名下。
 */
@Composable
private fun NameField(
    conversationId: String?,
    title: String,
    onTitleChange: (String) -> Unit,
) {
    val colors = LocalChatColors.current
    var draft by remember(conversationId) { mutableStateOf(title) }
    var focused by remember(conversationId) { mutableStateOf(false) }

    /*
     * 外部改名（抽屉 / AI 起名）时跟上，但**正在输入时不打断**。
     *
     * 刻意只把 `title` 当 key、不把 `focused` 一起放进去：失焦那一瞬间库里
     * 往往还是旧值（防抖刚落库），那时重跑会把用户刚打的字盖回去。
     */
    LaunchedEffect(title) {
        if (!focused) draft = title
    }

    // 停手 400ms 落库 —— 与「会话补充提示词」同一档。理由也一样：
    // 逐字写库会让抽屉里的排序和标题一路乱跳
    LaunchedEffect(draft) {
        if (draft == title) return@LaunchedEffect
        delay(400)
        onTitleChange(draft)
    }

    PanelSectionTitle(text = stringResource(R.string.input_conversation_name))
    Spacer(Modifier.size(8.dp))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(panelItemShape())
            .background(colors.fieldBackground)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        BasicTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                color = MaterialTheme.colorScheme.onSurface,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            decorationBox = { inner ->
                Box {
                    if (draft.isEmpty()) {
                        Text(
                            text = stringResource(R.string.input_conversation_name_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.placeholder,
                        )
                    }
                    inner()
                }
            },
        )
    }
}

@Composable
fun ConversationSettingsPanelContent(
    settings: ConversationSettings,
    onSettingsChange: (ConversationSettings) -> Unit,
    presets: List<Preset>,
    /** 当前会话 id；未落库的新对话为 null。 */
    conversationId: String?,
    /** 当前标题。**从库来**（见 `ChatViewModel.observeTitle`），不是本地副本。 */
    title: String,
    /** 改名回调；未落库的新对话传 null（还没有会话可改）。 */
    onTitleChange: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    /** 有会话可导出时为非空；未落库的新对话传 null。 */
    onWallpaperClick: (() -> Unit)? = null,
    onExportMarkdown: (() -> Unit)? = null,
    onExportJson: (() -> Unit)? = null,
    exportHint: String? = null,
    officialPro: Boolean = false,
    memoryEnabled: Boolean? = null,
    memoryToggleEnabled: Boolean = true,
    onMemoryChange: (Boolean) -> Unit = {},
) {
    val colors = LocalChatColors.current
    // 提示词预览展开/导出菜单开关归 Rust `chat_ui::input_panel_ui_state` 所有。
    val panelUi = remember { InputPanelUiStateController() }
    DisposableEffect(panelUi) { onDispose { panelUi.close() } }
    val promptPreviewExpanded = panelUi.promptPreviewExpanded
    val exportMenuOpen = panelUi.exportMenuOpen

    Column(modifier = modifier.fillMaxWidth()) {

        /*
         * ── ⓪ 对话名称 ────────────────────────────────────
         *
         * 放在**最上面**：它是这个面板里唯一"改完立刻在别处看得见"的项
         * （顶栏 + 抽屉），而下面的系统提示词、预设都只影响下一轮请求。
         *
         * 到这里为止，标题一共有**四种**确定方式：抽屉里重命名、AI 用 flash
         * 档起名、这个框、以及**「新对话」的待用标题**（发出第一条消息之前
         * 就起好的名，见 §35）。前三者都只写库、界面统一由 `observeTitle` 回流；
         * 待用标题是例外 —— 那时库里还没有行，内存里这份就是唯一的真相。
         */
        if (onTitleChange != null) {
            NameField(
                conversationId = conversationId,
                title = title,
                onTitleChange = onTitleChange,
            )
            Spacer(Modifier.size(12.dp))
        }

        if (memoryEnabled != null) {
            PanelSectionTitle(stringResource(R.string.input_conversation_memory))
            Spacer(Modifier.size(8.dp))
            val memoryLabel = stringResource(R.string.input_conversation_memory_toggle)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(memoryLabel, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                AppSwitch(
                    checked = memoryEnabled,
                    onCheckedChange = onMemoryChange,
                    enabled = memoryToggleEnabled,
                    modifier = Modifier.semantics { contentDescription = memoryLabel },
                )
            }
            Spacer(Modifier.size(4.dp))
            Text(stringResource(R.string.input_conversation_memory_hint), style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder)
            Spacer(Modifier.size(12.dp))
        }

        /*
         * 对话模式切换**暂时撤下**：扮演模式是远期功能，现在把两个选项
         * 并列摆出来，等于让用户在两件当前不等价的事情之间做选择。
         * 默认创作模式，`ConversationMode` 与 `SegmentedSwitch` 都保留给以后。
         */

        // ── ① 系统提示词 ──────────────────────────────────
        PanelSectionTitle(
            text = stringResource(R.string.input_system_prompt),
            trailing = {
                Text(
                    text = stringResource(
                        R.string.input_preset_count,
                        settings.enabledPresetIds.size,
                        presets.size,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.placeholder,
                )
            },
        )

        Spacer(Modifier.size(8.dp))

        // 预设：可多选、按序拼接（扮演模式下每张预设即一个角色）
        presets.forEach { preset ->
            val enabled = preset.id in settings.enabledPresetIds
            val shape = panelItemShape()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .then(if (enabled) Modifier.background(colors.capsuleSelected) else Modifier)
                    .flatRowClick(MaterialTheme.colorScheme.onSurface) {
                        val next = if (enabled) {
                            settings.enabledPresetIds - preset.id
                        } else {
                            settings.enabledPresetIds + preset.id
                        }
                        onSettingsChange(settings.copy(enabledPresetIds = next))
                    }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (enabled) AppIcons.CircleCheck else AppIcons.Circle,
                    contentDescription = null,
                    tint = if (enabled) MaterialTheme.colorScheme.primary else colors.placeholder,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = preset.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = preset.content,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.placeholder,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.size(12.dp))

        PanelSectionTitle(text = stringResource(R.string.input_extra_prompt))
        Spacer(Modifier.size(8.dp))

        val fieldShape = panelItemShape()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(fieldShape)
                .background(colors.fieldBackground)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            BasicTextField(
                value = settings.systemPrompt,
                onValueChange = { onSettingsChange(settings.copy(systemPrompt = it)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp, max = 140.dp),
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox = { inner ->
                    Box {
                        if (settings.systemPrompt.isEmpty()) {
                            Text(
                                text = stringResource(R.string.input_extra_prompt_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.placeholder,
                            )
                        }
                        inner()
                    }
                },
            )
        }

        // 最终提示词预览：创作工具最怕黑盒，必须能一眼看到实际发出去的内容
        Spacer(Modifier.size(10.dp))
        val composed = settings.composedSystemPrompt(presets)
        Row(
            modifier = Modifier
                .clip(PillShape)
                .flatRowClick(MaterialTheme.colorScheme.primary) { panelUi.togglePromptPreview() }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = if (composed.isBlank()) {
                    stringResource(R.string.input_prompt_empty)
                } else {
                    stringResource(R.string.input_prompt_preview)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Icon(
                imageVector = if (promptPreviewExpanded) AppIcons.ChevronUp else AppIcons.ChevronDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
        }

        AnimatedVisibility(visible = promptPreviewExpanded) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(panelItemShape())
                    .background(colors.fieldBackground)
                    .padding(12.dp),
            ) {
                Text(
                    text = composed.ifBlank { stringResource(R.string.input_prompt_blank) },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.processText,
                )
            }
        }

        Spacer(Modifier.size(16.dp))
        PanelDivider()
        Spacer(Modifier.size(16.dp))

        // ── ③ 采样参数 ────────────────────────────────────
        PanelSectionTitle(text = stringResource(R.string.input_sampling))

        Spacer(Modifier.size(8.dp))

        ParamSlider(
            label = stringResource(R.string.input_param_temperature),
            valueText = formatFloat(settings.temperature),
            value = settings.temperature,
            range = 0f..2f,
            enabled = !settings.thinkingEnabled,
            disabledHint = stringResource(R.string.input_param_temp_disabled),
            onValueChange = { onSettingsChange(settings.copy(temperature = it)) },
        )

        ParamSlider(
            label = "top_p",
            valueText = formatFloat(settings.topP),
            value = settings.topP,
            range = if (officialPro) 0.01f..1f else 0.95f..1f,
            enabled = if (officialPro) !settings.thinkingEnabled else settings.thinkingEnabled,
            disabledHint = stringResource(if (officialPro) R.string.pro_top_p_hint else R.string.input_param_top_p_disabled),
            onValueChange = { onSettingsChange(settings.copy(topP = it)) },
        )

        Spacer(Modifier.size(16.dp))
        PanelDivider()
        Spacer(Modifier.size(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.input_conversation_wallpaper), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(if (onWallpaperClick == null) R.string.input_conversation_wallpaper_unsaved else R.string.input_conversation_wallpaper_hint),
                    style = MaterialTheme.typography.labelSmall, color = colors.placeholder,
                )
            }
            if (onWallpaperClick != null) CapsuleButton(
                text = stringResource(R.string.input_conversation_wallpaper_edit),
                leadingIcon = AppIcons.Image,
                onClick = onWallpaperClick,
            )
        }

        // ── 导出当前对话 ──────────────────────────────────
        Spacer(Modifier.size(16.dp))
        PanelDivider()
        Spacer(Modifier.size(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.input_export_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (onExportMarkdown != null) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        colors.placeholder
                    },
                )
                Text(
                    text = exportHint ?: stringResource(R.string.input_export_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.placeholder,
                )
            }
            if (onExportMarkdown != null) {
                // 两种导出服务两种用途，用菜单分开（见仓库里 exportConversationMarkdown 的注释）
                Box {
                    CapsuleButton(
                        text = stringResource(R.string.input_export),
                        leadingIcon = AppIcons.Download,
                        onClick = { panelUi.setExportMenuOpen(true) },
                    )
                    AppMenu(
                        expanded = exportMenuOpen,
                        onDismissRequest = { panelUi.setExportMenuOpen(false) },
                    ) {
                        AppMenuItem(stringResource(R.string.input_export_markdown), AppIcons.Feather) {
                            panelUi.setExportMenuOpen(false)
                            onExportMarkdown()
                        }
                        AppMenuItem(stringResource(R.string.input_export_json), AppIcons.Database) {
                            panelUi.setExportMenuOpen(false)
                            onExportJson?.invoke()
                        }
                    }
                }
            }
        }
    }
}

/** 带条件说明的参数滑块。禁用时会明确写出原因，而不是只置灰。 */
@Composable
private fun ParamSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    disabledHint: String,
    onValueChange: (Float) -> Unit,
) {
    val colors = LocalChatColors.current

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else colors.placeholder,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                color = if (enabled) MaterialTheme.colorScheme.primary else colors.placeholder,
            )
        }

        AppSlider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            enabled = enabled,
        )

        if (!enabled) {
            Text(
                text = disabledHint,
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
            )
            Spacer(Modifier.size(8.dp))
        }
    }
}

private fun formatFloat(value: Float): String =
    ((value * 100f).roundToInt() / 100f).toString()
