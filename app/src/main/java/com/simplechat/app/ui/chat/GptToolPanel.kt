package com.simplechat.app.ui.chat

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.tokens.AppTheme

/**
 * Concise (GPT) composer tool panel: direct actions as tiles, followed by one grouped
 * vertical list menu for the three tool pages.
 *
 * Layout rules:
 * - No drag handle, no section headings ("Add"/"Tools") and no divider: the
 *   panel is a single floating card whose content leads with the actions.
 * - Direct actions use 4 columns when "Generate image" is offered, 3 otherwise.
 * - Tools form ONE borderless vertical list, in this order: chat settings, thinking &
 *   models, context. Rows sit directly on the panel surface (no filled card, no stroke,
 *   no outer rounded border, no separators): icon + label on the left, chevron on the
 *   right, 48dp row height. This is a list menu, not a row of buttons/pills and not an
 *   icon-over-label tile grid.
 * - Every direct action still uses the same height and icon-over-label tile, with
 *   no control press glass, ripple shim or Simple_UI style context involved.
 *
 * The footer tool labels are shared with the subpage headers through
 * [gptPanelToolTitleRes], so the menu and the page header can never drift apart.
 */
@Composable
internal fun GptToolPanelContent(
    onCapture: () -> Unit,
    onPickImage: () -> Unit,
    onPickFile: () -> Unit,
    onGenerateImage: (() -> Unit)?,
    onNavigate: (InputPanelState) -> Unit,
) {
    val actions = buildList {
        add(GptToolSpec(stringResource(R.string.attach_camera), AppIcons.Camera, onCapture))
        add(GptToolSpec(stringResource(R.string.attach_gallery), AppIcons.Image, onPickImage))
        add(GptToolSpec(stringResource(R.string.attach_file), AppIcons.FileText, onPickFile))
        if (onGenerateImage != null) {
            add(GptToolSpec(stringResource(R.string.attach_generate_image), AppIcons.ImageEdit, onGenerateImage))
        }
    }
    // Order is intentional: chat settings, thinking & models, context.
    val tools = listOf(
        GptToolSpec(stringResource(R.string.input_settings), AppIcons.Settings) {
            onNavigate(InputPanelState.SETTINGS)
        },
        GptToolSpec(stringResource(R.string.input_tool_thinking), AppIcons.Sparkles) {
            onNavigate(InputPanelState.THINKING)
        },
        GptToolSpec(stringResource(R.string.input_tool_context), AppIcons.Info) {
            onNavigate(InputPanelState.STATS)
        },
    )

    GptToolGrid(actions, columns = if (actions.size >= 4) 4 else 3)
    Spacer(Modifier.height(10.dp))
    GptToolList(tools)
}

/**
 * Page title for a concise subpage; `null` for the attachments root, which has no
 * header. Shared by the horizontal tool menu above and [ConcisePanelHeader].
 */
@StringRes
internal fun gptPanelToolTitleRes(page: InputPanelState): Int? = when (page) {
    InputPanelState.SETTINGS -> R.string.input_settings
    InputPanelState.THINKING -> R.string.input_tool_thinking
    InputPanelState.STATS -> R.string.input_tool_context
    else -> null
}

private data class GptToolSpec(
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

@Composable
private fun GptToolGrid(tools: List<GptToolSpec>, columns: Int) {
    val columnCount = columns.coerceAtLeast(1)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        tools.chunked(columnCount).forEach { rowTools ->
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowTools.forEach { tool ->
                    GptToolTile(tool, Modifier.weight(1f).fillMaxHeight())
                }
                repeat(columnCount - rowTools.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun GptToolTile(tool: GptToolSpec, modifier: Modifier = Modifier) {
    val colors = LocalChatColors.current
    val shape = AppTheme.tokens.shapes.softShape
    Column(
        modifier = modifier
            .heightIn(min = 76.dp)
            .clip(shape)
            .background(colors.fieldBackground)
            .clickable(role = Role.Button, onClick = tool.onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = tool.icon,
            contentDescription = null,
            tint = colors.processText,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = tool.label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * One grouped vertical list for the three destinations.
 *
 * Plain list: rows are transparent on the panel surface, with chevrons on the trailing
 * edge and no separators at all. There is no outer card, stroke, background fill, or
 * divider line.
 */
@Composable
private fun GptToolList(tools: List<GptToolSpec>) {
    Column(modifier = Modifier.fillMaxWidth()) {
        tools.forEach { tool -> GptToolListRow(tool) }
    }
}

@Composable
private fun GptToolListRow(tool: GptToolSpec) {
    val colors = LocalChatColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = tool.onClick)
            .padding(start = 14.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = tool.icon,
            contentDescription = null,
            tint = colors.processText,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = tool.label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = colors.placeholder,
            modifier = Modifier.size(18.dp),
        )
    }
}
