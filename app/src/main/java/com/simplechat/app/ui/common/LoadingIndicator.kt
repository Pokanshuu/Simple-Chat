package com.simplechat.app.ui.common

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import dev.simpleui.android.SimpleCatLoadingIndicator
import dev.simpleui.android.SimpleIndeterminateRing

/**
 * App-side loading policy wrapper: when the Simple Cat feature flag is on
 * (App 的主题/开关), draw the shared Simple UI [SimpleCatLoadingIndicator];
 * otherwise draw the shared foundation indeterminate ring (no Material3
 * CircularProgressIndicator).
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
