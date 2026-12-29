package com.simplechat.app.ui.common

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * 本地几何刻度（B1 回迁）。
 *
 * 与 Simple_UI 的 UiGeometry.kt 逐值一致：主题 token 的默认值、抽屉/设置/菜单的
 * 行高、圆角四档都以这里为准。B2–B4 只换 import 即可；B5 再让 ThemeTokens 的
 * 默认值指向这里。
 */

/** 通用节奏（间距 + 触控目标）。 */
object UiGrid {
    val spaceXs = 4.dp
    val spaceSm = 8.dp
    val spaceMd = 12.dp
    val spaceLg = 16.dp
    val spaceXl = 24.dp
    val touchTarget = 48.dp
}

/** Simple 风格的既有几何：抽屉、设置行、菜单共用同一套刻度。 */
object SimpleGrid {
    val screen = UiGrid.spaceLg
    val card = UiGrid.spaceLg
    val inline = UiGrid.spaceMd
    val gap = UiGrid.spaceSm
    val section = UiGrid.spaceXl
    val row = 46.dp
    val rowPadY = UiGrid.spaceMd
    val icon = 18.dp
    val iconGap = UiGrid.spaceMd
    val menuWidth = 208.dp
    val menuInset = UiGrid.spaceXs
    val menuItemGap = 1.dp
    val menuAnchorGap = UiGrid.spaceSm
    val menuItemInset = 10.dp
}

/** 圆角四档 + 气泡尾角（与 Simple_UI 的 SimpleShape 同值）。 */
object SimpleShape {
    val soft = 14.dp
    val menu = 18.dp
    val panel = 24.dp
    val bubble = 18.dp
    val bubbleTail = 6.dp
}

/** 嵌套卡片 / 菜单项的圆角：等量内缩保持每个圆角的圆心不变。 */
object CornerGeometry {
    /** Equal insets preserve the centre of each rounded corner. */
    fun insetRadius(outer: Dp, inset: Dp): Dp =
        (outer - inset.coerceAtLeast(0.dp)).coerceAtLeast(0.dp)

    /**
     * Build the clipped shape for a card inset inside a rounded parent.
     * A child tile belongs to its parent's corner system, not to a globally
     * reused radius; this is the shared form of that rule for prompt panels,
     * attachment grids and nested dialogs.
     */
    fun insetShape(outer: Dp, inset: Dp): Shape =
        RoundedCornerShape(insetRadius(outer, inset))
}
