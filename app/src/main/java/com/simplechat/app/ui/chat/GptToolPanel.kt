package com.simplechat.app.ui.chat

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
 * GPT composer tool panel: one tile language for direct actions and tool pages.
 *
 * The GPT layout replaces the legacy attachment sheet's list rows with a
 * Compose-native grid. Rules:
 * - 8dp gaps, 16dp panel content inset, shared theme shape for every tile.
 * - Direct actions use 4 columns when "Generate image" is offered, 3 otherwise.
 * - Tools always use 3 columns so Thinking / Settings / Context form one row.
 * - Every tile is the same height and renders icon above label. No control
 *   press glass, ripple shim or Simple_UI style context is involved.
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
    val tools = listOf(
        GptToolSpec(stringResource(R.string.input_thinking), AppIcons.Sparkles) { onNavigate(InputPanelState.THINKING) },
        GptToolSpec(stringResource(R.string.input_settings), AppIcons.Settings) { onNavigate(InputPanelState.SETTINGS) },
        GptToolSpec(stringResource(R.string.stats_context_usage), AppIcons.Info) { onNavigate(InputPanelState.STATS) },
    )

    PanelSectionTitle(stringResource(R.string.gpt_panel_add))
    Spacer(Modifier.height(8.dp))
    GptToolGrid(actions, columns = if (actions.size >= 4) 4 else 3)
    Spacer(Modifier.height(14.dp))
    PanelDivider()
    Spacer(Modifier.height(14.dp))
    PanelSectionTitle(stringResource(R.string.gpt_panel_tools))
    Spacer(Modifier.height(8.dp))
    GptToolGrid(tools, columns = 3)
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
