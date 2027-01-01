package com.simplechat.app.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import com.simplechat.app.data.ChatRepository
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.simplechat.app.App
import com.simplechat.app.R
import com.simplechat.app.data.AppLanguage
import com.simplechat.app.data.Res
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.data.ApiProfile
import com.simplechat.app.data.userMessage
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.ui.chat.Preset
import com.simplechat.app.ui.chat.SpeechVoice
import com.simplechat.app.ui.chat.autoCompactThresholdPercent
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.common.screenTransform
import androidx.compose.ui.draw.clipToBounds
import com.simplechat.app.ui.theme.AccentColor
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.ThemeMode
import com.simplechat.app.ui.theme.InputStylePreset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.ColumnScope

// 设置页的页面路由 / 转场与各页接线（自 SettingsScreenParts1.kt 拆出；状态与回调仍由 SettingsScreen 持有）。

@Composable
internal fun ColumnScope.SettingsPageHost(
    stored: StoredSettings,
    presets: List<Preset>,
    nav: SettingsNavController,
    store: SettingsStore,
    scope: CoroutineScope,
    repository: ChatRepository,
    apiState: SettingsApiStateController,
    feedback: SettingsFeedbackStateController,
    backupState: SettingsBackupStateController,
    overlays: SettingsOverlaysController,
    speech: SettingsSpeechState,
    settingsLoaded: Boolean,
    editingProfile: ApiProfile?,
    editingSettings: StoredSettings?,
    provider: ProviderKind,
    archiveProgress: MutableStateFlow<Float?>,
    importPercent: Float?,
    archivePercent: Float?,
    dialogBridge: SettingsDialogDelegate,
    onPickProfileField: (SettingsDialog) -> Unit,
    onEditProfile: ((ApiProfile) -> ApiProfile) -> Unit,
    onUpdateProfile: (suspend () -> Unit) -> Unit,
    /** 新建配置：立即创建本地化默认名的一份并进入编辑页（不再先弹名称对话框）。 */
    onNewProfile: () -> Unit,
    onUpdateLoadingWords: (suspend () -> Unit) -> Unit,
    onPreviousPage: () -> Unit,
    onOpenService: (SettingsPage) -> Unit,
    onOpenProfile: (ApiProfile) -> Unit,
    onServiceBackChange: ((() -> Unit)?) -> Unit,
    onStartExport: () -> Unit,
    onStartArchiveExport: () -> Unit,
    onStartDeepSeekExport: () -> Unit,
    onStartReportExport: () -> Unit,
    onImportClick: () -> Unit,
    onMessagesRestored: (String) -> Unit,
    /**
     * 内容栏最大宽度：手机/单栏浮层 640dp（既有上限），双栏浮层右栏 760dp。
     * 在更宽的右栏里居中，避免卡片贴着侧栏或铺得过宽。
     */
    contentMaxWidth: Dp = 640.dp,
) {
    val page = nav.page
    val serviceVisit = nav.serviceVisit
    val colors = LocalChatColors.current
    val context = LocalContext.current
    val container = (context.applicationContext as App).container
    var dialog: SettingsDialog? by dialogBridge
    val themeMode = runCatching { ThemeMode.valueOf(stored.themeModeId) }.getOrDefault(ThemeMode.SYSTEM)
    val accentColor = runCatching { AccentColor.valueOf(stored.accentColorId) }.getOrDefault(AccentColor.BLUE)
    val inputStyle = InputStylePreset.fromId(stored.inputStyleId)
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
                screenTransform(forward = settingsForward(initialState, targetState))
            },
            modifier = Modifier
                .widthIn(max = contentMaxWidth)
                .fillMaxWidth()
                .weight(1f)
                .align(Alignment.CenterHorizontally)
                .clipToBounds(),
        ) { target ->
            pageStates.SaveableStateProvider(target) {
                val scrolling = rememberScrollState()
                val trashPager = if (target == SettingsPage.TRASH) rememberPagerState { 2 } else null
                val trashScrolls = if (trashPager != null) listOf(rememberScrollState(), rememberScrollState()) else emptyList()
                Box(Modifier.fillMaxSize().background(colors.settingsBackground)) {
                Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.settingsBackground)
                        .then(if (target == SettingsPage.TRASH) Modifier else Modifier.verticalScroll(scrolling))
                        .padding(horizontal = Space.Screen),
                ) {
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
                            inputStyle = inputStyle,
                            onThemeChange = { scope.launch { store.setThemeMode(it.name) } },
                            onAccentChange = { scope.launch { store.setAccentColor(it.name) } },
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
                            onOpenMemory = { nav.open(SettingsPage.MEMORY) },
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
                                onUpdateLoadingWords { store.setLoadingWordsUseThemeColor(enabled) }
                            },
                            error = feedback.loadingWordsError,
                            onAdd = { word -> onUpdateLoadingWords { store.addLoadingWord(word) } },
                            onRename = { old, new ->
                                onUpdateLoadingWords { store.renameLoadingWord(old, new) }
                            },
                            onDelete = { word -> onUpdateLoadingWords { store.removeLoadingWord(word) } },
                        )

                        SettingsPage.DATA -> DataPage(
                            message = backupState.message,
                            progress = importPercent,
                            reading = backupState.importReading,
                            exportProgress = archivePercent,
                            exportSaving = backupState.archiveSaving,
                            onExport = { onStartExport() },
                            onExportArchive = { onStartArchiveExport() },
                            onExportDeepSeek = { onStartDeepSeekExport() },
                            onImport = {
                                // 全放行：Chatbox 的备份是 .zip，有的设备报的 MIME 还很不标准。
                                // 真正的判定放在解析那一步，认不出来会给出明确原因。
                                onImportClick()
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
                            onPick = onPickProfileField,
                            profileError = apiState.profileError,
                            onWebSearch = { enabled -> onEditProfile { it.copy(webSearch = enabled) } },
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
                                onSelect = { profile -> onUpdateProfile { store.selectApiProfile(profile.id) } },
                                onNew = onNewProfile,
                                onCopy = { dialog = SettingsDialog.ApiProfileName(copyCurrent = true) },
                                onEdit = onOpenProfile,
                                onDelete = { dialog = SettingsDialog.DeleteApiProfile(it) },
                            )
                            ToolApisPage(
                                stored = stored,
                                onOpenSearch = { onOpenService(SettingsPage.SEARCH_API) },
                                onOpenFiles = { onOpenService(SettingsPage.FILES_API) },
                                onOpenImage = { onOpenService(SettingsPage.IMAGE_API) },
                            )
                        }

                        SettingsPage.SEARCH_API, SettingsPage.FILES_API -> if (settingsLoaded) ServiceApiPage(
                            files = target == SettingsPage.FILES_API,
                            visit = serviceVisit,
                            stored = stored,
                            store = store,
                            saving = apiState.savingService,
                            onSavingChange = { apiState.setSaving(it) },
                            onBackAction = { onServiceBackChange(it) },
                            onSaved = { if (nav.page == target) onPreviousPage() },
                        )

                        SettingsPage.IMAGE_API -> if (settingsLoaded) ImageGenApiPage(
                            visit = serviceVisit,
                            stored = stored,
                            store = store,
                            saving = apiState.savingService,
                            onSavingChange = { apiState.setSaving(it) },
                            onBackAction = { onServiceBackChange(it) },
                            onSaved = { if (nav.page == target) onPreviousPage() },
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
                            onExportReport = { onStartReportExport() },
                        )

                        SettingsPage.USAGE -> UsagePage(
                            stored = stored,
                            loadTotals = { repository.usageTotals() },
                            loadDaily = { repository.dailyUsage(it) },
                        )

                        SettingsPage.VOICE -> VoicePage(
                            enabled = stored.readAloudEnabled,
                            onToggle = { enabled ->
                                if (!enabled) speech.speaker.stop()
                                scope.launch { store.setReadAloudEnabled(enabled) }
                            },
                            holdToTalk = stored.holdToTalk,
                            onToggleHoldToTalk = { enabled ->
                                scope.launch { store.setHoldToTalk(enabled) }
                            },
                            onOpenVoice = { nav.open(SettingsPage.VOICE_API) },
                            selectedName = stored.ttsVoiceName,
                            voices = speech.voices,
                            officialVoices = speech.officialVoices,
                            previewing = speech.speaker.previewing,
                            previewingVoice = speech.speaker.previewingVoice,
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
                                speech.speaker.preview(Res.get(R.string.tts_voice_preview_text), voice?.name.orEmpty())
                            },
                            onPreview = { voice ->
                                feedback.clearSpeechError()
                                speech.speaker.preview(Res.get(R.string.tts_voice_preview_text), voice?.name.orEmpty())
                            },
                            onStopPreview = {
                                feedback.clearSpeechError()
                                speech.speaker.stop()
                            },
                        )

                        SettingsPage.VOICE_API -> VoiceApiPage(
                            stored = stored,
                            store = store,
                        )

                        SettingsPage.TRASH -> RecycleBinPages(
                            pager = checkNotNull(trashPager),
                            scrolls = trashScrolls,
                            topInset = 0.dp,
                            showTabs = true,
                            repository = repository,
                            onMessagesRestored = onMessagesRestored,
                            loadTrash = { repository.observeTrash() },
                            onRestore = { ids -> scope.launch { repository.restoreConversations(ids) } },
                            onPurge = { ids -> scope.launch { repository.deleteConversations(ids) } },
                        )
                    }

                    if (trashPager == null) Spacer(Modifier.height(32.dp))
                }
                }
                }
                }
                }
                }
}
