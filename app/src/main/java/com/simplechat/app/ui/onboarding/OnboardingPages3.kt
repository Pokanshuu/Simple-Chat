package com.simplechat.app.ui.onboarding

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import com.simplechat.app.ui.common.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.simplechat.app.R
import com.simplechat.app.data.ChatRepository
import com.simplechat.app.data.ImportMode
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.data.userMessage
import com.simplechat.app.net.ChatApi
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.FieldThickness
import com.simplechat.app.ui.common.GlassActionButton
import com.simplechat.app.ui.common.GlassDialogCard
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.LoadingIndicator
import com.simplechat.app.ui.common.MenuShape
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.common.Space
import dev.simpleui.android.dismissKeyboardOnTouch
import com.simplechat.app.ui.common.neutralPressFeedback
import com.simplechat.app.ui.common.rememberDialogMotion
import dev.simpleui.android.simpleRowClick
import com.simplechat.app.ui.settings.SettingsCard
import com.simplechat.app.ui.settings.SettingsSectionLabel
import com.simplechat.app.ui.settings.SettingsSwitchRow
import com.simplechat.app.ui.settings.ThinkingDisplayControls
import com.simplechat.app.ui.theme.AccentColor
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import com.simplechat.app.ui.theme.primary
import com.simplechat.app.ui.theme.tokens.AppTheme
import dev.simpleui.android.CornerGeometry
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.controlPress
import dev.simpleui.android.controlThumb
import dev.simpleui.android.rememberLiquidControlPress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 底部主按钮与次级操作的最小触控高度。两者都预留，主按钮在每一页的位置都不变。 */
@Composable
internal fun MoreFeaturesPage(
    crossChatMemory: Boolean,
    onSetCrossChatMemory: (Boolean) -> Unit,
    thinkingDisplay: ThinkingDisplaySettings,
    onSetThinkingDisplay: (ThinkingDisplaySettings) -> Unit,
) {
    PageColumn {
        PageHeader(title = stringResource(R.string.onboarding_more_features))
        SettingsCard {
            SettingsSwitchRow(
                label = stringResource(R.string.settings_cross_chat_memory),
                checked = crossChatMemory,
                onCheckedChange = onSetCrossChatMemory,
            )
        }
        SettingsSectionLabel(stringResource(R.string.settings_thinking_title))
        ThinkingDisplayControls(thinkingDisplay, onSetThinkingDisplay)
    }
}

// ══════════════════════════════════════════════════════════
//  导入方式（沿用设置页 ChoiceDialog 的外观）
// ══════════════════════════════════════════════════════════

@Composable
internal fun ImportModeDialog(
    selected: ImportMode,
    onSelect: (ImportMode) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalChatColors.current
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val motion = rememberDialogMotion()
    Dialog(onDismissRequest = { motion.run(onDismiss) }) {
        // Liquid：与 AppConfirmDialog 同一套玻璃底卡 + 进出场；选项行给中性按压 / 选中反馈，
        // 仍是 selectable + Role.RadioButton；动作走共享 ControlGlass 胶囊。
        // Simple 仍是原来的实色卡片、裸 selectable 行与文字动作。
        GlassDialogCard(
            motion = motion,
            modifier = Modifier.fillMaxWidth(),
            contentModifier = Modifier.verticalScroll(rememberScrollState()).padding(vertical = Space.Gap),
        ) {
            Text(
                text = stringResource(R.string.import_mode_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(horizontal = 20.dp, vertical = Space.RowPadY)
                    .semantics { heading() },
            )
            Column(Modifier.selectableGroup()) {
                listOf(
                    ImportMode.MERGE to R.string.import_mode_merge,
                    ImportMode.REPLACE_SAME to R.string.import_mode_replace_same,
                    ImportMode.RENAME to R.string.import_mode_rename,
                ).forEach { (mode, label) ->
                    val isSelected = selected == mode
                    val interaction = remember { MutableInteractionSource() }
                    val rowShape = RoundedCornerShape(
                        CornerGeometry.insetRadius(AppTheme.tokens.shapes.container, Space.Gap),
                    )
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .then(
                                if (liquid) {
                                    Modifier.padding(horizontal = Space.Gap)
                                        .neutralPressFeedback(interaction, rowShape, selected = isSelected)
                                } else {
                                    Modifier
                                },
                            )
                            .heightIn(min = ActionHeight)
                            .then(
                                if (liquid) {
                                    Modifier.selectable(
                                        selected = isSelected,
                                        role = Role.RadioButton,
                                        interactionSource = interaction,
                                        indication = null,
                                    ) { if (!motion.closing) onSelect(mode) }
                                        .padding(horizontal = 12.dp, vertical = Space.RowPadY)
                                } else {
                                    Modifier.selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(mode) })
                                        .padding(horizontal = 20.dp, vertical = Space.RowPadY)
                                },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (isSelected) AppIcons.CircleCheck else AppIcons.Circle,
                            contentDescription = null,
                            tint = if (isSelected) MaterialTheme.colorScheme.primary else colors.placeholder,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(Space.Inline))
                        Text(
                            text = stringResource(label),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.Inline, vertical = Space.Gap),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (liquid) {
                    GlassActionButton(
                        text = stringResource(R.string.onboarding_cancel),
                        onClick = { motion.run(onDismiss) },
                        container = null,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        minHeight = ActionHeight,
                        horizontalPadding = Space.Card,
                        verticalPadding = Space.Inline,
                    )
                    Spacer(Modifier.width(Space.Gap))
                    GlassActionButton(
                        text = stringResource(R.string.onboarding_import_confirm),
                        onClick = { motion.run(onConfirm) },
                        container = null,
                        contentColor = MaterialTheme.colorScheme.primary,
                        minHeight = ActionHeight,
                        horizontalPadding = Space.Card,
                        verticalPadding = Space.Inline,
                    )
                } else {
                    DialogAction(stringResource(R.string.onboarding_cancel), MaterialTheme.colorScheme.onSurfaceVariant, onDismiss)
                    Spacer(Modifier.width(Space.Gap))
                    DialogAction(stringResource(R.string.onboarding_import_confirm), MaterialTheme.colorScheme.primary, onConfirm)
                }
            }
        }
    }
}

@Composable
internal fun DialogAction(text: String, color: Color, onClick: () -> Unit) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = color,
        modifier = Modifier
            .clip(PillShape)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = ActionHeight)
            .padding(horizontal = Space.Card, vertical = Space.Inline),
    )
}
