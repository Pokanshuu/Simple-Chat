package com.simplechat.app.ui

import androidx.activity.compose.BackHandler
import dev.simpleui.android.RevealSide
import dev.simpleui.android.RevealState
import dev.simpleui.android.rememberRevealState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import kotlin.math.roundToInt
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.ui.theme.floatingGlassBackground
import com.simplechat.app.ui.theme.floatingPanelSurface
import com.simplechat.app.ui.theme.sidebarBackground
import com.simplechat.app.ui.theme.LocalUiStyle
import com.simplechat.app.ui.theme.UiStylePreset
import com.simplechat.app.ui.theme.needsLiveSurface
import com.simplechat.app.ui.theme.rememberLiveBlurAvailable
import com.simplechat.app.ui.theme.rememberBackdropSource
import com.simplechat.app.ui.theme.recordBackdrop
import com.simplechat.app.ui.theme.LocalWallpaper
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.drawWallpaper
import com.simplechat.app.ui.theme.rememberWallpaperBitmap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.simplechat.app.App
import com.simplechat.app.R
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.ui.chat.ChatScreen
import com.simplechat.app.ui.chat.ChatViewModel
import com.simplechat.app.ui.common.AppConfirmDialog
import com.simplechat.app.ui.common.AppTextInputDialog
import com.simplechat.app.ui.common.MotionDurationMs
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.history.ConversationSearchPage
import com.simplechat.app.ui.history.HistoryDrawerContent
import com.simplechat.app.ui.favorites.FavoritesScreen
import com.simplechat.app.ui.favorites.FavoritesViewModel
import com.simplechat.app.ui.history.HistoryViewModel
import com.simplechat.app.ui.history.searchResultKey
import com.simplechat.app.ui.settings.SettingsScreen
import com.simplechat.app.ui.shell.ShellController
import com.simplechat.app.ui.shell.ShellRoute
import com.simplechat.app.ui.shell.ShellSettingsEntry as ShellSettings
import com.simplechat.app.ui.settings.toWallpaperState
import com.simplechat.app.ui.onboarding.OnboardingScreen
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.GlassForeground
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

/**
 * 顶层路由。
 *
 * 只有两个：对话页与设置页。**搜索不在其中** —— 它不是"另一个页面"，
 * 而是抽屉自己的一种状态（见 [RootScreen] 的 `searchMode`）。
 *
 * [depth] 用来判断转场方向：更深的一层从右侧进来、退出时原路返回。
 */
private enum class Route(val depth: Int) {
    CHAT(0),
    FAVORITES(1), SETTINGS(1), IMAGE_SETTINGS(1), API_SETTINGS(1),
}

/** 抽屉平时的宽度。 */
private const val DrawerWidthFraction = 0.78f
/** How far the covered chat page trails in the opposite direction during a
 *  route transition. The full-width page slides left while Settings/Favorites
 *  slides over it from the right, so closing the overlay visibly brings both
 *  layers back with relative momentum (and the overlay always covers the
 *  chat layer's vacated right edge). */
private const val PageParallaxShift = 0.10f
private const val WideChatMinWidthDp = 720
private val WideSidebarWidth = 256.dp

/**
 * 顶层路由与侧拉抽屉。
 *
 * 刻意**不引 Navigation 组件** —— 页面就两个，一个状态枚举足够。
 *
 * ### 搜索为什么不是一条路由
 *
 * 点搜索框时**抽屉不关**：同一个面板从 78% 撑到满屏，内容换成搜索页。
 * 全程只有**一个**运动。
 *
 * 先前是"关掉抽屉（往左跑）+ 切到搜索路由（从右边推入）" ——
 * 两个方向相反的运动同时发生，看着就是各走各的。
 * 而搜索本来就该是"把抽屉拉开看清楚"，不是"跳到另一个页面"：
 * 它的搜索框、它的列表，都在同一块面板上。
 */
@Composable
fun RootScreen(chat: ChatViewModel? = null, history: HistoryViewModel? = null) {
    val container = (LocalContext.current.applicationContext as App).container
    val onboarding by container.settingsStore.flow.collectAsStateWithLifecycle(initialValue = null)
    if (onboarding == null) return
    if (onboarding?.onboardingComplete == false) {
        OnboardingScreen(
            settingsStore = container.settingsStore,
            chatApi = container.chatApi,
            repository = container.chatRepository,
        )
        return
    }
    val chatViewModel: ChatViewModel = chat ?: viewModel(
        factory = ChatViewModel.factory(
            chatApi = container.chatApi,
            settingsStore = container.settingsStore,
            repository = container.chatRepository,
            openCodeSessionId = container.openCodeSessionId,
        ),
    )
    val historyViewModel: HistoryViewModel = history ?: viewModel(
        factory = HistoryViewModel.factory(container.chatRepository, container.settingsStore),
    )
    val favoritesViewModel: FavoritesViewModel = viewModel(
        factory = FavoritesViewModel.factory(container.chatRepository, container.settingsStore),
    )

    ChatRootContent(chatViewModel, historyViewModel, favoritesViewModel) { target, onBack ->
        SettingsScreen(onBack = onBack, startAtImageApi = target == SettingsEntry.IMAGE_API,
            startAtApiProfiles = target == SettingsEntry.API_PROFILES,
            onMessagesRestored = chatViewModel::refreshRestoredMessages)
    }
}

internal enum class SettingsEntry { ROOT, IMAGE_API, API_PROFILES }

/** Shared application shell after onboarding. Settings is a separate retained
 * route; the connection to its stores is supplied by the host. */
@Composable
internal fun ChatRootContent(
    chatViewModel: ChatViewModel,
    historyViewModel: HistoryViewModel,
    favoritesViewModel: FavoritesViewModel,
    settings: @Composable (SettingsEntry, onBack: () -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val conversations by historyViewModel.conversations.collectAsStateWithLifecycle()
    val searchPage by historyViewModel.searchPage.collectAsStateWithLifecycle()
    val reveal = rememberRevealState()
    val configuration = LocalConfiguration.current
    val wideChatLayout = configuration.screenWidthDp >= WideChatMinWidthDp &&
        (configuration.screenWidthDp > configuration.screenHeightDp || configuration.screenWidthDp >= 1000)
    // Navigation, search and dock state live in Rust (`chat-ui::shell`). Compose
    // only renders the returned snapshot and forwards intents; process/config
    // recreation round-trips through the Rust snapshot instead of duplicating
    // the state machine here.
    val shell = rememberSaveable(
        saver = Saver<ShellController, String>(
            save = { it.saveJson() },
            restore = { ShellController.restore(it) },
        ),
    ) { ShellController() }
    DisposableEffect(shell) { onDispose { shell.close() } }
    val shellState = shell.state
    val wideSidebarVisible = shellState.wideSidebarVisible
    val searchWasDocked = shellState.searchWasDocked
    androidx.compose.runtime.LaunchedEffect(wideChatLayout) {
        if (wideChatLayout && reveal.side == RevealSide.START) reveal.close()
    }

    val route = when (shellState.route) {
        ShellRoute.Chat -> Route.CHAT
        ShellRoute.Favorites -> Route.FAVORITES
        ShellRoute.Settings -> Route.SETTINGS
        ShellRoute.ImageSettings -> Route.IMAGE_SETTINGS
        ShellRoute.ApiSettings -> Route.API_SETTINGS
    }
    val searchMode = shellState.searchMode
    val pinnedGroupExpanded = shellState.pinnedGroupExpanded
    val readingSearchResult = shellState.readingSearchResult
    val selectedSearchResultKey = shellState.selectedSearchResultKey
    val searchListState = rememberLazyListState()

    /*
     * 历史抽屉的弹窗目标（重命名 / 单删确认 / 批量删除确认）归 Rust
     * `chat_ui::history_overlays` 所有（第 15 个有状态 UI 注册表）。Compose
     * 只把 controller 快照里的会话 id 解析成当前列表里的 ConversationEntity。
     */
    val historyOverlay = remember { HistoryOverlayController() }
    DisposableEffect(historyOverlay) { onDispose { historyOverlay.close() } }
    val renameTarget = historyOverlay.renameConversationId?.let { id -> conversations.firstOrNull { it.id == id } }
    val deleteTarget = historyOverlay.deleteConversationId?.let { id -> conversations.firstOrNull { it.id == id } }
    val confirmBatchDelete = historyOverlay.confirmBatchDelete
    androidx.compose.runtime.LaunchedEffect(historyOverlay.active, conversations) {
        val targetId = historyOverlay.active?.conversationId ?: return@LaunchedEffect
        if (conversations.none { it.id == targetId }) historyOverlay.dismiss()
    }

    // 首次进入播种内置预设
    androidx.compose.runtime.LaunchedEffect(historyViewModel) { historyViewModel.seedPresets() }

    /** 关抽屉时顺带退出多选，避免下次打开还停在选择态。 */
    fun closeDrawer() {
        historyViewModel.exitSelection()
        if (reveal.side == RevealSide.START) reveal.close()
    }

    /*
     * 返回键。优先级**从低到高**书写 ——
     * `OnBackPressedDispatcher` 是后添加的先响应，所以写在最后的优先级最高。
     *
     *   ① 设置页 → 回对话页
     *   ② 抽屉打开 → 关抽屉
     *   ③ 搜索态 → 退出搜索（抽屉保持打开）
     */

    BackHandler(enabled = route != Route.CHAT) {
        historyViewModel.updateQuery("")
        shell.backToChat()
    }

    fun exitSearch() {
        historyViewModel.updateQuery("")
        shell.exitSearch()
    }

    BackHandler(enabled = route == Route.FAVORITES) {
        historyViewModel.updateQuery("")
        shell.backToChat()
    }
    BackHandler(enabled = wideChatLayout && route == Route.CHAT && wideSidebarVisible && historyViewModel.selectionMode) {
        historyViewModel.exitSelection()
    }
    /*
     * 抽屉状态（reveal.side / reveal.target）只在独立的窄 composable 里读取：
     * RootScreen 自身与 ChatScreen 的重组范围因此不再随抽屉开合的每一帧/状态点
     * 整页重组；搜索 autoFocus 仍在 searchUi 自己的重组范围里读 reveal.target。
     */
    RootRevealNavigation(
        reveal = reveal,
        wideChatLayout = wideChatLayout,
        route = route,
        readingSearchResult = readingSearchResult,
        searchMode = searchMode,
        wideSidebarVisible = wideSidebarVisible,
        searchWasDocked = searchWasDocked,
        selectionMode = historyViewModel.selectionMode,
        onExitSearch = { exitSearch() },
        onCloseDrawer = { closeDrawer() },
        onExitSelection = { historyViewModel.exitSelection() },
    )

    // Narrow drawer search content. The wide dock still uses SearchContent
    // above with its own wallpaper-slice source.
    val searchUi: @Composable () -> Unit = {
        val displayedPage = searchPage
        ConversationSearchPage(
            hits = displayedPage.hits,
            isLoading = displayedPage.isLoading,
            failed = displayedPage.failed,
            hasMore = displayedPage.hasMore,
            onLoadMore = historyViewModel::loadMoreSearchResults,
            listState = searchListState,
            autoFocus = !readingSearchResult && reveal.target == RevealSide.START,
            selectedResultKey = selectedSearchResultKey,
            query = displayedPage.query,
            onQueryChange = { shell.clearSelectedSearchResult(); historyViewModel.updateQuery(it) },
            onBack = { exitSearch() },
            onClick = { hit ->
                if (!shell.state.openingSearchResult && displayedPage.query == historyViewModel.query) {
                    shell.selectSearchResult(hit.searchResultKey)
                    shell.beginOpenSearchResult()
                    historyViewModel.exitSelection()
                    scope.launch {
                        try {
                            reveal.close()
                            chatViewModel.openConversation(hit.conversation.id, hit.messageId, displayedPage.query.trim(), hit.reasoningMatch)
                        } finally {
                            shell.finishOpenSearchResult()
                        }
                    }
                }
            },
            onRename = { historyOverlay.openRename(it.id) },
            onTogglePin = historyViewModel::togglePin,
            onDelete = { historyOverlay.openDelete(it.id) },
        )
    }

    // Narrow drawers keep one material plate inside HistoryDrawerContent and
    // crossfade only the content. Wide docks keep their own wallpaper-slice
    // source and render the search branch above without sharing a scene.
    val drawerSearch: @Composable () -> Unit = { searchUi() }
    val drawer: @Composable (Boolean, @Composable BoxScope.() -> Unit) -> Unit = { docked, backdrop ->
        HistoryDrawerContent(
            backdrop = backdrop,
            showingSearch = !docked && searchMode,
            search = if (docked) null else drawerSearch,
            conversations = conversations,
            currentConversationId = chatViewModel.currentConversationId,
            selectionMode = historyViewModel.selectionMode,
            selectedIds = historyViewModel.selectedIds.toList(),
            pinnedGroupExpanded = pinnedGroupExpanded,
            onTogglePinnedGroup = { shell.togglePinnedGroup() },
            onSearchClick = { shell.openSearch(docked) },
            onClick = { conversation ->
                if (!docked) closeDrawer()
                else if (searchMode) exitSearch()
                chatViewModel.openConversation(conversation.id)
            },
            onEnterSelection = { historyViewModel.enterSelection(it.id) },
            onToggleSelection = historyViewModel::toggleSelection,
            onRename = { historyOverlay.openRename(it.id) },
            onTogglePin = historyViewModel::togglePin,
            onDelete = { historyOverlay.openDelete(it.id) },
            onExitSelection = historyViewModel::exitSelection,
            onPinSelected = historyViewModel::pinSelected,
            onDeleteSelected = { historyOverlay.openBatchDelete() },
            onManageSelection = { historyViewModel.enterSelection() },
            onNewConversation = {
                if (!docked) closeDrawer()
                exitSearch()
                chatViewModel.newConversation()
            },
            onOpenFavorites = {
                if (!docked) {
                    historyViewModel.exitSelection()
                    reveal.reset()
                }
                historyViewModel.updateQuery("")
                shell.openFavorites()
            },
            onOpenSettings = {
                historyViewModel.exitSelection()
                reveal.reset()
                historyViewModel.updateQuery("")
                shell.openSettings()
            },
        )
    }

    // ── 抽屉：搜索时把面板从 78% 撑满 ──────────────────────
    val sheetFraction = animateFloatAsState(
        targetValue = if (searchMode) 1f else DrawerWidthFraction,
        animationSpec = tween(MotionDurationMs, easing = MotionEasing),
        label = "sheetFraction",
    )
    // 宽屏常驻侧栏和聊天区共用一张壁纸：两个宽度决定各自画哪一段（见下方 drawWallpaper）。
    var rowWidth by remember { mutableIntStateOf(0) }
    var chatWidth by remember { mutableIntStateOf(0) }
    /*
     * 宽屏下 Row 会被左右安全区各缩进一段（见下面的 windowInsetsPadding），
     * 侧栏的绘制原点因此不在窗口最左边。壁纸要按**整个窗口**适配，这里先把这两段量出来。
     */
    val safeInsetsApplied = configuration.screenWidthDp >= 600
    val horizontalSafeInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    val leftSafeInset = if (safeInsetsApplied) {
        horizontalSafeInsets.getLeft(LocalDensity.current, LocalLayoutDirection.current)
    } else 0
    val rightSafeInset = if (safeInsetsApplied) {
        horizontalSafeInsets.getRight(LocalDensity.current, LocalLayoutDirection.current)
    } else 0
    val liquid = LocalUiStyle.current == UiStylePreset.LIQUID
    val navigationDirection = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val liveBlur = rememberLiveBlurAvailable()
    val sidebarBlur = needsLiveSurface(InterfaceControl.SIDEBAR) && liveBlur

    /*
     * Pages are retained after their first composition. The old AnimatedContent
     * disposed ChatScreen on every route change: returning from Settings rebuilt
     * the entire chat page, all lens scenes and both reveal underlays, producing
     * 300–500ms DRAW frames. Here only layer transforms animate; Chat stays
     * composed, and the Settings/Favorites layers are warmed while the chat is
     * idle so the first open is not a cold composition either.
     */
    val overlayProgress = remember { Animatable(if (route != Route.CHAT) 1f else 0f) }
    /*
     * 顶层页面层的显示/挂载生命周期归 Rust `chat_ui::page_layers` 所有（第 25 个
     * 有状态 UI 注册表）：overlayShowing / overlayIsFavorites / settingsMounted /
     * favoritesMounted。Compose 只保留覆盖层动画、层级/位移、页面状态保存与延迟预热。
     * derivedStateOf 让长寿命预热 effect 读取实时值。
     */
    val pageLayers = remember { RootPageLayersController(shellState.route) }
    DisposableEffect(pageLayers) { onDispose { pageLayers.close() } }
    val overlayShowing by remember(pageLayers) { derivedStateOf { pageLayers.overlayShowing } }
    val overlayIsFavorites by remember(pageLayers) { derivedStateOf { pageLayers.overlayIsFavorites } }
    val settingsMounted by remember(pageLayers) { derivedStateOf { pageLayers.settingsMounted } }
    val favoritesMounted by remember(pageLayers) { derivedStateOf { pageLayers.favoritesMounted } }
    androidx.compose.runtime.LaunchedEffect(route) {
        if (route != Route.CHAT) {
            pageLayers.openOverlay(shellState.route)
            overlayProgress.animateTo(1f, tween(MotionDurationMs, easing = MotionEasing))
        } else if (overlayShowing) {
            overlayProgress.animateTo(0f, tween(MotionDurationMs, easing = MotionEasing))
            pageLayers.closeOverlay()
        }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        // Compose the expensive Settings tree once the first chat frame has
        // settled. It is hidden behind the chat and removed from semantics, so
        // this is invisible work; opening Settings later only moves a layer.
        delay(350)
        if (route == Route.CHAT && !overlayShowing) {
            pageLayers.warmSettings()
            delay(120)
            pageLayers.warmFavorites()
        }
    }
    val pageStates = rememberSaveableStateHolder()
    val direction = navigationDirection.toFloat()
    val parallaxWidthPx = with(LocalDensity.current) { configuration.screenWidthDp.dp.toPx() }
    val settingsActive = overlayShowing && !overlayIsFavorites
    val favoritesActive = overlayShowing && overlayIsFavorites
    val chatLayer = if (overlayShowing) {
        // The covered chat page trails slightly in the opposite direction so
        // opening/closing Settings or Favorites reads as a parallax transition
        // rather than a flat cover. Keep this a pure graphicsLayer transform:
        // the scrim lives in a separate sibling below, so animated progress
        // never invalidates (and re-records) the heavy chat content.
        // Layout placement, not graphicsLayer: moving the full chat page must
        // not promote the whole Compose tree to a second full-screen GPU
        // texture. Modifier.offset reads progress in placement, so the parent
        // display list simply draws the existing chat content at the trailing
        // position; the overlay stays the only animated GPU layer.
        if (liquid) {
            // Liquid route transitions stay at ~11ms p50 with zero >50ms frames
            // when the sampled chat tree is NOT moved; translating it (either
            // by placement or graphicsLayer) costs 80-93ms p50 on-device.
            // Keep the depth cue to the sliding overlay + scrim for Liquid;
            // Simple keeps the full trailing chat parallax below.
            Modifier.zIndex(1f).semantics { hideFromAccessibility() }
        } else {
            Modifier.zIndex(1f).offset {
                IntOffset((-parallaxWidthPx * PageParallaxShift * overlayProgress.value * direction).roundToInt(), 0)
            }.semantics { hideFromAccessibility() }
        }
    } else {
        Modifier.zIndex(2f)
    }
    fun overlayLayer(active: Boolean): Modifier = Modifier.fillMaxSize().then(
        if (active) {
            Modifier.zIndex(2f).graphicsLayer {
                translationX = size.width * (1f - overlayProgress.value) * direction
            }
        } else {
            Modifier.zIndex(0f).graphicsLayer { alpha = 0f }.semantics { hideFromAccessibility() }
        },
    )

    Box(modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().then(chatLayer).background(LocalChatColors.current.pageBackground)) {
            pageStates.SaveableStateProvider(Route.CHAT) {
                Row(
                            modifier = Modifier.fillMaxSize()
                                .onSizeChanged { rowWidth = it.width }
                                .background(LocalChatColors.current.pageBackground).then(
                                if (configuration.screenWidthDp >= 600) Modifier.windowInsetsPadding(
                                    WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
                                ) else Modifier
                            ),
                        ) {
                            AnimatedVisibility(
                                visible = wideChatLayout && (wideSidebarVisible || searchWasDocked),
                                enter = expandHorizontally(tween(MotionDurationMs, easing = MotionEasing), Alignment.Start) + fadeIn(),
                                exit = shrinkHorizontally(tween(MotionDurationMs, easing = MotionEasing), Alignment.Start) + fadeOut(),
                            ) {
                                Box(Modifier.width(WideSidebarWidth).fillMaxHeight()) {
                                    /*
                                     * 宽屏常驻侧栏也要玻璃化：竖屏抽屉走的是
                                     * ModalDrawerSheet 的容器色，宽屏走的是这一个 Box ——
                                     * 两条路径不接同一个 alpha 的话，平板/横屏用户就会
                                     * 看到"聊天区透明、侧栏死白"。
                                     */
                                    val colors = LocalChatColors.current
                                    // 会话自定义壁纸优先 —— 否则宽屏侧栏会一直显示全局壁纸，
                                    // 和右边聊天区（可能挂了会话壁纸）对不上。
                                    val conversationWallpaper = chatViewModel.currentConversationId?.let { id ->
                                        remember(chatViewModel, id) {
                                            chatViewModel.observeConversationWallpaper(id)
                                        }.collectAsStateWithLifecycle(initialValue = null).value
                                    }
                                    val wallpaper = conversationWallpaper?.toWallpaperState(LocalContext.current)
                                        ?: LocalWallpaper.current
                                    val bitmap = rememberWallpaperBitmap(wallpaper)
                                    // Liquid keeps a scene source for the permanent SEARCH glass even
                                    // when the user disables the drawer's own acrylic/opacity effect.
                                    val source = rememberBackdropSource(if (liquid) liveBlur else sidebarBlur && bitmap != null)
                                    // Draw over the filled sidebar, not as a translucent strip above the window.
                                    Box(Modifier.fillMaxSize().clip(androidx.compose.ui.graphics.RectangleShape).drawWithContent {
                                        drawContent()
                                        val thickness = 1f
                                        val edge = if (layoutDirection == LayoutDirection.Ltr) size.width - thickness else 0f
                                        drawRect(colors.divider, topLeft = Offset(edge, 0f), size = Size(thickness, size.height))
                                    }) {
                                        Box(Modifier.matchParentSize().recordBackdrop(source).drawBehind {
                                            drawRect(colors.pageBackground)
                                            /*
                                             * 侧栏和聊天区画的是**同一张**壁纸：按整窗宽度适配，
                                             * 各自只取自己那一段。各画各的（按自己宽度重新适配）
                                             * 会让窄侧栏把整张图再缩放一遍 —— 接缝处就是两段错开的画面。
                                             */
                                            val frameWidth = if (rowWidth > 0) rowWidth.toFloat() else size.width
                                            bitmap?.let {
                                                clipRect {
                                                    translate(-leftSafeInset.toFloat(), 0f) {
                                                        drawWallpaper(
                                                            it,
                                                            wallpaper,
                                                            colors.pageBackground,
                                                            area = Size(frameWidth, size.height),
                                                        )
                                                    }
                                                }
                                            }
                                        })
                                        Box(Modifier.fillMaxSize()) {
                                        GlassForeground(InterfaceControl.SIDEBAR) {
                                        if (searchMode) {
                                            val searchBase = rememberBackdropSource(liquid && liveBlur)
                                            Box(Modifier.matchParentSize().recordBackdrop(searchBase)
                                                .floatingGlassBackground(colors.sidebarBackground, InterfaceControl.SIDEBAR, source = source))
                                            CompositionLocalProvider(LocalBackdropSource provides (searchBase ?: source)) {
                                                SearchContent(
                                                    searchPage = searchPage,
                                                    listState = searchListState,
                                                    autoFocus = true,
                                                    selectedSearchResultKey = selectedSearchResultKey,
                                                    historyViewModel = historyViewModel,
                                                    onBack = { exitSearch() },
                                                    onOpenSearchResult = { hit, keyword ->
                                                        if (!shell.state.openingSearchResult) {
                                                            shell.selectSearchResult(hit.searchResultKey)
                                                            shell.beginOpenSearchResult()
                                                            scope.launch {
                                                                try {
                                                                    chatViewModel.openConversation(hit.conversation.id, hit.messageId, keyword, hit.reasoningMatch)
                                                                    if (!shell.state.searchWasDocked) exitSearch()
                                                                } finally { shell.finishOpenSearchResult() }
                                                            }
                                                        }
                                                    },
                                                    onRename = { historyOverlay.openRename(it.id) },
                                                    onTogglePin = historyViewModel::togglePin,
                                                    onDelete = { historyOverlay.openDelete(it.id) },
                                                )
                                            }
                                        } else CompositionLocalProvider(LocalBackdropSource provides source) {
                                            drawer(true) {
                                                Box(Modifier.matchParentSize().floatingGlassBackground(colors.sidebarBackground, InterfaceControl.SIDEBAR, source = source))
                                            }
                                        }
                                        }
                                        }
                                    }
                                }
                            }
                            Box(
                                Modifier.weight(1f).fillMaxHeight().onSizeChanged { chatWidth = it.width },
                                contentAlignment = Alignment.TopCenter,
                            ) {
                                ChatScreen(
                                    vm = chatViewModel,
                                    onOpenDrawer = {
                                        if (wideChatLayout) {
                                            if (wideSidebarVisible) historyViewModel.exitSelection()
                                            shell.toggleWideSidebar()
                                        } else reveal.open(RevealSide.START)
                                    },
                                    reveal = reveal,
                                    historyFraction = { sheetFraction.value },
                                    historyUnderlay = if (wideChatLayout) null else ({
                                        val colors = LocalChatColors.current
                                        val surface = floatingPanelSurface(InterfaceControl.SIDEBAR)
                                        val conversationWallpaper = chatViewModel.currentConversationId?.let { id ->
                                            remember(chatViewModel, id) { chatViewModel.observeConversationWallpaper(id) }
                                                .collectAsStateWithLifecycle(initialValue = null).value
                                        }
                                        val wallpaper = conversationWallpaper?.toWallpaperState(LocalContext.current) ?: LocalWallpaper.current
                                        val bitmap = rememberWallpaperBitmap(wallpaper)
                                        val source = rememberBackdropSource(if (liquid) liveBlur else sidebarBlur && bitmap != null)
                                        Box(Modifier.fillMaxSize()) {
                                            Box(Modifier.matchParentSize().recordBackdrop(source).drawBehind {
                                                drawRect(colors.pageBackground)
                                                bitmap?.let { drawWallpaper(it, wallpaper, colors.pageBackground) }
                                            })
                                            Box(Modifier.fillMaxSize()) {
                                                GlassForeground(InterfaceControl.SIDEBAR, surface) {
                                                    CompositionLocalProvider(LocalBackdropSource provides source) {
                                                        drawer(false) {
                                                            Box(Modifier.matchParentSize().floatingGlassBackground(colors.sidebarBackground, InterfaceControl.SIDEBAR, surface, source))
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }),
                                    onConfigureApi = { shell.openSettings(ShellSettings.ApiProfiles) },
                                    onConfigureImageApi = { shell.openSettings(ShellSettings.ImageApi) },
                                    onNewConversation = {
                                        exitSearch()
                                        chatViewModel.newConversation()
                                    },
                                    constrainContentWidth = configuration.screenWidthDp >= 600,
                                    // 宽屏：壁纸按整个窗口适配，聊天区只画自己那一段（右侧安全区也已扣掉）。
                                    wallpaperFrameWidthPx = if (wideChatLayout) rowWidth else 0,
                                    wallpaperFrameLeftPx = if (wideChatLayout) {
                                        (rowWidth - rightSafeInset - chatWidth).coerceAtLeast(0)
                                    } else 0,
                                )
                            }
                        }
            }
        }

        if (overlayShowing) {
            // Dim the trailing chat page without merging the animated scrim
            // into the chat graphics layer (which would force a full chat
            // re-record on every transition frame). Sits between chat and the
            // incoming/outgoing Settings/Favorites layer by zIndex.
            Box(
                Modifier.matchParentSize().zIndex(1.5f).drawBehind {
                    val progress = overlayProgress.value
                    if (progress > 0f) drawRect(Color.Black.copy(alpha = .34f * progress))
                },
            )
        }

        if (settingsMounted) {
            Box(overlayLayer(settingsActive).background(LocalChatColors.current.pageBackground)) {
                pageStates.SaveableStateProvider(Route.SETTINGS) {
                    settings(
                        when (shellState.settingsEntry) {
                            ShellSettings.ImageApi -> SettingsEntry.IMAGE_API
                            ShellSettings.ApiProfiles -> SettingsEntry.API_PROFILES
                            ShellSettings.Root -> SettingsEntry.ROOT
                        },
                        { historyViewModel.updateQuery(""); shell.backToChat() },
                    )
                }
            }
        }

        if (favoritesMounted) {
            Box(overlayLayer(favoritesActive).background(LocalChatColors.current.pageBackground)) {
                pageStates.SaveableStateProvider(Route.FAVORITES) {
                    FavoritesScreen(
                        vm = favoritesViewModel,
                        onBack = { historyViewModel.updateQuery(""); shell.backToChat() },
                        onOpen = { favorite ->
                            // 原消息被删（或会话没了）时只提示，不要跳到一个陌生的新对话
                            chatViewModel.canJumpToFavorite(favorite.conversationId, favorite.messageId) { reachable ->
                                if (reachable) {
                                    historyViewModel.updateQuery("")
                                    shell.backToChat()
                                    chatViewModel.openConversation(favorite.conversationId, favorite.messageId)
                                } else {
                                    Toast.makeText(
                                        context,
                                        R.string.favorites_message_deleted,
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    // ── 弹窗 ─────────────────────────────────────────────

    renameTarget?.let { target ->
        AppTextInputDialog(
            title = stringResource(R.string.hist_rename_title),
            initial = target.title,
            onDismiss = { historyOverlay.dismiss() },
            onConfirm = { value ->
                historyViewModel.rename(target.id, value)
                historyOverlay.dismiss()
            },
        )
    }

    deleteTarget?.let { target ->
        AppConfirmDialog(
            title = stringResource(R.string.hist_delete_title),
            message = stringResource(R.string.hist_delete_body),
            confirmText = stringResource(R.string.hist_delete_confirm),
            // 移到回收站可撤销，不用危险红（§7.1：红色只给不可逆操作）
            destructive = false,
            onDismiss = { historyOverlay.dismiss() },
            onConfirm = {
                // 删的正是当前正在看的会话 → 立刻回到空态，
                // 否则对话页还挂着一个已经不存在的会话
                if (chatViewModel.currentConversationId == target.id) {
                    chatViewModel.newConversation()
                }
                historyViewModel.delete(target.id)
                historyOverlay.dismiss()
            },
        )
    }

    if (confirmBatchDelete) {
        val count = historyViewModel.selectedIds.size
        AppConfirmDialog(
            title = stringResource(R.string.hist_delete_selected_title, count),
            message = stringResource(R.string.hist_delete_selected_body),
            confirmText = stringResource(R.string.action_delete),
            // 移到回收站可撤销，不用危险红（§7.1：红色只给不可逆操作）
            destructive = false,
            onDismiss = { historyOverlay.dismiss() },
            onConfirm = {
                // 当前会话也在被删之列 → 同样立刻回空态
                if (chatViewModel.currentConversationId in historyViewModel.selectedIds) {
                    chatViewModel.newConversation()
                }
                historyViewModel.deleteSelected()
                historyOverlay.dismiss()
            },
        )
    }
}

/**
 * 抽屉/搜索导航的返回处理与退出选择 effect。
 *
 * 单独成一个小重组范围：`reveal.side` / `reveal.target` 是 Compose 状态，
 * 若在 [ChatRootContent] 顶层读取，抽屉开始拖动、松手、回弹结束都会让包含
 * 会话页、历史抽屉、收藏页的整个 RootScreen 重组（shellPerf 里
 * history_swipe_close 的 ANIMATION 峰值即来自此）。这里只重跑几条返回键
 * 与一个 LaunchedEffect，RootScreen 主体保持跳过。
 */
@Composable
private fun RootRevealNavigation(
    reveal: RevealState,
    wideChatLayout: Boolean,
    route: Route,
    readingSearchResult: Boolean,
    searchMode: Boolean,
    wideSidebarVisible: Boolean,
    searchWasDocked: Boolean,
    selectionMode: Boolean,
    onExitSearch: () -> Unit,
    onCloseDrawer: () -> Unit,
    onExitSelection: () -> Unit,
) {
    BackHandler(enabled = !wideChatLayout && route == Route.CHAT && readingSearchResult && reveal.side == null) {
        reveal.open(RevealSide.START)
    }
    BackHandler(enabled = !wideChatLayout && reveal.side == RevealSide.START) {
        if (selectionMode) onExitSelection() else onCloseDrawer()
    }
    androidx.compose.runtime.LaunchedEffect(reveal.side) {
        if (reveal.side != RevealSide.START && !wideChatLayout) onExitSelection()
    }
    BackHandler(enabled = route == Route.CHAT && searchMode &&
        (if (wideChatLayout) (wideSidebarVisible || searchWasDocked) else (reveal.target == RevealSide.START))) {
        onExitSearch()
    }
}
