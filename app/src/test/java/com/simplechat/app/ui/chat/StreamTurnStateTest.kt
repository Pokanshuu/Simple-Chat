package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamTurnStateTest {
    @Test
    fun `image generation outcomes take precedence and cancellation stops`() {
        val base = TurnSignals()
        assertTrue(base.isEmptyAnswer(generationCurrent = true, hasLocalAnswer = false, contentBlank = true))
        assertEquals(TurnOutcome.STREAMED, base.status(generationCurrent = true))

        val attached = base.markImageAttached()
        assertEquals(TurnOutcome.GENERATED_IMAGE, attached.status(generationCurrent = true))
        assertFalse(attached.isEmptyAnswer(true, false, true))

        val failed = base.beginImageTool().markImageFailed()
        assertEquals(TurnOutcome.FAILED, failed.status(generationCurrent = true))
        assertFalse(failed.clearsTransientBlocks(false))
        assertTrue(base.beginImageTool().clearsTransientBlocks(false))

        assertEquals(TurnOutcome.STOPPED, failed.markCancelled().status(generationCurrent = true))
        assertEquals(TurnOutcome.STOPPED, base.status(generationCurrent = false))
    }

    @Test
    fun `failure can be set cleared and merged without resurrecting stale flags`() {
        var state = TurnSignals().markDegradable()
        assertTrue(state.canDegrade)
        state = state.clearDegradable().fail("first")
        state = state.fail(listOfNotNull(state.failure, "second").joinToString("\n"))
        assertEquals("first\nsecond", state.failure)
        assertEquals(TurnOutcome.FAILED, state.status(true))
        state = state.clearFailure()
        assertEquals(TurnOutcome.STREAMED, state.status(true))

        val pending = base().beginImageTool()
        assertFalse("挂起 tool 时不能走重试判定", pending.canRetryTurn(true))
        assertTrue(base().canRetryTurn(true))
        assertFalse(TurnSignals().markCancelled().isEmptyAnswer(true, false, true))
    }

    private fun base() = TurnSignals()
}
