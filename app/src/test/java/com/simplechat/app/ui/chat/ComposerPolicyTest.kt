package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the composer visibility/primary-action policy formerly
 * provided by Rust `chat_ui::composer` (2 Rust tests ported one-for-one plus
 * branch coverage for every flag).
 */
class ComposerPolicyTest {
    private fun state(
        hasText: Boolean = false,
        hasContent: Boolean = false,
        attachments: Int = 0,
        allowed: Boolean = false,
        generating: Boolean = false,
        recording: Boolean = false,
        voice: Boolean = false,
        expanded: Boolean = false,
        focused: Boolean = false,
        lines: Int = 0,
        thinking: Boolean = false,
        search: Boolean = false,
    ): ComposerView = composerView(
        hasText = hasText,
        hasContent = hasContent,
        attachments = attachments,
        allowed = allowed,
        generating = generating,
        recording = recording,
        voice = voice,
        expanded = expanded,
        focused = focused,
        lines = lines,
        thinking = thinking,
        search = search,
    )

    // ── Rust port: composer.rs (2 tests) ─────────────────────────────────────

    @Test
    fun stopWinsOverDisabledInput() {
        for (canSubmit in listOf(true, false)) {
            for (hasContent in listOf(true, false)) {
                for (attachments in listOf(0, 1)) {
                    val s = state(hasContent = hasContent, attachments = attachments, allowed = canSubmit)
                    assertEquals(
                        canSubmit && (hasContent || attachments > 0),
                        s.primary == ComposerPrimaryAction.Send,
                    )
                    assertEquals(
                        ComposerPrimaryAction.Stop,
                        state(
                            hasContent = hasContent,
                            attachments = attachments,
                            allowed = canSubmit,
                            generating = true,
                        ).primary,
                    )
                }
            }
        }
    }

    @Test
    fun whitespaceReservesSelectionGesture() {
        val s = state(voice = true, allowed = true)
        assertTrue(s.offerRecord)
        val spaces = state(hasText = true, lines = 4, voice = true, allowed = true)
        assertFalse(spaces.offerRecord)
        assertTrue(spaces.offerExpand)
        assertEquals(ComposerPrimaryAction.Disabled, spaces.primary)
        assertFalse(
            state(hasText = true, lines = 4, voice = true, allowed = true, recording = true).offerExpand,
        )
        assertFalse(state(voice = true, allowed = true, focused = true).offerRecord)
        assertTrue(state(voice = true, allowed = true, search = true).toolsActive)
    }

    // ── Branch coverage ──────────────────────────────────────────────────────

    @Test
    fun primaryActionCoversStopSendAndDisabled() {
        // Stop wins even when Send would otherwise apply.
        assertEquals(ComposerPrimaryAction.Stop, state(allowed = true, hasContent = true, generating = true).primary)
        assertEquals(ComposerPrimaryAction.Stop, state(generating = true).primary)
        // Send needs submit permission and (content or attachments).
        assertEquals(ComposerPrimaryAction.Send, state(allowed = true, hasContent = true).primary)
        assertEquals(ComposerPrimaryAction.Send, state(allowed = true, attachments = 1).primary)
        assertEquals(ComposerPrimaryAction.Disabled, state(allowed = false, hasContent = true).primary)
        assertEquals(ComposerPrimaryAction.Disabled, state(allowed = true).primary)
        assertEquals(ComposerPrimaryAction.Disabled, state(allowed = true, hasContent = false, attachments = 0).primary)
        // hasText alone is not content (whitespace-only input cannot be sent).
        assertEquals(ComposerPrimaryAction.Disabled, state(hasText = true, hasContent = false, allowed = true).primary)
    }

    @Test
    fun offerExpandRequiresNonBlankTextAndFourLinesUnlessExpanded() {
        assertFalse(state(hasText = true, lines = 3).offerExpand)
        assertTrue(state(hasText = true, lines = 4).offerExpand)
        assertTrue(state(hasText = true, lines = 9).offerExpand)
        // Whitespace-only text still counts as non-empty for expansion (old code used isNotEmpty).
        assertTrue(state(hasText = true, hasContent = false, lines = 4).offerExpand)
        assertFalse(state(hasText = false, lines = 4).offerExpand)
        // Manual expansion offers the toggle regardless of lines, unless recording.
        assertTrue(state(expanded = true).offerExpand)
        assertTrue(state(expanded = true, hasText = true).offerExpand)
        assertFalse(state(expanded = true, recording = true).offerExpand)
        assertFalse(state(recording = true, hasText = true, lines = 4).offerExpand)
    }

    @Test
    fun offerRecordRequiresVoiceEmptyUnfocusedAndNotExpanded() {
        assertTrue(state(voice = true).offerRecord)
        assertFalse(state(voice = false).offerRecord)
        assertFalse(state(voice = true, hasText = true).offerRecord)
        assertFalse(state(voice = true, expanded = true).offerRecord)
        assertFalse(state(voice = true, focused = true).offerRecord)
        // Content/attachments/allowed/generating do not affect record visibility.
        assertTrue(state(voice = true, allowed = true, hasContent = true, attachments = 2).offerRecord)
    }

    @Test
    fun toolsActiveIsThinkingOrSearch() {
        assertFalse(state().toolsActive)
        assertTrue(state(thinking = true).toolsActive)
        assertTrue(state(search = true).toolsActive)
        assertTrue(state(thinking = true, search = true).toolsActive)
    }

    @Test
    fun countsAreClampedAtZero() {
        assertEquals(
            ComposerPrimaryAction.Send,
            state(allowed = true, hasContent = false, attachments = 1).primary,
        )
        assertEquals(ComposerPrimaryAction.Disabled, state(allowed = true, attachments = -5).primary)
        assertFalse(state(hasText = true, lines = -3).offerExpand)
        assertTrue(state(hasText = true, lines = 4, attachments = -1).offerExpand)
    }
}
