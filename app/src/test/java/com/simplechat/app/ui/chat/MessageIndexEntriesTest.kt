package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract + real-JNI tests for the stateless message-index entry derivation
 * (`chat_ui::message_index::message_index_entries`, reached through
 * `NativeCore.messageIndexEntries`).
 *
 * The Rust crate owns the rules and unit-tests them exhaustively
 * (`crates/chat-ui/src/message_index.rs`); these tests lock the Kotlin
 * boundary: the camelCase wire JSON, the label-template probing through the
 * existing `MessageIndexLabels` lambda API, the exact full-entry round trip
 * through the real native library (USER-only, deletedNavigation, favourite
 * attribution, ordering, preview placeholders, trim / 240 UTF-16-unit cut),
 * the `{count}` / `{name}` placeholder contract (literal, non-recursive), and
 * the loud failure policy — no Kotlin fallback, no silent empty/degraded index.
 */
class MessageIndexEntriesTest {
    private val zhLabels = MessageIndexLabels(
        empty = { "（无内容）" },
        attachments = { count -> "（附件 $count）" },
        image = { "（图片）" },
        file = { name -> "（文件·$name）" },
    )

    private val enLabels = MessageIndexLabels(
        empty = { "(no content)" },
        attachments = { count -> "($count attachments)" },
        image = { "(image)" },
        file = { name -> "(file · $name)" },
    )

    private fun user(id: String = "u1", content: String = "", attachments: List<Attachment> = emptyList()) =
        UiMessage(id = id, role = MessageRole.USER, content = content, attachments = attachments)

    private fun assistant(id: String = "a1", content: String = "") =
        UiMessage(id = id, role = MessageRole.ASSISTANT, content = content)

    private fun image(name: String = "a.png") =
        Attachment(kind = Attachment.Kind.IMAGE, name = name, data = "AAAA")

    private fun file(name: String) =
        Attachment(kind = Attachment.Kind.TEXT, name = name, data = "正文")

    // ── Request DTO / wire contract (pure Kotlin, no native library) ─────────

    @Test
    fun requestJsonMatchesTheRustCamelCaseContract() {
        val messages = listOf(
            UiMessage(
                id = "u1",
                role = MessageRole.USER,
                content = " 第一问\n",
                attachments = listOf(image("a.png"), file("设定.md")),
            ),
            UiMessage("a1", MessageRole.ASSISTANT, "回答", deletedNavigation = true),
        )
        val json = MessageIndexJson.encodeToString(
            MessageIndexEntriesRequestDto.serializer(),
            messageIndexEntriesRequest(messages, zhLabels, linkedSetOf("a1", "ghost")),
        )
        // Field order and camelCase names mirror Rust `MessageIndexEntriesRequest`
        // / `IndexMessage` / `IndexAttachment` / `IndexLabels` / `IndexMessage`.
        // `content` is the full body; only `isImage` and `name` of each
        // attachment cross — the base64 image data and the text file body stay
        // in Kotlin. `labels.attachments` / `labels.file` are templates.
        assertEquals(
            """{"messages":[{"id":"u1","role":"USER","content":" 第一问\n","deletedNavigation":false,"attachments":[{"isImage":true,"name":"a.png"},{"isImage":false,"name":"设定.md"}]},{"id":"a1","role":"ASSISTANT","content":"回答","deletedNavigation":true,"attachments":[]}],"favoriteIds":["a1","ghost"],"labels":{"empty":"（无内容）","attachments":"（附件 {count}）","image":"（图片）","file":"（文件·{name}）"}}""",
            json,
        )
        assertFalse("attachment base64 data must not cross the bridge", json.contains("AAAA"))
        assertFalse("attachment text body must not cross the bridge", json.contains("正文"))
    }

    @Test
    fun labelTemplatesAreProbedThroughTheExistingLambdaApi() {
        val attachmentArgs = mutableListOf<Int>()
        val fileArgs = mutableListOf<String>()
        val labels = MessageIndexLabels(
            empty = { "empty" },
            attachments = { count ->
                attachmentArgs += count
                "共 $count 个（$count）"
            },
            image = { "image" },
            file = { name ->
                fileArgs += name
                "[$name] / $name"
            },
        )

        val dto = messageIndexLabelsDto(labels)

        // The count template is discovered by asking for Int.MIN_VALUE and
        // turning its decimal form back into {count}; the file template is
        // discovered by asking for the literal placeholder as the name.
        assertEquals(listOf(Int.MIN_VALUE), attachmentArgs)
        assertEquals(listOf("{name}"), fileArgs)
        assertEquals("empty", dto.empty)
        assertEquals("共 {count} 个（{count}）", dto.attachments)
        assertEquals("image", dto.image)
        assertEquals("[{name}] / {name}", dto.file)

        // A lambda that ignores its argument yields a final string with no
        // placeholder; Rust emits it verbatim, matching the old fixed label.
        val fixed = MessageIndexLabels(
            empty = { "nothing" },
            attachments = { "some attachments" },
            image = { "an image" },
            file = { "a file" },
        )
        val fixedDto = messageIndexLabelsDto(fixed)
        assertEquals("some attachments", fixedDto.attachments)
        assertEquals("a file", fixedDto.file)
    }

    // ── Real JNI round trip ──────────────────────────────────────────────────

    @Test
    fun realJniRoundTripDerivesFilteringAttributionAndPreviews() {
        val messages = listOf(
            assistant("a0", "leading answer"),
            user("u1", " 第一问 "),
            assistant("a1", "reply"),
            user("u2", "", listOf(image("a.png"), file("设定.md"))),
            user("u3", "", listOf(file("设定.md"))),
            user("u4", "", listOf(image("a.png"))),
            user("u5", "   "),
            UiMessage("hidden", MessageRole.USER, "hidden", deletedNavigation = true),
            assistant("a2", "after hidden"),
            user("u6", "last"),
        )

        val entries = buildMessageIndexEntries(messages, zhLabels, setOf("a1", "a2", "u6"))

        assertEquals(
            listOf(
                MessageIndexEntry("u1", 1, "第一问", true),
                MessageIndexEntry("u2", 3, "（附件 2）", false),
                MessageIndexEntry("u3", 4, "（文件·设定.md）", false),
                MessageIndexEntry("u4", 5, "（图片）", false),
                MessageIndexEntry("u5", 6, "（无内容）", false),
                MessageIndexEntry("u6", 9, "last", true),
            ),
            entries,
        )
        // `favoriteIds` is set membership: order of the set does not matter.
        assertEquals(
            entries,
            buildMessageIndexEntries(messages, zhLabels, linkedSetOf("u6", "a2", "a1")),
        )
    }

    @Test
    fun rawJniReturnsTheExactCamelCaseResponse() {
        val request = """{"messages":[{"id":"u1","role":"USER","content":"  第一问  ","deletedNavigation":false,"attachments":[]},{"id":"a1","role":"ASSISTANT","content":"reply","deletedNavigation":false,"attachments":[]},{"id":"u2","role":"USER","content":"","deletedNavigation":false,"attachments":[{"isImage":false,"name":"设定.md"}]}],"favoriteIds":["a1"],"labels":{"empty":"（无内容）","attachments":"（附件 {count}）","image":"（图片）","file":"（文件·{name}）"}}"""
        assertEquals(
            """{"entries":[{"id":"u1","index":0,"preview":"第一问","favorited":true},{"id":"u2","index":2,"preview":"（文件·设定.md）","favorited":false}]}""",
            NativeCore.messageIndexEntries(request),
        )
    }

    @Test
    fun rawJniTreatsUnknownRolesLikeAssistants() {
        // Only the exact "USER" opens a chapter; a lowercase "user" is ordinary
        // as an assistant-like row (its star before the first chapter is
        // ignored), and a starred "SYSTEM" reply in u1's section marks u1.
        val request = """{"messages":[{"id":"lower","role":"user","content":"lowercase","deletedNavigation":false,"attachments":[]},{"id":"u1","role":"USER","content":"real","deletedNavigation":false,"attachments":[]},{"id":"sys","role":"SYSTEM","content":"system","deletedNavigation":false,"attachments":[]}],"favoriteIds":["lower","sys"],"labels":{"empty":"E","attachments":"A {count}","image":"I","file":"F {name}"}}"""
        assertEquals(
            """{"entries":[{"id":"u1","index":1,"preview":"real","favorited":true}]}""",
            NativeCore.messageIndexEntries(request),
        )
    }

    @Test
    fun englishTemplatesTravelThroughTheBridgeCharForChar() {
        val messages = listOf(
            user("u1", ""),
            user("u2", "", listOf(image("a.png"))),
            user("u3", "", listOf(image("a.png"), file("b.md"), file("c.md"))),
            user("u4", "", listOf(file("notes.md"))),
        )
        assertEquals(
            listOf("(no content)", "(image)", "(3 attachments)", "(file · notes.md)"),
            buildMessageIndexEntries(messages, enLabels).map { it.preview },
        )
    }

    @Test
    fun placeholderSubstitutionIsLiteralAndNeverRecursive() {
        val labels = MessageIndexLabels(
            empty = { "{count}/{name}" },
            attachments = { count -> "共 $count 个（$count）" },
            image = { "{name}" },
            file = { name -> "[$name]" },
        )
        val messages = listOf(
            user("u1", "{name}"),
            user("u2", "", listOf(file("{count}"))),
            user("u3", "", listOf(file("{name}"))),
            user("u4", "", listOf(image("i"), file("f"))),
            user("u5", "  "),
        )
        assertEquals(
            listOf(
                // A body is emitted verbatim; placeholder-like body text is untouched.
                "{name}",
                // The file template fills only {name}; a name that looks like
                // {count} is inserted verbatim and never re-expanded.
                "[{count}]",
                // A name containing {name} is not expanded recursively.
                "[{name}]",
                // Every {count} in the count template is replaced.
                "共 2 个（2）",
                // `empty` is a final string even when it contains braces.
                "{count}/{name}",
            ),
            buildMessageIndexEntries(messages, labels).map { it.preview },
        )
    }

    @Test
    fun longBodiesWhitespaceAndUtf16BoundariesMatchTheOldPreview() {
        val messages = listOf(
            user("long", "a".repeat(300)),
            user("leading", "  " + "a".repeat(300)),
            user("blank-window", " ".repeat(240) + "later text"),
            user("emoji-exact", "😀".repeat(120)),
            user("emoji-cut", "a".repeat(239) + "😀"),
            user("mixed", "\u00A0\u3000text\u200B"),
            user("multiline", "\n  first\n\nsecond  \n"),
            user("after-long-whitespace", "\u3000".repeat(240) + "后文"),
        )

        val previews = buildMessageIndexEntries(messages, zhLabels).associate { it.id to it.preview }

        // take(240) before trim: 240 'a's; leading spaces eat two units first.
        assertEquals("a".repeat(240), previews["long"])
        assertEquals("a".repeat(238), previews["leading"])
        // First 240 units are whitespace → "no body", later text never seen.
        assertEquals("（无内容）", previews["blank-window"])
        // 120 emoji = exactly 240 UTF-16 units.
        assertEquals("😀".repeat(120), previews["emoji-exact"])
        // Documented boundary: a 240-unit cut inside a surrogate pair becomes
        // U+FFFD across the UTF-8 JSON bridge (old Kotlin kept an unpaired high
        // surrogate, which cannot be represented in Rust String / JSON).
        assertEquals("a".repeat(239) + "\uFFFD", previews["emoji-cut"])
        // Kotlin trim() whitespace: NBSP and ideographic space are trimmed,
        // ZWSP (U+200B) is not whitespace to Kotlin and stays.
        assertEquals("text\u200B", previews["mixed"])
        // Multiline bodies keep inner newlines/runs; only both ends are trimmed.
        assertEquals("first\n\nsecond", previews["multiline"])
        assertEquals("（无内容）", previews["after-long-whitespace"])
    }

    @Test
    fun rawJniRejectsInvalidRequestsWithNull() {
        for (bad in listOf(
            "",
            "   ",
            "not json",
            "{}",
            "[]",
            "null",
            // Missing labels entirely / missing a label field.
            """{"messages":[],"favoriteIds":[]}""",
            """{"messages":[],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":""}}""",
            // Missing message / attachment fields.
            """{"messages":[{"id":"u","role":"USER","content":"","deletedNavigation":false}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}""",
            """{"messages":[{"id":"u","role":"USER","content":"","deletedNavigation":false,"attachments":[{"name":"a"}]}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}""",
            // Wrong field types.
            """{"messages":"nope","favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}""",
            """{"messages":[],"favoriteIds":"u1","labels":{"empty":"","attachments":"","image":"","file":""}}""",
            """{"messages":[],"favoriteIds":[],"labels":{"empty":1,"attachments":"","image":"","file":""}}""",
            """{"messages":[{"id":"u","role":"USER","content":5,"deletedNavigation":false,"attachments":[]}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}""",
            """{"messages":[{"id":"u","role":"USER","content":"","deletedNavigation":"false","attachments":[]}],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":"","file":""}}""",
        )) {
            assertNull("messageIndexEntries($bad)", NativeCore.messageIndexEntries(bad))
        }

        // Empty input is valid and yields no entries; a favourite id that matches
        // no message is ignored, not an error.
        assertEquals(
            """{"entries":[]}""",
            NativeCore.messageIndexEntries(
                """{"messages":[],"favoriteIds":["ghost"],"labels":{"empty":"","attachments":"","image":"","file":""}}""",
            ),
        )
    }

    @Test
    fun statelessCallsDoNotRetainStateBetweenRequests() {
        val firstMessages = listOf(user("u1", "first"), assistant("a1", "reply"))
        val secondMessages = listOf(user("u2", ""), assistant("a2", "reply"))

        val first = buildMessageIndexEntries(firstMessages, zhLabels, setOf("a1"))
        val second = buildMessageIndexEntries(secondMessages, enLabels, setOf("u2"))
        val firstAgain = buildMessageIndexEntries(firstMessages, zhLabels, setOf("a1"))

        assertEquals(listOf(MessageIndexEntry("u1", 0, "first", true)), first)
        assertEquals(listOf(MessageIndexEntry("u2", 0, "(no content)", true)), second)
        assertEquals("a second call must not see the first request's state", first, firstAgain)
        assertTrue(buildMessageIndexEntries(emptyList(), zhLabels).isEmpty())
    }

    // ── Mapping validation: broken native answers fail loudly ───────────────

    @Test
    fun mappingRejectsBrokenNativeAnswers() {
        val messages = listOf(
            user("u1", "q1"),
            assistant("a1", "r1"),
            UiMessage("hidden", MessageRole.USER, "deleted", deletedNavigation = true),
            user("u2", "q2"),
        )

        // Valid: visible USER chapters at indices 0 and 3 (strictly increasing);
        // preview and favorited are carried verbatim from Rust.
        assertEquals(
            listOf(
                MessageIndexEntry("u1", 0, "preview \"quoted\"\n", false),
                MessageIndexEntry("u2", 3, "（附件 2）", true),
            ),
            mapMessageIndexEntriesResponse(
                """{"entries":[{"id":"u1","index":0,"preview":"preview \"quoted\"\n","favorited":false},{"id":"u2","index":3,"preview":"（附件 2）","favorited":true}]}""",
                messages,
            ),
        )
        assertTrue(mapMessageIndexEntriesResponse("""{"entries":[]}""", messages).isEmpty())

        val nullFailure = assertThrows(IllegalStateException::class.java) {
            mapMessageIndexEntriesResponse(null, messages)
        }
        assertTrue(nullFailure.message!!.contains("buildMessageIndexEntries"))
        assertTrue(nullFailure.message!!.contains("returned null"))
        assertTrue(nullFailure.message!!.contains("only implementation"))

        for (bad in listOf(
            "",
            "not json",
            "{}",
            "[]",
            "null",
            // Missing required entry fields / wrong field type.
            """{"entries":[{"id":"u1","index":0,"preview":"x"}]}""",
            """{"entries":[{"id":"u1","index":0,"preview":"x","favorited":"no"}]}""",
            """{"entries":[{"id":"u1","index":0,"favorited":false}]}""",
            """{"entries":"none"}""",
        )) {
            var failure: Throwable? = null
            try {
                mapMessageIndexEntriesResponse(bad, messages)
            } catch (thrown: Throwable) {
                failure = thrown
            }
            val rejected = failure as? IllegalStateException
            assertTrue("expected IllegalStateException for <$bad>, got $failure", rejected != null)
            assertTrue(
                "missing operation in ${rejected!!.message}",
                rejected.message!!.contains("buildMessageIndexEntries"),
            )
            assertTrue("missing decode context in ${rejected.message}", rejected.message!!.contains("could not decode"))
        }

        fun rejects(json: String, expected: String) {
            val failure = assertThrows(IllegalStateException::class.java) {
                mapMessageIndexEntriesResponse(json, messages)
            }
            assertTrue("expected \"$expected\" in ${failure.message}", failure.message!!.contains(expected))
            assertTrue(failure.message!!.contains("buildMessageIndexEntries"))
        }

        // Index past the end / negative.
        rejects(
            """{"entries":[{"id":"u1","index":4,"preview":"x","favorited":false}]}""",
            "outside 0 until 4",
        )
        rejects(
            """{"entries":[{"id":"u1","index":-1,"preview":"x","favorited":false}]}""",
            "outside 0 until 4",
        )
        // id does not match the message at the claimed index.
        rejects(
            """{"entries":[{"id":"u2","index":0,"preview":"x","favorited":false}]}""",
            "messages[0].id is \"u1\"",
        )
        // An assistant message can never be a chapter.
        rejects(
            """{"entries":[{"id":"a1","index":1,"preview":"x","favorited":false}]}""",
            "only USER messages can be index entries",
        )
        // A deletedNavigation prompt is never listed.
        rejects(
            """{"entries":[{"id":"hidden","index":2,"preview":"x","favorited":false}]}""",
            "deleted prompts are never index entries",
        )
        // Duplicate, reordered and decreasing indices are rejected.
        rejects(
            """{"entries":[{"id":"u1","index":0,"preview":"x","favorited":false},{"id":"u1","index":0,"preview":"x","favorited":false}]}""",
            "strictly increasing",
        )
        rejects(
            """{"entries":[{"id":"u2","index":3,"preview":"x","favorited":false},{"id":"u1","index":0,"preview":"x","favorited":false}]}""",
            "strictly increasing",
        )
        rejects(
            """{"entries":[{"id":"u2","index":3,"preview":"x","favorited":false},{"id":"u2","index":3,"preview":"x","favorited":false}]}""",
            "strictly increasing",
        )
    }

    // ── Failure policy ───────────────────────────────────────────────────────

    @Test
    fun labelResolutionFailuresAreWrappedAndNeverFallBackToKotlinDerivation() {
        // e.g. the default `Res.get` lambdas when Android Resources are absent:
        // the eager label resolution fails the whole call loudly instead of
        // skipping labels, deriving a partial index or falling back in Kotlin.
        val labels = MessageIndexLabels(
            empty = { error("boom from label") },
            attachments = { count -> "（附件 $count）" },
            image = { "（图片）" },
            file = { name -> "（文件·$name）" },
        )
        val failure = assertThrows(IllegalStateException::class.java) {
            buildMessageIndexEntries(listOf(user("u1", "")), labels)
        }
        assertTrue(failure.message!!.contains("buildMessageIndexEntries"))
        assertTrue(failure.message!!.contains("could not encode the request JSON"))
        assertEquals("boom from label", failure.cause?.message)
    }

    @Test
    fun nativeDisabledFailsLoudlyAndThereIsNoKotlinFallback() {
        // `:android-app` always builds with RUST_ENABLED=true, so every test
        // above runs through the real NativeCore.messageIndexEntries JNI
        // function; the test seam locks the disabled branch's message.
        requireMessageIndexNative(enabled = true)
        val failure = assertThrows(IllegalStateException::class.java) {
            requireMessageIndexNative(enabled = false)
        }
        assertTrue(failure.message!!.contains("buildMessageIndexEntries"))
        assertTrue(failure.message!!.contains("NativeCore.enabled is false"))
        assertTrue(failure.message!!.contains("RUST_ENABLED=false"))
        assertTrue(failure.message!!.contains("chat_ui::message_index"))
        assertTrue(failure.message!!.contains("not duplicated in Kotlin"))
    }
}
