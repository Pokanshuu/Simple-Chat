package com.simplechat.app.ui.settings

import com.simplechat.app.net.UpdateChecker
import com.simplechat.app.ui.common.OperationGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「关于」页更新流程的显式状态机契约：
 * 只有当前 owner（OperationGate.isActive(requestId)）的异步结果可以提交；
 * 旧请求的迟到回调、取消后的 catch/finally 都不能清掉或覆盖当前状态。
 */
class UpdateFlowStateTest {
    private val release = UpdateChecker.ReleaseInfo(
        tag = "v1.2.8",
        pageUrl = "https://example.invalid/release",
        notes = "",
        publishedAt = "2026-12-23T00:00:00Z",
        asset = null,
    )

    @Test
    fun `busy states disable the check-update entry while result states re-enable it`() {
        val gate = OperationGate()
        val id = gate.tryBegin()!!
        assertTrue(UpdateFlowState.Checking(id).isBusy)
        assertTrue(UpdateFlowState.Downloading(id, -1f).isBusy)
        assertTrue(UpdateFlowState.Downloading(id, 0.25f).isBusy)
        assertTrue(UpdateFlowState.Installing(id).isBusy)

        assertFalse(UpdateFlowState.Idle.isBusy)
        assertFalse(UpdateFlowState.Available(id, release).isBusy)
        assertFalse(UpdateFlowState.CheckResult(id, UpdateCheckState.UpToDate).isBusy)
        assertFalse(UpdateFlowState.CheckResult(id, UpdateCheckState.Failed("offline")).isBusy)
    }

    @Test
    fun `only the active request id may commit results`() {
        val gate = OperationGate()
        var state: UpdateFlowState = UpdateFlowState.Idle

        // 第一次检查：领取票据，进入 Checking。
        val first = gate.tryBegin()!!
        state = UpdateFlowState.Checking(first)
        // 完成检查 -> Available；结果提交时票据仍活跃，随后 finally 释放票据。
        if (gate.isActive(first)) state = UpdateFlowState.Available(first, release)
        assertTrue(gate.finish(first))
        assertEquals(UpdateFlowState.Available(first, release), state)

        // 用户重试：新票据、新状态。
        val second = gate.tryBegin()!!
        assertNotEquals(first, second)
        assertTrue(second > first)
        state = UpdateFlowState.Checking(second)

        // 旧请求的迟到结果与迟到 finally 都失效：既不能覆盖新状态，也不能释放新票据。
        if (gate.isActive(first)) state = UpdateFlowState.CheckResult(first, UpdateCheckState.Failed("late"))
        assertFalse(gate.finish(first))
        assertEquals(UpdateFlowState.Checking(second), state)
        assertTrue(gate.isActive(second))
    }

    @Test
    fun `cancelled download cannot clear a newer download state`() {
        val gate = OperationGate()
        var state: UpdateFlowState = UpdateFlowState.Idle

        val old = gate.tryBegin()!!
        state = UpdateFlowState.Downloading(old, -1f)

        // 用户点取消：现有实现先 finish + 置 Idle，再取消协程。
        gate.finish(old)
        state = UpdateFlowState.Idle

        // 重新发起下载 / 检查：拿到新票据。
        val next = gate.tryBegin()!!
        assertTrue(next > old)
        state = UpdateFlowState.Downloading(next, 0.5f)

        // 旧下载协程的 catch/finally 迟到：它看到 isActive(old) == false，什么都不做。
        if (gate.isActive(old)) state = UpdateFlowState.Idle
        if (gate.isActive(old)) state = UpdateFlowState.Downloading(old, 0.1f)
        assertFalse(gate.finish(old))
        assertEquals(UpdateFlowState.Downloading(next, 0.5f), state)
        assertTrue(gate.isActive(next))

        // 新下载的进度回调仍然生效。
        if (gate.isActive(next)) state = UpdateFlowState.Downloading(next, 0.75f)
        assertEquals(UpdateFlowState.Downloading(next, 0.75f), state)
    }

    @Test
    fun `replacing an owner revokes the previous request before it can submit`() {
        val gate = OperationGate()
        var state: UpdateFlowState = UpdateFlowState.Idle
        val old = gate.tryBegin()!!
        state = UpdateFlowState.Checking(old)

        val replacement = gate.beginOrReplace()
        state = UpdateFlowState.Checking(replacement)

        // 被取代的旧请求即使已经拿到网络结果，也无权提交。
        if (gate.isActive(old)) state = UpdateFlowState.Available(old, release)
        assertFalse(gate.finish(old))
        assertEquals(UpdateFlowState.Checking(replacement), state)
        assertTrue(gate.isActive(replacement))
    }
}
