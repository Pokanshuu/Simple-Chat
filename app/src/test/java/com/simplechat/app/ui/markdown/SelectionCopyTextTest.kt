package com.simplechat.app.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pure-JVM tests for selection copy-text formatting (formerly Rust
 * `chat_ui::selection_copy_text`, 1 JNI `markdownSelectionCopyText`).
 *
 * `selectionCopyText` runs `normalizeHtml` first and then the pure-Kotlin
 * `markdownSelectionCopyText` pass; the former Rust tests called the pass
 * directly, so each port below asserts both entry points where the input is
 * already Markdown. Preserves the two original Kotlin tests and adds the 3
 * Rust tests one-for-one plus boundary coverage.
 */
class SelectionCopyTextTest {
    // ── Original Kotlin tests (kept) ─────────────────────────────────────────

    @Test
    fun paragraphsAndListsKeepReadableSpacingAndDepth() {
        val source = "Intro\n\n- First\n  - Nested\n\n**End**"
        val expected = "Intro\n\n\u00b7 First\n  \u00b7 Nested\n\nEnd"
        assertEquals(expected, selectionCopyText(source))
        // Rust port: the pure pass on already-normalized Markdown.
        assertEquals(expected, markdownSelectionCopyText(source))
    }

    @Test
    fun htmlTagsAreRemovedButContentsRemain() {
        assertEquals("Hello world", selectionCopyText("<p>Hello <b>world</b></p>"))
    }

    // ── Rust port: selection_copy_text.rs (3 tests) ──────────────────────────

    @Test
    fun htmlRemnantsLinksImagesEmphasisAndHeadingsAreCleaned() {
        // Raw HTML remnants are stripped even before normalizeHtml runs.
        assertEquals("Hello world", markdownSelectionCopyText("<p>Hello <b>world</b></p>"))
        assertEquals(
            "Title\n\n\u00b7 link\n\u00b7 alt and old code",
            markdownSelectionCopyText("## Title\n\n- [link](https://x)\n- ![alt](img.png) and ~~old~~ `code`"),
        )
        assertEquals(
            "1. one\n2. two\n\n  1. nested",
            markdownSelectionCopyText("1. one\n2) two\n\n  1. nested"),
        )
    }

    @Test
    fun fencedCodeIsPreservedAndBulletsCanFollowParagraphs() {
        val source = "Intro\n```kotlin\nval a = 1  \n\n**keep**\n```\nafter\n- item"
        val expected = "Intro\n```kotlin\nval a = 1  \n\n**keep**\n```\nafter\n\n\u00b7 item"
        assertEquals(expected, markdownSelectionCopyText(source))
        assertEquals(expected, selectionCopyText(source))
        assertEquals("", markdownSelectionCopyText("   \n\n  "))
    }

    // ── Boundary coverage (pure pass) ────────────────────────────────────────

    @Test
    fun headingsDropOnlyOneToSixHashesWithWhitespaceAndUpToThreeIndentSpaces() {
        assertEquals("H1", markdownSelectionCopyText("# H1"))
        assertEquals("H6", markdownSelectionCopyText("###### H6"))
        // Seven hashes, no separating whitespace, or >3 leading spaces: untouched.
        assertEquals("####### not heading", markdownSelectionCopyText("####### not heading"))
        assertEquals("#nospace", markdownSelectionCopyText("#nospace"))
        // Leading spaces on a non-first line survive; the final output trim only
        // removes them when the line is the whole input.
        assertEquals("x\n    # four spaces", markdownSelectionCopyText("x\n    # four spaces"))
        // Up to three leading spaces are allowed and removed with the heading.
        assertEquals("two", markdownSelectionCopyText("  ## two"))
        // A heading marker with nothing after it collapses to nothing.
        assertEquals("", markdownSelectionCopyText("# "))
    }

    @Test
    fun bulletsAndOrderedItemsConvertWithDepthPreserved() {
        // `-`, `+`, `*`, `•` all become "· "; two indent spaces keep one level.
        assertEquals(
            "\u00b7 dash\n\u00b7 plus\n\u00b7 star\n\u00b7 dot\n    \u00b7 deep",
            markdownSelectionCopyText("- dash\n+ plus\n* star\n• dot\n    - deep"),
        )
        // A marker without following whitespace is ordinary text.
        assertEquals("-nospace", markdownSelectionCopyText("-nospace"))
        assertEquals("+nospace", markdownSelectionCopyText("+nospace"))
        // Ordered items keep their original digits and normalize `)` to `.`.
        assertEquals(
            "1. one\n2. two\n10. ten",
            markdownSelectionCopyText("1. one\n2) two\n10. ten"),
        )
        assertEquals("3.three", markdownSelectionCopyText("3.three"))
        // Nested ordered depth: two spaces per two indent spaces. Start with a
        // list item so the paragraph→list blank-line rule does not apply and the
        // first line's indent is not consumed by the final output trim.
        assertEquals("1. one\n  1. nested", markdownSelectionCopyText("1. one\n  1. nested"))
        assertEquals("1. one\n    1. deep", markdownSelectionCopyText("1. one\n    1. deep"))
    }

    @Test
    fun linksImagesHtmlAndPairedEmphasisAreCleanedInOrder() {
        // Images take their alt text; links take their text; empty-alt image vanishes.
        assertEquals("alt", markdownSelectionCopyText("![alt](img.png)"))
        assertEquals("", markdownSelectionCopyText("![](img.png)"))
        assertEquals("label", markdownSelectionCopyText("[label](https://example.com/x)"))
        // A URL containing `)` ends at the first `)`: the remainder is kept verbatim.
        assertEquals("label)", markdownSelectionCopyText("[label](https://example.com/a(b))"))
        // An empty link label or missing parts stay verbatim.
        assertEquals("[](https://x)", markdownSelectionCopyText("[](https://x)"))
        assertEquals("![alt](img.png", markdownSelectionCopyText("![alt](img.png"))
        assertEquals("[text](", markdownSelectionCopyText("[text]("))
        // A stray `<` with no later `>` stays; a `<...>` span is removed.
        assertEquals("a < b", markdownSelectionCopyText("a < b"))
        assertEquals("a  c", markdownSelectionCopyText("a < b > c"))
        // Paired markers: backticks (1..3), `*`/`_` (1..2), and `~~`.
        assertEquals("bold italic code strike", markdownSelectionCopyText("**bold** _italic_ `code` ~~strike~~"))
        assertEquals("bold", markdownSelectionCopyText("__bold__"))
        assertEquals("2 * 3 = 6", markdownSelectionCopyText("2 * 3 = 6"))
        assertEquals("**unclosed", markdownSelectionCopyText("**unclosed"))
        // Inline code markers are removed pairwise; content (including "- x") stays.
        assertEquals("run - x now", markdownSelectionCopyText("run `- x` now"))
    }

    @Test
    fun fencesPreserveContentVerbatimAndToggleOnBothMarkerStyles() {
        val source = "~~~md\n# not a heading\n- not a bullet\n**keep**  \n\n~~~\n- after"
        val expected = "~~~md\n# not a heading\n- not a bullet\n**keep**  \n\n~~~\n\n\u00b7 after"
        assertEquals(expected, markdownSelectionCopyText(source))
        // An unclosed fence keeps the rest of the document verbatim.
        assertEquals("a\n```\n# raw\n- raw", markdownSelectionCopyText("a\n```\n# raw\n- raw"))
        // Fence lines themselves are trimmed of surrounding whitespace.
        assertEquals("x\n```\ny\n```", markdownSelectionCopyText("x\n   ```   \ny\n  ```  "))
        // A fence line resets list continuity, so a following list gets a blank line.
        assertEquals(
            "```\ncode\n```\n\n\u00b7 item",
            markdownSelectionCopyText("```\ncode\n```\n- item"),
        )
    }

    @Test
    fun blankLinesCollapseAndListSpacingMatchesTheOldRules() {
        // Multiple blank lines collapse to one separator.
        assertEquals("a\n\nb", markdownSelectionCopyText("a\n\n\n\nb"))
        // A list following non-list text gets exactly one blank line.
        assertEquals("Intro\n\n\u00b7 one\n\u00b7 two", markdownSelectionCopyText("Intro\n- one\n- two"))
        // No blank line before the first list when there is no preceding text.
        assertEquals("\u00b7 one", markdownSelectionCopyText("- one"))
        // Ordered items after a paragraph also get a blank line; consecutive items do not.
        assertEquals("Intro\n\n1. one\n2. two", markdownSelectionCopyText("Intro\n1. one\n2. two"))
        // Whitespace-only lines are blank; non-blank lines keep their own leading/
        // trailing spaces (only the overall result is trimmed, as before).
        assertEquals("", markdownSelectionCopyText("   \n\t\n  "))
        assertEquals("a  \n\n b", markdownSelectionCopyText("  a  \n \n\t\n b  "))
        // CRLF line endings are normalized (split on \n, trailing \r stripped).
        assertEquals("Intro\n\n\u00b7 item", markdownSelectionCopyText("Intro\r\n\r\n- item\r\n"))
    }

    @Test
    fun htmlNormalizeStillRunsBeforeThePurePass() {
        // normalizeHtml converts HTML to Markdown; the pure pass then cleans it.
        assertEquals("Hello world", selectionCopyText("<p>Hello <b>world</b></p>"))
        assertEquals("A B", selectionCopyText("<div>A <i>B</i></div>"))
        // `selectionCopyText` keeps its signature and runs normalizeHtml first.
        assertEquals(markdownSelectionCopyText(normalizeHtml("**End**")), selectionCopyText("**End**"))
    }
}
