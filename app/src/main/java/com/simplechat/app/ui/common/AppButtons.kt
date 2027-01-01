package com.simplechat.app.ui.common

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * 本地按钮实现（B1 回迁 Simple_UI SimpleControls.kt 的 Simple 路径）。
 * 只保留实色/描边/长按/图标淡入与语义；Liquid 的 transient glass 不移植。
 */

/**
 * 圆形图标按钮（App 的 `IconCircleButton` 底层）：默认圆形；传入胶囊 [shape] 和更宽的
 * [width] 即为胶囊形。
 *
 * - 静止：非空 [background] 铺底色；[outlined] 画 1dp 描边；
 * - 点击：普通点击走 `simpleRowClick`（平台/Material 波纹，与 main 一致）；有
 *   [onLongClick] 时用 `combinedClickable` + 共享 `styledIndication`；
 * - [animateIcon]：图标切换 160ms 淡入，`contentDescription` 留在图标节点上；
 * - [tint] 默认 onSurface，禁用时 placeholder；[outlineColor] 默认 outline。
 */
@Composable
fun SimpleIconCircleButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    palette: SimpleControlPalette,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    iconSize: Dp = 18.dp,
    enabled: Boolean = true,
    /** 非空则铺一层静止底色。 */
    background: Color? = null,
    tint: Color? = null,
    /** 无底色时画 1dp 描边。 */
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
    val resolvedTint = tint ?: when {
        !enabled -> palette.placeholder
        else -> palette.onSurface
    }
    // null → platform ripple (main's build also falls back to the default clickable ripple).
    val ripple = LocalRippleSampler.current
    Box(
        modifier = modifier
            .size(width = width, height = size)
            .clip(shape)
            .then(if (background != null) Modifier.background(background) else Modifier)
            .then(
                if (outlined) {
                    Modifier.border(
                        width = 1.dp,
                        color = outlineColor ?: palette.outline,
                        shape = shape,
                    )
                } else {
                    Modifier
                },
            )
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(
                        interactionSource = null,
                        indication = styledIndication(resolvedTint, ripple),
                        enabled = enabled,
                        onClick = onClick,
                        onLongClick = onLongClick,
                        onLongClickLabel = onLongClickLabel,
                    )
                } else {
                    Modifier.simpleRowClick(resolvedTint, onClick, enabled)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (animateIcon) {
            Crossfade(
                targetState = icon,
                modifier = Modifier.size(iconSize).semantics {
                    if (contentDescription != null) this.contentDescription = contentDescription
                },
                animationSpec = tween(160),
                label = "icon",
            ) { current ->
                Image(
                    painter = rememberVectorPainter(current),
                    contentDescription = null,
                    modifier = Modifier.size(iconSize),
                    colorFilter = ColorFilter.tint(resolvedTint),
                )
            }
        } else {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = contentDescription,
                modifier = Modifier.size(iconSize),
                colorFilter = ColorFilter.tint(resolvedTint),
            )
        }
    }
}

/**
 * 胶囊文字按钮（App 的 `CapsuleButton` 底层）。
 *
 * 静止态就是普通实色/描边胶囊：选中铺 `selectedContainer`、描边用 primary，
 * 禁用用 placeholder/divider；文字单行省略，可选 leading（16dp）与 trailing（14dp）图标。
 * 点击走 `simpleRowClick`（平台/Material 波纹）。
 */
@Composable
fun SimpleCapsuleButton(
    text: String,
    onClick: () -> Unit,
    palette: SimpleControlPalette,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    /** true = 描边胶囊（默认）；false = 无边框裸胶囊。 */
    outlined: Boolean = true,
    textStyle: TextStyle = TextStyle.Default,
) {
    val contentColor = when {
        !enabled -> palette.placeholder
        selected -> palette.primary
        else -> palette.onSurface
    }
    val borderColor = if (selected) palette.primary else palette.outline
    val pill = PillShape

    Row(
        modifier = modifier
            .clip(pill)
            .background(if (selected) palette.selectedContainer else Color.Transparent)
            .then(
                if (outlined) {
                    Modifier.border(
                        width = 1.dp,
                        color = if (enabled) borderColor else palette.divider,
                        shape = pill,
                    )
                } else {
                    Modifier
                },
            )
            .simpleRowClick(contentColor, onClick, enabled)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (leadingIcon != null) {
            Image(
                painter = rememberVectorPainter(leadingIcon),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                colorFilter = ColorFilter.tint(contentColor),
            )
        }
        BasicText(
            text = text,
            style = textStyle.copy(color = contentColor),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (trailingIcon != null) Modifier.weight(1f, fill = false) else Modifier,
        )
        if (trailingIcon != null) {
            Image(
                painter = rememberVectorPainter(trailingIcon),
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                colorFilter = ColorFilter.tint(contentColor),
            )
        }
    }
}
