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

    @Test
    fun `editing a sent user message keeps the attachment entry available`() {
        assertTrue(canShowAttachmentEntry(canAttach = true, editingUserMessage = true))
        assertTrue(canShowAttachmentEntry(canAttach = true, editingUserMessage = false))
        assertFalse(canShowAttachmentEntry(canAttach = false, editingUserMessage = true))
    }

    @Test
    fun `editing a user message keeps AI image generation out of the attachment panel`() {
        assertFalse(canShowImageGenerationInAttachPanel(available = true, editingUserMessage = true))
        assertTrue(canShowImageGenerationInAttachPanel(available = true, editingUserMessage = false))
        assertFalse(canShowImageGenerationInAttachPanel(available = false, editingUserMessage = false))
    }
}
