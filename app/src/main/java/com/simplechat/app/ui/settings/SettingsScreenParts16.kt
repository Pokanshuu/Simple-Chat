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
@Composable
internal fun DiagnosticsPage(
    exportMessage: String?,
    exportBusy: Boolean,
    onExportReport: () -> Unit,
) {
    val colors = LocalChatColors.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var exportMenuOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var lines by remember { mutableStateOf(Diagnostics.snapshot()) }
    fun fullDiagnosticText(): String = buildString {
        append(Diagnostics.exportText())
        val crash = com.simplechat.app.data.CrashDiagnostics.text(context)
        if (crash != null) {
            appendLine()
            appendLine("Latest crash report")
            appendLine("----------")
            append(crash)
        }
    }

    // 日志是活的：停在页面上时每秒拉一次，用户一边复现一边就能看到新行。
    LaunchedEffect(Unit) {
        while (true) {
            lines = Diagnostics.snapshot()
            kotlinx.coroutines.delay(1000)
        }
    }

    val saveFile = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = runCatching {
                withContext(Dispatchers.IO) {
                    val text = fullDiagnosticText()
                    val stream = context.contentResolver.openOutputStream(uri, "wt")
                        ?: error("no output stream")
                    stream.use { it.write(text.toByteArray()) }
                }
            }.isSuccess
            android.widget.Toast.makeText(
                context,
                Res.get(if (ok) R.string.diagnostics_saved else R.string.diagnostics_save_failed),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }
    SettingsSectionLabel(stringResource(R.string.about_diagnostics_group))

    SettingsCard {
        Box {
            SettingsActionRow(
                label = stringResource(R.string.diagnostics_export),
                hint = stringResource(R.string.diagnostics_count, lines.size),
                onClick = { exportMenuOpen = true },
            )
            AppMenu(expanded = exportMenuOpen, onDismissRequest = { exportMenuOpen = false }) {
                AppMenuItem(stringResource(R.string.diagnostics_copy), AppIcons.Copy) {
                    exportMenuOpen = false
                    clipboard.setText(AnnotatedString(fullDiagnosticText()))
                    android.widget.Toast.makeText(context, Res.get(R.string.diagnostics_copied), android.widget.Toast.LENGTH_SHORT).show()
                }
                AppMenuItem(stringResource(R.string.diagnostics_export), AppIcons.Share) {
                    exportMenuOpen = false
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "SimpleChat diagnostics")
                        putExtra(Intent.EXTRA_TEXT, fullDiagnosticText())
                    }
                    context.startActivity(Intent.createChooser(send, Res.get(R.string.diagnostics_export)))
                }
                AppMenuItem(stringResource(R.string.diagnostics_save_file), AppIcons.Download) {
                    exportMenuOpen = false
                    val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
                    saveFile.launch("SimpleChat-diagnostics-$stamp.txt")
                }
            }
        }
        RowDivider()
        SettingsActionRow(
            label = stringResource(R.string.diagnostics_clear),
            hint = null,
            onClick = {
                Diagnostics.clear()
                com.simplechat.app.data.CrashDiagnostics.clear(context)
                lines = emptyList()
            },
        )
    }

    SettingsSectionLabel(stringResource(R.string.diagnostics_backup_title))
    SettingsCard {
        SettingsActionRow(
            label = stringResource(R.string.import_report_export),
            hint = stringResource(R.string.import_report_hint),
            onClick = onExportReport,
            enabled = !exportBusy,
        )
    }

    if (exportBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
    exportMessage?.let {
        Text(it, modifier = Modifier.padding(horizontal = Space.Screen, vertical = Space.RowPadY),
            style = MaterialTheme.typography.bodySmall, color = colors.processText)
    }

    SettingsSectionLabel(stringResource(R.string.diagnostics_log_section))

    if (lines.isEmpty()) {
        Text(
            text = stringResource(R.string.diagnostics_empty),
            style = MaterialTheme.typography.labelMedium,
            color = colors.placeholder,
            modifier = Modifier.padding(horizontal = Space.Screen, vertical = Space.RowPadY),
        )
    } else {
        /*
         * 只渲染最近 300 行：环形缓冲有 2000 条，全画出来会让这一页变成卡顿现场。
         * 复制 / 导出仍是完整内容 —— 看的是样本，交出去的是全量。
         */
        lines.takeLast(300).asReversed().forEach { line ->
            Text(
                text = line,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = colors.processText,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.Screen, vertical = 2.dp),
            )
        }
    }
}

// ══════════════════════════════════════════════════════════
//  自定义字体
// ══════════════════════════════════════════════════════════

/** 从 content Uri 读展示名（文件管理器里看到的文件名）。 */
internal fun displayNameOf(context: android.content.Context, uri: android.net.Uri): String? =
    runCatching {
        context.contentResolver
            .query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()

// ══════════════════════════════════════════════════════════
//  壁纸
// ══════════════════════════════════════════════════════════

// ══════════════════════════════════════════════════════════
//  第三方声音模型 API
// ══════════════════════════════════════════════════════════

/**
 * 第三方声音模型（TTS）配置页。
 *
 * 结构对齐「独立工具 API → 搜索 / 文件 / 生图」：端点、密钥、模型、协议。
 * 音色清单是 TTS 特有的：服务端能列就列，不能列就靠手填（见 [VoiceApiConfig]）。
 *
 * ⚠️ 当前**尚未接线播放**：选中的第三方音色会写进 `ttsVoiceName`，
 * 但真正的合成仍走系统 TTS / DeepSeek 官方通道。接线点在
 * `SpeechOutput`（按 `stored.voiceApi.enabled` 分流到 `POST /v1/audio/speech`）。
 */
@Composable
internal fun VoiceApiPage(
    stored: StoredSettings,
    store: SettingsStore,
) {
    val config = stored.voiceApi
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableIntStateOf(0) }

    fun save(updated: com.simplechat.app.data.VoiceApiConfig) {
        scope.launch { runCatching { store.setVoiceApi(updated) } }
    }

    SettingsCard {
        SettingsSwitchRow(
            label = stringResource(R.string.tts_third_party_enable),
            checked = config.enabled,
            onCheckedChange = { save(config.copy(enabled = it)) },
        )
    }
    if (!config.enabled) return

    SettingsSectionLabel(stringResource(R.string.service_connection))
    SettingsCard {
        val preset = com.simplechat.app.data.VoiceApiConfig.qwenDashScopePreset()
        val presetApplied = config.baseUrl == preset.baseUrl && config.adapter == preset.adapter && config.model == preset.model
        if (!presetApplied) {
            SettingsActionRow(
                label = stringResource(R.string.tts_third_party_preset_qwen),
                hint = stringResource(R.string.tts_third_party_preset_qwen_hint),
                onClick = {
                    save(config.copy(baseUrl = preset.baseUrl, adapter = preset.adapter, model = preset.model,
                        customVoices = config.customVoices + preset.customVoices.filterNot { it in config.allVoices },
                        voiceLabels = preset.voiceLabels + config.voiceLabels))
                },
            )
            RowDivider(inset = Space.Screen)
        }
        /*
         * 协议放最前面：它决定端点路径、请求体结构和内置音色表。
         * 以前只能靠「填入千问预设」间接切换，配别的服务商时根本改不了。
         */
        SettingsNavRow(
            icon = null,
            label = stringResource(R.string.tts_third_party_adapter),
            value = com.simplechat.app.data.VoiceCatalog.adapterLabel(config.adapter),
            onClick = { dialog = 5 },
        )
        RowDivider(inset = Space.Screen)
        SettingsNavRow(
            icon = null,
            label = "Base URL",
            value = config.baseUrl.ifBlank { stringResource(R.string.value_follow_system) },
            onClick = { dialog = 1 },
        )
        RowDivider(inset = Space.Screen)
        SettingsNavRow(
            icon = null,
            label = stringResource(R.string.tts_third_party_model),
            value = config.model,
            onClick = { dialog = 2 },
        )
    }

    SettingsSectionLabel(stringResource(R.string.settings_group_auth))
    SettingsCard {
        SettingsSwitchRow(
            label = stringResource(R.string.tts_third_party_reuse_key),
            checked = config.reuseChatKey,
            onCheckedChange = { save(config.copy(reuseChatKey = it)) },
        )
        if (!config.reuseChatKey) {
            RowDivider(inset = Space.Screen)
            SettingsActionRow(
                label = stringResource(R.string.tts_third_party_key),
                hint = if (config.apiKeyEncrypted.isBlank()) {
                    stringResource(R.string.service_key_missing)
                } else {
                    stringResource(R.string.api_profile_key_saved)
                },
                onClick = { dialog = 3 },
            )
        }
    }

    SettingsSectionLabel(stringResource(R.string.tts_third_party_voices))

    SettingsCard {
        /*
         * 内置清单：点一下就按当前协议把音色全加进来。
         *
         * 这是「不用记 id」的主路径 —— 大多数人不需要知道 Cherry 是谁，
         * 只需要有人把可选的东西摆出来。
         */
        val missing = com.simplechat.app.data.VoiceCatalog.builtIn(config.adapter).count { it.id !in config.allVoices }
        if (missing > 0) {
            SettingsActionRow(
                label = stringResource(R.string.tts_third_party_built_in, missing),
                hint = stringResource(R.string.tts_third_party_built_in_hint),
                onClick = { save(com.simplechat.app.data.VoiceApiConfig.withBuiltInVoices(config)) },
            )
            RowDivider(inset = Space.Screen)
        }
        SettingsActionRow(
            label = stringResource(R.string.tts_third_party_add_voice),
            hint = stringResource(R.string.tts_third_party_voice_custom_hint),
            onClick = { dialog = 4 },
        )
        if (config.allVoices.isNotEmpty()) {
            config.allVoices.forEach { voiceId ->
                RowDivider(inset = Space.Screen)
                val label = config.labelOf(voiceId)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = Space.Row)
                        .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        /*
                         * 别名和 id 不同时把 id 放在下面一行：排查时能对上服务端文档，
                         * 平时又不占视觉。同一个串就不重复显示了。
                         */
                        if (label != voiceId) {
                            Text(
                                text = voiceId,
                                style = MaterialTheme.typography.labelSmall,
                                color = LocalChatColors.current.placeholder,
                            )
                        }
                    }
                    SimpleDialogTextAction(
                        text = stringResource(R.string.fonts_remove),
                        ink = LocalChatColors.current.danger,
                        onClick = {
                            save(
                                config.copy(
                                    customVoices = config.customVoices - voiceId,
                                    voices = config.voices - voiceId,
                                    voiceLabels = config.voiceLabels - voiceId,
                                ),
                            )
                        },
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }

    Text(
        text = stringResource(R.string.tts_third_party_note),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.settingsSectionGrid(),
    )

    when (dialog) {
        1 -> TextInputDialog(
            title = "Base URL",
            initial = config.baseUrl,
            placeholder = "https://api.example.com",
            onDismiss = { dialog = 0 },
            onConfirm = { value ->
                dialog = 0
                save(config.copy(baseUrl = value.trim()))
            },
        )
        2 -> TextInputDialog(
            title = stringResource(R.string.tts_third_party_model),
            initial = config.model,
            placeholder = "tts-1",
            onDismiss = { dialog = 0 },
            onConfirm = { value ->
                dialog = 0
                save(config.copy(model = value.trim().ifBlank { "tts-1" }))
            },
        )
        3 -> TextInputDialog(
            title = stringResource(R.string.tts_third_party_key),
            initial = "",
            placeholder = "sk-…",
            onDismiss = { dialog = 0 },
            onConfirm = { value ->
                dialog = 0
                val trimmed = value.trim()
                if (trimmed.isNotEmpty()) {
                    val encrypted = runCatching { store.encryptServiceKey(trimmed) }.getOrNull()
                    if (encrypted != null) save(config.copy(apiKeyEncrypted = encrypted))
                }
            },
        )
        4 -> VoiceEntryDialog(
            title = stringResource(R.string.tts_third_party_add_voice),
            onDismiss = { dialog = 0 },
            onConfirm = { voiceId, displayName ->
                dialog = 0
                val id = voiceId.trim()
                val name = displayName.trim()
                if (id.isNotEmpty()) {
                    save(
                        config.copy(
                            customVoices = (config.customVoices + id).distinct(),
                            // 手填的 id 一定是"用户自己加的"，从服务端缓存里摘掉，
                            // 免得下次刷新清单时又被当成"服务端给的"删不掉
                            voices = config.voices - id,
                            voiceLabels = if (name.isEmpty()) {
                                config.voiceLabels - id
                            } else {
                                config.voiceLabels + (id to name)
                            },
                        ),
                    )
                }
            },
        )
        5 -> ChoiceDialog(
            title = stringResource(R.string.tts_third_party_adapter),
            options = listOf(
                com.simplechat.app.data.VoiceApiConfig.AdapterDashScope to
                    com.simplechat.app.data.VoiceCatalog.adapterLabel(
                        com.simplechat.app.data.VoiceApiConfig.AdapterDashScope,
                    ),
                com.simplechat.app.data.VoiceApiConfig.AdapterOpenAi to
                    com.simplechat.app.data.VoiceCatalog.adapterLabel(
                        com.simplechat.app.data.VoiceApiConfig.AdapterOpenAi,
                    ),
            ),
            // 原本这里的私有 ChoiceDialog 重载已合并到泛型版：没有预选项，
            // 选中标记全灭（和旧版观感一致），单选语义由 Role.RadioButton 提供。
            selected = null,
            onDismiss = { dialog = 0 },
            onSelect = { adapter ->
                dialog = 0
                save(config.copy(adapter = adapter))
            },
        )
    }
}
// ══════════════════════════════════════════════════════════
//  回收站
// ══════════════════════════════════════════════════════════

/**
 * 回收站：被删除的会话保留 15 天，可恢复或彻底删除。
 *
 * 设计参照本机 `dsh-session-delete` 插件：删除不是 `rm`，而是打标记移入回收站；
 * 恢复只是清掉标记，消息与附件原样回来。超过 [TRASH_RETENTION_DAYS] 天由启动时的
 * 自动清理真删（见 `ChatRepository.purgeExpiredTrash`）。
 */
@Composable
internal fun RecycleBinPages(
    pager: PagerState,
    scrolls: List<ScrollState>,
    topInset: Dp,
    showTabs: Boolean,
    repository: ChatRepository,
    onMessagesRestored: (String) -> Unit,
    loadTrash: () -> kotlinx.coroutines.flow.Flow<List<com.simplechat.app.db.ConversationEntity>>,
    onRestore: (List<String>) -> Unit,
    onPurge: (List<String>) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        if (showTabs) RecycleBinTabs(pager)
        HorizontalPager(state = pager, modifier = Modifier.fillMaxWidth().weight(1f)) { page ->
            if (page == 0) TrashPage(loadTrash, onRestore, onPurge, scrolls[0], topInset)
            else MessageTrashPage(repository, onMessagesRestored, scrolls[1], topInset)
        }
    }
}

/**
 * Liquid 回收站顶部标签条的确定高度。
 *
 * 与 [RecycleBinTabs] 保持同一来源：`SegmentedSwitch(compact = true)` 固定 36dp，
 * 外面再包 `Space.Gap`（上）与 `Space.Inline`（下）的内边距。标题占位和
 * 回收站内容首帧的 topInset 都用它，不再等 onSizeChanged 量完再补。
 */
internal val TrashTabsHeight: Dp = Space.Gap + 36.dp + Space.Inline

@Composable
internal fun RecycleBinTabs(pager: PagerState, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val labels = listOf(stringResource(R.string.trash_conversations_tab), stringResource(R.string.trash_messages_tab))
    val tag = if (LocalVisualStyle.current == UiStylePreset.LIQUID) "liquid-trash-tabs" else "simple-trash-tabs"
    // Both styles use the shared SimpleSegmentedSwitch wheel; the Liquid tag
    // keeps its compact-shell assertions and Simple keeps its resource id.
    SegmentedSwitch(
        options = labels.indices.toList(),
        selected = pager.settledPage,
        onSelect = { target -> scope.launch { pager.animateScrollToPage(target) } },
        label = labels::get,
        modifier = modifier.padding(top = Space.Gap, bottom = Space.Inline).testTag(tag),
        compact = true,
    )
}

@Composable
internal fun MessageTrashPage(
    repository: ChatRepository,
    onMessagesRestored: (String) -> Unit,
    scrolling: ScrollState,
    topInset: Dp,
) {
    val entries by remember(repository) { repository.observeMessageTrash() }.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    val colors = LocalChatColors.current
    var pending by remember { mutableStateOf<List<com.simplechat.app.db.TrashedMessage>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val rows = entries ?: return
    fun change(selection: List<com.simplechat.app.db.TrashedMessage>, restore: Boolean) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try {
                repository.changeMessageTrash(selection, restore)
                if (restore) selection.map { it.conversationId }.distinct().forEach(onMessagesRestored)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    if (rows.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(top = topInset)) {
            EmptyPlaceholder(icon = AppIcons.Trash, text = stringResource(R.string.trash_messages_empty))
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(scrolling).padding(top = topInset)) {
        if (failed) Text(stringResource(R.string.trash_message_failed), color = colors.danger)
        SettingsSectionLabel(stringResource(R.string.trash_messages_tab))
        SettingsCard {
            rows.forEachIndexed { index, row ->
                if (index > 0) RowDivider(inset = Space.Screen)
                androidx.compose.runtime.key(row.conversationId, row.operationId, row.groupKey) {
                    RecycleBinRow(
                        title = row.title.ifBlank { stringResource(R.string.history_untitled) },
                        detail = stringResource(R.string.trash_message_versions, row.versions) + " · " + formatTrashDate(row.deletedAt),
                        preview = row.preview.ifBlank { stringResource(R.string.trash_message_preview_empty) },
                        restoreLabel = stringResource(R.string.trash_restore_versions),
                        enabled = !busy,
                        onRestore = { change(listOf(row), true) },
                        onPurge = { pending = listOf(row) },
                    )
                }
            }
        }
        Spacer(Modifier.size(Space.Section))
        SettingsCard {
            SettingsActionRow(label = stringResource(R.string.trash_messages_clear), hint = null, icon = AppIcons.Trash, destructive = true,
                enabled = !busy, onClick = { pending = rows })
        }
        Spacer(Modifier.size(Space.Section))
    }
    pending?.let { selection ->
        AppConfirmDialog(
            title = stringResource(R.string.trash_purge),
            message = stringResource(if (selection.size == 1) R.string.trash_message_purge_confirm else R.string.trash_messages_clear_confirm),
            confirmText = stringResource(R.string.trash_purge),
            destructive = true,
            onDismiss = { pending = null },
            onConfirm = { pending = null; change(selection, false) },
        )
    }
}

@Composable
internal fun TrashPage(
    loadTrash: () -> kotlinx.coroutines.flow.Flow<List<com.simplechat.app.db.ConversationEntity>>,
    onRestore: (List<String>) -> Unit,
    onPurge: (List<String>) -> Unit,
    scrolling: ScrollState,
    topInset: Dp,
) {
    val trash by remember(loadTrash) { loadTrash() }.collectAsState(initial = null)
    var confirmPurge by remember { mutableStateOf<com.simplechat.app.db.ConversationEntity?>(null) }
    var confirmEmptyAll by remember { mutableStateOf(false) }
    val list = trash ?: return

    if (list.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(top = topInset)) {
            EmptyPlaceholder(icon = AppIcons.Trash, text = stringResource(R.string.trash_empty_hint))
        }
        return
    }

    Column(Modifier.fillMaxSize().verticalScroll(scrolling).padding(top = topInset)) {
        SettingsSectionLabel(stringResource(R.string.trash_group_items))
        SettingsCard {
            list.forEachIndexed { index, conversation ->
                if (index > 0) RowDivider(inset = Space.Screen)
                androidx.compose.runtime.key(conversation.id) {
                    val dayMs = 86_400_000L
                    val days = conversation.deletedAt?.let { deletedAt ->
                        val remaining = deletedAt + com.simplechat.app.data.TRASH_RETENTION_DAYS * dayMs - System.currentTimeMillis()
                        ((remaining.coerceAtLeast(0) + dayMs - 1) / dayMs).toInt()
                    }
                    val deleted = stringResource(R.string.trash_deleted_at, formatTrashDate(conversation.deletedAt))
                    RecycleBinRow(
                        title = conversation.title.ifBlank { stringResource(R.string.history_untitled) },
                        detail = if (days == null) deleted else deleted + " · " +
                            androidx.compose.ui.res.pluralStringResource(R.plurals.trash_days_remaining, days, days),
                        warning = days != null && days <= 2,
                        restoreLabel = stringResource(R.string.trash_restore),
                        onRestore = { onRestore(listOf(conversation.id)) },
                        onPurge = { confirmPurge = conversation },
                    )
                }
            }
        }
        Spacer(Modifier.size(Space.Section))

        SettingsCard {
            SettingsActionRow(
                label = stringResource(R.string.trash_empty_all),
                icon = AppIcons.Trash,
                hint = stringResource(R.string.trash_empty_all_hint),
                destructive = true,
                onClick = { confirmEmptyAll = true },
            )
        }
        Spacer(Modifier.size(Space.Section))
    }
    confirmPurge?.let { target ->
        AppConfirmDialog(
            title = stringResource(R.string.trash_purge),
            message = stringResource(R.string.trash_purge_confirm, target.title) + "\n" + stringResource(R.string.trash_conversation_cascade),
            confirmText = stringResource(R.string.trash_purge),
            onDismiss = { confirmPurge = null },
            onConfirm = {
                confirmPurge = null
                onPurge(listOf(target.id))
            },
        )
    }
    if (confirmEmptyAll) {
        AppConfirmDialog(
            title = stringResource(R.string.trash_empty_all),
            message = stringResource(R.string.trash_empty_all_confirm) + "\n" + stringResource(R.string.trash_conversation_cascade),
            confirmText = stringResource(R.string.trash_empty_all),
            onDismiss = { confirmEmptyAll = false },
            onConfirm = {
                confirmEmptyAll = false
                onPurge(list.map { it.id })
            },
        )
    }
}

@Composable
internal fun RecycleBinRow(
    title: String,
    detail: String,
    restoreLabel: String,
    onRestore: () -> Unit,
    onPurge: () -> Unit,
    preview: String? = null,
    enabled: Boolean = true,
    warning: Boolean = false,
) {
    val colors = LocalChatColors.current
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = Space.Row)
            .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.IconGap),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (preview != null) {
                Text(preview, style = MaterialTheme.typography.bodySmall, color = colors.processText,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(detail, style = MaterialTheme.typography.labelSmall,
                color = if (warning) colors.warning else colors.processText)
        }
        Box {
            IconCircleButton(AppIcons.More, stringResource(R.string.trash_row_actions, title),
                onClick = { menuOpen = true }, size = Space.Row, iconSize = Space.Icon, enabled = enabled)
            AppMenu(expanded = menuOpen && enabled, onDismissRequest = { menuOpen = false }) {
                AppMenuItem(restoreLabel, AppIcons.Check) {
                    menuOpen = false
                    onRestore()
                }
                AppMenuDivider()
                AppMenuItem(stringResource(R.string.trash_purge), AppIcons.Trash, destructive = true) {
                    menuOpen = false
                    onPurge()
                }
            }
        }
    }
}

/** 删除时间 → `MM-dd HH:mm`（跨年才带年份）。 */
internal fun formatTrashDate(millis: Long?): String {
    if (millis == null) return "—"
    return runCatching {
        val calendar = java.util.Calendar.getInstance().apply { timeInMillis = millis }
        val now = java.util.Calendar.getInstance()
        val sameYear = calendar.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR)
        String.format(
            if (sameYear) "%02d-%02d %02d:%02d" else "%04d-%02d-%02d %02d:%02d",
            *(
                if (sameYear) {
                    arrayOf(
                        calendar.get(java.util.Calendar.MONTH) + 1,
                        calendar.get(java.util.Calendar.DAY_OF_MONTH),
                        calendar.get(java.util.Calendar.HOUR_OF_DAY),
                        calendar.get(java.util.Calendar.MINUTE),
                    )
                } else {
                    arrayOf(
                        calendar.get(java.util.Calendar.YEAR),
                        calendar.get(java.util.Calendar.MONTH) + 1,
                        calendar.get(java.util.Calendar.DAY_OF_MONTH),
                        calendar.get(java.util.Calendar.HOUR_OF_DAY),
                        calendar.get(java.util.Calendar.MINUTE),
                    )
                }
            ),
        )
    }.getOrDefault("—")
}
