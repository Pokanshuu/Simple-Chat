package com.simplechat.app.ui.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OperationGateTest {
    @Test
    fun `single flight rejects overlap and only current owner finishes`() {
        val gate = OperationGate()
        val first = gate.tryBegin()
        assertNotNull(first)
        assertNull(gate.tryBegin())
        assertTrue(gate.isBusy)

        val replacement = gate.beginOrReplace()
        assertFalse("旧票据不能结束新 owner", gate.finish(first!!))
        assertTrue(gate.isActive(replacement))
        assertTrue(gate.finish(replacement))
        assertFalse(gate.isBusy)
        assertFalse(gate.finish(replacement))
    }

    @Test
    fun `invalidate revokes a running ticket and allows a fresh one`() {
        val gate = OperationGate()
        val old = gate.tryBegin()!!
        gate.invalidate()
        assertFalse(gate.isBusy)
        assertFalse(gate.isActive(old))
        val next = gate.tryBegin()!!
        assertTrue(gate.isActive(next))
        assertFalse(gate.finish(old))
        assertTrue(gate.finish(next))
    }

    @Test
    fun `request ids strictly increase across attempts`() {
        val gate = OperationGate()
        val first = gate.tryBegin()!!
        assertTrue(gate.finish(first))
        val second = gate.tryBegin()!!
        assertTrue(second > first)
        val third = gate.beginOrReplace()
        assertTrue(third > second)
        // 被取代的旧票据既不能查询为活跃，也不能结束当前 owner。
        assertFalse(gate.isActive(second))
        assertTrue(gate.isActive(third))
        assertFalse(gate.finish(second))
        assertTrue(gate.isActive(third))
        assertTrue(gate.finish(third))
        assertNull(gate.activeId)
    }

    @Test
    fun `finishing one ticket never clears a newer owner`() {
        val gate = OperationGate()
        val first = gate.tryBegin()!!
        assertTrue(gate.finish(first))
        val second = gate.tryBegin()!!
        assertFalse("旧 finally 不能清掉新操作的 busy", gate.finish(first))
        assertTrue(gate.isBusy)
        assertTrue(gate.isActive(second))
        assertFalse(gate.tryBegin() != null)
        assertTrue(gate.finish(second))
        assertFalse(gate.isBusy)
    }
}
