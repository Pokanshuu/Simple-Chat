package com.simplechat.app.net

import com.simplechat.core.anthropicStreamDecodePayload
import com.simplechat.core.anthropicStreamErrorMessage
import com.simplechat.core.toolDefinitionsPlan
import com.simplechat.core.toolRuntimeInstruction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P0-6 FFI 契约：工具定义/指令/名称与运行状态说明的唯一来源是 Rust
 * `tool_definitions`；Anthropic 流负载解析的唯一来源是 Rust `anthropic_stream`。
 * 这里只验证 UniFFI 往返形状与适配器接线；规则本体在 Rust 单测。
 */
class ToolDefinitionsPlanTest {

    @Test
    fun `shared definitions expose names instructions schemas and client set`() {
        val table = Json.parseToJsonElement(toolDefinitionsPlan("{}")!!).jsonObject
        val names = table["names"]!!.jsonObject
        assertEquals("simplechat_independent_search", names["independentSearch"]!!.jsonPrimitive.content)
        assertEquals("simplechat_independent_fetch", names["independentFetch"]!!.jsonPrimitive.content)
        assertEquals("independent_web_search", names["independentSearchKind"]!!.jsonPrimitive.content)
        assertEquals("generate_image", names["generateImage"]!!.jsonPrimitive.content)
        assertEquals("deepseek_web_search", names["deepseekWebSearch"]!!.jsonPrimitive.content)
        assertEquals("deepseek_read_url", names["deepseekReadUrl"]!!.jsonPrimitive.content)
        val instructions = table["instructions"]!!.jsonObject
        assertTrue(instructions["imageTool"]!!.jsonPrimitive.content.startsWith("SimpleChat provides generate_image"))
        assertTrue(instructions["serverSearch"]!!.jsonPrimitive.content.contains("server-side web search tool"))
        assertTrue(instructions["webTool"]!!.jsonPrimitive.content.contains("Use the web tools listed"))
        assertTrue(instructions["webTarget"]!!.jsonPrimitive.content.startsWith("Resolve short follow-ups"))
        assertTrue(instructions["webAnswer"]!!.jsonPrimitive.content.startsWith("Web research is complete"))
        assertTrue(instructions["imageAnswer"]!!.jsonPrimitive.content.startsWith("The app provides image generation."))
        assertTrue(instructions["textAnswerRecovery"]!!.jsonPrimitive.content.startsWith("\n\nAnswer the latest user message"))
        assertEquals(
            listOf("simplechat_independent_search", "simplechat_independent_fetch", "generate_image"),
            table["clientToolNames"]!!.jsonArray.map { it.jsonPrimitive.content },
        )

        assertEquals("generate_image", imageToolDefinition.name)
        assertEquals("simplechat_independent_search", definitions.first().name)
        assertEquals("simplechat_independent_fetch", definitions.last().name)
        assertEquals(
            listOf("query"),
            definitions.first().parameters.jsonObject["required"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(
            listOf("prompt", "operation"),
            imageToolDefinition.parameters.jsonObject["required"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(
            setOf("simplechat_independent_search", "simplechat_independent_fetch", "generate_image"),
            clientToolNames,
        )
        assertNull(toolDefinitionsPlan("not json"))
        assertNull(toolDefinitionsPlan("[]"))
    }

    @Test
    fun `web tool selection and runtime instruction branches come from rust`() {
        assertEquals(emptyList<String>(), webTools(false).map { it.name })
        assertEquals(
            listOf("simplechat_independent_search", "simplechat_independent_fetch"),
            webTools(true).map { it.name },
        )
        assertEquals(
            listOf("simplechat_independent_fetch"),
            webTools(true, fetch = true, search = false).map { it.name },
        )
        assertEquals(
            listOf("simplechat_independent_search"),
            webTools(true, fetch = false, search = true).map { it.name },
        )
        assertEquals(emptyList<String>(), webTools(true, fetch = false, search = false).map { it.name })

        val disabled = agentCapabilityInstruction(
            webConfigured = true,
            webEnabled = false,
            webFetchEnabled = false,
            imageConfigured = true,
            imageExposed = false,
            webSwitchOn = false,
        )
        assertTrue(disabled.contains("web_search=configured_but_disabled_by_user"))
        assertTrue(disabled.contains("web_fetch=configured_but_disabled_or_unavailable"))
        assertTrue(disabled.contains("image_generation=configured_but_not_exposed_for_this_request"))
        assertTrue(disabled.contains("The user disabled web search for this turn: do not search."))
        assertTrue(disabled.contains("Image generation is configured in the app, but it is not exposed for this non-image request; do not call it."))

        val exhausted = agentCapabilityInstruction(
            webConfigured = true,
            webEnabled = false,
            imageConfigured = false,
            imageExposed = false,
            webBudgetExhausted = true,
        )
        assertTrue(exhausted.contains("web_search=used_this_turn_budget_exhausted"))
        assertTrue(exhausted.contains("The web budget for this turn is spent, not missing:"))
        assertTrue(exhausted.endsWith("If the user asks about capabilities, report this state instead of inferring from previous messages."))
        assertNull(toolRuntimeInstruction("not json"))
        assertNull(toolRuntimeInstruction("[]"))
    }

    @Test
    fun `anthropic stream ffi exposes done ignore error and image tool events`() {
        assertEquals("done", decode("""{"type":"message_stop"}""", false)["result"]!!.jsonPrimitive.content)
        assertEquals("done", decode("[DONE]", false)["result"]!!.jsonPrimitive.content)
        assertEquals("ignore", decode("not json", false)["result"]!!.jsonPrimitive.content)
        assertEquals("ignore", decode("""{"type":"ping"}""", false)["result"]!!.jsonPrimitive.content)
        val error = decode("""{"type":"error","error":{"message":"boom"}}""", false)
        val errorEvent = error["events"]!!.jsonArray.single().jsonObject
        assertEquals("error", errorEvent["kind"]!!.jsonPrimitive.content)
        assertEquals("boom", errorEvent["value"]!!.jsonObject["message"]!!.jsonPrimitive.content)

        val blockStart = decode(
            """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
            false,
        )
        assertEquals("block_start", blockStart["events"]!!.jsonArray.single().jsonObject["kind"]!!.jsonPrimitive.content)

        val imageFrame = """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"call1","name":"generate_image","input":{}}}"""
        val accepted = decode(imageFrame, true)["events"]!!.jsonArray.single().jsonObject
        assertEquals("tool_call_delta", accepted["kind"]!!.jsonPrimitive.content)
        assertEquals("call1", accepted["value"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals("generate_image", accepted["value"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertTrue(decode(imageFrame, false)["events"]!!.jsonArray.isEmpty())

        assertEquals("rate limit", anthropicStreamErrorMessage("""{"error":{"message":"rate limit"}}"""))
        assertEquals("Bad Gateway", anthropicStreamErrorMessage("Bad Gateway"))
        assertNull(anthropicStreamErrorMessage("   "))
    }

    private fun decode(data: String, acceptImageTool: Boolean) =
        Json.parseToJsonElement(anthropicStreamDecodePayload(data, acceptImageTool)!!).jsonObject
}
