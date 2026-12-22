package com.simplechat.app.ui.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.tokens.AppTheme

/** One shape and one fill. Interior rows never draw their own card surface.
 * Draw the background without a clipped graphics layer: expanded code can be very tall. */
@Composable
internal fun MarkdownBlockCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().background(
        LocalChatColors.current.markdownCodeBlock, AppTheme.tokens.shapes.softShape,
    ), content = content)
}

/** Shared vertical rhythm for a title and its trailing action. */
@Composable
internal fun MarkdownBlockHeader(content: @Composable RowScope.() -> Unit) {
    val inset = AppTheme.tokens.space.card
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp)
            .padding(start = inset, end = (inset - 4.dp).coerceAtLeast(0.dp), top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}
