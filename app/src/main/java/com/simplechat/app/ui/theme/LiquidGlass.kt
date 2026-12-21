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
import com.simplechat.app.ui.theme.tokens.AppTheme
import kotlin.math.min

@Immutable
internal data class LiquidGlassRecipe(
    val frost: Float,
    val clarity: Float,
    val opacity: Float,
    val refraction: Float,
    val rim: Float,
    val bevel: Float,
    val power: Float,
    val dispersion: Float,
    val saturation: Float,
    val responseMs: Int,
)

@Composable
internal fun liquidRecipe(
    clarityOverride: Float? = null,
    frostOverride: Float? = null,
): LiquidGlassRecipe {
    val dark = LocalIsDarkTheme.current
    val strength = if (LocalAcrylicEnabled.current) LocalFloatingGlass.current else .68f
    val base = remember(dark, strength) {
        val v = if (NativeCore.enabled) NativeCore.liquidGlassOptics(dark, strength) else null
        if (v != null && v.size >= 10) LiquidGlassRecipe(
            frost = v[0], clarity = v[1], opacity = v[2], refraction = v[3], rim = v[4],
            bevel = v[5], power = v[6], dispersion = v[7], saturation = v[8], responseMs = v[9].toInt(),
        ) else LiquidGlassRecipe(.15f, .68f, if (dark) .30f else .24f, 1.0f, .75f, 18f, 2.6f, .15f, 1.2f, 230)
    }
    return base.copy(
        clarity = clarityOverride?.coerceIn(0f, 1f) ?: base.clarity,
        frost = frostOverride?.coerceIn(0f, 1f) ?: base.frost,
    )
}

/** Shared pointer light so adjacent glass surfaces reflect the same press. */
internal class LiquidLighting {
    var position by mutableStateOf(Offset.Unspecified)
    var energy by mutableFloatStateOf(0f)
    fun update(position: Offset, energy: Float) { this.position = position; this.energy = energy.coerceIn(0f, 1f) }
    fun clear() { energy = 0f; position = Offset.Unspecified }
}
internal val LocalLiquidLighting = staticCompositionLocalOf { LiquidLighting() }

internal class LensScene(val layer: GraphicsLayer) {
    var origin by mutableStateOf(Offset.Zero)
}

internal fun Modifier.recordScene(scene: LensScene): Modifier = onGloballyPositioned {
    scene.origin = it.positionOnScreen()
}.drawWithContent {
    scene.layer.record { this@drawWithContent.drawContent() }
    drawLayer(scene.layer)
}

private const val LensShader = """
uniform shader scene;
uniform float2 extent;
uniform float radius;
uniform float rim;
uniform float refraction;
uniform float power;
uniform float dispersion;
uniform float saturation;
uniform float frost;
uniform float clarity;
uniform float press;
uniform float2 pointer;
uniform float2 light;
uniform float lightEnergy;
uniform float dark;
float sdfRound(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - halfSize + r;
    return min(max(q.x,q.y),0.0) + length(max(q,float2(0.0))) - r;
}
float2 normalAt(float2 p, float2 halfSize, float r) {
    float e = 0.5;
    float dx = sdfRound(p + float2(e,0.0), halfSize, r) - sdfRound(p - float2(e,0.0), halfSize, r);
    float dy = sdfRound(p + float2(0.0,e), halfSize, r) - sdfRound(p - float2(0.0,e), halfSize, r);
    return normalize(float2(dx,dy) + float2(0.00001));
}
half3 saturated(half3 c, float amount) {
    half l = dot(c, half3(0.213,0.715,0.072));
    return mix(half3(l), c, amount);
}
half3 sampleScene(float2 uv) {
    return scene.eval(clamp(uv, float2(0.5), extent - 0.5)).rgb;
}
half4 main(float2 p) {
    float2 halfSize = extent * 0.5;
    float2 local = p - halfSize;
    float radius = min(radius, min(halfSize.x, halfSize.y));
    float d = sdfRound(local, halfSize, radius);
    float inside = clamp(-d / max(rim,1.0), 0.0, 1.0);
    // Bezel distortion falls toward the middle; clarity and frost independently
    // decide how much of the untouched middle remains sharp.
    float edge = pow(clamp(1.0 - inside, 0.0, 1.0), max(power, 0.5));
    float2 n = normalAt(local, halfSize, radius);
    float bend = refraction * rim * edge * (1.0 + press * 0.72);
    float2 pressWarp = (p - pointer) * press * 0.018 * edge;
    float2 uv = p - n * bend - pressWarp;
    float split = dispersion * bend * 0.30;
    half3 c;
    c.r = sampleScene(uv - n * split).r;
    c.g = sampleScene(uv).g;
    c.b = sampleScene(uv + n * split).b;
    float blurMix = clamp(frost * (1.0 - clarity) + frost * 0.12, 0.0, 0.45);
    float2 blurStep = n * (0.7 + blurMix * 2.5);
    half3 soft = (sampleScene(uv + blurStep) + sampleScene(uv - blurStep) +
        sampleScene(uv + float2(-blurStep.y, blurStep.x)) + sampleScene(uv + float2(blurStep.y, -blurStep.x))) * 0.25;
    c = mix(c, soft, blurMix);
    c = saturated(c, saturation);
    float2 lightVector = light - p;
    float lightDistance = length(lightVector);
    float2 lightDir = lightDistance > 0.1 ? lightVector / lightDistance : float2(0.0,-1.0);
    float spec = pow(max(dot(n, lightDir), 0.0), 2.0) * lightEnergy;
    float rimLight = pow(max(dot(n, float2(0.35,-0.94)), 0.0), 2.0) * edge;
    c += half3(1.0,0.98,0.94) * half((spec * 0.32 + rimLight * 0.12) * (0.5 + 0.5 * rim));
    return half4(clamp(c, 0.0, 1.0), 1.0);
}
"""

@androidx.annotation.RequiresApi(33)
private fun lensEffect(
    size: Size,
    recipe: LiquidGlassRecipe,
    radiusPx: Float,
    bevelPx: Float,
    press: Float,
    pointer: Offset,
    light: Offset,
    lightEnergy: Float,
    dark: Boolean,
): RenderEffect {
    val shader = android.graphics.RuntimeShader(LensShader).apply {
        setFloatUniform("extent", size.width, size.height)
        setFloatUniform("radius", radiusPx)
        setFloatUniform("rim", bevelPx)
        setFloatUniform("refraction", recipe.refraction)
        setFloatUniform("power", recipe.power)
        setFloatUniform("dispersion", recipe.dispersion)
        setFloatUniform("saturation", recipe.saturation)
        setFloatUniform("frost", recipe.frost)
        setFloatUniform("clarity", recipe.clarity)
        setFloatUniform("press", press)
        setFloatUniform("pointer", pointer.x, pointer.y)
        setFloatUniform("light", light.x, light.y)
        setFloatUniform("lightEnergy", lightEnergy)
        setFloatUniform("dark", if (dark) 1f else 0f)
    }
    return android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "scene").asComposeRenderEffect()
}

@Composable
internal fun Modifier.liquidSurface(
    surface: Color,
    cornerDp: Float,
    scene: LensScene? = null,
    clarityOverride: Float? = null,
    frostOverride: Float? = null,
    interactive: Boolean = true,
): Modifier {
    val recipe = liquidRecipe(clarityOverride, frostOverride)
    val material = AppTheme.tokens.surface.material
    val dark = LocalIsDarkTheme.current
    val lighting = LocalLiquidLighting.current
    val sample = if (scene != null && Build.VERSION.SDK_INT >= 31) rememberGraphicsLayer() else null
    var origin by remember { mutableStateOf(Offset.Zero) }
    var down by remember { mutableStateOf(false) }
    var point by remember { mutableStateOf(Offset.Zero) }
    val pressure by animateFloatAsState(if (down) 1f else 0f,
        if (down) tween(90) else spring(dampingRatio = .62f, stiffness = 360f), label = "liquidPress")
    val touch = if (!interactive) Modifier else Modifier.pointerInput(Unit) {
        awaitEachGesture {
            val start = awaitFirstDown(false, PointerEventPass.Initial)
            point = start.position
            down = true
            lighting.update(origin + point, 1f)
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == start.id } ?: break
                    if (!change.pressed || change.isOutOfBounds(size, extendedTouchPadding)) break
                    point = change.position
                    lighting.update(origin + point, 1f)
                }
            } finally {
                down = false
                lighting.clear()
            }
        }
    }
    return this.then(touch).onGloballyPositioned { origin = it.positionOnScreen() }.drawWithCache {
        val radius = min(cornerDp.dp.toPx(), size.minDimension / 2f)
        val edge = Brush.linearGradient(
            listOf(Color.White.copy(alpha = recipe.rim * .55f * material.opticalEdge), Color.White.copy(alpha = .08f * material.opticalEdge), Color.Transparent),
            Offset.Zero, Offset(size.width * .8f, size.height),
        )
        onDrawBehind {
            if (size.isEmpty()) return@onDrawBehind
            val localLight = lighting.position - origin
            if (sample != null && scene != null) {
                if (Build.VERSION.SDK_INT >= 33) {
                    sample.renderEffect = lensEffect(
                        size, recipe, radius, recipe.bevel.dp.toPx(), pressure, point,
                        localLight, lighting.energy * material.interaction, dark,
                    )
                } else {
                    sample.renderEffect = BlurEffect((recipe.frost * (1f - recipe.clarity) * 2f).dp.toPx(),
                        (recipe.frost * (1f - recipe.clarity) * 2f).dp.toPx(), TileMode.Clamp)
                }
                val shift = scene.origin - origin
                sample.record { translate(shift.x, shift.y) { drawLayer(scene.layer) } }
                drawLayer(sample)
            }
            drawRect(surface.copy(alpha = surface.alpha * material.body))
            drawRect(edge)
            if (lighting.energy > 0f && localLight.isSpecified) {
                drawRect(Brush.radialGradient(listOf(Color.White.copy(alpha = .22f * lighting.energy * material.interaction), Color.Transparent), localLight, 160.dp.toPx()))
            }
            drawRoundRect(color = Color.White.copy(alpha = recipe.rim * .35f * material.opticalEdge),
                cornerRadius = CornerRadius(radius, radius), style = Stroke(1.dp.toPx()))
        }
    }
}

internal fun DrawScope.liquidSky(dark: Boolean) {
    val w = size.width
    val h = size.height
    if (w <= 0 || h <= 0) return
    val base = if (dark) Color(0xFF151A2B) else Color(0xFFE7F0FF)
    drawRect(base)
    drawRect(Brush.radialGradient(listOf(if (dark) Color(0xFF334788) else Color(0xFFB9D8FF), Color.Transparent), Offset(w * .85f, h * .08f), w * .8f))
    drawRect(Brush.radialGradient(listOf(if (dark) Color(0xFF254E62) else Color(0xFFBCEFF2), Color.Transparent), Offset(w * .08f, h * .88f), w * .75f))
}
