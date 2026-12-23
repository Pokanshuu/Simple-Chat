package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextUsageTrackerTest {

    @Test
    fun `happy path records memory and live tool history then settle keeps only memory`() {
        val tracker = ContextUsageTracker()
        assertEquals(TurnContextState.Idle, tracker.state)

        tracker.begin(1L)
        tracker.recordInjectedMemory(1L, "c1", "u1", "记忆片段")
        tracker.recordLiveToolHistory(1L, 240)

        val active = tracker.state as TurnContextState.Active
        assertEquals(1L, active.generation)
        assertEquals("记忆片段", active.injectedMemory?.text)
        assertEquals("u1", active.injectedMemory?.messageId)
        assertEquals(240, active.liveToolHistoryTokens)

        tracker.settle(1L)
        val settled = tracker.state as TurnContextState.Settled
        assertEquals("记忆片段", settled.injectedMemory?.text)
        assertEquals(0, settled.liveToolHistoryTokens)
    }

    @Test
    fun `late callbacks from an old generation cannot touch the new turn`() {
        val tracker = ContextUsageTracker()
        tracker.begin(1L)
        tracker.recordInjectedMemory(1L, "c1", "u1", "旧记忆")
        tracker.recordLiveToolHistory(1L, 99)

        tracker.begin(2L)
        // 旧回合取消后在 finally/回调里迟到的东西全部应为 no-op。
        tracker.recordInjectedMemory(1L, "c1", "u1", "旧记忆")
        tracker.recordLiveToolHistory(1L, 99)
        tracker.clearLiveToolHistory(1L)
        tracker.settle(1L)
        tracker.recordLiveToolHistory(2L, 12)

        val current = tracker.state as TurnContextState.Active
        assertEquals(2L, current.generation)
        assertNull(current.injectedMemory)
        assertEquals(12, current.liveToolHistoryTokens)
    }

    @Test
    fun `old finally after a real settle and a new begin cannot clear the new owner`() {
        val tracker = ContextUsageTracker()
        tracker.begin(7L)
        tracker.recordLiveToolHistory(7L, 300)
        tracker.settle(7L)

        tracker.begin(8L)
        tracker.recordLiveToolHistory(8L, 88)
        // 对应旧流 finally 的清理调用，必须被 generation 校验挡住。
        tracker.clearLiveToolHistory(7L)
        tracker.settle(7L)

        val current = tracker.state as TurnContextState.Active
        assertEquals(8L, current.generation)
        assertEquals(88, current.liveToolHistoryTokens)
    }

    @Test
    fun `same generation blank memory clears stale memory and tokens never go negative`() {
        val tracker = ContextUsageTracker()
        tracker.begin(3L)
        tracker.recordInjectedMemory(3L, "c1", "u1", "有内容")
        tracker.recordInjectedMemory(3L, "c1", "u1", " ")
        assertNull((tracker.state as TurnContextState.Active).injectedMemory)

        tracker.recordInjectedMemory(3L, "c1", null, "没有消息归属")
        assertNull((tracker.state as TurnContextState.Active).injectedMemory)

        tracker.recordLiveToolHistory(3L, -5)
        assertEquals(0, (tracker.state as TurnContextState.Active).liveToolHistoryTokens)
    }

    @Test
    fun `settled state ignores stale clear and a second settle without changing memory`() {
        val tracker = ContextUsageTracker()
        tracker.begin(4L)
        tracker.recordInjectedMemory(4L, "c1", "u1", "记忆")
        tracker.settle(4L)
        tracker.settle(4L)
        tracker.clearLiveToolHistory(4L)
        val settled = tracker.state as TurnContextState.Settled
        assertEquals(4L, settled.generation)
        assertEquals("记忆", settled.injectedMemory?.text)
        assertEquals(0, settled.liveToolHistoryTokens)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `non positive generation is rejected`() {
        ContextUsageTracker().begin(0L)
    }

    @Test
    fun `new begin clears settled injection from a previous conversation`() {
        val tracker = ContextUsageTracker()
        tracker.begin(10L)
        tracker.recordInjectedMemory(10L, "old-conversation", "u1", "旧会话记忆")
        tracker.settle(10L)
        tracker.begin(11L)
        assertTrue(tracker.state is TurnContextState.Active)
        assertNull(tracker.state.injectedMemory)
    }
}
