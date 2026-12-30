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
 * Concise (GPT) composer tool panel: one tile language for direct actions plus a
 * horizontal list menu for the three tool pages.
 *
 * Layout rules:
 * - No drag handle, no section headings ("Add"/"Tools") and no divider: the
 *   panel is a single floating card whose content leads with the actions.
 * - Direct actions use 4 columns when "Generate image" is offered, 3 otherwise.
 * - Tools form ONE horizontal menu row, in this order: chat settings, thinking &
 *   models, context. Each item is an equal-width soft pill with the icon and label
 *   side by side (a list-menu row, not an icon-over-label tile). Labels wrap to two
 *   lines instead of being squeezed; the 48dp row keeps every item easy to hit.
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
    GptToolMenu(tools)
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

/** One horizontal row of equal-width menu items (3 destinations, 8dp gaps). */
@Composable
private fun GptToolMenu(tools: List<GptToolSpec>) {
    Row(
        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        tools.forEach { tool ->
            GptToolMenuItem(tool, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

/**
 * A compact horizontal list-menu item: icon + label side by side in a soft pill.
 *
 * At the 360dp reference width each of the three items is ~93dp wide. Keeping the
 * horizontal padding at 4dp and the icon at 18dp leaves ~62dp for the label, so a
 * five-character Chinese label fits on one line; the longer English labels
 * ("Chat settings", "Thinking & models") wrap onto two lines rather than being
 * squeezed or truncated. Content is centred, and the shared row uses
 * [IntrinsicSize.Min] so all three pills keep the same height.
 */
@Composable
private fun GptToolMenuItem(tool: GptToolSpec, modifier: Modifier = Modifier) {
    val colors = LocalChatColors.current
    val shape = AppTheme.tokens.shapes.softShape
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(colors.fieldBackground)
            .clickable(role = Role.Button, onClick = tool.onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
    ) {
        Icon(
            imageVector = tool.icon,
            contentDescription = null,
            tint = colors.processText,
            modifier = Modifier.size(18.dp),
        )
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
