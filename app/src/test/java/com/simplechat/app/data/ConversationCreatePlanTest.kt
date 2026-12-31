package com.simplechat.app.data

import com.simplechat.core.conversationCreatePlan
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationCreatePlanTest {

    private fun plan(title: String, defaultTitle: String, systemPrompt: String?) =
        Json.parseToJsonElement(conversationCreatePlan(title, defaultTitle, systemPrompt)).jsonObject

    @Test
    fun `normalizes title and system prompt with the localized default`() {
        val trimmed = plan("  新会话  ", "新对话", "  你是助手  ")
        assertEquals("新会话", trimmed["title"]!!.jsonPrimitive.content)
        assertEquals("你是助手", trimmed["systemPrompt"]!!.jsonPrimitive.content)

        val fallback = plan("   ", "New chat", "   ")
        assertEquals("New chat", fallback["title"]!!.jsonPrimitive.content)
        assertTrue(fallback["systemPrompt"] is JsonNull)

        val empty = plan("", "新对话", null)
        assertEquals("新对话", empty["title"]!!.jsonPrimitive.content)
        assertTrue(empty["systemPrompt"] is JsonNull)
    }

    @Test
    fun `keeps a multiline system prompt and trims its surrounding whitespace`() {
        val plan = plan("\n标题\n", "新对话", "  line1\nline2  ")
        assertEquals("标题", plan["title"]!!.jsonPrimitive.content)
        assertEquals("line1\nline2", plan["systemPrompt"]!!.jsonPrimitive.content)
    }
}
