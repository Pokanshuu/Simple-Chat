package com.simplechat.app.ui.settings

import java.io.File
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.simplechat.app.App
import com.simplechat.app.R
import com.simplechat.app.data.ApiKey
import com.simplechat.app.net.isOfficialDeepSeekEndpoint
import com.simplechat.app.data.import.DeepSeekShare
import com.simplechat.app.data.AppLanguage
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
     * 响应式设置分级（纯函数见 SettingsLayout.kt）：
     * - COMPACT：手机/窄屏/横屏手机，保持现状全屏逐级设置；
     * - FLOATING_SINGLE：600–839dp，居中浮层单栏，首屏一级目录；
     * - FLOATING_TWO：≥840dp 且足够高，居中浮层双栏，首屏 USAGE。
     * 与 RootScreen 使用同一配置字段和同一判定函数，避免两边对“是否浮层”判断不一致。
     */
    val configuration = LocalConfiguration.current
    val layoutMode = remember(
        configuration.screenWidthDp,
        configuration.screenHeightDp,
        configuration.smallestScreenWidthDp,
    ) {
        settingsLayoutMode(
            configuration.screenWidthDp,
            configuration.screenHeightDp,
            configuration.smallestScreenWidthDp,
        )
    }
    val floatingLayout = layoutMode != SettingsLayoutMode.COMPACT
    // RootScreen 在关闭/预热时为 false；直接挂载 SettingsScreen 的测试默认为 true。
    val overlayActive = LocalSettingsOverlayActive.current
    // 新建配置串行化：连点「新建配置」时第二份会等第一份写完再取最新名单，避免同名。
    val profileCreationLock = remember { Mutex() }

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
        SettingsNavController(
            initialPage = settingsOpenPage(layoutMode, startAtImageApi, startAtApiProfiles),
        )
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
    /*
     * 服务页（搜索 / 文件 / 生图 API 编辑）是“返回时保存”的。浮层新增了左栏直接跳转
     * 和右上角关闭两条出口；保存成功后的落点由这两个一次性意图决定：
     * - [pendingSidebarTarget]：保存后跳到左栏点的那一页（而不是服务页的父页）；
     * - [closeAfterSave]：保存后直接关闭浮层（点关闭按钮 / 点 scrim）。
     * 保存校验失败时页面留在原表单显示错误，意图保留；下一次返回/跳转会覆盖或清除。
     */
    var pendingSidebarTarget by remember { mutableStateOf<SettingsPage?>(null) }
    var closeAfterSave by remember { mutableStateOf(false) }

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
        startAtImageApi -> SettingsDeepLinkImageApi
        startAtApiProfiles -> SettingsDeepLinkApiProfiles
        else -> SettingsDeepLinkRoot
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

    /*
     * 返回 / 关闭落点。
     *
     * 手机 COMPACT 保持原逻辑（深链页早退、其余 nav.back()）；浮层按纯函数
     * `settingsBackPlan` 走：单栏一级页回目录、双栏一级页关闭、子页回父页
     * （含 MEMORY：它的 parent 与显示归属一致为 CHAT），深链页返回关闭浮层。
     */
    fun previousPage() {
        if (apiState.savingService) return
        val sidebarTarget = pendingSidebarTarget
        val closeRequested = closeAfterSave
        if (sidebarTarget != null || closeRequested) {
            pendingSidebarTarget = null
            closeAfterSave = false
            if (closeRequested) {
                onBack()
            } else {
                apiState.clearFeedback()
                nav.open(checkNotNull(sidebarTarget))
            }
            return
        }
        val current = nav.page
        if (current == SettingsPage.IMAGE_API && startAtImageApi || current == SettingsPage.API_PROFILES && startAtApiProfiles) {
            onBack()
            return
        }
        if (floatingLayout) {
            val plan = settingsBackPlan(current, layoutMode, startAtImageApi, startAtApiProfiles)
            if (plan.closeOverlay) {
                onBack()
                return
            }
            apiState.clearFeedback()
            nav.open(plan.target ?: SettingsPage.ROOT)
            return
        }
        apiState.clearFeedback()
        nav.back()
    }
    fun requestBack() {
        if (apiState.savingService) return
        // 显式返回/系统返回：不再沿用之前的“保存后关闭/跳栏”意图。
        pendingSidebarTarget = null
        closeAfterSave = false
        val current = nav.page
        if (current == SettingsPage.ROOT) onBack()
        else if (current in SettingsServicePages && settingsLoaded) serviceBack?.invoke()
        else previousPage()
    }
    /** 顶栏返回的导入/导出保护（与原 SettingsTopBar 的 onBack 条件一致）。 */
    fun guardedBack() {
        if (archiveProgress.value == null && importProgress.value == null && !backupState.importReading) requestBack()
    }
    /** 浮层关闭：明确的关闭按钮 / 点 scrim。服务页先保存再关，导入导出中不关闭。 */
    fun requestClose() {
        if (apiState.savingService) return
        if (archiveProgress.value != null || importProgress.value != null || backupState.importReading) return
        val current = nav.page
        if (floatingLayout && current in SettingsServicePages && settingsLoaded) {
            val saveAndLeave = serviceBack
            if (saveAndLeave != null) {
                pendingSidebarTarget = null
                closeAfterSave = true
                saveAndLeave()
                return
            }
        }
        onBack()
    }
    /** 双栏左栏点选：服务页先保存再跳目标；其余情况直接切页。 */
    fun openFromSidebar(target: SettingsPage) {
        val current = nav.page
        if (floatingLayout && current in SettingsServicePages && settingsLoaded) {
            val saveAndLeave = serviceBack
            if (saveAndLeave != null) {
                closeAfterSave = false
                pendingSidebarTarget = target
                saveAndLeave()
                return
            }
        }
        pendingSidebarTarget = null
        closeAfterSave = false
        apiState.clearFeedback()
        nav.open(target)
    }
    /*
     * 打开/深链/重建的默认页规则（纯决策见 SettingsTabletNavigation.kt）：
     * - RootScreen 让设置页常驻（预热），`overlayActive` 真正打开时才为 true；
     * - 浮层每次从 false→true 的“打开帧”重置到本级默认页：双栏 USAGE、单栏一级目录 ROOT；
     *   本次打开内的切换靠 rememberSaveable 的 nav 记住；关闭再开即再次重置；
     * - 手机 COMPACT 保持既有语义：只有深链 key 变化才跳页，普通入口重开保留上次页面；
     * - Activity 重建（语言切换等）时 `overlayWasActive` 与 nav 一起从 rememberSaveable
     *   恢复为“已打开”，所以首帧不会再重置；`feedback.deepLinkKey` 同理。
     */
    var overlayWasActive by rememberSaveable { mutableStateOf(overlayActive) }
    LaunchedEffect(overlayActive, deepLinkKey, layoutMode) {
        val linkChanged = deepLinkKey != feedback.deepLinkKey
        val target = settingsOpenTargetOnFrame(
            active = overlayActive,
            lastActive = overlayWasActive,
            mode = layoutMode,
            deepLinkKey = deepLinkKey,
            rememberedDeepLinkKey = feedback.deepLinkKey,
        )
        if (linkChanged) feedback.rememberDeepLink(deepLinkKey)
        if (target != null) {
            pendingSidebarTarget = null
            closeAfterSave = false
            nav.open(target)
        }
        overlayWasActive = overlayActive
    }
    // 浮层里一级页/目录的返回由 requestBack→onBack 关闭；COMPACT 仍交给 RootScreen 的
    // 路由返回处理，保持手机原行为。导入/导出中吞掉返回（优先于上面的处理器）。
    BackHandler(enabled = floatingLayout || page != SettingsPage.ROOT) { requestBack() }
    BackHandler(enabled = archivePercent != null || importPercent != null || backupState.importReading) { }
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
    // 新建配置：不再先弹名称对话框 —— 立即按本地化默认名创建（重名自动加序号）并直达编辑页；
    // 名称在编辑页第一行随时可改。创建仍走 store.createApiProfile(name, copyCurrent = false)，
    // 与旧对话框路径同一入口、同一套默认字段（CUSTOM / 空地址 / 空模型 / 协议 AUTO）。
    val newProfileDefaultName = stringResource(R.string.api_profile_default_name)
    fun createProfileAndOpen() {
        updateProfile {
            profileCreationLock.withLock {
                val latest = store.flow.first()
            val name = resolveUniqueProfileName(newProfileDefaultName, latest.apiProfiles.map { it.name })
                store.createApiProfile(name, copyCurrent = false)
                val fresh = store.flow.first()
                // 先同步界面状态再跳转，避免编辑页在 store 回流前读到空的 editingProfile。
                stored = fresh
                if (nav.page == SettingsPage.API_PROFILES) {
                    fresh.apiProfiles.firstOrNull { it.id == fresh.activeApiProfileId }?.let { openProfile(it) }
                }
            }
        }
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

    val officialEndpoint = isOfficialDeepSeekEndpoint(stored.baseUrl)
    /*
     * 页面接线只写一份：手机全屏与浮层的单栏/双栏右栏共用同一个 SettingsPageHost、
     * 同一份状态与回调；浮层只换外壳（居中面板/左栏/顶栏），不复制设置逻辑。
     */
    val pageHost: @Composable ColumnScope.(Dp) -> Unit = { contentMaxWidth ->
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
            onNewProfile = { createProfileAndOpen() },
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
            contentMaxWidth = contentMaxWidth,
        )
    }

    if (!floatingLayout) {
        // 手机/窄屏/横屏手机/极矮分屏：完全沿用原全屏逐级设置（含原顶栏与 insets 处理）。
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(colors.settingsBackground)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .navigationBarsPadding()
                .imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SettingsTopBar(
                modifier = Modifier.widthIn(max = 640.dp),
                title = settingsPageTitle(page, editingProfile?.name, stored),
                onBack = { guardedBack() },
            )
            pageHost(640.dp)
        }
    } else {
        /*
         * 平板/宽屏：居中悬浮面板。
         * - FLOATING_SINGLE：单栏，首屏一级目录 ROOT；点入口在单栏内逐级，返回回目录。
         * - FLOATING_TWO：左栏目录 + 右栏内容，首屏 USAGE；子页返回只回右栏。
         * 背景压暗与壁纸连续性由 RootScreen 负责；这里只画面板与面板内部。
         */
        val panelTitle = if (page == SettingsPage.USAGE) {
            stringResource(settingsUsageLabelRes(officialEndpoint))
        } else {
            settingsPageTitle(page, editingProfile?.name, stored)
        }
        val panelNav = settingsPanelNav(page, layoutMode, startAtImageApi, startAtApiProfiles)
        SettingsFloatingPanel(
            mode = layoutMode,
            title = panelTitle,
            nav = panelNav,
            selectedRoot = settingsRootAncestor(page),
            officialEndpoint = officialEndpoint,
            language = AppLanguage.fromId(stored.languageId),
            onNav = {
                when (panelNav) {
                    SettingsPanelNav.NONE -> Unit
                    SettingsPanelNav.BACK -> guardedBack()
                }
            },
            onClose = { requestClose() },
            onDismissOutside = { requestClose() },
            onOpen = { openFromSidebar(it) },
            onLanguageChange = { option -> scope.launch { store.setLanguage(option.name) } },
            modifier = modifier,
        ) { contentMaxWidth ->
            pageHost(contentMaxWidth)
        }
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

/** 搜索 / 文件 / 生图三个“返回时保存”的服务编辑页。 */
private val SettingsServicePages = listOf(
    SettingsPage.SEARCH_API,
    SettingsPage.FILES_API,
    SettingsPage.IMAGE_API,
)

/**
 * 设置页标题映射（原 `SettingsScreen` 顶栏 `when` 抽出；手机顶栏与浮层顶栏共用）。
 *
 * 注意 USAGE 在手机顶栏仍沿用「用量与余额 / 用量统计」旧标题，保持手机既有表现；
 * 浮层顶栏与左栏使用端点语义名（账户余额 / 用量统计），由调用处覆盖。
 */
@Composable
private fun settingsPageTitle(
    page: SettingsPage,
    editingProfileName: String?,
    stored: StoredSettings,
): String = when (page) {
    SettingsPage.ROOT -> stringResource(R.string.settings_title)
    SettingsPage.DATA -> stringResource(R.string.settings_data)
    SettingsPage.API_PROFILES -> stringResource(R.string.settings_api)
    SettingsPage.API_PROFILE -> editingProfileName ?: stringResource(R.string.settings_api)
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
}
