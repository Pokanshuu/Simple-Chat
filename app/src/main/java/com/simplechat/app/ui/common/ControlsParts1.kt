package com.simplechat.app.ui.common

import dev.simpleui.android.CornerGeometry

import dev.simpleui.android.restingSurfaceClip
import dev.simpleui.android.LiquidGrid
import dev.simpleui.android.SimpleGrid
import dev.simpleui.android.UiGrid
import dev.simpleui.android.SimpleMenuMotion
import dev.simpleui.android.simpleRowClick
import dev.simpleui.android.SimpleCapsuleButton
import dev.simpleui.android.SimpleControlPalette
import dev.simpleui.android.SimpleIconCircleButton
import dev.simpleui.android.SimpleProgressRing
import dev.simpleui.android.SimpleSwitch
import dev.simpleui.android.SimpleSlider
import dev.simpleui.android.SimpleHeaderAction
import dev.simpleui.android.MenuLayoutResolver
import dev.simpleui.android.SimpleMenuPositionProvider
import dev.simpleui.android.SimpleMenuDivider
import dev.simpleui.android.SimpleMenuCheck
import dev.simpleui.android.SimpleMenuItem
import dev.simpleui.android.SimpleMenuItemColors
import dev.simpleui.android.SimpleMenuHost
import dev.simpleui.android.SimpleMenuSurfaceAppearance
import dev.simpleui.android.LiquidMenuMotion
import dev.simpleui.android.LiquidMenuState
import dev.simpleui.android.LocalLiquidMenuState
import dev.simpleui.android.liquidMenuInteraction
import dev.simpleui.android.liquidMenuItemInteraction
import dev.simpleui.android.liquidMenuContent
import dev.simpleui.android.neutralMenuSelectionFill
import dev.simpleui.android.rememberLiquidControlPress
import dev.simpleui.android.controlPress
import dev.simpleui.android.styledIconAction
import dev.simpleui.android.controlThumb
import dev.simpleui.android.whiteControlThumb
import dev.simpleui.android.recordControlScene
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.rememberBackdropSource
import com.simplechat.app.ui.theme.rememberLiveBlurAvailable
import androidx.compose.animation.core.spring
import com.simplechat.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt
import kotlin.math.abs
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.floatingPanelSurface
import com.simplechat.app.ui.theme.menuGlassBackground
import com.simplechat.app.ui.theme.tokens.AppTheme
import com.simplechat.app.ui.theme.GlassForeground
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.data.NativeCore
import androidx.compose.ui.graphics.Shape
import androidx.compose.runtime.withFrameNanos



@Composable
internal fun CopyIconButton(size: Dp, iconSize: Dp, tint: Color, description: String, onCopy: () -> Unit) {
    var feedback by remember { mutableIntStateOf(0) }
    LaunchedEffect(feedback) {
        if (feedback != 0) {
            delay(1500)
            feedback = 0
        }
    }
    val copied = feedback != 0
    IconCircleButton(
        icon = if (copied) AppIcons.Check else AppIcons.Copy,
        contentDescription = if (copied) stringResource(R.string.md_copied) else description,
        onClick = {
            onCopy()
            feedback++
        },
        size = size,
        iconSize = iconSize,
        tint = if (copied) MaterialTheme.colorScheme.primary else tint,
        animateIcon = true,
    )
}


/**
 * **带文字的按钮 = 胶囊。**
 *
 * 用于「深度思考」「创作模式」这类标签，以及各处确认按钮。
 */

@Composable
fun CapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    /** true = 描边（默认）；false = 无边框的裸胶囊。 */
    outlined: Boolean = true,
) {
    // 胶囊按钮的静息实心 / 按压瞬态玻璃、边框、图标与单行省略布局在共享
    // Simple UI（SimpleCapsuleButton）；App 只提供调色板、字体与 backdrop。
    SimpleCapsuleButton(
        text = text,
        onClick = onClick,
        palette = controlPalette(),
        modifier = modifier,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        selected = selected,
        enabled = enabled,
        outlined = outlined,
        backdrop = LocalBackdropSource.current?.scene,
        textStyle = MaterialTheme.typography.labelMedium,
    )
}


// ══════════════════════════════════════════════════════════
//  长按菜单
// ══════════════════════════════════════════════════════════

/** 菜单宽度。**固定值** —— 宽度随内容浮动会让同一组件在每处长不一样。 */
val MenuWidth = SimpleGrid.menuWidth


/** 菜单项固定行高。46dp：离 48dp 的触控下限只差一点，视觉上又不至于太松散。 */

/** 菜单与锚点的间隙。 */

/**
 * 为阴影预留的绘制空间。
 *
 * `Popup` 的窗口尺寸就是内容尺寸，阴影画在内容之外的部分会被直接裁掉 ——
 * 表现是浮层边缘"阴影断了"。预留一圈后阴影才能自然扩散。
 * 36dp = 16dp 档在最大面积系数下的外延（约 34dp）+ 一点余量。
 */

internal val MenuShadowBleed = 36.dp


/**
 * App 提供的 Rust 菜单布局解析器：`NativeCore.enabled` 时由 Rust 返回卡片窗口
 * 矩形与支点；返回 null 或 Rust 关闭时共享定位器使用 Compose 内建规则。
 */

internal val rustMenuLayoutResolver = MenuLayoutResolver {
        anchorX, anchorY, anchorWidth, anchorHeight, windowWidth, windowHeight,
        cardWidth, cardHeight, alignment, gapPx, bleedPx,
    ->
    if (!NativeCore.enabled) {
        null
    } else {
        NativeCore.popupLayout(
            anchorX, anchorY, anchorWidth, anchorHeight, windowWidth, windowHeight,
            cardWidth, cardHeight, 0, alignment, gapPx, bleedPx,
        )
    }
}



/**
 * 圆角卡片菜单 —— **全应用唯一的菜单实现**。
 *
 * 刻意不用 Material3 的 `DropdownMenu`：
 * - 它内部会注入 `MenuDefaults.VerticalPadding`（8dp），我们改不掉，
 *   于是菜单顶部/底部总有一道多余的空白；
 * - 行高固定 48dp、宽度随内容浮动，抽屉和对话页两处就会长得不一样。
 *
 * 自绘 `Popup` 后这三件事都由我们说了算，抽屉与对话页的菜单因此能完全同形。
 *
 * `focusable = true` 换来了「点外部关闭」与「返回键关闭」——
 * 这两件事必须自己接回来，否则菜单会关不掉。
 *
 * Liquid 下由菜单表面统一处理按下滑动：选中遮罩按实际条目边界移动，
 * 松手时才提交；Simple 与单独使用的 [AppMenuItem] 保留原有 clickable。
 *
 * ### 为什么需要一个 `mounted`
 *
 * `Popup` 是**独立窗口**，原先的 `if (!expanded) return` 会让它在一帧内消失，
 * 根本没有做退出动画的余地。这里多留一拍：`expanded` 变 false 后先把退出动画
 * 播完，再把 Popup 摘掉。
 */

@Composable
fun AppMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = MenuWidth,
    /** 长按触发时传落点（px，相对锚点）→ 菜单跟手弹出。 */
    touchPoint: IntOffset? = null,
    /** 点击控件触发时默认右对齐锚点右边缘。 */
    alignEnd: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val liquid = com.simplechat.app.ui.theme.LocalUiStyle.current == com.simplechat.app.ui.theme.UiStylePreset.LIQUID
    // 菜单定位/翻转/支点、进出场弹簧、整组按压跟手、阴影留白、表面裁切/描边与
    // Liquid 单一拖拽选择手势全部在共享 SimpleMenuHost；App 只注入主题适配：
    // GlassForeground 对比度、玻璃/亚克力/实时模糊背景、描边色与面板投影 token。
    SimpleMenuHost(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        width = width,
        touchPoint = touchPoint,
        alignEnd = alignEnd,
        liquid = liquid,
        shape = MenuShape,
        shadowBleed = MenuShadowBleed,
        resolver = rustMenuLayoutResolver,
        foreground = { foregroundContent -> GlassForeground(InterfaceControl.MENU) { foregroundContent() } },
        appearance = {
            val colors = LocalChatColors.current
            SimpleMenuSurfaceAppearance(
                surface = floatingPanelSurface(InterfaceControl.MENU),
                background = Modifier.menuGlassBackground(colors.menuBackground),
                outline = colors.outline,
                shadowSpec = AppTheme.tokens.shadow.panel,
            )
        },
        content = content,
    )
}


/**
 * 菜单项：图标 + 文字，固定 46dp 行高（共享 `SimpleGrid.row`）。
 *
 * Liquid 下由外层 [AppMenu] 统一接管按压拖动选中，条目只画内容；不再给
 * 单行加液态玻璃或形变。脱离 AppMenu 单独使用时仍保留普通点击。
 */

@Composable
fun AppMenuItem(
    label: String,
    icon: ImageVector? = null,
    destructive: Boolean = false,
    /** 单选菜单里的选中态：右侧显示品牌色勾。 */
    selected: Boolean = false,
    enabled: Boolean = true,
    /**
     * 单选菜单组（外观下拉等）：每项都按 [Role.RadioButton] + `selected`
     * 暴露给 TalkBack，读出“已选中 / 未选中、单选按钮”。普通动作菜单保持
     * 默认 [Role.Button]，也不会被读成“未选中”。
     */
    singleChoice: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = LocalChatColors.current
    // 行高/图标/文字权重/选中勾、Liquid 拖拽选择与 Simple 水波纹/单选语义
    // 全部在共享 SimpleMenuItem；App 只注入图标、颜色、菜单圆角与 bodyMedium。
    SimpleMenuItem(
        label = label,
        onClick = onClick,
        colors = SimpleMenuItemColors(
            onSurface = MaterialTheme.colorScheme.onSurface,
            placeholder = colors.placeholder,
            danger = colors.danger,
            primary = MaterialTheme.colorScheme.primary,
        ),
        checkIcon = AppIcons.Check,
        icon = icon,
        destructive = destructive,
        selected = selected,
        enabled = enabled,
        singleChoice = singleChoice,
        menuCornerRadius = AppTheme.tokens.shapes.menu,
        labelStyle = MaterialTheme.typography.bodyMedium,
    )
}


/**
 * 菜单分组分隔线。
 *
 * 用法固定：**接在危险操作之前**。这样「有没有版本」「有几个版本」
 * 这类数据差异不会改变菜单的结构。
 */

@Composable
fun AppMenuDivider() {
    SimpleMenuDivider(color = LocalChatColors.current.divider)
}


/** 菜单里的选中勾（用于外观 / 模型等单选菜单）。 */
@Composable
fun AppMenuCheck(selected: Boolean, enabled: Boolean = true) {
    val colors = LocalChatColors.current
    SimpleMenuCheck(
        checkIcon = AppIcons.Check,
        selected = selected,
        enabled = enabled,
        activeColor = MaterialTheme.colorScheme.primary,
        disabledColor = colors.placeholder,
    )
}
