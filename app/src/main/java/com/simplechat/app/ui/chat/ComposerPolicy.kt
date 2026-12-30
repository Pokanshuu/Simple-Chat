package com.simplechat.app.ui.chat

/**
 * Pure composer visibility/primary-action policy, ported from the former Rust
 * `chat_ui::composer` helper (`ComposerState::view`).
 *
 * The host (InputBar) owns the IME, selection, recording and text field; this
 * policy only decides which controls are visible and what the primary button
 * should do. No message body crosses this boundary.
 *
 * - `primary`: [ComposerPrimaryAction.Stop] wins over a disabled input while
 *   generating; otherwise [ComposerPrimaryAction.Send] when submitting is
 *   allowed and there is non-blank content or at least one attachment;
 *   otherwise [ComposerPrimaryAction.Disabled].
 * - `offerExpand`: never while recording; true when manually expanded or when
 *   there is non-empty text spanning at least [ComposerExpandAtVisualLines]
 *   visual lines.
 * - `offerRecord`: recordable when voice is available, the text field is empty,
 *   the composer is not expanded and not focused.
 * - `toolsActive`: thinking or web search is enabled.
 */

/** Number of visual lines from which a non-empty composer offers expansion. */
internal const val ComposerExpandAtVisualLines: Int = 4

internal enum class ComposerPrimaryAction { Disabled, Send, Stop }

internal data class ComposerView(
    val primary: ComposerPrimaryAction,
    val offerExpand: Boolean,
    val offerRecord: Boolean,
    val toolsActive: Boolean,
)

/**
 * Computes the composer controls for the current inputs.
 *
 * [attachments] and [lines] are counts and are clamped at zero, mirroring the
 * former bridge which converted them to unsigned values.
 */
internal fun composerView(
    hasText: Boolean,
    hasContent: Boolean,
    attachments: Int,
    allowed: Boolean,
    generating: Boolean,
    recording: Boolean,
    voice: Boolean,
    expanded: Boolean,
    focused: Boolean,
    lines: Int,
    thinking: Boolean,
    search: Boolean,
): ComposerView {
    val attachmentCount = attachments.coerceAtLeast(0)
    val lineCount = lines.coerceAtLeast(0)
    val primary = when {
        generating -> ComposerPrimaryAction.Stop
        allowed && (hasContent || attachmentCount > 0) -> ComposerPrimaryAction.Send
        else -> ComposerPrimaryAction.Disabled
    }
    return ComposerView(
        primary = primary,
        offerExpand = !recording && (expanded || (hasText && lineCount >= ComposerExpandAtVisualLines)),
        offerRecord = voice && !hasText && !expanded && !focused,
        toolsActive = thinking || search,
    )
}
