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
    var checking by remember { mutableStateOf(false) }
    /*
     * 更新流程的状态机（都是"没有就 null"的三个变量，不值得为它建 sealed class）：
     * - updateRelease 非空 = 「发现新版本」对话框开着；
     * - downloadProgress 非空 = 正在下载（0..1；负数 = 总量未知，走不确定进度条）；
     * - updateMessage = 一行结果提示（已是最新 / 检查失败 / 下载失败 / 需要授权）。
     */
    var updateRelease by remember { mutableStateOf<UpdateChecker.ReleaseInfo?>(null) }
    /*
     * 「检查更新」面板：点检查先开它，再在面板里出结果（检查中 / 已是最新 / 失败）。
     * 有新版本时切到 [UpdateAvailableDialog]（下载源 / 更新说明都在那边）。
     */
    var updateCheck by remember { mutableStateOf<UpdateCheckState?>(null) }
    var downloadProgress by remember { mutableStateOf<Float?>(null) }
    var updateMessage by remember { mutableStateOf<String?>(null) }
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
        updateMessage = context.getString(R.string.update_cache_cleared, formatSize(freed))
    }

    /** 发起一次检查：面板先亮"检查中"，再按结果切换形态。 */
    fun beginUpdateCheck() {
        if (BuildConfig.RUST_ENABLED) {
            updateMessage = context.getString(R.string.rust_update_channel_unavailable)
            return
        }
        if (checking) return
        checking = true
        updateMessage = null
        updateCheck = UpdateCheckState.Checking
        scope.launch {
            when (val result = UpdateChecker.check(BuildConfig.VERSION_NAME)) {
                is UpdateChecker.Result.Newer -> {
                    updateCheck = null
                    updateRelease = result.release
                }
                UpdateChecker.Result.UpToDate -> updateCheck = UpdateCheckState.UpToDate
                is UpdateChecker.Result.Failed ->
                    updateCheck = UpdateCheckState.Failed(result.reason)
            }
            checking = false
        }
    }

    /**
     * 下载并安装。
     *
     * 取消走协程取消：`UpdateDownloader` 每个块 `ensureActive()`，点了取消立刻停写盘。
     * 装完不主动删包 —— 系统安装器要读它；下次下载同名文件会复用/覆盖。
     */
    fun startDownload(mirror: UpdateChecker.Mirror) {
        val asset = updateRelease?.asset ?: return
        updateRelease = null
        downloadProgress = -1f
        downloadJob = scope.launch {
            try {
                val file = UpdateDownloader.download(context, asset, mirror) { progress ->
                    // 总量未知时保持 -1（不确定进度条），别让用户盯着 0%。
                    downloadProgress = if (progress.total > 0L) progress.fraction else -1f
                }
                downloadProgress = null
                cachedBytes = UpdateDownloader.downloadedBytes(context)
                if (!UpdateInstaller.install(context, file)) {
                    updateMessage = if (UpdateInstaller.canInstall(context)) {
                        installFailedText
                    } else {
                        installPermissionText
                    }
                }
            } catch (cancel: CancellationException) {
                downloadProgress = null
                throw cancel
            } catch (error: Throwable) {
                downloadProgress = null
                updateMessage = context.getString(
                    R.string.update_download_failed,
                    error.message.orEmpty(),
                )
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
            enabled = !checking,
        )
    }

    /*
     * 检查结果就地显示一行：不弹 toast 也不弹对话框 —— 点完立刻能在同一张卡片下面
     * 看到答案，比"弹窗要点掉"少一步。
     */
    updateMessage?.let { message ->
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
        val motion = rememberDialogMotion()
        Dialog(onDismissRequest = { motion.run { showProjectLicense = false } }) {
            GlassDialogCard(
                motion = motion,
                modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
                contentModifier = Modifier.padding(20.dp),
            ) {
                Text("SimpleChat · MIT", style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.size(12.dp))
                Text(license, Modifier.weight(1f, fill = false).heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall, color = colors.processText)
                Spacer(Modifier.size(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextAction(stringResource(R.string.action_close), onClick = { motion.run { showProjectLicense = false } })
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

    updateRelease?.let { release ->
        UpdateAvailableDialog(
            release = release,
            currentVersion = BuildConfig.VERSION_NAME,
            onDismiss = { updateRelease = null },
            onDownload = { mirror -> startDownload(mirror) },
            onOpenPage = {
                updateRelease = null
                openInBrowser(context, release.pageUrl)
            },
            cachedBytes = cachedBytes,
            onClearCache = { clearCachedPackage() },
        )
    }

    updateCheck?.let { state ->
        UpdateCheckDialog(
            state = state,
            currentVersion = BuildConfig.VERSION_NAME,
            cachedBytes = cachedBytes,
            onClearCache = { clearCachedPackage() },
            onRetry = { beginUpdateCheck() },
            onDismiss = { if (state != UpdateCheckState.Checking) updateCheck = null },
        )
    }

    downloadProgress?.let { progress ->
        UpdateDownloadingDialog(
            progress = progress,
            onCancel = {
                downloadJob?.cancel()
                downloadJob = null
                downloadProgress = null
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
