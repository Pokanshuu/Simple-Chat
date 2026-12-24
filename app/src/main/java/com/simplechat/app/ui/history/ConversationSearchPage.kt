package com.simplechat.app.ui.history

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.graphicsLayer
import dev.simpleui.android.recordControlScene
import dev.simpleui.android.progressiveGlassEdge
import dev.simpleui.android.fadeTopContent
import dev.simpleui.android.ViewportEdge
import com.simplechat.app.ui.theme.rememberGlassPlate
import com.simplechat.app.ui.common.IconCircleButton
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import dev.simpleui.android.SimpleDialogTextAction
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.db.ConversationSearchHit
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.EmptyPlaceholder
import com.simplechat.app.ui.common.FieldThickness
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.PageHeaderAction
import com.simplechat.app.ui.common.RowMenuStateController
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.LocalUiStyle
import com.simplechat.app.ui.theme.UiStylePreset
import dev.simpleui.android.LiquidGrid
import dev.simpleui.android.SurfaceRole
import dev.simpleui.android.styledSurface
import androidx.compose.ui.platform.testTag
import com.simplechat.app.ui.theme.LocalChatColors

/**
 * 全屏搜索页。
 *
 * 从抽屉的搜索框进入 —— 抽屉是「浏览」，搜索是「查找」，
 * 全屏让结果有足够空间，也避免在窄抽屉里挤着看。
 */
@Composable
fun ConversationSearchPage(
    hits: List<ConversationSearchHit>,
    query: String,
    onQueryChange: (String) -> Unit,
    onBack: () -> Unit,
    onClick: (ConversationSearchHit) -> Unit,
    onRename: (ConversationEntity) -> Unit,
    onTogglePin: (ConversationEntity) -> Unit,
    onDelete: (ConversationEntity) -> Unit,
    hasMore: Boolean = false,
    onLoadMore: () -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    autoFocus: Boolean = true,
    selectedResultKey: String? = null,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    failed: Boolean = false,
) {
    val colors = LocalChatColors.current
    val liquid = LocalUiStyle.current == UiStylePreset.LIQUID
    val scene = LocalBackdropSource.current?.scene
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    // 搜索结果会话行长按菜单目标归 Rust `chat_ui::row_menu_state` 所有（页面级单句柄）。
    val rowMenu = remember { RowMenuStateController() }
    DisposableEffect(rowMenu) { onDispose { rowMenu.close() } }

    LaunchedEffect(autoFocus) { if (autoFocus) focusRequester.requestFocus() }

    val parent = LocalBackdropSource.current
    val results = rememberGlassPlate()
    val filtered = rememberGlassPlate()
    val fieldPlate = rememberGlassPlate()
    val density = LocalDensity.current
    var headerHeight by remember { mutableIntStateOf(0) }
    val headerInset = with(density) { headerHeight.toDp() }
    Box(modifier.fillMaxSize().then(if (liquid && scene != null) Modifier else Modifier.background(colors.card))) {
        // Cache the result list as one render node. The search lens and back
        // button are siblings of the captured subtree, never consumers inside it.
        Column(Modifier.fillMaxSize().then(results?.scene?.let {
            Modifier.recordControlScene(it, scene).graphicsLayer()
        } ?: Modifier)) {
            if (!liquid || hits.isEmpty()) Spacer(Modifier.height(headerInset))
            // ── 结果 ─────────────────────────────────────────
            if (hits.isEmpty()) {
                if (query.isNotBlank() && failed) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.search_history_failed),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.placeholder,
                        )
                    }
                } else if (query.isNotBlank() && !isLoading) {
                    EmptyPlaceholder(
                        icon = AppIcons.Search,
                        text = stringResource(R.string.search_no_result),
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            modifier = Modifier.padding(horizontal = LiquidGrid.headerInset),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            text = if (query.isBlank()) {
                                stringResource(R.string.search_prompt)
                            } else {
                                stringResource(R.string.search_loading)
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.placeholder,
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .then(if (liquid) Modifier else Modifier.fadeTopContent(SimpleSearchFadeHeight) {
                            listState.searchFadeCoverage(density)
                        }),
                    contentPadding = PaddingValues(top = if (liquid) headerInset + 4.dp else 4.dp, bottom = 12.dp),
                ) {
                    items(items = hits, key = { it.searchResultKey }) { hit ->
                        val conversation = hit.conversation
                        ConversationRow(
                            conversation = conversation,
                            rowMenu = rowMenu,
                            menuKey = "search:${conversation.id}",
                            current = hit.searchResultKey == selectedResultKey,
                            selectionMode = false,
                            selected = false,
                            onClick = {
                                focus.clearFocus()
                                keyboard?.hide()
                                onClick(hit)
                            },
                            onEnterSelection = {},
                            onRename = { onRename(conversation) },
                            onTogglePin = { onTogglePin(conversation) },
                            onDelete = { onDelete(conversation) },
                            highlightQuery = query,
                            // 命中正文时补一行片段，能一眼看出"是在哪句话里命中的"
                            snippet = snippetForDisplay(hit.snippet, query),
                            showMultiSelect = false,
                            searchRole = hit.messageRole,
                            searchDate = hit.messageCreatedAt ?: conversation.updatedAt,
                            searchVariant = if (hit.variantCount > 1) "${(hit.variantIndex ?: 0) + 1}/${hit.variantCount}" else null,
                            favorited = hit.messageFavorited,
                        )
                    }
                    if (hasMore) item {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            SimpleDialogTextAction(
                                text = stringResource(R.string.search_load_more),
                                ink = MaterialTheme.colorScheme.primary,
                                onClick = onLoadMore,
                                enabled = !isLoading,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.navigationBarsPadding())
        }
        if (liquid && headerHeight > 0) {
            Box(Modifier.fillMaxWidth().height(headerInset + LiquidGrid.headerInset).progressiveGlassEdge(
                results?.scene, ViewportEdge.TOP, colors.card.copy(alpha = LiquidGrid.dockEdgeTintAlpha), filtered?.scene, maxBlur = LiquidGrid.dockEdgeBlur,
            ) {
                if (hits.isEmpty()) 0f else if (listState.firstVisibleItemIndex > 0) 1f
                else (listState.firstVisibleItemScrollOffset / with(density) { LiquidGrid.dockEdgeRamp.toPx() }).coerceIn(0f, 1f)
            })
        }
        CompositionLocalProvider(LocalBackdropSource provides (filtered ?: parent)) {
            Column(Modifier.fillMaxWidth().onSizeChanged { headerHeight = it.height }) {
                Spacer(Modifier.statusBarsPadding())

                // ── 顶栏：返回 + 搜索输入 ─────────────────────────
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (liquid) Modifier.height(LiquidGrid.headerHeight).testTag("history-search-editor-row")
                            .padding(start = LiquidGrid.headerTargetInset, end = LiquidGrid.headerInset)
                            else Modifier.padding(start = 8.dp, end = 16.dp, top = 10.dp, bottom = 10.dp)),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (liquid) LiquidGrid.titleGap else 4.dp),
                ) {
                    if (liquid) PageHeaderAction(AppIcons.ChevronLeft, stringResource(R.string.action_back), {
                        keyboard?.hide()
                        onBack()
                    }) else Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .clickable {
                                keyboard?.hide()
                                onBack()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = AppIcons.ChevronLeft,
                            contentDescription = stringResource(R.string.action_back),
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    val fieldBody: @Composable RowScope.() -> Unit = {
                        Icon(
                            imageVector = AppIcons.Search,
                            contentDescription = null,
                            tint = colors.placeholder,
                            modifier = Modifier.size(if (liquid) LiquidGrid.headerIcon else 17.dp),
                        )
                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.search_hint),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.placeholder,
                                )
                            }
                            BasicTextField(
                                value = query,
                                onValueChange = onQueryChange,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester),
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                singleLine = true,
                            )
                        }
                        if (query.isNotEmpty()) {
                            if (liquid) IconCircleButton(AppIcons.Close, stringResource(R.string.action_clear),
                                onClick = { onQueryChange("") }, size = LiquidGrid.searchAccessory,
                                iconSize = LiquidGrid.searchAccessoryIcon, tint = colors.placeholder)
                            else Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .clickable { onQueryChange("") },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = AppIcons.Close,
                                    contentDescription = stringResource(R.string.action_clear),
                                    tint = colors.placeholder,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                    if (liquid) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(LiquidGrid.headerTarget)
                                .testTag("history-search-editor-hit")
                                .clickable(interactionSource = null, indication = null) {
                                    focusRequester.requestFocus()
                                    keyboard?.show()
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(LiquidGrid.headerSurface)
                                    .testTag("history-search-editor-surface")
                                    .styledSurface(colors.card.copy(alpha = LiquidGrid.headerTintAlpha), SurfaceRole.SEARCH, filtered?.scene ?: scene, fieldPlate?.scene)
                                    .padding(horizontal = LiquidGrid.searchInset),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(LiquidGrid.searchTextGap),
                            ) {
                                val scope = this
                                CompositionLocalProvider(LocalBackdropSource provides (fieldPlate ?: filtered ?: parent)) {
                                    fieldBody(scope)
                                }
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(PillShape)
                                .background(colors.fieldBackground)
                                .padding(horizontal = 14.dp, vertical = FieldThickness),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            content = fieldBody,
                        )
                    }
                }
            }
        }
    }
}
