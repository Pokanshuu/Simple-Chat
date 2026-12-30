package com.simplechat.app.ui.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.simplechat.app.R
import com.simplechat.app.ui.theme.AccentGreenDark
import com.simplechat.app.ui.theme.AccentGreenLight
import com.simplechat.app.ui.theme.AccentGrayDark
import com.simplechat.app.ui.theme.AccentGrayLight
import com.simplechat.app.ui.theme.AccentBrownDark
import com.simplechat.app.ui.theme.AccentBrownLight
import com.simplechat.app.ui.theme.AccentPinkDark
import com.simplechat.app.ui.theme.AccentPinkLight
import com.simplechat.app.ui.theme.AccentPurpleDark
import com.simplechat.app.ui.theme.AccentPurpleLight
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.tokens.AppTheme

/** Memory is injected into the latest user turn; a teal keeps it distinct from tools. */
private val MemoryLight = Color(0xFF2A9D8F)
private val MemoryDark = Color(0xFF5CC9BB)

/** 同一套颜色同时驱动圆环、进度条和图例，避免三处各画各的。 */
@Composable
@ReadOnlyComposable
internal fun contextSegmentColor(kind: ContextSegmentKind): Color {
    val colors = LocalChatColors.current
    val dark = AppTheme.tokens.dark
    return when (kind) {
        ContextSegmentKind.SYSTEM_PROMPT -> colors.warning
        ContextSegmentKind.PRESETS -> if (dark) AccentPurpleDark else AccentPurpleLight
        ContextSegmentKind.COMPACTED_HISTORY -> if (dark) AccentPinkDark else AccentPinkLight
        ContextSegmentKind.MESSAGES -> MaterialTheme.colorScheme.primary
        ContextSegmentKind.ATTACHMENTS -> if (dark) AccentBrownDark else AccentBrownLight
        ContextSegmentKind.TOOL_DECLARATIONS -> if (dark) AccentGreenDark else AccentGreenLight
        ContextSegmentKind.TOOL_HISTORY -> if (dark) AccentGrayDark else AccentGrayLight
        ContextSegmentKind.MEMORY -> if (dark) MemoryDark else MemoryLight
        ContextSegmentKind.MEMORY_RESERVE -> colors.placeholder.copy(alpha = 0.38f)
        ContextSegmentKind.AUTO_COMPACT_RESERVE -> colors.placeholder.copy(alpha = 0.58f)
        ContextSegmentKind.FREE_SPACE -> colors.placeholder.copy(alpha = 0.16f)
    }
}

@Composable
@ReadOnlyComposable
internal fun contextSegmentLabel(kind: ContextSegmentKind): String = stringResource(
    when (kind) {
        ContextSegmentKind.SYSTEM_PROMPT -> R.string.context_segment_system_prompt
        ContextSegmentKind.PRESETS -> R.string.context_segment_presets
        ContextSegmentKind.COMPACTED_HISTORY -> R.string.context_segment_compacted
        ContextSegmentKind.MESSAGES -> R.string.context_segment_messages
        ContextSegmentKind.ATTACHMENTS -> R.string.context_segment_attachments
        ContextSegmentKind.TOOL_DECLARATIONS -> R.string.context_segment_tool_declarations
        ContextSegmentKind.TOOL_HISTORY -> R.string.context_segment_tool_history
        ContextSegmentKind.MEMORY -> R.string.context_segment_memory
        ContextSegmentKind.MEMORY_RESERVE -> R.string.context_segment_memory_reserve
        ContextSegmentKind.AUTO_COMPACT_RESERVE -> R.string.context_segment_auto_reserve
        ContextSegmentKind.FREE_SPACE -> R.string.context_segment_free
    },
)

/** Used kinds in display order, shared by the cards and the breakdown rows. */
internal val UsedContextKindDisplayOrder: List<ContextSegmentKind> = listOf(
    ContextSegmentKind.SYSTEM_PROMPT,
    ContextSegmentKind.PRESETS,
    ContextSegmentKind.COMPACTED_HISTORY,
    ContextSegmentKind.MESSAGES,
    ContextSegmentKind.ATTACHMENTS,
    ContextSegmentKind.TOOL_DECLARATIONS,
    ContextSegmentKind.TOOL_HISTORY,
    ContextSegmentKind.MEMORY,
)

/** Used buckets for one group, sorted by size so the dominant contributor reads first. */
internal fun ContextStats.usedForGroup(group: ContextSegmentGroup): List<ContextSegment> {
    val order = UsedContextKindDisplayOrder.withIndex().associate { it.value to it.index }
    return breakdown
        .filter { it.isUsed && it.tokens > 0 && it.kind.contextGroup() == group }
        .sortedWith(compareByDescending<ContextSegment> { it.tokens }.thenBy { order[it.kind] ?: Int.MAX_VALUE })
}
