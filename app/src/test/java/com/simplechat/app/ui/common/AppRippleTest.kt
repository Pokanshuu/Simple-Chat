package com.simplechat.app.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/**
 * P3-1c：chat-ui::ripple 的 Simple 波纹采样回迁为本地 Kotlin 后的视觉规格。
 * 对应 Rust `touches_start_off_center_and_reach_far_corner` / `quick_tap_is_visible_but_cancel_is_not`。
 */
class AppRippleTest {
    private val out = FloatArray(4)

    @Test
    fun `held wave starts off center and reaches the far corner`() {
        assertEquals(2, sampleRipple(800f, 100f, 10f, 50f, 10f, -1f, out))
        assertEquals(10f, out[0], 0f)
        assertEquals(50f, out[1], 0f)
        val early = out[2]
        assertEquals(2, sampleRipple(800f, 100f, 10f, 50f, 30f, -1f, out))
        val growing = out[2]
        assertEquals(2, sampleRipple(800f, 100f, 10f, 50f, 100f, -1f, out))
        val later = out[2]
        assertTrue(growing > early)
        assertTrue(later > growing)

        // 到最大扩散后停止请求帧（返回 1），半径覆盖最远角，之后不再变化。
        assertEquals(1, sampleRipple(800f, 100f, 10f, 50f, 260f, -1f, out))
        val fullRadius = out[2]
        assertTrue(fullRadius >= hypot(790f, 50f) - 0.01f)
        assertEquals(0.10f, out[3], 0.0001f)
        assertEquals(1, sampleRipple(800f, 100f, 10f, 50f, 50_000f, -1f, out))
        assertEquals(fullRadius, out[2], 0.0001f)
    }

    @Test
    fun `quick tap is visible and fades after the expansion window`() {
        // 非有限落点回落到中心；有限但越界的落点夹回边界。
        assertEquals(2, sampleRipple(48f, 48f, Float.NaN, 99f, 0f, 0f, out))
        assertEquals(24f, out[0], 0f)
        assertEquals(48f, out[1], 0f)
        assertEquals(0.10f, out[3], 0.0001f)

        // 松手早于 expand：淡出从 expand 结束才开始，快速点击仍可见。
        assertEquals(2, sampleRipple(48f, 48f, 24f, 24f, 100f, 0f, out))
        assertEquals(0.10f, out[3], 0.0001f)

        // age 335 - 260 = 75ms，fade 150ms 过半。
        assertEquals(2, sampleRipple(48f, 48f, Float.NaN, 99f, 335f, 0f, out))
        assertEquals(0.05f, out[3], 0.0005f)
        // 到 410ms：since = 150ms，完全结束。
        assertEquals(0, sampleRipple(48f, 48f, Float.NaN, 99f, 410f, 0f, out))

        // 晚松手：from_ms = max(release, expand)。
        assertEquals(2, sampleRipple(48f, 48f, Float.NaN, 99f, 5000f, 5000f, out))
        assertEquals(0.10f, out[3], 0.0001f)
        assertEquals(0, sampleRipple(48f, 48f, Float.NaN, 99f, 5150f, 5000f, out))
    }

    @Test
    fun `invalid size or age returns zero and negative age clamps to start`() {
        assertEquals(0, sampleRipple(0f, 100f, 10f, 10f, 0f, -1f, out))
        assertEquals(0, sampleRipple(100f, 0f, 10f, 10f, 0f, -1f, out))
        assertEquals(0, sampleRipple(100f, Float.NaN, 10f, 10f, 0f, -1f, out))
        assertEquals(0, sampleRipple(Float.POSITIVE_INFINITY, 100f, 10f, 10f, 0f, -1f, out))
        assertEquals(0, sampleRipple(100f, 100f, 10f, 10f, Float.NaN, -1f, out))

        assertEquals(2, sampleRipple(100f, 50f, -10f, 80f, 0f, -1f, out))
        assertEquals(0f, out[0], 0f)
        assertEquals(50f, out[1], 0f)
        assertEquals(2, sampleRipple(100f, 50f, Float.NaN, Float.NaN, 0f, -1f, out))
        assertEquals(50f, out[0], 0f)
        assertEquals(25f, out[1], 0f)

        assertEquals(2, sampleRipple(100f, 50f, 1f, 1f, -50f, -1f, out))
        assertEquals(2, sampleRipple(100f, 50f, 1f, 1f, 0f, -1f, out))
    }
}
