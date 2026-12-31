package com.simplechat.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.simplechat.app.R
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.ui.chat.ChatViewModel
import com.simplechat.app.ui.chat.RevealSide
import com.simplechat.app.ui.chat.RevealState
import com.simplechat.app.ui.common.AppConfirmDialog
import com.simplechat.app.ui.common.AppTextInputDialog
import com.simplechat.app.ui.history.HistoryViewModel
import com.simplechat.app.ui.history.SearchPage
import com.simplechat.app.ui.history.searchResultKey
import com.simplechat.app.ui.settings.toWallpaperState
import com.simplechat.app.ui.shell.ShellController
import com.simplechat.app.ui.theme.GlassForeground
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalWallpaper
import com.simplechat.app.ui.theme.drawWallpaper
import com.simplechat.app.ui.theme.floatingGlassBackground
import com.simplechat.app.ui.theme.recordBackdrop
import com.simplechat.app.ui.theme.rememberBackdropSource
import com.simplechat.app.ui.theme.rememberWallpaperBitmap
import com.simplechat.app.ui.theme.sidebarBackground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * `RootScreen.kt` 拆出的独立顶层组件：抽屉/搜索导航的返回处理、历史抽屉弹窗组、
 * 以及宽屏常驻侧栏的内容。
 *
 * 三者都不依赖 `ChatRootContent` 的局部闭包状态：需要的 controller、ViewModel、
 * 页面快照与回调全部经参数传入；`Route`（同包 internal）与 `WideSidebarWidth`
 * 随本文件提供。拆出只缩小各自的重组范围，不改变任何导航、弹窗或绘制行为。
 */

/** 宽屏常驻侧栏的宽度。 */
internal val WideSidebarWidth = 256.dp

/**
 * 平板常驻侧栏有壁纸时只叠一层很淡的侧栏色调：壁纸切片由 [RootWideSidebarContent]
 * 按整窗适配绘制在底层，这里不再铺不透明玻璃底，否则壁纸就停在聊天区、延伸不过来。
 */
internal const val WideSidebarWallpaperTint = 0.12f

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
internal fun RootRevealNavigation(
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

/**
 * 历史抽屉的弹窗组（重命名 / 单删确认 / 批量删除确认）。
 *
 * 目标 id → 当前会话列表的解析与原 `ChatRootContent` 中的三行完全一致，只是把对
 * `historyOverlay` 快照的读取收进这个独立的重组范围；重命名/删除动作仍委托
 * `historyViewModel` 与 `chatViewModel`（与抽出前逐行等价）。
 */
@Composable
internal fun RootHistoryDialogs(
    chatViewModel: ChatViewModel,
    historyViewModel: HistoryViewModel,
    historyOverlay: HistoryOverlayController,
    conversations: List<ConversationEntity>,
) {
    val renameTarget = historyOverlay.renameConversationId?.let { id -> conversations.firstOrNull { it.id == id } }
    val deleteTarget = historyOverlay.deleteConversationId?.let { id -> conversations.firstOrNull { it.id == id } }
    val confirmBatchDelete = historyOverlay.confirmBatchDelete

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
 * 宽屏常驻侧栏的内容（壁纸切片 + 搜索页 / 历史抽屉）。
 *
 * 从 `RootScreen.kt` 的 `AnimatedVisibility` 内容中整块抽出：会话壁纸、壁纸切片
 * 采样、玻璃前景、搜索页与抽屉都保持原来的组合顺序与参数；`drawer` 与
 * `exitSearch` 由宿主传入（`exitSearch` 仍由宿主 side-effect 清查询，见
 * `ShellController` 的 KDoc）。`scope` 必须用宿主的 `rememberCoroutineScope()`：
 * 搜索命中后的协程可能在侧栏离开组合后仍要收尾 `finishOpenSearchResult`。
 */
@Composable
internal fun RootWideSidebarContent(
    chatViewModel: ChatViewModel,
    historyViewModel: HistoryViewModel,
    shell: ShellController,
    searchMode: Boolean,
    searchPage: SearchPage,
    searchListState: LazyListState,
    selectedSearchResultKey: String?,
    historyOverlay: HistoryOverlayController,
    sidebarBlur: Boolean,
    rowWidth: Int,
    leftSafeInset: Int,
    scope: CoroutineScope,
    exitSearch: () -> Unit,
    drawer: @Composable (Boolean, @Composable BoxScope.() -> Unit) -> Unit,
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
        val source = rememberBackdropSource(sidebarBlur && bitmap != null)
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
                Box(Modifier.matchParentSize()
                    .then(
                        if (bitmap != null) {
                            Modifier.background(colors.sidebarBackground.copy(alpha = WideSidebarWallpaperTint))
                        } else {
                            Modifier.floatingGlassBackground(colors.sidebarBackground, InterfaceControl.SIDEBAR, source = source)
                        },
                    ))
                CompositionLocalProvider(LocalBackdropSource provides source) {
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
                    Box(
                        Modifier.matchParentSize().then(
                            if (bitmap != null) {
                                Modifier.background(colors.sidebarBackground.copy(alpha = WideSidebarWallpaperTint))
                            } else {
                                Modifier.floatingGlassBackground(colors.sidebarBackground, InterfaceControl.SIDEBAR, source = source)
                            },
                        ),
                    )
                }
            }
            }
            }
        }
    }
}
