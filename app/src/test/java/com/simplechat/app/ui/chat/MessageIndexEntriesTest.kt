package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM contract tests for the message-index adapter: the derivation itself
 * (formerly Rust `chat_ui::message_index` + `outline`, now
 * `p13_content::message_index`) is locked by Rust unit tests; these tests drive
 * the real FFI (`messageIndexEntriesPlan` / `messageIndexOutlinePlan`) and keep
 * the wire DTO, label-template probing, strict malformed-request rejection,
 * mapping validation and label-resolution failure contracts.
 *
 * The exhaustive U+0000..U+FFFF trim scan and 4096-conversation attribution
 * oracle moved to `crates/chat-runtime/src/p13_content/message_index_tests.rs`.
 */
class MessageIndexEntriesTest {

    // ── Label sets ───────────────────────────────────────────────────────────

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

    private fun zhLabelsDto() = MessageIndexLabelsDto(
        empty = "（无内容）",
        attachments = "（附件 {count}）",
        image = "（图片）",
        file = "（文件·{name}）",
    )

    // ── DTO builders (former Rust builders) ──────────────────────────────────

    private fun idxUser(id: String, content: String) =
        MessageIndexMessageDto(id, "USER", content, deletedNavigation = false, attachments = emptyList())

    private fun idxAssistant(id: String, content: String) =
        MessageIndexMessageDto(id, "ASSISTANT", content, deletedNavigation = false, attachments = emptyList())

    private fun idxHidden(message: MessageIndexMessageDto) = message.copy(deletedNavigation = true)

    private fun idxWith(message: MessageIndexMessageDto, attachments: List<MessageIndexAttachmentDto>) =
        message.copy(attachments = attachments)

    private fun idxImage(name: String) = MessageIndexAttachmentDto(isImage = true, name = name)
    private fun idxFile(name: String) = MessageIndexAttachmentDto(isImage = false, name = name)

    private fun run(
        messages: List<MessageIndexMessageDto>,
        favoriteIds: List<String>,
        labels: MessageIndexLabelsDto = zhLabelsDto(),
    ): List<MessageIndexEntryDto> =
        messageIndexEntriesResponse(
            MessageIndexEntriesRequestDto(messages = messages, favoriteIds = favoriteIds, labels = labels),
        ).entries

    private fun entries(
        messages: List<MessageIndexMessageDto>,
        favoriteIds: List<String>,
    ): List<MessageIndexEntryDto> = run(messages, favoriteIds)

    private fun previewOf(message: MessageIndexMessageDto): String =
        run(listOf(message), emptyList()).single().preview

    /** Preview body through the Rust derivation with empty fallback labels. */
    private fun previewBody(body: String): String =
        run(
            listOf(idxUser("u", body)),
            emptyList(),
            MessageIndexLabelsDto(empty = "", attachments = "", image = "", file = ""),
        ).single().preview

    private fun entry(id: String, index: Int, preview: String, favorited: Boolean) =
        MessageIndexEntryDto(id = id, index = index, preview = preview, favorited = favorited)

    // ── UiMessage builders (old Kotlin tests) ────────────────────────────────

    private fun uiUser(id: String = "u1", content: String = "", attachments: List<Attachment> = emptyList()) =
        UiMessage(id = id, role = MessageRole.USER, content = content, attachments = attachments)

    private fun uiAssistant(id: String = "a1", content: String = "") =
        UiMessage(id = id, role = MessageRole.ASSISTANT, content = content)

    private fun uiImage(name: String = "a.png") =
        Attachment(kind = Attachment.Kind.IMAGE, name = name, data = "AAAA")

    private fun uiFile(name: String) =
        Attachment(kind = Attachment.Kind.TEXT, name = name, data = "正文")

    // ═════════════════════════════════════════════════════════════════════════
    // Preview text — Rust tests 1..12
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun body_text_wins_over_attachments_and_is_trimmed() {
        val message = idxWith(
            idxUser("u", "  看这张  "),
            listOf(idxImage("a.png"), idxFile("设定.md")),
        )
        assertEquals("看这张", previewOf(message))
        assertEquals("body", previewOf(idxWith(idxUser("u", "body"), listOf(idxImage("a.png")))))
    }

    @Test
    fun a_single_image_uses_the_image_label() {
        assertEquals("（图片）", previewOf(idxWith(idxUser("u", ""), listOf(idxImage("a.png")))))
        assertEquals("（图片）", previewOf(idxWith(idxUser("u", ""), listOf(idxImage("photo.jpg")))))
    }

    @Test
    fun several_attachments_use_the_count_template_for_any_mix() {
        assertEquals(
            "（附件 2）",
            previewOf(idxWith(idxUser("u", ""), listOf(idxImage("a.png"), idxFile("a.md")))),
        )
        assertEquals(
            "（附件 3）",
            previewOf(idxWith(idxUser("u", ""), listOf(idxImage("a.png"), idxFile("a.md"), idxFile("b.md")))),
        )
        assertEquals(
            "（附件 4）",
            previewOf(
                idxWith(
                    idxUser("u", ""),
                    listOf(idxFile("a.md"), idxFile("b.md"), idxFile("c.md"), idxFile("d.md")),
                ),
            ),
        )
    }

    @Test
    fun a_single_file_uses_the_file_template_with_its_name() {
        assertEquals("（文件·设定.md）", previewOf(idxWith(idxUser("u", ""), listOf(idxFile("设定.md")))))
        assertEquals("（文件·）", previewOf(idxWith(idxUser("u", ""), listOf(idxFile("")))))
    }

    @Test
    fun empty_message_uses_the_empty_label() {
        assertEquals("（无内容）", previewOf(idxUser("u", "")))
    }

    @Test
    fun blank_body_falls_back_to_the_attachments_or_empty_label() {
        assertEquals("（无内容）", previewOf(idxUser("u", "   \n\t ")))
        assertEquals("（图片）", previewOf(idxWith(idxUser("u", "   \n\t "), listOf(idxImage("a.png")))))
        assertEquals("（文件·设定.md）", previewOf(idxWith(idxUser("u", "   \n\t "), listOf(idxFile("设定.md")))))
        assertEquals(
            "（附件 2）",
            previewOf(idxWith(idxUser("u", "   \n\t "), listOf(idxImage("a.png"), idxFile("设定.md")))),
        )
    }

    @Test
    fun multiline_body_keeps_inner_lines_and_whitespace() {
        assertEquals(
            "first line\n\nsecond line",
            previewOf(idxUser("u", "\n  first line\n\nsecond line  \n")),
        )
        assertEquals(
            "a \t b \r\n c",
            previewOf(idxUser("u", "\t a \t b \r\n c \u3000")),
        )
    }

    @Test
    fun body_is_taken_to_240_utf16_units_before_trimming() {
        assertEquals("a".repeat(240), previewOf(idxUser("u", "a".repeat(300))))
        assertEquals("a".repeat(240), previewOf(idxUser("u", "a".repeat(240))))
        assertEquals("a".repeat(239), previewOf(idxUser("u", "a".repeat(239))))
        assertEquals("a".repeat(238), previewOf(idxUser("u", "  " + "a".repeat(300))))
        assertEquals("a".repeat(239), previewOf(idxUser("u", "a".repeat(239) + " x")))
        // First 240 units all whitespace => "no body"; later text never seen.
        assertEquals("（无内容）", previewOf(idxUser("u", " ".repeat(240) + "later body")))
        assertEquals("（无内容）", previewOf(idxUser("u", "\u3000".repeat(240) + "later")))
        // 239 whitespace + text + later whitespace: the body survives.
        assertEquals("x", previewOf(idxUser("u", " ".repeat(239) + "x" + " ".repeat(50))))
    }

    @Test
    fun supplementary_characters_count_as_two_utf16_units() {
        val emoji = "😀"
        assertEquals(2, emoji.length)
        // 120 emoji = exactly 240 units: kept whole.
        val exactly = emoji.repeat(120)
        assertEquals(240, exactly.length)
        assertEquals(exactly, previewOf(idxUser("u", exactly)))
        // The 121st emoji lies beyond the window.
        assertEquals(emoji.repeat(120), previewOf(idxUser("u", emoji.repeat(120) + "tail")))
        // 238 `a` + one emoji = 240 units: the emoji fits, its tail is cut.
        assertEquals("a".repeat(238) + "😀", previewOf(idxUser("u", "a".repeat(238) + "😀tail")))
        // Documented boundary: the cut lands inside a surrogate pair -> U+FFFD
        // (the former Kotlin string survived as an unpaired surrogate; the Rust
        // JSON bridge and this port both emit the replacement character).
        assertEquals("a".repeat(239) + "\uFFFD", previewOf(idxUser("u", "a".repeat(239) + "😀")))
    }

    @Test
    fun trimming_uses_the_exact_kotlin_whitespace_set() {
        fun expectedWhitespace(code: Int): Boolean =
            code in 0x0009..0x000D ||
                code in 0x001C..0x001F ||
                code == 0x0020 ||
                code == 0x00A0 ||
                code == 0x1680 ||
                code in 0x2000..0x200A ||
                code == 0x2028 ||
                code == 0x2029 ||
                code == 0x202F ||
                code == 0x205F ||
                code == 0x3000

        // The exhaustive U+0000..U+FFFF scan is locked in Rust
        // `message_index_tests::trimming_uses_the_exact_kotlin_whitespace_set_for_every_bmp_scalar`;
        // this adapter test checks every whitespace class and boundary samples.
        val codes = listOf(
            0x0000, 0x0008, 0x0009, 0x000A, 0x000B, 0x000C, 0x000D, 0x001B, 0x001C, 0x001F,
            0x0020, 0x0021, 0x0085, 0x00A0, 0x1680, 0x180E, 0x2000, 0x2007, 0x200A, 0x200B,
            0x2028, 0x2029, 0x202F, 0x205F, 0x2060, 0x3000, 0x3001, 0x4E2D, 0xFEFF, 0xFFFD,
        )
        for (code in codes) {
            val ch = code.toChar()
            val body = "${ch}x$ch"
            val expected = if (expectedWhitespace(code)) "x" else body
            assertEquals("U+%04X".format(code), expected, previewBody(body))
        }
        // Explicitly *not* whitespace to Kotlin: NEL, Mongolian vowel separator,
        // zero-width space, word joiner and BOM are kept.
        for (ch in listOf('\u0085', '\u180E', '\u200B', '\u2060', '\uFEFF')) {
            val body = "${ch}x$ch"
            assertEquals("U+%04X".format(ch.code), body, previewBody(body))
        }
        // Every whitespace kind, repeated, trims to nothing.
        for (ch in listOf(
            '\u0009', '\u000D', '\u001C', '\u001F', '\u0020', '\u00A0', '\u1680', '\u2007', '\u202F', '\u3000',
        )) {
            assertTrue("U+%04X".format(ch.code), previewBody(ch.toString().repeat(5)).isEmpty())
        }
    }

    @Test
    fun localized_templates_replace_every_count_and_name_placeholder() {
        val labels = MessageIndexLabelsDto(
            empty = "(no content)",
            attachments = "({count} attachments, total {count})",
            image = "(image)",
            file = "[{name}] / {name}",
        )
        val messages = listOf(
            idxWith(idxUser("u1", ""), listOf(idxImage("a.png"))),
            idxWith(idxUser("u2", ""), listOf(idxImage("a.png"), idxFile("b.md"), idxFile("c.md"))),
            idxWith(idxUser("u3", ""), listOf(idxFile("设定.md"))),
            idxUser("u4", "   "),
        )
        assertEquals(
            listOf(
                "(image)",
                "(3 attachments, total 3)",
                "[设定.md] / 设定.md",
                "(no content)",
            ),
            run(messages, emptyList(), labels).map { it.preview },
        )
    }

    @Test
    fun only_reserved_placeholders_are_substituted_and_values_never_rescanned() {
        // A file name that looks like the *other* placeholder is inserted
        // verbatim; the file template only substitutes {name}.
        assertEquals("（文件·{count}）", previewOf(idxWith(idxUser("u", ""), listOf(idxFile("{count}")))))
        // A file name containing {name} is not expanded recursively.
        assertEquals("（文件·{name}）", previewOf(idxWith(idxUser("u", ""), listOf(idxFile("{name}")))))
        assertEquals(
            "（文件·{name}{count}）",
            previewOf(idxWith(idxUser("u", ""), listOf(idxFile("{name}{count}")))),
        )
        // Labels without a placeholder are emitted verbatim, exactly like the
        // old fixed-string lambdas.
        val fixed = MessageIndexLabelsDto(
            empty = "{count} / {name}",
            attachments = "有附件",
            image = "{name}",
            file = "文件",
        )
        val messages = listOf(
            idxUser("u1", ""),
            idxWith(idxUser("u2", ""), listOf(idxImage("i"))),
            idxWith(idxUser("u3", ""), listOf(idxImage("i"), idxFile("f"))),
            idxWith(idxUser("u4", ""), listOf(idxFile("n"))),
        )
        assertEquals(
            listOf("{count} / {name}", "{name}", "有附件", "文件"),
            run(messages, emptyList(), fixed).map { it.preview },
        )
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Section and favourite attribution — Rust tests 13..28
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun only_user_messages_are_listed_with_their_input_index() {
        val got = entries(
            listOf(idxAssistant("a0", "leading reply"), idxUser("u1", "一"), idxAssistant("a1", "回"), idxUser("u2", "二")),
            emptyList(),
        )
        assertEquals(listOf(entry("u1", 1, "一", false), entry("u2", 3, "二", false)), got)
    }

    @Test
    fun deleted_navigation_user_messages_are_not_listed() {
        val got = entries(
            listOf(
                idxHidden(idxUser("u1", "hidden prompt")),
                idxUser("u2", "visible"),
                idxHidden(idxAssistant("a2", "hidden reply")),
            ),
            listOf("u1", "a2"),
        )
        assertEquals(listOf(entry("u2", 1, "visible", false)), got)
    }

    @Test
    fun a_favorited_user_message_marks_its_own_chapter() {
        val got = entries(
            listOf(idxUser("u1", "第一问"), idxAssistant("a1", "回"), idxUser("u2", "第二问")),
            listOf("u2"),
        )
        assertEquals(listOf(false, true), got.map { it.favorited })
    }

    @Test
    fun a_favorited_assistant_marks_the_nearest_preceding_user_chapter() {
        val got = entries(
            listOf(
                idxUser("u1", "第一问"), idxAssistant("a1", "第一答"),
                idxUser("u2", "第二问"), idxAssistant("a2", "第二答"),
            ),
            listOf("a2"),
        )
        assertEquals(
            listOf(entry("u1", 0, "第一问", false), entry("u2", 2, "第二问", true)),
            got,
        )
    }

    @Test
    fun index_zero_can_be_favorited() {
        val messages = listOf(idxUser("u1", "first"), idxAssistant("a1", "reply"))
        assertEquals(listOf(entry("u1", 0, "first", true)), entries(messages, listOf("u1")))
        assertEquals(listOf(entry("u1", 0, "first", true)), entries(messages, listOf("a1")))
    }

    @Test
    fun assistant_before_the_first_user_is_not_attributed() {
        val got = entries(listOf(idxAssistant("a0", "orphan"), idxUser("u1", "first")), listOf("a0"))
        assertEquals(listOf(entry("u1", 1, "first", false)), got)
    }

    @Test
    fun consecutive_favorited_assistants_all_mark_the_same_chapter() {
        val got = entries(
            listOf(
                idxUser("u1", "q1"), idxAssistant("a1", "r1"), idxAssistant("a2", "r2"),
                idxAssistant("a3", "r3"), idxUser("u2", "q2"), idxAssistant("a4", "r4"),
            ),
            listOf("a2", "a3"),
        )
        assertEquals(listOf(entry("u1", 0, "q1", true), entry("u2", 4, "q2", false)), got)
    }

    @Test
    fun a_deleted_user_message_breaks_attribution_for_replies_after_it() {
        val got = entries(
            listOf(
                idxUser("u1", "q1"),
                idxHidden(idxUser("hidden", "deleted follow-up")),
                idxAssistant("a1", "reply to deleted prompt"),
                idxUser("u2", "q2"),
            ),
            listOf("a1", "hidden"),
        )
        assertEquals(listOf(entry("u1", 0, "q1", false), entry("u2", 3, "q2", false)), got)
    }

    @Test
    fun a_favorited_hidden_user_neither_lists_nor_marks_the_previous_chapter() {
        val got = entries(
            listOf(
                idxUser("u1", "q1"),
                idxAssistant("a1", "r1"),
                idxHidden(idxUser("hidden", "deleted")),
                idxUser("u2", "q2"),
            ),
            listOf("hidden"),
        )
        assertEquals(listOf(entry("u1", 0, "q1", false), entry("u2", 3, "q2", false)), got)
    }

    @Test
    fun hidden_assistant_messages_do_not_attribute_their_star() {
        val got = entries(
            listOf(
                idxUser("u1", "q1"),
                idxHidden(idxAssistant("a1", "deleted reply")),
                idxAssistant("a2", "visible reply"),
                idxUser("u2", "q2"),
            ),
            listOf("a1"),
        )
        assertEquals(listOf(entry("u1", 0, "q1", false), entry("u2", 3, "q2", false)), got)
    }

    @Test
    fun a_favorite_between_two_user_messages_belongs_to_the_earlier_one() {
        val got = entries(
            listOf(
                idxUser("u1", "q1"),
                idxAssistant("a1", "r1"),
                idxUser("u2", "q2"),
                idxUser("u3", "q3"),
                idxAssistant("a2", "r2"),
            ),
            listOf("a1"),
        )
        assertEquals(
            listOf(
                entry("u1", 0, "q1", true),
                entry("u2", 2, "q2", false),
                entry("u3", 3, "q3", false),
            ),
            got,
        )
    }

    @Test
    fun favorite_ids_that_match_no_message_are_ignored() {
        val got = entries(
            listOf(idxUser("u1", "q1"), idxAssistant("a1", "r1")),
            listOf("missing", "u1", "u1"),
        )
        assertEquals(listOf(entry("u1", 0, "q1", true)), got)
    }

    @Test
    fun only_the_exact_role_user_is_a_chapter() {
        val lower = idxAssistant("lower", "lowercase user").copy(role = "user")
        val system = idxAssistant("sys", "system").copy(role = "SYSTEM")
        val emptyRole = idxAssistant("empty", "empty role").copy(role = "")
        val got = entries(
            listOf(
                lower,
                idxUser("u1", "real"),
                system,
                idxAssistant("a1", "real reply"),
                emptyRole,
            ),
            listOf("lower", "sys", "empty", "a1"),
        )
        assertEquals(listOf(entry("u1", 1, "real", true)), got)
    }

    @Test
    fun empty_and_assistant_only_conversations_yield_no_entries() {
        assertTrue(entries(emptyList(), listOf("u1")).isEmpty())
        assertTrue(entries(listOf(idxAssistant("a1", "r1"), idxAssistant("a2", "r2")), listOf("a1", "a2")).isEmpty())
    }

    @Test
    fun preview_ignores_attachment_order_for_section_derivation() {
        val got = entries(
            listOf(
                idxWith(idxUser("u1", "q1"), listOf(idxImage("a.png"))),
                idxWith(idxAssistant("a1", "r1"), listOf(idxFile("r.md"))),
                idxWith(idxUser("u2", ""), listOf(idxImage("a.png"), idxFile("b.md"))),
            ),
            listOf("a1"),
        )
        assertEquals(
            listOf(entry("u1", 0, "q1", true), entry("u2", 2, "（附件 2）", false)),
            got,
        )
    }

    /** The old `outline::sections` rules expressed declaratively. */
    private fun legacyOracle(rows: List<Triple<Boolean, Boolean, Boolean>>): List<Pair<Int, Boolean>> {
        val expected = ArrayList<Pair<Int, Boolean>>()
        for ((index, row) in rows.withIndex()) {
            val (heading, hidden, starred) = row
            if (!heading || hidden) continue
            var favorited = starred
            for (next in rows.drop(index + 1)) {
                val (nextHeading, nextHidden, nextStarred) = next
                if (nextHeading) break
                if (!nextHidden && nextStarred) favorited = true
            }
            expected.add(index to favorited)
        }
        return expected
    }

    @Test
    fun exhaustive_four_message_conversations_match_the_legacy_attribution_oracle() {
        // Every combination of (role: USER/non-USER, deletedNavigation, favourite)
        // for each of four messages: 8^4 = 4096 conversations.
        var checked = 0
        for (mask in 0 until (1 shl 12)) {
            val rows = ArrayList<Triple<Boolean, Boolean, Boolean>>(4)
            val messages = ArrayList<MessageIndexMessageDto>(4)
            val favorites = ArrayList<String>()
            for (i in 0 until 4) {
                val bits = (mask shr (i * 3)) and 0b111
                val isUser = bits and 1 != 0
                val hidden = bits and 2 != 0
                val starred = bits and 4 != 0
                val id = "m$i"
                messages.add(
                    MessageIndexMessageDto(
                        id = id,
                        role = if (isUser) "USER" else "ASSISTANT",
                        content = "body $i",
                        deletedNavigation = hidden,
                        attachments = emptyList(),
                    ),
                )
                rows.add(Triple(isUser, hidden, starred))
                if (starred) favorites.add(id)
            }
            val expected = legacyOracle(rows).map { (index, favorited) ->
                entry("m$index", index, "body $index", favorited)
            }
            val got = entries(messages, favorites)
            assertEquals("mask ${mask.toString(2).padStart(12, '0')} rows $rows", expected, got)
            checked += 1
        }
        assertEquals(4096, checked)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Old Kotlin boundary tests (converted from JNI to pure derivation)
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun requestJsonMatchesTheFormerCamelCaseContract() {
        val messages = listOf(
            UiMessage(
                id = "u1",
                role = MessageRole.USER,
                content = " 第一问\n",
                attachments = listOf(uiImage("a.png"), uiFile("设定.md")),
            ),
            UiMessage("a1", MessageRole.ASSISTANT, "回答", deletedNavigation = true),
        )
        val json = MessageIndexJson.encodeToString(
            MessageIndexEntriesRequestDto.serializer(),
            messageIndexEntriesRequest(messages, zhLabels, linkedSetOf("a1", "ghost")),
        )
        assertEquals(
            """{"messages":[{"id":"u1","role":"USER","content":" 第一问\n","deletedNavigation":false,"attachments":[{"isImage":true,"name":"a.png"},{"isImage":false,"name":"设定.md"}]},{"id":"a1","role":"ASSISTANT","content":"回答","deletedNavigation":true,"attachments":[]}],"favoriteIds":["a1","ghost"],"labels":{"empty":"（无内容）","attachments":"（附件 {count}）","image":"（图片）","file":"（文件·{name}）"}}""",
            json,
        )
        assertFalse("attachment base64 data must not enter the derivation", json.contains("AAAA"))
        assertFalse("attachment text body must not enter the derivation", json.contains("正文"))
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

        assertEquals(listOf(Int.MIN_VALUE), attachmentArgs)
        assertEquals(listOf("{name}"), fileArgs)
        assertEquals("empty", dto.empty)
        assertEquals("共 {count} 个（{count}）", dto.attachments)
        assertEquals("image", dto.image)
        assertEquals("[{name}] / {name}", dto.file)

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

    @Test
    fun derivationFiltersAttributionAndPreviews() {
        val messages = listOf(
            uiAssistant("a0", "leading answer"),
            uiUser("u1", " 第一问 "),
            uiAssistant("a1", "reply"),
            uiUser("u2", "", listOf(uiImage("a.png"), uiFile("设定.md"))),
            uiUser("u3", "", listOf(uiFile("设定.md"))),
            uiUser("u4", "", listOf(uiImage("a.png"))),
            uiUser("u5", "   "),
            UiMessage("hidden", MessageRole.USER, "hidden", deletedNavigation = true),
            uiAssistant("a2", "after hidden"),
            uiUser("u6", "last"),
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
        assertEquals(entries, buildMessageIndexEntries(messages, zhLabels, linkedSetOf("u6", "a2", "a1")))
    }

    @Test
    fun pureDerivationProducesTheExactResponse() {
        val request = checkNotNull(
            decodeMessageIndexEntriesRequest(
                """{"messages":[{"id":"u1","role":"USER","content":"  第一问  ","deletedNavigation":false,"attachments":[]},{"id":"a1","role":"ASSISTANT","content":"reply","deletedNavigation":false,"attachments":[]},{"id":"u2","role":"USER","content":"","deletedNavigation":false,"attachments":[{"isImage":false,"name":"设定.md"}]}],"favoriteIds":["a1"],"labels":{"empty":"（无内容）","attachments":"（附件 {count}）","image":"（图片）","file":"（文件·{name}）"}}""",
            ),
        )
        val response = messageIndexEntriesResponse(request)
        assertEquals(
            MessageIndexEntriesResponseDto(
                listOf(
                    MessageIndexEntryDto("u1", 0, "第一问", true),
                    MessageIndexEntryDto("u2", 2, "（文件·设定.md）", false),
                ),
            ),
            response,
        )
        assertEquals(
            """{"entries":[{"id":"u1","index":0,"preview":"第一问","favorited":true},{"id":"u2","index":2,"preview":"（文件·设定.md）","favorited":false}]}""",
            MessageIndexJson.encodeToString(MessageIndexEntriesResponseDto.serializer(), response),
        )
    }

    @Test
    fun unknownRolesAreTreatedLikeAssistants() {
        val request = checkNotNull(
            decodeMessageIndexEntriesRequest(
                """{"messages":[{"id":"lower","role":"user","content":"lowercase","deletedNavigation":false,"attachments":[]},{"id":"u1","role":"USER","content":"real","deletedNavigation":false,"attachments":[]},{"id":"sys","role":"SYSTEM","content":"system","deletedNavigation":false,"attachments":[]}],"favoriteIds":["lower","sys"],"labels":{"empty":"E","attachments":"A {count}","image":"I","file":"F {name}"}}""",
            ),
        )
        assertEquals(
            MessageIndexEntriesResponseDto(
                listOf(MessageIndexEntryDto("u1", 1, "real", true)),
            ),
            messageIndexEntriesResponse(request),
        )
    }

    @Test
    fun englishTemplatesTravelCharForChar() {
        val messages = listOf(
            uiUser("u1", ""),
            uiUser("u2", "", listOf(uiImage("a.png"))),
            uiUser("u3", "", listOf(uiImage("a.png"), uiFile("b.md"), uiFile("c.md"))),
            uiUser("u4", "", listOf(uiFile("notes.md"))),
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
            uiUser("u1", "{name}"),
            uiUser("u2", "", listOf(uiFile("{count}"))),
            uiUser("u3", "", listOf(uiFile("{name}"))),
            uiUser("u4", "", listOf(uiImage("i"), uiFile("f"))),
            uiUser("u5", "  "),
        )
        assertEquals(
            listOf("{name}", "[{count}]", "[{name}]", "共 2 个（2）", "{count}/{name}"),
            buildMessageIndexEntries(messages, labels).map { it.preview },
        )
    }

    @Test
    fun longBodiesWhitespaceAndUtf16BoundariesMatchTheOldPreview() {
        val messages = listOf(
            uiUser("long", "a".repeat(300)),
            uiUser("leading", "  " + "a".repeat(300)),
            uiUser("blank-window", " ".repeat(240) + "later text"),
            uiUser("emoji-exact", "😀".repeat(120)),
            uiUser("emoji-cut", "a".repeat(239) + "😀"),
            uiUser("mixed", "\u00A0\u3000text\u200B"),
            uiUser("multiline", "\n  first\n\nsecond  \n"),
            uiUser("after-long-whitespace", "\u3000".repeat(240) + "后文"),
        )
        val previews = buildMessageIndexEntries(messages, zhLabels).associate { it.id to it.preview }
        assertEquals("a".repeat(240), previews["long"])
        assertEquals("a".repeat(238), previews["leading"])
        assertEquals("（无内容）", previews["blank-window"])
        assertEquals("😀".repeat(120), previews["emoji-exact"])
        assertEquals("a".repeat(239) + "\uFFFD", previews["emoji-cut"])
        assertEquals("text\u200B", previews["mixed"])
        assertEquals("first\n\nsecond", previews["multiline"])
        assertEquals("（无内容）", previews["after-long-whitespace"])
    }

    @Test
    fun malformedRequestsAreRejectedStrictly() {
        val validLabels = """{"empty":"","attachments":"","image":"","file":""}"""
        for (bad in listOf(
            "",
            "   ",
            "not json",
            "{}",
            "[]",
            "null",
            """{"messages":[],"favoriteIds":[]}""",
            """{"messages":[],"favoriteIds":[],"labels":{"empty":"","attachments":"","image":""}}""",
            """{"messages":[{"id":"u","role":"USER","content":"","deletedNavigation":false}],"favoriteIds":[],"labels":$validLabels}""",
            """{"messages":[{"id":"u","role":"USER","content":"","deletedNavigation":false,"attachments":[{"name":"a"}]}],"favoriteIds":[],"labels":$validLabels}""",
            """{"messages":"nope","favoriteIds":[],"labels":$validLabels}""",
            """{"messages":[],"favoriteIds":"u1","labels":$validLabels}""",
            """{"messages":[],"favoriteIds":[],"labels":{"empty":1,"attachments":"","image":"","file":""}}""",
            """{"messages":[{"id":"u","role":"USER","content":5,"deletedNavigation":false,"attachments":[]}],"favoriteIds":[],"labels":$validLabels}""",
            """{"messages":[{"id":"u","role":"USER","content":"","deletedNavigation":"false","attachments":[]}],"favoriteIds":[],"labels":$validLabels}""",
            """{"messages":[{"id":"u","role":"USER","content":"","deletedNavigation":false,"attachments":[{"isImage":"true","name":"a"}]}],"favoriteIds":[],"labels":$validLabels}""",
            """{"messages":[{"id":"u","role":"USER","content":"","deletedNavigation":false,"attachments":[]}],"favoriteIds":[1],"labels":$validLabels}""",
            """{"messages":[],"favoriteIds":[],"labels":"nope"}""",
        )) {
            assertNull("messageIndex request should reject: $bad", decodeMessageIndexEntriesRequest(bad))
        }

        // Empty input is valid and yields no entries; a favourite id that matches
        // no message is ignored, not an error.
        val empty = checkNotNull(
            decodeMessageIndexEntriesRequest(
                """{"messages":[],"favoriteIds":["ghost"],"labels":{"empty":"","attachments":"","image":"","file":""}}""",
            ),
        )
        assertEquals(MessageIndexEntriesResponseDto(emptyList()), messageIndexEntriesResponse(empty))
    }

    @Test
    fun statelessCallsDoNotRetainStateBetweenRequests() {
        val firstMessages = listOf(uiUser("u1", "first"), uiAssistant("a1", "reply"))
        val secondMessages = listOf(uiUser("u2", ""), uiAssistant("a2", "reply"))

        val first = buildMessageIndexEntries(firstMessages, zhLabels, setOf("a1"))
        val second = buildMessageIndexEntries(secondMessages, enLabels, setOf("u2"))
        val firstAgain = buildMessageIndexEntries(firstMessages, zhLabels, setOf("a1"))

        assertEquals(listOf(MessageIndexEntry("u1", 0, "first", true)), first)
        assertEquals(listOf(MessageIndexEntry("u2", 0, "(no content)", true)), second)
        assertEquals("a second call must not see the first request's state", first, firstAgain)
        assertTrue(buildMessageIndexEntries(emptyList(), zhLabels).isEmpty())
    }

    // ── Mapping validation: broken responses fail loudly ─────────────────────

    @Test
    fun mappingRejectsBrokenResponses() {
        val messages = listOf(
            uiUser("u1", "q1"),
            uiAssistant("a1", "r1"),
            UiMessage("hidden", MessageRole.USER, "deleted", deletedNavigation = true),
            uiUser("u2", "q2"),
        )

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

        for (bad in listOf(
            "",
            "not json",
            "{}",
            "[]",
            "null",
            """{"entries":[{"id":"u1","index":0,"preview":"x"}]}""",
            """{"entries":[{"id":"u1","index":0,"preview":"x","favorited":"no"}]}""",
            """{"entries":[{"id":"u1","index":0,"favorited":false}]}""",
            """{"entries":"none"}""",
            """{"entries":[{"id":"u1","index":-1,"preview":"x","favorited":false}]}""",
            """{"entries":[{"id":"u1","index":"0","preview":"x","favorited":false}]}""",
            """{"entries":[null]}""",
        )) {
            val failure = assertThrows(IllegalStateException::class.java) {
                mapMessageIndexEntriesResponse(bad, messages)
            }
            assertTrue("missing operation in ${failure.message}", failure.message!!.contains("buildMessageIndexEntries"))
            assertTrue("missing decode context in ${failure.message}", failure.message!!.contains("could not decode"))
        }

        fun rejects(json: String, expected: String) {
            val failure = assertThrows(IllegalStateException::class.java) {
                mapMessageIndexEntriesResponse(json, messages)
            }
            assertTrue("expected \"$expected\" in ${failure.message}", failure.message!!.contains(expected))
            assertTrue(failure.message!!.contains("buildMessageIndexEntries"))
        }

        rejects(
            """{"entries":[{"id":"u1","index":4,"preview":"x","favorited":false}]}""",
            "outside 0 until 4",
        )
        rejects(
            """{"entries":[{"id":"u2","index":0,"preview":"x","favorited":false}]}""",
            "messages[0].id is \"u1\"",
        )
        rejects(
            """{"entries":[{"id":"a1","index":1,"preview":"x","favorited":false}]}""",
            "only USER messages can be index entries",
        )
        rejects(
            """{"entries":[{"id":"hidden","index":2,"preview":"x","favorited":false}]}""",
            "deleted prompts are never index entries",
        )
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

        // A typed negative index bypasses the strict decoder and is still
        // rejected by the mapper as out of range.
        val negative = assertThrows(IllegalStateException::class.java) {
            mapMessageIndexEntries(
                MessageIndexEntriesResponseDto(
                    listOf(MessageIndexEntryDto("u1", -1, "x", false)),
                ),
                messages,
            )
        }
        assertTrue(negative.message!!.contains("outside 0 until 4"))
    }

    @Test
    fun labelResolutionFailuresAreWrappedAndNeverFallBackToKotlinDerivation() {
        val labels = MessageIndexLabels(
            empty = { error("boom from label") },
            attachments = { count -> "（附件 $count）" },
            image = { "（图片）" },
            file = { name -> "（文件·$name）" },
        )
        val failure = assertThrows(IllegalStateException::class.java) {
            buildMessageIndexEntries(listOf(uiUser("u1", "")), labels)
        }
        assertTrue(failure.message!!.contains("buildMessageIndexEntries"))
        assertTrue(failure.message!!.contains("could not encode the request JSON"))
        assertEquals("boom from label", failure.cause?.message)
    }
}
