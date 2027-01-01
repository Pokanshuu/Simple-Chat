package com.simplechat.app.ui

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import com.simplechat.app.ui.chat.RevealSide
import com.simplechat.app.ui.chat.rememberRevealState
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
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import kotlin.math.roundToInt
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.ui.theme.floatingGlassBackground
import com.simplechat.app.ui.theme.floatingPanelSurface
import com.simplechat.app.ui.theme.sidebarFooterAcrylicActive
import com.simplechat.app.ui.theme.sidebarBackground
import com.simplechat.app.ui.theme.needsLiveSurface
import com.simplechat.app.ui.theme.rememberLiveBlurAvailable
import com.simplechat.app.ui.theme.LocalWallpaper
import com.simplechat.app.ui.theme.LocalFloatingGlass
import com.simplechat.app.ui.theme.drawWallpaper
import com.simplechat.app.ui.theme.drawWallpaperImage
import com.simplechat.app.ui.theme.rememberWallpaperBitmap
import com.simplechat.app.ui.theme.staticSidebarWallpaperBlur
import com.simplechat.app.ui.theme.WallpaperImage
import com.simplechat.app.ui.theme.WallpaperState
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import android.graphics.RectF
import android.widget.Toast
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.simplechat.app.App
import com.simplechat.app.R
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.ui.chat.ChatScreen
import com.simplechat.app.ui.chat.ChatViewModel
import com.simplechat.app.ui.chat.RevealUnderlayOverhang
import com.simplechat.app.ui.common.MotionDurationMs
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.history.ConversationSearchPage
import com.simplechat.app.ui.history.FooterActionSize
import com.simplechat.app.ui.history.FooterGap
import com.simplechat.app.ui.history.HistoryDrawerContent
import com.simplechat.app.ui.history.LocalDrawerFooterBlurActive
import com.simplechat.app.ui.favorites.FavoritesScreen
import com.simplechat.app.ui.favorites.FavoritesViewModel
import com.simplechat.app.ui.history.HistoryViewModel
import com.simplechat.app.ui.history.searchResultKey
import com.simplechat.app.ui.settings.LocalSettingsOverlayActive
import com.simplechat.app.ui.settings.SettingsLayoutMode
import com.simplechat.app.ui.settings.SettingsScreen
import com.simplechat.app.ui.settings.settingsFloatingScrimAlpha
import com.simplechat.app.ui.settings.settingsLayoutMode
import com.simplechat.app.ui.shell.ShellController
import com.simplechat.app.ui.shell.ShellRoute
import com.simplechat.app.ui.shell.ShellSettingsEntry as ShellSettings
import com.simplechat.app.ui.settings.toWallpaperState
import com.simplechat.app.ui.onboarding.OnboardingScreen
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import com.simplechat.app.ui.theme.GlassForeground
import com.simplechat.app.ui.theme.ReassertSystemBarAppearance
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
internal enum class Route(val depth: Int) {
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
    /*
     * 设置页的呈现级别与 SettingsScreen 使用同一纯函数、同一组配置字段：
     * 手机 <600dp（或最短边 <480dp 的横屏手机/极矮分屏）保持现状全屏；
     * 600dp+ 走居中悬浮面板（600–839 单栏、≥840 双栏）。
     */
    val settingsMode = remember(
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
    val tabletSettings = settingsMode != SettingsLayoutMode.COMPACT
    val wideChatLayout = configuration.screenWidthDp >= WideChatMinWidthDp &&
        (configuration.screenWidthDp > configuration.screenHeightDp || configuration.screenWidthDp >= 1000)
    // Navigation, search and dock state live in the Kotlin `ShellController`
    // (state machine in `ui/shell/ShellStateMachine.kt`). Compose only renders
    // its snapshot and forwards intents; process/config recreation round-trips
    // through `saveJson`/`restore`.
    val shell = rememberSaveable(
        saver = Saver<ShellController, String>(
            save = { it.saveJson() },
            restore = { ShellController.restore(it) },
        ),
    ) { ShellController() }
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
    /*
     * 路由 / 平板浮层形态切换时再校一次系统栏透明：浮层常驻挂载、只改 alpha，
     * 不一定会触发 insets / resume / 重组里的系统栏重施（见 SystemBars.kt）。
     * LaunchedEffect 只在 key 真正变化时跑一次，不随聊天流式更新每帧调用。
     */
    ReassertSystemBarAppearance(key = route to settingsMode)
    val searchMode = shellState.searchMode
    val pinnedGroupExpanded = shellState.pinnedGroupExpanded
    val readingSearchResult = shellState.readingSearchResult
    val selectedSearchResultKey = shellState.selectedSearchResultKey
    val searchListState = rememberLazyListState()

    /*
     * 历史抽屉的弹窗目标（重命名 / 单删确认 / 批量删除确认）由 Kotlin
     * `HistoryOverlayController` 持有（状态机在 `HistoryOverlayController.kt`）。
     * Compose 只把 controller 快照里的会话 id 解析成当前列表里的 ConversationEntity。
     */
    val historyOverlay = rememberSaveable(saver = HistoryOverlayController.saver) { HistoryOverlayController() }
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
            onDuplicate = { historyViewModel.duplicate(it.id) },
            onExitSelection = historyViewModel::exitSelection,
            onPinSelected = historyViewModel::pinSelected,
            onDeleteSelected = { historyOverlay.openBatchDelete() },
            onManageSelection = { historyViewModel.enterSelection() },
            // 宽屏常驻侧栏不再重复放「新对话」：顶栏已有唯一入口。
            // 平板（宽 ≥600dp，含竖屏抽屉模式）侧栏不再重复「新对话」：顶栏已有唯一入口。
            showNewConversation = !docked && configuration.screenWidthDp < 600,
            // 平板/宽屏抽屉（常驻侧栏或平板竖屏抽屉）底栏渐隐改为内容 alpha 蒙版：
            // 行自己淡出、露出背后壁纸/玻璃，不再在壁纸上压一条 card 色白带；手机窄抽屉保持原 card 渐变。
            maskFooterContent = docked || configuration.screenWidthDp >= 600,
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
     * 顶层页面层的显示/挂载生命周期由 Kotlin `RootPageLayersController` 持有（状态机在
     * `RootPageLayersController.kt`）：overlayShowing / overlayIsFavorites / settingsMounted /
     * favoritesMounted。Compose 只保留覆盖层动画、层级/位移、页面状态保存与延迟预热。
     * derivedStateOf 让长寿命预热 effect 读取实时值。
     */
    val pageLayers = rememberSaveable(saver = RootPageLayersController.saver) {
        RootPageLayersController(shellState.route)
    }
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
    // 设置路由是否真的“已打开”：关闭动画一开始 route 就离开设置路由，设置层随即淡出；
    // 比起等 overlayShowing 落到 false，用 route 判断更早，下一次打开必定触发默认页重置。
    val settingsOpen = route == Route.SETTINGS || route == Route.IMAGE_SETTINGS || route == Route.API_SETTINGS
    /*
     * 平板/宽屏设置浮层：
     * - 不改聊天层的位置（parallax = 0），聊天页与宽屏常驻侧栏原位保留，
     *   壁纸在整块背景上连续可见；只由整屏 scrim 统一压暗（含侧栏），不铺不透明底。
     * - 手机全屏设置与收藏页仍走原视差 + 整页过渡，不受影响。
     */
    val floatingSettingsActive = settingsActive && tabletSettings
    val chatParallaxShift = if (floatingSettingsActive) 0f else PageParallaxShift
    val overlayScrimAlpha = if (floatingSettingsActive) {
        settingsFloatingScrimAlpha(LocalIsDarkTheme.current)
    } else {
        0.34f
    }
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
        Modifier.zIndex(1f).offset {
            IntOffset((-parallaxWidthPx * chatParallaxShift * overlayProgress.value * direction).roundToInt(), 0)
        }.semantics { hideFromAccessibility() }
    } else {
        Modifier.zIndex(2f)
    }
    /*
     * 全屏页层（手机设置 / 收藏）：沿用从右侧滑入的平移过渡。
     * 平板设置浮层：[floating] = true 时只做整层淡入淡出——面板居中、背景原地压暗，
     * 不再把整层从屏幕外推进来；手机与收藏页的过渡完全不变。
     */
    fun overlayLayer(active: Boolean, floating: Boolean = false): Modifier = Modifier.fillMaxSize().then(
        if (active) {
            if (floating) {
                Modifier.zIndex(2f).graphicsLayer { alpha = overlayProgress.value }
            } else {
                Modifier.zIndex(2f).graphicsLayer {
                    translationX = size.width * (1f - overlayProgress.value) * direction
                }
            }
        } else {
            Modifier.zIndex(0f).graphicsLayer { alpha = 0f }.semantics { hideFromAccessibility() }
        },
    )

    /*
     * START reveal shares one drawer surface layer across the whole chat width:
     * the underlay (drawer content at the drawer fraction) and a full-screen
     * backdrop (base colour + wallpaper + footer fade). The backdrop sits behind
     * the underlay and the resized page, so the system-bar bands and overscroll
     * gaps show the same surface instead of the root backdrop colour (fixes the
     * x≈920 seam at the bottom of the left drawer). Wide layout has a persistent
     * sidebar and no START reveal, so nothing is built there.
     */
    val historyRevealLayers = if (wideChatLayout) null else rememberHistoryRevealLayers(
        chatViewModel = chatViewModel,
        historyViewModel = historyViewModel,
        searchMode = searchMode,
        sidebarBlur = sidebarBlur,
        configuration = configuration,
        drawerFraction = { sheetFraction.value },
        drawerVisible = { reveal.side == RevealSide.START },
        drawer = drawer,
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
                                RootWideSidebarContent(
                                    chatViewModel = chatViewModel,
                                    historyViewModel = historyViewModel,
                                    shell = shell,
                                    searchMode = searchMode,
                                    searchPage = searchPage,
                                    searchListState = searchListState,
                                    selectedSearchResultKey = selectedSearchResultKey,
                                    historyOverlay = historyOverlay,
                                    sidebarBlur = sidebarBlur,
                                    rowWidth = rowWidth,
                                    leftSafeInset = leftSafeInset,
                                    scope = scope,
                                    exitSearch = { exitSearch() },
                                    drawer = drawer,
                                )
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
                                    historyUnderlay = historyRevealLayers?.underlay,
                                    historyBackdrop = historyRevealLayers?.backdrop,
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
                    if (progress > 0f) drawRect(Color.Black.copy(alpha = overlayScrimAlpha * progress))
                },
            )
        }

        if (settingsMounted) {
            /*
             * 手机：保持整页不透明底 + 右滑入场（原路径）。
             * 平板浮层：设置层本身透明、且只做淡入淡出；聊天页与宽屏常驻侧栏原位留在
             * 背后（不做视差位移），壁纸连续可见，整屏压暗由上面的 scrim 统一负责。
             * 只有面板内部使用主题表面色（settingsBackground / 左栏 card）。
             */
            val settingsLayer = overlayLayer(settingsActive, floating = tabletSettings)
            Box(
                if (tabletSettings) {
                    settingsLayer
                } else {
                    settingsLayer.background(LocalChatColors.current.pageBackground)
                },
            ) {
                pageStates.SaveableStateProvider(Route.SETTINGS) {
                    // 用“真实已打开”（route）而不是正在播放的层状态驱动每次打开重置：
                    // 关闭动画期间已经为 false，快速关闭再开也能识别为一次新打开。
                    CompositionLocalProvider(LocalSettingsOverlayActive provides settingsOpen) {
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

    RootHistoryDialogs(
        chatViewModel = chatViewModel,
        historyViewModel = historyViewModel,
        historyOverlay = historyOverlay,
        conversations = conversations,
    )
}

/**
 * START reveal 的两层共享表面（见 RootScreen 调用点）：
 * - [underlay]：抽屉内容（列表/搜索/底栏，按 `base + 28dp overhang` 的槽位布局），
 *   背景透明，叠在 [backdrop] 之上并随视差平移；
 * - [backdrop]：整块抽屉表面（壁纸源 + 与抽屉相同的玻璃/壁纸 tint + 手机窄屏底栏
 *   渐变）**静态**铺满整个聊天区，由 `RevealScaffold.startBackdrop` 画在 underlay
 *   与缩放后的聊天页后面（只在 START 揭示时绘制）。全屏共用同一块静态玻璃：
 *   - 任意壁纸/主题下，系统栏带与抽屉表面一致，不会露出未压暗的原始壁纸；
 *   - Haze 模糊只在静态底幕上计算，不再跟随移动的 underlay 每帧重算（左抽屉卡顿）。
 */
private data class HistoryRevealLayers(
    val underlay: @Composable () -> Unit,
    val backdrop: @Composable () -> Unit,
)

@Composable
private fun rememberHistoryRevealLayers(
    chatViewModel: ChatViewModel,
    historyViewModel: HistoryViewModel,
    searchMode: Boolean,
    sidebarBlur: Boolean,
    configuration: Configuration,
    drawerFraction: () -> Float,
    drawerVisible: () -> Boolean,
    drawer: @Composable (Boolean, @Composable BoxScope.() -> Unit) -> Unit,
): HistoryRevealLayers {
    val colors = LocalChatColors.current
    val surface = floatingPanelSurface(InterfaceControl.SIDEBAR)
    val conversationWallpaper = chatViewModel.currentConversationId?.let { id ->
        remember(chatViewModel, id) { chatViewModel.observeConversationWallpaper(id) }
            .collectAsStateWithLifecycle(initialValue = null).value
    }
    val wallpaper = conversationWallpaper?.toWallpaperState(LocalContext.current) ?: LocalWallpaper.current
    val bitmap = rememberWallpaperBitmap(wallpaper)
    // 底部三按钮显示真模糊时，手机端不再在它们背后铺 card 渐变（否则只会透出
    // 一条不透明卡片色）；源/效果只在抽屉可见时建立（见 LocalDrawerFooterBlurActive）。
    val footerAcrylicActive = sidebarFooterAcrylicActive()
    // 底栏渐变高度与 HistoryDrawerContent.footerFadeHeight 对齐：footerClearance + 28dp；
    // 普通态 = 导航栏 + FooterActionSize + 2*FooterGap，多选态再 +29dp。
    val selectionMode = historyViewModel.selectionMode
    val footerFadeHeight = with(LocalDensity.current) {
        (FooterActionSize + FooterGap * 2 + 28.dp
            + if (selectionMode) 29.dp else 0.dp).toPx()
    } + WindowInsets.navigationBars.getBottom(LocalDensity.current)
    // 搜索页/全宽搜索抽屉没有底栏渐变（HistoryDrawerContent 用
    // AnimatedVisibility 淡出它）；整屏底幕上的渐变要同进同出。
    val footerFade = animateFloatAsState(
        targetValue = if (searchMode || footerAcrylicActive) 0f else 1f,
        animationSpec = tween(MotionDurationMs, easing = MotionEasing),
        label = "historyCornerFooterFade",
    )
    /*
     * 侧栏底板背后是静态壁纸，不需要实时 Haze：Haze 只保留给底栏按钮（模糊
     * 滚过去的列表文字）与弹出菜单。这里用 WallpaperImage 预先算好的模糊档位
     * 画静态底板（强度映射到 ~4..24dp 的视觉模糊），拖动抽屉时不会再重录/
     * 重算一整屏模糊。sidebarBlur 为 false（亚克力关闭 / 面板不透明 / 旧系统）
     * 时保持原有壁纸参数，不额外加模糊。
     */
    val acrylicStrength = LocalFloatingGlass.current
    val staticBackdropWallpaper = remember(wallpaper, sidebarBlur, acrylicStrength) {
        if (sidebarBlur) {
            wallpaper.copy(blur = staticSidebarWallpaperBlur(wallpaper.blur, acrylicStrength))
        } else {
            wallpaper
        }
    }
    val underlay: @Composable () -> Unit = {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // 整窗尺寸（不是 underlay 槽位宽）：抽屉底板与全屏底幕必须同一套
            // wallpaper 映射/原点，否则右下角会拼不上。
            val windowSize = LocalWindowInfo.current.containerSize
            val fullWidthPx = windowSize.width.toFloat()
            val fullHeightPx = windowSize.height.toFloat()
            val contentWidth = (maxWidth - RevealUnderlayOverhang).coerceAtLeast(0.dp)
            Box(Modifier.align(Alignment.CenterStart).width(contentWidth).fillMaxHeight()) {
                GlassForeground(InterfaceControl.SIDEBAR, surface) {
                    CompositionLocalProvider(
                        LocalDrawerFooterBlurActive provides drawerVisible(),
                    ) {
                        /*
                         * 抽屉内容自己再画一份与全屏静态底幕同坐标的底板，垫在列表
                         * 下面并一起进入底栏按钮的 Haze 源。源必须不透明：否则按钮
                         * 的模糊结果只有文字、背景透明，挡不住下面那份清晰列表文字
                         * （看起来就像按钮没模糊）。这份底板与静态底幕使用同一
                         * wallpaper 映射（fullWidth/fullHeight），视觉上无接缝。
                         */
                        drawer(false) {
                            Box(
                                Modifier.matchParentSize()
                                    .clipToBounds()
                                    .drawBehind {
                                        drawRect(colors.pageBackground)
                                        bitmap?.let {
                                            val baseWidth = fullWidthPx * drawerFraction().coerceIn(0f, 1f)
                                            drawSidebarWallpaper(
                                                it,
                                                staticBackdropWallpaper,
                                                colors.pageBackground,
                                                baseWidthPx = baseWidth,
                                                frameSize = Size(fullWidthPx, fullHeightPx),
                                            )
                                        }
                                    }
                                    .floatingGlassBackground(
                                        colors.sidebarBackground,
                                        InterfaceControl.SIDEBAR,
                                        surface,
                                        source = null,
                                    ),
                            )
                        }
                    }
                }
            }
        }
    }
    val backdrop: @Composable () -> Unit = {
        val tabletWallpaperSidebar = configuration.screenWidthDp >= 600 && bitmap != null
        Box(Modifier.fillMaxSize()) {
            // 1) 静态预模糊壁纸：沿用按抽屉宽适配的映射并延续到整屏宽度。
            Box(Modifier.matchParentSize().drawBehind {
                drawRect(colors.pageBackground)
                bitmap?.let {
                    val baseWidth = size.width * drawerFraction().coerceIn(0f, 1f)
                    drawSidebarWallpaper(it, staticBackdropWallpaper, colors.pageBackground, baseWidthPx = baseWidth)
                }
            })
            // 2) 与抽屉完全相同的表面层：静态亚克力 tint（不再采样 Haze）或平板壁纸 tint。
            Box(Modifier.matchParentSize().then(
                if (tabletWallpaperSidebar) {
                    Modifier.background(colors.sidebarBackground.copy(alpha = WideSidebarWallpaperTint))
                } else {
                    Modifier.floatingGlassBackground(colors.sidebarBackground, InterfaceControl.SIDEBAR, surface, source = null)
                },
            ))
            // 3) 手机窄屏底栏渐变：抽屉内容在自己宽度内已画一份；底幕只补抽屉
            //    右缘之外的那段，两块同一公式在 x=抽屉宽处自然衔接（不重复叠加）。
            if (configuration.screenWidthDp < 600 && !footerAcrylicActive) {
                Box(Modifier.matchParentSize().drawBehind {
                    val top = size.height - footerFadeHeight
                    val baseWidth = size.width * drawerFraction().coerceIn(0f, 1f)
                    if (top < size.height && baseWidth < size.width) {
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    colors.card.copy(alpha = .94f * footerFade.value),
                                ),
                                startY = top,
                                endY = size.height,
                            ),
                            topLeft = Offset(baseWidth, top),
                            size = Size(size.width - baseWidth, size.height - top),
                        )
                    }
                })
            }
        }
    }
    return HistoryRevealLayers(underlay = underlay, backdrop = backdrop)
}

/**
 * 侧栏 underlay 的壁纸绘制（问题 7 的圆角缺口补片）。
 *
 * underlay 容器比抽屉内容多出 [RevealUnderlayOverhang]：基础区域仍用与原先完全
 * 相同的 [drawWallpaper] 适配（area = 抽屉宽 × 高），多出的 28dp 只是把同一套
 * 适配/缩放/偏移的绘制结果延续过去，而不是把壁纸按更宽的画布重新 fit——后者会让
 * 整张侧栏壁纸相对原来位移，补片与侧栏主体反而错位。
 *
 * LTR 时基础区域在左、补片在右；RTL 镜像（基础区域在右、补片在左）。补片裁剪绘制，
 * 基础区域逐像素保持旧实现。
 */
private fun DrawScope.drawSidebarWallpaper(
    image: WallpaperImage,
    wallpaper: WallpaperState,
    baseColor: Color,
    /** Drawer's own width; the mapping is anchored to it and continued across the rest. */
    baseWidthPx: Float = (size.width - RevealUnderlayOverhang.toPx()).coerceAtLeast(0f),
    /** Full-screen frame that the mapping is anchored to; defaults to this draw scope. */
    frameSize: Size = size,
) {
    val baseWidth = baseWidthPx.coerceIn(0f, frameSize.width)
    val overhang = (frameSize.width - baseWidth).coerceAtLeast(0f)
    val height = frameSize.height
    if (baseWidth <= 0f) {
        drawWallpaper(image, wallpaper, baseColor, area = Size(frameSize.width, height))
        return
    }
    val ltr = layoutDirection == LayoutDirection.Ltr
    val frameLeft = if (ltr) 0f else overhang
    // 1) 基础区域：与旧实现一致，适配基准是抽屉自身宽度。
    if (ltr) {
        drawWallpaper(image, wallpaper, baseColor, area = Size(baseWidth, height))
    } else {
        clipRect(frameLeft, 0f, frameLeft + baseWidth, height) {
            translate(frameLeft, 0f) {
                drawWallpaper(image, wallpaper, baseColor, area = Size(baseWidth, height))
            }
        }
    }
    if (overhang <= 0f) return
    // 2) 补片：沿用基础区域的 destination 映射，只画在补片区域。STRETCH 的图片本来
    //    就止于基础区域边界，补片自然只剩底色/压暗，与更宽画布上的结果一致。
    val source = wallpaperDestination(image, wallpaper, baseWidth, height)
    val dest = if (wallpaper.flipH) {
        RectF(frameLeft + baseWidth - source.right, source.top, frameLeft + baseWidth - source.left, source.bottom)
    } else {
        RectF(frameLeft + source.left, source.top, frameLeft + source.right, source.bottom)
    }
    // flipH 的镜像已在 dest 里完成；绘制时不再让 drawWallpaperImage 以画布中心翻转。
    val paintState = if (wallpaper.flipH) wallpaper.copy(flipH = false) else wallpaper
    val left = if (ltr) baseWidth else 0f
    clipRect(left, 0f, left + overhang, height) {
        drawWallpaperImage(image, paintState, dest, baseColor, compareOriginal = false, canvasWidth = baseWidth)
        if (wallpaper.dim > 0f) {
            drawRect(
                color = Color.Black.copy(alpha = wallpaper.dim.coerceIn(0f, 1f)),
                topLeft = Offset(if (ltr) baseWidth else 0f, 0f),
                size = Size(overhang, height),
            )
        }
    }
}

/**
 * 与 [drawWallpaper] 相同的适配/缩放/偏移计算，返回壁纸在基础区域（[canvasW]×[canvasH]）
 * 内的目标矩形；未应用 flipH（调用方按基础区域镜像）。仅用于把同一映射延续到圆角补片，
 * 基础区域仍由 [drawWallpaper] 直接绘制，避免两处锚点在主画面内出现偏差。
 * 修改 `WallpaperDraw.kt` 的 fit/scale/offset 规则时需同步这里。
 */
private fun wallpaperDestination(
    image: WallpaperImage,
    wallpaper: WallpaperState,
    canvasW: Float,
    canvasH: Float,
): RectF {
    val srcW = image.width.toFloat()
    val srcH = image.height.toFloat()
    val (fitW, fitH) = when (wallpaper.fit) {
        "STRETCH" -> canvasW to canvasH
        "FILL" -> {
            val s = minOf(canvasW / srcW, canvasH / srcH)
            srcW * s to srcH * s
        }
        "CENTER" -> srcW to srcH
        else -> {
            val s = maxOf(canvasW / srcW, canvasH / srcH)
            srcW * s to srcH * s
        }
    }
    val drawW = fitW * wallpaper.scale
    val drawH = fitH * wallpaper.scale
    val left = (canvasW - drawW) * wallpaper.offsetX
    val top = (canvasH - drawH) * wallpaper.offsetY
    return RectF(left, top, left + drawW, top + drawH)
}
