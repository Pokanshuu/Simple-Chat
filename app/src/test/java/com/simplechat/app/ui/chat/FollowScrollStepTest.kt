package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.expm1

class FollowScrollStepTest {
    @Test fun `equal wall time closes the same distance at different refresh rates`() {
        var at60 = 100f
        var at120 = 100f
        repeat(3) { at60 -= followScrollStep(at60, 16_666_666L) }
        repeat(6) { at120 -= followScrollStep(at120, 8_333_333L) }
        assertEquals(at60, at120, 0.001f)
    }

    @Test fun `a stalled frame does not jump and a tiny tail settles`() {
        assertTrue(followScrollStep(100f, 500_000_000L) < 60f)
        assertEquals(1f, followScrollStep(1f, 16_666_667L), 0f)
    }

    @Test fun `detached or non-forward lists never follow`() {
        assertEquals(
            FollowDecision.None,
            followDecision(100f, 16_000_000L, detached = true, canScrollForward = true),
        )
        assertEquals(
            FollowDecision.None,
            followDecision(100f, 16_000_000L, detached = false, canScrollForward = false),
        )
        assertEquals(
            FollowDecision.None,
            followDecision(Float.POSITIVE_INFINITY, 16_000_000L, detached = true, canScrollForward = true),
        )
    }

    @Test fun `unknown distance jumps and tiny or negative tails settle at bounds`() {
        // 非有限剩余距离（含 NaN）直接跳末尾；<= 1px 直接补齐且不小于 0。
        assertEquals(
            FollowDecision.JumpToEnd,
            followDecision(Float.POSITIVE_INFINITY, 16_000_000L, detached = false, canScrollForward = true),
        )
        assertEquals(
            FollowDecision.JumpToEnd,
            followDecision(Float.NaN, 16_000_000L, detached = false, canScrollForward = true),
        )
        assertEquals(
            FollowDecision.ScrollBy(1f),
            followDecision(1f, 16_000_000L, detached = false, canScrollForward = true),
        )
        assertEquals(
            FollowDecision.ScrollBy(0f),
            followDecision(0f, 16_000_000L, detached = false, canScrollForward = true),
        )
        assertEquals(
            FollowDecision.ScrollBy(0f),
            followDecision(-5f, 16_000_000L, detached = false, canScrollForward = true),
        )
        // followScrollStep 沿用 JNI 编码的映射：JumpToEnd -> 原剩余值，None -> 0。
        assertEquals(Float.POSITIVE_INFINITY, followScrollStep(Float.POSITIVE_INFINITY, 16_000_000L), 0f)
        assertEquals(0f, followScrollStep(-5f, 16_000_000L), 0f)
    }

    @Test fun `frame time clamps to 1 through 32 milliseconds`() {
        val stalled = followDecision(100f, Long.MAX_VALUE, detached = false, canScrollForward = true)
        val maxStep = followDecision(100f, 32_000_000L, detached = false, canScrollForward = true)
        assertEquals(maxStep, stalled)

        val instant = followDecision(100f, 0L, detached = false, canScrollForward = true)
        val minStep = followDecision(100f, 1_000_000L, detached = false, canScrollForward = true)
        assertEquals(minStep, instant)

        val expected = (100.0 * -expm1(-16.0 / 38.0)).toFloat()
        val normal = followDecision(100f, 16_000_000L, detached = false, canScrollForward = true)
        assertEquals(FollowDecision.ScrollBy(expected), normal)
    }
}
