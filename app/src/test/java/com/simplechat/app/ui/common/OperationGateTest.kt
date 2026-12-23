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
}
