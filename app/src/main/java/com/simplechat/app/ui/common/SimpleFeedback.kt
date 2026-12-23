package com.simplechat.app.ui.common

import com.simplechat.app.data.NativeCore
import dev.simpleui.android.RippleSampler

// The native frame sampler already serves message-index animations. The
// shared Simple UI row/button wheels read it through their LocalRippleSampler;
// the style gate, Compose indication, timing, cancellation and rendering live
// in dev.simpleui.android (Simple UI), not in the app.
internal val nativeRippleSampler = RippleSampler(NativeCore::rippleFrame)
