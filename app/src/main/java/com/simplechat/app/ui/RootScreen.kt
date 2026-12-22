package com.simplechat.app.ui

import androidx.activity.compose.BackHandler
import dev.simpleui.android.RevealSide
import dev.simpleui.android.rememberRevealState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.ui.theme.floatingGlassBackground
import com.simplechat.app.ui.theme.floatingPanelSurface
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
import com.simplechat.app.ui.common.screenTransform
import com.simplechat.app.ui.common.pageUnderlay
import com.simplechat.app.ui.history.ConversationSearchPage
import com.simplechat.app.ui.history.HistoryDrawerContent
import com.simplechat.app.ui.favorites.FavoritesScreen
import com.simplechat.app.ui.favorites.FavoritesViewModel
import com.simplechat.app.ui.history.HistoryViewModel
import com.simplechat.app.ui.history.searchResultKey
import com.simplechat.app.ui.settings.SettingsScreen
import com.simplechat.app.ui.settings.toWallpaperState
import com.simplechat.app.ui.onboarding.OnboardingScreen
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.GlassForeground
import kotlinx.coroutines.launch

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
    var wideSidebarVisible by rememberSaveable { mutableStateOf(true) }
    var searchWasDocked by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(wideChatLayout) {
        if (wideChatLayout && reveal.side == RevealSide.START) reveal.close()
    }

    /*
     * `rememberSaveable` 而不是 `remember`：换语言是 `recreate()` 整页重建，
     * 普通 `remember` 会把导航状态丢掉 —— 表现就是"切个语言，人被送回对话页"。
     * 存档过一次实例状态，重建后就还停在原来那一页（设置）。
     */
    var route by rememberSaveable { mutableStateOf(Route.CHAT) }

    /** 抽屉是否处于搜索态。见类注释：它是抽屉的状态，不是一条路由。 */
    var searchMode by rememberSaveable { mutableStateOf(false) }
    // 搜索切换会移除普通抽屉列表，折叠状态留在根界面。
    var pinnedGroupExpanded by rememberSaveable { mutableStateOf(true) }
    var readingSearchResult by rememberSaveable { mutableStateOf(false) }
    var openingSearchResult by remember { mutableStateOf(false) }
    var selectedSearchResultKey by rememberSaveable { mutableStateOf<String?>(null) }
    val searchListState = rememberLazyListState()

    var renameTarget by remember { mutableStateOf<ConversationEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<ConversationEntity?>(null) }
    var confirmBatchDelete by remember { mutableStateOf(false) }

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
        route = Route.CHAT
    }

    fun exitSearch() {
        historyViewModel.updateQuery("")
        searchMode = false
        readingSearchResult = false
        selectedSearchResultKey = null
        if (searchWasDocked) wideSidebarVisible = true
        searchWasDocked = false
    }

    BackHandler(enabled = route == Route.FAVORITES) { route = Route.CHAT }
    BackHandler(enabled = !wideChatLayout && route == Route.CHAT && readingSearchResult && reveal.side == null) {
        reveal.open(RevealSide.START)
    }
    BackHandler(enabled = !wideChatLayout && reveal.side == RevealSide.START) {
        if (historyViewModel.selectionMode) historyViewModel.exitSelection() else closeDrawer()
    }
    androidx.compose.runtime.LaunchedEffect(reveal.side) {
        if (reveal.side != RevealSide.START && !wideChatLayout) historyViewModel.exitSelection()
    }
    BackHandler(enabled = wideChatLayout && route == Route.CHAT && wideSidebarVisible && historyViewModel.selectionMode) {
        historyViewModel.exitSelection()
    }
    BackHandler(enabled = route == Route.CHAT && searchMode &&
        (if (wideChatLayout) (wideSidebarVisible || searchWasDocked) else (reveal.target == RevealSide.START))) {
        exitSearch()
    }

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
            onQueryChange = { selectedSearchResultKey = null; historyViewModel.updateQuery(it) },
            onBack = { exitSearch() },
            onClick = { hit ->
                if (!openingSearchResult && displayedPage.query == historyViewModel.query) {
                    openingSearchResult = true
                    selectedSearchResultKey = hit.searchResultKey
                    readingSearchResult = true
                    historyViewModel.exitSelection()
                    scope.launch {
                        try {
                            reveal.close()
                            chatViewModel.openConversation(hit.conversation.id, hit.messageId, displayedPage.query.trim(), hit.reasoningMatch)
                        } finally {
                            openingSearchResult = false
                        }
                    }
                }
            },
            onRename = { renameTarget = it },
            onTogglePin = historyViewModel::togglePin,
            onDelete = { deleteTarget = it },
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
            onTogglePinnedGroup = { pinnedGroupExpanded = !pinnedGroupExpanded },
            onSearchClick = {
                readingSearchResult = false
                searchWasDocked = docked
                searchMode = true
            },
            onClick = { conversation ->
                if (!docked) closeDrawer()
                else if (searchMode) exitSearch()
                chatViewModel.openConversation(conversation.id)
            },
            onEnterSelection = { historyViewModel.enterSelection(it.id) },
            onToggleSelection = historyViewModel::toggleSelection,
            onRename = { renameTarget = it },
            onTogglePin = historyViewModel::togglePin,
            onDelete = { deleteTarget = it },
            onExitSelection = historyViewModel::exitSelection,
            onPinSelected = historyViewModel::pinSelected,
            onDeleteSelected = { confirmBatchDelete = true },
            onManageSelection = { historyViewModel.enterSelection() },
            onNewConversation = {
                if (!docked) closeDrawer()
                exitSearch()
                chatViewModel.newConversation()
            },
            onOpenFavorites = {
                if (!docked) closeDrawer()
                route = Route.FAVORITES
            },
            onOpenSettings = {
                closeDrawer()
                route = Route.SETTINGS
            },
        )
    }

    // ── 抽屉：搜索时把面板从 78% 撑满 ──────────────────────
    val sheetFraction by animateFloatAsState(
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

    Box(modifier = Modifier.fillMaxSize()) {
            /*
             * 底层内容：对话页 / 设置页。
             *
             * 页面切换统一走 screenTransform（ui/common/Motion.kt）。
             * SaveableStateHolder 保住各页自己的滚动位置 —— 页面离开组合后
             * `rememberSaveable` 的存档会一并丢掉，于是"从设置返回对话就得重新滚到底"。
             * 存档本来就是导航组件该管的事，我们不引导航组件，就得自己接上。
             */
            val pageStates = rememberSaveableStateHolder()

            AnimatedContent(
                modifier = Modifier.fillMaxSize().clipToBounds(),
                targetState = route,
                transitionSpec = {
                    screenTransform(forward = targetState.depth > initialState.depth, liquid = liquid,
                        direction = navigationDirection)
                },
                label = "route",
            ) { target ->
                pageStates.SaveableStateProvider(target) {
                    Box(Modifier.fillMaxSize().then(pageUnderlay(liquid, target == Route.CHAT))
                        .background(LocalChatColors.current.pageBackground)) {
                    when (target) {
                        Route.CHAT -> Row(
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
                                                .floatingGlassBackground(colors.card, InterfaceControl.SIDEBAR, source = source))
                                            CompositionLocalProvider(LocalBackdropSource provides (searchBase ?: source)) {
                                                SearchContent(
                                                    searchPage = searchPage,
                                                    listState = searchListState,
                                                    autoFocus = true,
                                                    selectedSearchResultKey = selectedSearchResultKey,
                                                    historyViewModel = historyViewModel,
                                                    onBack = { exitSearch() },
                                                    onOpenSearchResult = { hit, keyword ->
                                                        if (!openingSearchResult) {
                                                            openingSearchResult = true
                                                            selectedSearchResultKey = hit.searchResultKey
                                                            readingSearchResult = true
                                                            scope.launch {
                                                                try {
                                                                    chatViewModel.openConversation(hit.conversation.id, hit.messageId, keyword, hit.reasoningMatch)
                                                                    if (!searchWasDocked) exitSearch()
                                                                } finally { openingSearchResult = false }
                                                            }
                                                        }
                                                    },
                                                    onRename = { renameTarget = it },
                                                    onTogglePin = historyViewModel::togglePin,
                                                    onDelete = { deleteTarget = it },
                                                )
                                            }
                                        } else CompositionLocalProvider(LocalBackdropSource provides source) {
                                            drawer(true) {
                                                Box(Modifier.matchParentSize().floatingGlassBackground(colors.card, InterfaceControl.SIDEBAR, source = source))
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
                                            wideSidebarVisible = !wideSidebarVisible
                                        } else reveal.open(RevealSide.START)
                                    },
                                    reveal = reveal,
                                    historyFraction = sheetFraction,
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
                                                            Box(Modifier.matchParentSize().floatingGlassBackground(colors.card, InterfaceControl.SIDEBAR, surface, source))
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }),
                                    onConfigureApi = { route = Route.API_SETTINGS },
                                    onConfigureImageApi = { route = Route.IMAGE_SETTINGS },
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

                        Route.FAVORITES -> FavoritesScreen(
                            vm = favoritesViewModel,
                            onBack = { route = Route.CHAT },
                            onOpen = { favorite ->
                                // 原消息被删（或会话没了）时只提示，不要跳到一个陌生的新对话
                                chatViewModel.canJumpToFavorite(favorite.conversationId, favorite.messageId) { reachable ->
                                    if (reachable) {
                                        route = Route.CHAT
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

                        Route.SETTINGS, Route.IMAGE_SETTINGS, Route.API_SETTINGS -> settings(
                            when (target) {
                                Route.IMAGE_SETTINGS -> SettingsEntry.IMAGE_API
                                Route.API_SETTINGS -> SettingsEntry.API_PROFILES
                                else -> SettingsEntry.ROOT
                            },
                            { route = Route.CHAT },
                        )
                    }
                    }
                }
            }

    }

    // ── 弹窗 ─────────────────────────────────────────────

    renameTarget?.let { target ->
        AppTextInputDialog(
            title = stringResource(R.string.hist_rename_title),
            initial = target.title,
            onDismiss = { renameTarget = null },
            onConfirm = { value ->
                historyViewModel.rename(target.id, value)
                renameTarget = null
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
            onDismiss = { deleteTarget = null },
            onConfirm = {
                // 删的正是当前正在看的会话 → 立刻回到空态，
                // 否则对话页还挂着一个已经不存在的会话
                if (chatViewModel.currentConversationId == target.id) {
                    chatViewModel.newConversation()
                }
                historyViewModel.delete(target.id)
                deleteTarget = null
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
            onDismiss = { confirmBatchDelete = false },
            onConfirm = {
                // 当前会话也在被删之列 → 同样立刻回空态
                if (chatViewModel.currentConversationId in historyViewModel.selectedIds) {
                    chatViewModel.newConversation()
                }
                historyViewModel.deleteSelected()
                confirmBatchDelete = false
            },
        )
    }
}
