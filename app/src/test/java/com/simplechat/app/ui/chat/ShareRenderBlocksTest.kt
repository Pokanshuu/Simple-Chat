package com.simplechat.app.ui.chat

import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.net.ReplyBlock
import com.simplechat.core.shareRenderPlan
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM FFI contract tests for share-image text planning and bounded
 * chunking (P2-1: Rust `p13_content::share_render`, FFI `shareRenderPlan` /
 * `shareSectionUsesMarkdown`).
 *
 * The 6 former Rust vectors are kept one-for-one through the unchanged
 * request-JSON → plan-JSON wire, followed by strict-decoding, Kotlin
 * whitespace-semantics, and `ShareRenderBridge.kt` wrapper coverage (the wrapper
 * signatures are unchanged: `shareImageText`, `boundedShareChunks`,
 * `shareRenderBlocks`, `shareSectionUsesMarkdown`).
 */
class ShareRenderBlocksTest {
    private fun planValue(request: JsonObject): JsonObject {
        val raw = checkNotNull(shareRenderPlan(request.toString())) { "valid render request: $request" }
        return apiProfileJson.parseToJsonElement(raw).jsonObject
    }

    private fun imageRequest(
        content: String = "Answer",
        assistant: Boolean = true,
        hideReasoning: Boolean = false,
        reasoning: String? = null,
        timeline: List<JsonElement>? = null,
    ): JsonObject = buildJsonObject {
        put("op", "imageText")
        put("content", content)
        put("assistant", assistant)
        put("hideReasoning", hideReasoning)
        if (reasoning != null) put("reasoning", reasoning)
        if (timeline != null) put("timeline", JsonArray(timeline))
    }

    private fun textBlock(text: String) = buildJsonObject {
        put("type", "text")
        put("text", text)
    }

    private fun thinkingBlock(thinking: String, signature: String? = null) = buildJsonObject {
        put("type", "thinking")
        put("thinking", thinking)
        if (signature != null) put("signature", signature)
    }

    private fun items(vararg pairs: Pair<String, Boolean>): JsonArray = buildJsonArray {
        pairs.forEach { (text, reasoning) ->
            add(
                buildJsonObject {
                    put("text", text)
                    put("reasoning", reasoning)
                },
            )
        }
    }

    private fun chunks(result: JsonObject): List<String> =
        result.getValue("chunks").jsonArray.map { it.jsonPrimitive.content }

    // ── Rust port: share_render_tests.rs (6 tests) ───────────────────────────

    @Test
    fun imageTextHidesReasoningByDefaultAndForNonAssistant() {
        val hidden = planValue(
            imageRequest(
                content = "Answer",
                assistant = true,
                hideReasoning = true,
                reasoning = "Legacy thought",
            ),
        )
        assertEquals(items("Answer" to false), hidden["items"])
        val user = planValue(
            imageRequest(
                content = "Answer",
                assistant = false,
                hideReasoning = false,
                reasoning = "Legacy thought",
            ),
        )
        assertEquals(items("Answer" to false), user["items"])
    }

    @Test
    fun imageTextFallsBackToLegacyReasoningOnlyWhenTimelineThinkingIsMissingOrBlank() {
        val legacy = imageRequest(reasoning = "Legacy thought")
        assertEquals(
            items("Legacy thought" to true, "Answer" to false),
            planValue(legacy)["items"],
        )
        val blankTimeline = imageRequest(
            reasoning = "Legacy thought",
            timeline = listOf(thinkingBlock(" "), textBlock("Answer")),
        )
        assertEquals(
            items("Legacy thought" to true, "Answer" to false),
            planValue(blankTimeline)["items"],
        )
        val timelineThought = imageRequest(
            reasoning = "Legacy thought",
            timeline = listOf(thinkingBlock("Timeline thought")),
        )
        assertEquals(
            items("Timeline thought" to true, "Answer" to false),
            planValue(timelineThought)["items"],
        )
    }

    @Test
    fun imageTextGroupsAdjacentThinkingAndTextTimelineBlocksInOrder() {
        val result = planValue(
            imageRequest(
                content = "BeforeAfter",
                assistant = true,
                hideReasoning = false,
                reasoning = "Ignored because timeline has thinking",
                timeline = listOf(
                    buildJsonObject {
                        put("type", "tool_use")
                        put("id", "t1")
                    },
                    textBlock("Before"),
                    thinkingBlock("First thought", signature = "PRIVATE"),
                    thinkingBlock("Second thought"),
                    textBlock(""),
                    textBlock("After"),
                ),
            ),
        )
        assertEquals(
            items(
                "Before" to false,
                "First thoughtSecond thought" to true,
                "After" to false,
            ),
            result["items"],
        )
        assertFalse(result.toString().contains("PRIVATE"))
    }

    @Test
    fun boundedChunksAreLosslessBoundedAndKeepSurrogatePairs() {
        val source = "abc😀中文".repeat(3_000)
        val result = planValue(
            buildJsonObject {
                put("op", "boundedChunks")
                put("text", source)
                put("limit", 100)
            },
        )
        val resultChunks = chunks(result)
        assertEquals(source, resultChunks.joinToString(""))
        assertTrue(
            resultChunks.all { chunk ->
                chunk.length <= 100 &&
                    !chunk.first().isLowSurrogate() &&
                    !chunk.last().isHighSurrogate()
            },
        )
        assertNull(
            shareRenderPlan(
                buildJsonObject {
                    put("op", "boundedChunks")
                    put("text", "x")
                    put("limit", 1)
                }.toString(),
            ),
        )
    }

    @Test
    fun boundedChunksPreferNewlinesAndRespectProtectedRanges() {
        val newline = planValue(
            buildJsonObject {
                put("op", "boundedChunks")
                put("text", "abcd\nefghij")
                put("limit", 6)
            },
        )
        assertEquals(listOf("abcd\n", "efghij"), chunks(newline))

        val protectedResult = planValue(
            buildJsonObject {
                put("op", "boundedChunks")
                put("text", "abcdefghij")
                put("limit", 6)
                put(
                    "protected",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("first", 4)
                                put("last", 7)
                            },
                        )
                    },
                )
            },
        )
        assertEquals(listOf("abcd", "efghij"), chunks(protectedResult))
    }

    @Test
    fun malformedRenderRequestsFailClosed() {
        assertNull(shareRenderPlan("not json"))
        assertNull(shareRenderPlan("""{"op":"unknown"}"""))
        assertNull(shareRenderPlan("""{"op":"boundedChunks","text":"x"}"""))
    }

    // ── Strict JSON decoding (beyond the Rust suite) ─────────────────────────

    @Test
    fun strictJsonDecodeRejectsQuotedNumbersBooleansNullsAndWrongShapes() {
        for (bad in listOf(
            "",
            "null",
            "[]",
            """["imageText","Answer"]""",
            """["boundedChunks","x",2]""",
            "42",
            "\"imageText\"",
            "{bad",
            """{"op":5}""",
            """{"op":true}""",
            """{"op":null}""",
            """{"op":["imageText"]}""",
            // Quoted/fractional/boolean numbers where i64/u64/bool is required.
            """{"op":"boundedChunks","text":"x","limit":"2"}""",
            """{"op":"boundedChunks","text":"x","limit":true}""",
            """{"op":"boundedChunks","text":"x","limit":2.0}""",
            """{"op":"boundedChunks","text":"x","limit":null}""",
            """{"op":"boundedChunks","text":"x","limit":{}}""",
            """{"op":"boundedChunks","text":"x","limit":[]}""",
            // Wrong string/bool types for imageText fields.
            """{"op":"imageText","content":5}""",
            """{"op":"imageText","content":null}""",
            """{"op":"imageText","content":"a","assistant":"true"}""",
            """{"op":"imageText","content":"a","assistant":1}""",
            """{"op":"imageText","content":"a","hideReasoning":"false"}""",
            """{"op":"imageText","content":"a","hideReasoning":null}""",
            """{"op":"imageText","content":"a","reasoning":5}""",
            """{"op":"imageText","content":"a","timeline":{}}""",
            """{"op":"imageText","content":"a","timeline":null}""",
            """{"op":"imageText","content":"a","timeline":"x"}""",
            // Protected ranges are Vec<ProtectedRange>: null/wrong element types
            // are errors, but a missing first/last defaults to 0.
            """{"op":"boundedChunks","text":"x","limit":2,"protected":null}""",
            """{"op":"boundedChunks","text":"x","limit":2,"protected":"x"}""",
            """{"op":"boundedChunks","text":"x","limit":2,"protected":[1]}""",
            """{"op":"boundedChunks","text":"x","limit":2,"protected":[null]}""",
            """{"op":"boundedChunks","text":"x","limit":2,"protected":[{"first":"0","last":1}]}""",
            """{"op":"boundedChunks","text":"x","limit":2,"protected":[{"first":0,"last":1.5}]}""",
            """{"op":"boundedChunks","text":"x","limit":2,"protected":[{"first":0,"last":true}]}""",
            // Text is Option<String>: wrong type rejected, null/missing allowed.
            """{"op":"boundedChunks","text":5,"limit":2}""",
            """{"op":"boundedChunks","text":true,"limit":2}""",
        )) {
            assertNull("bad render request accepted: $bad", shareRenderPlan(bad))
        }
        // Missing op / unknown op fail closed; a valid request with unknown extra
        // fields is ignored and still plans.
        assertNull(shareRenderPlan("{}"))
        assertEquals(
            emptyList<String>(),
            chunks(planValue(buildJsonObject {
                put("op", "boundedChunks")
                put("text", JsonNull)
                put("limit", 2)
            })),
        )
        assertEquals(
            items("" to false),
            planValue(buildJsonObject { put("op", "imageText") })["items"],
        )
        assertEquals(
            items("Answer" to false),
            planValue(
                buildJsonObject {
                    put("op", "imageText")
                    put("content", "Answer")
                    put("futureField", buildJsonObject { put("nested", true) })
                },
            )["items"],
        )
    }

    @Test
    fun chunkerBoundariesNewlinesProtectedRangesAndEmptyText() {
        // Empty/absent text yields no chunks; missing limit fails closed.
        assertEquals(emptyList<String>(), chunks(planValue(chunkRequest("", 10))))
        assertNull(shareRenderPlan("""{"op":"boundedChunks"}"""))
        assertNull(shareRenderPlan("""{"op":"boundedChunks","text":"x","limit":0}"""))
        assertNull(shareRenderPlan("""{"op":"boundedChunks","text":"x","limit":-5}"""))
        // Missing optional `text` behaves like "".
        assertEquals(emptyList<String>(), chunks(planValue(buildJsonObject {
            put("op", "boundedChunks")
            put("limit", 10)
        })))

        // Newline only wins when it is past the window midpoint: a cut at 6 on
        // "abc\ndefghij" has the newline exactly at start + limit/2 (3) -> not preferred.
        assertEquals(
            listOf("abc\nde", "fghij"),
            chunks(planValue(chunkRequest("abc\ndefghij", 6))),
        )
        // A newline in the second half is preferred.
        assertEquals(
            listOf("abcd\n", "efghij"),
            chunks(planValue(chunkRequest("abcd\nefghij", 6))),
        )
        // A range already started before the window moves the cut past it.
        assertEquals(
            listOf("abcdef", "ghij"),
            chunks(
                planValue(
                    chunkRequest("abcdefghij", 4, protectedRanges = listOf(0 to 5)),
                ),
            ),
        )
        // A range fully inside the window moves the cut before it.
        assertEquals(
            listOf("abcd", "efghij"),
            chunks(
                planValue(
                    chunkRequest("abcdefghij", 6, protectedRanges = listOf(4 to 7)),
                ),
            ),
        )
        // Missing first/last in a protected range defaults to 0.
        assertEquals(
            listOf("abcdef", "ghij"),
            chunks(
                planValue(
                    buildJsonObject {
                        put("op", "boundedChunks")
                        put("text", "abcdefghij")
                        put("limit", 4)
                        put(
                            "protected",
                            buildJsonArray { add(buildJsonObject { put("last", 5) }) },
                        )
                    },
                ),
            ),
        )

        // Surrogate pair straddling the window end is moved to the next chunk.
        assertEquals(
            listOf("a", "😀", "b"),
            chunks(planValue(chunkRequest("a😀b", 2))),
        )
        // All content preserved for a long mixed string with emoji/CJK.
        val mixed = "line\nabc😀中文\n".repeat(500)
        val mixedChunks = chunks(planValue(chunkRequest(mixed, 50)))
        assertEquals(mixed, mixedChunks.joinToString(""))
        assertTrue(mixedChunks.all { it.length <= 50 && !it.last().isHighSurrogate() && !it.first().isLowSurrogate() })
    }

    @Test
    fun imageTextBlankChecksKeepKotlinWhitespaceSemanticsThroughFfi() {
        // Kotlin `trim()` treats Unicode space separators (NBSP/U+2007) and
        // Java whitespace U+001C as blank, but U+0085 is not Kotlin whitespace.
        for (blank in listOf("\u00A0", "\u2007", "\u202F", "\u001C", " \t\n")) {
            assertEquals(
                "blank=$blank",
                items("Answer" to false),
                planValue(imageRequest(reasoning = blank))["items"],
            )
        }
        assertEquals(
            items("\u0085" to true, "Answer" to false),
            planValue(imageRequest(reasoning = "\u0085"))["items"],
        )
        // NBSP-only timeline thinking is blank → legacy fallback wins.
        assertEquals(
            items("Legacy" to true, "Answer" to false),
            planValue(
                imageRequest(
                    reasoning = "Legacy",
                    timeline = listOf(thinkingBlock("\u00A0"), textBlock("Answer")),
                ),
            )["items"],
        )
    }

    @Test
    fun protectedRangesPastTextEndClampAndKeepChunksLossless() {
        // Range running past the text end is clamped to the text length.
        assertEquals(
            listOf("abcdefghijklmnopqrst"),
            chunks(
                planValue(
                    buildJsonObject {
                        put("op", "boundedChunks")
                        put("text", "abcdefghijklmnopqrst")
                        put("limit", 8)
                        put("protected", buildJsonArray {
                            add(buildJsonObject { put("first", 0); put("last", 100) })
                        })
                    },
                ),
            ),
        )
        // Pathological `last = Long.MAX_VALUE` falls back without splitting the
        // surrogate pair (Kotlin fallback could emit a lone surrogate here;
        // Rust stays lossless).
        val result = chunks(
            planValue(
                buildJsonObject {
                    put("op", "boundedChunks")
                    put("text", "a😀b")
                    put("limit", 2)
                    put("protected", buildJsonArray {
                        add(buildJsonObject { put("first", 0); put("last", Long.MAX_VALUE) })
                    })
                },
            ),
        )
        assertEquals(listOf("a", "😀", "b"), result)
        assertEquals("a😀b", result.joinToString(""))
    }

    private fun chunkRequest(
        text: String,
        limit: Int,
        protectedRanges: List<Pair<Int, Int>> = emptyList(),
    ): JsonObject = buildJsonObject {
        put("op", "boundedChunks")
        put("text", text)
        put("limit", limit)
        put(
            "protected",
            buildJsonArray {
                protectedRanges.forEach { (first, last) ->
                    add(
                        buildJsonObject {
                            put("first", first)
                            put("last", last)
                        },
                    )
                }
            },
        )
    }

    // ── ShareRenderBlocks.kt wrapper (unchanged signature) ───────────────────

    @Test
    fun wrapperShareImageTextUsesOneReasoningSourceAndKeepsMetadataPrivate() {
        val reply = UiMessage("a", MessageRole.ASSISTANT, "BeforeAfter").copy(
            reasoning = "First thoughtSecond thought",
            timeline = listOf(
                ReplyBlock.Text("Before"),
                ReplyBlock.Thinking("First thought", signature = "PRIVATE_SIGNATURE"),
                ReplyBlock.Thinking("Second thought"),
                ReplyBlock.Text("After", citations = emptyList()),
            ),
        )
        // Reasoning hidden by default.
        assertEquals(listOf(ShareImageText("BeforeAfter")), shareImageText(reply))
        // Timeline thinking + text grouped in order; signature never leaks.
        assertEquals(
            listOf(
                ShareImageText("Before"),
                ShareImageText("First thoughtSecond thought", reasoning = true),
                ShareImageText("After"),
            ),
            shareImageText(reply, hideReasoning = false),
        )

        // Legacy fallback only when timeline thinking is missing or blank.
        val legacy = UiMessage("a", MessageRole.ASSISTANT, "Answer").copy(reasoning = "Legacy thought")
        val expected = listOf(ShareImageText("Legacy thought", reasoning = true), ShareImageText("Answer"))
        assertEquals(expected, shareImageText(legacy, hideReasoning = false))
        assertEquals(
            expected,
            shareImageText(
                legacy.copy(timeline = listOf(ReplyBlock.Thinking(" "), ReplyBlock.Text("Answer"))),
                hideReasoning = false,
            ),
        )
        assertEquals(
            listOf(ShareImageText("Timeline thought", reasoning = true), ShareImageText("Answer")),
            shareImageText(
                legacy.copy(timeline = listOf(ReplyBlock.Thinking("Timeline thought"))),
                hideReasoning = false,
            ),
        )
        assertEquals(listOf(ShareImageText("Answer")), shareImageText(legacy.copy(reasoning = " "), hideReasoning = false))
        assertEquals(
            listOf(ShareImageText("Answer")),
            shareImageText(legacy.copy(role = MessageRole.USER), hideReasoning = false),
        )
    }

    @Test
    fun wrapperBoundedShareChunksKeepsLosslessChunksAndProtectedRanges() {
        val source = "abc😀中文".repeat(3_000)
        val chunks = boundedShareChunks(source, 100)
        assertEquals(source, chunks.joinToString(""))
        assertTrue(chunks.all { it.length <= 100 && !it.last().isHighSurrogate() && !it.first().isLowSurrogate() })

        // Default limit (6000) chunks a long body without dropping content.
        val long = "中文😀\n".repeat(5_000)
        val defaultChunks = boundedShareChunks(long)
        assertEquals(long, defaultChunks.joinToString(""))
        assertTrue(defaultChunks.all { it.length <= 6000 })

        // Protected ranges are forwarded to the pure chunker.
        assertEquals(
            listOf("abcd", "efghij"),
            boundedShareChunks("abcdefghij", 6, listOf(4..7)),
        )
        // The wrapper keeps its `require(limit >= 2)` guard.
        assertThrows(IllegalArgumentException::class.java) { boundedShareChunks("abc", 1) }

        // `shareRenderBlocks` routes non-markdown text through the same chunker.
        val blocks = shareRenderBlocks(long, markdown = false)
        assertEquals(long, blocks.joinToString("") { (it as ShareRenderBlock.Text).source })
        assertTrue(blocks.all { it is ShareRenderBlock.Text && !it.markdown })
    }
}
