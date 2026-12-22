package com.simplechat.app.ui.common

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.theme.tokens.SurfaceShadowSpec
import dev.simpleui.android.layerShadows as sharedLayerShadows
import dev.simpleui.android.shadowAreaScale as sharedShadowAreaScale
import dev.simpleui.android.surfaceShadow as sharedSurfaceShadow

// Compatibility entry points for existing product controls and tests.
internal fun shadowAreaScale(widthDp: Float, heightDp: Float): Float =
    sharedShadowAreaScale(widthDp, heightDp)

internal fun SurfaceShadowSpec.layerShadows(opacity: Float, areaScale: Float = 1f) =
    sharedLayerShadows(opacity, areaScale)

internal fun Modifier.surfaceShadow(
    shape: Shape,
    spec: SurfaceShadowSpec,
    opacity: Float = 1f,
    topInset: Dp = 0.dp,
): Modifier = sharedSurfaceShadow(shape, spec, opacity, topInset)
