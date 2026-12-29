package com.simplechat.app.ui.history

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.unit.Density
import com.simplechat.app.ui.common.UiGrid

internal val SimpleSearchFadeHeight = UiGrid.spaceLg

internal fun LazyListState.searchFadeCoverage(density: Density): Float {
    if (firstVisibleItemIndex > 0) return 1f
    val progress = (firstVisibleItemScrollOffset / with(density) { SimpleSearchFadeHeight.toPx() }).coerceIn(0f, 1f)
    return progress * progress * (3f - 2f * progress)
}
