package com.simplechat.app.ui.common


import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.simplechat.app.R
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.data.NativeCore
import com.simplechat.app.ui.theme.GlassForeground
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.floatingPanelSurface
import com.simplechat.app.ui.theme.menuGlassBackground
import com.simplechat.app.ui.theme.tokens.AppTheme
import kotlinx.coroutines.delay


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
 *
 * 边框、图标与单行省略布局在本地 [SimpleCapsuleButton]（B1 回迁 Simple 路径）；
 * App 只提供调色板与字体。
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
 * 矩形与支点；返回 null 或 Rust 关闭时本地定位器使用 Compose 内建规则。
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
 * 单独使用的 [AppMenuItem] 保留原有 clickable。
 *
 * ### 为什么需要一个 `mounted`
 *
 * `Popup` 是**独立窗口**，原先的 `if (!expanded) return` 会让它在一帧内消失，
 * 根本没有做退出动画的余地。这里多留一拍：`expanded` 变 false 后先把退出动画
 * 播完，再把 Popup 摘掉。
 *
 * B1 回迁：定位/翻转/支点/进出场弹簧/阴影留白/裁切描边来自本地
 * [SimpleMenuPositionProvider] 与 [SimpleMenuMotion]（Simple 路径）；
 * App 注入 GlassForeground 对比度、玻璃/亚克力背景、描边色与面板投影 token。
 * Rust `NativeCore.popupLayout` 通过 [rustMenuLayoutResolver] 原样接线。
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
    val density = LocalDensity.current
    val gapPx = with(density) { SimpleGrid.menuAnchorGap.roundToPx() }
    val bleedPx = with(density) { MenuShadowBleed.roundToPx() }

    /*
     * 支点的 y 要跟着"菜单落在落点上方还是下方"走 —— 位置提供者才知道，
     * 所以用一个普通容器接它回报的值。
     *
     * 刻意**不用** Compose 状态：`graphicsLayer` 的 lambda 每帧都会重跑
     * （`progress.value` 在变），届时自然会读到最新值；而写成状态会在
     * layout 期间触发重组，得不偿失。
     */
    val aboveAnchor = remember { booleanArrayOf(false) }
    val nativePivot = remember { floatArrayOf(Float.NaN, Float.NaN) }

    val positionProvider = remember(gapPx, bleedPx, touchPoint, alignEnd) {
        SimpleMenuPositionProvider(
            gapPx = gapPx,
            bleedPx = bleedPx,
            touchPoint = touchPoint,
            alignEnd = alignEnd,
            cornerOrigin = false,
            onSide = { above -> aboveAnchor[0] = above },
            onPivot = { x, y ->
                nativePivot[0] = x ?: Float.NaN
                nativePivot[1] = y ?: Float.NaN
            },
            resolver = rustMenuLayoutResolver,
        )
    }

    var mounted by remember { mutableStateOf(expanded) }
    val progress = remember { Animatable(0f) }

    LaunchedEffect(expanded) {
        if (expanded) {
            val attaching = !mounted || progress.value == 0f
            mounted = true
            /*
             * ⚠️ 等两帧再起动画。`Popup` 是**新建一个窗口**，从 `mounted = true`
             * 到它真正上屏要一两帧；不等的话 140ms 的动画已经跑掉一截，
             * 看起来就"没有从手指处放大"这一步，只剩淡入。
             */
            if (attaching) {
                withFrameNanos { }
                withFrameNanos { }
            }
            progress.animateTo(1f, SimpleMenuMotion.transition)
        } else {
            progress.animateTo(0f, SimpleMenuMotion.transition)
            mounted = false
        }
    }

    if (!mounted) return

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        GlassForeground(InterfaceControl.MENU) {
            val colors = LocalChatColors.current
            val surface = floatingPanelSurface(InterfaceControl.MENU)
            // 所有弹出菜单共用一档，和输入栏同宽而柔的投影；面积差异交给面积系数。
            val shadow = AppTheme.tokens.shadow.panel
            Column(
                modifier = modifier
                    // 淡入时 graphicsLayer 会按自身尺寸合成，所以阴影留白也要包含在该图层内。
                    .graphicsLayer {
                        val phase = progress.value
                        scaleX = SimpleMenuMotion.scale(phase)
                        scaleY = scaleX
                        alpha = phase

                        // 图层包含两侧留白，缩放支点仍以菜单卡片的边缘和中心为准。
                        val insetX = bleedPx / size.width.coerceAtLeast(1f)
                        val insetY = bleedPx / size.height.coerceAtLeast(1f)
                        val pivotX = nativePivot[0].takeUnless { it.isNaN() }
                            ?: if (touchPoint != null) 0.5f else 1f - insetX
                        val pivotY = nativePivot[1].takeUnless { it.isNaN() }
                            ?: if (aboveAnchor[0]) 1f - insetY else insetY
                        transformOrigin = TransformOrigin(pivotX, pivotY)
                    }
                    .padding(MenuShadowBleed)
                    .width(width)
                    .surfaceShadow(
                        shape = MenuShape,
                        spec = shadow,
                        opacity = surface.alpha,
                    )
                    // Simple 路径：裁切 → 宿主背景（实色/亚克力/Haze）→ 1dp 描边。
                    .clip(MenuShape)
                    .menuGlassBackground(colors.menuBackground)
                    .border(1.dp, colors.outline, MenuShape),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        // Simple 路径上下总内边距 = menuInset - menuItemGap = 3dp。
                        .padding(vertical = SimpleGrid.menuInset - SimpleGrid.menuItemGap),
                    content = content,
                )
            }
        }
    }
}


/**
 * 菜单项：图标 + 文字，固定 46dp 行高（本地 [SimpleGrid]）。
 *
 * 行高/图标/文字权重/选中勾/波纹/单选语义来自 Simple_UI `SimpleMenuItem` 的
 * Simple 路径：仅当真实暴露单选状态（`selected = true` 或 `singleChoice`）时才设
 * `selected`，普通动作项不会被读成"未选中"；`singleChoice` 时角色为 RadioButton。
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
    val contentColor = when {
        !enabled -> colors.placeholder
        destructive -> colors.danger
        else -> MaterialTheme.colorScheme.onSurface
    }
    // Only announce `selected` for real single-choice items: `selected = true`,
    // or any item in a group that declared singleChoice. Ordinary action menus
    // must not start saying "not selected".
    val itemSelected: Boolean? = if (selected || singleChoice) selected else null
    val itemInset = SimpleGrid.menuInset
    val itemShape = RoundedCornerShape(
        CornerGeometry.insetRadius(AppTheme.tokens.shapes.menu, itemInset),
    )

    Box(modifier = Modifier.padding(horizontal = itemInset, vertical = SimpleGrid.menuItemGap)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(SimpleGrid.row)
                .clip(itemShape)
                .simpleRowClick(contentColor, onClick, enabled)
                .then(
                    if (itemSelected != null || singleChoice) {
                        Modifier.semantics {
                            if (itemSelected != null) this.selected = itemSelected
                            if (singleChoice) this.role = Role.RadioButton
                        }
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = SimpleGrid.menuItemInset),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SimpleGrid.iconGap),
        ) {
            if (icon != null) {
                Image(
                    painter = rememberVectorPainter(icon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(contentColor),
                    modifier = Modifier.size(18.dp),
                )
            }
            BasicText(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(color = contentColor),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // fill = true：文字吃掉剩余空间，勾才会被顶到最右边
                modifier = Modifier.weight(1f),
            )
            AppMenuCheck(selected = selected, enabled = enabled)
        }
    }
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
