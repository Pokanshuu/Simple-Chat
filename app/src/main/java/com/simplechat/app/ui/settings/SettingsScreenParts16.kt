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
internal fun UsagePage(
    stored: StoredSettings,
    loadTotals: suspend () -> com.simplechat.app.db.UsageTotals,
    loadDaily: suspend (Long) -> List<com.simplechat.app.db.DailyUsage>,
) {
    val colors = LocalChatColors.current
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }
    var balance by remember { mutableStateOf<BalanceRowState>(BalanceRowState.Loading) }
    var totals by remember { mutableStateOf(UsageTotalsUi()) }
    val today = java.time.LocalDate.now()
    val firstDay = today.minusDays(29)
    var daily by remember(firstDay) { mutableStateOf<List<com.simplechat.app.db.DailyUsage>?>(null) }

    LaunchedEffect(stored.baseUrl, stored.apiKey, refreshTick) {
        balance = BalanceRowState.Loading
        balance = when {
            !isOfficialDeepSeekEndpoint(stored.baseUrl) -> BalanceRowState.Unsupported
            stored.apiKey.isBlank() -> BalanceRowState.NoKey
            else -> {
                when (val result = DeepSeekBalance.fetch(stored.baseUrl, stored.apiKey)) {
                    is DeepSeekBalance.Result.Ok ->
                        result.snapshot.primary
                            ?.let { BalanceRowState.Balance(it.currency, it.totalBalance) }
                            ?: BalanceRowState.Failed
                    is DeepSeekBalance.Result.Failed -> BalanceRowState.Failed
                }
            }
        }
    }

    LaunchedEffect(firstDay, refreshTick) {
        val since = firstDay.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        daily = try {
            loadDaily(since)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    LaunchedEffect(refreshTick) {
        totals = runCatching { loadTotals() }.fold(
            onSuccess = { t ->
                UsageTotalsUi(
                    loading = false,
                    replies = t.replies,
                    promptTokens = t.promptTokens,
                    completionTokens = t.completionTokens,
                    cacheHitTokens = t.cacheHitTokens,
                )
            },
            onFailure = { UsageTotalsUi(loading = false, failed = true) },
        )
    }

    val cost = com.simplechat.app.data.Pricing.cost(
        promptTokens = totals.promptTokens,
        completionTokens = totals.completionTokens,
        cacheHitTokens = totals.cacheHitTokens.takeIf { it > 0 },
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.Screen),
    ) {
        Spacer(Modifier.size(Space.Section))

        if (isOfficialDeepSeekEndpoint(stored.baseUrl)) {
            SettingsSectionLabel(stringResource(R.string.settings_deepseek_balance))
            SettingsCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = when (val state = balance) {
                                BalanceRowState.Loading -> "…"
                                is BalanceRowState.Balance -> balanceSymbol(state.currency) + state.total
                                BalanceRowState.NoKey -> stringResource(R.string.settings_balance_no_key)
                                BalanceRowState.Unsupported -> stringResource(R.string.settings_balance_unsupported)
                                BalanceRowState.Failed -> stringResource(R.string.settings_balance_failed)
                            },
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        IconCircleButton(
                            icon = AppIcons.Refresh,
                            contentDescription = stringResource(R.string.settings_balance_refresh),
                            onClick = { refreshTick++ },
                            size = 36.dp,
                            iconSize = 18.dp,
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                        IconCircleButton(
                            icon = AppIcons.ExternalLink,
                            contentDescription = stringResource(R.string.settings_balance_top_up),
                            onClick = { openInBrowser(context, "https://platform.deepseek.com/usage") },
                            size = 36.dp,
                            iconSize = 18.dp,
                        )
                    }
                }
            }

            Spacer(Modifier.size(Space.Section))
        }

        SettingsSectionLabel(stringResource(R.string.stats_usage_title_all))
        SettingsCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                UsageStatRow(
                    label = stringResource(R.string.stats_usage_requests),
                    value = stringResource(R.string.stats_usage_requests_value, totals.replies),
                )
                UsageStatRow(
                    label = stringResource(R.string.stats_usage_input),
                    value = "${TokenEstimate.format(totals.promptTokens)} tokens",
                )
                UsageStatRow(
                    label = stringResource(R.string.stats_usage_output),
                    value = "${TokenEstimate.format(totals.completionTokens)} tokens",
                )
                if (totals.cacheHitTokens > 0) {
                    UsageStatRow(
                        label = stringResource(R.string.stats_usage_cache_hit),
                        value = "${TokenEstimate.format(totals.cacheHitTokens)} tokens",
                    )
                }
                if (isOfficialDeepSeekEndpoint(stored.baseUrl)) {
                    UsageStatRow(
                        label = stringResource(R.string.stats_usage_cost),
                        value = com.simplechat.app.data.Pricing.format(cost),
                    )
                    Text(
                        text = stringResource(R.string.stats_usage_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.placeholder,
                    )
                }
            }
        }

        daily?.let { rows ->
            SettingsSectionLabel(stringResource(R.string.stats_usage_recent))
            SettingsCard { DailyUsageChart(firstDay, rows) }
        }
        Spacer(Modifier.size(Space.Section))
    }
}

@Composable
internal fun UsageStatRow(label: String, value: String) {
    val colors = LocalChatColors.current
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = colors.placeholder,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
// ══════════════════════════════════════════════════════════
//  诊断日志
// ══════════════════════════════════════════════════════════

/**
 * 将当前运行日志与最近一次崩溃堆栈作为同一份诊断内容导出。
 * 运行日志保存在进程内存，崩溃堆栈单独保存在本地文件；清空操作同时删除两者。
 */
