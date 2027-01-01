package com.simplechat.app.ui.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared settings-page and list-row wheels (P2-B2 port of Simple_UI's
 * `SimpleSettings.kt`, Simple path).
 *
 * Hosts the app's `SettingsCard`, `SettingsSectionLabel`, `RowDivider`,
 * `SettingsValueRow`/`SettingsNavRow`, `SettingsActionRow` and
 * `SettingsChoiceRow`/`SettingsToggleRow`/`SettingsInfoRow`.
 *
 * All spacing comes from the shared [SimpleGrid] rhythm (`screen`, `row`,
 * `rowPadY`, `icon`, `iconGap`, `section`, `gap`), so host settings rows keep
 * the same 46dp single-line height and 18dp leading icon grid as menus and
 * drawers. Styling stays Material-free: the host supplies a
 * [SimpleSettingsStyle] built from its palette and typography (titleSmall,
 * bodyMedium, labelMedium, labelSmall) plus the menu shape where needed.
 */
@Immutable
data class SimpleSettingsStyle(
    /** Card surface fill (host `colors.card`). */
    val cardColor: Color,
    /** Divider line ink (host `colors.divider`). */
    val dividerColor: Color,
    /** Accent ink for selected checks and emphasis. */
    val primary: Color,
    /** Primary text ink (Material onSurface). */
    val onSurface: Color,
    /** Secondary/muted ink for values, arrows, hints (placeholder). */
    val muted: Color,
    /** Section caption ink (onSurfaceVariant). */
    val onSurfaceVariant: Color,
    /** Destructive ink. */
    val danger: Color,
    /** Row title typography (titleSmall). */
    val titleStyle: TextStyle = TextStyle.Default,
    /** Value / body typography (bodyMedium). */
    val bodyStyle: TextStyle = TextStyle.Default,
    /** Section/caption typography (labelMedium). */
    val labelStyle: TextStyle = TextStyle.Default,
    /** Hint typography (labelSmall). */
    val hintStyle: TextStyle = TextStyle.Default,
)

/**
 * Shared grouped-settings section caption: labelMedium in the secondary
 * onSurfaceVariant ink, with 4dp start / section-top / gap-bottom padding so
 * it aligns to the section grid and never borrows the placeholder grey.
 */
@Composable
fun SimpleSettingsSectionLabel(
    text: String,
    style: SimpleSettingsStyle,
    modifier: Modifier = Modifier,
) {
    BasicText(
        text = text,
        style = style.labelStyle.copy(color = style.onSurfaceVariant),
        modifier = modifier.padding(start = 4.dp, top = SimpleGrid.section, bottom = SimpleGrid.gap),
    )
}

/**
 * Shared grouped-settings card: full-width surface clipped to [shape] (the
 * host's menu shape) with the card fill and host-supplied inner breathing
 * room ([verticalPadding]; Simple uses 0).
 */
@Composable
fun SimpleSettingsCard(
    style: SimpleSettingsStyle,
    shape: Shape,
    modifier: Modifier = Modifier,
    verticalPadding: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(style.cardColor)
            .padding(vertical = verticalPadding),
    ) {
        content()
    }
}

/** Shared inset divider between settings rows: full-width 1dp line starting at [inset]. */
@Composable
fun SimpleSettingsRowDivider(
    color: Color,
    inset: Dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = inset)
            .height(1.dp)
            .background(color),
    )
}

/**
 * Shared navigation/value row: optional leading icon, title taking the
 * remaining width so value + trailing chevron align to one right edge, an
 * optional end-aligned ellipsized value (max 190dp), and a trailing 16dp icon.
 *
 * Uses the shared [styledClickable] gate with the host ripple; the Simple path
 * keeps the row's neutral pressed state and creates no row-sized lens.
 */
@Composable
fun SimpleSettingsValueRow(
    icon: ImageVector?,
    label: String,
    value: String?,
    trailingIcon: ImageVector,
    onClick: () -> Unit,
    style: SimpleSettingsStyle,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .styledClickable(style.onSurface, neutralFeedback = true, onClick = onClick)
            .heightIn(min = SimpleGrid.row)
            .padding(horizontal = SimpleGrid.screen, vertical = SimpleGrid.rowPadY),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SimpleGrid.iconGap),
    ) {
        if (icon != null) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(style.onSurface),
                modifier = Modifier.size(SimpleGrid.icon),
            )
        }
        BasicText(
            text = label,
            style = style.titleStyle.copy(color = style.onSurface),
            modifier = Modifier.weight(1f),
        )
        if (value != null) {
            BasicText(
                text = value,
                style = style.bodyStyle.copy(color = style.muted, textAlign = TextAlign.End),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 190.dp),
            )
        }
        Image(
            painter = rememberVectorPainter(trailingIcon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(style.muted),
            modifier = Modifier.size(16.dp),
        )
    }
}

/**
 * Shared secondary-page action row: optional leading icon, title (danger ink
 * when [destructive]), optional hint line, wired to the shared clickable gate
 * with [enabled] forwarded. Used for destructive/settings actions where there
 * is no trailing chevron.
 */
@Composable
fun SimpleSettingsActionRow(
    label: String,
    hint: String?,
    icon: ImageVector?,
    onClick: () -> Unit,
    style: SimpleSettingsStyle,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    enabled: Boolean = true,
    /** 说明行用危险色（连接测试失败等），默认中性提示色。 */
    hintIsError: Boolean = false,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .styledClickable(style.onSurface, enabled = enabled, neutralFeedback = true, onClick = onClick)
            .heightIn(min = SimpleGrid.row)
            .padding(horizontal = SimpleGrid.screen, vertical = SimpleGrid.rowPadY),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SimpleGrid.iconGap),
    ) {
        if (icon != null) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(if (destructive) style.danger else style.onSurface),
                modifier = Modifier.size(SimpleGrid.icon),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            BasicText(
                text = label,
                style = style.titleStyle.copy(color = if (destructive) style.danger else style.onSurface),
            )
            if (hint != null) {
                BasicText(
                    text = hint,
                    style = style.hintStyle.copy(color = if (hintIsError) style.danger else style.muted),
                )
            }
        }
    }
}

/**
 * Shared single-choice settings row: optional icon, title and a primary check
 * icon shown only when selected. Uses the shared [styledSelectable] gate so
 * TalkBack announces RadioButton + selected state, with the platform ripple.
 */
@Composable
fun SimpleSettingsChoiceRow(
    icon: ImageVector?,
    label: String,
    selected: Boolean,
    checkIcon: ImageVector,
    onClick: () -> Unit,
    style: SimpleSettingsStyle,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .styledSelectable(style.onSurface, selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = SimpleGrid.row)
            .padding(horizontal = SimpleGrid.screen, vertical = SimpleGrid.rowPadY),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SimpleGrid.iconGap),
    ) {
        if (icon != null) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(style.onSurface),
                modifier = Modifier.size(SimpleGrid.icon),
            )
        }
        BasicText(
            text = label,
            style = style.titleStyle.copy(color = style.onSurface),
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Image(
                painter = rememberVectorPainter(checkIcon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(style.primary),
                modifier = Modifier.size(SimpleGrid.icon),
            )
        }
    }
}

/**
 * Shared read-only info row: title on the left, muted end-aligned value
 * filling the remaining width (`weight(1f)` + `TextAlign.End`) so every value
 * edge lands on the same right margin regardless of its length. 16dp gap,
 * 46dp minimum row height and `screen/rowPadY` padding match other rows.
 */
@Composable
fun SimpleSettingsInfoRow(
    label: String,
    value: String,
    style: SimpleSettingsStyle,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = SimpleGrid.row)
            .padding(horizontal = SimpleGrid.screen, vertical = SimpleGrid.rowPadY),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = label,
            style = style.titleStyle.copy(color = style.onSurface),
        )
        Spacer(Modifier.width(16.dp))
        BasicText(
            text = value,
            style = style.bodyStyle.copy(color = style.muted, textAlign = TextAlign.End),
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Shared toggle row: optional leading icon, label (muted when disabled), and
 * a host [trailing] slot (the app's themed `AppSwitch` or any shared switch).
 * Tapping the row toggles through the shared clickable gate with [enabled]
 * forwarded; the host's trailing control receives the same
 * `checked`/`onCheckedChange` and should expose the label as its content
 * description for TalkBack.
 */
@Composable
fun SimpleSettingsToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    style: SimpleSettingsStyle,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    trailing: @Composable () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .styledClickable(style.onSurface, enabled = enabled, neutralFeedback = true) { onCheckedChange(!checked) }
            .heightIn(min = SimpleGrid.row)
            .padding(horizontal = SimpleGrid.screen, vertical = SimpleGrid.rowPadY),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SimpleGrid.iconGap),
    ) {
        if (icon != null) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(style.onSurface),
                modifier = Modifier.size(SimpleGrid.icon),
            )
        }
        BasicText(
            text = label,
            style = style.titleStyle.copy(color = if (enabled) style.onSurface else style.muted),
            modifier = Modifier.weight(1f),
        )
        trailing()
    }
}
