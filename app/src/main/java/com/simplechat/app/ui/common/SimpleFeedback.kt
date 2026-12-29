package com.simplechat.app.ui.common

import com.simplechat.app.data.NativeCore
import dev.simpleui.android.RippleSampler

// ── 旧桥（B5 删除）────────────────────────────────────────────────────────
// The native frame sampler already serves message-index animations. Unmigrated
// Simple_UI row/button wheels still read it through their LocalRippleSampler;
// ThemeParts1 provides it here. B1's local controls use AppFeedback.kt's own
// sampler (the same NativeCore::rippleFrame) and never touch this bridge.
internal val nativeRippleSampler = RippleSampler(NativeCore::rippleFrame)

/**
 * B1–B4 过渡用的调色板类型别名。
 *
 * `controlPalette()` 仍会被尚未迁移的 ui/chat、ui/settings 调用点传给
 * Simple_UI 的 `SimpleBannerBar` / `SimpleCheckbox`（B2/B4 范围）。B1 不改那些
 * 文件，所以本地控件先共用这个别名，保证两边都能编译；B2–B4 换完调用点后，
 * **B5 应删除本文件，并把这里替换为 `ui/common` 内同字段的本地 data class**
 * （primary/onSurface/placeholder/outline/selectedContainer/divider），
 * 届时所有 `controlPalette()` 调用点无需改动。
 */
typealias SimpleControlPalette = dev.simpleui.android.SimpleControlPalette
