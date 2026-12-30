package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import com.simplechat.app.data.NativeCore
import com.simplechat.core.shareFileName as nativeShareFileName
import com.simplechat.core.shareMarkdown as nativeShareMarkdown
import com.simplechat.core.sharePlainText as nativeSharePlainText
import java.io.StringWriter
import java.util.Random
import java.util.concurrent.ConcurrentLinkedQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Contract + equivalence tests for the three stateless Rust share-export
 * derivations (`chat_core::share_export`): the share file name, the clipboard
 * plain text and the Markdown export, reached through the generated UniFFI
 * functions `com.simplechat.core.shareFileName`, `sharePlainText` and
 * `shareMarkdown` (aliased `nativeShare*` below) and the public Kotlin wrappers.
 *
 * The DTO/wire and failure-policy tests run everywhere; the export tests
 * require the native library (`NativeCore.enabled`; `:android-app` always
 * builds with `RUST_ENABLED=true`) and skip via JUnit assumptions otherwise.
 * The exact rules are unit-tested in `crates/chat-core/src/share_export.rs`;
 * these tests lock the Kotlin boundary and compare the result with the
 * **verbatim old Kotlin implementation** kept below as a test-only oracle
 * (`legacy*`). The legacy functions are never used in production:
 * `ShareExport.kt` has no Kotlin fallback. The existing `MessageShareTest`
 * behavioural suite also runs unchanged through the Rust implementation.
 *
 * `\p{Cntrl}` note: the old expression is a Kotlin `Regex`, i.e.
 * `java.util.regex.Pattern.compile("[\\\\/:*?\"<>|\\p{Cntrl}]")` with no flags.
 * Java's POSIX `\p{Cntrl}` is US-ASCII only in that mode (`U+0000–U+001F` and
 * `U+007F`); `U+0080–U+009F` do not match. `fileNameMatchesTheOldKotlin...`
 * sweeps every BMP code unit against the verbatim old expression, and
 * `fileNameReplacesOnlyAsciiControls...` locks the C1 range explicitly.
 */
class ShareExportTest {
    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; share-export tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    // ── Test-only legacy oracle: the old Kotlin code, verbatim ──────────────

    // Same pattern as the old inline `Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")`,
    // hoisted so the 65 536-code-unit sweep does not recompile it per call.
    private val legacySanitize = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

    /** The old `MessageShareFiles.kt` `shareFileName`, character for character. */
    private fun legacyShareFileName(title: String): String = title.replace(legacySanitize, "_")
        .trim().trim('.').take(70).ifBlank { "SimpleChat" }

    /** The old `MessageShare.kt` `sharedPlainText`, character for character. */
    private fun legacySharedPlainText(document: MessageShareDocument, me: String, assistant: String, image: String): String = buildString {
        appendLine(document.title)
        document.messages.forEach { message ->
            appendLine().appendLine(if (message.role == MessageRole.USER) me else assistant)
            appendLine(message.content)
            message.attachments.forEach { attachment ->
                appendLine(if (attachment.kind == Attachment.Kind.IMAGE) "$image: ${attachment.name}" else "${attachment.name}\n${attachment.data}")
            }
        }
    }

    /** The old `MessageShare.kt` `writeSharedMarkdown`, character for character. */
    private fun legacySharedMarkdown(document: MessageShareDocument, me: String, assistant: String, image: String): String {
        val writer = StringWriter()
        writer.append("# ").append(document.title.replace('\n', ' ').replace('\r', ' ')).append("\n\n")
        document.groups.forEachIndexed { index, group ->
            if (index > 0) writer.append("---\n\n")
            group.messages.forEach { message ->
                writer.append("## ").append(if (message.role == MessageRole.USER) me else assistant).append("\n\n")
                writer.append(message.content).append("\n\n")
                message.attachments.forEach { attachment ->
                    val name = attachment.name.replace('\n', ' ').replace('\r', ' ')
                    if (attachment.isImage) writer.append("> ").append(image).append(": ").append(name).append("\n\n")
                    else {
                        val fence = "`".repeat(maxOf(3, Regex("`+").findAll(attachment.data).maxOfOrNull { it.value.length + 1 } ?: 3))
                        writer.append("### ").append(name).append("\n\n").append(fence).append("text\n")
                            .append(attachment.data).append('\n').append(fence).append("\n\n")
                    }
                }
            }
        }
        return writer.toString()
    }

    // ── Test fixtures ────────────────────────────────────────────────────────

    private val me = "我"
    private val assistant = "AI"
    private val imageLabel = "图片附件"

    private fun user(id: String, body: String = id, attachments: List<Attachment> = emptyList()) =
        UiMessage(id, MessageRole.USER, body, attachments = attachments)

    private fun answer(id: String, body: String = id, attachments: List<Attachment> = emptyList()) =
        UiMessage(id, MessageRole.ASSISTANT, body, attachments = attachments)

    private fun textFile(name: String = "notes.txt", data: String = "文件内容") =
        Attachment(Attachment.Kind.TEXT, name, data = data)

    private fun imageFile(name: String = "photo.png", data: String = "BASE64") =
        Attachment(Attachment.Kind.IMAGE, name, data = data)

    /** Builds a document from groups of messages; every group is available. */
    private fun exportDocument(title: String, vararg groups: List<UiMessage>): MessageShareDocument =
        MessageShareDocument(
            title = title,
            groups = groups.mapIndexed { index, messages ->
                MessageShareGroup(id = "group-$index", messages = messages, available = true)
            },
        )

    /** The canonical mixed document used by both exact-output tests. */
    private fun canonicalDocument(): MessageShareDocument = exportDocument(
        "标题\n第二行",
        listOf(
            user(
                "u1",
                "问题\n第二行",
                listOf(
                    imageFile("photo.png", "PRIVATE_IMAGE_BASE64"),
                    textFile("notes.txt", "文件内容\n第二行"),
                ),
            ),
            answer("a1", "回答😀", listOf(textFile("a.md", "```\ncode\n```"))),
        ),
        listOf(answer("a2", "", emptyList())),
    )

    private fun exportJson(vararg messagesInGroup: List<UiMessage>, title: String = "T"): String =
        ShareExportJson.encodeToString(
            ShareExportRequestDto.serializer(),
            shareExportRequest(exportDocument(title, *messagesInGroup), me, assistant, imageLabel),
        )

    // ── Request DTO / wire contract (pure Kotlin, no native library) ─────────

    @Test
    fun exportRequestMatchesTheRustCamelCaseContractAndDropsPrivateMetadata() {
        val messages = listOf(
            user(
                "u1",
                "问题\n第二行",
                listOf(imageFile("photo.png", "PRIVATE_IMAGE_BASE64"), textFile("notes.txt", "````\noriginal")),
            ).copy(
                reasoning = "PRIVATE_THINKING", model = "PRIVATE_MODEL", errorMessage = "PRIVATE_ERROR",
                reasoningSeconds = 9, status = MessageStatus.DONE, parentId = "PRIVATE_PARENT",
                variantIndex = 3, variantCount = 4, ttftMs = 123, tps = 4.5f, tokensIn = 10, tokensOut = 20,
                createdAt = 123456789L, imageGeneration = true,
            ),
            answer("a1", "回答😀").copy(reasoning = "PRIVATE_THINKING", model = "PRIVATE_MODEL"),
        )
        val document = exportDocument("标题", messages.take(1), messages.drop(1))
        val json = ShareExportJson.encodeToString(
            ShareExportRequestDto.serializer(),
            shareExportRequest(document, me, assistant, imageLabel),
        )
        // Only title, groups[].messages[].{role, content, attachments[].{isImage, name, data}},
        // me, assistant and image cross the bridge; field order mirrors Rust.
        // Image `data` is deliberately "" (never read by either export).
        assertEquals(
            """{"title":"标题","groups":[{"messages":[{"role":"USER","content":"问题\n第二行","attachments":[{"isImage":true,"name":"photo.png","data":""},{"isImage":false,"name":"notes.txt","data":"````\noriginal"}]}]},{"messages":[{"role":"ASSISTANT","content":"回答😀","attachments":[]}]}],"me":"我","assistant":"AI","image":"图片附件"}""",
            json,
        )
        for (private in listOf("PRIVATE", "\"id\"", "\"reasoning\"", "\"model\"", "\"timeline\"", "\"status\"", "\"parentId\"")) {
            assertFalse("export request must not carry $private", json.contains(private))
        }
    }

    @Test
    fun attachmentDtoMirrorsAttachmentIsImageAndOnlyCarriesTextFileData() {
        val image = imageFile("photo.png", "BASE64")
        val file = textFile("notes.txt", "body")
        assertTrue(image.isImage)
        assertFalse(file.isImage)

        val imageDto = shareExportAttachmentDto(image)
        assertEquals(ShareExportAttachmentDto(isImage = true, name = "photo.png", data = ""), imageDto)
        val fileDto = shareExportAttachmentDto(file)
        assertEquals(ShareExportAttachmentDto(isImage = false, name = "notes.txt", data = "body"), fileDto)
        // The image flag is exactly Attachment.isImage (kind == IMAGE) in both directions.
        assertEquals(listOf(true, false), listOf(imageFile().isImage, textFile().isImage))
        assertEquals(listOf(true, false), listOf(imageDto.isImage, fileDto.isImage))
    }

    @Test
    fun emptyDocumentRequestMatchesTheRustContract() {
        val document = MessageShareDocument(
            title = "T",
            groups = listOf(MessageShareGroup("g", emptyList(), available = false)),
            excerptFooter = listOf("PRIVATE_FOOTER"),
        )
        assertEquals(
            """{"title":"T","groups":[{"messages":[]}],"me":"我","assistant":"AI","image":"图片附件"}""",
            ShareExportJson.encodeToString(
                ShareExportRequestDto.serializer(),
                shareExportRequest(document, me, assistant, imageLabel),
            ),
        )
    }

    // ── Generated UniFFI boundary: exact wire JSON, invalid requests → null ───

    @Test
    fun generatedFunctionsReturnTheExactExportForTheWireRequest() {
        requireNative()
        val request = """
            {"title":"标题\n第二行","groups":[{"messages":[{"role":"USER","content":"问题\r\n**加粗**","attachments":[{"isImage":true,"name":"photo.png","data":"SECRET_IMAGE_DATA"},{"isImage":false,"name":"notes.txt","data":"````\noriginal"}]},{"role":"ASSISTANT","content":"# 回答","attachments":[]}]},{"messages":[{"role":"ASSISTANT","content":"","attachments":[{"isImage":false,"name":"empty.txt","data":""}]}]}],"me":"我","assistant":"AI","image":"图片附件"}
        """.trimIndent()
        // A plain title (not JSON) → the sanitized name. This title carries no
        // surrogate code unit, so the generated UTF-8 boundary is exact.
        assertEquals("我的_聊天_ _记录__", nativeShareFileName("  我的/聊天: \"记录\"?  "))
        assertEquals(
            "标题\n第二行\n\n我\n问题\r\n**加粗**\n图片附件: photo.png\nnotes.txt\n````\noriginal\n\nAI\n# 回答\n\nAI\n\nempty.txt\n\n",
            nativeSharePlainText(request),
        )
        assertEquals(
            "# 标题 第二行\n\n## 我\n\n问题\r\n**加粗**\n\n> 图片附件: photo.png\n\n" +
                "### notes.txt\n\n`````text\n````\noriginal\n`````\n\n## AI\n\n# 回答\n\n---\n\n" +
                "## AI\n\n\n\n### empty.txt\n\n```text\n\n```\n\n",
            nativeShareMarkdown(request),
        )
        // Image data is not part of either export even when the raw request carries it.
        assertFalse(nativeSharePlainText(request)!!.contains("SECRET"))
        assertFalse(nativeShareMarkdown(request)!!.contains("SECRET"))
    }

    @Test
    fun invalidRequestsReturnNullFromTheGeneratedFunctions() {
        requireNative()
        val badRequests = listOf(
            "", "   ", "not json", "null", "[]", "{}",
            // Missing required top-level fields.
            """{"groups":[],"me":"M","assistant":"A","image":"I"}""",
            """{"title":"T","me":"M","assistant":"A","image":"I"}""",
            """{"title":"T","groups":[],"assistant":"A","image":"I"}""",
            """{"title":"T","groups":[],"me":"M","image":"I"}""",
            """{"title":"T","groups":[],"me":"M","assistant":"A"}""",
            // Missing / wrong nested fields.
            """{"title":"T","groups":[{"messages":[{"role":"USER","content":"c"}]}],"me":"M","assistant":"A","image":"I"}""",
            """{"title":"T","groups":[{"messages":[{"role":"USER","content":"c","attachments":[{"isImage":true,"name":"n"}]}]}],"me":"M","assistant":"A","image":"I"}""",
            """{"title":1,"groups":[],"me":"M","assistant":"A","image":"I"}""",
            """{"title":"T","groups":{},"me":"M","assistant":"A","image":"I"}""",
            """{"title":"T","groups":[{"messages":[{"role":"USER","content":"c","attachments":[{"isImage":"no","name":"n","data":"d"}]}]}],"me":"M","assistant":"A","image":"I"}""",
            // snake_case is not the wire contract.
            """{"title":"T","groups":[{"messages":[{"role":"USER","content":"c","attachments":[{"is_image":false,"name":"n","data":"d"}]}]}],"me":"M","assistant":"A","image":"I"}""",
        )
        for (bad in badRequests) {
            assertNull("sharePlainText($bad)", nativeSharePlainText(bad))
            assertNull("shareMarkdown($bad)", nativeShareMarkdown(bad))
        }
        // A well-formed minimal request is not invalid: the title alone succeeds.
        val minimal = """{"title":"T","groups":[],"me":"M","assistant":"A","image":"I"}"""
        assertEquals("T\n", nativeSharePlainText(minimal))
        assertEquals("# T\n\n", nativeShareMarkdown(minimal))
        // shareFileName is not a JSON function: JSON-looking text is an ordinary title.
        assertEquals("{}", nativeShareFileName("{}"))
        assertEquals("null", nativeShareFileName("null"))
    }

    @Test
    fun unknownRequestFieldsAreIgnoredButWrongCaseRequiredFieldsAreNot() {
        requireNative()
        val json = """
            {"future":1,"title":"T","groups":[{"futureGroup":true,"messages":[{"futureMessage":1,"role":"USER","content":"c","attachments":[{"isImage":false,"name":"f.txt","data":"d","futureAttachment":2}]}]}],"me":"M","assistant":"A","image":"I","futureTop":true}
        """.trimIndent()
        assertEquals("T\n\nM\nc\nf.txt\nd\n", nativeSharePlainText(json))
        assertEquals("# T\n\n## M\n\nc\n\n### f.txt\n\n```text\nd\n```\n\n", nativeShareMarkdown(json))
    }

    // ── File name: exact old Kotlin behaviour ─────────────────────────────────

    @Test
    fun fileNameReplacesOnlyAsciiControlsAndForbiddenCharactersAndKeepsC1Controls() {
        requireNative()
        // The old regex class: \ / : * ? " < > | plus Java's default POSIX
        // \p{Cntrl}, which is US-ASCII only: U+0000-U+001F and U+007F.
        val forbidden = "\\/:*?\"<>|"
        for (ch in forbidden) {
            assertEquals("a_b", shareFileName("a${ch}b"))
            assertEquals("x__y", shareFileName("x$ch${ch}y"))
            assertEquals("a_b", legacyShareFileName("a${ch}b"))
        }
        for (code in 0x00..0x1F) {
            val ch = code.toChar()
            assertEquals("U+%04X".format(code), "a_b", shareFileName("a${ch}b"))
            assertEquals("U+%04X".format(code), "__", shareFileName("$ch$ch"))
        }
        assertEquals("a_b", shareFileName("a\u007Fb"))
        assertEquals("__", shareFileName("\u007F\u007F"))

        // C1 controls are Unicode Cc but are NOT matched by the old Kotlin
        // regex (no UNICODE_CHARACTER_CLASS flag), so they must be kept.
        for (code in 0x80..0x9F) {
            val ch = code.toChar()
            val title = "a${ch}b"
            assertEquals("C1 U+%04X must be kept".format(code), title, shareFileName(title))
            assertEquals("C1 U+%04X must be kept".format(code), title, legacyShareFileName(title))
            assertEquals("C1-only U+%04X is not blank".format(code), ch.toString(), shareFileName(ch.toString()))
        }
        assertEquals("\u0085", shareFileName("\u0085"))
        assertEquals("\u0085a\u0085", shareFileName("\u0085a\u0085"))
        // ASCII controls are replaced before trim, so whitespace made only of
        // them becomes underscores instead of falling back to SimpleChat.
        assertEquals("___", shareFileName("   \t\n\r "))
        assertEquals("_a_", shareFileName("\ta\n"))
        assertEquals("a_", shareFileName(" a\t"))
        assertEquals("a _", shareFileName(" a \n "))
        assertEquals("___", legacyShareFileName("   \t\n\r "))
    }

    @Test
    fun fileNameTrimsKotlinWhitespaceButNotLookalikes() {
        requireNative()
        // Character.isWhitespace || Character.isSpaceChar on the test JDK:
        // U+0009-U+000D, U+001C-U+001F, U+0020, U+00A0, U+1680,
        // U+2000-U+200A, U+2028, U+2029, U+202F, U+205F, U+3000.
        val whitespace = listOf(
            "\u0020", "\u00A0", "\u1680", "\u2000", "\u2001", "\u2002", "\u2003", "\u2004", "\u2005",
            "\u2006", "\u2007", "\u2008", "\u2009", "\u200A", "\u2028", "\u2029", "\u202F", "\u205F", "\u3000",
        )
        for (ch in whitespace) {
            val code = ch[0].code
            assertEquals("trim U+%04X".format(code), "ab", shareFileName("${ch}ab$ch"))
            assertEquals("inner U+%04X".format(code), "a${ch}b", shareFileName("a${ch}b"))
            assertEquals("trim U+%04X".format(code), "ab", legacyShareFileName("${ch}ab$ch"))
        }
        assertEquals("a b", shareFileName("  a b  "))
        assertEquals("a", shareFileName("\u3000\u00A0\u2003a\u2003\u00A0\u3000"))
        // Not whitespace to Kotlin; kept at the edges and not blank.
        for (ch in listOf('\u0085', '\u180E', '\u200B', '\u2060', '\uFEFF', '\u00AD')) {
            val wrapped = "${ch}ab$ch"
            assertEquals("U+%04X must not be trimmed".format(ch.code), wrapped, shareFileName(wrapped))
            assertEquals(wrapped, legacyShareFileName(wrapped))
            assertEquals("U+%04X is not blank".format(ch.code), ch.toString(), shareFileName(ch.toString()))
        }
        // ASCII controls in the "whitespace" set are replaced first, not trimmed.
        assertEquals("_a_", shareFileName("\u000B" + "a\u000B"))
        assertEquals("__", shareFileName("\u001C\u001F"))
    }

    @Test
    fun fileNameTrimsDotsOnlyAfterWhitespaceTrimAndOnlyAtTheEnds() {
        requireNative()
        val cases = listOf(
            "..title.." to "title",
            "...title" to "title",
            "title..." to "title",
            "..a..b.." to "a..b",
            " .a. " to "a",
            ".a" to "a",
            "..." to "SimpleChat",
            " . . " to "SimpleChat",
            ".. . .." to " . ",
            " . title . " to " title ",
            "\u3000\u00A0.\u2028.\u00A0 " to "SimpleChat",
            "。title。" to "。title。",
            "\u2024title\u2024" to "\u2024title\u2024",
        )
        for ((title, expected) in cases) {
            assertEquals("title=$title", expected, shareFileName(title))
            assertEquals("legacy title=$title", expected, legacyShareFileName(title))
        }
        // ". ".repeat(80) -> trim() drops the final space, trim('.') drops the
        // first and last dot, take(70) keeps 70 alternating units.
        assertEquals(" .".repeat(35), shareFileName(". ".repeat(80)))
        assertEquals(shareFileName(". ".repeat(80)), legacyShareFileName(". ".repeat(80)))
    }

    @Test
    fun fileNameFallsBackToSimpleChatOnlyWhenTheFinalUnitsAreBlank() {
        requireNative()
        val defaults = listOf(
            "", " ", "\u3000\u00A0", ".", "...", " . . ", " \u3000.\u2028.\u00A0 ",
            "\u2028\u2029\u2007", ".".repeat(80), " ".repeat(200),
        )
        for (title in defaults) {
            assertEquals("title=$title", "SimpleChat", shareFileName(title))
            assertEquals("legacy title=$title", "SimpleChat", legacyShareFileName(title))
        }
        // Not defaults: a non-blank unit survives somewhere.
        assertEquals("a".repeat(69), shareFileName("a".repeat(69) + "." + " ".repeat(100)))
        assertEquals(" ".repeat(10) + "x", shareFileName("." + " ".repeat(10) + "x"))
        assertEquals(" . ", shareFileName(".. . .."))
        assertEquals("a", shareFileName(" .a. "))
        assertEquals(" a ", shareFileName(" . a . "))
    }

    @Test
    fun fileNameTakesSeventyUtf16UnitsAcrossEmojiAndCombiningBoundaries() {
        requireNative()
        val seventy = "a".repeat(70)
        assertEquals(seventy, shareFileName(seventy))
        assertEquals(seventy, shareFileName("${seventy}b"))
        assertEquals(seventy, shareFileName("${seventy}bcd"))
        assertEquals(seventy, shareFileName("$seventy . "))

        // 35 emoji = exactly 70 UTF-16 units; the 36th unit is cut.
        val emoji70 = "😀".repeat(35)
        assertEquals(70, emoji70.length)
        assertEquals(emoji70, shareFileName(emoji70))
        assertEquals(emoji70, shareFileName("${emoji70}x"))

        // 34 emoji + 3 ASCII = 71 units -> 34 emoji + 2 ASCII.
        assertEquals("😀".repeat(34) + "ab", shareFileName("😀".repeat(34) + "abc"))

        // 69 ASCII + emoji = 71 units -> take(70) keeps the lone high surrogate.
        val cutTitle = "a".repeat(69) + "😀"
        assertEquals(71, cutTitle.length)
        val cut = shareFileName(cutTitle)
        assertEquals(70, cut.length)
        assertEquals("a".repeat(69), cut.substring(0, 69))
        assertEquals('\uD83D', cut[69])
        assertTrue(cut.last().isHighSurrogate())
        assertEquals("legacy must keep the same lone surrogate", cut, legacyShareFileName(cutTitle))
        // Surrounding whitespace/dots are trimmed before the same cut.
        assertEquals(cut, shareFileName("  ${"a".repeat(69)}😀.  "))
        assertEquals(cut, legacyShareFileName("  ${"a".repeat(69)}😀.  "))

        // 68 ASCII + emoji + 'b' = 71 units -> the full emoji fits in 70 units.
        assertEquals("a".repeat(68) + "😀", shareFileName("a".repeat(68) + "😀b"))

        // Combining marks are their own UTF-16 units: not normalized, cut like
        // any other unit.
        assertEquals("e\u0301".repeat(35), shareFileName("e\u0301".repeat(40)))
        assertEquals("a".repeat(69) + "e", shareFileName("a".repeat(69) + "e\u0301"))
        assertEquals("e\u0301", shareFileName("e\u0301"))
        assertFalse(shareFileName("e\u0301") == shareFileName("\u00E9"))

        // Below the limit: emoji / non-BMP / ZWJ sequences are preserved whole.
        assertEquals("你好，世界 🌍 e\u0301 𠀀 𐍈", shareFileName("  你好，世界 🌍 e\u0301 𠀀 𐍈  "))
        assertEquals("👨‍👩‍👧‍👦 family", shareFileName("👨‍👩‍👧‍👦 family"))
        assertEquals("😀😀😀", shareFileName("😀😀😀"))
    }

    @Test
    fun fileNameMatchesTheOldKotlinForEveryBmpCodeUnit() {
        requireNative()
        for (code in 0..0xFFFF) {
            val ch = code.toChar()
            val label = "U+%04X".format(code)
            // Wrapped: checks replace (illegal chars), trim on both ends
            // (whitespace / '.') and pass-through (everything else, including
            // lone surrogates and C1 controls).
            val wrapped = "${ch}a$ch"
            assertEquals("wrapped $label", legacyShareFileName(wrapped), shareFileName(wrapped))
            // Alone: '.' and whitespace fall back to SimpleChat; an illegal
            // char becomes "_"; everything else stays itself.
            val only = ch.toString()
            assertEquals("alone $label", legacyShareFileName(only), shareFileName(only))
            // Internal: replace must not trim or reorder.
            val inner = "a${ch}b"
            assertEquals("inner $label", legacyShareFileName(inner), shareFileName(inner))
        }
    }

    @Test
    fun fileNameMatchesTheOldKotlinOnDeterministicRandomTitles() {
        requireNative()
        val random = Random(20261223)
        val pieces = listOf(
            "a", "Z", "0", "中", "文", " ", "  ", "\t", "\n", "\r", "\u0000", "\u0007", "\u001F", "\u007F",
            "\u0085", "\u0080", "\u009F", "\u00A0", "\u1680", "\u2000", "\u200A", "\u200B", "\u2028",
            "\u2029", "\u202F", "\u205F", "\u3000", "\uFEFF", "\u180E", ".", "..", "...", "/", "\\", ":",
            "*", "?", "\"", "<", ">", "|", "#", "`", "😀", "𠀀", "e\u0301", "👨‍👩‍👧‍👦",
        )
        val surrogates = listOf('\uD83D', '\uDE00', '\uD800', '\uDC00', '\uDBFF', '\uDFFF')
        for (iteration in 0 until 700) {
            val builder = StringBuilder()
            if (iteration % 7 == 0) {
                // Titles around the 70-unit boundary with emoji/combining cuts.
                builder.append("a".repeat(60 + random.nextInt(12)))
                builder.append(pieces[random.nextInt(pieces.size)])
                builder.append("😀e\u0301".repeat(1 + random.nextInt(4)))
            } else {
                repeat(random.nextInt(14)) { builder.append(pieces[random.nextInt(pieces.size)]) }
            }
            if (iteration % 11 == 0) {
                repeat(1 + random.nextInt(3)) { builder.append(surrogates[random.nextInt(surrogates.size)]) }
            }
            val title = builder.toString()
            assertEquals(
                "iteration $iteration title=${title.map { "%04X".format(it.code) }}",
                legacyShareFileName(title),
                shareFileName(title),
            )
        }
    }

    // ── Plain text ────────────────────────────────────────────────────────────

    @Test
    fun plainTextMatchesTheOldBuildStringCharacterForCharacter() {
        requireNative()
        val document = canonicalDocument()
        val expected = "标题\n第二行\n" +
            "\n我\n问题\n第二行\n" +
            "图片附件: photo.png\n" +
            "notes.txt\n文件内容\n第二行\n" +
            "\nAI\n回答😀\n" +
            "a.md\n```\ncode\n```\n" +
            "\nAI\n\n"
        assertEquals(expected, sharedPlainText(document, me, assistant, imageLabel))
        assertEquals(expected, legacySharedPlainText(document, me, assistant, imageLabel))
    }

    @Test
    fun plainTextEmptyDocumentIsTitlePlusNewlineAndGroupsAreFlattened() {
        requireNative()
        assertEquals("\n", sharedPlainText(exportDocument("", emptyList()), me, assistant, imageLabel))
        assertEquals("Title\n", sharedPlainText(exportDocument("Title", emptyList()), me, assistant, imageLabel))
        assertEquals(
            "Title\n",
            sharedPlainText(exportDocument("Title", emptyList(), emptyList()), me, assistant, imageLabel),
        )
        assertEquals(
            "plain text keeps the title verbatim",
            " \n",
            sharedPlainText(exportDocument(" ", emptyList()), me, assistant, imageLabel),
        )

        val m1 = user("u1", "c1")
        val m2 = answer("a1", "c2")
        val flat = exportDocument("T", listOf(m1, m2))
        val split = exportDocument("T", listOf(m1), emptyList(), listOf(m2), emptyList())
        val expected = "T\n\n我\nc1\n\nAI\nc2\n"
        assertEquals(expected, sharedPlainText(flat, me, assistant, imageLabel))
        assertEquals(expected, sharedPlainText(split, me, assistant, imageLabel))
        assertEquals(expected, legacySharedPlainText(split, me, assistant, imageLabel))
    }

    @Test
    fun plainTextUsesTheUserLabelOnlyForTheExactUserRole() {
        requireNative()
        for (role in listOf(MessageRole.ASSISTANT, MessageRole.USER)) {
            val document = exportDocument("T", listOf(UiMessage("m", role, "c")))
            val label = if (role == MessageRole.USER) me else assistant
            assertEquals("T\n\n$label\nc\n", sharedPlainText(document, me, assistant, imageLabel))
            assertEquals(
                "T\n\n$label\nc\n",
                legacySharedPlainText(document, me, assistant, imageLabel),
            )
        }
    }

    @Test
    fun plainTextAttachmentLinesUseImageLabelOrFileNameAndFileBody() {
        requireNative()
        val document = exportDocument(
            "T",
            listOf(
                user(
                    "u1",
                    "c",
                    listOf(
                        imageFile("photo.png", "SECRET_IMAGE_BASE64"),
                        textFile("a\nb.txt", "line1\r\nline2"),
                        imageFile("p\nq.png", "ignored"),
                        textFile("empty.txt", ""),
                    ),
                ),
            ),
        )
        val expected = "T\n\n我\nc\n" +
            "图片附件: photo.png\n" +
            "a\nb.txt\nline1\r\nline2\n" +
            "图片附件: p\nq.png\n" +
            "empty.txt\n\n"
        assertEquals(expected, sharedPlainText(document, me, assistant, imageLabel))
        assertEquals(expected, legacySharedPlainText(document, me, assistant, imageLabel))
        assertFalse(sharedPlainText(document, me, assistant, imageLabel).contains("SECRET"))
        assertFalse(sharedPlainText(document, me, assistant, imageLabel).contains("ignored"))
    }

    @Test
    fun plainTextPreservesContentNewlinesAndNeverLeaksPrivateMetadata() {
        requireNative()
        val document = exportDocument(
            "a\r\nb",
            listOf(
                user("u1", "a\n").copy(reasoning = "PRIVATE_THINKING", model = "PRIVATE_MODEL", errorMessage = "PRIVATE_ERROR"),
                answer("a1", "\n\n").copy(reasoning = "PRIVATE_THINKING"),
                user("u2", "no-newline", listOf(textFile("f.txt", ""))),
            ),
        )
        val expected = "a\r\nb\n\n我\na\n\n\nAI\n\n\n\n\n我\nno-newline\nf.txt\n\n"
        assertEquals(expected, sharedPlainText(document, me, assistant, imageLabel))
        assertEquals(expected, legacySharedPlainText(document, me, assistant, imageLabel))
        assertFalse(sharedPlainText(document, me, assistant, imageLabel).contains("PRIVATE"))
    }

    @Test
    fun plainTextKeepsEmojiNulAndCombiningCharactersVerbatim() {
        requireNative()
        val title = "😀\u0000e\u0301"
        val content = "中\u0000文😀\u200D👩\u200D👩"
        val name = "😀\u0000.txt"
        val data = "d\u0000😀"
        val document = exportDocument(title, listOf(user("u1", content, listOf(textFile(name, data)))))
        val expected = "$title\n\n我\n$content\n$name\n$data\n"
        assertEquals(expected, sharedPlainText(document, me, assistant, imageLabel))
        assertEquals(expected, legacySharedPlainText(document, me, assistant, imageLabel))
    }

    @Test
    fun plainTextMatchesTheOldBuildStringAcrossADeterministicMatrix() {
        requireNative()
        val random = Random(0x0F1E)
        repeat(60) { iteration ->
            val document = randomDocument(random)
            val labels = randomLabels(random)
            val actual = sharedPlainText(document, labels[0], labels[1], labels[2])
            val expected = legacySharedPlainText(document, labels[0], labels[1], labels[2])
            assertEquals("iteration $iteration", expected, actual)
        }
    }

    @Test
    fun plainTextLargeBodyIsNotTruncated() {
        requireNative()
        val body = "中文😀\n".repeat(20_000)
        val document = exportDocument("large", listOf(user("u1", body)))
        val expected = "large\n\n我\n$body\n"
        val text = sharedPlainText(document, me, assistant, imageLabel)
        assertEquals(expected, text)
        assertEquals(expected, legacySharedPlainText(document, me, assistant, imageLabel))
        assertTrue(text.contains(body))
    }

    // ── Markdown ──────────────────────────────────────────────────────────────

    @Test
    fun markdownMatchesTheOldWriterCharacterForCharacter() {
        requireNative()
        val document = canonicalDocument()
        val expected = "# 标题 第二行\n\n" +
            "## 我\n\n问题\n第二行\n\n" +
            "> 图片附件: photo.png\n\n" +
            "### notes.txt\n\n```text\n文件内容\n第二行\n```\n\n" +
            "## AI\n\n回答😀\n\n" +
            "### a.md\n\n````text\n```\ncode\n```\n````\n\n" +
            "---\n\n" +
            "## AI\n\n\n\n"
        val writer = StringWriter()
        writeSharedMarkdown(document, writer, me, assistant, imageLabel)
        assertEquals(expected, writer.toString())
        assertEquals(expected, legacySharedMarkdown(document, me, assistant, imageLabel))
        assertFalse(writer.toString().contains("PRIVATE"))
    }

    @Test
    fun markdownReplacesCrAndLfOnlyInTheTitleAndAttachmentNames() {
        requireNative()
        val name = "a\nb\rc\r\nd"
        val document = exportDocument(
            "a\nb\rc\r\nd\n",
            listOf(
                user(
                    "u1",
                    "x\r\ny\n",
                    listOf(imageFile(name, "ignored"), textFile(name, "body\nline")),
                ),
            ),
        )
        val expected = "# a b c  d \n\n## 我\n\nx\r\ny\n\n\n" +
            "> 图片附件: a b c  d\n\n" +
            "### a b c  d\n\n```text\nbody\nline\n```\n\n"
        val writer = StringWriter()
        writeSharedMarkdown(document, writer, me, assistant, imageLabel)
        assertEquals(expected, writer.toString())
        assertEquals(expected, legacySharedMarkdown(document, me, assistant, imageLabel))
        // Only CR and LF: tabs, NBSP and emoji stay in the title.
        val titleOnly = StringWriter()
        writeSharedMarkdown(exportDocument("\t😀\u00A0", emptyList()), titleOnly, me, assistant, imageLabel)
        assertEquals("# \t😀\u00A0\n\n", titleOnly.toString())
        // Empty title keeps the "# " prefix and the blank line.
        val empty = StringWriter()
        writeSharedMarkdown(exportDocument("", emptyList()), empty, me, assistant, imageLabel)
        assertEquals("# \n\n", empty.toString())
    }

    @Test
    fun markdownEmptyDocumentAndEmptyGroupsEmitSeparatorsByGroupIndex() {
        requireNative()
        val m1 = user("u1", "c1")
        val m2 = answer("a1", "c2")
        fun markdown(vararg groups: List<UiMessage>): String {
            val writer = StringWriter()
            val document = exportDocument("T", *groups)
            writeSharedMarkdown(document, writer, me, assistant, imageLabel)
            assertEquals(legacySharedMarkdown(document, me, assistant, imageLabel), writer.toString())
            return writer.toString()
        }
        assertEquals("# T\n\n", markdown())
        assertEquals("# T\n\n", markdown(emptyList()))
        // Empty middle group: one separator before it, one before the next group.
        assertEquals("# T\n\n## 我\n\nc1\n\n---\n\n---\n\n## AI\n\nc2\n\n", markdown(listOf(m1), emptyList(), listOf(m2)))
        // Empty first group still lets the second group's separator appear first.
        assertEquals("# T\n\n---\n\n## AI\n\nc2\n\n", markdown(emptyList(), listOf(m2)))
        // Empty last group emits its trailing separator and nothing else.
        assertEquals("# T\n\n## 我\n\nc1\n\n---\n\n", markdown(listOf(m1), emptyList()))
        // Two empty trailing groups: two separators.
        assertEquals("# T\n\n## 我\n\nc1\n\n---\n\n---\n\n", markdown(listOf(m1), emptyList(), emptyList()))
    }

    @Test
    fun markdownFenceIsMaxOfThreeAndLongestBacktickRunPlusOne() {
        requireNative()
        val run20 = "`".repeat(20)
        val cases = listOf(
            "" to 3,
            "plain body" to 3,
            "`" to 3,
            "``" to 3,
            "```" to 4,
            "````" to 5,
            "`````" to 6,
            "a`b``c```d````e" to 5,
            "```\n````\n```" to 5,
            "````x```" to 5,
            run20 to 21,
            "prefix ``````` suffix" to 8,
            "`` no close" to 3,
            "no open ``" to 3,
        )
        for ((body, count) in cases) {
            val fence = "`".repeat(count)
            val document = exportDocument("T", listOf(answer("a1", "c", listOf(textFile("f.txt", body)))))
            val expected = "# T\n\n## AI\n\nc\n\n### f.txt\n\n${fence}text\n$body\n$fence\n\n"
            val writer = StringWriter()
            writeSharedMarkdown(document, writer, me, assistant, imageLabel)
            assertEquals("body=$body", expected, writer.toString())
            assertEquals("legacy body=$body", expected, legacySharedMarkdown(document, me, assistant, imageLabel))
        }
        // Each attachment gets its own fence; a run in one body never leaks.
        val two = exportDocument(
            "T",
            listOf(answer("a1", "c", listOf(textFile("a.txt", "```"), textFile("b.txt", "plain"), imageFile("c.png", "```````")))),
        )
        val twoExpected = "# T\n\n## AI\n\nc\n\n" +
            "### a.txt\n\n````text\n```\n````\n\n" +
            "### b.txt\n\n```text\nplain\n```\n\n" +
            "> 图片附件: c.png\n\n"
        val writer = StringWriter()
        writeSharedMarkdown(two, writer, me, assistant, imageLabel)
        assertEquals(twoExpected, writer.toString())
        assertEquals(twoExpected, legacySharedMarkdown(two, me, assistant, imageLabel))
    }

    @Test
    fun markdownFileAttachmentNewlineLayoutIsUnconditional() {
        requireNative()
        fun markdownFor(data: String): String {
            val writer = StringWriter()
            val document = exportDocument("T", listOf(answer("a1", "c", listOf(textFile("f.txt", data)))))
            writeSharedMarkdown(document, writer, me, assistant, imageLabel)
            return writer.toString()
        }
        // Empty body: fence + "text\n" + "" + "\n" + fence + "\n\n".
        assertEquals("# T\n\n## AI\n\nc\n\n### f.txt\n\n```text\n\n```\n\n", markdownFor(""))
        // Body ending in '\n' gets one more '\n' before the closing fence.
        assertEquals("# T\n\n## AI\n\nc\n\n### f.txt\n\n```text\nabc\n\n```\n\n", markdownFor("abc\n"))
        // Body made only of newlines, and a body starting with CRLF.
        assertEquals("# T\n\n## AI\n\nc\n\n### f.txt\n\n```text\n\n\n\n```\n\n", markdownFor("\n\n"))
        assertEquals("# T\n\n## AI\n\nc\n\n### f.txt\n\n```text\n\r\nabc\n```\n\n", markdownFor("\r\nabc"))
        for (data in listOf("", "abc\n", "\n\n", "\r\nabc", "```\n", "\n```")) {
            assertEquals("legacy data=${data.map { it.code }}", legacySharedMarkdown(
                exportDocument("T", listOf(answer("a1", "c", listOf(textFile("f.txt", data))))),
                me, assistant, imageLabel,
            ), markdownFor(data))
        }
    }

    @Test
    fun markdownUsesTheUserLabelOnlyForTheExactUserRole() {
        requireNative()
        for (role in listOf(MessageRole.USER, MessageRole.ASSISTANT)) {
            val document = exportDocument("T", listOf(UiMessage("m", role, "c", attachments = listOf(textFile("f.txt", "d")))))
            val label = if (role == MessageRole.USER) me else assistant
            val expected = "# T\n\n## $label\n\nc\n\n### f.txt\n\n```text\nd\n```\n\n"
            val writer = StringWriter()
            writeSharedMarkdown(document, writer, me, assistant, imageLabel)
            assertEquals(expected, writer.toString())
            assertEquals(expected, legacySharedMarkdown(document, me, assistant, imageLabel))
        }
    }

    @Test
    fun markdownImageReferenceUsesLabelsAndNameVerbatimAndIgnoresImageData() {
        requireNative()
        val document = exportDocument(
            "T",
            listOf(
                user(
                    "u1",
                    "c",
                    listOf(imageFile("photo.png", "SECRET_IMAGE_BASE64`````")),
                ),
            ),
        )
        // Labels are emitted verbatim, including newlines: only the title and
        // attachment names go through the CR/LF→space replacement.
        val labelsDocument = MessageShareDocument(
            title = "T",
            groups = listOf(MessageShareGroup("g", listOf(user("u1", "c", listOf(imageFile("photo.png", "SECRET")))), available = true)),
        )
        val writer = StringWriter()
        writeSharedMarkdown(labelsDocument, writer, "Me\nX", "A\nB", "图\n片")
        val expected = "# T\n\n## Me\nX\n\nc\n\n> 图\n片: photo.png\n\n"
        assertEquals(expected, writer.toString())
        assertEquals(expected, legacySharedMarkdown(labelsDocument, "Me\nX", "A\nB", "图\n片"))

        val imageOnly = StringWriter()
        writeSharedMarkdown(document, imageOnly, me, assistant, imageLabel)
        assertEquals("# T\n\n## 我\n\nc\n\n> 图片附件: photo.png\n\n", imageOnly.toString())
        assertFalse(imageOnly.toString().contains("SECRET"))
        assertFalse(imageOnly.toString().contains("``"))
    }

    @Test
    fun markdownKeepsEmojiNulAndCombiningContentVerbatim() {
        requireNative()
        val title = "😀\u0000e\u0301"
        val content = "中\u0000文😀\u200D👩\u200D👩\r\n"
        val name = "😀\u0000.txt"
        val data = "d\u0000😀"
        val document = exportDocument(title, listOf(user("u1", content, listOf(textFile(name, data)))))
        val expected = "# $title\n\n## 我\n\n$content\n\n### $name\n\n```text\n$data\n```\n\n"
        val writer = StringWriter()
        writeSharedMarkdown(document, writer, me, assistant, imageLabel)
        assertEquals(expected, writer.toString())
        assertEquals(expected, legacySharedMarkdown(document, me, assistant, imageLabel))
    }

    @Test
    fun markdownMatchesTheOldWriterAcrossADeterministicMatrix() {
        requireNative()
        val random = Random(0x0E71)
        repeat(60) { iteration ->
            val document = randomDocument(random)
            val labels = randomLabels(random)
            val actual = StringWriter().also { writeSharedMarkdown(document, it, labels[0], labels[1], labels[2]) }.toString()
            val expected = legacySharedMarkdown(document, labels[0], labels[1], labels[2])
            assertEquals("iteration $iteration", expected, actual)
        }
    }

    @Test
    fun markdownLargeBodyIsNotTruncated() {
        requireNative()
        val body = "中文😀\n".repeat(20_000)
        val document = exportDocument("large", listOf(user("u1", body)))
        val expected = "# large\n\n## 我\n\n$body\n\n"
        val writer = StringWriter()
        writeSharedMarkdown(document, writer, me, assistant, imageLabel)
        assertEquals(expected, writer.toString())
        assertEquals(expected, legacySharedMarkdown(document, me, assistant, imageLabel))
    }

    // ── Failure policy + statelessness ────────────────────────────────────────

    @Test
    fun fileNameWrapperKeepsLoneSurrogatesThatCannotCrossTheUniFfiStringBoundary() {
        requireNative()
        // A UniFFI String is UTF-8 on the wire: the generated shareFileName
        // rejects a title with a lone surrogate, and a take(70) cut that splits
        // a surrogate pair comes back as U+FFFD. The public wrapper maps
        // surrogate code units around the call, so the old raw-UTF-16 behavior
        // (including the lone high surrogate at the 70-unit cut) is preserved.
        val cut = "a".repeat(69) + "😀"
        assertEquals("a".repeat(69) + "\uD83D", shareFileName(cut))
        assertEquals("legacy must keep the same lone surrogate", legacyShareFileName(cut), shareFileName(cut))
        for (title in listOf(
            "\uD83D",
            "a\uD83Db",
            " . \uD83D. ",
            "  .  \uDE00  ",
            "\uD800\uD83D\uDC00\uDFFF",
            "a".repeat(69) + "\uD800",
            "a".repeat(69) + "\uD83D\uDE00",
        )) {
            assertEquals(
                "title=${title.map { "%04X".format(it.code) }}",
                legacyShareFileName(title),
                shareFileName(title),
            )
        }
        // The generated function itself is the UTF-8 boundary: a bare call is
        // lossy at the cut, which is why the wrapper adapts surrogate units.
        assertEquals("a".repeat(69) + "\uFFFD", nativeShareFileName(cut))
    }

    @Test
    fun nullNativeResultsAreRejectedInsteadOfReturningEmptyText() {
        // Rust answers None for an invalid request; the generated functions are
        // nullable and the helper maps null to a named IllegalStateException.
        // (The generated null path itself is covered by
        // invalidRequestsReturnNullFromTheGeneratedFunctions.)
        for ((operation, functionName) in listOf(
            "shareFileName" to "com.simplechat.core.shareFileName",
            "sharedPlainText" to "com.simplechat.core.sharePlainText",
            "sharedMarkdown" to "com.simplechat.core.shareMarkdown",
        )) {
            val failure = assertThrows(IllegalStateException::class.java) {
                requireShareExportResult(operation, functionName, null)
            }
            assertTrue(failure.message!!.contains(operation))
            assertTrue(failure.message!!.contains(functionName))
            assertTrue(failure.message!!.contains("returned null"))
            assertTrue(failure.message!!.contains("only implementation"))
            // A non-null result is passed through untouched (empty is not null).
            assertEquals("", requireShareExportResult(operation, functionName, ""))
            assertEquals("value", requireShareExportResult(operation, functionName, "value"))
        }
    }

    @Test
    fun statelessExportsDoNotRetainStateBetweenCalls() {
        requireNative()
        val docA = exportDocument("Alpha", listOf(user("u1", "one", listOf(textFile("a.txt", "A")))))
        val docB = exportDocument("Beta\nline", listOf(answer("a1", "two", listOf(imageFile("b.png", "x")))))
        val plainA = sharedPlainText(docA, me, assistant, imageLabel)
        val mdA = StringWriter().also { writeSharedMarkdown(docA, it, me, assistant, imageLabel) }.toString()
        val nameA = shareFileName("Alpha")
        // Interleaved calls with other inputs do not leak state; repeating a
        // call gives the same answer.
        assertEquals("Beta\nline\n\nAI\ntwo\n图片附件: b.png\n", sharedPlainText(docB, me, assistant, imageLabel))
        assertEquals(
            "# Beta line\n\n## AI\n\ntwo\n\n> 图片附件: b.png\n\n",
            StringWriter().also { writeSharedMarkdown(docB, it, me, assistant, imageLabel) }.toString(),
        )
        assertEquals("Beta_line", shareFileName("Beta\nline"))
        assertEquals(plainA, sharedPlainText(docA, me, assistant, imageLabel))
        assertEquals(mdA, StringWriter().also { writeSharedMarkdown(docA, it, me, assistant, imageLabel) }.toString())
        assertEquals(nameA, shareFileName("Alpha"))
        assertEquals("\n", sharedPlainText(exportDocument("", emptyList()), me, assistant, imageLabel))
        assertEquals("# \n\n", StringWriter().also { writeSharedMarkdown(exportDocument("", emptyList()), it, me, assistant, imageLabel) }.toString())
        assertEquals("SimpleChat", shareFileName(""))
    }

    @Test
    fun concurrentShareExportsAreIndependentAndThreadSafe() {
        requireNative()
        val doc = canonicalDocument()
        val expectedName = shareFileName("  我的/聊天: \"记录\"?  ")
        val expectedText = sharedPlainText(doc, me, assistant, imageLabel)
        val expectedMarkdown = StringWriter().also { writeSharedMarkdown(doc, it, me, assistant, imageLabel) }.toString()
        val errors = ConcurrentLinkedQueue<Throwable>()
        val threads = (0 until 4).map { worker ->
            Thread {
                try {
                    repeat(40) { iteration ->
                        val title = "  Worker$worker/迭代$iteration  "
                        assertEquals(
                            "Worker${worker}_迭代$iteration",
                            shareFileName(title),
                        )
                        assertEquals(expectedText, sharedPlainText(doc, me, assistant, imageLabel))
                        assertEquals(
                            expectedMarkdown,
                            StringWriter().also { writeSharedMarkdown(doc, it, me, assistant, imageLabel) }.toString(),
                        )
                        assertEquals(expectedName, shareFileName("  我的/聊天: \"记录\"?  "))
                    }
                } catch (failure: Throwable) {
                    errors.add(failure)
                }
            }.also { it.start() }
        }
        threads.forEach { it.join(60_000) }
        assertTrue("worker thread did not finish", threads.none { it.isAlive })
        assertTrue("concurrent export failures: $errors", errors.isEmpty())
    }

    // ── Deterministic document generators for the equivalence matrices ───────

    private val textPieces = listOf(
        "a", "Z", "0", "中", "文", " ", "  ", "\n", "\r\n", "\r", "\t", "`", "``", "```", "````", "`````",
        "/", "\\", ":", "*", "?", "\"", "<", ">", "|", ".", "..", "\u0000", "\u001F", "\u007F", "\u0085",
        "\u0080", "\u009F", "\u00A0", "\u1680", "\u2000", "\u200B", "\u2028", "\u2029", "\u202F", "\u205F",
        "\u3000", "\uFEFF", "~", "#", "---", "text", "😀", "𠀀", "e\u0301", "👨‍👩‍👧‍👦",
    )

    private fun randomText(random: Random, maxPieces: Int = 8): String = buildString {
        repeat(random.nextInt(maxPieces + 1)) { append(textPieces[random.nextInt(textPieces.size)]) }
    }

    private fun randomAttachment(random: Random): Attachment {
        val isImage = random.nextBoolean()
        return if (isImage) imageFile(randomText(random, 4), randomText(random, 4))
        else textFile(randomText(random, 4), randomText(random, 8))
    }

    private fun randomDocument(random: Random): MessageShareDocument {
        val title = if (random.nextInt(8) == 0) "" else randomText(random, 6)
        val groupCount = random.nextInt(4) // 0..3 groups
        val groups = (0 until groupCount).map {
            val messageCount = random.nextInt(4) // 0..3 messages per group (empty groups included)
            (0 until messageCount).map { index ->
                val role = when (random.nextInt(5)) {
                    0 -> MessageRole.ASSISTANT
                    1, 2 -> MessageRole.USER
                    else -> MessageRole.ASSISTANT
                }
                UiMessage(
                    id = "m-$index",
                    role = role,
                    content = randomText(random, 8),
                    attachments = (0 until random.nextInt(4)).map { randomAttachment(random) },
                    parentId = randomText(random, 2),
                    variantCount = 1 + random.nextInt(3),
                    deletedNavigation = random.nextBoolean(),
                    status = if (random.nextInt(6) == 0) MessageStatus.ERROR else MessageStatus.DONE,
                    reasoning = randomText(random, 4),
                    model = randomText(random, 2),
                    errorMessage = randomText(random, 2),
                )
            }
        }
        return MessageShareDocument(
            title = title,
            groups = groups.mapIndexed { index, messages -> MessageShareGroup("g-$index", messages, available = true) },
        )
    }

    private fun randomLabels(random: Random): List<String> = listOf(
        if (random.nextInt(5) == 0) "" else randomText(random, 2),
        if (random.nextInt(5) == 0) "" else randomText(random, 2),
        if (random.nextInt(5) == 0) "" else randomText(random, 2),
    )
}
