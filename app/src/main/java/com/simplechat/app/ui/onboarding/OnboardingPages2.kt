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
internal fun WelcomePage() {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.Screen, vertical = Space.Section),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(AppIcons.MessageSquare, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(Space.Section))
        Text(
            text = stringResource(R.string.onboarding_welcome),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
    }
}
@Composable
internal fun KeyPage(
    apiKey: String,
    onKeyChange: (String) -> Unit,
    errorText: String?,
    verifying: Boolean,
    onDone: () -> Unit,
    onGetKey: () -> Unit,
) {
    val colors = LocalChatColors.current
    val label = stringResource(R.string.onboarding_key_label)
    PageColumn {
        PageHeader(
            title = stringResource(R.string.onboarding_key_title),
            description = stringResource(R.string.onboarding_key_privacy),
        )
        val borderColor = if (errorText != null) MaterialTheme.colorScheme.error else colors.outline
        BasicTextField(
            value = apiKey,
            onValueChange = onKeyChange,
            enabled = !verifying,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ActionHeight)
                .clip(PillShape)
                .background(colors.fieldBackground)
                .border(1.dp, borderColor, PillShape)
                .semantics {
                    contentDescription = label
                    if (errorText != null) error(errorText)
                },
            decorationBox = { inner ->
                Box(
                    Modifier.padding(horizontal = Space.Card, vertical = FieldThickness),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (apiKey.isEmpty()) {
                        Text("sk-…", style = MaterialTheme.typography.bodyMedium, color = colors.placeholder)
                    }
                    inner()
                }
            },
        )
        StatusArea {
            if (errorText != null) {
                Text(
                    text = errorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = Space.Card),
                )
            }
        }
        val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
        val press = rememberLiquidControlPress()
        val scene = LocalBackdropSource.current?.scene
        Row(
            Modifier
                .clip(PillShape)
                .then(
                    if (liquid) {
                        // Liquid：文字链接不给常驻底；按住时出现 ControlGlass 反馈。
                        Modifier
                            .controlPress(press)
                            .then(if (press != null) Modifier.controlThumb(Color.Transparent, scene, press) else Modifier)
                            .semantics { role = Role.Button }
                            .simpleRowClick(MaterialTheme.colorScheme.primary, onGetKey)
                    } else {
                        Modifier.clickable(role = Role.Button, onClick = onGetKey)
                    },
                )
                .heightIn(min = ActionHeight)
                .padding(horizontal = Space.Card),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.onboarding_get_key),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(4.dp))
            Icon(AppIcons.ChevronRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}
@Composable
internal fun ModelPage(selected: String, onSelect: (String) -> Unit) {
    PageColumn {
        PageHeader(title = stringResource(R.string.onboarding_model_title))
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(Space.Inline)) {
            listOf(
                Triple("deepseek-v4-pro", R.string.onboarding_model_pro_name, R.string.onboarding_model_pro),
                Triple(ProviderKind.DEEPSEEK.defaultModel, R.string.onboarding_model_flash_name, R.string.onboarding_model_flash),
            ).forEach { (id, name, description) ->
                ModelOption(
                    id = id,
                    name = stringResource(name),
                    description = stringResource(description),
                    selected = selected == id,
                    onClick = { onSelect(id) },
                )
            }
        }
        Spacer(Modifier.height(Space.Section))
        Text(
            text = stringResource(R.string.onboarding_model_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
@Composable
internal fun ModelOption(id: String, name: String, description: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalChatColors.current
    val border by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else colors.outline, label = "model-border")
    val fill by animateColorAsState(if (selected) colors.capsuleSelected else Color.Transparent, label = "model-fill")
    if (LocalVisualStyle.current == VisualStyle.LIQUID) {
        // Liquid：选中 / 按压 / 悬停都走同一层中性灰（与 Liquid 其它选中行一致），
        // 描边与单选语义不变；不再用 Simple 的品牌色胶囊底。整张卡片仍可整块点选。
        val interaction = remember { MutableInteractionSource() }
        Row(
            Modifier
                .fillMaxWidth()
                .neutralPressFeedback(interaction, MenuShape, selected = selected)
                .border(1.dp, border, MenuShape)
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    interactionSource = interaction,
                    indication = null,
                    onClick = onClick,
                )
                .padding(Space.Card),
            verticalAlignment = Alignment.Top,
        ) {
            ModelOptionBody(name, id, description, selected)
        }
        return
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MenuShape)
            .background(fill)
            .border(1.dp, border, MenuShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(Space.Card),
        verticalAlignment = Alignment.Top,
    ) {
        ModelOptionBody(name, id, description, selected)
    }
}

/** 模型选项的内容：Simple / Liquid 共用，保证文案、图标与间距一致。 */
@Composable
internal fun RowScope.ModelOptionBody(name: String, id: String, description: String, selected: Boolean) {
    val colors = LocalChatColors.current
        Icon(
            imageVector = if (selected) AppIcons.CircleCheck else AppIcons.Circle,
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.primary else colors.placeholder,
            modifier = Modifier.padding(top = 2.dp).size(20.dp),
        )
        Spacer(Modifier.width(Space.Inline))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(id, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(Space.Gap))
            Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
}
@Composable
internal fun BackupPage(
    busy: Boolean,
    reading: Boolean,
    progress: Float?,
    imported: Boolean,
    error: String?,
    onPick: () -> Unit,
) {
    val colors = LocalChatColors.current
    PageColumn {
        PageHeader(
            title = stringResource(R.string.onboarding_backup_title),
            description = stringResource(R.string.onboarding_backup_hint),
        )
        val tint = if (busy) colors.placeholder else MaterialTheme.colorScheme.primary
        val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
        val press = rememberLiquidControlPress()
        val scene = LocalBackdropSource.current?.scene
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .then(
                    if (liquid) {
                        // Liquid：首启页没有壁纸 / backdrop，导入入口用共享 ControlGlass 的
                        // 实底转玻璃：静息是浅填充胶囊，按住才形变 / 面光（Simple 的描边去掉）。
                        Modifier
                            .controlPress(press)
                            .then(
                                if (press != null) Modifier.controlThumb(colors.fieldBackground, scene, press)
                                else Modifier.clip(PillShape).background(colors.fieldBackground),
                            )
                            .semantics {
                                role = Role.Button
                                if (busy) disabled()
                            }
                            .simpleRowClick(if (busy) colors.placeholder else MaterialTheme.colorScheme.onSurface, onPick, !busy)
                    } else {
                        Modifier
                            .clip(MenuShape)
                            .border(1.dp, colors.outline, MenuShape)
                            .clickable(enabled = !busy, role = Role.Button, onClick = onPick)
                    },
                )
                .padding(horizontal = Space.Card, vertical = Space.Inline),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Upload, null, Modifier.size(20.dp), tint = tint)
            Spacer(Modifier.width(Space.Inline))
            Text(
                text = stringResource(if (imported) R.string.onboarding_import_again else R.string.onboarding_import),
                style = MaterialTheme.typography.titleSmall,
                color = if (busy) colors.placeholder else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Icon(AppIcons.ChevronRight, null, Modifier.size(18.dp), tint = colors.placeholder)
        }
        StatusArea {
            when {
                // 0 先不给百分比：停在 0% 看着像卡死（与设置页同一处理），等真有进展再显示
                progress != null && progress > 0f -> {
                    val value = progress.coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { value },
                        modifier = Modifier.fillMaxWidth().clip(PillShape),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = colors.outline,
                        drawStopIndicator = {},
                    )
                    Text(
                        text = stringResource(R.string.onboarding_import_progress, (value * 100).toInt()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                reading || progress != null -> {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().clip(PillShape),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = colors.outline,
                    )
                    Text(
                        text = stringResource(if (reading) R.string.onboarding_import_reading else R.string.import_working),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                error != null -> Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                imported -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.CircleCheck, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(Space.Gap))
                    Text(
                        text = stringResource(R.string.onboarding_imported),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThemePage(selected: AccentColor, onSelect: (AccentColor) -> Unit) {
    val dark = LocalIsDarkTheme.current
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    PageColumn {
        PageHeader(title = stringResource(R.string.onboarding_theme_title))
        FlowRow(
            Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(Space.Gap),
            verticalArrangement = Arrangement.spacedBy(Space.Gap),
        ) {
            AccentColor.entries.forEach { accent ->
                val isSelected = accent == selected
                val description = stringResource(R.string.a11y_accent_color, accent.label)
                val interaction = remember { MutableInteractionSource() }
                Column(
                    Modifier
                        .width(64.dp)
                        .then(
                            if (liquid) {
                                // Liquid：色块卡片给中性按压 / 选中反馈（不恢复水波纹），
                                // 单选语义与色环 / 勾不变。
                                Modifier.neutralPressFeedback(interaction, SoftShape, selected = isSelected)
                                    .selectable(
                                        selected = isSelected,
                                        role = Role.RadioButton,
                                        interactionSource = interaction,
                                        indication = null,
                                        onClick = { onSelect(accent) },
                                    )
                            } else {
                                Modifier.clip(SoftShape)
                                    .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(accent) })
                            },
                        )
                        .semantics(mergeDescendants = true) { contentDescription = description }
                        .padding(vertical = Space.Gap),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        if (isSelected) {
                            Box(Modifier.size(48.dp).border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape))
                        }
                        Box(
                            Modifier.size(38.dp).clip(CircleShape).background(accent.primary(dark)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isSelected) Icon(AppIcons.Check, null, Modifier.size(18.dp), tint = Color.White)
                        }
                    }
                    Spacer(Modifier.height(Space.Gap))
                    Text(
                        text = accent.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                    )
                }
            }
        }
    }
}

