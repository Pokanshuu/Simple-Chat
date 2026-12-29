package com.simplechat.app.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MarkdownFrameBudgetTest {
    @Test
    fun `healthy frames run continuously and expensive frames yield bounded time for input`() {
        assertEquals(0L, adaptiveCooldownMs(8))
        assertEquals(0L, adaptiveCooldownMs(16))
        assertEquals(48L, adaptiveCooldownMs(40))
        assertEquals(96L, adaptiveCooldownMs(100))
        assertEquals(96L, adaptiveCooldownMs(Long.MAX_VALUE))
    }

    @Test
    fun `backlog shrinks at the same rate over equal wall time on different displays`() {
        fun revealedAfter(frameMs: Long, frames: Int): Int {
            val budget = RevealBudget()
            var pending = 1_000
            repeat(frames) { pending -= budget.advance(pending, frameMs * 1_000_000) }
            return 1_000 - pending
        }
        val fast = revealedAfter(8, 16)
        val normal = revealedAfter(16, 8)
        val slow = revealedAfter(32, 4)
        assertTrue("128ms should reveal part of the burst: $normal", normal in 650..800)
        assertTrue(abs(fast - normal) <= 2)
        assertTrue(abs(slow - normal) <= 2)
    }

    @Test
    fun `sub-character time carries to the next frame`() {
        val budget = RevealBudget()
        assertEquals(0, budget.advance(2, 10_000_000))
        assertEquals(1, budget.advance(2, 10_000_000))
        assertEquals(1, budget.advance(1, 16_000_000))
    }

    @Test
    fun `even a long pause cannot spend infinite credit on a new burst`() {
        val advance = RevealBudget().advance(1_000, Long.MAX_VALUE)
        assertTrue("expected bounded catch-up: $advance", advance in 1 until 1_000)
        assertEquals(1, RevealBudget().advance(1, Long.MAX_VALUE))
    }

    @Test
    fun `reveal credit clamps elapsed time and preserves fractional credit`() {
        assertEquals(0.0, revealCredit(2, 0L, 0.0), 0.0)
        val first = revealCredit(2, 8_333_333L, 0.0)
        assertTrue(first < 1.0)
        assertTrue(revealCredit(2, 9_000_000L, first) >= 1.0)
        // 负耗时夹到 0，原有小数额度原样保留。
        assertEquals(0.3, revealCredit(10, -50_000_000L, 0.3), 0.0)
        // 100ms 以上夹到 100ms；待揭示为 0 时保底 0.06 字/ms。
        assertEquals(6.0, revealCredit(0, 100_000_000L, 0.0), 0.000001)
        assertEquals(
            revealCredit(10, 100_000_000L, 0.25),
            revealCredit(10, 900_000_000L, 0.25),
            0.0,
        )
        assertTrue(revealCredit(1_000, Long.MAX_VALUE, 0.0) < 1_000.0)
    }

    @Test
    fun `cooldown maps frame cost into a bounded settle time`() {
        assertEquals(0L, cooldownMs(Long.MIN_VALUE))
        assertEquals(0L, cooldownMs(15))
        assertEquals(0L, cooldownMs(16))
        assertEquals(48L, cooldownMs(40))
        assertEquals(96L, cooldownMs(64))
        assertEquals(96L, cooldownMs(99))
        assertEquals(96L, cooldownMs(Long.MAX_VALUE))
    }
}
