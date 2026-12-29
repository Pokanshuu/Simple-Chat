package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import com.simplechat.app.net.Citation
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.StreamEvent
import com.simplechat.core.ConversationRuntime
import com.simplechat.core.MessageDelta
import com.simplechat.core.MessageRole as RuntimeRole
import com.simplechat.core.MessageSnapshot
import com.simplechat.core.MessageStatus as RuntimeMessageStatus
import com.simplechat.core.RuntimeEvent
import com.simplechat.core.StateSlice
import com.simplechat.core.StreamDelta
import com.simplechat.core.TurnOutcome
import com.simplechat.core.TurnRequest
import com.simplechat.core.TurnSeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1-2b contract for the streaming display path formerly covered by
 * `ReplyAccumulatorTest` / `ReplyAccumulatorFacadeTest` / `ChatMessagesStateControllerTest`.
 *
 * The rules (block accumulation, citation de-duplication, thinking timing,
 * continuation seed, checkpoint) now live in Rust `ConversationRuntime` and are
 * covered by its Rust unit tests. These JVM tests pin the Kotlin side:
 * - `StreamEvent` → typed `StreamDelta` mapping (the only JSON is the persisted
 *   reply-blocks blob / the single `BlockStart` block payload);
 * - `MessageDelta` → in-place display append, `MessageCommitted` → full replace;
 * - `Resync` reporting + window merge preserving local-only fields;
 * - continuation seed / reset display rewind;
 * - dangling `STREAMING` row recovery through `load(turn=Cancelling)` →
 *   `finishTurn(Cancelled)`.
 */
class ConversationStreamProjectionTest {

    private fun drain(
        runtime: ConversationRuntime,
        projector: ConversationDisplayProjector,
        cursor: Long,
    ): Pair<Long, List<RuntimeEvent>> {
        var current = cursor
        val seen = mutableListOf<RuntimeEvent>()
        while (true) {
            val batch = runtime.pollEvents(current, 100)
            if (batch.events.isEmpty()) {
                current = batch.nextCursor
                break
            }
            batch.events.forEach { event ->
                seen += event
                projector.apply(event)
            }
            current = batch.nextCursor
        }
        return current to seen
    }

    private fun pushEvents(
        runtime: ConversationRuntime,
        turnId: String,
        seq: Long,
        events: List<StreamEvent>,
        now: Long = 1_000,
    ): Long {
        val deltas = events.mapNotNull { it.toStreamDelta() }
        val ack = runtime.pushStream(turnId, seq, now, deltas)
        assertFalse("pushStream must be accepted", ack.ignored)
        return ack.nextSeq
    }

    private fun assistant(id: String = "a1", content: String = "", status: MessageStatus = MessageStatus.STREAMING): UiMessage =
        UiMessage(id = id, role = MessageRole.ASSISTANT, content = content, status = status, createdAt = 10)

    @Test
    fun `stream events map to typed deltas and json is limited to block payloads`() {
        val blockText = StreamEvent.TextDelta(2, "hi").toStreamDelta() as StreamDelta.BlockText
        assertEquals(2u, blockText.index)
        assertEquals("hi", blockText.text)

        val start = StreamEvent.BlockStart(
            0,
            ReplyBlock.Text("seed", listOf(Citation("https://e.example", "E", "seed"))),
        ).toStreamDelta() as StreamDelta.BlockStart
        assertEquals(0u, start.index)
        assertTrue(start.blockJson.contains("\"type\":\"text\""))
        val decoded = ConversationStreamJson.decodeFromString(ReplyBlock.serializer(), start.blockJson) as ReplyBlock.Text
        assertEquals("seed", decoded.text)

        val citation = StreamEvent.CitationDelta(0, Citation("https://e.example", "E", "ctx")).toStreamDelta() as StreamDelta.Citation
        assertEquals("https://e.example", citation.url)
        assertEquals("E", citation.title)
        assertEquals("ctx", citation.citedText)

        val usage = StreamEvent.Usage(10, 5, 2).toStreamDelta() as StreamDelta.Usage
        assertEquals(10L, usage.promptTokens)
        assertEquals(5L, usage.completionTokens)
        assertEquals(2L, usage.cacheHitTokens)

        assertEquals(StreamDelta.Title("t"), StreamEvent.Title("t").toStreamDelta())
        assertEquals(StreamDelta.Stopped(null), StreamEvent.Stopped(null).toStreamDelta())
        assertEquals(StreamDelta.Stopped("end_turn"), StreamEvent.Stopped("end_turn").toStreamDelta())
        assertEquals(StreamDelta.Text("c"), StreamEvent.Content("c").toStreamDelta())
        assertEquals(StreamDelta.Reasoning("r"), StreamEvent.Reasoning("r").toStreamDelta())
        assertEquals(
            StreamDelta.ToolCallDelta(1u, "id", "fn", "{"),
            StreamEvent.ToolCallDelta(1, "id", "fn", "{").toStreamDelta(),
        )
        assertEquals(StreamDelta.Signature(1u, "sig"), StreamEvent.SignatureDelta(1, "sig").toStreamDelta())
        assertEquals(StreamDelta.BlockStop(1u), StreamEvent.BlockStop(1).toStreamDelta())
        assertNull(StreamEvent.Done.toStreamDelta())
        assertNull(StreamEvent.Error("boom").toStreamDelta())
    }

    @Test
    fun `block deltas append in place and only begin and finish emit full snapshots`() {
        val mirror = ConversationMirror()
        val projector = ConversationDisplayProjector(mirror)
        val runtime = ConversationRuntime()
        try {
            runtime.createConversation("c1", "Chat", 1)
            mirror.append(UiMessage(id = "u1", role = MessageRole.USER, content = "question"))
            mirror.append(assistant())
            runtime.load(runtimeCheckpoint("c1", "Chat", mirror.messages.filter { it.id != "a1" }))
            runtime.beginTurn(TurnRequest("t1", "c1", "a1", null, null, 1_000))
            var cursor = 0L
            val begin = drain(runtime, projector, cursor)
            cursor = begin.first
            assertEquals(1, begin.second.count { it is RuntimeEvent.MessageCommitted })
            assertEquals(0, begin.second.count { it is RuntimeEvent.MessageDelta })

            var seq = pushEvents(
                runtime,
                "t1",
                1,
                listOf(
                    StreamEvent.BlockStart(0, ReplyBlock.Thinking("", startedAt = 1_000L)),
                    StreamEvent.ThinkingDelta(0, "think"),
                    StreamEvent.SignatureDelta(0, "sig"),
                    StreamEvent.BlockStop(0),
                ),
                now = 1_000,
            )
            seq = pushEvents(
                runtime,
                "t1",
                seq,
                listOf(
                    StreamEvent.BlockStart(1, ReplyBlock.Text("")),
                    StreamEvent.TextDelta(1, "Hel"),
                    StreamEvent.TextDelta(1, "lo"),
                    StreamEvent.CitationDelta(1, Citation("https://e.example", "E", "Hello")),
                    StreamEvent.BlockStop(1),
                    StreamEvent.Usage(10, 5, 2),
                    StreamEvent.Stopped("end_turn"),
                    StreamEvent.Title("Title"),
                ),
                now = 1_500,
            )
            assertEquals(13L, seq)
            val streamed = drain(runtime, projector, cursor)
            cursor = streamed.first
            assertEquals(
                "deltas must not produce a full message snapshot",
                0,
                streamed.second.count { it is RuntimeEvent.MessageCommitted },
            )
            assertEquals(10, streamed.second.count { it is RuntimeEvent.MessageDelta })

            val live = mirror.messages.last()
            assertEquals("Hello", live.content)
            assertEquals("think", live.reasoning)
            assertEquals(MessageStatus.STREAMING, live.status)
            assertEquals(2, live.timeline.size)
            val thinking = live.timeline[0] as ReplyBlock.Thinking
            assertEquals("think", thinking.thinking)
            assertEquals("sig", thinking.signature)
            val text = live.timeline[1] as ReplyBlock.Text
            assertEquals("Hello", text.text)
            assertEquals(listOf("https://e.example"), text.citations.map { it.url })
            // Stop reason / usage are runtime metadata carried by the finish commit,
            // not by the incremental MessageDelta stream.
            assertNull(live.stopReason)

            val summary = runtime.finishTurn("t1", TurnOutcome.Completed, 2_000)
            val finished = drain(runtime, projector, cursor)
            val committed = finished.second.filterIsInstance<RuntimeEvent.MessageCommitted>()
            assertEquals(1, committed.size)
            assertEquals("Hello", committed[0].snapshot?.content)
            val done = mirror.messages.last()
            assertEquals(MessageStatus.DONE, done.status)
            assertEquals("Hello", done.content)
            assertEquals("think", done.reasoning)
            assertEquals(10, done.tokensIn)
            assertEquals(5, done.tokensOut)
            assertEquals(2, done.cacheHitTokens)
            assertEquals("end_turn", done.stopReason)
            assertEquals(2, done.timeline.size)
            assertEquals("Hello", summary.snapshot.content)
            // Full snapshots over the whole turn: begin placeholder + finish commit = 2.
            assertEquals(
                2,
                begin.second.count { it is RuntimeEvent.MessageCommitted } +
                    finished.second.count { it is RuntimeEvent.MessageCommitted },
            )
        } finally {
            runtime.close()
        }
    }

    @Test
    fun `plain channel deltas append text and reasoning and finish commits once`() {
        val mirror = ConversationMirror()
        val projector = ConversationDisplayProjector(mirror)
        val runtime = ConversationRuntime()
        try {
            runtime.createConversation("c1", "Chat", 1)
            mirror.append(assistant())
            runtime.load(runtimeCheckpoint("c1", "Chat", emptyList()))
            runtime.beginTurn(TurnRequest("t1", "c1", "a1", null, null, 1_000))
            var cursor = drain(runtime, projector, 0L).first
            val seq = pushEvents(
                runtime,
                "t1",
                1,
                listOf(
                    StreamEvent.Reasoning("thin"),
                    StreamEvent.Reasoning("k"),
                    StreamEvent.Content("Hel"),
                    StreamEvent.Content("lo"),
                ),
            )
            assertEquals(5L, seq)
            val streamed = drain(runtime, projector, cursor)
            cursor = streamed.first
            assertEquals(0, streamed.second.count { it is RuntimeEvent.MessageCommitted })
            val live = mirror.messages.last()
            assertEquals("Hello", live.content)
            assertEquals("think", live.reasoning)
            assertEquals(MessageStatus.STREAMING, live.status)
            assertTrue(live.timeline.isEmpty())

            val summary = runtime.finishTurn("t1", TurnOutcome.Completed, 2_000)
            val finished = drain(runtime, projector, cursor)
            assertEquals(1, finished.second.count { it is RuntimeEvent.MessageCommitted })
            val done = mirror.messages.last()
            assertEquals(MessageStatus.DONE, done.status)
            assertEquals("Hello", done.content)
            assertEquals("think", done.reasoning)
            assertEquals("Hello", summary.snapshot.content)
            // Plain-channel commit has no timeline JSON: no timeline is invented.
            assertTrue(done.timeline.isEmpty())
        } finally {
            runtime.close()
        }
    }

    @Test
    fun `continuation seed and reset rewind the display to the seeded baseline`() {
        val mirror = ConversationMirror()
        val projector = ConversationDisplayProjector(mirror)
        val runtime = ConversationRuntime()
        try {
            runtime.createConversation("c1", "Chat", 1)
            mirror.append(UiMessage(id = "u1", role = MessageRole.USER, content = "question"))
            mirror.append(assistant())
            runtime.load(runtimeCheckpoint("c1", "Chat", mirror.messages.filter { it.id != "a1" }))
            runtime.beginTurn(TurnRequest("t1", "c1", "a1", null, null, 1_000))
            var cursor = drain(runtime, projector, 0L).first
            var seq = pushEvents(
                runtime,
                "t1",
                1,
                listOf(
                    StreamEvent.BlockStart(0, ReplyBlock.Thinking("", startedAt = 1_000L)),
                    StreamEvent.ThinkingDelta(0, "think"),
                    StreamEvent.BlockStop(0),
                    StreamEvent.BlockStart(1, ReplyBlock.Text("")),
                    StreamEvent.TextDelta(1, "Hello"),
                    StreamEvent.BlockStop(1),
                ),
            )
            runtime.finishTurn("t1", TurnOutcome.Completed, 2_000)
            cursor = drain(runtime, projector, cursor).first
            val committed = mirror.messages.last()
            assertEquals("Hello", committed.content)
            assertEquals(2, committed.timeline.size)

            // Continuation: reload the committed path, resume from the existing row.
            runtime.load(runtimeCheckpoint("c1", "Chat", mirror.messages))
            cursor = 0L
            runtime.beginTurn(
                TurnRequest(
                    turnId = "t2",
                    conversationId = "c1",
                    messageId = "a1",
                    userMessage = null,
                    seed = TurnSeed(
                        content = committed.content,
                        reasoning = committed.reasoning.orEmpty(),
                        timelineJson = encodeReplyBlocks(committed.timeline),
                    ),
                    nowMillis = 3_000,
                ),
            )
            cursor = drain(runtime, projector, cursor).first
            assertEquals("continuation must not add a row", 2, mirror.messages.size)
            assertEquals(MessageStatus.STREAMING, mirror.messages.last().status)
            assertEquals("Hello", mirror.messages.last().content)
            assertEquals(2, mirror.messages.last().timeline.size)

            seq = pushEvents(
                runtime,
                "t2",
                1,
                listOf(
                    StreamEvent.BlockStart(0, ReplyBlock.Text("")),
                    StreamEvent.TextDelta(0, " more"),
                    StreamEvent.BlockStop(0),
                ),
                now = 3_100,
            )
            cursor = drain(runtime, projector, cursor).first
            assertEquals("Hello more", mirror.messages.last().content)

            // Reset rewinds content and timeline to the seeded baseline; seq restarts at 1.
            runtime.resetTurn("t2", 3_500)
            cursor = drain(runtime, projector, cursor).first
            val reset = mirror.messages.last()
            assertEquals("Hello", reset.content)
            assertEquals("think", reset.reasoning)
            assertEquals(2, reset.timeline.size)
            assertEquals(MessageStatus.STREAMING, reset.status)

            seq = pushEvents(
                runtime,
                "t2",
                1,
                listOf(
                    StreamEvent.BlockStart(0, ReplyBlock.Text("")),
                    StreamEvent.TextDelta(0, "!"),
                    StreamEvent.BlockStop(0),
                ),
                now = 4_000,
            )
            assertTrue(seq > 1)
            runtime.finishTurn("t2", TurnOutcome.Completed, 5_000)
            drain(runtime, projector, cursor)
            val finalRow = mirror.messages.last()
            assertEquals("Hello!", finalRow.content)
            assertEquals(3, finalRow.timeline.size)
            assertEquals("Hello!", finalRow.timeline.filterIsInstance<ReplyBlock.Text>().joinToString("") { it.text })
        } finally {
            runtime.close()
        }
    }

    @Test
    fun `commit without timeline keeps the locally built plain timeline`() {
        val mirror = ConversationMirror()
        val projector = ConversationDisplayProjector(mirror)
        mirror.append(
            assistant().copy(
                timeline = listOf(ReplyBlock.Thinking("local")),
                stopReason = "old",
            ),
        )
        val applied = projector.apply(
            RuntimeEvent.MessageCommitted(
                messageId = "a1",
                revision = 2,
                snapshot = MessageSnapshot(
                    id = "a1",
                    role = RuntimeRole.ASSISTANT,
                    content = "answer",
                    reasoning = "why",
                    status = RuntimeMessageStatus.DONE,
                    revision = 2,
                    createdAt = 10,
                    updatedAt = 20,
                    title = null,
                    stopReason = "stop",
                    errorMessage = null,
                    usage = null,
                    timelineJson = null,
                ),
            ),
        )
        assertFalse(applied)
        val merged = mirror.messages.single()
        assertEquals("answer", merged.content)
        assertEquals("why", merged.reasoning)
        assertEquals("stop", merged.stopReason)
        assertEquals(MessageStatus.DONE, merged.status)
        assertEquals(listOf(ReplyBlock.Thinking("local")), merged.timeline)
    }

    @Test
    fun `plain deltas grow the research timeline blocks in place`() {
        val mirror = ConversationMirror()
        val projector = ConversationDisplayProjector(mirror)
        val research = ReplyBlock.SearchResult("t1", "independent_web_search", results = emptyList())
        mirror.append(
            assistant(content = "ans").copy(
                reasoning = "why",
                timeline = listOf(research, ReplyBlock.Thinking("why"), ReplyBlock.Text("ans")),
            ),
        )
        projector.apply(RuntimeEvent.MessageDelta("a1", "t1", 5, MessageDelta.Text("wer")))
        var message = mirror.messages.single()
        assertEquals("answer", message.content)
        assertEquals(3, message.timeline.size)
        assertEquals("answer", (message.timeline.last() as ReplyBlock.Text).text)
        projector.apply(RuntimeEvent.MessageDelta("a1", "t1", 6, MessageDelta.Reasoning("!")))
        message = mirror.messages.single()
        assertEquals("why!", message.reasoning)
        assertEquals("why!", (message.timeline[1] as ReplyBlock.Thinking).thinking)
        assertEquals("answer", (message.timeline.last() as ReplyBlock.Text).text)
    }

    @Test
    fun `resync is reported and the canonical window merges only runtime fields`() {
        val mirror = ConversationMirror()
        val projector = ConversationDisplayProjector(mirror)
        val attachment = Attachment(kind = Attachment.Kind.TEXT, name = "a.txt", data = "hi")
        mirror.append(
            assistant(content = "local content").copy(
                attachments = listOf(attachment),
                model = "model-x",
                variantIndex = 1,
                variantCount = 2,
                ttftMs = 99,
            ),
        )
        assertTrue(projector.apply(RuntimeEvent.Resync(StateSlice.MESSAGES, 3)))
        projector.applyWindow(
            listOf(
                MessageSnapshot(
                    id = "a1",
                    role = RuntimeRole.ASSISTANT,
                    content = "canonical",
                    reasoning = "",
                    status = RuntimeMessageStatus.ERROR,
                    revision = 4,
                    createdAt = 10,
                    updatedAt = 30,
                    title = null,
                    stopReason = "max_tokens",
                    errorMessage = "boom",
                    usage = null,
                    timelineJson = """[{"type":"text","text":"canonical"}]""",
                ),
            ),
        )
        val merged = mirror.messages.single()
        assertEquals("canonical", merged.content)
        assertEquals("boom", merged.errorMessage)
        assertEquals(MessageStatus.ERROR, merged.status)
        assertEquals("max_tokens", merged.stopReason)
        assertEquals(1, merged.timeline.size)
        // Local-only display fields survive the resync.
        assertEquals(listOf(attachment), merged.attachments)
        assertEquals("model-x", merged.model)
        assertEquals(1, merged.variantIndex)
        assertEquals(2, merged.variantCount)
        assertEquals(99L, merged.ttftMs)
    }

    @Test
    fun `display rows map to runtime snapshots with timeline and usage`() {
        val message = UiMessage(
            id = "a1",
            role = MessageRole.ASSISTANT,
            content = "c",
            reasoning = "r",
            status = MessageStatus.STOPPED,
            errorMessage = "e",
            timeline = listOf(ReplyBlock.Text("c")),
            stopReason = "max_tokens",
            tokensIn = 10,
            tokensOut = 4,
            cacheHitTokens = 2,
            createdAt = 123,
        )
        val snapshot = message.toRuntimeSnapshot()
        assertEquals("a1", snapshot.id)
        assertEquals(RuntimeRole.ASSISTANT, snapshot.role)
        assertEquals(RuntimeMessageStatus.STOPPED, snapshot.status)
        assertEquals("c", snapshot.content)
        assertEquals("r", snapshot.reasoning)
        assertEquals("e", snapshot.errorMessage)
        assertEquals("max_tokens", snapshot.stopReason)
        assertEquals(10L, snapshot.usage?.promptTokens)
        assertEquals(4L, snapshot.usage?.completionTokens)
        assertEquals(2L, snapshot.usage?.cacheHitTokens)
        assertTrue(snapshot.timelineJson!!.contains("\"type\":\"text\""))
        assertEquals(123L, snapshot.createdAt)
    }

    @Test
    fun `dangling streaming row recovers through runtime as cancelled`() {
        val dangling = assistant(content = "partial").copy(
            reasoning = "why",
            status = MessageStatus.STREAMING,
            timeline = listOf(
                ReplyBlock.Thinking("why", startedAt = 1_000L, endedAt = 2_000L),
                ReplyBlock.Text("partial"),
            ),
            stopReason = "max_tokens",
            tokensIn = 7,
            tokensOut = 3,
            createdAt = 1_000,
        )
        val path = listOf(UiMessage(id = "u1", role = MessageRole.USER, content = "q"), dangling)
        val runtime = ConversationRuntime()
        try {
            val turn = dangling.toRecoveryTurnCheckpoint(9_000)
            runtime.load(runtimeCheckpoint("c1", "Chat", path, turn))
            val summary = runtime.finishTurn(turn.turnId, TurnOutcome.Cancelled, 9_000)
            assertEquals(RuntimeMessageStatus.STOPPED, summary.status)
            assertEquals("partial", summary.snapshot.content)
            assertEquals("why", summary.snapshot.reasoning)
            assertEquals("max_tokens", summary.snapshot.stopReason)
            assertEquals(7L, summary.snapshot.usage?.promptTokens)
            assertEquals(3L, summary.snapshot.usage?.completionTokens)
            val blocks = decodeReplyBlocks(summary.snapshot.timelineJson)
            assertEquals(2, blocks.size)
            assertEquals("partial", (blocks[1] as ReplyBlock.Text).text)
            // Recovery is idempotent: a late duplicate finish returns the same summary.
            assertEquals(summary, runtime.finishTurn(turn.turnId, TurnOutcome.Cancelled, 9_500))
            val recovered = dangling.mergedWith(summary.snapshot).copy(status = MessageStatus.STOPPED)
            assertEquals(MessageStatus.STOPPED, recovered.status)
            assertEquals("partial", recovered.content)
            assertEquals(2, recovered.timeline.size)
        } finally {
            runtime.close()
        }
    }

    @Test
    fun `plain dangling row recovers its content without a timeline`() {
        val dangling = assistant(content = "half written").copy(
            reasoning = "thought",
            status = MessageStatus.STREAMING,
            createdAt = 1_000,
        )
        val runtime = ConversationRuntime()
        try {
            val turn = dangling.toRecoveryTurnCheckpoint(9_000)
            runtime.load(
                runtimeCheckpoint(
                    "c1",
                    "Chat",
                    listOf(UiMessage(id = "u1", role = MessageRole.USER, content = "q"), dangling),
                    turn,
                ),
            )
            val summary = runtime.finishTurn(turn.turnId, TurnOutcome.Cancelled, 9_000)
            assertEquals(RuntimeMessageStatus.STOPPED, summary.status)
            assertEquals("half written", summary.snapshot.content)
            assertEquals("thought", summary.snapshot.reasoning)
            assertNull(summary.snapshot.timelineJson)
        } finally {
            runtime.close()
        }
    }

    @Test
    fun `dangling row with a text timeline and separate reasoning keeps both`() {
        val dangling = assistant(content = "partial").copy(
            reasoning = "why",
            status = MessageStatus.STREAMING,
            timeline = listOf(ReplyBlock.Text("partial")),
            createdAt = 1_000,
        )
        val runtime = ConversationRuntime()
        try {
            val turn = dangling.toRecoveryTurnCheckpoint(9_000)
            runtime.load(
                runtimeCheckpoint(
                    "c1",
                    "Chat",
                    listOf(UiMessage(id = "u1", role = MessageRole.USER, content = "q"), dangling),
                    turn,
                ),
            )
            val summary = runtime.finishTurn(turn.turnId, TurnOutcome.Cancelled, 9_000)
            assertEquals(RuntimeMessageStatus.STOPPED, summary.status)
            assertEquals("partial", summary.snapshot.content)
            assertEquals("why", summary.snapshot.reasoning)
            assertEquals(1, decodeReplyBlocks(summary.snapshot.timelineJson).size)
        } finally {
            runtime.close()
        }
    }
}
