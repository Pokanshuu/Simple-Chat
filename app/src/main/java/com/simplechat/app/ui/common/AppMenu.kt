package com.simplechat.app.ui.common

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import kotlin.math.roundToInt

/*
 * 本地菜单底座（B1 回迁 Simple_UI SimpleMenuParts.kt / SimpleMenuMotion.kt 的 Simple 路径）。
 *
 * - MenuLayoutResolver / SimpleMenuPositionProvider：保留本地 popupLayout（[ControlPhysics.kt]）的
 *   resolver 接口与 Compose 内建定位/翻转/支点规则（anchor gap 8dp、shadow bleed 36dp、
 *   长按居中跟手、点击右对齐、越界钳回、下方放不下翻到上方）；
 * - SimpleMenuMotion：140ms FastOutSlowIn 弹簧、scale = .6 + .4 * phase；
 * - SimpleMenuCheck：19dp 盒子里的 17dp 勾。
 * MenuHost 的 Simple 路径在 ControlsParts1.kt 的 AppMenu 中（保留 GlassForeground /
 * floatingPanelSurface / menuGlassBackground 的亚克力接线）；Liquid 分支不移植。
 */

/** Simple 原始菜单响应（140ms，FastOutSlowIn）。 */
object SimpleMenuMotion {
    val transition = tween<Float>(durationMillis = 140, easing = FastOutSlowInEasing)
    fun scale(phase: Float): Float = .6f + .4f * phase
}

/**
 * Optional host resolver for menu placement (for example a Rust layout
 * engine). Receives the anchor rect (for a long-press: the touch point with
 * zero width/height), window size, card size (without shadow bleed), the
 * alignment code (0 = start/below, 1 = centered at touch, 2 = end/above-origin),
 * gap and bleed. Returns the card rect in window coordinates as
 * `[x, y, pivotX, pivotY, aboveFlag, ...]` (at least 6 entries), or null to
 * fall back to the shared Compose placement rules.
 */
fun interface MenuLayoutResolver {
    fun resolve(
        anchorX: Float,
        anchorY: Float,
        anchorWidth: Float,
        anchorHeight: Float,
        windowWidth: Float,
        windowHeight: Float,
        cardWidth: Float,
        cardHeight: Float,
        alignment: Int,
        gapPx: Float,
        bleedPx: Float,
    ): FloatArray?
}

/**
 * 菜单定位（原 Simple_UI SimpleMenuPositionProvider 的逐行回迁）：
 *
 * - 点击触发的菜单贴在锚点下方；[alignEnd] 为 true 时对齐锚点右边缘；
 * - 长按菜单从手指落点弹出（[touchPoint] 相对锚点）：Simple 以落点为水平中心；
 * - 横向越界钳回窗口；下方放不下则翻到上方；
 * - 可选 [resolver]（Rust/物理宿主）给出最终卡片矩形与支点；返回 null 或缺席时
 *   使用下面的 Compose 规则；
 * - [onSide] 回报菜单是否被翻到上方（决定缩放支点）；[onPivot] 回报弹窗内容内
 *   （已含 [bleedPx] 阴影留白）的归一化缩放支点，null 表示回落到默认。
 */
class SimpleMenuPositionProvider(
    private val gapPx: Int,
    /** Shadow padding inside the popup (one per side, px). */
    private val bleedPx: Int,
    /** Long-press position relative to the anchor (px); non-null = follow-finger mode. */
    private val touchPoint: IntOffset?,
    /** Align to the anchor's end edge instead of its start edge. */
    private val alignEnd: Boolean,
    /** 保留给 Liquid 的落点角原点行为；Simple 恒为 false。 */
    private val cornerOrigin: Boolean = false,
    /** Reports whether the final card sits above the anchor. */
    private val onSide: (above: Boolean) -> Unit = {},
    /** Reports the normalized scale pivot relative to the popup content (bleed included). */
    private val onPivot: (x: Float?, y: Float?) -> Unit = { _, _ -> },
    /** Optional host layout resolver (Rust); null = Compose placement only. */
    private val resolver: MenuLayoutResolver? = null,
) : PopupPositionProvider {

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        // popupContentSize includes bleed; restore the card's own size first.
        val cardWidth = popupContentSize.width - bleedPx * 2
        val cardHeight = popupContentSize.height - bleedPx * 2
        onPivot(null, null)
        val pointX = anchorBounds.left + (touchPoint?.x ?: 0)
        val pointOpensLeft = cornerOrigin && touchPoint != null &&
            pointX + cardWidth * 1.08f + bleedPx > windowSize.width && pointX > windowSize.width / 2
        val alignment = when {
            cornerOrigin && touchPoint != null -> if (pointOpensLeft) 2 else 0
            touchPoint != null -> 1
            alignEnd -> 2
            else -> 0
        }

        if (resolver != null) {
            val anchorX = if (touchPoint != null) anchorBounds.left + touchPoint.x else anchorBounds.left
            val anchorY = if (touchPoint != null) anchorBounds.top + touchPoint.y else anchorBounds.top
            val anchorWidth = if (touchPoint != null) 0 else anchorBounds.width
            val anchorHeight = if (touchPoint != null) 0 else anchorBounds.height
            val layout = resolver.resolve(
                anchorX.toFloat(), anchorY.toFloat(), anchorWidth.toFloat(), anchorHeight.toFloat(),
                windowSize.width.toFloat(), windowSize.height.toFloat(),
                cardWidth.toFloat(), cardHeight.toFloat(), alignment,
                gapPx.toFloat(), bleedPx.toFloat(),
            )
            if (layout != null && layout.size >= 6) {
                val above = layout[4] > 0f
                onSide(above)
                // Rust returns the card rect in window coordinates. Compose positions
                // the whole Popup, which also contains the shadow bleed around the card.
                val popupWidth = popupContentSize.width.toFloat().coerceAtLeast(1f)
                val popupHeight = popupContentSize.height.toFloat().coerceAtLeast(1f)
                val pivot = if (cornerOrigin && touchPoint != null) {
                    if (pointOpensLeft) 1f else 0f
                } else {
                    layout[2]
                }
                val pivotX = (bleedPx + pivot * cardWidth) / popupWidth
                val pivotY = (bleedPx + layout[3] * cardHeight) / popupHeight
                onPivot(pivotX.coerceIn(0f, 1f), pivotY.coerceIn(0f, 1f))
                return IntOffset(
                    (layout[0] - bleedPx).roundToInt(),
                    (layout[1] - bleedPx).roundToInt(),
                )
            }
        }

        // Keep the card together with its shadow inside the window.
        val minX = bleedPx
        val maxX = (windowSize.width - cardWidth - bleedPx).coerceAtLeast(minX)
        val minY = bleedPx
        val maxY = (windowSize.height - cardHeight - bleedPx).coerceAtLeast(minY)

        // A Liquid context menu keeps its opening corner at the press point.
        val desiredX = when {
            touchPoint != null && cornerOrigin -> pointX - (if (pointOpensLeft) cardWidth else 0)
            touchPoint != null -> pointX - cardWidth / 2
            alignEnd -> anchorBounds.right - cardWidth
            else -> anchorBounds.left
        }
        val cardX = desiredX.coerceIn(minX, maxX)

        // Vertical: prefer below; flip above when it does not fit.
        val belowY = when {
            touchPoint != null -> anchorBounds.top + touchPoint.y + gapPx
            else -> anchorBounds.bottom + gapPx
        }
        val cardY = if (belowY <= maxY) {
            belowY
        } else {
            val aboveY = when {
                touchPoint != null -> anchorBounds.top + touchPoint.y - cardHeight - gapPx
                else -> anchorBounds.top - cardHeight - gapPx
            }
            aboveY
        }
        // Choose the scale pivot from whether the menu ended up above or below the anchor.
        onSide(cardY != belowY)
        val clampedY = cardY.coerceIn(minY, maxY)
        if (cornerOrigin && touchPoint != null) {
            onPivot(
                (bleedPx + if (pointOpensLeft) cardWidth.toFloat() else 0f) / popupContentSize.width,
                (bleedPx + if (cardY != belowY) cardHeight.toFloat() else 0f) / popupContentSize.height,
            )
        }

        return IntOffset(cardX - bleedPx, clampedY - bleedPx)
    }
}

/**
 * 菜单分组分隔线：整宽 1dp 线，左右 12dp、上下 4dp。固定接在危险操作之前，
 * 这样「有没有版本」「有几个版本」这类数据差异不会改变菜单结构。
 */
@Composable
fun SimpleMenuDivider(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .height(1.dp)
            .background(color),
    )
}

/**
 * 菜单选中勾（单选菜单用）：19dp 盒子内 17dp 勾；选中用主题色、禁用用
 * placeholder、未选中透明。
 */
@Composable
fun SimpleMenuCheck(
    checkIcon: ImageVector,
    selected: Boolean,
    enabled: Boolean,
    activeColor: Color,
    disabledColor: Color,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.size(19.dp), contentAlignment = Alignment.Center) {
        Image(
            painter = rememberVectorPainter(checkIcon),
            contentDescription = null,
            modifier = Modifier.size(17.dp),
            colorFilter = ColorFilter.tint(
                when {
                    !enabled -> disabledColor
                    selected -> activeColor
                    else -> Color.Transparent
                },
            ),
        )
    }
}
