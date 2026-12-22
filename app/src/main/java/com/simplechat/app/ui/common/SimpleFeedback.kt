package com.simplechat.app.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.simplechat.app.data.NativeCore
import dev.simpleui.android.RippleSampler
import dev.simpleui.android.styledClickable

// The native frame sampler already serves message-index animations. Simple UI
// owns the style gate, Compose indication, timing, cancellation and rendering.
internal val nativeRippleSampler = RippleSampler(NativeCore::rippleFrame)

@Composable
internal fun Modifier.simpleRowClick(ink: Color, onClick: () -> Unit, enabled: Boolean = true): Modifier =
    // `neutralFeedback` stays off here: simpleRowClick is shared by Liquid
    // glass controls (IconCircleButton / CapsuleButton / dialog actions), which
    // own their press response through controlThumb. Ordinary rows opt in to
    // the neutral mask explicitly via styledClickable(neutralFeedback = true).
    styledClickable(
        ink = ink,
        enabled = enabled,
        sample = nativeRippleSampler.takeIf { NativeCore.enabled },
        onClick = onClick,
    )
