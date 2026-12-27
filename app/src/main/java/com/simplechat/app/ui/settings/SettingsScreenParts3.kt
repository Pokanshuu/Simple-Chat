package com.simplechat.app.ui.settings

import android.content.Intent
import java.io.File
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import com.simplechat.app.data.ChatRepository
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.collectAsState
import com.simplechat.app.ui.common.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlin.reflect.KProperty
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import com.simplechat.app.BuildConfig
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.simplechat.app.ui.common.MenuShape
import com.simplechat.app.ui.common.SegmentedSwitch
import com.simplechat.app.ui.common.BubbleShapeOut
import com.simplechat.app.App
import com.simplechat.app.R
import com.simplechat.app.data.ApiKey
import com.simplechat.app.net.UpdateChecker
import com.simplechat.app.net.UpdateDownloader
import com.simplechat.app.net.UpdateInstaller
import com.simplechat.app.net.DeepSeekBalance
import com.simplechat.app.net.isOfficialDeepSeekEndpoint
import com.simplechat.app.data.AppLanguage
import com.simplechat.app.data.ImportMode
import com.simplechat.app.data.import.DeepSeekShare
import com.simplechat.app.data.Res
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.ThinkingAfter
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.data.ThinkingDuring
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.data.Diagnostics
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.data.normalizeLoadingWord
import com.simplechat.app.data.ApiProfile
import com.simplechat.app.data.BalancedAutoCompactThresholdPercent
import com.simplechat.app.data.DefaultAutoCompactThresholdSentinel
import com.simplechat.app.data.MinAutoCompactThresholdPercent
import com.simplechat.app.data.userMessage
import com.simplechat.app.data.copyExportFile
import com.simplechat.app.data.copyExportFileToDescriptor
import com.simplechat.app.data.destinationSize
import com.simplechat.app.data.stageArchive
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ModelCapabilityOverride
import com.simplechat.app.net.ReasoningWire
import com.simplechat.app.net.ModelCatalog
import com.simplechat.app.net.DeepSeekTts
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppConfirmDialog
import com.simplechat.app.ui.common.GlassDialogCard
import com.simplechat.app.ui.common.rememberDialogMotion
import com.simplechat.app.ui.common.EmptyPlaceholder
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuCheck
import com.simplechat.app.ui.common.AppMenuDivider
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.chat.Preset
import com.simplechat.app.ui.chat.SpeechVoice
import com.simplechat.app.ui.chat.autoCompactDefaultThresholdPercent
import com.simplechat.app.ui.chat.autoCompactThresholdPercent
import com.simplechat.app.ui.chat.autoCompactThresholdTokensForSetting
import com.simplechat.app.ui.chat.autoCompactThresholdTokensForPercent
import com.simplechat.app.ui.chat.loadSpeechVoices
import com.simplechat.app.ui.chat.rememberSpeechOutput
import com.simplechat.app.ui.common.PageHeaderAction
import com.simplechat.app.ui.common.AppSlider
import com.simplechat.app.ui.common.AppSwitch
import com.simplechat.app.ui.common.CloudSyncEnabled
import com.simplechat.app.ui.common.ContainerShape
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.FoldAnimMs
import com.simplechat.app.ui.common.MotionDurationMs
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.common.screenTransform
import com.simplechat.app.ui.common.pageUnderlay
import dev.simpleui.android.simpleRowClick
import androidx.compose.ui.draw.clipToBounds
import dev.simpleui.android.CornerGeometry
import dev.simpleui.android.LensScene
import dev.simpleui.android.LocalLiquidSettings
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.SurfaceRole
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.controlPress
import dev.simpleui.android.controlThumb
import dev.simpleui.android.liveWindowBackdrop
import dev.simpleui.android.rememberLiquidControlPress
import dev.simpleui.android.styledClickable
import dev.simpleui.android.styledSelectable
import dev.simpleui.android.SimpleSettingsActionRow
import dev.simpleui.android.SimpleDialogTextAction
import dev.simpleui.android.SimpleSettingsCard
import dev.simpleui.android.SimpleSettingsChoiceRow
import dev.simpleui.android.SimpleSettingsInfoRow
import dev.simpleui.android.SimpleSettingsRowDivider
import dev.simpleui.android.SimpleSettingsSectionLabel
import dev.simpleui.android.SimpleSettingsStyle
import dev.simpleui.android.SimpleSettingsToggleRow
import dev.simpleui.android.SimpleSettingsValueRow
import dev.simpleui.android.styledSurface
import dev.simpleui.android.progressiveGlassEdge
import dev.simpleui.android.LiquidGrid
import androidx.compose.ui.platform.testTag
import dev.simpleui.android.ViewportEdge
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.LocalWallpaper
import com.simplechat.app.ui.theme.rememberWallpaperBitmap
import com.simplechat.app.ui.theme.drawWallpaper
import androidx.compose.ui.draw.drawBehind
import com.simplechat.app.ui.theme.rememberBackdropSource
import com.simplechat.app.ui.theme.recordBackdrop
import com.simplechat.app.ui.theme.rememberLiveBlurAvailable
import com.simplechat.app.ui.theme.AccentColor
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import com.simplechat.app.ui.theme.ThemeMode
import com.simplechat.app.ui.theme.UiStylePreset
import com.simplechat.app.ui.theme.InputStylePreset
import com.simplechat.app.ui.theme.dialogBackdropScene
import com.simplechat.app.ui.theme.primary
import com.simplechat.app.ui.theme.rememberGlassPlate
import com.simplechat.app.ui.theme.tokens.AppTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull


@Composable
internal fun AppearancePage(
    stored: StoredSettings,
    themeMode: ThemeMode,
    accentColor: AccentColor,
    uiStyle: UiStylePreset,
    inputStyle: InputStylePreset,
    onThemeChange: (ThemeMode) -> Unit,
    onAccentChange: (AccentColor) -> Unit,
    onUiStyleChange: (UiStylePreset) -> Unit,
    onInputStyleChange: (InputStylePreset) -> Unit,
    onIconChange: (Boolean) -> Unit,
    onOpenCustomTheme: () -> Unit,
) {
    SettingsSectionLabel(stringResource(R.string.settings_theme_mode))
    SettingsCard {
        listOf(
            ThemeMode.SYSTEM to AppIcons.Monitor,
            ThemeMode.LIGHT to AppIcons.Sun,
            ThemeMode.DARK to AppIcons.Moon,
        ).forEachIndexed { index, (mode, icon) ->
            if (index > 0) RowDivider()
            SettingsChoiceRow(icon, themeModeLabel(mode), mode == themeMode) { onThemeChange(mode) }
        }
    }

    SettingsSectionLabel(stringResource(R.string.settings_accent))

    SettingsCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AccentColor.entries.forEach { color ->
                AccentSwatch(
                    color = color,
                    selected = color == accentColor,
                    onClick = { onAccentChange(color) },
                )
            }
        }
        RowDivider(inset = Space.Screen)
        SettingsDropdownRow(
            icon = AppIcons.Palette,
            title = stringResource(R.string.settings_ui_style),
            options = UiStylePreset.entries,
            selected = uiStyle,
            optionLabel = { uiStyleLabel(it) },
            onSelect = onUiStyleChange,
        )
        RowDivider(inset = Space.Screen)
        SettingsDropdownRow(
            icon = AppIcons.Edit,
            title = stringResource(R.string.settings_input_style),
            options = InputStylePreset.entries,
            selected = inputStyle,
            optionLabel = { inputStyleLabel(it) },
            onSelect = onInputStyleChange,
        )
        RowDivider(inset = Space.Screen)
        SettingsDropdownRow(
            icon = if (stored.useSimpleCatIcon) AppIcons.SimpleCat else AppIcons.ClassicMessageSquare,
            title = stringResource(R.string.settings_icon_style),
            options = listOf(false, true),
            selected = stored.useSimpleCatIcon,
            optionLabel = { stringResource(if (it) R.string.settings_icon_simple_cat else R.string.settings_icon_classic) },
            optionIcon = { if (it) AppIcons.SimpleCat else AppIcons.ClassicMessageSquare },
            onSelect = onIconChange,
        )
        RowDivider(inset = Space.Screen)
        SettingsNavRow(
            icon = AppIcons.Image,
            label = stringResource(R.string.settings_custom_theme),
            value = null,
            onClick = onOpenCustomTheme,
        )
    }
}


@Composable
internal fun <T> SettingsDropdownRow(
    icon: ImageVector?,
    title: String,
    options: List<T>,
    selected: T,
    optionLabel: @Composable (T) -> String,
    optionIcon: (T) -> ImageVector? = { null },
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        SettingsValueRow(
            icon = icon,
            label = title,
            value = optionLabel(selected),
            trailingIcon = if (expanded) AppIcons.ChevronUp else AppIcons.ChevronDown,
            onClick = { expanded = true },
        )
        AppMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                // 单选组：RadioButton + selected，TalkBack 会读“已选中 / 未选中”。
                AppMenuItem(
                    label = optionLabel(option),
                    icon = optionIcon(option),
                    selected = option == selected,
                    singleChoice = true,
                ) {
                    expanded = false
                    if (option != selected) onSelect(option)
                }
            }
        }
    }
}


@Composable
internal fun uiStyleLabel(style: UiStylePreset): String = when (style) {
    UiStylePreset.SIMPLE -> stringResource(R.string.ui_style_simple)
    UiStylePreset.LIQUID -> stringResource(R.string.ui_style_liquid)
}


@Composable
internal fun inputStyleLabel(style: InputStylePreset): String = when (style) {
    InputStylePreset.SIMPLE -> stringResource(R.string.input_style_simple)
    InputStylePreset.CHATGPT -> stringResource(R.string.input_style_chatgpt)
}


// ══════════════════════════════════════════════════════════
//  二级：对话行为
// ══════════════════════════════════════════════════════════

@Composable
internal fun ChatBehaviorPage(
    stored: StoredSettings,
    onToggleTimeAwareness: (Boolean) -> Unit,
    onOpenCotStyle: () -> Unit,
    onOpenThinking: () -> Unit,
    onOpenAutoCompact: () -> Unit,
    onOpenSearch: () -> Unit,
    onToggleHoldToTalk: (Boolean) -> Unit,
    onOpenLoadingWords: () -> Unit,
) {
    SettingsSectionLabel(stringResource(R.string.settings_group_display))

    SettingsCard {
        SettingsNavRow(
            icon = AppIcons.Sparkles,
            label = stringResource(R.string.settings_thinking_title),
            value = when {
                /*
                 * 关闭 = 生成中只显示尾巴、生成结束折叠；打开后才有「进一步设置」。
                 * 入口值只说"默认折叠还是展开"，不把"尾巴"这种中间态写进来。
                 */
                stored.thinkingDisplay.effectiveAfter() == ThinkingAfter.EXPAND ->
                    stringResource(R.string.settings_thinking_state_expand)
                else -> stringResource(R.string.settings_thinking_state_collapsed)
            },
            onClick = onOpenThinking,
        )
        RowDivider()
        SettingsNavRow(
            icon = AppIcons.Collapse,
            label = stringResource(R.string.settings_auto_compact),
            value = autoCompactThresholdSummary(stored),
            onClick = onOpenAutoCompact,
        )
        RowDivider()
        SettingsSwitchRow(
            icon = AppIcons.Mic,
            label = stringResource(R.string.settings_hold_to_talk),
            checked = stored.holdToTalk,
            onCheckedChange = onToggleHoldToTalk,
        )
        RowDivider()
        SettingsNavRow(
            icon = AppIcons.Edit,
            label = stringResource(R.string.settings_loading_words),
            value = if (stored.loadingWords.isEmpty()) stringResource(R.string.loading_words_default)
                else stringResource(R.string.loading_words_count, stored.loadingWords.size),
            onClick = onOpenLoadingWords,
        )
    }
    SettingsSectionLabel(stringResource(R.string.settings_group_conversation_style))
    SettingsCard {
        SettingsNavRow(
            icon = AppIcons.Sparkles,
            label = stringResource(R.string.settings_cot_style_experimental),
            value = null,
            onClick = onOpenCotStyle,
        )
    }

    SettingsSectionLabel(stringResource(R.string.settings_group_time))
    SettingsCard {
        SettingsSwitchRow(
            icon = AppIcons.Clock,
            label = stringResource(R.string.settings_time_awareness),
            checked = stored.timeAwareness,
            onCheckedChange = onToggleTimeAwareness,
        )
    }
    // 说明文字跟设置页其它说明同一个位置：卡片外、左对齐缩进 4dp 的次级灰小字
    Text(
        text = stringResource(R.string.settings_time_awareness_hint),
        style = MaterialTheme.typography.bodySmall,
        color = LocalChatColors.current.placeholder,
        modifier = Modifier.padding(start = 4.dp, top = 12.dp),
    )

    SettingsSectionLabel(stringResource(R.string.settings_group_search))
    SettingsCard {
        SettingsNavRow(AppIcons.Search, stringResource(R.string.settings_search_options), null, onOpenSearch)
    }
}


internal fun autoCompactModelWindow(stored: StoredSettings): Int {
    val provider = runCatching { ProviderKind.valueOf(stored.providerId) }
        .getOrDefault(ProviderKind.DEEPSEEK)
    return ModelCatalog.find(
        kind = provider,
        modelId = stored.modelId,
        contextWindows = stored.modelContextWindows,
        metadata = stored.modelMetadata,
        overrides = stored.modelOverrides,
    ).contextWindow
}


@Composable
internal fun autoCompactThresholdSummary(stored: StoredSettings): String {
    val modelWindow = autoCompactModelWindow(stored)
    val percent = autoCompactThresholdPercent(
        modelWindow,
        stored.autoCompactThresholdPercent,
    )
    val tokens = autoCompactThresholdTokensForSetting(modelWindow, stored.autoCompactThresholdPercent)
    return stringResource(
        R.string.settings_auto_compact_value,
        formatAutoCompactPercent(percent),
        TokenEstimate.format(tokens),
    )
}
