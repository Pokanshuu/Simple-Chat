package com.simplechat.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.ui.theme.LocalChatColors
import kotlin.math.roundToInt

/**
 * Context-usage breakdown in the original compact row language.
 *
 * The summary (percentage, used/window, cache hit, bar) stays at the top; the
 * detail list below it is one tight row per category — dot, label, tokens,
 * share — grouped into conversation content versus configuration. No cards,
 * no per-row bars: the numbers and the segmented bar carry the comparison.
 *
 * Percentages in the rows are shares of the *used* prompt, matching the
 * reference panel (5.7k of 25k used = 23%); reserves show their share of the
 * model window. Thinking is intentionally absent: this app never sends
 * reasoning back, so it is not part of the context.
 */

@Composable
internal fun contextUsageAccent(stats: ContextStats): Color {
    val colors = LocalChatColors.current
    return when {
        stats.ratio >= stats.dangerRatio -> colors.danger
        stats.ratio >= stats.warningRatio -> colors.warning
        else -> MaterialTheme.colorScheme.primary
    }
}

/** "<1%" avoids showing a misleading "0%" while any context is in use. */
internal fun formatUsagePercent(stats: ContextStats): String = when {
    stats.usedTokens <= 0 -> "0%"
    stats.percent == 0 && stats.windowTokens > 0 -> "<1%"
    else -> "${stats.percent}%"
}

@Composable
internal fun ContextBreakdownDetails(stats: ContextStats) {
    val total = stats.usedTokens.coerceAtLeast(1)
    val session = stats.usedForGroup(ContextSegmentGroup.SESSION)
    val config = stats.usedForGroup(ContextSegmentGroup.CONFIG)
    val reserved = stats.segments.filter { !it.isUsed && it.tokens > 0 }

    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        if (session.isNotEmpty()) {
            ContextCompactGroup(
                title = stringResource(R.string.context_stats_session),
                segments = session,
                percentBasis = total,
                basisNote = stringResource(R.string.context_stats_percent_of_used),
            )
        }
        if (session.isNotEmpty() && config.isNotEmpty()) Spacer(Modifier.size(8.dp))
        if (config.isNotEmpty()) {
            ContextCompactGroup(
                title = stringResource(R.string.context_stats_config),
                segments = config,
                percentBasis = total,
                basisNote = stringResource(R.string.context_stats_percent_of_used),
            )
        }
        if (reserved.isNotEmpty()) {
            if (session.isNotEmpty() || config.isNotEmpty()) Spacer(Modifier.size(8.dp))
            ContextCompactGroup(
                title = stringResource(R.string.context_stats_reserved),
                segments = reserved,
                percentBasis = stats.windowTokens,
                basisNote = stringResource(R.string.context_stats_percent_of_window),
                muted = true,
            )
        }
    }
}

@Composable
private fun ContextCompactGroup(
    title: String,
    segments: List<ContextSegment>,
    percentBasis: Int,
    basisNote: String,
    muted: Boolean = false,
) {
    val colors = LocalChatColors.current
    // The rows mix two denominators: used categories are shares of the used
    // prompt (System 72 / 72 used = 100%), while reserves/free are shares of the
    // model window. Spell the basis out so "System 100%" cannot be read as
    // "100% of the window" next to the "<1%" usage headline.
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = colors.placeholder,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = basisNote,
            style = MaterialTheme.typography.labelSmall,
            color = colors.placeholder,
        )
    }
    Spacer(Modifier.size(2.dp))
    segments.forEach { segment ->
        ContextCompactRow(segment = segment, percentBasis = percentBasis, muted = muted)
    }
}

@Composable
private fun ContextCompactRow(segment: ContextSegment, percentBasis: Int, muted: Boolean = false) {
    val colors = LocalChatColors.current
    val percent = if (percentBasis <= 0) 0f else segment.tokens.toFloat() / percentBasis * 100f
    val labelColor = if (muted) colors.placeholder else MaterialTheme.colorScheme.onSurface
    val numberColor = if (muted) colors.placeholder else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(contextSegmentColor(segment.kind)),
        )
        Spacer(Modifier.width(9.dp))
        Text(
            text = contextSegmentLabel(segment.kind),
            style = MaterialTheme.typography.labelMedium,
            color = labelColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = TokenEstimate.format(segment.tokens),
            style = MaterialTheme.typography.labelMedium,
            color = numberColor,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.width(54.dp),
        )
        Text(
            text = formatContextPercent(percent),
            style = MaterialTheme.typography.labelMedium,
            color = if (muted) colors.placeholder else MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.width(52.dp),
        )
    }
}

/** Percent of the model window, two decimals capped at 100 (e.g. 90.13%). */
internal fun formatCacheHitRatio(ratio: Float): String {
    val percent = (ratio.coerceIn(0f, 1f) * 10000f).roundToInt() / 100f
    return if (percent >= 100f) "100%" else "${percent}%"
}
