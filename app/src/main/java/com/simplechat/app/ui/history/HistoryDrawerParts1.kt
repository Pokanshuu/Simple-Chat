package com.simplechat.app.ui.history

import androidx.compose.ui.platform.testTag
import com.simplechat.app.ui.common.styledClickable
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuDivider
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.common.EmptyPlaceholder
import com.simplechat.app.ui.common.FieldThickness
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.MotionDurationMs
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.RowMenuStateController
import com.simplechat.app.ui.common.SelectionAction
import com.simplechat.app.ui.common.SelectionActionBar
import com.simplechat.app.ui.common.SelectionCheckIcon
import com.simplechat.app.ui.common.SelectionCountLabel
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.common.rememberPressPosition
import com.simplechat.app.ui.theme.LocalChatColors


/**
 * 「置顶」分组开关的视觉胶囊高度：约 34dp（32–36dp 档），胶囊形（[PillShape]）。
 *
 * 它只是**反馈**的高度：外层可点区域仍是 48dp（[PinnedToggleTouchHeight]），
 * 文字与 chevron 的落点、分组头行高都保持不变，不会因为换胶囊而让列表跳动。
 */
internal val PinnedTogglePillHeight = 34.dp

/** 「置顶」开关的触控热区高度：与 manage 圆钮 / 其它列表行一致，保持 48dp。 */
internal val PinnedToggleTouchHeight = 48.dp

/** 按下时胶囊内的状态层浓度（ink 的 alpha）。 */
internal const val PinnedTogglePressedAlpha = 0.12f

/** hover / 键盘焦点时胶囊内的状态层浓度。 */
internal const val PinnedToggleHoverAlpha = 0.08f

/**
 * 「置顶」开关胶囊的状态层浓度：仅按下 / hover / 焦点时显形，禁用时不显。
 * 抽成纯函数，方便单测锁住「反馈只在胶囊里、禁用态不亮」。
 */
internal fun pinnedToggleLayerAlpha(
    pressed: Boolean,
    hovered: Boolean,
    focused: Boolean,
    enabled: Boolean,
): Float = when {
    !enabled -> 0f
    pressed -> PinnedTogglePressedAlpha
    hovered || focused -> PinnedToggleHoverAlpha
    else -> 0f
}



@Composable
internal fun PinnedGroupHeader(expanded: Boolean, hasPinned: Boolean, onClick: () -> Unit, onManage: (() -> Unit)?) {
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    val stateLabel = stringResource(if (expanded) R.string.hist_pinned_expanded else R.string.hist_pinned_collapsed)
    /*
     * 用户要的是「置顶按钮的 hover 小一点、改成胶囊」，同时保留水波纹动画：
     * 外层 48dp 只当热区（无 indication），内层 34dp 的 PillShape 胶囊按同一个
     * interactionSource 自己画状态层（按下 12% ink、hover/焦点 8% ink），并叠加
     * 裁剪在胶囊内的平台 ripple 动画；静止时完全透明。
     */
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val layerAlpha = pinnedToggleLayerAlpha(pressed, hovered, focused, hasPinned)
    Row(Modifier.fillMaxWidth().padding(horizontal = DrawerInset),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier
                // 外层：48dp 热区 + 点击 + 无障碍（heading / stateDescription 保持原样）。
                // indication = null 是刻意的：默认 ripple 会重新铺满整块 48dp 热区。
                .heightIn(min = PinnedToggleTouchHeight)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = hasPinned,
                    role = Role.Button,
                    onClick = onClick,
                )
                .semantics { heading(); stateDescription = stateLabel },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .height(PinnedTogglePillHeight)
                    .clip(PillShape)
                    .background(ink.copy(alpha = layerAlpha))
                    .indication(interaction, ripple(color = ink))
                    .padding(horizontal = Space.Inline),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.group_pinned), style = MaterialTheme.typography.labelMedium, color = ink)
                Icon(if (expanded) AppIcons.ChevronUp else AppIcons.ChevronDown, null, Modifier.size(14.dp), tint = ink)
            }
        }
        // manage（多选 checklist）保持 48dp 圆热区与原来的反馈，不跟着改成胶囊。
        if (onManage != null) {
            Box(Modifier.size(48.dp).clip(CircleShape).styledClickable(ink, onClick = onManage), contentAlignment = Alignment.Center) {
                Icon(AppIcons.ListChecks, stringResource(R.string.history_manage_selection), Modifier.size(17.dp), tint = ink)
            }
        }
    }
}


@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ConversationRow(
    conversation: ConversationEntity,
    rowMenu: RowMenuStateController,
    menuKey: String,
    current: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onEnterSelection: () -> Unit,
    onRename: () -> Unit,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit,
    /**
     * 「复制对话」回调：只有宿主显式提供时才在长按菜单第一项显示该项。
     *
     * 抽屉（[HistoryDrawerContent]）会传入自己的 onDuplicate；搜索页复用本行但没有复制
     * 入口，不传 → 隐藏，避免出现一个点了没反应的菜单项。
     */
    onDuplicate: ((ConversationEntity) -> Unit)? = null,
    highlightQuery: String = "",
    /** 搜索命中正文时的一行片段；仅标题命中时为 null。 */
    snippet: String? = null,
    /** 搜索页不支持多选，隐藏该项以免点了没反应。 */
    showMultiSelect: Boolean = true,
    searchRole: String? = null,
    searchDate: Long? = null,
    searchVariant: String? = null,
    favorited: Boolean = false,
) {
    val colors = LocalChatColors.current
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    // 高亮跟着主题色（Material 的 primary 就是设置页里选的品牌色）
    val highlightColor = MaterialTheme.colorScheme.primary
    val currentFill = colors.capsuleSelected
    val menuOpen by remember(rowMenu, menuKey) { derivedStateOf { rowMenu.isOpen(menuKey) } }

    // 长按落点：菜单跟手从这里弹出，而不是贴到行边缘
    val (pressPosition, pressListener) = rememberPressPosition()

    // 内边距放在外层 Box 上：菜单的锚点因此也内缩 DrawerInset，
    // 弹出的左边界与搜索框、分组标题对齐，而不是贴到屏幕边缘
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(pressListener)
            .padding(horizontal = DrawerInset),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(SoftShape)
                .background(
                    run {
                        /*
                         * 普通行不画底，跟着抽屉走（否则半透明叠半透明，越叠越实）；
                         * 当前 / 选中靠选中色区分。选中色本身已是「主色 × alpha」，玻璃下不再额外处理。
                         */
                        when {
                            current -> currentFill
                            selected -> colors.fieldBackground
                            else -> androidx.compose.ui.graphics.Color.Transparent
                        }
                    },
                )
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = {
                        // 多选态下长按＝切换勾选；否则弹出上下文菜单
                        if (selectionMode) onClick() else rowMenu.open(menuKey)
                    },
                )
                // 搜索命中/当前会话的“当前行”向无障碍暴露 selected=true，
                // 读屏与回归测试都不必再靠按压像素差猜哪一行被选中。
                .then(if (current) Modifier.semantics { this.selected = true } else Modifier)
                .padding(start = 12.dp, end = if (favorited) 34.dp else 12.dp)
                // 行高与设置页、菜单共用同一个刻度（`Space.Row`）；带片段时（搜索页）由内容撑高
                .heightIn(min = Space.Row),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (selectionMode) {
                SelectionCheckIcon(selected = selected)
            }
            Column(modifier = Modifier.weight(1f).padding(vertical = if (searchDate != null) 10.dp else 0.dp)) {
                if (searchDate != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            stringResource(when (searchRole?.lowercase()) {
                                "user" -> R.string.search_role_user
                                "assistant" -> R.string.search_role_assistant
                                else -> R.string.search_title_match
                            }) + (searchVariant?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.labelSmall, color = colors.placeholder,
                        )
                        Text(remember(searchDate, locale) {
                            java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, locale).format(java.util.Date(searchDate))
                        }, style = MaterialTheme.typography.labelSmall, color = colors.placeholder)
                    }
                    Spacer(Modifier.size(4.dp))
                }
                Text(
                    text = highlightedTitle(conversation.title, highlightQuery, highlightColor),
                    // 抽屉里的标题是"索引"，不是正文：用 bodyMedium（15sp）。
                    // bodyLarge（17.3sp）原本是给聊天正文的，放进 40dp 的行里明显发福。
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (current) highlightColor else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (snippet != null) {
                    Spacer(Modifier.size(2.dp))
                    Text(
                        text = highlightedTitle(snippet, highlightQuery, highlightColor),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.placeholder,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (favorited) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = if (searchDate != null) 8.dp else 10.dp, end = 9.dp)
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(currentFill),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = AppIcons.StarFilled,
                    contentDescription = stringResource(R.string.favorites_added),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(12.dp),
                )
            }
        }

        // 长按菜单：与对话页**同一个** AppMenu（同宽、同行高、同圆角、同内边距）
        AppMenu(
            expanded = menuOpen,
            onDismissRequest = { rowMenu.dismiss() },
            touchPoint = pressPosition(),
        ) {
            // 第一项：复制对话（仅在宿主提供回调时出现；见 onDuplicate 的说明）。
            val duplicateAction = onDuplicate
            if (duplicateAction != null) {
                AppMenuItem(stringResource(R.string.action_duplicate_conversation), AppIcons.Copy) {
                    rowMenu.dismiss()
                    duplicateAction(conversation)
                }
            }
            AppMenuItem(stringResource(R.string.action_rename), AppIcons.Edit) {
                rowMenu.dismiss()
                onRename()
            }
            AppMenuItem(
                label = if (conversation.pinned) {
                    stringResource(R.string.action_unpin)
                } else {
                    stringResource(R.string.action_pin)
                },
                icon = if (conversation.pinned) AppIcons.PinOff else AppIcons.Pin,
            ) {
                rowMenu.dismiss()
                onTogglePin()
            }
            if (showMultiSelect) {
                AppMenuItem(stringResource(R.string.hist_multi_select), AppIcons.ListChecks) {
                    rowMenu.dismiss()
                    onEnterSelection()
                }
            }
            // 分隔线固定接在危险操作之前 —— 结构不随数据变化
            AppMenuDivider()
            AppMenuItem(stringResource(R.string.action_delete), AppIcons.Trash, destructive = true) {
                rowMenu.dismiss()
                onDelete()
            }
        }
    }
}


/** 搜索时高亮匹配片段。高亮色由调用方给 —— **跟着主题色走**，写死品牌蓝会在换主题色后脱节。 */
internal fun highlightedTitle(
    title: String,
    query: String,
    highlightColor: Color,
) = buildAnnotatedString {
    if (query.isBlank()) {
        append(title)
        return@buildAnnotatedString
    }
    var from = 0
    while (from < title.length) {
        val at = title.indexOf(query, from, ignoreCase = true)
        if (at < 0) { append(title.substring(from)); break }
        append(title.substring(from, at))
        withStyle(SpanStyle(color = highlightColor)) { append(title.substring(at, at + query.length)) }
        from = at + query.length
    }
}


/**
 * 按时间分组。置顶恒在最前；分组规则由纯 Kotlin `HistoryGrouping.kt` 派生，
 * 这里只保留这个签名并映射回原始会话对象。
 */

fun groupConversations(
    conversations: List<ConversationEntity>,
    now: Long = System.currentTimeMillis(),
): List<Pair<HistoryGroup, List<ConversationEntity>>> = historyGroups(conversations, now)
