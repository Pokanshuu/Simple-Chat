package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserMessageEditingTest {

    @Test
    fun `点用户气泡或菜单编辑都是只保存不触发回复`() {
        val mode = userEditModeFor(UserEditEntry.EDIT_WITHOUT_SENDING)
        assertEquals(UserEditMode.SAVE_ONLY, mode)
        assertFalse("纯编辑保存后绝不能触发 AI 回复", mode.triggersReply())
    }

    @Test
    fun `独立的修改并发送入口沿用原来的编辑后重发生成`() {
        val mode = userEditModeFor(UserEditEntry.EDIT_AND_SEND_MENU)
        assertEquals(UserEditMode.SEND_AND_REPLY, mode)
        assertTrue("修改并发送才允许请求模型生成新回复", mode.triggersReply())
    }

    @Test
    fun `两种编辑态不相等，避免保存态误入重发分支`() {
        assertTrue(UserEditMode.SAVE_ONLY != UserEditMode.SEND_AND_REPLY)
        assertFalse(UserEditMode.SAVE_ONLY.triggersReply())
    }

    @Test
    fun `再次点入时保存态可明确升级为重发态但重发态不会被气泡降级`() {
        assertEquals(UserEditMode.SEND_AND_REPLY, userEditModeOnReentry(UserEditMode.SAVE_ONLY, UserEditMode.SEND_AND_REPLY))
        assertEquals(UserEditMode.SEND_AND_REPLY, userEditModeOnReentry(UserEditMode.SEND_AND_REPLY, UserEditMode.SAVE_ONLY))
        assertEquals(UserEditMode.SAVE_ONLY, userEditModeOnReentry(UserEditMode.SAVE_ONLY, UserEditMode.SAVE_ONLY))
    }
}
