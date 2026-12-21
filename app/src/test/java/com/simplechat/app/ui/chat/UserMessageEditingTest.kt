package com.simplechat.app.ui.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserMessageEditingTest {
    @Test
    fun `save action never triggers a reply`() {
        assertFalse(UserMessageEditAction.SAVE.triggersReply())
    }

    @Test
    fun `explicit edit and send action triggers a reply`() {
        assertTrue(UserMessageEditAction.SEND_AND_REPLY.triggersReply())
    }
}
