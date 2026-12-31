package com.simplechat.app.ui.theme

import androidx.compose.foundation.background
import com.simplechat.app.data.ControlEffects
import com.simplechat.app.data.DefaultPanelOpacity
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import com.simplechat.app.data.InterfaceControl
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur

/** 亚克力强度 0..1；最小值仍有一层柔化及混色。 */
val LocalFloatingGlass = staticCompositionLocalOf { 0f }

/**
 * 悬浮控件的底色不透明度，不参与亚克力采样或混色。
 *
 * 静态默认值必须是实色：设置加载完成前、以及没有提供该 CompositionLocal 的
 * 预览里都不应该先闪一层半透明；透明只在用户主动调低后生效。
 */
val LocalFloatingBaseOpacity = staticCompositionLocalOf { DefaultPanelOpacity }

internal val LocalAcrylicEnabled = staticCompositionLocalOf { false }
internal val LocalControlEffects = staticCompositionLocalOf { ControlEffects() }

/** 当前页面提供的实时背景源。 */
val LocalBackdropSource = compositionLocalOf<BackdropSource?> { null }

internal fun acrylicMixColor(color: Color, strength: Float): Color =
    color.copy(alpha = lerp(0.08f, 0.24f, strength.coerceIn(0f, 1f)))

/**
 * 把「可调不透明度 + 主题色」这套悬浮控件表面规则应用到自定义底色上。
 * 历史抽屉底栏按钮需要保留自己提亮过的卡片底色，因此单独走这里。
 */
@Composable
internal fun floatingSurface(base: Color, control: InterfaceControl): Color {
    val effects = LocalControlEffects.current
    // B5：Simple 路径下角色只决定“是否应用用户设定的面板不透明度”
    // （旧 SurfaceRole.bodyOpacity 的 SIMPLE 分支：enabled ? requested : 1f）。
    val opacity = if (effects.usesOpacity(control)) LocalFloatingBaseOpacity.current else 1f
    val plain = base.copy(alpha = opacity)
    return if (effects.usesAccent(control)) panelTint(plain) else plain
}

@Composable
internal fun floatingPanelSurface(control: InterfaceControl): Color {
    val colors = LocalChatColors.current
    // Menus sit one surface level above cards in the dark palette. Sidebars
    // (history drawer / message index) use the subtle secondary surface so
    // they differ from the chat page without a hard edge; this contrast is also
    // what keeps the chat page's rounded corners visible when a reveal is
    // fully expanded.
    val base = when (control) {
        InterfaceControl.MENU -> colors.menuBackground
        InterfaceControl.USER_BUBBLE -> colors.userBubble
        InterfaceControl.SIDEBAR, InterfaceControl.MESSAGE_INDEX -> colors.sidebarBackground
        else -> colors.card
    }
    return floatingSurface(base, control)
}

/** Live blur is supported from Android 12, including in Battery Saver. */
fun rememberLiveBlurAvailable(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/**
 * 实时玻璃的内容源。底层是一个 Haze [HazeState]：
 * 页面把要参与玻璃的内容用 [hazeSource] 标记，玻璃面用 `hazeBlur` 消费同一个 state。
 */
@Stable
class BackdropSource internal constructor(internal val haze: HazeState)

@Composable
internal fun needsLiveSurface(vararg controls: InterfaceControl): Boolean {
    val effects = LocalControlEffects.current
    val acrylic = LocalAcrylicEnabled.current
    return acrylic && controls.any { effects.usesOpacity(it) && effects.usesAcrylic(it) }
}

/** 可以实时模糊时返回一个内容源，否则返回 null（不创建任何离屏图层）。 */
@Composable
fun rememberBackdropSource(enabled: Boolean): BackdropSource? {
    if (!enabled) return null
    val haze = rememberHazeState()
    return remember(haze) { BackdropSource(haze) }
}

/**
 * 挂在消息区根节点上：把内容录进图层，并准备好供悬浮控件引用的源。
 *
 * @param background 源图层里垫在内容下面的东西（页面底色 + 壁纸）。
 *   屏幕上这两样由外层画，这里只画进**源**，不会重复画到屏幕上。
 */
fun Modifier.backdropSource(
    source: BackdropSource?,
    background: DrawScope.() -> Unit,
): Modifier {
    if (source == null) return this
    // hazeSource 在外层：它内部的 drawBehind（底色/壁纸）也一起进入源，屏幕上照常绘制。
    return recordBackdrop(source).drawBehind(background)
}

/** Retain the wallpaper drawing commands until its size or visual parameters change. */
internal fun Modifier.sharedSceneBackground(
    layer: GraphicsLayer?,
    alpha: () -> Float = { 1f },
    draw: DrawScope.() -> Unit,
): Modifier {
    if (layer == null) return drawBehind(draw)
    return drawWithCache {
        layer.record { draw() }
        onDrawBehind {
            layer.alpha = alpha()
            drawLayer(layer)
        }
    }
}

/** 用户气泡的玻璃源：只包含壁纸那一层，由聊天页/预览的独立壁纸 Box 用 hazeSource 登记。 */
internal class BubbleBackdrop internal constructor(internal val haze: HazeState)

internal val LocalBubbleBackdrop = compositionLocalOf<BubbleBackdrop?> { null }

@Composable
internal fun rememberBubbleBackdrop(enabled: Boolean): BubbleBackdrop? {
    if (!enabled || !rememberLiveBlurAvailable() || !needsLiveSurface(InterfaceControl.USER_BUBBLE)) return null
    val source = rememberBackdropSource(true) ?: return null
    return remember(source) { BubbleBackdrop(source.haze) }
}

internal fun Modifier.recordBubbleBackdrop(source: BubbleBackdrop?): Modifier =
    if (source == null) this else hazeSource(source.haze)

@Composable
internal fun Modifier.userBubbleBackground(shape: Shape, surface: Color): Modifier {
    val acrylic = LocalAcrylicEnabled.current
    if (!acrylic || !LocalControlEffects.current.usesAcrylic(InterfaceControl.USER_BUBBLE) || surface.alpha >= 1f) {
        return background(surface, shape)
    }
    val strength = LocalFloatingGlass.current
    val mix = acrylicMixColor(LocalChatColors.current.card, strength)
    val recipe = rememberFluentAcrylicRecipe(strength)
    val backdrop = LocalBubbleBackdrop.current
    val clipped = this.clip(shape)
    if (backdrop == null) return clipped.acrylicTint(mix, surface)
    return clipped
        .hazeBlur(
            input = HazeInput.Sources(state = backdrop.haze),
            style = rememberGlassBlurStyle(recipe.blur, recipe.noise),
            performanceMode = HazePerformanceMode.Performance,
        )
        .acrylicTint(mix, surface)
}

/** 只把抽屉/侧栏背后的页面内容登记为 Haze 源。 */
internal fun Modifier.recordBackdrop(source: BackdropSource?): Modifier {
    if (source == null) return this
    return this.hazeSource(source.haze)
}

/**
 * 菜单以前把整个 `RootScreen` 当成 Haze 源（跨窗口 Popup 再模糊一次整屏）：每次
 * 长按打开都要重建全屏源层，源画面（气泡、滚动、按压波纹）一刷新就整屏重采、弹窗
 * 重模糊，长按菜单因此明显卡顿。现在菜单使用不带实时模糊的静态亚克力（混色 + 底色
 * + 边框/投影不变），这里只保留外壳以兼容调用点，不再创建 HazeState / source。
 */
@Composable
internal fun MenuBackdropHost(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) { content() }
}

/**
 * 弹出菜单的静态亚克力表面：沿用面板不透明度 / 主题色 / 混色，不再跨窗口做实时
 * 模糊（见 [MenuBackdropHost]）。边框、圆角、投影与 GlassForeground 对比不变。
 */
@Composable
internal fun Modifier.menuGlassBackground(base: Color): Modifier {
    val strength = LocalFloatingGlass.current
    val surface = floatingPanelSurface(InterfaceControl.MENU)
    val acrylic = LocalAcrylicEnabled.current
    if (!acrylic || !LocalControlEffects.current.usesAcrylic(InterfaceControl.MENU) || surface.alpha == 1f) return background(surface)
    val mix = acrylicMixColor(base, strength)
    // Without a live blur the page text behind stays sharp; keep the menu readable
    // even if the user lowered the global panel opacity for glass surfaces.
    return acrylicTint(mix, surface.copy(alpha = maxOf(surface.alpha, MenuStaticMinAlpha)))
}

private const val MenuStaticMinAlpha = .97f

/**
 * Tint over a live Haze blur: mix + base surface only.
 *
 * Both the live-Haze and the no-blur fallback path use only these two full-surface
 * rectangles. The old deterministic 4px noise loop drew tens of thousands of
 * `drawRect`s for the full-screen drawer backdrop / message index and thousands
 * for every input, bubble and menu glass node, every time the layer re-recorded.
 * Its actual alpha was `noise * 0.028` (≈0.1% white), visually negligible; Haze's
 * own `noiseFactor` supplies the grain on live surfaces. Removing the loop is a
 * large per-frame CPU/GPU win with no meaningful visual change.
 */
private fun Modifier.acrylicTint(mix: Color, surface: Color): Modifier = drawBehind {
    drawRect(mix)
    drawRect(surface)
}

/** 底色绘制在亚克力层之上；调底色 alpha 不会降低模糊图层的 alpha。 */
@Composable
internal fun Modifier.floatingGlassBackground(
    base: Color,
    control: InterfaceControl,
    surface: Color = floatingPanelSurface(control),
    source: BackdropSource? = LocalBackdropSource.current,
    extendIntoBottomInset: Int = 0,
): Modifier {
    val acrylic = LocalAcrylicEnabled.current
    if (!acrylic || !LocalControlEffects.current.usesAcrylic(control) || surface.alpha == 1f) return background(surface)
    val strength = LocalFloatingGlass.current
    val mix = acrylicMixColor(base, strength)
    val recipe = rememberFluentAcrylicRecipe(strength)
    val state = source?.haze ?: return acrylicTint(mix, surface)
    return this
        .hazeBlur(
            input = HazeInput.Sources(state = state),
            style = rememberGlassBlurStyle(recipe.blur, recipe.noise),
            performanceMode = HazePerformanceMode.Performance,
        )
        .acrylicTint(mix, surface)
}

/**
 * 侧边栏底部三个按钮是否处于「透出底下已模糊底板」的模式：全局亚克力开、
 * 该控件勾了亚克力与不透明度、且面板不透明度 < 100%。RootScreen 的底幕渐变
 * 和 HistoryDrawer 的内容蒙版都按这个状态同步切换。
 */
@Composable
internal fun sidebarFooterAcrylicActive(): Boolean {
    val effects = LocalControlEffects.current
    return LocalAcrylicEnabled.current &&
        effects.usesAcrylic(InterfaceControl.SIDEBAR_FOOTER) &&
        effects.usesOpacity(InterfaceControl.SIDEBAR_FOOTER) &&
        LocalFloatingBaseOpacity.current < 1f
}

/**
 * 给「已经由底下的静态底板模糊好」的表面叠一层很薄的抬升填充（不给移动层再加
 * Haze 消费节点）。用于侧边栏底部三个按钮：底下的抽屉玻璃板已经完成模糊/混色/
 * 噪点，这里只按 40% 的底色比例压一层透明卡片色，让底板的模糊与壁纸颜色真正透出来。
 *
 * 条件不满足（全部不透明度 / 未勾亚克力 / 全局亚克力关闭 / 不透明度 100%）时，
 * 退回原来的实色或普通半透明底色，与高级选项里三个勾选的语义一致。
 */
@Composable
internal fun Modifier.floatingGlassOverBlur(
    base: Color,
    control: InterfaceControl,
    surface: Color,
): Modifier {
    val effects = LocalControlEffects.current
    if (!LocalAcrylicEnabled.current || !effects.usesAcrylic(control) ||
        !effects.usesOpacity(control) || LocalFloatingBaseOpacity.current >= 1f
    ) {
        return background(surface)
    }
    val fillBase = base.copy(alpha = (surface.alpha * FooterGlassFillFraction).coerceIn(.10f, .40f))
    val fill = if (effects.usesAccent(control)) panelTint(fillBase) else fillBase
    return drawBehind { drawRect(fill) }
}

private const val FooterGlassFillFraction = .40f

private data class FluentAcrylicRecipe(val blur: Dp, val opacity: Float, val noise: Float, val saturation: Float)

/**
 * Fluent Acrylic 4 元组配方（chat-ui::liquid 的 `fluent_acrylic` 回迁）：
 * `[blurDp, opacity, noise, saturation]`。`intensity` 夹到 0..1，非有限值按 0.6 处理；
 * 深色 0.72 / 浅色 0.78 不透明度，噪点 0.035 + s * 0.015，饱和度 1.08。
 */
internal fun fluentAcrylicRecipe(dark: Boolean, intensity: Float): FloatArray {
    val s = if (intensity.isFinite()) intensity.coerceIn(0f, 1f) else 0.6f
    return floatArrayOf(
        18f,
        if (dark) 0.72f else 0.78f,
        0.035f + s * 0.015f,
        1.08f,
    )
}

@Composable
private fun rememberFluentAcrylicRecipe(strength: Float): FluentAcrylicRecipe {
    val dark = LocalIsDarkTheme.current
    val values = remember(dark, strength) { fluentAcrylicRecipe(dark, strength) }
    return FluentAcrylicRecipe(values[0].coerceIn(0f, 24f).dp, values[1], values[2], values[3])
}

/** 玻璃的模糊风格：模糊、混色与噪点属于 Fluent Acrylic 配方。 */
@Composable
private fun rememberGlassBlurStyle(radius: Dp, noise: Float): HazeBlurStyle = remember(radius, noise) {
    HazeBlurStyle {
        blurEnabled(true)
        blurRadius(radius)
        noiseFactor(noise.coerceIn(0f, 1f))
        backgroundColor(Color.Transparent)
        colorEffects(emptyList<HazeColorEffect>())
    }
}
