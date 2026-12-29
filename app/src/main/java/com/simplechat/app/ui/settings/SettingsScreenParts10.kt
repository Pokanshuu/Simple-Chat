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
import com.simplechat.app.ui.common.OperationGate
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



// ══════════════════════════════════════════════════════════
//  二级：关于
// ══════════════════════════════════════════════════════════

@Composable
internal fun AboutPage(
    onOpenLicenses: () -> Unit,
    onOpenDiagnostics: () -> Unit = {},
) {
    val colors = LocalChatColors.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var showProjectLicense by rememberSaveable { mutableStateOf(false) }
    val updateGate = remember { OperationGate() }
    var updateState by remember { mutableStateOf<UpdateFlowState>(UpdateFlowState.Idle) }
    /** 一行展示提示（检查/下载说明、清理结果）；不参与判断当前处在哪个阶段。 */
    var updateNotice by remember { mutableStateOf<String?>(null) }
    /** 仅作为取消句柄；阶段由 [updateState] 表达，必须带 requestId 才能提交结果。 */
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    /*
     * 已下载安装包的大小：决定更新面板里的「清理」入口是否出现。
     * 下载完成 / 清理之后要重新算 —— 用户下过又装了，这里不该还显示 4.8 MB。
     */
    var cachedBytes by remember { mutableStateOf(UpdateDownloader.downloadedBytes(context)) }

    val installPermissionText = stringResource(R.string.update_install_permission)
    val installFailedText = stringResource(R.string.update_install_failed)

    /** 清理已下载的安装包（两个更新面板共用同一个入口，docs/47 §47.9）。 */
    fun clearCachedPackage() {
        val freed = UpdateDownloader.clear(context)
        cachedBytes = 0L
        updateNotice = context.getString(R.string.update_cache_cleared, formatSize(freed))
    }

    /** 发起一次检查：面板先亮"检查中"，再按结果切换形态。 */
    fun beginUpdateCheck() {
        if (BuildConfig.RUST_ENABLED) {
            updateNotice = context.getString(R.string.rust_update_channel_unavailable)
            return
        }
        val requestId = updateGate.tryBegin() ?: return
        updateNotice = null
        updateState = UpdateFlowState.Checking(requestId)
        scope.launch {
            try {
                val result = UpdateChecker.check(BuildConfig.VERSION_NAME)
                if (!updateGate.isActive(requestId)) return@launch
                updateState = when (result) {
                    is UpdateChecker.Result.Newer -> UpdateFlowState.Available(requestId, result.release)
                    UpdateChecker.Result.UpToDate -> UpdateFlowState.CheckResult(requestId, UpdateCheckState.UpToDate)
                    is UpdateChecker.Result.Failed ->
                        UpdateFlowState.CheckResult(requestId, UpdateCheckState.Failed(result.reason))
                }
            } catch (cancel: CancellationException) {
                if (updateGate.isActive(requestId)) updateState = UpdateFlowState.Idle
                throw cancel
            } catch (error: Throwable) {
                if (updateGate.isActive(requestId)) {
                    updateState = UpdateFlowState.CheckResult(
                        requestId, UpdateCheckState.Failed(error.message.orEmpty()),
                    )
                }
            } finally {
                updateGate.finish(requestId)
            }
        }
    }

    /**
     * 下载并安装。
     *
     * 取消走协程取消：`UpdateDownloader` 每个块 `ensureActive()`，点了取消立刻停写盘。
     * 装完不主动删包 —— 系统安装器要读它；下次下载同名文件会复用/覆盖。
     */
    fun startDownload(mirror: UpdateChecker.Mirror) {
        val release = (updateState as? UpdateFlowState.Available)?.release ?: return
        val asset = release.asset ?: return
        val requestId = updateGate.tryBegin() ?: return
        updateNotice = null
        updateState = UpdateFlowState.Downloading(requestId, -1f)
        downloadJob = scope.launch {
            try {
                val file = UpdateDownloader.download(context, asset, mirror) { progress ->
                    // 总量未知时保持 -1（不确定进度条），别让用户盯着 0%。
                    if (updateGate.isActive(requestId)) {
                        updateState = UpdateFlowState.Downloading(
                            requestId, if (progress.total > 0L) progress.fraction else -1f,
                        )
                    }
                }
                if (!updateGate.isActive(requestId)) return@launch
                cachedBytes = UpdateDownloader.downloadedBytes(context)
                updateState = UpdateFlowState.Installing(requestId)
                if (!UpdateInstaller.install(context, file)) {
                    if (updateGate.isActive(requestId)) {
                        val text = if (UpdateInstaller.canInstall(context)) installFailedText else installPermissionText
                        updateState = UpdateFlowState.Idle
                        updateNotice = text
                    }
                } else if (updateGate.isActive(requestId)) {
                    updateState = UpdateFlowState.Idle
                }
            } catch (cancel: CancellationException) {
                if (updateGate.isActive(requestId)) updateState = UpdateFlowState.Idle
                throw cancel
            } catch (error: Throwable) {
                if (updateGate.isActive(requestId)) {
                    updateState = UpdateFlowState.Idle
                    updateNotice = context.getString(
                        R.string.update_download_failed,
                        error.message.orEmpty(),
                    )
                }
            } finally {
                updateGate.finish(requestId)
                if (downloadJob === kotlin.coroutines.coroutineContext[Job]) downloadJob = null
            }
        }
    }

    SettingsSectionLabel(stringResource(R.string.about_version))

    SettingsCard {
        InfoRow(label = stringResource(R.string.about_version), value = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        RowDivider(inset = 16.dp)
        InfoRow(label = stringResource(R.string.about_package), value = BuildConfig.APPLICATION_ID)
        RowDivider()
        SettingsActionRow(
            label = stringResource(R.string.about_check_update),
            hint = stringResource(R.string.about_current_version, BuildConfig.VERSION_NAME),
            onClick = { beginUpdateCheck() },
            enabled = !updateState.isBusy,
        )
    }

    /*
     * 检查结果就地显示一行：不弹 toast 也不弹对话框 —— 点完立刻能在同一张卡片下面
     * 看到答案，比"弹窗要点掉"少一步。
     */
    updateNotice?.let { message ->
        Text(
            text = message,
            style = MaterialTheme.typography.labelSmall,
            color = colors.placeholder,
            modifier = Modifier.padding(start = 4.dp, top = 8.dp),
        )
    }

    SettingsSectionLabel(stringResource(R.string.about_project))
    SettingsCard {
        LinkRow(label = stringResource(R.string.about_project_url), value = ProjectUrl, url = ProjectUrl)
        RowDivider(inset = 16.dp)
        SettingsNavRow(icon = null, label = stringResource(R.string.license_type), value = APP_LICENSE,
            onClick = { showProjectLicense = true })
        RowDivider(inset = 16.dp)
        SettingsNavRow(icon = null, label = stringResource(R.string.about_licenses),
            value = stringResource(R.string.licenses_count, thirdPartyLicenses.size), onClick = onOpenLicenses)
    }
    if (showProjectLicense) {
        val context = LocalContext.current
        val license = remember(context) { context.resources.openRawResource(R.raw.simplechat_license).bufferedReader().use { it.readText() } }
        val colors = LocalChatColors.current
        Dialog(onDismissRequest = { showProjectLicense = false }) {
            Column(
                Modifier.fillMaxWidth().widthIn(max = 560.dp)
                    .clip(ContainerShape)
                    .background(colors.card)
                    .padding(20.dp),
            ) {
                Text("SimpleChat · MIT", style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.size(12.dp))
                Text(license, Modifier.weight(1f, fill = false).heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall, color = colors.processText)
                Spacer(Modifier.size(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextAction(stringResource(R.string.action_close), onClick = { showProjectLicense = false })
                }
            }
        }
    }

    SettingsSectionLabel(stringResource(R.string.about_diagnostics_group))

    /*
     * 诊断日志：出问题时让用户把「刚才那一段」直接复制给我们。
     * 只统计当前进程的内存缓冲，不落盘，退出即清 —— 页面里会写明。
     */
    SettingsCard {
        SettingsNavRow(
            icon = AppIcons.Info,
            label = stringResource(R.string.about_diagnostics_group),
            value = null,
            onClick = onOpenDiagnostics,
        )
    }

    Spacer(Modifier.size(16.dp))

    Text(
        text = stringResource(R.string.about_ai_disclaimer),
        style = MaterialTheme.typography.labelSmall,
        color = LocalChatColors.current.placeholder,
        modifier = Modifier.padding(horizontal = 4.dp),
    )

    (updateState as? UpdateFlowState.Available)?.let { flow ->
        val release = flow.release
        UpdateAvailableDialog(
            release = release,
            currentVersion = BuildConfig.VERSION_NAME,
            onDismiss = { if (updateState == flow) updateState = UpdateFlowState.Idle },
            onDownload = { mirror -> startDownload(mirror) },
            onOpenPage = {
                if (updateState == flow) updateState = UpdateFlowState.Idle
                openInBrowser(context, release.pageUrl)
            },
            cachedBytes = cachedBytes,
            onClearCache = { clearCachedPackage() },
        )
    }

    /*
     * 检查中 / 检查结果共用同一个 [UpdateCheckDialog] 调用点（与重构前一致）：
     * Checking 阶段也显示“检查中”面板，结果回来后在原地切换形态。
     * （main e49c4a2 只渲染 CheckResult；R 这里保留原有检查中面板，RUST_ENABLED 分支不受影响。）
     */
    val checkDialogState: UpdateCheckState? = when (val flow = updateState) {
        is UpdateFlowState.Checking -> UpdateCheckState.Checking
        is UpdateFlowState.CheckResult -> flow.state
        else -> null
    }
    checkDialogState?.let { state ->
        UpdateCheckDialog(
            state = state,
            currentVersion = BuildConfig.VERSION_NAME,
            cachedBytes = cachedBytes,
            onClearCache = { clearCachedPackage() },
            onRetry = { beginUpdateCheck() },
            onDismiss = {
                val flow = updateState
                if (flow is UpdateFlowState.CheckResult && flow.state == state &&
                    state != UpdateCheckState.Checking
                ) {
                    updateState = UpdateFlowState.Idle
                }
            },
        )
    }

    (updateState as? UpdateFlowState.Downloading)?.let { flow ->
        UpdateDownloadingDialog(
            progress = flow.progress,
            onCancel = {
                if (updateState == flow) {
                    updateGate.finish(flow.requestId)
                    updateState = UpdateFlowState.Idle
                    downloadJob?.cancel()
                }
                downloadJob = null
            },
        )
    }
}


/**
 * 用浏览器打开链接；没有浏览器时静默失败（不值得为一步跳转崩掉整个设置页）。
 */

internal fun openInBrowser(context: android.content.Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}
