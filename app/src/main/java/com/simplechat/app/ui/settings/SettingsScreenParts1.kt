package com.simplechat.app.ui.settings

import java.io.File
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import com.simplechat.app.data.ChatRepository
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.simplechat.app.App
import com.simplechat.app.R
import com.simplechat.app.data.ApiKey
import com.simplechat.app.net.isOfficialDeepSeekEndpoint
import com.simplechat.app.data.import.DeepSeekShare
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.data.ApiProfile
import com.simplechat.app.data.userMessage
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.ui.common.AppConfirmDialog
import com.simplechat.app.ui.chat.Preset
import com.simplechat.app.ui.theme.LocalChatColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

// 本文件是设置页的组合根：持有 Compose 状态 / 路由副作用；页面接线在 SettingsScreenPageBody.kt，
// 对话框在 SettingsScreenDialogs.kt，导出导入与朗读接线在 SettingsScreenActions.kt。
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
    val context = LocalContext.current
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
     * Kotlin `SettingsNavController` / `SettingsNavStateMachine` 持有，
     * Compose 只读快照、发事件。
     * rememberSaveable 的 Saver 把快照存进 saved state：换语言重建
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
    // 归 Kotlin `SettingsApiStateController` / `SettingsApiStateMachine` 所有；
    // 网络/存储/协程仍在页面接线。
    val apiState = remember { SettingsApiStateController() }
    DisposableEffect(apiState) { onDispose { apiState.close() } }
    var serviceBack by remember { mutableStateOf<(() -> Unit)?>(null) }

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
    // 加载词条错误 / 朗读错误 / 深链游标 归 Kotlin `SettingsFeedbackStateController`
    // / `SettingsFeedbackStateMachine` 所有；TTS/语音列表/词条存取与导航栈仍在 Compose。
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
    // 备份/导入/导出反馈（message / importReading / archiveSaving）归 Kotlin
    // `SettingsBackupStateController` / `SettingsBackupStateMachine` 所有；临时文件、进度 Flow、SAF 与仓库 I/O 仍在页面接线。
    val backupState = remember { SettingsBackupStateController() }
    DisposableEffect(backupState) { onDispose { backupState.close() } }
    // 导入进度：null = 没在导入；0..1 = 解析进度（拷贝阶段是 indeterminate）
    val importProgress = remember { MutableStateFlow<Float?>(null) }
    val importPercent by importProgress.collectAsState()
    // 读文件 / 开包阶段：没有可用进度，界面给循环进度条 + 「读取中」
    val archiveProgress = remember { MutableStateFlow<Float?>(null) }
    val archivePercent by archiveProgress.collectAsState()
    // 导出 / 导入的临时文件与进度收在同一个控制器里（实现见 SettingsScreenActions.kt）。
    val export = remember(context, scope, repository, backupState, archiveProgress, importProgress) {
        SettingsScreenExport(context, scope, repository, backupState, archiveProgress, importProgress)
    }
    DisposableEffect(export) { onDispose { export.dispose() } }
    var presets by remember { mutableStateOf<List<Preset>>(emptyList()) }
    // 设置对话框目标归 Kotlin `SettingsDialogsController` / `SettingsDialogsStateMachine`：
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

    val speech = rememberSettingsSpeechState(stored, page, feedback)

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
    // `feedback.deepLinkKey` is rememberSaveable (Kotlin SettingsFeedbackStateController): after an Activity recreation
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

    // ── 文件读写：导出 / 导入 ─────────────────────────────
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? -> export.savePreparedExport(uri) }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? -> export.importFromUri(uri) { dialog = it } }
    val archiveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? -> export.savePreparedExport(uri) }

    fun startExport() = export.startExport { exportLauncher.launch(it) }
    fun startReportExport() = export.startReportExport { exportLauncher.launch(it) }
    fun startArchiveExport() = export.startArchiveExport { archiveLauncher.launch(it) }
    fun startDeepSeekExport() = export.startDeepSeekExport { archiveLauncher.launch(it) }

    // 自定义主题编辑页 / 图标重启确认两个覆盖层目标归 Kotlin `SettingsOverlaysController`
    // / `SettingsOverlaysStateMachine` 所有；rememberSaveable 保存快照，Activity 重建后仍保留。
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
                    SettingsPage.CHAT -> stringResource(R.string.settings_chat_experience)
                    SettingsPage.AUTO_COMPACT -> stringResource(R.string.settings_auto_compact)
                    SettingsPage.COT_STYLE -> stringResource(R.string.settings_cot_style)
                    SettingsPage.THINKING -> stringResource(R.string.settings_thinking_title)
                    SettingsPage.SEARCH_SETTINGS -> stringResource(R.string.settings_search_options)
                    SettingsPage.LOADING_WORDS -> stringResource(R.string.settings_loading_words)
                    SettingsPage.VOICE -> stringResource(R.string.settings_voice_and_read_aloud)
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
        header(page)
        BackHandler(enabled = archivePercent != null || importPercent != null || backupState.importReading) { }

        SettingsPageHost(
            stored = stored,
            presets = presets,
            nav = nav,
            store = store,
            scope = scope,
            repository = repository,
            apiState = apiState,
            feedback = feedback,
            backupState = backupState,
            overlays = overlays,
            speech = speech,
            settingsLoaded = settingsLoaded,
            editingProfile = editingProfile,
            editingSettings = editingSettings,
            provider = provider,
            archiveProgress = archiveProgress,
            importPercent = importPercent,
            archivePercent = archivePercent,
            dialogBridge = dialogBridge,
            onPickProfileField = { pickProfileField(it) },
            onEditProfile = { editProfile(it) },
            onUpdateProfile = { updateProfile(it) },
            onUpdateLoadingWords = { updateLoadingWordsSettings(it) },
            onPreviousPage = { previousPage() },
            onOpenService = { openService(it) },
            onOpenProfile = { openProfile(it) },
            onServiceBackChange = { serviceBack = it },
            onStartExport = { startExport() },
            onStartArchiveExport = { startArchiveExport() },
            onStartDeepSeekExport = { startDeepSeekExport() },
            onStartReportExport = { startReportExport() },
            onImportClick = { importLauncher.launch(arrayOf("*/*")) },
            onMessagesRestored = onMessagesRestored,
        )
    }

    // ── 弹窗 ──────────────────────────────────────────────
    SettingsDialogs(
        dialogBridge = dialogBridge,
        stored = stored,
        onStoredChange = { stored = it },
        presets = presets,
        provider = provider,
        profileSettings = profileSettings,
        store = store,
        nav = nav,
        scope = scope,
        repository = repository,
        export = export,
        keyDialogValue = keyDialogValue,
        onKeyDialogValueChange = { keyDialogValue = it },
        updateProfile = { updateProfile(it) },
        editProfile = { editProfile(it) },
        openProfile = { openProfile(it) },
    )
}
