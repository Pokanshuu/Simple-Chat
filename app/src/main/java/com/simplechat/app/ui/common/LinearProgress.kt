package com.simplechat.app.ui.common

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 线性进度条（B1 回迁 Simple_UI `SimpleLinearProgress` 的 Simple 路径）。
 *
 * 保持 Material `LinearProgressIndicator` 的两种模式与可访问性语义：
 * - `progress != null`：确定进度，按值画圆角段；
 * - `progress == null`：不确定进度，圆角段在轨道内循环滑动（无 Material 停止点）。
 * [drawStopIndicator] 仅为调用方源码兼容保留（原 Simple 实现也没有停止点）。
 */
@Composable
fun LinearProgressIndicator(
    modifier: Modifier = Modifier,
    progress: (() -> Float)? = null,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.primary.copy(alpha = .24f),
    @Suppress("UNUSED_PARAMETER") drawStopIndicator: DrawScope.() -> Unit = {},
) {
    LinearProgressBar(
        color = color,
        trackColor = trackColor,
        modifier = modifier,
        progress = progress,
    )
}

/** 本地通用实现：4dp 高、圆角、确定/不确定两态，暴露 progressBarRangeInfo。 */
@Composable
private fun LinearProgressBar(
    color: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
    progress: (() -> Float)? = null,
    height: Dp = 4.dp,
) {
    val value = progress?.invoke()?.coerceIn(0f, 1f)
    val phase = if (value == null) {
        val transition = rememberInfiniteTransition(label = "simpleLinearProgress")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing)),
            label = "simpleLinearProgressPhase",
        ).value
    } else 0f
    Canvas(
        modifier
            .height(height)
            .semantics {
                progressBarRangeInfo = if (value != null) {
                    ProgressBarRangeInfo(value, 0f..1f)
                } else {
                    ProgressBarRangeInfo.Indeterminate
                }
            },
    ) {
        val h = size.height
        if (h <= 0f || size.width <= 0f) return@Canvas
        val radius = CornerRadius(h / 2f)
        drawRoundRect(color = trackColor, cornerRadius = radius)
        if (value != null) {
            if (value > 0f) {
                drawRoundRect(color = color, size = Size(size.width * value, h), cornerRadius = radius)
            }
        } else {
            val segment = size.width * .35f
            val left = -segment + (size.width + segment) * phase
            val clip = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, h, radius)) }
            clipPath(clip) {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(left, 0f),
                    size = Size(segment, h),
                    cornerRadius = radius,
                )
            }
        }
    }
}
