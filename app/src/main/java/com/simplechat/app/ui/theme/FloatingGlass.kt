package com.simplechat.app.ui.theme

import androidx.compose.foundation.background
import com.simplechat.app.data.ControlEffects
import com.simplechat.app.data.DefaultPanelOpacity
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import dev.simpleui.android.LensScene
import dev.simpleui.android.SurfaceRole
import dev.simpleui.android.styledSurface
import dev.simpleui.android.liveWindowBackdrop
import dev.simpleui.android.recordScene
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.data.NativeCore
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
    val effects = LocalControlEffects.current
    val opacity = control.surfaceRole.bodyOpacity(LocalFloatingBaseOpacity.current, effects.usesOpacity(control))
    val plain = base.copy(alpha = opacity)
    return if (effects.usesAccent(control)) panelTint(plain) else plain
}

private val InterfaceControl.surfaceRole: SurfaceRole
    get() = when (this) {
        InterfaceControl.INPUT -> SurfaceRole.COMPOSER
        InterfaceControl.INPUT_PANEL -> SurfaceRole.COMPOSER_PANEL
        InterfaceControl.USER_BUBBLE -> SurfaceRole.MESSAGE
        InterfaceControl.SIDEBAR -> SurfaceRole.SIDEBAR
        InterfaceControl.MESSAGE_INDEX -> SurfaceRole.INDEX
        InterfaceControl.SCROLL_BUTTON -> SurfaceRole.SCROLL_ACTION
        InterfaceControl.MENU -> SurfaceRole.MENU
        else -> SurfaceRole.PANEL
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
    val style = LocalUiStyle.current
    val acrylic = LocalAcrylicEnabled.current
    if (style == UiStylePreset.LIQUID) return controls.any { effects.usesOpacity(it) && effects.usesAcrylic(it) }
    return acrylic && controls.any { effects.usesOpacity(it) && effects.usesAcrylic(it) }
}

/** 可以实时模糊时返回一个内容源，否则返回 null（不创建任何离屏图层）。 */
@Composable
fun rememberBackdropSource(enabled: Boolean): BackdropSource? {
    if (!enabled) return null
    val haze = rememberHazeState()
    val layer = if (LocalUiStyle.current == UiStylePreset.LIQUID) rememberGraphicsLayer() else null
    val scene = layer?.let { dev.simpleui.android.rememberLensScene(it) }
    return remember(haze, scene) { BackdropSource(haze, scene) }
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
internal class BubbleBackdrop internal constructor(internal val haze: HazeState, internal val scene: LensScene? = null)

internal val LocalBubbleBackdrop = compositionLocalOf<BubbleBackdrop?> { null }

@Composable
internal fun rememberBubbleBackdrop(enabled: Boolean): BubbleBackdrop? {
    if (!enabled || !rememberLiveBlurAvailable() || !needsLiveSurface(InterfaceControl.USER_BUBBLE)) return null
    val source = rememberBackdropSource(true) ?: return null
    return remember(source) { BubbleBackdrop(source.haze, source.scene) }
}

internal fun Modifier.recordBubbleBackdrop(source: BubbleBackdrop?): Modifier = when {
    source == null -> this
    source.scene != null -> recordScene(source.scene)
    else -> hazeSource(source.haze)
}

@Composable
internal fun Modifier.userBubbleBackground(shape: Shape, surface: Color): Modifier {
    if (LocalUiStyle.current == UiStylePreset.LIQUID) {
        if (surface.alpha >= 1f) return background(surface, shape)
        return styledSurface(surface, SurfaceRole.MESSAGE, LocalBubbleBackdrop.current?.scene)
    }
    val acrylic = LocalAcrylicEnabled.current
    if (!acrylic || !LocalControlEffects.current.usesAcrylic(InterfaceControl.USER_BUBBLE) || surface.alpha >= 1f) {
        return background(surface, shape)
    }
    val strength = LocalFloatingGlass.current
    val mix = acrylicMixColor(LocalChatColors.current.card, strength)
    val recipe = fluentAcrylicRecipe(strength)
    val backdrop = LocalBubbleBackdrop.current
    val base = this.clip(shape).then(
        if (backdrop == null) Modifier
        else Modifier.hazeBlur(
            input = HazeInput.Sources(state = backdrop.haze),
            style = rememberGlassBlurStyle(recipe.blur, recipe.noise),
        ),
    )
    return base.acrylicFallback(mix, surface, recipe.noise)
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

/**
 * Dialog 的实时取样源：优先用调用处页面自己提供的 backdrop scene；没有时沿用
 * [MenuBackdropHost] 记录的真实下层窗口场景。两者都只包含 Dialog 之外的内容，
 * Dialog 不会录进自己的源，因此取样链保持无环。
 */
@Composable
internal fun dialogBackdropScene(): LensScene? =
    LocalBackdropSource.current?.scene ?: LocalMenuLensScene.current

/** 菜单在独立窗口；Haze 的 Sources 支持跨窗口取源（快照变化后重采）。 */
@Composable
internal fun Modifier.menuGlassBackground(base: Color): Modifier {
    val strength = LocalFloatingGlass.current
    val surface = floatingPanelSurface(InterfaceControl.MENU)
    if (LocalUiStyle.current == UiStylePreset.LIQUID && surface.alpha < 1f) {
        return liveWindowBackdrop(LocalMenuLensScene.current)
            .styledSurface(surface, SurfaceRole.MENU, LocalMenuLensScene.current)
    }
    val acrylic = LocalAcrylicEnabled.current
    if (!acrylic || !LocalControlEffects.current.usesAcrylic(InterfaceControl.MENU) || surface.alpha == 1f) return background(surface)
    val mix = acrylicMixColor(base, strength)
    val recipe = fluentAcrylicRecipe(strength)
    val state = LocalMenuBackdrop.current ?: return acrylicFallback(mix, surface, recipe.noise)
    return this
        .hazeBlur(input = HazeInput.Sources(state = state), style = rememberGlassBlurStyle(recipe.blur, recipe.noise))
        .acrylicFallback(mix, surface, recipe.noise)
}

private fun Modifier.acrylicFallback(mix: Color, surface: Color, noise: Float): Modifier = drawBehind {
    drawRect(mix)
    drawRect(surface)
    // Deterministic low-alpha grain for devices without a live blur source.
    // The live Haze path uses the same noise amount in its blur recipe.
    val cell = 4f
    var y = 0f
    var row = 0
    while (y < size.height) {
        var x = 0f
        var column = 0
        while (x < size.width) {
            val hash = (column * 1103515245 + row * 12345) xor (row * 265443576)
            if ((hash and 7) == 0) {
                drawRect(
                    Color.White.copy(alpha = noise * if ((hash and 16) == 0) .028f else .018f),
                    topLeft = Offset(x, y),
                    size = androidx.compose.ui.geometry.Size(cell, cell),
                )
            }
            x += cell
            column++
        }
        y += cell
        row++
    }
}

/** Material-only source, never a capture of the composable subtree. */
@Composable
internal fun rememberGlassPlate(translucent: Boolean = true): BackdropSource? =
    rememberBackdropSource(translucent && LocalUiStyle.current == UiStylePreset.LIQUID && rememberLiveBlurAvailable())

/** 底色绘制在亚克力层之上；调底色 alpha 不会降低模糊图层的 alpha。 */
@Composable
internal fun Modifier.floatingGlassBackground(
    base: Color,
    control: InterfaceControl,
    surface: Color = floatingPanelSurface(control),
    source: BackdropSource? = LocalBackdropSource.current,
    extendIntoBottomInset: Int = 0,
    plate: BackdropSource? = null,
    /** Optional corner override for full-bleed underlays. */
    corner: Dp = Dp.Unspecified,
): Modifier {
    if (LocalUiStyle.current == UiStylePreset.LIQUID && surface.alpha < 1f) {
        return styledSurface(
            surface, control.surfaceRole,
            source?.scene?.takeIf { LocalControlEffects.current.usesAcrylic(control) },
            plate = plate?.scene,
            corner = corner,
        )
    }
    val acrylic = LocalAcrylicEnabled.current
    if (!acrylic || !LocalControlEffects.current.usesAcrylic(control) || surface.alpha == 1f) return background(surface)
    val strength = LocalFloatingGlass.current
    val mix = acrylicMixColor(base, strength)
    val recipe = fluentAcrylicRecipe(strength)
    val state = source?.haze ?: return acrylicFallback(mix, surface, recipe.noise)
    return this
        .hazeBlur(input = HazeInput.Sources(state = state), style = rememberGlassBlurStyle(recipe.blur, recipe.noise))
        .acrylicFallback(mix, surface, recipe.noise)
}

private data class FluentAcrylicRecipe(val blur: Dp, val opacity: Float, val noise: Float, val saturation: Float)

@Composable
private fun fluentAcrylicRecipe(strength: Float): FluentAcrylicRecipe {
    val dark = LocalIsDarkTheme.current
    val values = remember(dark, strength) {
        if (NativeCore.enabled) NativeCore.fluentAcrylicRecipe(dark, strength) else null
    }
    return if (values != null && values.size >= 4) {
        FluentAcrylicRecipe(values[0].coerceIn(0f, 24f).dp, values[1], values[2], values[3])
    } else {
        FluentAcrylicRecipe(18.dp, if (dark) .72f else .78f, .04f, 1.08f)
    }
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
