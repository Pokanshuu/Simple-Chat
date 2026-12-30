package com.simplechat.app.ui.chat

/**
 * Pure section-outline projection (formerly Rust `chat_ui::outline`, folded
 * into the message-index derivation).
 *
 * Each row says whether it is a chapter heading, whether it is hidden (a
 * deleted-navigation bridge) and whether it is starred/favourited. Hidden
 * headings (deleted navigation bridges) end the preceding section but cannot be
 * jumped to, so replies after a deleted prompt are never attributed to an
 * unrelated earlier question.
 */
internal data class OutlineRow(
    val heading: Boolean,
    val hidden: Boolean,
    val starred: Boolean,
)

internal data class OutlineSection(
    val index: Int,
    val starred: Boolean,
)

/**
 * Projects `rows` into visible jump targets. A visible heading starts a
 * section; a non-hidden starred non-heading row marks the current section
 * starred; a hidden heading ends the current section without becoming a target.
 */
internal fun outlineSections(rows: List<OutlineRow>): List<OutlineSection> {
    val result = ArrayList<OutlineSection>()
    var active = false
    for ((index, row) in rows.withIndex()) {
        if (row.heading) {
            active = !row.hidden
            if (active) result.add(OutlineSection(index = index, starred = row.starred))
        } else if (active && row.starred && !row.hidden) {
            if (result.isNotEmpty()) {
                val last = result.last()
                if (!last.starred) result[result.lastIndex] = last.copy(starred = true)
            }
        }
    }
    return result
}
