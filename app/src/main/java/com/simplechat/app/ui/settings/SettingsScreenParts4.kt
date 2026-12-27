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



internal fun formatAutoCompactPercent(percent: Float): String =
    if (kotlin.math.abs(percent - percent.roundToInt()) < 0.05f) percent.roundToInt().toString()
    else String.format(Locale.US, "%.1f", percent)


/**
 * 自动压缩阈值。
 *
 * 滑块控制“已用上下文达到窗口多少百分比时自动压缩”。25% / 50% 是经济与平衡
 * 两个阻尼点，右端默认档按保留 32k 反推。拖动时只改本地预览，松手才写 DataStore。
 */

@Composable
internal fun AutoCompactPage(
    thresholdPercent: Int,
    modelWindow: Int,
    onSetPercent: (Int) -> Unit,
) {
    val defaultPercent = autoCompactDefaultThresholdPercent(modelWindow)
    val minimumPercent = MinAutoCompactThresholdPercent.toFloat().coerceAtMost(defaultPercent)
    val actualPercent = autoCompactThresholdPercent(modelWindow, thresholdPercent)
    var draft by remember(thresholdPercent, modelWindow) { mutableStateOf(actualPercent) }
    val shownPercent = draft.coerceIn(minimumPercent, defaultPercent)
    val thresholdTokens = autoCompactThresholdTokensForPercent(modelWindow, shownPercent)
    val hasBalancedStop = defaultPercent > BalancedAutoCompactThresholdPercent.toFloat()
    val stops = buildList {
        add(minimumPercent)
        if (hasBalancedStop) add(BalancedAutoCompactThresholdPercent.toFloat())
        add(defaultPercent)
    }.distinct()
    val stopLabels = stops.map { stop ->
        when (stop) {
            minimumPercent -> stringResource(R.string.settings_auto_compact_economy)
            defaultPercent -> stringResource(R.string.settings_auto_compact_default)
            else -> stringResource(R.string.settings_auto_compact_balanced)
        }
    }
    val stopPositions = stops.map { stop ->
        if (defaultPercent == minimumPercent) 0f
        else (stop - minimumPercent) / (defaultPercent - minimumPercent)
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(Space.Gap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.settings_auto_compact),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = stringResource(
                R.string.settings_auto_compact_value,
                formatAutoCompactPercent(shownPercent),
                TokenEstimate.format(thresholdTokens),
            ),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.Screen, vertical = Space.Gap)) {
            AppSlider(
                value = draft,
                onValueChange = { draft = it },
                valueRange = minimumPercent..defaultPercent,
                detents = stops,
                tickLabels = stopLabels,
                tickPositions = stopPositions,
                selectedTick = stops.indexOfFirst { kotlin.math.abs(it - shownPercent) < 0.05f },
                onValueChangeFinished = {
                    onSetPercent(
                        if (kotlin.math.abs(shownPercent - defaultPercent) < 0.05f) {
                            DefaultAutoCompactThresholdSentinel
                        } else {
                            shownPercent.roundToInt()
                        },
                    )
                },
            )
        }
    }
}


@Composable
internal fun CotStylePage(
    stored: StoredSettings,
    onToggleBanEnglishThinking: (Boolean) -> Unit,
) {
    SettingsCard {
        SettingsSwitchRow(
            icon = AppIcons.Sparkles,
            label = stringResource(R.string.settings_ban_english_thinking),
            checked = stored.banEnglishThinking,
            onCheckedChange = onToggleBanEnglishThinking,
        )
    }
}


/**
 * 二级：思考过程（docs/42 §52.4.1，本轮改为独立二级页，见 docs/46 §46.7）。
 *
 * 结构是"总开关 → 打开后才出现的两阶段策略"：
 * 关着的时候这一页只有一行，和旧版观感一致；打开后「生成中」与「生成结束」
 * 各自一张卡片，结构本身说明白了这是两段。
 */

@Composable
internal fun ThinkingDisplayControls(
    thinking: ThinkingDisplaySettings,
    onSetThinkingDisplay: (ThinkingDisplaySettings) -> Unit,
) {
    SettingsCard {
        SettingsSwitchRow(
            label = stringResource(R.string.settings_thinking_expand),
            checked = thinking.expand,
            onCheckedChange = { onSetThinkingDisplay(thinking.copy(expand = it)) },
        )
    }

    if (thinking.expand) {
        SettingsSectionLabel(stringResource(R.string.settings_thinking_during))
        SettingsCard {
            SettingsChoiceRow(
                icon = null,
                label = stringResource(R.string.settings_thinking_during_full),
                selected = thinking.during == ThinkingDuring.FULL,
                onClick = { onSetThinkingDisplay(thinking.copy(during = ThinkingDuring.FULL)) },
            )
            RowDivider()
            SettingsChoiceRow(
                icon = null,
                label = stringResource(R.string.settings_thinking_during_partial),
                selected = thinking.during == ThinkingDuring.PARTIAL,
                onClick = { onSetThinkingDisplay(thinking.copy(during = ThinkingDuring.PARTIAL)) },
            )
        }

        SettingsSectionLabel(stringResource(R.string.settings_thinking_after))
        SettingsCard {
            SettingsChoiceRow(
                icon = null,
                label = stringResource(R.string.settings_thinking_after_expand),
                selected = thinking.after == ThinkingAfter.EXPAND,
                onClick = { onSetThinkingDisplay(thinking.copy(after = ThinkingAfter.EXPAND)) },
            )
            RowDivider()
            SettingsChoiceRow(
                icon = null,
                label = stringResource(R.string.settings_thinking_after_collapse),
                selected = thinking.after == ThinkingAfter.COLLAPSE,
                onClick = { onSetThinkingDisplay(thinking.copy(after = ThinkingAfter.COLLAPSE)) },
            )
        }
    }
}


@Composable
internal fun SearchSettingsPage(
    stored: StoredSettings,
    onToggleSearchInactiveBranches: (Boolean) -> Unit,
    onToggleSearchReasoning: (Boolean) -> Unit,
) {
    SettingsCard {
        SettingsSwitchRow(
            label = stringResource(R.string.settings_search_inactive_branches),
            checked = stored.searchInactiveBranches,
            onCheckedChange = onToggleSearchInactiveBranches,
        )
        RowDivider(inset = Space.Screen)
        SettingsSwitchRow(
            label = stringResource(R.string.settings_search_reasoning),
            checked = stored.searchReasoning,
            onCheckedChange = onToggleSearchReasoning,
        )
    }

}


@Composable
internal fun MemoryPage(
    stored: StoredSettings,
    onToggleCrossChatMemory: (Boolean) -> Unit,
    onCrossChatMemoryLimitChange: (Int) -> Unit,
) {
    var memoryLimitMenuOpen by remember { mutableStateOf(false) }
    Text(
        text = stringResource(R.string.settings_memory_hint),
        style = MaterialTheme.typography.bodySmall,
        color = LocalChatColors.current.placeholder,
        modifier = Modifier.settingsSectionGrid(),
    )
    SettingsCard {
        SettingsSwitchRow(
            icon = AppIcons.Brain,
            label = stringResource(R.string.settings_cross_chat_memory),
            checked = stored.crossChatMemory,
            onCheckedChange = { enabled ->
                if (!enabled) memoryLimitMenuOpen = false
                onToggleCrossChatMemory(enabled)
            },
        )
        if (stored.crossChatMemory) {
            RowDivider()
            Box {
                SettingsNavRow(
                    icon = AppIcons.ListChecks,
                    label = stringResource(R.string.settings_cross_chat_memory_limit),
                    value = stringResource(
                        R.string.settings_cross_chat_memory_limit_value,
                        stored.crossChatMemoryLimit,
                    ),
                    onClick = { memoryLimitMenuOpen = true },
                )
                AppMenu(
                    expanded = memoryLimitMenuOpen,
                    onDismissRequest = { memoryLimitMenuOpen = false },
                ) {
                    (1..10).forEach { count ->
                        AppMenuItem(
                            label = stringResource(R.string.settings_cross_chat_memory_limit_value, count),
                            selected = count == stored.crossChatMemoryLimit,
                            singleChoice = true,
                            onClick = {
                                memoryLimitMenuOpen = false
                                onCrossChatMemoryLimitChange(count)
                            },
                        )
                    }
                }
            }
        }
    }
}
