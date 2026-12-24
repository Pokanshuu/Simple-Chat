package com.simplechat.app.ui.common

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import dev.simpleui.android.SimpleLinearProgress

/**
 * App-side thin adapter for shared [SimpleLinearProgress]: only injects the
 * Material/theme token palette and accepts Material's trailing stop-indicator
 * lambda (ignored; shared bar has no Material stop dot). Rendering, animation
 * and accessibility semantics live in the shared Simple UI wheel.
 */
@Composable
fun LinearProgressIndicator(
    modifier: Modifier = Modifier,
    progress: (() -> Float)? = null,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.primary.copy(alpha = .24f),
    @Suppress("UNUSED_PARAMETER") drawStopIndicator: DrawScope.() -> Unit = {},
) {
    SimpleLinearProgress(
        color = color,
        trackColor = trackColor,
        modifier = modifier,
        progress = progress,
    )
}
