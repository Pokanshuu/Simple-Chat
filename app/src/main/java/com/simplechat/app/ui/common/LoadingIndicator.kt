package com.simplechat.app.ui.common

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * App-side loading policy wrapper: when the Simple Cat feature flag is on
 * (App 的主题/开关), draw the local [SimpleCatLoadingIndicator]; otherwise draw
 * the local foundation indeterminate ring (no Material3 CircularProgressIndicator).
 *
 * B1 回迁：两个轮子的绘制代码与 Simple_UI `SimpleLoadingIndicator.kt` /
 * `SimpleProgress.kt` 的 Simple 路径逐行一致（3s 猫路径循环、1.1s/0.9s 环），
 * 不再依赖 Simple_UI。B4 的 `ThinkingHeader` 可直接把 import 换成
 * `com.simplechat.app.ui.common.SimpleCatLoadingIndicator`（同名同参）。
 */
@Composable
internal fun LoadingIndicator(
    modifier: Modifier,
    strokeWidth: Dp,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    if (LocalUseSimpleCatIcon.current) {
        SimpleCatLoadingIndicator(modifier, color)
    } else {
        SimpleIndeterminateRing(color = color, modifier = modifier, strokeWidth = strokeWidth)
    }
}

/**
 * Cat outline loading indicator: a 24-unit vector cat outline drawn by an
 * animated path segment, blinking eyes/lids and a squash-and-lift cycle over
 * a 3s loop. Keeps an indeterminate progress-bar accessibility semantic.
 */
@Composable
fun SimpleCatLoadingIndicator(modifier: Modifier, color: Color) {
    val progress = rememberInfiniteTransition(label = "simpleCatLoading").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(3000, easing = LinearEasing)),
        label = "simpleCatPhase",
    )
    val outline = remember {
        PathMeasure().apply {
            setPath(PathParser().parsePathString(SimpleCatLoaderOutlinePath).toPath(), forceClosed = false)
        }
    }
    val segment = remember { Path() }
    val openEyes = remember { PathParser().parsePathString(SimpleCatLoaderOpenEyesPath).toPath() }
    val lids = remember {
        PathParser().parsePathString("M7.15 12.3q1.15 1 2.3 0m5.1 0q1.15 1 2.3 0").toPath()
    }

    Canvas(modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }) {
        // The infinite transition snaps to the target when system animations are disabled.
        val phase = if (progress.value == 1f) .74f else progress.value
        val end = simpleCatInterval(phase, 0f, .48f, SimpleCatDrawEasing)
        val start = .88f * simpleCatInterval(phase, .78f, .93f, SimpleCatRetractEasing) +
            .13f * simpleCatInterval(phase, .93f, .98f, SimpleCatEaseOut)
        val outlineAlpha = simpleCatInterval(phase, 0f, .03f, SimpleCatDrawEasing) -
            simpleCatInterval(phase, .93f, .98f, SimpleCatEaseOut)
        val lidAlpha = simpleCatInterval(phase, .50f, .54f, SimpleCatEaseInOut) -
            simpleCatInterval(phase, .57f, .62f, SimpleCatEaseInOut)
        val eyeAlpha = simpleCatInterval(phase, .56f, .61f, SimpleCatEaseOut) -
            simpleCatInterval(phase, .76f, .83f, SimpleCatEaseOut)
        val eyeScale = .08f + .92f * (simpleCatInterval(phase, .56f, .66f, SimpleCatEaseOut) -
            simpleCatInterval(phase, .76f, .83f, SimpleCatEaseOut))
        val squash = simpleCatInterval(phase, .54f, .58f, SimpleCatEaseInOut) -
            simpleCatInterval(phase, .58f, .63f, SimpleCatEaseInOut)
        val lift = simpleCatInterval(phase, .58f, .63f, SimpleCatEaseInOut) -
            simpleCatInterval(phase, .63f, .72f, SimpleCatEaseInOut)
        val viewportScale = size.minDimension / 24f

        withTransform({
            translate((size.width - size.minDimension) / 2f, (size.height - size.minDimension) / 2f)
            scale(viewportScale, viewportScale, Offset.Zero)
            translate(0f, .12f * squash - .65f * lift)
            scale(1f + .025f * squash - .01f * lift, 1f - .03f * squash + .02f * lift, Offset(12f, 19f))
        }) {
            segment.rewind()
            if (outlineAlpha > 0f && start < end &&
                outline.getSegment(start * outline.length, end * outline.length, segment)
            ) {
                drawPath(segment, color, alpha = outlineAlpha, style = SimpleCatBodyStroke)
            }
            if (lidAlpha > 0f) drawPath(lids, color, alpha = lidAlpha, style = SimpleCatLidStroke)
            if (eyeAlpha > 0f) {
                scale(1f, eyeScale, Offset(12f, 12.4f)) {
                    drawPath(openEyes, color, alpha = eyeAlpha, style = SimpleCatBodyStroke)
                }
            }
        }
    }
}

/**
 * Foundation indeterminate circular ring (Material-free), used when the cat
 * icon is disabled. A rotating rounded arc whose sweep breathes while the ring
 * spins; exposes indeterminate progress-bar accessibility semantics.
 */
@Composable
fun SimpleIndeterminateRing(
    color: Color,
    modifier: Modifier = Modifier,
    strokeWidth: Dp = 2.dp,
) {
    val transition = rememberInfiniteTransition(label = "simpleIndeterminateRing")
    val rotation = transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
        label = "simpleIndeterminateRingRotation",
    ).value
    val sweep = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
        label = "simpleIndeterminateRingSweep",
    ).value
    Canvas(modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }) {
        val stroke = strokeWidth.toPx().coerceAtMost(size.minDimension / 2f)
        if (stroke <= 0f) return@Canvas
        val inset = stroke / 2f
        drawArc(
            color = color,
            startAngle = rotation - 90f,
            sweepAngle = 30f + 250f * sweep,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = Size(size.width - stroke, size.height - stroke),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

private const val SimpleCatLoaderOutlinePath =
    "M5.9,19.2l-2.8,2.3c-.3.3-.6.3-1,0,0,0-.2-.3-.2-.4V3.1" +
        "c0-.2,0-.4.3-.6.4-.3,1-.3,1.4,0l2.7,2.2.5.3" +
        "c.5.4,1.1.7,1.8.7h6.6c.6,0,1.3-.3,1.8-.7l.5-.3,2.7-2.2" +
        "c.4-.3,1-.3,1.4,0,.2.2.3.3.3.6v14.6c0,.9-.9,1.7-1.9,1.7h-4.6"
private const val SimpleCatLoaderOpenEyesPath = "M8.3,11.1V13.7M15.7,11.1V13.7"

private val SimpleCatDrawEasing = CubicBezierEasing(.35f, 0f, .28f, 1f)
private val SimpleCatRetractEasing = CubicBezierEasing(.42f, 0f, .6f, 1f)
private val SimpleCatEaseOut = CubicBezierEasing(0f, 0f, .58f, 1f)
private val SimpleCatEaseInOut = CubicBezierEasing(.42f, 0f, .58f, 1f)
private val SimpleCatBodyStroke = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val SimpleCatLidStroke = Stroke(width = 1.3f, cap = StrokeCap.Round)

private fun simpleCatInterval(phase: Float, start: Float, end: Float, easing: Easing): Float =
    easing.transform(((phase - start) / (end - start)).coerceIn(0f, 1f))
