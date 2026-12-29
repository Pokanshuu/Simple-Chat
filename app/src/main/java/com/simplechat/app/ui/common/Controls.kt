package com.simplechat.app.ui.common


import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.simplechat.app.data.NativeCore
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.tokens.AppTheme


// ══════════════════════════════════════════════════════════
//  布局刻度
// ══════════════════════════════════════════════════════════

/**
 * 全局间距刻度。
 *
 * 只有一个目的：**别让 12 / 14 / 16 混着用**。此前抽屉里搜索框内缩 16dp、
 * 会话行内缩 8dp，两个色块左右对不齐，一眼就能看出来。
 *
 * B1 起刻度来自本地 [SimpleGrid]（与 Simple_UI 逐值一致）。
 */

object Space {
    /** 屏幕左右安全内边距。所有页面的一级内容都从这里开始。 */
    val Screen = SimpleGrid.screen

    /** 卡片 / 浮层 / 面板的内部内边距。 */
    val Card = SimpleGrid.card

    /** 行内元素之间（图标与文字、相邻按钮）。 */
    val Inline = SimpleGrid.inline

    /** 组内元素的纵向间距。 */
    val Gap = SimpleGrid.gap

    /** 分组之间的纵向间距。 */
    val Section = SimpleGrid.section

    /**
     * 单行条目的统一行高：抽屉会话行、设置里的每一行、菜单项**同一个数**。
     *
     * 抽屉原来 46dp、菜单 46dp、设置行 50/54dp 各写各的，同一块屏幕上三种节奏。
     * 对齐 DeepSeek 官方栅格：参考截图行距约 100px（≈2.19px/dp）→ 46dp，
     * 即「图标 + 22dp 文字 + 上下各 12dp」。抽屉、设置、菜单仍共用这一个数。
     */
    val Row = SimpleGrid.row

    /** 单行条目的上下内边距。与 [Row] 配对使用。 */
    val RowPadY = SimpleGrid.rowPadY

    /** 抽屉、设置和菜单的行首图标尺寸。 */
    val Icon = SimpleGrid.icon

    /** 行首图标与文字的间距。 */
    val IconGap = SimpleGrid.iconGap
}


// ══════════════════════════════════════════════════════════
//  圆角规格：只有四档
// ══════════════════════════════════════════════════════════

/** 胶囊形（全圆角）。**所有**输入框、搜索框、带文字 / 带箭头的按钮一律用它。 */
val PillShape = RoundedCornerShape(percent = 50)


/**
 * 胶囊形搜索 / 输入条的**粗细**（内边距的纵向值）。
 *
 * 抽屉的搜索框与全屏搜索页的搜索框共用 —— 之前一处 10dp、一处 12dp，
 * 两条并排看明显一个粗一个细。**以搜索页那条为准**，横向内边距各留各的
 * （抽屉要与分组标题对齐，见 `HistoryDrawer.DrawerTextInset`）。
 */

val FieldThickness = 12.dp


/** 列表行、小卡片。 */
val SoftShape
    @Composable @ReadOnlyComposable get() = AppTheme.tokens.shapes.softShape


/** 大卡片与浮层菜单。 */
val MenuShape
    @Composable @ReadOnlyComposable get() = AppTheme.tokens.shapes.menuShape


/** 多行容器（输入栏、输入面板）。 */
val ContainerShape
    @Composable @ReadOnlyComposable get() = AppTheme.tokens.shapes.containerShape


/**
 * 输入栏与输入面板共用的描边强度。
 *
 * 两块容器使用同一个形状和面板投影；全局 outline 直接画上去会显得抢，
 * 统一降到 80% 后展开面板时上下边框观感一致。
 */

internal const val InputSurfaceBorderAlpha = 0.80f


/** 消息气泡：靠近发出侧的一角收紧，给内容一个方向感。 */
val BubbleShapeOut
    @Composable @ReadOnlyComposable get() = AppTheme.tokens.shapes.bubbleOut

val BubbleShapeIn
    @Composable @ReadOnlyComposable get() = AppTheme.tokens.shapes.bubbleIn


// ══════════════════════════════════════════════════════════
//  滑块
// ══════════════════════════════════════════════════════════
/**
 * 自定义滑块（App 侧薄适配）：圆点拇指、点轨道直达、刻度线/对齐刻度文案、
 * 档位触感、磁吸停靠全部来自本地 [SimpleSlider]（B1 从 Simple_UI 的 Simple 路径
 * 回迁）；App 只注入主题调色板、卡片色拇指底、labelSmall 字体，
 * 以及 Rust `NativeCore.sliderValue` 的档位取值映射。
 *
 * @param intervals 档位间隔数；0 表示连续无刻度。每个端点和刻度均可选。
 */

@Composable
fun AppSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    intervals: Int = 0,
    enabled: Boolean = true,
    /** 手势结束时回调一次。用于"拖动时只预览、松手才落盘"。 */
    onValueChangeFinished: (() -> Unit)? = null,
    /** 每个刻度的文案；传了就画在轨道下方，中心与刻度严格对齐。 */
    tickLabels: List<String>? = null,
    /** 高亮第几个刻度文案。 */
    selectedTick: Int = -1,
    /** Optional magnetic stop on an otherwise continuous slider. */
    detent: Float? = null,
    /** Multiple magnetic stops, expressed in the same value range. */
    detents: List<Float> = emptyList(),
    /** Positions for [tickLabels]; defaults to evenly spaced positions. */
    tickPositions: List<Float>? = null,
) {
    val colors = LocalChatColors.current
    SimpleSlider(
        value = value,
        onValueChange = onValueChange,
        palette = controlPalette(),
        modifier = modifier,
        valueRange = valueRange,
        intervals = intervals,
        enabled = enabled,
        onValueChangeFinished = onValueChangeFinished,
        tickLabels = tickLabels,
        selectedTick = selectedTick,
        detent = detent,
        detents = detents,
        tickPositions = tickPositions,
        thumbFill = colors.card,
        labelStyle = MaterialTheme.typography.labelSmall,
        stepValue = { x, edge, usable, _, range, count ->
            if (NativeCore.enabled) {
                val span = range.endInclusive - range.start
                NativeCore.sliderValue(range.start, range.endInclusive, span / count, x, edge, edge + usable)
            } else {
                null
            }
        },
    )
}


// ══════════════════════════════════════════════════════════
//  进度环
// ══════════════════════════════════════════════════════════

/**
 * 环形进度。用于「上下文占用」这类**常驻**的少量信息。
 *
 * 比线性进度条省横向空间：一个环 + 4 个字符就能说清"1M 里用了 12k"，
 * 而输入栏第二行本来就很挤。绘制在本地 [SimpleProgressRing]；App 只解析默认轨道色。
 */

@Composable
fun ProgressRing(
    progress: Float,
    color: Color,
    modifier: Modifier = Modifier,
    trackColor: Color = Color.Unspecified,
    size: Dp = 18.dp,
    strokeWidth: Dp = 2.dp,
) {
    val colors = LocalChatColors.current
    SimpleProgressRing(
        progress = progress,
        color = color,
        trackColor = if (trackColor == Color.Unspecified) colors.outline else trackColor,
        modifier = modifier,
        size = size,
        strokeWidth = strokeWidth,
    )
}


/** Host palette for the local button / control wheels (same six fields as before). */
@Composable
internal fun controlPalette(): SimpleControlPalette {
    val colors = LocalChatColors.current
    return SimpleControlPalette(
        primary = MaterialTheme.colorScheme.primary,
        onSurface = MaterialTheme.colorScheme.onSurface,
        placeholder = colors.placeholder,
        outline = colors.outline,
        selectedContainer = colors.capsuleSelected,
        divider = colors.divider,
    )
}


// ══════════════════════════════════════════════════════════
//  开关
// ══════════════════════════════════════════════════════════

/**
 * 紧凑胶囊开关 —— **全应用唯一的开关**。
 *
 * 不用 Material3 `Switch`：它默认 52×32dp，在设置列表和输入面板里比行标题还抢眼，
 * 而且深色下描边偏粗、滑块带一圈投影。这里 38×22dp，轨道胶囊形、滑块正圆 ——
 * 与「图标按钮是圆、带字按钮是胶囊」的规则保持一致。
 *
 * ⚠️ 想改开关大小**只改这里**。此前设置页和输入面板各写了一个 M3 `Switch`，
 * 于是同一个列表里出现了两种大小（52dp 与 40dp），一眼就看出不齐。
 *
 * 用 `toggleable` 而不是 `clickable`：读屏才会念"开关，已选中"，而不是"按钮"。
 */

@Composable
fun AppSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    // 开关布局、磁吸拖动、触感与读屏 Switch 语义都在本地 SimpleSwitch；
    // App 只提供调色板与 Rust 磁吸映射（NativeCore.switchPosition 必须保留）。
    SimpleSwitch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        palette = controlPalette(),
        modifier = modifier,
        enabled = enabled,
        dragPosition = { origin, distance ->
            if (NativeCore.enabled) NativeCore.switchPosition(origin, distance)
            else (origin + distance).coerceIn(0f, 1f)
        },
    )
}


// ══════════════════════════════════════════════════════════
//  按钮：只有两种形状
// ══════════════════════════════════════════════════════════

/**
 * Compact visible circle within a 48dp pointer/touch area. Shared by page headers.
 *
 * 与 Simple_UI `SimpleHeaderAction` 的 Simple 路径一致：48dp 触达区、32dp 实色圆面
 * （`fieldBackground`）、20dp 图标、onSurface 着色、普通 `clickable`。
 */

@Composable
fun PageHeaderAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalChatColors.current
    Box(modifier.size(UiGrid.touchTarget), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(colors.fieldBackground)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = contentDescription,
                modifier = Modifier.size(20.dp),
                colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurface),
            )
        }
    }
}


/**
 * **纯图标按钮 = 圆形。**
 *
 * 全应用只有这一种圆形按钮实现。此前的毛病是圆形 / 胶囊 / 圆角矩形混用，
 * 界面上同一行里三种形状并存，很乱。
 */

@Composable
fun IconCircleButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    iconSize: Dp = 18.dp,
    enabled: Boolean = true,
    /** 非空则铺一层底色。 */
    background: Color? = null,
    tint: Color? = null,
    /** 描边。与「图标 + 箭头」的胶囊入口保持同一套视觉语言。 */
    outlined: Boolean = false,
    outlineColor: Color? = null,
    /** 形状。默认圆形；配合更宽的 [width] 传 `PillShape` 就是胶囊。 */
    shape: Shape = CircleShape,
    /** 宽。默认与 [size] 相同（正方形/圆）；胶囊形要显式给一个更宽的值。 */
    width: Dp = size,
    animateIcon: Boolean = false,
    /** 长按动作；非空时与单击共存（收藏按钮用它选收藏夹）。 */
    onLongClick: (() -> Unit)? = null,
    /** 长按动作的无障碍描述。 */
    onLongClickLabel: String? = null,
) {
    // 按钮布局、长按/按压与图标淡入都在本地 SimpleIconCircleButton；
    // App 只给主题调色板。
    SimpleIconCircleButton(
        icon = icon,
        contentDescription = contentDescription,
        onClick = onClick,
        palette = controlPalette(),
        modifier = modifier,
        size = size,
        iconSize = iconSize,
        enabled = enabled,
        background = background,
        tint = tint,
        outlined = outlined,
        outlineColor = outlineColor,
        shape = shape,
        width = width,
        animateIcon = animateIcon,
        onLongClick = onLongClick,
        onLongClickLabel = onLongClickLabel,
    )
}
