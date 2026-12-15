package com.simplechat.app.ui.common

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.PopupPositionProvider
import kotlin.math.roundToInt

/**
 * 一个打开的菜单在窗口内浮层里的登记项。
 *
 * 菜单不再用独立窗口的 Popup：Popup 的模糊背景只能靠跨窗口引用主窗口的图层，
 * 那个引用既不是实时合成，也会在不同窗口之间出现残影。改成和页面同一个窗口、
 * 同一个渲染帧绘制之后，[com.simplechat.app.ui.theme.menuGlassBackground]
 * 直接从页面的背景源里采样，模糊逐帧跟着内容走。
 */
@Stable
internal class AppMenuEntry {
    /** 菜单关闭请求（由 AppMenu 的调用方提供）。 */
    internal var dismiss: () -> Unit = {}

    /** 当前菜单相对锚点的定位器（与 Popup 共用同一套规则）。 */
    internal var positionProvider: PopupPositionProvider? = null

    /** 锚点所在的父布局坐标，用来在键盘等改变窗口位置时逐帧校准。 */
    internal var parentCoordinates: LayoutCoordinates? = null

    /** 菜单内容的渲染器；由 AppMenu 在每次重组后更新。 */
    internal var renderer: (@Composable () -> Unit)? by mutableStateOf(null)

    /** 父布局（触发控件的整行/整个卡片）在窗口里的矩形。 */
    internal var anchor: IntRect? by mutableStateOf(null)
}

/** 一个 [MenuBackdropHost] 拥有的窗口内浮层宿主。 */
@Stable
internal class AppMenuOverlayHost {
    internal val entries = mutableStateListOf<AppMenuEntry>()

    internal fun add(entry: AppMenuEntry) {
        if (entries.none { it === entry }) entries.add(entry)
    }

    internal fun remove(entry: AppMenuEntry) {
        entries.removeAll { it === entry }
    }
}

/** 没有宿主时（预览等）AppMenu 会回退到原来的 Popup 实现。 */
internal val LocalAppMenuHost = staticCompositionLocalOf<AppMenuOverlayHost?> { null }

/**
 * 在 [com.simplechat.app.ui.theme.MenuBackdropHost] 的页面内容**之上**画菜单浮层。
 *
 * 它和页面内容在同一个窗口、同一个 Compose 树里，但在「被抓取成背景源」的那块
 * 内容之外 —— 所以菜单自己不会被录进背景里形成自采样/残影。
 */
@Composable
internal fun AppMenuOverlayHost.RenderOverlay() {
    if (entries.isEmpty()) return
    BackHandler(enabled = true) { entries.lastOrNull()?.dismiss?.invoke() }

    var hostOrigin by remember { mutableStateOf(Offset.Unspecified) }
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { hostOrigin = it.positionInWindow() },
    ) {
        // 透明点击遮罩：点菜单外的任何地方都关闭当前菜单（等价于原 Popup 的点击外部关闭）。
        val scrimInteraction = remember { MutableInteractionSource() }
        Box(
            Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = scrimInteraction,
                    indication = null,
                ) { entries.lastOrNull()?.dismiss?.invoke() },
        )
        if (hostOrigin.isSpecified) {
            entries.forEach { entry ->
                key(entry) {
                    val renderer = entry.renderer
                    if (renderer != null) {
                        AppMenuPortalEntry(entry, hostOrigin, renderer)
                    }
                }
            }
        }
    }
}

@Composable
private fun AppMenuPortalEntry(
    entry: AppMenuEntry,
    hostOrigin: Offset,
    content: @Composable () -> Unit,
) {
    val layoutDirection = LocalLayoutDirection.current
    Layout(
        content = content,
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val placeable = measurables.firstOrNull()?.measure(Constraints())
        if (placeable == null) {
            layout(constraints.maxWidth, constraints.maxHeight) {}
        } else {
            val anchor = entry.anchor
            val provider = entry.positionProvider
            val position = if (anchor == null || provider == null) {
                IntOffset.Zero
            } else {
                val originX = hostOrigin.x.roundToInt()
                val originY = hostOrigin.y.roundToInt()
                provider.calculatePosition(
                    anchorBounds = IntRect(
                        anchor.left - originX,
                        anchor.top - originY,
                        anchor.right - originX,
                        anchor.bottom - originY,
                    ),
                    windowSize = IntSize(constraints.maxWidth, constraints.maxHeight),
                    layoutDirection = layoutDirection,
                    popupContentSize = IntSize(placeable.width, placeable.height),
                )
            }
            layout(constraints.maxWidth, constraints.maxHeight) {
                placeable.place(position.x, position.y)
            }
        }
    }
}
