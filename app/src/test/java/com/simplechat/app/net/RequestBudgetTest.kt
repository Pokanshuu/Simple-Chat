package com.simplechat.app.net

import com.simplechat.app.R
import com.simplechat.app.data.AppTextException
import com.simplechat.app.net.anthropic.AnthropicApi
import com.simplechat.app.net.anthropic.AnthropicMessageParam
import com.simplechat.app.net.anthropic.AnthropicRequest
import com.simplechat.core.requestBudgetContentTokens
import com.simplechat.core.requestBudgetEstimate
import com.simplechat.core.requestBudgetEstimateAnthropic
import com.simplechat.core.requestBudgetVerdict
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.collect
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class RequestBudgetTest {
    @Test fun `oversized requests are rejected before network IO on both protocols`() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { error("Must not open a connection") }.build()
        val json = ChatApi.defaultJson()
        val content = MessageContent.text("中".repeat(300_000))
        val streams = listOf(
            SseClient(client, json).stream("https://test.invalid", "",
                ChatRequestDto("model", listOf(OutMessageDto("user", content)), true), contextWindow = 128_000),
            AnthropicApi(client, json).streamMessage("https://test.invalid", "",
                AnthropicRequest("model", "", listOf(AnthropicMessageParam("user", content))), contextWindow = 128_000),
        )
        for (stream in streams) {
            try {
                stream.collect()
                fail("Expected a local context error")
            } catch (error: AppTextException) {
                assertEquals(R.string.error_context_budget, error.text.resId)
            }
        }
    }

    @Test fun `budget includes system summary attachments and output allowance`() {
        val request = ChatRequestDto("model", listOf(
            OutMessageDto("system", MessageContent.text("中".repeat(1500))),
            OutMessageDto("system", MessageContent.text("a".repeat(4000))),
            OutMessageDto("user", MessageContent.withImages("b".repeat(4000),
                listOf(ImageInput("data:image/jpeg;base64," + "A".repeat(100_000))))),
        ), true)
        assertEquals(4048L, estimatedInputTokens(request))
        validateRequestBudget(4048, 1000, 5048)
        assertThrows(AppTextException::class.java) { validateRequestBudget(4048, 1001, 5048) }
        validateRequestBudget(100, null, 128_000)
        validateRequestBudget(1_000_000, null, null)
    }

    @Test fun `Anthropic continuation thinking and tool text count without treating image bytes as tokens`() {
        val content = buildJsonArray {
            add(buildJsonObject { put("type", "text"); put("text", "a".repeat(400)) })
            add(buildJsonObject { put("type", "thinking"); put("thinking", "中".repeat(150)); put("signature", "s".repeat(10000)) })
            add(buildJsonObject { put("type", "image"); put("source", buildJsonObject { put("data", "A".repeat(10000)) }) })
        }
        val request = AnthropicRequest("model", "a".repeat(400), listOf(AnthropicMessageParam("assistant", content)))
        assertEquals(1332L, estimatedInputTokens(request))
    }

    @Test fun `large sums cannot overflow past context validation`() {
        assertThrows(AppTextException::class.java) { validateRequestBudget(Int.MAX_VALUE.toLong(), Int.MAX_VALUE, 128_000) }
    }

    @Test fun `file reference attachment budget is applied before network IO`() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { error("Must not open a connection") }.build()
        val json = ChatApi.defaultJson()
        val streams = listOf(
            SseClient(client, json).stream(
                "https://test.invalid",
                "",
                ChatRequestDto("model", listOf(OutMessageDto("user", MessageContent.text("short"))), true),
                contextWindow = 4_096,
                extraInputTokens = 4_000,
            ),
            AnthropicApi(client, json).streamMessage(
                "https://test.invalid",
                "",
                AnthropicRequest("model", "", listOf(AnthropicMessageParam("user", MessageContent.text("short")))),
                contextWindow = 4_096,
                extraInputTokens = 4_000,
            ),
        )
        for (stream in streams) {
            try {
                stream.collect()
                fail("Expected a local context error")
            } catch (error: AppTextException) {
                assertEquals(R.string.error_context_budget, error.text.resId)
            }
        }
    }

    // ── FFI 契约：估算权重与预算边界都在 Rust（单测在 chat-core::request_budget）──

    private fun verdictJson(
        inputTokens: Long,
        maxTokens: Int?,
        contextWindow: Int?,
        maxOutputTokens: Int? = null,
    ): JsonObject = Json.parseToJsonElement(
        requestBudgetVerdict(inputTokens, maxTokens, contextWindow, maxOutputTokens),
    ).jsonObject

    private fun JsonObject.bool(key: String): Boolean = getValue(key).jsonPrimitive.boolean

    private fun JsonObject.int(key: String): Int = getValue(key).jsonPrimitive.int

    private fun JsonObject.long(key: String): Long = getValue(key).jsonPrimitive.long

    @Test
    fun `ffi estimate matches the old OpenAI and Anthropic vectors`() {
        val openAiWire = buildJsonObject {
            put("messages", buildJsonArray {
                add(buildJsonObject { put("role", "system"); put("content", "中".repeat(1500)) })
                add(buildJsonObject { put("role", "system"); put("content", "a".repeat(4000)) })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", buildJsonArray {
                        add(buildJsonObject { put("type", "text"); put("text", "b".repeat(4000)) })
                        add(buildJsonObject {
                            put("type", "image_url")
                            put("image_url", buildJsonObject {
                                put("url", "data:image/jpeg;base64," + "A".repeat(100_000))
                                put("detail", "high")
                            })
                        })
                    })
                })
            })
        }.toString()
        assertEquals(4048L, requestBudgetEstimate(openAiWire))

        val anthropicWire = buildJsonObject {
            put("system", "a".repeat(400))
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "assistant")
                    put("content", buildJsonArray {
                        add(buildJsonObject { put("type", "text"); put("text", "a".repeat(400)) })
                        add(buildJsonObject {
                            put("type", "thinking")
                            put("thinking", "中".repeat(150))
                            put("signature", "s".repeat(10_000))
                        })
                        add(buildJsonObject {
                            put("type", "image")
                            put("source", buildJsonObject { put("data", "A".repeat(10_000)) })
                        })
                    })
                })
            })
        }.toString()
        assertEquals(1332L, requestBudgetEstimateAnthropic(anthropicWire))

        // The thin Kotlin adapters build the same wire (roles/ids are ignored).
        val messages = listOf(
            OutMessageDto("system", MessageContent.text("中".repeat(1500))),
            OutMessageDto("system", MessageContent.text("a".repeat(4000))),
            OutMessageDto(
                "user",
                MessageContent.withImages(
                    "b".repeat(4000),
                    listOf(ImageInput("data:image/jpeg;base64," + "A".repeat(100_000))),
                ),
            ),
        )
        assertEquals(4048L, estimatedInputTokens(messages))

        val anthropicContent = buildJsonArray {
            add(buildJsonObject { put("type", "text"); put("text", "a".repeat(400)) })
            add(buildJsonObject {
                put("type", "thinking")
                put("thinking", "中".repeat(150))
                put("signature", "s".repeat(10_000))
            })
            add(buildJsonObject {
                put("type", "image")
                put("source", buildJsonObject { put("data", "A".repeat(10_000)) })
            })
        }
        assertEquals(
            1332L,
            estimatedInputTokens(
                AnthropicRequest(
                    "model",
                    "a".repeat(400),
                    listOf(AnthropicMessageParam("assistant", anthropicContent)),
                ),
            ),
        )
        assertEquals(0L, estimatedInputTokens(emptyList<OutMessageDto>()))
        assertEquals(0L, requestBudgetEstimate("""{"messages":[]}""")!!)
        // Malformed wire is rejected by Rust; the adapters raise instead of falling back.
        assertNull(requestBudgetEstimate("not json"))
        assertNull(requestBudgetEstimate("{}"))
        assertNull(requestBudgetEstimateAnthropic("{}"))
    }

    @Test
    fun `ffi estimate weighs tool calls reasoning and content shapes`() {
        val arg = "a".repeat(400)
        val call = buildJsonObject {
            put("id", "call_1")
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "lookup")
                put("arguments", arg)
            })
        }
        val wire = buildJsonObject {
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("content", "hello")
                    put("toolCalls", buildJsonArray { add(call) })
                    put("reasoningContent", "a".repeat(400))
                })
            })
        }.toString()
        // 8 + content(hello)=1 + toolCall(id 2 + name 2 + arguments 100) + reasoning 100.
        assertEquals(213L, requestBudgetEstimate(wire))
        // The Kotlin wire builder sends toolCalls/reasoningContent with the same weight.
        val dto = OutMessageDto(
            role = "assistant",
            content = MessageContent.text("hello"),
            toolCalls = listOf(call),
            reasoningContent = "a".repeat(400),
        )
        assertEquals(213L, estimatedInputTokens(listOf(dto)))
        // Missing optional fields: +8 + content only.
        assertEquals(108L, estimatedInputTokens(listOf(OutMessageDto("user", MessageContent.text("a".repeat(400))))))

        // Tool calls are rounded per element: "aa" weighs 6 → 1 token each.
        val perCall = """{"messages":[{"content":"","toolCalls":["aa","aa"]}]}"""
        assertEquals(10L, requestBudgetEstimate(perCall)!!)
        // An array content sums the same per-item tokens.
        val arrayContent = """{"messages":[{"content":["aa","aa"]}]}"""
        assertEquals(10L, requestBudgetEstimate(arrayContent)!!)
    }

    @Test
    fun `ffi content tokens use image placeholder and skip type and signature`() {
        val text = JsonPrimitive("a".repeat(400))
        assertEquals(100L, contentTokens(text))
        assertEquals(100L, requestBudgetContentTokens(text.toString())!!)
        assertEquals(1L, requestBudgetContentTokens("1.5")!!)
        assertEquals(1L, requestBudgetContentTokens("null")!!)
        assertEquals(1L, contentTokens(JsonNull))

        val image = buildJsonObject {
            put("type", "image")
            put("source", buildJsonObject { put("data", "A".repeat(100_000)) })
        }
        assertEquals(1024L, contentTokens(image))
        assertEquals(1024L, requestBudgetContentTokens(image.toString())!!)

        val imageUrl = buildJsonObject {
            put("type", "image_url")
            put("image_url", buildJsonObject {
                put("url", "data:image/jpeg;base64," + "A".repeat(100_000))
                put("detail", "high")
            })
        }
        assertEquals(1024L, contentTokens(imageUrl))

        val thinking = buildJsonObject {
            put("type", "thinking")
            put("thinking", "中".repeat(150))
            put("signature", "s".repeat(10_000))
        }
        assertEquals(100L, contentTokens(thinking))

        val blocks = buildJsonArray {
            add(buildJsonObject { put("type", "text"); put("text", "a".repeat(400)) })
            add(thinking)
            add(image)
        }
        assertEquals(100L + 100L + 1024L, contentTokens(blocks))
        // Nested image stays flat; sibling text still counts.
        val nested = buildJsonObject {
            put("type", "text")
            put("text", "a".repeat(400))
            put("wrapper", buildJsonArray { add(image) })
        }
        assertEquals(100L + 1024L, contentTokens(nested))

        assertNull(requestBudgetContentTokens(""))
        assertNull(requestBudgetContentTokens("{"))
    }

    @Test
    fun `ffi verdict covers zero negative missing oversized inputs and output allowance`() {
        // Explicit maxTokens boundary.
        verdictJson(4048, 1000, 5048).let { verdict ->
            assertTrue(verdict.bool("allowed"))
            assertEquals(4048L, verdict.long("inputTokens"))
            assertEquals(1000, verdict.int("outputTokens"))
            assertEquals(5048, verdict.int("contextWindow"))
        }
        verdictJson(4048, 1001, 5048).let { verdict ->
            assertFalse(verdict.bool("allowed"))
            assertEquals(1001, verdict.int("outputTokens"))
        }
        // Default output = min(4096, window / 8, maxOutput ?: Int.MAX_VALUE).
        verdictJson(4048, null, 5048).let { verdict ->
            assertTrue(verdict.bool("allowed"))
            assertEquals(631, verdict.int("outputTokens"))
        }
        verdictJson(4417, null, 5048).let { assertTrue(it.bool("allowed")) }
        verdictJson(4418, null, 5048).let { assertFalse(it.bool("allowed")) }
        verdictJson(0, null, 4096).let { assertEquals(512, it.int("outputTokens")) }
        verdictJson(3584, null, 4096).let { assertTrue(it.bool("allowed")) }
        verdictJson(3585, null, 4096).let { assertFalse(it.bool("allowed")) }
        verdictJson(123_904, null, 128_000).let { assertTrue(it.bool("allowed")) }
        verdictJson(123_905, null, 128_000).let { assertFalse(it.bool("allowed")) }
        // maxOutputTokens caps the default; negative values keep the old min() semantics.
        verdictJson(126_000, null, 128_000, 2000).let {
            assertTrue(it.bool("allowed"))
            assertEquals(2000, it.int("outputTokens"))
        }
        verdictJson(126_001, null, 128_000, 2000).let { assertFalse(it.bool("allowed")) }
        verdictJson(1005, null, 1000, -5).let {
            assertTrue(it.bool("allowed"))
            assertEquals(-5, it.int("outputTokens"))
        }
        verdictJson(1006, null, 1000, -5).let { assertFalse(it.bool("allowed")) }
        // Non-positive maxTokens falls back to the default allowance.
        verdictJson(4048, 0, 5048).let {
            assertTrue(it.bool("allowed"))
            assertEquals(631, it.int("outputTokens"))
        }
        verdictJson(4048, -7, 5048).let {
            assertTrue(it.bool("allowed"))
            assertEquals(631, it.int("outputTokens"))
        }
        // Tiny windows truncate window / 8 to 0.
        verdictJson(7, null, 7).let {
            assertTrue(it.bool("allowed"))
            assertEquals(0, it.int("outputTokens"))
        }
        verdictJson(8, null, 7).let { assertFalse(it.bool("allowed")) }
        // Missing / zero / negative window skips validation; optional fields omitted.
        for (window in listOf(null, 0, -5)) {
            verdictJson(1_000_000, 1, window).let { verdict ->
                assertTrue(verdict.bool("allowed"))
                assertEquals(1_000_000L, verdict.long("inputTokens"))
                assertNull(verdict["outputTokens"])
                assertNull(verdict["contextWindow"])
            }
        }
        // Oversized sums cannot overflow past the check (Long MAX and Int MAX + Int MAX).
        assertFalse(verdictJson(Long.MAX_VALUE, null, 128_000).bool("allowed"))
        assertTrue(verdictJson(Long.MAX_VALUE, null, null).bool("allowed"))
        assertFalse(verdictJson(Int.MAX_VALUE.toLong(), Int.MAX_VALUE, 128_000).bool("allowed"))
        // Negative input and oversized output allowance behave like old Kotlin.
        verdictJson(-100, null, 100).let {
            assertTrue(it.bool("allowed"))
            assertEquals(12, it.int("outputTokens"))
        }
        verdictJson(0, 1_000_000, 1000).let { assertFalse(it.bool("allowed")) }
    }
}
