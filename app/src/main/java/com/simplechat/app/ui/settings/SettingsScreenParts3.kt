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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import com.simplechat.app.ui.theme.LocalWallpaper
import com.simplechat.app.ui.theme.rememberWallpaperBitmap
import com.simplechat.app.ui.theme.drawWallpaper
import androidx.compose.ui.draw.drawBehind
import com.simplechat.app.ui.theme.AccentColor
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import com.simplechat.app.ui.theme.ThemeMode
import com.simplechat.app.ui.theme.InputStylePreset
import com.simplechat.app.ui.theme.primary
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
    inputStyle: InputStylePreset,
    onThemeChange: (ThemeMode) -> Unit,
    onAccentChange: (AccentColor) -> Unit,
    onInputStyleChange: (InputStylePreset) -> Unit,
    onIconChange: (Boolean) -> Unit,
    onOpenCustomTheme: () -> Unit,
) {
    /*
     * 外观按「改什么」分三节，每张卡只回答一个问题：
     *   主题 —— 显示模式（三选一平铺）+ 主题色色块；
     *   界面 —— 输入框风格、图标风格；
     *   字体与壁纸 —— 自定义主题编辑器入口（主题 / 字体 / 壁纸都在里面）。
     * 旧版把主题色、输入框、图标、编辑器四件事塞在「主题」一张卡里，
     * 想换输入框风格得先扫过七个色块；拆开后入口各归其位。
     */
    SettingsSectionLabel(stringResource(R.string.settings_accent))
    SettingsCard {
        listOf(
            ThemeMode.SYSTEM to AppIcons.Monitor,
            ThemeMode.LIGHT to AppIcons.Sun,
            ThemeMode.DARK to AppIcons.Moon,
        ).forEachIndexed { index, (mode, icon) ->
            if (index > 0) RowDivider()
            SettingsChoiceRow(icon, themeModeLabel(mode), mode == themeMode) { onThemeChange(mode) }
        }

        RowDivider(inset = Space.Screen)
        // 色块本身没有文字，紧跟「深色」一行会认不出是什么；一句小标题足够，不写说明。
        Text(
            text = stringResource(R.string.settings_accent_color),
            style = MaterialTheme.typography.labelMedium,
            color = LocalChatColors.current.placeholder,
            modifier = Modifier.padding(start = Space.Screen, top = Space.RowPadY, bottom = 4.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.Screen, vertical = 8.dp),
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
    }

    SettingsSectionLabel(stringResource(R.string.settings_group_interface))
    SettingsCard {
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
    }

    SettingsSectionLabel(stringResource(R.string.settings_group_font_wallpaper))
    SettingsCard {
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
internal fun inputStyleLabel(style: InputStylePreset): String = when (style) {
    InputStylePreset.SIMPLE -> stringResource(R.string.input_style_simple)
    InputStylePreset.CHATGPT -> stringResource(R.string.input_style_chatgpt)
}


// ══════════════════════════════════════════════════════════
//  二级：对话体验（原对话行为）
// ══════════════════════════════════════════════════════════

@Composable
internal fun ChatBehaviorPage(
    stored: StoredSettings,
    onToggleTimeAwareness: (Boolean) -> Unit,
    onOpenCotStyle: () -> Unit,
    onOpenThinking: () -> Unit,
    onOpenAutoCompact: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenLoadingWords: () -> Unit,
) {
    /*
     * 对话体验（原「对话行为」）：把 8 项平铺按「改什么」收成三节。
     *   回复与思考 —— 思考怎么显示、思维链风格、何时自动压缩、等待时显示什么词；
     *   搜索与记忆 —— 搜索范围、跨对话记忆；
     *   上下文 —— 时间感知（本页唯一保留的开关，附一句短说明）。
     * 「长按说话」已迁去「语音与朗读」：它决定输入方式，不属于回复行为。
     */
    SettingsSectionLabel(stringResource(R.string.settings_group_reply_thinking))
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
            icon = AppIcons.Feather,
            label = stringResource(R.string.settings_reasoning_style),
            value = null,
            onClick = onOpenCotStyle,
        )
        RowDivider()
        SettingsNavRow(
            icon = AppIcons.Collapse,
            label = stringResource(R.string.settings_auto_compact_row),
            value = autoCompactThresholdShortSummary(stored),
            onClick = onOpenAutoCompact,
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

    SettingsSectionLabel(stringResource(R.string.settings_group_search_memory))
    SettingsCard {
        SettingsNavRow(
            icon = AppIcons.Search,
            label = stringResource(R.string.settings_search_options),
            value = null,
            onClick = onOpenSearch,
        )
        RowDivider()
        SettingsNavRow(
            icon = AppIcons.Brain,
            label = stringResource(R.string.settings_cross_chat_memory),
            value = stringResource(
                if (stored.crossChatMemory) R.string.settings_state_on else R.string.settings_state_off,
            ),
            onClick = onOpenMemory,
        )
    }

    SettingsSectionLabel(stringResource(R.string.settings_group_context))
    SettingsCard {
        SettingsSwitchRow(
            icon = AppIcons.Clock,
            label = stringResource(R.string.settings_time_awareness),
            checked = stored.timeAwareness,
            onCheckedChange = onToggleTimeAwareness,
        )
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
internal fun autoCompactThresholdShortSummary(stored: StoredSettings): String {
    val modelWindow = autoCompactModelWindow(stored)
    val percent = autoCompactThresholdPercent(
        modelWindow,
        stored.autoCompactThresholdPercent,
    )
    val tokens = autoCompactThresholdTokensForSetting(modelWindow, stored.autoCompactThresholdPercent)
    return stringResource(
        R.string.settings_auto_compact_value_short,
        formatAutoCompactPercent(percent),
        TokenEstimate.format(tokens),
    )
}
