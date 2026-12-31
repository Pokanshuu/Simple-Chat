package com.simplechat.app.ui.chat

import com.simplechat.app.data.CompactionCheckpoint
import com.simplechat.app.net.StreamEvent
import com.simplechat.core.netCompactionFailurePlan
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class CompactionResponseTest {
    @Test fun `raw provider diagnostics classify input limit without translated text`() {
        val failure = compactionFailure(StreamEvent.Error("translated and abbreviated", 400,
            rawMessage = "user input too long, 32942 tokens exceeds max 32768 tokens"))
        assertEquals(CompactionFailureKind.INPUT_LIMIT, failure.kind)
        assertEquals(32768, failure.inputLimit)
        assertEquals(32_768, compactionFailure(StreamEvent.Error(
            "maximum context length is 32,768 tokens")).inputLimit)
        assertNull(compactionFailure(StreamEvent.Error("context length exceeded")).inputLimit)
    }

    @Test fun `disconnect after partial text stops and discards partial output`() = runBlocking {
        var calls = 0
        var checkpoint = CompactionCheckpoint()
        try {
            compactInBatches(sequenceOf("source"),
                CompactionPrompts("summarize", "old", "new", "user", "assistant", "image", "unreadable attachment"),
                8192, onCheckpoint = { checkpoint = it }) { _, _, _ ->
                calls++
                collectCompactionSummary(flowOf(StreamEvent.Content("partial text"),
                    StreamEvent.Error("connection interrupted", retryable = true)))
            }
            fail("A broken stream must stop the operation")
        } catch (failure: CompactionRequestFailure) { assertEquals(CompactionFailureKind.TRANSIENT, failure.kind) }
        assertEquals(1, calls)
        assertTrue(checkpoint.summaries.isEmpty())
    }

    @Test fun `both protocols require completed untruncated text`() = runBlocking {
        assertEquals("OpenAI", collectCompactionSummary(flowOf(StreamEvent.Content("OpenAI"), StreamEvent.Done)))
        assertEquals("Anthropic", collectCompactionSummary(flowOf(StreamEvent.TextDelta(0, "Anthropic"), StreamEvent.Stopped("end_turn"))))
        val cases = listOf(
            flowOf(StreamEvent.Content("partial")) to CompactionFailureKind.TRANSIENT,
            flowOf(StreamEvent.Content("cut"), StreamEvent.Stopped("length"), StreamEvent.Done) to CompactionFailureKind.TRUNCATED,
            flowOf(StreamEvent.TextDelta(0, "cut"), StreamEvent.Stopped("max_tokens")) to CompactionFailureKind.TRUNCATED,
            flowOf(StreamEvent.Done) to CompactionFailureKind.EMPTY,
            flowOf(StreamEvent.Content("refusal"), StreamEvent.Stopped("content_filter")) to CompactionFailureKind.PERMANENT,
            flowOf(StreamEvent.Stopped("tool_use"), StreamEvent.Done) to CompactionFailureKind.PERMANENT,
        )
        for ((stream, kind) in cases) {
            try {
                collectCompactionSummary(stream)
                fail("Incomplete response was accepted: $kind")
            } catch (failure: CompactionRequestFailure) { assertEquals(kind, failure.kind) }
        }
    }

    @Test fun `terminal signal does not wait for an idle open stream`() = runBlocking {
        for (stop in listOf(StreamEvent.Stopped("stop"), StreamEvent.Stopped("end_turn"), StreamEvent.Done)) {
            val upstream = flow {
                emit(StreamEvent.Content("finished"))
                emit(stop)
                awaitCancellation()
            }
            assertEquals("finished", withTimeout(2_000) { collectCompactionSummary(upstream) })
        }
    }

    @Test fun `oversized output is rejected before unbounded buffering`() = runBlocking {
        try {
            collectCompactionSummary(flowOf(StreamEvent.Content("x".repeat(101)), StreamEvent.Done), maxChars = 100)
            fail("Oversized output was accepted")
        } catch (failure: CompactionRequestFailure) {
            assertEquals(CompactionFailureKind.TRUNCATED, failure.kind)
        }
    }

    @Test fun `rate limiting overload and permanent failures remain distinct`() {
        for (event in listOf(StreamEvent.Error("busy", 503), StreamEvent.Error("rate_limit_error"),
            StreamEvent.Error("overloaded_error"), StreamEvent.Error("disconnected", retryable = true))) {
            assertEquals(CompactionFailureKind.TRANSIENT, compactionFailure(event).kind)
        }
        for (event in listOf(StreamEvent.Error("forbidden", 403), StreamEvent.Error("invalid api key"),
            StreamEvent.Error("unknown model", 404))) {
            assertEquals(CompactionFailureKind.PERMANENT, compactionFailure(event).kind)
        }
    }

    // ── FFI 契约：分类/上限提取在 Rust `chat_core::error_rules::compaction_failure` ──

    private fun plan(code: Int?, message: String?, retryable: Boolean = false): JsonObject =
        Json.parseToJsonElement(netCompactionFailurePlan(code, message, retryable)).jsonObject

    private fun assertPlan(
        code: Int?,
        message: String?,
        retryable: Boolean = false,
        kind: String,
        limit: Int? = null,
    ) {
        val expected = buildJsonObject {
            put("kind", kind)
            if (limit != null) put("inputLimit", limit)
        }
        assertEquals(
            "code=$code message=$message retryable=$retryable",
            expected,
            plan(code, message, retryable),
        )
    }

    private fun assertFailure(
        event: StreamEvent.Error,
        kind: CompactionFailureKind,
        limit: Int? = null,
    ) {
        val failure = compactionFailure(event)
        assertEquals("code=${event.code}", kind, failure.kind)
        assertEquals("code=${event.code}", limit, failure.inputLimit)
        assertSame(event, failure.event)
        assertPlan(event.code, event.rawMessage ?: event.message, event.retryable, kind.name, limit)
    }

    @Test
    fun `ffi compaction plan classifies every status keyword and priority`() {
        // 401/402/403/404 → PERMANENT; wins over retryable/input-limit/overloaded.
        for (code in listOf(401, 402, 403, 404)) {
            assertPlan(code, "ignored", true, "PERMANENT")
            assertPlan(code, "context length exceeded overloaded", true, "PERMANENT")
        }
        // 413 → INPUT_LIMIT; 429 and 5xx → TRANSIENT.
        assertPlan(413, "payload too large", false, "INPUT_LIMIT")
        assertPlan(413, "request rejected", false, "INPUT_LIMIT")
        for (code in listOf(429, 500, 502, 503, 599)) {
            assertPlan(code, "busy", false, "TRANSIENT")
        }
        // Other statuses are PERMANENT unless retryable/overloaded/rate-limited.
        assertPlan(408, "timeout", false, "PERMANENT")
        assertPlan(408, "timeout", true, "TRANSIENT")
        assertPlan(400, "bad request", false, "PERMANENT")
        assertPlan(400, "bad request", true, "TRANSIENT")
        assertPlan(418, "teapot", false, "PERMANENT")
        assertPlan(600, "odd", false, "PERMANENT")
        assertPlan(null, "some odd error", false, "PERMANENT")
        assertPlan(null, "some odd error", true, "TRANSIENT")
        assertPlan(null, "overloaded_error", false, "TRANSIENT")
        assertPlan(null, "Overloaded", false, "TRANSIENT")
        assertPlan(400, "everything is overloaded", false, "TRANSIENT")
        assertPlan(null, "rate_limit_error", false, "TRANSIENT")
        assertPlan(400, "Too many requests", false, "TRANSIENT")

        // Permanent provider hints win over retryable.
        for (raw in listOf(
            "Authentication Fails (governor)",
            "insufficient_quota",
            "余额不足",
            "model_not_found",
            "No available channel for model x",
        )) {
            assertPlan(null, raw, true, "PERMANENT")
            assertPlan(400, raw, true, "PERMANENT")
            assertFailure(
                StreamEvent.Error("localized", rawMessage = raw, retryable = true),
                CompactionFailureKind.PERMANENT,
            )
        }
        // Input hints win over 429/5xx/retryable; permanent code/hint wins over them.
        assertPlan(500, "context length exceeded", false, "INPUT_LIMIT")
        assertPlan(429, "payload too large", false, "INPUT_LIMIT")
        assertPlan(503, "prompt is too long: 150000 tokens", false, "INPUT_LIMIT")
        assertPlan(401, "context length exceeded", false, "PERMANENT")
        assertPlan(403, "payload too large", false, "PERMANENT")
        assertPlan(429, "insufficient quota", false, "PERMANENT")
        assertPlan(413, "insufficient quota", false, "PERMANENT")

        // Legacy quirk kept: invalid-key wording is not a permanent hint by
        // itself; retryable non-401/403/408/429 status → TRANSIENT, else PERMANENT.
        assertPlan(400, "invalid api key", false, "PERMANENT")
        assertPlan(400, "invalid api key", true, "TRANSIENT")
        assertPlan(null, "invalid api key", false, "PERMANENT")
        assertPlan(null, "invalid api key", true, "TRANSIENT")
        assertPlan(429, "invalid api key", false, "TRANSIENT")
        assertPlan(500, "invalid api key", false, "TRANSIENT")

        // Wrapper agrees with the FFI plan and keeps the original event.
        assertFailure(StreamEvent.Error("translated", 401), CompactionFailureKind.PERMANENT)
        assertFailure(StreamEvent.Error("translated", 413), CompactionFailureKind.INPUT_LIMIT)
        assertFailure(StreamEvent.Error("translated", 503), CompactionFailureKind.TRANSIENT)
        assertFailure(StreamEvent.Error("busy", 429), CompactionFailureKind.TRANSIENT)
        assertFailure(
            StreamEvent.Error("context length exceeded"),
            CompactionFailureKind.INPUT_LIMIT,
        )
        assertFailure(
            StreamEvent.Error("overloaded_error"),
            CompactionFailureKind.TRANSIENT,
        )
        assertFailure(
            StreamEvent.Error("disconnected", retryable = true),
            CompactionFailureKind.TRANSIENT,
        )
        assertFailure(StreamEvent.Error("forbidden", 403), CompactionFailureKind.PERMANENT)
        assertFailure(StreamEvent.Error("unknown model", 404), CompactionFailureKind.PERMANENT)
        assertFailure(StreamEvent.Error("invalid api key"), CompactionFailureKind.PERMANENT)
    }

    @Test
    fun `ffi compaction limit extraction covers old vectors and boundaries`() {
        // Existing vectors through both the plan and the wrapper.
        assertFailure(
            StreamEvent.Error(
                "translated and abbreviated", 400,
                rawMessage = "user input too long, 32942 tokens exceeds max 32768 tokens",
            ),
            CompactionFailureKind.INPUT_LIMIT, 32768,
        )
        assertPlan(
            400, "user input too long, 270000 tokens exceeds max 150000 tokens", false,
            "INPUT_LIMIT", 150_000,
        )
        assertPlan(null, "maximum context length is 32,768 tokens", false, "INPUT_LIMIT", 32768)
        assertPlan(null, "context length exceeded", false, "INPUT_LIMIT")
        assertFailure(StreamEvent.Error("payload too large", 413), CompactionFailureKind.INPUT_LIMIT)

        // 413 forces INPUT_LIMIT so the limit rules are exercised alone.
        val cases: List<Pair<String, Int?>> = listOf(
            "max 4096 tokens" to 4096,
            "maximum 4096 tokens" to 4096,
            "max context length 4096 tokens" to 4096,
            "maximum context length is 32,768 tokens" to 32768,
            "max is 4096 tokens" to 4096,
            "limit is 4096 tokens" to 4096,
            "limit: 4096 tokens" to 4096,
            "limit=4096tokens" to 4096,
            "MAX 4096 TOKENS" to 4096,
            "max 1,000,000 tokens" to 1_000_000,
            "max 0032768 tokens" to 32768,
            "8192 maximum" to 8192,
            "8192 token maximum" to 8192,
            "32,768 token maximum" to 32768,
            "max 8192 tokens; 32768 token maximum" to 8192,
            "max 0 tokens; 4096 token maximum" to 4096,
            "max 0 tokens; max 4096 tokens" to null,
            "0 token maximum; 4096 token maximum" to null,
            "max 99999999999 tokens; 4096 token maximum" to 4096,
            "max 2147483647 tokens" to Int.MAX_VALUE,
            "max 2147483648 tokens" to null,
            "8192 tokens maximum" to null, // legacy regex: plural "tokens maximum" is not accepted
            "max 4096 token" to null,
            "max 4096\u00A0tokens" to null, // Java \s is ASCII whitespace (NBSP is not)
            "max 4096 token\u017F" to 4096, // Unicode case folding (long s)
            "无数字" to null,
            "" to null,
        )
        for ((raw, limit) in cases) {
            assertPlan(413, raw, false, "INPUT_LIMIT", limit)
            assertFailure(
                StreamEvent.Error("localized", 413, rawMessage = raw),
                CompactionFailureKind.INPUT_LIMIT, limit,
            )
        }

        // Limits are extracted only for INPUT_LIMIT; other kinds omit inputLimit.
        assertPlan(401, "max 4096 tokens", false, "PERMANENT")
        assertPlan(503, "max 4096 tokens", false, "TRANSIENT")
        assertPlan(400, "max 4096 tokens", false, "PERMANENT")
        assertPlan(null, "overloaded, max 4096 tokens", false, "TRANSIENT")
        for (event in listOf(
            StreamEvent.Error("x", 401, rawMessage = "max 4096 tokens"),
            StreamEvent.Error("x", 503, rawMessage = "max 4096 tokens"),
            StreamEvent.Error("overloaded, max 4096 tokens"),
        )) {
            val failure = compactionFailure(event)
            assertNull("inputLimit must be absent for ${failure.kind}", failure.inputLimit)
            assertNull(plan(event.code, event.rawMessage ?: event.message, event.retryable)["inputLimit"])
        }

        // Missing raw message.
        assertPlan(413, null, false, "INPUT_LIMIT")
        assertPlan(null, null, false, "PERMANENT")
        assertPlan(null, null, true, "TRANSIENT")
    }
}
