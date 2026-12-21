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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import kotlin.math.ceil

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

@Composable
internal fun floatingPanelSurface(control: InterfaceControl): Color {
    val colors = LocalChatColors.current
    // Menus sit one surface level above cards in the dark palette.
    val base = when (control) {
        InterfaceControl.MENU -> colors.menuBackground
        InterfaceControl.USER_BUBBLE -> colors.userBubble
        else -> colors.card
    }
    val effects = LocalControlEffects.current
    val liquid = LocalUiStyle.current == UiStylePreset.LIQUID
    val opacity = when {
        !effects.usesOpacity(control) -> 1f
        !liquid -> LocalFloatingBaseOpacity.current
        else -> {
            val floor = when (control) {
                InterfaceControl.SIDEBAR -> .72f
                InterfaceControl.MESSAGE_INDEX, InterfaceControl.MENU -> .64f
                InterfaceControl.USER_BUBBLE -> .78f
                else -> .34f
            }
            val requested = LocalFloatingBaseOpacity.current
            (if (requested < 1f) requested else liquidRecipe().opacity).coerceAtLeast(floor)
        }
    }
    val plain = base.copy(alpha = opacity)
    return if (effects.usesAccent(control)) panelTint(plain) else plain
}

@Composable
private fun floatingBlurRadius(strength: Float): Dp {
    val max = com.simplechat.app.ui.theme.tokens.AppTheme.tokens.surface.floatingMaxBlur.value.coerceAtLeast(4f)
    return lerp(4f, max, strength.coerceIn(0f, 1f)).dp
}

/** Live blur is supported from Android 12, including in Battery Saver. */
fun rememberLiveBlurAvailable(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/**
 * 实时玻璃的内容源。底层是一个 Haze [HazeState]：
 * 页面把要参与玻璃的内容用 [hazeSource] 标记，玻璃面用 `hazeBlur` 消费同一个 state。
 */
@Stable
class BackdropSource internal constructor(internal val haze: HazeState, internal val scene: LensScene?)

@Composable
internal fun needsLiveSurface(vararg controls: InterfaceControl): Boolean {
    val effects = LocalControlEffects.current
    if (LocalUiStyle.current == UiStylePreset.LIQUID) return controls.any { effects.usesOpacity(it) && effects.usesAcrylic(it) }
    return LocalAcrylicEnabled.current && LocalFloatingBaseOpacity.current < 1f && controls.any { effects.usesOpacity(it) && effects.usesAcrylic(it) }
}

/** 可以实时模糊时返回一个内容源，否则返回 null（不创建任何离屏图层）。 */
@Composable
fun rememberBackdropSource(enabled: Boolean): BackdropSource? {
    if (!enabled) return null
    val haze = rememberHazeState()
    val layer = if (LocalUiStyle.current == UiStylePreset.LIQUID) rememberGraphicsLayer() else null
    return remember(haze, layer) { BackdropSource(haze, layer?.let(::LensScene)) }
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
    val haze = rememberHazeState()
    return remember(haze) { BubbleBackdrop(haze) }
}

@Composable
internal fun Modifier.userBubbleBackground(shape: Shape, surface: Color): Modifier {
    if (LocalUiStyle.current == UiStylePreset.LIQUID) {
        // Avoid an off-screen layer for arbitrarily tall message bodies.
        val rim = if (LocalIsDarkTheme.current) .15f else .65f
        return background(surface, shape).drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            onDrawBehind { drawOutline(outline, Color.White.copy(alpha = rim), style = androidx.compose.ui.graphics.drawscope.Stroke(.85.dp.toPx())) }
        }
    }
    if (!LocalAcrylicEnabled.current || !LocalControlEffects.current.usesAcrylic(InterfaceControl.USER_BUBBLE) || surface.alpha >= 1f) {
        return background(surface, shape)
    }
    val strength = LocalFloatingGlass.current
    val mix = acrylicMixColor(LocalChatColors.current.card, strength)
    val backdrop = LocalBubbleBackdrop.current
    val base = this.clip(shape).then(
        if (backdrop == null) Modifier
        else Modifier.hazeBlur(
            input = HazeInput.Sources(state = backdrop.haze),
            style = rememberGlassBlurStyle(floatingBlurRadius(strength)),
        ),
    )
    return base.drawBehind {
        drawRect(mix)
        drawRect(surface)
    }
}

/** 只把抽屉/侧栏背后的页面内容登记为 Haze 源。 */
internal fun Modifier.recordBackdrop(source: BackdropSource?): Modifier {
    if (source == null) return this
    return source.scene?.let { recordScene(it) } ?: this.hazeSource(source.haze)
}

/** 菜单 Popup 的 Haze 源（同一 HazeState 可跨窗口使用，Haze 会自动对齐坐标并重采）。 */
private val LocalMenuBackdrop = compositionLocalOf<HazeState?> { null }
private val LocalMenuLensScene = compositionLocalOf<LensScene?> { null }

@Composable
internal fun MenuBackdropHost(content: @Composable () -> Unit) {
    val liquid = LocalUiStyle.current == UiStylePreset.LIQUID
    val state = if (rememberLiveBlurAvailable() && !liquid && needsLiveSurface(InterfaceControl.MENU)) rememberHazeState() else null
    val lens = if (liquid && rememberLiveBlurAvailable() && needsLiveSurface(InterfaceControl.MENU)) rememberGraphicsLayer() else null
    val scene = remember(lens) { lens?.let(::LensScene) }
    val source = when {
        scene != null -> Modifier.recordScene(scene)
        state != null -> Modifier.hazeSource(state)
        else -> Modifier
    }
    CompositionLocalProvider(LocalMenuBackdrop provides state, LocalMenuLensScene provides scene) {
        Box(Modifier.fillMaxSize().then(source)) { content() }
    }
}

/** 菜单在独立窗口；Haze 的 Sources 支持跨窗口取源（快照变化后重采）。 */
@Composable
internal fun Modifier.menuGlassBackground(base: Color): Modifier {
    val strength = LocalFloatingGlass.current
    val surface = floatingPanelSurface(InterfaceControl.MENU)
    if (LocalUiStyle.current == UiStylePreset.LIQUID && surface.alpha < 1f) {
        return liquidSurface(surface, 22f, scene = LocalMenuLensScene.current)
    }
    if (!LocalAcrylicEnabled.current || !LocalControlEffects.current.usesAcrylic(InterfaceControl.MENU) || surface.alpha == 1f) return background(surface)
    val mix = acrylicMixColor(base, strength)
    val state = LocalMenuBackdrop.current ?: return acrylicFallback(mix, surface)
    return this
        .hazeBlur(input = HazeInput.Sources(state = state), style = rememberGlassBlurStyle(floatingBlurRadius(strength)))
        .acrylicFallback(mix, surface)
}

private fun Modifier.acrylicFallback(mix: Color, surface: Color): Modifier = drawBehind {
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
    if (LocalUiStyle.current == UiStylePreset.LIQUID && surface.alpha < 1f) {
        val radius = when (control) {
            InterfaceControl.SCROLL_BUTTON, InterfaceControl.MESSAGE_INDEX -> 16f
            InterfaceControl.SIDEBAR -> 0f
            else -> 28f
        }
        return liquidSurface(surface, radius, source?.scene?.takeIf { LocalControlEffects.current.usesAcrylic(control) },
            interactive = control != InterfaceControl.SIDEBAR && control != InterfaceControl.MESSAGE_INDEX)
    }
    if (!LocalAcrylicEnabled.current || !LocalControlEffects.current.usesAcrylic(control) || surface.alpha == 1f) return background(surface)
    val strength = LocalFloatingGlass.current
    val mix = acrylicMixColor(base, strength)
    val state = source?.haze ?: return acrylicFallback(mix, surface)
    return this
        .hazeBlur(input = HazeInput.Sources(state = state), style = rememberGlassBlurStyle(floatingBlurRadius(strength)))
        .acrylicFallback(mix, surface)
}

/** 玻璃的模糊风格：半径来自主题的亚克力强度；底色/表面色仍由调用方叠（与旧实现一致）。 */
@Composable
private fun rememberGlassBlurStyle(radius: Dp): HazeBlurStyle = remember(radius) {
    HazeBlurStyle {
        blurEnabled(true)
        blurRadius(radius)
        noiseFactor(0f)
        backgroundColor(Color.Transparent)
        colorEffects(emptyList<HazeColorEffect>())
    }
}
