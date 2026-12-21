package com.simplechat.app.ui.theme

import android.os.Build
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.unit.dp
import com.simplechat.app.data.NativeCore
import kotlin.math.min

@Immutable
internal data class LiquidGlassRecipe(
    val blur: Float, val opacity: Float, val sheen: Float, val rim: Float,
    val displacement: Float, val responseMs: Int,
)

@Composable
internal fun liquidRecipe(): LiquidGlassRecipe {
    val dark = LocalIsDarkTheme.current
    val strength = if (LocalAcrylicEnabled.current) LocalFloatingGlass.current else .68f
    return remember(dark, strength) {
        val v = if (NativeCore.enabled) NativeCore.liquidGlassRecipe(dark, strength) else null
        if (v != null && v.size == 6) LiquidGlassRecipe(v[0], v[1], v[2], v[3], v[4], v[5].toInt())
        else LiquidGlassRecipe(9f, if (dark) .55f else .45f, if (dark) .1f else .22f, .64f, 10f, 230)
    }
}

/** Only the scene is recorded. The lens never sees its own contents or siblings above it. */
internal class LensScene(val layer: GraphicsLayer) {
    var origin by mutableStateOf(Offset.Zero)
}

internal fun Modifier.recordScene(scene: LensScene): Modifier = onGloballyPositioned {
    scene.origin = it.positionOnScreen()
}.drawWithContent {
    scene.layer.record { this@drawWithContent.drawContent() }
    drawLayer(scene.layer)
}

// Rounded-rectangle distance and its outward normal. Pull samples inward near
// the bevel; the untouched centre keeps text behind the panel spatially stable.
private const val LensShader = """
uniform shader scene;
uniform float2 extent;
uniform float radius;
uniform float depth;
uniform float dark;
half4 main(float2 p) {
    float2 v = p - extent * 0.5;
    float2 q = abs(v) - extent * 0.5 + radius;
    float2 corner = max(q, float2(0.0));
    float d = radius - length(corner) - min(max(q.x, q.y), 0.0);
    float2 n = length(corner) > 0.001 ? corner / max(length(corner),0.001) :
        (q.x > q.y ? float2(1.0,0.0) : float2(0.0,1.0));
    n *= sign(v);
    float edge = 1.0 - smoothstep(0.0, depth * 1.65, d);
    float2 uv = p - n * depth * edge * edge;
    half4 c = scene.eval(clamp(uv, float2(0.5), extent - 0.5));
    float lum = dot(c.rgb, float3(0.2126,0.7152,0.0722));
    float lift = mix(0.32 * (1.0 - lum), 0.48 * lum, dark);
    float3 color = mix(float3(lum), float3(c.rgb), 1.28);
    color = mix(color, float3(1.0 - dark) * c.a, lift);
    float shine = pow(abs(dot(n, float2(0.60,0.80))), 6.0);
    color += (shine * 0.25 - 0.08) * edge * c.a;
    return half4(clamp(color, float3(0.0), float3(c.a)), c.a);
}
"""

@androidx.annotation.RequiresApi(33)
private fun lensEffect(size: Size, radius: Float, depth: Float, blur: Float, dark: Boolean): RenderEffect {
    val shader = android.graphics.RuntimeShader(LensShader).apply {
        setFloatUniform("extent", size.width, size.height)
        setFloatUniform("radius", radius)
        setFloatUniform("depth", depth)
        setFloatUniform("dark", if (dark) 1f else 0f)
    }
    return android.graphics.RenderEffect.createChainEffect(
        android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "scene"),
        android.graphics.RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.CLAMP),
    ).asComposeRenderEffect()
}

/** Passive pointer observation: leave text selection, scrolling and click ownership to the control. */
@Composable
internal fun Modifier.liquidSurface(surface: Color, cornerDp: Float, scene: LensScene? = null,
    interactive: Boolean = true): Modifier {
    val recipe = liquidRecipe()
    val dark = LocalIsDarkTheme.current
    val sample = if (scene != null && Build.VERSION.SDK_INT >= 31) rememberGraphicsLayer() else null
    var origin by remember { mutableStateOf(Offset.Zero) }
    var down by remember { mutableStateOf(false) }
    var point by remember { mutableStateOf(Offset.Zero) }
    val pressure = animateFloatAsState(if (down) 1f else 0f,
        if (down) tween(100) else spring(dampingRatio = .52f, stiffness = 320f), label = "liquidTouch")
    val touch = if (!interactive) Modifier else Modifier.pointerInput(Unit) {
        awaitEachGesture {
            val start = awaitFirstDown(false, PointerEventPass.Initial)
            point = start.position
            down = true
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == start.id } ?: break
                    if (!change.pressed || change.isOutOfBounds(size, extendedTouchPadding)) break
                    point = change.position
                }
            } finally { down = false }
        }
    }
    return this.then(touch).then(if (sample == null) Modifier else Modifier.onGloballyPositioned {
        origin = it.positionOnScreen()
    }).drawWithCache {
        val radius = min(cornerDp.dp.toPx(), size.minDimension / 2f)
        val blur = recipe.blur.dp.toPx()
        val depth = min(recipe.displacement.dp.toPx(), size.minDimension * .21f)
        val cr = CornerRadius(radius)
        val hi = Color.White.copy(alpha = recipe.sheen)
        val bright = Color.White.copy(alpha = recipe.rim)
        val shade = Color(0xFF223452).copy(alpha = if (dark) .4f else .14f)
        val edge = Brush.linearGradient(listOf(bright, Color.White.copy(.24f), shade, bright), Offset.Zero, Offset(size.width * .67f, size.height))
        val wash = Brush.verticalGradient(listOf(hi, Color.Transparent, shade.copy(.035f), hi.copy(recipe.sheen * .47f)))
        val stroke = Stroke(1.65.dp.toPx())
        if (sample != null && !size.isEmpty()) {
            sample.renderEffect = if (Build.VERSION.SDK_INT >= 33) lensEffect(size, radius, depth, blur, dark)
                else BlurEffect(blur, blur, TileMode.Clamp)
        }
        val alpha = if (sample != null) surface.alpha else maxOf(surface.alpha, if (dark) .96f else .95f)
        onDrawBehind {
            if (size.isEmpty()) return@onDrawBehind
            if (sample != null && scene != null) {
                val shift = scene.origin - origin
                sample.record { translate(shift.x, shift.y) { drawLayer(scene.layer) } }
                drawLayer(sample)
            }
            drawRect(surface.copy(alpha = alpha))
            drawRect(wash)
            val t = pressure.value.coerceIn(0f, 1f)
            if (t > 0f) {
                val highlight = Brush.radialGradient(listOf(Color.White.copy(.34f * t), Color.Transparent), point, 85.dp.toPx())
                drawRect(highlight)
            }
            drawRoundRect(edge, cornerRadius = cr, style = stroke)
        }
    }
}

/** A quiet centre for reading, colour near the controls where the lens can pick it up. */
internal fun DrawScope.liquidSky(dark: Boolean) {
    val w = size.width
    val h = size.height
    if (w <= 0 || h <= 0) return
    fun color(light: Long, night: Long) = Color(if (dark) night else light)
    drawRect(Brush.verticalGradient(listOf(color(0xFFDAE9FF,0xFF182747), color(0xFFF8F9FF,0xFF101421), color(0xFFEAE7FE,0xFF241E46))))
    fun glow(x: Float, y: Float, r: Float, c: Color) {
        drawRect(Brush.radialGradient(listOf(c, c.copy(alpha = 0f)), Offset(x*w,y*h),r*w))
    }
    glow(.98f,.01f,.65f,color(0xFFCBBFFF,0xFF493D83))
    glow(.07f,.98f,.63f,color(0xFF78DAEA,0xFF0C6178))
    glow(.86f,.99f,.64f,color(0xFFA49BFA,0xFF51309A))
    val wave = Path().apply {
        moveTo(0f,h*.91f)
        cubicTo(.4f*w,h*.80f,.59f*w,h*1.04f,w,h*.83f)
        lineTo(w,h); lineTo(0f,h); close()
    }
    drawPath(wave, Brush.horizontalGradient(listOf(Color(0x557FCBFF),Color(0x88778BF0),Color(0x55FFB6CE))))
}
