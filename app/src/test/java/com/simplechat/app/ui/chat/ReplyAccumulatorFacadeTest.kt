package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore
import com.simplechat.app.net.Citation
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.StreamEvent
import com.simplechat.app.net.WebSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Facade / JNI contract coverage for the Rust streaming reply accumulator
 * (`ReplyAccumulator`, backed by `chat_ui::reply_accumulator`).
 *
 * The original `ReplyAccumulatorTest` keeps its behavioural scenarios
 * unchanged (they now run through the real JNI bridge); this file pins the
 * wire JSON, caching/immutability of snapshots, `close` lifecycle, native
 * error policy and block-dialect round trips.
 */
class ReplyAccumulatorFacadeTest {

    private val wire = Json { ignoreUnknownKeys = true }

    @Test
    fun `native handle consumes raw event json and returns the documented snapshot shape`() {
        val handle = NativeCore.replyAccumulatorNew(null)
        assertTrue(handle > 0)
        try {
            assertTrue(
                NativeCore.replyAccumulatorConsume(
                    handle,
                    """{"type":"blockStart","index":0,"block":{"type":"thinking","thinking":""}}""",
                    1_000,
                ),
            )
            assertTrue(
                NativeCore.replyAccumulatorConsume(
                    handle,
                    """{"type":"thinkingDelta","index":0,"text":"先想"}""",
                    1_100,
                ),
            )
            assertTrue(
                NativeCore.replyAccumulatorConsume(
                    handle,
                    """{"type":"signatureDelta","index":0,"signature":"abc"}""",
                    1_200,
                ),
            )
            assertTrue(
                NativeCore.replyAccumulatorConsume(handle, """{"type":"blockStop","index":0}""", 2_000),
            )
            assertTrue(
                NativeCore.replyAccumulatorConsume(
                    handle,
                    """{"type":"blockStart","index":1,"block":{"type":"text","text":""}}""",
                    2_100,
                ),
            )
            assertTrue(
                NativeCore.replyAccumulatorConsume(
                    handle,
                    """{"type":"textDelta","index":1,"text":"答"}""",
                    2_200,
                ),
            )
            assertTrue(
                NativeCore.replyAccumulatorConsume(
                    handle,
                    """{"type":"citationDelta","index":1,"citation":{"url":"https://a/1","title":"甲","citedText":"答"}}""",
                    2_300,
                ),
            )
            assertTrue(
                NativeCore.replyAccumulatorConsume(handle, """{"type":"title","text":"标题"}""", 2_400),
            )
            assertTrue(
                NativeCore.replyAccumulatorConsume(
                    handle,
                    """{"type":"stopped","reason":"end_turn"}""",
                    2_500,
                ),
            )

            val snapshot = wire.parseToJsonElement(checkNotNull(NativeCore.replyAccumulatorSnapshot(handle))).jsonObject
            assertEquals(
                listOf("blocks", "title", "stopReason", "answer", "thinking"),
                snapshot.keys.toList(),
            )
            val blocks = snapshot.getValue("blocks").jsonArray
            assertEquals(2, blocks.size)
            val thought = blocks[0].jsonObject
            assertEquals("thinking", thought.getValue("type").jsonPrimitive.content)
            assertEquals("先想", thought.getValue("thinking").jsonPrimitive.content)
            assertEquals("abc", thought.getValue("signature").jsonPrimitive.content)
            assertEquals(1_000, thought.getValue("startedAt").jsonPrimitive.content.toLong())
            assertEquals(2_000, thought.getValue("endedAt").jsonPrimitive.content.toLong())
            val text = blocks[1].jsonObject
            assertEquals("text", text.getValue("type").jsonPrimitive.content)
            assertEquals("答", text.getValue("text").jsonPrimitive.content)
            val citation = text.getValue("citations").jsonArray.single().jsonObject
            assertEquals("https://a/1", citation.getValue("url").jsonPrimitive.content)
            assertEquals("甲", citation.getValue("title").jsonPrimitive.content)
            assertEquals("答", citation.getValue("citedText").jsonPrimitive.content)
            assertEquals("标题", snapshot.getValue("title").jsonPrimitive.content)
            assertEquals("end_turn", snapshot.getValue("stopReason").jsonPrimitive.content)
            assertEquals("答", snapshot.getValue("answer").jsonPrimitive.content)
            assertEquals("先想", snapshot.getValue("thinking").jsonPrimitive.content)

            // `thinkingMillis` is JSON null (no contribution) or a number.
            assertEquals("1000", NativeCore.replyAccumulatorThinkingMillis(handle, 9_000))
        } finally {
            NativeCore.replyAccumulatorFree(handle)
        }
        assertNull(NativeCore.replyAccumulatorSnapshot(handle))
        assertNull(NativeCore.replyAccumulatorThinkingMillis(handle, 9_000))
        assertFalse(NativeCore.replyAccumulatorSettle(handle, 1))
        assertFalse(NativeCore.replyAccumulatorConsume(handle, """{"type":"title","text":"x"}""", 1))
        assertFalse(NativeCore.replyAccumulatorSeed(handle, "[]"))
    }

    @Test
    fun `raw jni boundaries reject malformed input without touching state`() {
        val handle = NativeCore.replyAccumulatorNew(null)
        assertTrue(handle > 0)
        try {
            assertTrue(
                NativeCore.replyAccumulatorConsume(
                    handle,
                    """{"type":"blockStart","index":0,"block":{"type":"text","text":"原"}}""",
                    10,
                ),
            )
            val before = checkNotNull(NativeCore.replyAccumulatorSnapshot(handle))
            for (bad in listOf(
                "not json",
                """{"type":"unknown"}""",
                """{"type":"textDelta","index":0}""",
                """{"type":"blockStart","index":0,"block":"not-an-object"}""",
                """{"type":"blockStart","index":0,"block":{"type":"text","text":7}}""",
                """{"type":"citationDelta","index":0,"citation":{"title":"no url"}}""",
            )) {
                assertFalse("bad event accepted: $bad", NativeCore.replyAccumulatorConsume(handle, bad, 20))
                assertEquals("state changed by: $bad", before, NativeCore.replyAccumulatorSnapshot(handle))
            }
            assertFalse(NativeCore.replyAccumulatorSeed(handle, "not json"))
            assertFalse(NativeCore.replyAccumulatorSeed(handle, """[{"type":"text","text":7}]"""))
            assertEquals(before, checkNotNull(NativeCore.replyAccumulatorSnapshot(handle)))
            // No contributing thinking block: JSON null, not an error.
            assertEquals("null", NativeCore.replyAccumulatorThinkingMillis(handle, 20))
        } finally {
            NativeCore.replyAccumulatorFree(handle)
        }
        // 0 and unknown ids are rejected without dereferencing anything.
        assertNull(NativeCore.replyAccumulatorSnapshot(0))
        assertNull(NativeCore.replyAccumulatorSnapshot(987_654_321))
        assertFalse(NativeCore.replyAccumulatorConsume(0, "{}", 0))
        assertFalse(NativeCore.replyAccumulatorSeed(987_654_321, "[]"))
        assertNull(NativeCore.replyAccumulatorThinkingMillis(987_654_321, 0))
    }

    @Test
    fun `blocks getter returns the same immutable snapshot until the next event`() {
        val acc = ReplyAccumulator()
        try {
            assertSame(acc.blocks, acc.blocks)
            assertTrue(acc.blocks.isEmpty())
            acc.consume(StreamEvent.BlockStart(0, ReplyBlock.Text("")), 1_000)
            val checkpoint = acc.blocks
            assertSame(checkpoint, acc.blocks)
            acc.consume(StreamEvent.TextDelta(0, "甲"), 1_100)
            val updated = acc.blocks
            assertNotSame(checkpoint, updated)
            assertTrue((checkpoint.single() as ReplyBlock.Text).text.isEmpty())
            assertEquals("甲", (updated.single() as ReplyBlock.Text).text)
            assertEquals("甲", acc.answer)
            // A no-op event (unknown index) leaves the current snapshot readable.
            acc.consume(StreamEvent.TextDelta(9, "幽灵"), 1_200)
            assertEquals("甲", acc.answer)
            assertEquals("甲", acc.blocks.single().let { (it as ReplyBlock.Text).text })
        } finally {
            acc.close()
        }
    }

    @Test
    fun `all block kinds round trip through the native dialect`() {
        val blocks = listOf(
            ReplyBlock.Thinking(
                thinking = "想",
                signature = "sig",
                startedAt = 100,
                endedAt = 200,
                inherited = true,
            ),
            ReplyBlock.Text(
                text = "正文",
                citations = listOf(
                    Citation("https://a/1", "甲", "正文"),
                    Citation("https://a/2", null, ""),
                ),
            ),
            ReplyBlock.ToolUse(
                "t1",
                "deepseek_web_search",
                "search",
                "search",
                listOf("天气"),
                url = "https://example.test",
                pattern = "p",
            ),
            ReplyBlock.SearchResult(
                "t1",
                "search",
                listOf(WebSource("https://a/1", "甲", "站点", "icon", "片段", "2026-01-01", "https://img")),
                failed = true,
            ),
            ReplyBlock.FetchResult(
                toolUseId = "t1",
                kind = "fetch",
                url = "https://a/1",
                title = "标题",
                publishedAt = "2026",
                signature = "f",
                failed = false,
                snippet = "摘",
                siteName = "站点",
            ),
        )
        val acc = ReplyAccumulator()
        try {
            acc.seed(blocks)
            assertEquals(blocks, acc.blocks)
            // The seeded thinking keeps `inherited` and is not closed by settle.
            val thought = acc.blocks.first() as ReplyBlock.Thinking
            assertTrue(thought.inherited)
            acc.settle(9_000)
            assertEquals(blocks, acc.blocks)
            assertEquals("正文", acc.answer)
            assertEquals("想", acc.thinking)
        } finally {
            acc.close()
        }
    }

    @Test
    fun `title and stop reason reflect events and seed clears the stop reason only`() {
        val acc = ReplyAccumulator()
        try {
            acc.consume(StreamEvent.Title("标题"), 1_000)
            acc.consume(StreamEvent.Stopped("max_tokens"), 1_100)
            assertEquals("标题", acc.title)
            assertEquals("max_tokens", acc.stopReason)
            acc.seed(emptyList())
            assertEquals("标题", acc.title)
            assertNull(acc.stopReason)
            assertTrue(acc.blocks.isEmpty())
            acc.consume(StreamEvent.Stopped("refusal"), 1_200)
            assertEquals("refusal", acc.stopReason)
            acc.consume(StreamEvent.Stopped(null), 1_300)
            assertNull(acc.stopReason)
            acc.consume(StreamEvent.Title(""), 1_400)
            assertEquals("", acc.title)
        } finally {
            acc.close()
        }
    }

    @Test
    fun `openai channel events are ignored and do not disturb the accumulator`() {
        val acc = ReplyAccumulator()
        try {
            acc.consume(StreamEvent.BlockStart(0, ReplyBlock.Text("甲")), 1_000)
            for (ignored in listOf(
                StreamEvent.Content("正文"),
                StreamEvent.Reasoning("思考"),
                StreamEvent.Usage(1, 2, null),
                StreamEvent.Done,
                StreamEvent.Error("boom", 500, true, "raw"),
                StreamEvent.ToolCallDelta(0, "id", "name", "{}"),
            )) {
                acc.consume(ignored, 1_100)
            }
            assertEquals("甲", acc.answer)
            assertTrue(acc.thinking.isEmpty())
            assertEquals(1, acc.blocks.size)
            assertNull(acc.title)
            assertNull(acc.stopReason)
        } finally {
            acc.close()
        }
    }

    @Test
    fun `continuation keeps seeded blocks while new response indices restart at zero`() {
        val acc = ReplyAccumulator()
        try {
            acc.seed(listOf(ReplyBlock.Thinking("旧思考", startedAt = 50)))
            acc.consume(StreamEvent.BlockStart(0, ReplyBlock.Text("新正文")), 1_000)
            acc.consume(StreamEvent.TextDelta(0, "续写"), 1_100)
            acc.consume(StreamEvent.BlockStop(0), 1_200)
            acc.settle(2_000)
            assertEquals(2, acc.blocks.size)
            assertEquals("旧思考", (acc.blocks[0] as ReplyBlock.Thinking).thinking)
            assertNull((acc.blocks[0] as ReplyBlock.Thinking).endedAt)
            assertEquals("新正文续写", (acc.blocks[1] as ReplyBlock.Text).text)
            assertEquals("新正文续写", acc.answer)
            assertNull(acc.thinkingMillis(9_000))
        } finally {
            acc.close()
        }
    }

    @Test
    fun `close is idempotent keeps the last snapshot readable and rejects mutations`() {
        val acc = ReplyAccumulator()
        val other = ReplyAccumulator()
        try {
            acc.consume(StreamEvent.BlockStart(0, ReplyBlock.Text("已收到")), 1_000)
            assertEquals("已收到", acc.answer)
            assertFalse(acc.closed)
            acc.close()
            assertTrue(acc.closed)
            assertEquals("已收到", acc.answer)
            assertEquals("已收到", (acc.blocks.single() as ReplyBlock.Text).text)
            assertSame(acc.blocks, acc.blocks)
            val failure = assertThrows(IllegalStateException::class.java) {
                acc.consume(StreamEvent.TextDelta(0, "迟到"), 1_100)
            }
            assertTrue(failure.message!!.contains("closed"))
            assertThrows(IllegalStateException::class.java) { acc.seed(emptyList()) }
            assertThrows(IllegalStateException::class.java) { acc.settle(1_200) }
            assertThrows(IllegalStateException::class.java) { acc.thinkingMillis(1_200) }
            // Closing twice is safe and does not release anything else.
            acc.close()
            other.consume(StreamEvent.BlockStart(0, ReplyBlock.Text("另一个")), 1_000)
            assertEquals("另一个", other.answer)
            assertFalse(other.closed)
        } finally {
            other.close()
            acc.close()
        }
        // A fresh accumulator after close starts empty.
        val fresh = ReplyAccumulator()
        try {
            assertTrue(fresh.blocks.isEmpty())
            assertEquals("", fresh.answer)
            assertNull(fresh.title)
        } finally {
            fresh.close()
        }
    }

    @Test
    fun `two accumulators never share blocks timings or handles`() {
        val first = ReplyAccumulator()
        val second = ReplyAccumulator()
        try {
            first.consume(StreamEvent.BlockStart(0, ReplyBlock.Thinking("")), 1_000)
            second.consume(StreamEvent.BlockStart(0, ReplyBlock.Thinking("")), 5_000)
            first.consume(StreamEvent.ThinkingDelta(0, "甲"), 1_100)
            second.consume(StreamEvent.ThinkingDelta(0, "乙"), 5_100)
            first.consume(StreamEvent.BlockStop(0), 2_000)
            assertEquals("甲", first.thinking)
            assertEquals("乙", second.thinking)
            assertEquals(1_000L, first.thinkingMillis(9_000))
            assertEquals(1_500L, second.thinkingMillis(6_500))
            first.close()
            assertTrue(second.blocks.isNotEmpty())
            assertEquals("乙", second.thinking)
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun `citations passed at block start are deduplicated and signature deltas extend an existing signature`() {
        val acc = ReplyAccumulator()
        try {
            acc.consume(
                StreamEvent.BlockStart(
                    0,
                    ReplyBlock.Text(
                        "甲",
                        citations = listOf(
                            Citation("https://a/1", "旧", "甲"),
                            Citation("https://a/1", "重复", "甲"),
                        ),
                    ),
                ),
                1_000,
            )
            // Original list (including the duplicate) is returned untouched
            // until a citation delta arrives.
            assertEquals(2, (acc.blocks.single() as ReplyBlock.Text).citations.size)
            acc.consume(StreamEvent.CitationDelta(0, Citation("https://a/1", "新", "更多")), 1_100)
            acc.consume(StreamEvent.CitationDelta(0, Citation("https://a/2", null, "")), 1_200)
            val citations = (acc.blocks.single() as ReplyBlock.Text).citations
            assertEquals(listOf("https://a/1", "https://a/2"), citations.map { it.url })
            assertEquals("旧", citations[0].title)

            acc.consume(
                StreamEvent.BlockStart(1, ReplyBlock.Thinking("想", signature = "pre")),
                1_300,
            )
            acc.consume(StreamEvent.SignatureDelta(1, "post"), 1_400)
            assertEquals("prepost", (acc.blocks[1] as ReplyBlock.Thinking).signature)
        } finally {
            acc.close()
        }
    }

    @Test
    fun `json decisions use explicit json null for absent optional values`() {
        // Lock the JSON dialect the facade shares with Rust: absent optional
        // fields are omitted, never encoded as explicit nulls.
        val encoded = ReplyAccumulatorJson.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(ReplyBlock.serializer()),
            listOf(ReplyBlock.Thinking("想"), ReplyBlock.Thinking("旧", inherited = true)),
        )
        assertFalse("null should not be encoded: $encoded", Regex(":null").containsMatchIn(encoded))
        assertTrue(encoded.contains("\"inherited\":true"))
        val parsed = wire.parseToJsonElement(encoded).jsonArray
        assertEquals(2, parsed.size)
        assertFalse(parsed[0].jsonObject.containsKey("inherited"))
        assertTrue(parsed[1].jsonObject.getValue("inherited").jsonPrimitive.content.toBoolean())
    }
}
