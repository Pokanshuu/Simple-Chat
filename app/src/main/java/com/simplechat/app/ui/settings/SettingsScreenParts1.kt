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
internal fun SettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier,
    store: SettingsStore,
    startAtImageApi: Boolean = false,
    startAtApiProfiles: Boolean = false,
    onMessagesRestored: (String) -> Unit = {},
    repository: ChatRepository = (LocalContext.current.applicationContext as App).container.chatRepository,
) {
    val colors = LocalChatColors.current
    val liquid = LocalVisualStyle.current == UiStylePreset.LIQUID
    val direction = if (androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Ltr) 1 else -1
    val context = LocalContext.current
    val container = (context.applicationContext as App).container
    val scope = rememberCoroutineScope()

    /*
     * 回收站的 15 天自动清理：放在这里而不是 Application/WorkManager ——
     * 设置页是用户几乎必然会打开的地方，粒度又是"天"，启动时顺手跑一次足够。
     * 失败只吞掉，绝不打扰用户。
     */
    androidx.compose.runtime.LaunchedEffect(Unit) {
        runCatching { repository.purgeExpiredTrash() }
    }

    var stored by remember { mutableStateOf(StoredSettings()) }
    var settingsLoaded by remember { mutableStateOf(false) }
    /*
     * 设置页导航状态（当前页 / 正在编辑的 API 配置 id / 服务页访问计数）由
     * Rust 持有（chat_ui::settings_nav），Compose 只读快照、发事件。
     * rememberSaveable 的 Saver 把 Rust 快照存进 saved state：换语言重建
     * Activity 后仍回到原页、原 profile、原 visit 计数；startAt... 只在
     * 首次创建时作为初值（restore 后以快照为准）。
     */
    val nav = rememberSaveable(saver = SettingsNavController.saver) {
        SettingsNavController(initialPage = when {
            startAtImageApi -> SettingsPage.IMAGE_API
            startAtApiProfiles -> SettingsPage.API_PROFILES
            else -> SettingsPage.ROOT
        })
    }
    DisposableEffect(nav) { onDispose { nav.close() } }
    val page = nav.page
    val editingProfileId = nav.editingProfileId
    val editingProfile = stored.apiProfiles.firstOrNull { it.id == editingProfileId }
    val editingSettings = editingProfile?.let { profile ->
        stored.copy(providerId = profile.providerId, baseUrl = profile.baseUrl,
            modelId = profile.modelId, apiStyleId = profile.apiStyleId, modelIds = profile.modelIds,
            modelContextWindows = profile.modelContextWindows,
            modelMetadata = profile.modelMetadata,
            modelOverrides = profile.modelOverrides,
            webSearch = profile.webSearch)
    }
    // API 连接测试 / 服务页自动保存反馈（testing/testResult/profileError/savingService）
    // 归 Rust `chat_ui::settings_api_state`（第 28 个注册表）所有；网络/存储/协程仍在页面接线。
    val apiState = remember { SettingsApiStateController() }
    DisposableEffect(apiState) { onDispose { apiState.close() } }
    var serviceBack by remember { mutableStateOf<(() -> Unit)?>(null) }

    val serviceVisit = nav.serviceVisit
    fun openService(target: SettingsPage) {
        nav.openService(target)
    }
    fun updateProfile(action: suspend () -> Unit) {
        scope.launch {
            try { action(); apiState.clearProfileError() }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { apiState.failProfile(error.userMessage()) }
        }
    }
    // 加载词条错误 / 朗读错误 / 深链游标 归 Rust `chat_ui::settings_feedback_state`
    // （第 36 个注册表）所有；TTS/语音列表/词条存取与导航栈仍在 Compose。
    val deepLinkKey = when {
        startAtImageApi -> "image_api"
        startAtApiProfiles -> "api_profiles"
        else -> "root"
    }
    val feedback = rememberSaveable(saver = SettingsFeedbackStateController.saver) {
        SettingsFeedbackStateController(initialDeepLinkKey = deepLinkKey)
    }
    DisposableEffect(feedback) { onDispose { feedback.close() } }
    fun updateLoadingWordsSettings(save: suspend () -> Unit) {
        scope.launch {
            try {
                save()
                feedback.clearLoadingWordsError()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                feedback.failLoadingWords(error.userMessage())
            }
        }
    }
    // 备份/导入/导出反馈（message / importReading / archiveSaving）归 Rust
    // `chat_ui::settings_backup_state`（第 31 个注册表）所有；临时文件、进度 Flow、SAF 与仓库 I/O 仍在页面接线。
    val backupState = remember { SettingsBackupStateController() }
    DisposableEffect(backupState) { onDispose { backupState.close() } }
    var pendingImport by remember { mutableStateOf<File?>(null) }
    var pendingShare by remember { mutableStateOf<File?>(null) }
    // 导入进度：null = 没在导入；0..1 = 解析进度（拷贝阶段是 indeterminate）
    val importProgress = remember { MutableStateFlow<Float?>(null) }
    val importPercent by importProgress.collectAsState()
    // 读文件 / 开包阶段：没有可用进度，界面给循环进度条 + 「读取中」
    val archiveProgress = remember { MutableStateFlow<Float?>(null) }
    fun runShareImport(action: suspend () -> Unit) {
        if (backupState.importReading || importProgress.value != null || archiveProgress.value != null) return
        backupState.beginImport()
        scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                backupState.setMessage(Res.get(R.string.error_import_failed, error.userMessage()))
            } finally {
                backupState.finishImport()
            }
        }
    }
    val archivePercent by archiveProgress.collectAsState()
    var pendingArchive by remember { mutableStateOf<File?>(null) }
    DisposableEffect(Unit) {
        onDispose { pendingArchive?.delete(); pendingImport?.delete(); pendingShare?.delete() }
    }
    var presets by remember { mutableStateOf<List<Preset>>(emptyList()) }
    // 设置对话框目标归 Rust `chat_ui::settings_dialogs`（第 24 个注册表）：
    // Compose 只保留解析成对象的投影（profiles/presets 按 id 解析）与带
    // ShareStream 计划的分享预览资产；`dialog` 的原有赋值/读取语义不变。
    var sharePreview by remember { mutableStateOf<Pair<File, DeepSeekShare.Preview>?>(null) }
    val settingsDialogs = remember { SettingsDialogsController() }
    DisposableEffect(settingsDialogs) { onDispose { settingsDialogs.close() } }
    val dialogBridge: SettingsDialogDelegate = remember(settingsDialogs) {
        SettingsDialogDelegate(
            controller = settingsDialogs,
            storedProvider = { stored },
            presetsProvider = { presets },
            previewProvider = { sharePreview },
            previewSaver = { sharePreview = it },
        )
    }
    var dialog: SettingsDialog? by dialogBridge

    /*
     * 朗读音色。
     *
     * - 清单要**临时起一个 TTS 引擎**才拿得到（见 loadSpeechVoices），所以只在
     *   进二级页时读一次，读到就缓存到页面关闭；
     * - [speaker] 只用于「试听」与选完顺手念一句，不参与对话页的朗读。
     */
    var speechVoices by remember { mutableStateOf<List<SpeechVoice>?>(null) }

    /*
     * DeepSeek 官方 TTS（/v1/tools/tts，音色 stella / tide）。
     *
     * 只在「服务商 = DeepSeek 官方 + Base URL 指向官方域 + Key 已填」时可用 ——
     * 那个端点是官方域专有的。可用时列在音色页最前面；不可用时整块不出现，
     * 只留一句说明（不支持的 API 不做入口，也不在点了之后才报错）。
     */
    val officialTtsConfig = remember(stored.providerId, stored.apiKey) {
        if (DeepSeekTts.isOfficialTtsVoiceAvailable(stored.providerId, stored.apiKey)) {
            DeepSeekTts.Config(stored.apiKey)
        } else {
            null
        }
    }
    val officialVoices = remember(officialTtsConfig) {
        if (officialTtsConfig == null) {
            emptyList()
        } else {
            DeepSeekTts.Voice.entries.map { voice ->
                SpeechVoice(
                    name = DeepSeekTts.storageNameOf(voice.id),
                    label = Res.get(voice.labelRes),
                    // 官方合成走网络（不是设备引擎），标"需联网"符合用户预期
                    needsNetwork = true,
                )
            }
        }
    }

    val speaker = rememberSpeechOutput(
        stored.ttsVoiceName,
        officialTtsConfig,
        stored.voiceApi,
        stored.apiKey,
        stored.baseUrl,
    )
    /** 朗读相关的报错（引擎缺失 / 合成失败）归 Rust feedback；显示在音色页说明位置。 */
    LaunchedEffect(speaker.error) {
        speaker.error?.let {
            feedback.showSpeechError(it)
            speaker.consumeError()
        }
    }
    /*
     * 只要有新的播放开始，就把上一次的报错收掉（保底）。
     *
     * 音色行的回调里已经清了，这条兜的是"别处发起的播放"：自动朗读、
     * 从聊天页切回来、或点了「停止」之后再试听。失败路径会重新写一次 error，
     * 所以这里清掉不会把真错误吞掉。
     */
    LaunchedEffect(speaker.speakingId) {
        if (speaker.speakingId != null) feedback.clearSpeechError()
    }
    LaunchedEffect(stored.readAloudEnabled) {
        if (!stored.readAloudEnabled) {
            speaker.stop()
            feedback.clearSpeechError()
        }
    }
    LaunchedEffect(page, stored.readAloudEnabled) {
        if (stored.readAloudEnabled && page == SettingsPage.VOICE && speechVoices == null) {
            feedback.clearSpeechError()
            /*
             * 加超时兜底：个别设备的 TTS 引擎初始化回调可能**永远不来**
             * （引擎被禁用 / 服务被冻结）。不设限的话这一页会永远停在「正在读取…」，
             * 而用户完全不知道该怎么办。超时按"没有可用引擎"处理，至少给一句提示。
             */
            speechVoices = withTimeoutOrNull(TtsVoiceLoadTimeoutMs) {
                loadSpeechVoices(context)
            } ?: emptyList()
        }
    }

    LaunchedEffect(store) { store.flow.collect { stored = it; settingsLoaded = true } }
    LaunchedEffect(Unit) { repository.observePresets().collect { presets = it } }

    fun previousPage() {
        if (apiState.savingService) return
        val current = nav.page
        if (current == SettingsPage.IMAGE_API && startAtImageApi || current == SettingsPage.API_PROFILES && startAtApiProfiles) {
            onBack()
            return
        }
        apiState.clearFeedback()
        nav.back()
    }
    fun requestBack() {
        if (apiState.savingService) return
        val current = nav.page
        if (current == SettingsPage.ROOT) onBack()
        else if (current in listOf(SettingsPage.SEARCH_API, SettingsPage.FILES_API, SettingsPage.IMAGE_API) && settingsLoaded) serviceBack?.invoke()
        else previousPage()
    }
    // RootScreen keeps this screen composed across visits. Follow a new deep
    // link (Chat composer → API/Image settings) and reset to root when the
    // shell entry returns to Root; ordinary in-page navigation leaves these
    // flags unchanged and keeps its local page.
    // `feedback.deepLinkKey` is rememberSaveable (Rust settings_feedback_state): after an Activity recreation
    // (language switch) the shell flags and the restored page already agree, so
    // the first composition must NOT reset the restored page. Only a real
    // change of the deep-link flags after composition navigates.
    LaunchedEffect(deepLinkKey) {
        if (deepLinkKey != feedback.deepLinkKey) {
            feedback.rememberDeepLink(deepLinkKey)
            nav.open(when (deepLinkKey) {
                "image_api" -> SettingsPage.IMAGE_API
                "api_profiles" -> SettingsPage.API_PROFILES
                else -> SettingsPage.ROOT
            })
        }
    }
    BackHandler(enabled = page != SettingsPage.ROOT) { requestBack() }
    LaunchedEffect(stored.activeApiProfileId, stored.baseUrl) { apiState.clearTestResult() }

    val profileSettings = editingSettings ?: stored
    val provider = runCatching { ProviderKind.valueOf(profileSettings.providerId) }
        .getOrDefault(ProviderKind.DEEPSEEK)
    fun editProfile(change: (ApiProfile) -> ApiProfile) {
        val id = nav.editingProfileId ?: return
        updateProfile { store.updateApiProfile(id, change) }
    }
    fun openProfile(profile: ApiProfile) {
        nav.openProfile(profile.id)
        apiState.clearFeedback()
    }
    var keyDialogValue by remember { mutableStateOf("") }
    fun pickProfileField(field: SettingsDialog) {
        if (field != SettingsDialog.ApiKey) {
            dialog = field
            return
        }
        val id = nav.editingProfileId ?: return
        updateProfile {
            val key = store.readApiKeyForProfile(id)
            if (nav.page == SettingsPage.API_PROFILE && nav.editingProfileId == id) {
                keyDialogValue = key
                dialog = field
            }
        }
    }

    val themeMode = runCatching { ThemeMode.valueOf(stored.themeModeId) }
        .getOrDefault(ThemeMode.SYSTEM)

    val accentColor = runCatching { AccentColor.valueOf(stored.accentColorId) }
        .getOrDefault(AccentColor.BLUE)
    val uiStyle = UiStylePreset.fromId(stored.uiStyleId)
    val inputStyle = InputStylePreset.fromId(stored.inputStyleId)

    // ── 文件读写：导出 / 导入 ─────────────────────────────

    fun savePreparedExport(uri: Uri?) {
        val staged = pendingArchive
        pendingArchive = null
        if (uri == null) {
            staged?.delete()
            archiveProgress.value = null
            backupState.clearMessage()
            return
        }
        scope.launch {
            backupState.startArchiveSave()
            archiveProgress.value = 0f
            var saved = false
            try {
                checkNotNull(staged) { Res.get(R.string.export_failed_short) }
                withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    val expected = staged.length()
                    fun destinationOk(): Boolean {
                        val size = destinationSize(resolver, uri)
                        // -1 = provider 不支持查询，只能信流写入的字节数。
                        return size < 0L || size == expected
                    }
                    copyExportFile(
                        staged,
                        openDestination = {
                            resolver.openOutputStream(uri, "wt")
                                ?: error(Res.get(R.string.error_write_failed))
                        },
                        onProgress = { archiveProgress.value = it },
                    )
                    if (!destinationOk()) {
                        /*
                         * 0 字节目标：容器（鸿蒙 / 卓易通）里的 DocumentsProvider 把流内容丢了。
                         * 换原生 FD 再写一次；仍然对不上就明确报错，别再说"已导出"。
                         */
                        copyExportFileToDescriptor(resolver, uri, staged) { archiveProgress.value = it }
                        if (!destinationOk()) {
                            DocumentsContract.deleteDocument(resolver, uri)
                            error(Res.get(R.string.export_verify_failed))
                        }
                    }
                }
                saved = true
                backupState.setMessage(Res.get(R.string.export_done))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                backupState.setMessage(Res.get(R.string.export_failed, error.userMessage()))
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    staged?.delete()
                    if (!saved) runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                }
                backupState.finishArchiveSave()
                archiveProgress.value = null
            }
        }
    }

    fun prepareExport(extension: String, launch: (String) -> Unit, prefix: String = "simplechat-", datePattern: String = "yyyyMMdd-HHmm", generate: suspend (File) -> Unit) {
        if (archiveProgress.value != null || importProgress.value != null || backupState.importReading) return
        backupState.beginExportPrepare()
        archiveProgress.value = 0f
        scope.launch {
            var staged: File? = null
            try {
                val target = File.createTempFile("prepared-export-", ".$extension", context.cacheDir)
                staged = target
                withContext(Dispatchers.IO) {
                    generate(target)
                    check(target.length() > 0) { Res.get(R.string.export_failed_short) }
                }
                pendingArchive = target
                val stamp = SimpleDateFormat(datePattern, Locale.US).format(Date())
                launch("$prefix$stamp.$extension")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                pendingArchive = null
                archiveProgress.value = null
                backupState.setMessage(Res.get(R.string.export_failed, error.userMessage()))
            } finally {
                if (pendingArchive !== staged) withContext(NonCancellable + Dispatchers.IO) { staged?.delete() }
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? -> savePreparedExport(uri) }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            /*
             * **流式**落到缓存文件，不再整包读进内存。
             *
             * 实测一份 228MB 的 DeepSeek 导出包：`readBytes()` 会直接 OOM，
             * 或者卡到用户以为"点了没反应"。这里改成按块拷贝 —— 内存占用是常量，
             * 之后 `ZipFile` 直接按中央目录读这个文件。
             */
            backupState.beginImport()
            var staged: File? = null
            var errorMessage: String? = null
            try {
                val file = withContext(Dispatchers.IO) {
                    val target = File.createTempFile("import-", ".bak", context.cacheDir)
                    staged = target
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        }
                    } ?: error(Res.get(R.string.import_read_failed))
                    check(target.length() > 0L) { Res.get(R.string.import_read_failed) }
                    target
                }
                pendingImport = file
                dialog = SettingsDialog.ImportMode
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                errorMessage = Res.get(R.string.error_import_failed, error.userMessage())
            } finally {
                if (pendingImport !== staged) withContext(NonCancellable + Dispatchers.IO) { staged?.delete() }
                backupState.finishImport(error = errorMessage)
            }
        }
    }

    fun startExport() = prepareExport("json", { exportLauncher.launch(it) }) { file ->
        repository.exportBackup(file, onProgress = { archiveProgress.value = it })
    }

    fun startReportExport() = prepareExport("json", { exportLauncher.launch(it) }) { file ->
        val report = repository.lastImportReportFile()
            ?: error(Res.get(R.string.import_report_missing))
        report.inputStream().use { input -> file.outputStream().use { input.copyTo(it) } }
        archiveProgress.value = 1f
    }

    val archiveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? -> savePreparedExport(uri) }

    fun startArchiveExport() = prepareExport("zip", { archiveLauncher.launch(it) }) { file ->
        stageArchive(file) { repository.exportArchive(it) { p -> archiveProgress.value = p } }
    }
    fun startDeepSeekExport() = prepareExport("zip", { archiveLauncher.launch(it) }, prefix = "deepseek_data-", datePattern = "yyyy-MM-dd") { file ->
        repository.exportDeepSeekArchive(file) { p -> archiveProgress.value = p }
        java.util.zip.ZipFile(file).use { zip ->
            check(zip.entries().asSequence().firstOrNull()?.name == "manifest.json")
            check(zip.getEntry("chat_session_index.json") != null && zip.getEntry("user.json") == null)
        }
    }
    // 自定义主题编辑页 / 图标重启确认两个覆盖层目标归 Rust `chat_ui::settings_overlays`
    // （第 27 个注册表）所有；rememberSaveable 保存 Rust 快照，Activity 重建后仍保留。
    val overlays = rememberSaveable(saver = SettingsOverlaysController.saver) {
        SettingsOverlaysController()
    }
    DisposableEffect(overlays) { onDispose { overlays.close() } }
    val showThemeEditor = overlays.themeEditorOpen
    val showIconRestart = overlays.iconRestartOpen
    if (showIconRestart) {
        AppConfirmDialog(
            title = stringResource(R.string.settings_icon_restart_title),
            message = stringResource(R.string.settings_icon_restart_message),
            confirmText = stringResource(R.string.action_close),
            onDismiss = { overlays.closeIconRestart() },
            onConfirm = { overlays.closeIconRestart() },
            showCancel = false,
        )
    }
    if (showThemeEditor) {
        CustomThemeEditor(stored, store, onDismiss = { overlays.closeThemeEditor() })
    }

    // ── 页面 ──────────────────────────────────────────────

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.settingsBackground)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .navigationBarsPadding()
            .imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val header: @Composable (SettingsPage) -> Unit = { titlePage ->
            SettingsTopBar(
                modifier = Modifier.widthIn(max = 640.dp),
                title = when (titlePage) {
                    SettingsPage.ROOT -> stringResource(R.string.settings_title)
                    SettingsPage.DATA -> stringResource(R.string.settings_data)
                    SettingsPage.API_PROFILES -> stringResource(R.string.settings_api)
                    SettingsPage.API_PROFILE -> editingProfile?.name
                        ?: stringResource(R.string.settings_api)
                    SettingsPage.SEARCH_API -> stringResource(R.string.service_search_title)
                    SettingsPage.FILES_API -> stringResource(R.string.service_files_title)
                    SettingsPage.IMAGE_API -> stringResource(R.string.image_api_title)
                    SettingsPage.PRESETS -> stringResource(R.string.settings_presets)
                    SettingsPage.MEMORY -> stringResource(R.string.settings_group_memory)
                    SettingsPage.APPEARANCE -> stringResource(R.string.settings_appearance)
                    SettingsPage.CHAT -> stringResource(R.string.settings_chat_behavior)
                    SettingsPage.AUTO_COMPACT -> stringResource(R.string.settings_auto_compact)
                    SettingsPage.COT_STYLE -> stringResource(R.string.settings_cot_style)
                    SettingsPage.THINKING -> stringResource(R.string.settings_thinking_title)
                    SettingsPage.SEARCH_SETTINGS -> stringResource(R.string.settings_search_options)
                    SettingsPage.LOADING_WORDS -> stringResource(R.string.settings_loading_words)
                    SettingsPage.VOICE -> stringResource(R.string.settings_read_aloud)
                    SettingsPage.VOICE_API -> stringResource(R.string.tts_third_party_api)
                    SettingsPage.TRASH -> stringResource(R.string.trash_title)
                    SettingsPage.SYNC -> stringResource(R.string.settings_group_sync)
                    SettingsPage.USAGE -> stringResource(
                        if (isOfficialDeepSeekEndpoint(stored.baseUrl)) R.string.settings_usage_title else R.string.settings_usage_only,
                    )
                    SettingsPage.ABOUT -> stringResource(R.string.settings_about)
                    SettingsPage.LICENSES -> stringResource(R.string.about_licenses)
                    SettingsPage.DIAGNOSTICS -> stringResource(R.string.about_diagnostics_group)
                },
                onBack = {
                    if (archiveProgress.value == null && importProgress.value == null && !backupState.importReading) {
                        requestBack()
                    }
                },
            )
        }
        if (!liquid) header(page)
        BackHandler(enabled = archivePercent != null || importPercent != null || backupState.importReading) { }

        /*
         * 二级页面从右侧滑入、返回原路退回（见 ui/common/Motion.kt）。
         *
         * 滚动容器放在 AnimatedContent **里面**，有两个原因：
         *   1. 转场要在整个内容栏内滑动，放在外层 16dp 内边距里会从内容边缘"挤"出来；
         *   2. 顺带修掉一个真问题 —— 六个页面原先共用同一个 scroll state，
         *      从「设置」滚到底再进「数据管理」，进去就是滚到底的。
         *      现在每页各有一份，且用 SaveableStateHolder 存档，来回切不丢位置。
         */
        val pageStates = rememberSaveableStateHolder()

        val navigation = updateTransition(page, label = "settingsNavigation")
        navigation.AnimatedContent(
            transitionSpec = {
                screenTransform(forward = targetState.depth > initialState.depth, liquid = liquid, direction = direction)
            },
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .weight(1f)
                .clipToBounds(),
        ) { target ->
            pageStates.SaveableStateProvider(target) {
                val scrolling = rememberScrollState()
                val opticalHeader = liquid
                val trashPager = if (target == SettingsPage.TRASH) rememberPagerState { 2 } else null
                val trashScrolls = if (trashPager != null) listOf(rememberScrollState(), rememberScrollState()) else emptyList()
                val activeScroll = if (trashPager != null) trashScrolls[trashPager.currentPage] else scrolling
                val hasTopCoverage by remember(activeScroll) {
                    androidx.compose.runtime.derivedStateOf { activeScroll.value > 0 }
                }
                val live = liquid && rememberLiveBlurAvailable()
                val scene = rememberBackdropSource(live)
                val wallSource = rememberBackdropSource(live)
                val wallpaper = LocalWallpaper.current
                val bitmap = rememberWallpaperBitmap(wallpaper)
                val titleScene = rememberBackdropSource(live && opticalHeader)
                /*
                 * Liquid 的固定顶栏覆盖在滚动内容上方，内容必须从**第一帧**起就预留
                 * 同一高度。以前用 onSizeChanged 量出 titleHeight 再插 Spacer：首帧
                 * titleHeight=0 → 内容贴顶，下一帧才整体下跳，顶部玻璃边也要等一帧
                 * 才出现。现在直接算确定高度，不再做逐帧测量：
                 *   SettingsTopBar 自己带 statusBarsPadding() + LiquidGrid.headerHeight；
                 *   回收站再叠加固定高度的 compact 分段标签条（见 TrashTabsHeight）。
                 * 这里用和 SettingsTopBar 同一个 WindowInsets.statusBars 状态，只加一次
                 * 状态栏高度，不会双算；insets 到达时占位与顶栏也在同一帧更新。
                 */
                val titleInset = if (!opticalHeader) 0.dp else {
                    val density = LocalDensity.current
                    val statusBarTop = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
                    statusBarTop + LiquidGrid.headerHeight + if (trashPager != null) TrashTabsHeight else 0.dp
                }
                Box(Modifier.fillMaxSize().then(pageUnderlay(liquid,
                    target.depth < maxOf(navigation.currentState.depth, navigation.targetState.depth)))
                    .background(colors.settingsBackground)) {
                Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                CompositionLocalProvider(LocalBackdropSource provides wallSource) {
                // Record the wallpaper underlay with the page content for the top edge.
                // Child controls keep sampling wallSource; the edge and header stay outside.
                Box(Modifier.fillMaxSize().recordBackdrop(scene)) {
                Box(Modifier.matchParentSize().recordBackdrop(wallSource).drawBehind {
                    drawRect(colors.settingsBackground)
                    if (liquid) bitmap?.let { drawWallpaper(it, wallpaper, colors.settingsBackground) }
                })
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (!liquid) Modifier.background(colors.settingsBackground) else Modifier)
                        .then(if (target == SettingsPage.TRASH) Modifier else Modifier.verticalScroll(scrolling))
                        .padding(horizontal = Space.Screen),
                ) {
                    if (opticalHeader && trashPager == null) Spacer(Modifier.height(titleInset))
                    when (target) {
                        SettingsPage.ROOT -> RootPage(
                            stored = stored,
                            presetCount = presets.size,
                            themeMode = themeMode,
                            accentColor = accentColor,
                            language = AppLanguage.fromId(stored.languageId),
                            onOpen = { nav.open(it) },
                            onLanguageChange = { scope.launch { store.setLanguage(it.name) } },
                        )

                        SettingsPage.APPEARANCE -> AppearancePage(
                            stored = stored,
                            themeMode = themeMode,
                            accentColor = accentColor,
                            uiStyle = uiStyle,
                            inputStyle = inputStyle,
                            onThemeChange = { scope.launch { store.setThemeMode(it.name) } },
                            onAccentChange = { scope.launch { store.setAccentColor(it.name) } },
                            onUiStyleChange = { scope.launch { store.setUiStyle(it.name) } },
                            onInputStyleChange = { scope.launch { store.setInputStyle(it.name) } },
                            onIconChange = { enabled ->
                                scope.launch {
                                    try {
                                        store.setUseSimpleCatIcon(enabled)
                                        overlays.openIconRestart()
                                    } catch (_: java.io.IOException) {
                                        android.widget.Toast.makeText(context, R.string.diagnostics_save_failed, android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            onOpenCustomTheme = { overlays.openThemeEditor() },
                        )

                        SettingsPage.CHAT -> ChatBehaviorPage(
                            stored = stored,
                            onToggleTimeAwareness = { enabled ->
                                scope.launch { store.setTimeAwareness(enabled) }
                            },
                            onOpenCotStyle = { nav.open(SettingsPage.COT_STYLE) },
                            onOpenThinking = { nav.open(SettingsPage.THINKING) },
                            onOpenAutoCompact = { nav.open(SettingsPage.AUTO_COMPACT) },
                            onOpenSearch = { nav.open(SettingsPage.SEARCH_SETTINGS) },
                            onToggleHoldToTalk = {
                                scope.launch { store.setHoldToTalk(it) }
                            },
                            onOpenLoadingWords = { nav.open(SettingsPage.LOADING_WORDS) },
                        )

                        SettingsPage.AUTO_COMPACT -> AutoCompactPage(
                            thresholdPercent = stored.autoCompactThresholdPercent,
                            modelWindow = autoCompactModelWindow(stored),
                            onSetPercent = { percent ->
                                scope.launch { store.setAutoCompactThresholdPercent(percent) }
                            },
                        )

                        SettingsPage.COT_STYLE -> CotStylePage(
                            stored = stored,
                            onToggleBanEnglishThinking = { enabled ->
                                scope.launch { store.setBanEnglishThinking(enabled) }
                            },
                        )

                        SettingsPage.THINKING -> ThinkingDisplayControls(
                            thinking = stored.thinkingDisplay,
                            onSetThinkingDisplay = { display ->
                                scope.launch { store.setThinkingDisplay(display) }
                            },
                        )

                        SettingsPage.SEARCH_SETTINGS -> SearchSettingsPage(
                            stored,
                            onToggleSearchInactiveBranches = { scope.launch { store.setSearchInactiveBranches(it) } },
                            onToggleSearchReasoning = { scope.launch { store.setSearchReasoning(it) } },
                        )

                        SettingsPage.MEMORY -> MemoryPage(
                            stored = stored,
                            onToggleCrossChatMemory = {
                                scope.launch { store.setCrossChatMemory(it) }
                            },
                            onCrossChatMemoryLimitChange = {
                                scope.launch { store.setCrossChatMemoryLimit(it) }
                            },
                        )

                        SettingsPage.LOADING_WORDS -> if (settingsLoaded) LoadingWordsPage(
                            words = stored.loadingWords,
                            useThemeColor = stored.loadingWordsUseThemeColor,
                            onUseThemeColorChange = { enabled ->
                                updateLoadingWordsSettings { store.setLoadingWordsUseThemeColor(enabled) }
                            },
                            error = feedback.loadingWordsError,
                            onAdd = { word -> updateLoadingWordsSettings { store.addLoadingWord(word) } },
                            onRename = { old, new ->
                                updateLoadingWordsSettings { store.renameLoadingWord(old, new) }
                            },
                            onDelete = { word -> updateLoadingWordsSettings { store.removeLoadingWord(word) } },
                        )

                        SettingsPage.DATA -> DataPage(
                            message = backupState.message,
                            progress = importPercent,
                            reading = backupState.importReading,
                            exportProgress = archivePercent,
                            exportSaving = backupState.archiveSaving,
                            onExport = { startExport() },
                            onExportArchive = { startArchiveExport() },
                            onExportDeepSeek = { startDeepSeekExport() },
                            onImport = {
                                // 全放行：Chatbox 的备份是 .zip，有的设备报的 MIME 还很不标准。
                                // 真正的判定放在解析那一步，认不出来会给出明确原因。
                                importLauncher.launch(arrayOf("*/*"))
                            },
                            onImportDeepSeekShare = { dialog = SettingsDialog.DeepSeekShareLink },
                            onDeleteAll = { dialog = SettingsDialog.DeleteAll },
                            onOpenTrash = { nav.open(SettingsPage.TRASH) },
                            onOpenSync = { nav.open(SettingsPage.SYNC) },
                        )

                        SettingsPage.SYNC -> SyncSettingsPage(
                            stored = stored,
                            coordinator = container.syncCoordinator,
                            onSetBaseUrl = { scope.launch { store.setSyncBaseUrl(it) } },
                            onSetUsername = { scope.launch { store.setSyncUsername(it) } },
                            onSetPassword = { scope.launch { store.setSyncPassword(it) } },
                            onSetRootDir = { scope.launch { store.setSyncRootDir(it) } },
                            onClear = {
                                scope.launch {
                                    runCatching { container.syncCoordinator.clearConfig() }
                                }
                            },
                        )

                        SettingsPage.API_PROFILE -> if (editingProfile != null && editingSettings != null) ApiPage(
                            stored = editingSettings,
                            profile = editingProfile,
                            onRename = { dialog = SettingsDialog.ApiProfileName(profile = editingProfile) },
                            provider = provider,
                            testing = apiState.testing,
                            testResult = apiState.testResult,
                            onPick = ::pickProfileField,
                            profileError = apiState.profileError,
                            onWebSearch = { enabled -> editProfile { it.copy(webSearch = enabled) } },
                            onTest = {
                                if (apiState.testing) return@ApiPage
                                apiState.beginTest()
                                val source = editingProfile
                                scope.launch {
                                    var resultMessage: String? = null
                                    var errorMessage: String? = null
                                    try {
                                    val result = container.chatApi.fetchModelCatalog(
                                        baseUrl = source.baseUrl.ifBlank { provider.defaultBaseUrl },
                                        apiKey = if (provider.modelListNeedsAuth) store.readApiKeyForProfile(source.id) else "",
                                        apiStyle = ApiStyle.resolve(provider, source.apiStyleId, source.baseUrl.ifBlank { provider.defaultBaseUrl }),
                                    )
                                    // 拉到的列表**必须落库**：它就是「模型」选择器的数据源，
                                    // 早先只报了个条数、列表丢掉，于是自定义端点明明"连接成功"，
                                    // 点开「模型」却是一个只有标题的白框。
                                    result.onSuccess { catalog ->
                                        store.updateApiProfile(source.id) {
                                            if (it.baseUrl == source.baseUrl && it.providerId == source.providerId &&
                                                it.apiKeyEncrypted == source.apiKeyEncrypted && it.apiStyleId == source.apiStyleId) it.copy(modelIds = catalog.ids, modelContextWindows = catalog.contextWindows, modelMetadata = catalog.metadata) else it
                                        }
                                    }
                                    if (nav.page == SettingsPage.API_PROFILE && nav.editingProfileId == source.id &&
                                        stored.apiProfiles.any { it.id == source.id && it.baseUrl == source.baseUrl &&
                                            it.providerId == source.providerId && it.apiKeyEncrypted == source.apiKeyEncrypted && it.apiStyleId == source.apiStyleId }) resultMessage = result.fold(
                                        onSuccess = { Res.get(R.string.api_test_ok, it.ids.size) },
                                        onFailure = { Res.get(R.string.api_test_failed, it.userMessage()) },
                                    )
                                    } catch (error: CancellationException) { throw error }
                                    catch (error: Exception) { errorMessage = error.userMessage() }
                                    finally { apiState.finishTest(result = resultMessage, error = errorMessage) }
                                }
                            },
                        )

                        SettingsPage.API_PROFILES -> if (settingsLoaded) {
                            ApiProfilesPage(
                                stored = stored, error = apiState.profileError,
                                onSelect = { profile -> updateProfile { store.selectApiProfile(profile.id) } },
                                onNew = { dialog = SettingsDialog.ApiProfileName() },
                                onCopy = { dialog = SettingsDialog.ApiProfileName(copyCurrent = true) },
                                onEdit = ::openProfile,
                                onDelete = { dialog = SettingsDialog.DeleteApiProfile(it) },
                            )
                            ToolApisPage(
                                stored = stored,
                                onOpenSearch = { openService(SettingsPage.SEARCH_API) },
                                onOpenFiles = { openService(SettingsPage.FILES_API) },
                                onOpenImage = { openService(SettingsPage.IMAGE_API) },
                            )
                        }

                        SettingsPage.SEARCH_API, SettingsPage.FILES_API -> if (settingsLoaded) ServiceApiPage(
                            files = target == SettingsPage.FILES_API,
                            visit = serviceVisit,
                            stored = stored,
                            store = store,
                            saving = apiState.savingService,
                            onSavingChange = { apiState.setSaving(it) },
                            onBackAction = { serviceBack = it },
                            onSaved = { if (nav.page == target) previousPage() },
                        )

                        SettingsPage.IMAGE_API -> if (settingsLoaded) ImageGenApiPage(
                            visit = serviceVisit,
                            stored = stored,
                            store = store,
                            saving = apiState.savingService,
                            onSavingChange = { apiState.setSaving(it) },
                            onBackAction = { serviceBack = it },
                            onSaved = { if (nav.page == target) previousPage() },
                        )

                        SettingsPage.PRESETS -> PresetsPage(
                            presets = presets,
                            onEdit = { dialog = SettingsDialog.PresetEditor(it) },
                            onDelete = { dialog = SettingsDialog.DeletePreset(it) },
                        )

                        SettingsPage.ABOUT -> AboutPage(
                            onOpenLicenses = { nav.open(SettingsPage.LICENSES) },
                            onOpenDiagnostics = { nav.open(SettingsPage.DIAGNOSTICS) },
                        )

                        SettingsPage.LICENSES -> LicensesPage()

                        SettingsPage.DIAGNOSTICS -> DiagnosticsPage(
                            exportMessage = backupState.message,
                            exportBusy = archiveProgress.value != null,
                            onExportReport = { startReportExport() },
                        )

                        SettingsPage.USAGE -> UsagePage(
                            stored = stored,
                            loadTotals = { repository.usageTotals() },
                            loadDaily = { repository.dailyUsage(it) },
                        )

                        SettingsPage.VOICE -> VoicePage(
                            enabled = stored.readAloudEnabled,
                            onToggle = { enabled ->
                                if (!enabled) speaker.stop()
                                scope.launch { store.setReadAloudEnabled(enabled) }
                            },
                            onOpenVoice = { nav.open(SettingsPage.VOICE_API) },
                            selectedName = stored.ttsVoiceName,
                            voices = speechVoices,
                            officialVoices = officialVoices,
                            officialAvailable = officialTtsConfig != null,
                            previewing = speaker.previewing,
                            previewingVoice = speaker.previewingVoice,
                            error = feedback.speechError,
                            thirdPartyVoices = stored.voiceApi.allVoices.takeIf {
                                stored.voiceApi.isConfigured(stored.baseUrl, stored.apiKey)
                            }.orEmpty().map { id ->
                                // 界面上给「名字 · 说明」，落库和发给服务端的始终是 id
                                SpeechVoice(
                                    name = id,
                                    label = stored.voiceApi.labelOf(id),
                                    needsNetwork = true,
                                )
                            },
                            onSelect = { voice ->
                                /*
                                 * 落库的 label 只留「名字」那一段：设置主页那一行空间有限，
                                 * `Cherry · 女声 · 温柔` 会被截断成半个词。
                                 * 别名（用户自己起的）本来就没有 ` · `，原样保留。
                                 */
                                scope.launch {
                                    store.setTtsVoice(
                                        voice?.name.orEmpty(),
                                        voice?.label.orEmpty().substringBefore(" · "),
                                    )
                                }
                                /*
                                 * 点任何音色都先把上一次的报错收掉。
                                 *
                                 * 之前 `speechError` 只在"关掉朗读"和"第一次进这一页"
                                 * 时清除，于是点一个没授权的音色报错之后，换一个能用的
                                 * 音色照样挂着那行红字 —— 界面说失败了，耳机里却在出声。
                                 * 新的合成失败时会重新写一次，所以这里清掉不会吞掉真错误。
                                 */
                                feedback.clearSpeechError()
                                // 选完顺手念一句：省得用户"选了但不知道变了没有"
                                speaker.preview(Res.get(R.string.tts_voice_preview_text), voice?.name.orEmpty())
                            },
                            onPreview = { voice ->
                                feedback.clearSpeechError()
                                speaker.preview(Res.get(R.string.tts_voice_preview_text), voice?.name.orEmpty())
                            },
                            onStopPreview = {
                                feedback.clearSpeechError()
                                speaker.stop()
                            },
                        )

                        SettingsPage.VOICE_API -> VoiceApiPage(
                            stored = stored,
                            store = store,
                        )

                        SettingsPage.TRASH -> RecycleBinPages(
                            pager = checkNotNull(trashPager),
                            scrolls = trashScrolls,
                            topInset = if (liquid) titleInset else 0.dp,
                            showTabs = !liquid,
                            repository = repository,
                            onMessagesRestored = onMessagesRestored,
                            loadTrash = { repository.observeTrash() },
                            onRestore = { ids -> scope.launch { repository.restoreConversations(ids) } },
                            onPurge = { ids -> scope.launch { repository.deleteConversations(ids) } },
                        )
                    }

                    if (trashPager == null) Spacer(Modifier.height(if (liquid) 24.dp else 32.dp))
                }
                }
                }
                if (opticalHeader) Box(Modifier.fillMaxWidth().height(titleInset + 16.dp)
                    .progressiveGlassEdge(
                        scene?.scene, ViewportEdge.TOP, colors.settingsBackground,
                        if (hasTopCoverage) titleScene?.scene else null,
                    ) {
                        (activeScroll.value / 28f).coerceIn(0f, 1f)
                    })
                if (opticalHeader) Box(Modifier.fillMaxWidth()) {
                    CompositionLocalProvider(
                        LocalBackdropSource provides (if (hasTopCoverage) titleScene else scene),
                    ) {
                        Column {
                            header(target)
                            if (trashPager != null) RecycleBinTabs(trashPager, Modifier.padding(horizontal = Space.Screen))
                        }
                    }
                }
                }
                }
                }
            }
        }
    }

    // ── 弹窗 ──────────────────────────────────────────────

    // 先收进局部变量：dialog 是委托属性，直接 when(dialog) 无法智能转换
    val activeDialog = dialog
    when (activeDialog) {
        SettingsDialog.Provider -> ChoiceDialog(
            title = stringResource(R.string.label_provider),
            options = ProviderKind.entries.map { it to it.displayName },
            selected = provider,
            onDismiss = { dialog = null },
            onSelect = { picked ->
                dialog = null
                editProfile { if (it.providerId == picked.name) it else it.copy(providerId = picked.name, baseUrl = picked.defaultBaseUrl, modelId = picked.defaultModel, modelIds = emptyList(), modelContextWindows = emptyMap(), modelMetadata = emptyMap(), modelOverrides = emptyMap()) }
            },
        )

        is SettingsDialog.ApiProfileName -> TextInputDialog(
            title = stringResource(if (activeDialog.profile != null) R.string.api_profile_rename
                else if (activeDialog.copyCurrent) R.string.api_profile_copy else R.string.api_profile_new),
            initial = activeDialog.profile?.name ?: if (activeDialog.copyCurrent)
                stored.apiProfiles.firstOrNull { it.id == stored.activeApiProfileId }?.name.orEmpty() +
                    stringResource(R.string.conversation_fork_suffix) else "",
            placeholder = stringResource(R.string.api_profile_name_hint),
            onDismiss = { dialog = null },
            onConfirm = { value ->
                if (value.isNotBlank()) {
                    dialog = null
                    updateProfile {
                        if (activeDialog.profile != null) store.renameApiProfile(activeDialog.profile.id, value)
                        else {
                            store.createApiProfile(value, activeDialog.copyCurrent)
                            stored = store.flow.first()
                            if (nav.page == SettingsPage.API_PROFILES) stored.apiProfiles.firstOrNull { it.id == stored.activeApiProfileId }?.let(::openProfile)
                        }
                    }
                }
            },
        )

        is SettingsDialog.DeleteApiProfile -> AppConfirmDialog(
            title = stringResource(R.string.api_profile_delete),
            message = stringResource(R.string.api_profile_delete_body, activeDialog.profile.name),
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onDismiss = { dialog = null },
            onConfirm = { dialog = null; updateProfile { store.deleteApiProfile(activeDialog.profile.id) } },
        )

        SettingsDialog.BaseUrl -> TextInputDialog(
            title = "Base URL",
            initial = profileSettings.baseUrl.ifBlank { provider.defaultBaseUrl },
            placeholder = "https://api.deepseek.com",
            onDismiss = { dialog = null },
            onConfirm = { value ->
                dialog = null
                editProfile { if (it.baseUrl == value.trim()) it else it.copy(baseUrl = value.trim(), modelIds = emptyList(), modelContextWindows = emptyMap(), modelMetadata = emptyMap(), modelOverrides = emptyMap()) }
            },
        )

        SettingsDialog.Model -> {
            /*
             * 选项 = **这个端点拉到的模型**（落库的那份）在前，内置能力表补在后。
             *
             * 早先只读 `knownModels(provider)`：自定义服务商的内置目录是空的，
             * 于是「测试连接」显示"可用模型 45 个"、点开「模型」却什么都没有 ——
             * 拉取结果根本没进界面。
             */
            val models = ModelCatalog.pickerModels(provider, profileSettings.modelIds, profileSettings.modelContextWindows,
                profileSettings.modelMetadata, profileSettings.modelOverrides)
            ChoiceDialog(
                title = stringResource(R.string.label_model),
                options = models.map { it to it.displayName },
                selected = models.firstOrNull { it.id == profileSettings.modelId },
                emptyHint = stringResource(R.string.api_model_empty_hint),
                extraAction = stringResource(R.string.api_model_manual) to {
                    dialog = SettingsDialog.ModelManual
                },
                onDismiss = { dialog = null },
                onSelect = { picked ->
                    dialog = null
                    editProfile { it.copy(modelId = picked.id) }
                },
            )
        }

        SettingsDialog.ModelManual -> TextInputDialog(
            title = stringResource(R.string.api_model_manual),
            initial = profileSettings.modelId,
            // 例子用**当前服务商的默认模型**：用户照抄一个多半就是能用的
            placeholder = provider.defaultModel.ifBlank { ProviderKind.DEEPSEEK.defaultModel },
            onDismiss = { dialog = null },
            onConfirm = { value ->
                dialog = null
                val id = value.trim()
                // 空值等于"没选"，不要拿它覆盖已选模型
                if (id.isNotEmpty()) editProfile { it.copy(modelId = id) }
            },
        )

        SettingsDialog.ModelCapabilities -> {
            val automatic = ModelCatalog.find(provider, profileSettings.modelId,
                profileSettings.modelContextWindows, profileSettings.modelMetadata)
            val manual = profileSettings.modelOverrides[profileSettings.modelId] ?: ModelCapabilityOverride()
            val auto = stringResource(R.string.api_model_automatic)
            val fields = listOf(
                ModelCapabilityField.VISION to "${stringResource(R.string.api_model_vision)} · ${capabilityLabel(manual.vision, automatic.supportsVision)}",
                ModelCapabilityField.THINKING to "${stringResource(R.string.api_model_thinking)} · ${capabilityLabel(manual.thinking, automatic.supportsThinking)}",
                ModelCapabilityField.CONTEXT to "${stringResource(R.string.api_model_context)} · " +
                    (manual.contextWindow?.toString() ?: stringResource(R.string.api_model_auto_window, automatic.contextWindow)),
            ) + if (profileSettings.resolvedApiStyle == ApiStyle.OPENAI) {
                listOf(ModelCapabilityField.WIRE to "${stringResource(R.string.api_model_wire)} · ${manual.reasoningWire?.let(::reasoningWireLabel) ?: auto}")
            } else emptyList()
            ChoiceDialog(
                title = stringResource(R.string.api_model_capabilities),
                options = fields,
                selected = null,
                onDismiss = { dialog = null },
                onSelect = { dialog = SettingsDialog.ModelCapability(it) },
            )
        }

        is SettingsDialog.ModelCapability -> {
            val id = profileSettings.modelId
            val title = stringResource(activeDialog.field.label)
            val manual = profileSettings.modelOverrides[id] ?: ModelCapabilityOverride()
            val automatic = ModelCatalog.find(provider, id, profileSettings.modelContextWindows, profileSettings.modelMetadata)
            val auto = stringResource(R.string.api_model_automatic)
            fun save(change: (ModelCapabilityOverride) -> ModelCapabilityOverride) {
                editProfile { profile ->
                    val next = change(profile.modelOverrides[id] ?: ModelCapabilityOverride())
                    val updated = if (next == ModelCapabilityOverride()) profile.modelOverrides - id
                        else profile.modelOverrides + (id to next)
                    profile.copy(modelOverrides = updated)
                }
                dialog = SettingsDialog.ModelCapabilities
            }
            val back = { dialog = SettingsDialog.ModelCapabilities }
            when (activeDialog.field) {
                ModelCapabilityField.CONTEXT -> {
                    val invalid = stringResource(R.string.api_model_invalid_window)
                    TextInputDialog(
                        title = title,
                        initial = manual.contextWindow?.toString().orEmpty(),
                        placeholder = stringResource(R.string.api_model_auto_window, automatic.contextWindow),
                        onDismiss = back,
                        validate = { raw -> if (raw.isBlank() || (raw.trim().toIntOrNull() ?: 0) > 0) null else invalid },
                        onConfirm = { raw -> save { it.copy(contextWindow = raw.trim().toIntOrNull()) } },
                    )
                }
                ModelCapabilityField.WIRE -> ChoiceDialog(
                    title = title,
                    options = listOf(null to auto) + ReasoningWire.entries.map { it to reasoningWireLabel(it) },
                    selected = manual.reasoningWire,
                    onDismiss = back,
                    onSelect = { value -> save { it.copy(reasoningWire = value) } },
                )
                ModelCapabilityField.VISION, ModelCapabilityField.THINKING -> {
                    val vision = activeDialog.field == ModelCapabilityField.VISION
                    ChoiceDialog(
                        title = title,
                        options = listOf(null to auto, true to stringResource(R.string.api_model_enabled),
                            false to stringResource(R.string.api_model_disabled)),
                        selected = if (vision) manual.vision else manual.thinking,
                        onDismiss = back,
                        onSelect = { value -> save { if (vision) it.copy(vision = value) else it.copy(thinking = value) } },
                    )
                }
            }
        }

        SettingsDialog.ApiKey -> TextInputDialog(
            title = "API Key",
            initial = keyDialogValue,
            placeholder = "sk-…",
            secret = true,
            /*
             * 粘进来的东西经常带换行、空格，甚至整段中文占位符。HTTP 头只接受可见 ASCII，
             * 不拦的话错误会以 `Unexpected char 0x4f55 at 8 in Authorization value`
             * 的形式出现在对话里 —— 用户完全看不懂（见 `ApiKey`）。
             */
            validate = { raw ->
                val clean = ApiKey.normalize(raw)
                val illegal = ApiKey.firstIllegalChar(clean)
                if (illegal == null) {
                    null
                } else {
                    Res.get(
                        R.string.api_key_illegal_chars,
                        "0x%04x".format(illegal.code),
                    )
                }
            },
            onDismiss = { dialog = null; keyDialogValue = "" },
            onConfirm = { value ->
                dialog = null
                keyDialogValue = ""
                editProfile { it.copy(apiKeyEncrypted = if (ApiKey.normalize(value).isEmpty()) "" else store.encryptServiceKey(value), modelIds = emptyList(), modelContextWindows = emptyMap(), modelMetadata = emptyMap()) }
            },
        )

        SettingsDialog.ApiStyle -> ChoiceDialog(
            title = stringResource(R.string.settings_api_style),
            options = ApiStylePreference.entries.map { it to stringResource(it.labelRes) },
            selected = ApiStylePreference.fromId(profileSettings.apiStyleId),
            onDismiss = { dialog = null },
            onSelect = { picked ->
                dialog = null
                editProfile { if (it.apiStyleId == picked.name) it else it.copy(apiStyleId = picked.name, modelIds = emptyList(), modelContextWindows = emptyMap(), modelMetadata = emptyMap()) }
            },
        )

        SettingsDialog.Location -> TextInputDialog(
            title = stringResource(R.string.settings_location),
            initial = stored.locationRegion,
            // 占位符要给出**可照抄的例子**，而不是复述"这是干什么用的"
            placeholder = stringResource(R.string.settings_location_placeholder),
            onDismiss = { dialog = null },
            onConfirm = { value ->
                dialog = null
                scope.launch { store.setLocationRegion(value) }
            },
        )

        SettingsDialog.DeleteAll -> AppConfirmDialog(
            title = stringResource(R.string.settings_delete_all_title),
            message = stringResource(R.string.settings_delete_all_body),
            confirmText = stringResource(R.string.settings_delete_all_confirm),
            destructive = true,
            onDismiss = { dialog = null },
            onConfirm = {
                dialog = null
                scope.launch {
                    val outcome = runCatching { repository.deleteAllConversations() }
                    backupState.setMessage(outcome.fold(
                        onSuccess = { Res.get(R.string.settings_delete_all_done) },
                        onFailure = { Res.get(R.string.error_delete_failed, it.userMessage()) },
                    ))
                }
            },
        )

        SettingsDialog.DeepSeekShareLink -> TextInputDialog(
            title = stringResource(R.string.deepseek_share_import),
            initial = "",
            placeholder = "https://chat.deepseek.com/share/…",
            onDismiss = { dialog = null },
            validate = { link ->
                if (DeepSeekShare.idFromLink(link) == null) Res.get(R.string.deepseek_share_invalid_link) else null
            },
            onConfirm = { link ->
                DeepSeekShare.idFromLink(link)?.let { id ->
                    dialog = null
                    runShareImport {
                        val staged = withContext(Dispatchers.IO) {
                            File.createTempFile("deepseek-share-", ".json", context.cacheDir)
                        }
                        pendingShare = staged
                        try {
                            DeepSeekShare.download(id, staged) { fraction ->
                                importProgress.value = fraction.coerceIn(0f, 1f)
                            }
                            val preview = withContext(Dispatchers.IO) {
                                repository.previewDeepSeekShare(staged, id, Res.get(R.string.deepseek_share_default_title))
                            }
                            dialog = SettingsDialog.DeepSeekSharePreview(staged, preview)
                        } catch (error: Throwable) {
                            pendingShare = null
                            staged.delete()
                            throw error
                        } finally {
                            importProgress.value = null
                        }
                    }
                }
            },
        )

        is SettingsDialog.DeepSeekSharePreview -> {
            AppConfirmDialog(
                title = stringResource(R.string.deepseek_share_preview),
                message = stringResource(
                    R.string.deepseek_share_preview_body,
                    activeDialog.preview.title,
                    activeDialog.preview.messages,
                    activeDialog.preview.attachments,
                    activeDialog.preview.excerpt,
                ),
                confirmText = stringResource(R.string.deepseek_share_confirm),
                onDismiss = {
                    dialog = null
                    if (pendingShare === activeDialog.file) pendingShare = null
                    activeDialog.file.delete()
                },
                onConfirm = {
                    dialog = null
                    if (pendingShare === activeDialog.file) pendingShare = null
                    runShareImport {
                        importProgress.value = 0f
                        try {
                            backupState.setMessage(withContext(Dispatchers.IO) {
                                repository.importDeepSeekShare(
                                    activeDialog.preview.stream,
                                ) { fraction -> importProgress.value = fraction.coerceIn(0f, 1f) }
                            })
                        } finally {
                            importProgress.value = null
                            withContext(NonCancellable + Dispatchers.IO) { activeDialog.file.delete() }
                        }
                    }
                },
            )
        }

        SettingsDialog.ImportMode -> ChoiceDialog(
            title = stringResource(R.string.import_mode_title),
            options = listOf(
                ImportMode.MERGE to stringResource(R.string.import_mode_merge),
                ImportMode.REPLACE_SAME to stringResource(R.string.import_mode_replace_same),
                ImportMode.RENAME to stringResource(R.string.import_mode_rename),
            ),
            selected = null,
            onDismiss = {
                dialog = null
                pendingImport?.delete()
                pendingImport = null
            },
            onSelect = { mode ->
                dialog = null
                val file = pendingImport
                pendingImport = null
                if (file == null) return@ChoiceDialog
                scope.launch {
                    backupState.setMessage(Res.get(R.string.import_working))
                    importProgress.value = 0f
                    // 认得三种备份：本应用的 JSON / ZIP、Chatbox 的 ZIP / JSON、DeepSeek 导出
                    try {
                        withContext(Dispatchers.IO) {
                            val (_, summary) = repository.importExternal(file, context.cacheDir, mode) { p ->
                                // 回调来自 IO 线程：StateFlow 是线程安全的，界面侧 collectAsState 收。
                                // 0 就先不给 —— 停在 0% 看着像卡死，等真有进展再显示百分比
                                importProgress.value = p.coerceIn(0f, 1f)
                            }
                            backupState.setMessage(summary)
                        }
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) { backupState.setMessage(Res.get(R.string.error_import_failed, error.userMessage())) }
                    finally {
                        importProgress.value = null
                        withContext(NonCancellable + Dispatchers.IO) { file.delete() }
                    }
                }
            },
        )

        is SettingsDialog.PresetEditor -> PresetEditorDialog(
            initial = activeDialog.preset,
            onDismiss = { dialog = null },
            onConfirm = { name, content ->
                val target = activeDialog.preset
                dialog = null
                scope.launch {
                    repository.upsertPreset(
                        preset = Preset(
                            id = target?.id ?: UUID.randomUUID().toString(),
                            name = name,
                            content = content,
                        ),
                        // 新建排在末尾；编辑保持原有位置
                        order = target?.let { presets.indexOfFirst { p -> p.id == it.id } }
                            ?.takeIf { it >= 0 }
                            ?: presets.size,
                    )
                }
            },
        )

        is SettingsDialog.DeletePreset -> AppConfirmDialog(
            title = stringResource(R.string.preset_delete_title, activeDialog.preset.name),
            message = stringResource(R.string.preset_delete_body),
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onDismiss = { dialog = null },
            onConfirm = {
                val id = activeDialog.preset.id
                dialog = null
                scope.launch {
                    repository.deletePreset(id)
                    // 记一张墓碑：内置预设下次启动对账时不再插回来（docs/47）。
                    store.markPresetRemoved(id)
                }
            },
        )

        null -> Unit
    }
}
