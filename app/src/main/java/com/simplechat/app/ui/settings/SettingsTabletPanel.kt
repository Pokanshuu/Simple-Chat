package com.simplechat.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.data.AppLanguage
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.common.PageHeaderAction
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.common.surfaceShadow
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.tokens.AppTheme

/*
 * 平板/宽屏设置浮层的界面外壳：居中面板 +（双栏时）左侧导航 + 面板顶栏。
 *
 * 这里只负责“外壳与导航展示”；页面本身、对话框、导入导出、主题编辑器、语言切换
 * 全部复用 SettingsScreen / SettingsPageHost 的现有实现（不复制设置逻辑）。
 *
 * 视觉：面板内才使用主题表面色（settingsBackground / 左栏 card），面板外完全透明，
 * 背景压暗由 RootScreen 的整屏 scrim 负责——聊天页 + 宽屏常驻侧栏保持原位、
 * 壁纸连续可见，不会被设置层替换或截断。
 */

internal val SettingsPanelHeaderHeight = 56.dp

/**
 * 居中悬浮面板。
 *
 * - `mode == FLOATING_TWO` 时左边是 [SettingsSidebar]，右边是内容栏；
 * - `mode == FLOATING_SINGLE` 时只有内容栏（首屏 ROOT 目录，点入口后在单栏内逐级）；
 * - 面板外整屏透明；点击面板外通过 [onDismissOutside] 关闭（scrim 由 RootScreen 画）。
 * - 安全区（状态栏/导航栏/挖孔）与 IME 通过 insets 让出；面板尺寸按安全区后的
 *   实际可用空间由 [settingsPanelMetrics] 计算并居中。
 */
@Composable
internal fun SettingsFloatingPanel(
    mode: SettingsLayoutMode,
    title: String,
    nav: SettingsPanelNav,
    selectedRoot: SettingsPage?,
    officialEndpoint: Boolean,
    language: AppLanguage,
    onNav: () -> Unit,
    onClose: () -> Unit,
    onDismissOutside: () -> Unit,
    onOpen: (SettingsPage) -> Unit,
    onLanguageChange: (AppLanguage) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.(contentMaxWidthDp: Dp) -> Unit,
) {
    val colors = LocalChatColors.current
    val panelShape = AppTheme.tokens.shapes.containerShape
    val panelShadow = AppTheme.tokens.shadow.raised

    Box(modifier.fillMaxSize()) {
        // 点面板外关闭。用 pointerInput 而不是 clickable：不把整块遮罩暴露成无障碍按钮。
        Box(
            Modifier
                .fillMaxSize()
                .testTag("settings-panel-scrim")
                .pointerInput(onDismissOutside) {
                    detectTapGestures { onDismissOutside() }
                },
        )
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .imePadding(),
        ) {
            val metrics = remember(maxWidth, maxHeight, mode) {
                settingsPanelMetrics(maxWidth.value, maxHeight.value, mode)
            }
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(metrics.panelWidthDp.dp, metrics.panelHeightDp.dp)
                    // 先 shadow 再 clip：投影画在自家圆角外面，不会被面板裁掉。
                    .surfaceShadow(shape = panelShape, spec = panelShadow, opacity = 1f)
                    .clip(panelShape)
                    .background(colors.settingsBackground)
                    .border(1.dp, colors.outline, panelShape)
                    // 吃掉落在面板空白处的点击，避免穿透到背后的 scrim 触发关闭。
                    .pointerInput(Unit) { detectTapGestures { } }
                    .testTag("settings-floating-panel"),
            ) {
                Row(Modifier.fillMaxSize()) {
                    if (metrics.sidebarVisible) {
                        SettingsSidebar(
                            selectedRoot = selectedRoot,
                            officialEndpoint = officialEndpoint,
                            language = language,
                            onOpen = onOpen,
                            onLanguageChange = onLanguageChange,
                            modifier = Modifier
                                .width(metrics.sidebarWidthDp.dp)
                                .fillMaxHeight(),
                        )
                        Box(
                            Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(colors.outline),
                        )
                    }
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        SettingsPanelTopBar(
                            title = title,
                            nav = nav,
                            onNav = onNav,
                            onClose = onClose,
                        )
                        content(metrics.contentMaxWidthDp.dp)
                    }
                }
            }
        }
    }
}

/**
 * 面板顶栏：左返回（一级入口/目录不显示）、居中标题、右关闭。
 *
 * 与全屏 [SettingsTopBar] 分开：浮层面板自己已经让出了状态栏，顶栏不再叠加
 * statusBarsPadding；关闭按钮在每个页面都常显，保证浮层随时可退出。
 */
@Composable
internal fun SettingsPanelTopBar(
    title: String,
    nav: SettingsPanelNav,
    onNav: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .fillMaxWidth()
            .height(SettingsPanelHeaderHeight)
            .testTag("settings-panel-header"),
    ) {
        if (nav != SettingsPanelNav.NONE) {
            PageHeaderAction(
                icon = AppIcons.ChevronLeft,
                contentDescription = stringResource(R.string.action_back),
                onClick = onNav,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 8.dp)
                    .testTag("settings-panel-back"),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 60.dp),
        )
        PageHeaderAction(
            icon = AppIcons.Close,
            contentDescription = stringResource(R.string.settings_close),
            onClick = onClose,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 8.dp)
                .testTag("settings-panel-close"),
        )
    }
}

/**
 * 双栏浮层的左栏：4 组 9 个入口（8 个页面 + 语言行内菜单），与根页 `RootPage` 同序。
 *
 * 选中项高亮其所属一级入口（子页时高亮父级，由 `settingsRootAncestor` 计算）；
 * 语言行直接复用 [SettingsLanguageMenu]，与根页同一套菜单与回调。
 */
@Composable
internal fun SettingsSidebar(
    selectedRoot: SettingsPage?,
    officialEndpoint: Boolean,
    language: AppLanguage,
    onOpen: (SettingsPage) -> Unit,
    onLanguageChange: (AppLanguage) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalChatColors.current
    val scroll = rememberScrollState()
    Column(
        modifier
            .background(colors.card)
            .testTag("settings-sidebar"),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(SettingsPanelHeaderHeight)
                .padding(horizontal = 20.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(scroll)
                .padding(horizontal = 10.dp)
                .padding(bottom = 14.dp),
        ) {
            settingsSidebarGroups.forEach { group ->
                val labelRes = group.labelRes
                if (labelRes != null) {
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 10.dp, top = 14.dp, bottom = 4.dp),
                    )
                } else {
                    // 单入口的“关于”组：标签与行名同为“关于”会重复，改用细分隔线 + 间距。
                    Box(
                        Modifier
                            .padding(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 6.dp)
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(colors.outline),
                    )
                }
                group.pages.forEach { page ->
                    SidebarEntryRow(
                        icon = sidebarIcon(page, officialEndpoint),
                        label = sidebarLabel(page, officialEndpoint),
                        selected = selectedRoot == page,
                        onClick = { onOpen(page) },
                        testTag = "settings-nav-${page.wire}",
                    )
                    if (page == SettingsPage.APPEARANCE) {
                        LanguageSidebarRow(
                            language = language,
                            onLanguageChange = onLanguageChange,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SidebarEntryRow(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = LocalChatColors.current
    val contentColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(Space.Row)
            .clip(SoftShape)
            .background(if (selected) colors.fieldBackground else Color.Transparent)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .testTag(testTag)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(Space.Icon),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 左栏语言行：与根页一致的行内菜单，切语言仍走 `onLanguageChange`（store.setLanguage）。 */
@Composable
private fun LanguageSidebarRow(
    language: AppLanguage,
    onLanguageChange: (AppLanguage) -> Unit,
) {
    val colors = LocalChatColors.current
    var languageMenuOpen by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(Space.Row)
                .clip(SoftShape)
                .clickable(role = Role.Button) { languageMenuOpen = true }
                .testTag("settings-nav-language")
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = AppIcons.Globe,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(Space.Icon),
            )
            Text(
                text = stringResource(R.string.settings_language),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = settingsLanguageLabel(language),
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        SettingsLanguageMenu(
            expanded = languageMenuOpen,
            language = language,
            onDismissRequest = { languageMenuOpen = false },
            onLanguageChange = onLanguageChange,
        )
    }
}

/** 左栏入口图标（与根页对应行同一套图标；非官方端点的用量入口沿用文件图标）。 */
@Composable
private fun sidebarIcon(page: SettingsPage, officialEndpoint: Boolean): ImageVector = when (page) {
    SettingsPage.DATA -> AppIcons.Database
    SettingsPage.API_PROFILES -> AppIcons.Server
    SettingsPage.USAGE -> if (officialEndpoint) AppIcons.Wallet else AppIcons.FileText
    SettingsPage.CHAT -> AppIcons.Sliders
    SettingsPage.VOICE -> AppIcons.Volume
    SettingsPage.PRESETS -> AppIcons.Prompt
    SettingsPage.APPEARANCE -> AppIcons.Contrast
    SettingsPage.ABOUT -> AppIcons.Info
    else -> AppIcons.Settings
}

/** 左栏入口短标签（复用根页/设置页现有字符串，不新增别名）。 */
@Composable
private fun sidebarLabel(page: SettingsPage, officialEndpoint: Boolean): String = when (page) {
    SettingsPage.DATA -> stringResource(R.string.settings_data_entry)
    SettingsPage.API_PROFILES -> stringResource(R.string.settings_api)
    SettingsPage.USAGE -> stringResource(settingsUsageLabelRes(officialEndpoint))
    SettingsPage.CHAT -> stringResource(R.string.settings_chat_experience)
    SettingsPage.VOICE -> stringResource(R.string.settings_voice_and_read_aloud)
    SettingsPage.PRESETS -> stringResource(R.string.settings_presets)
    SettingsPage.APPEARANCE -> stringResource(R.string.settings_appearance)
    SettingsPage.ABOUT -> stringResource(R.string.settings_about)
    else -> stringResource(R.string.settings_title)
}

/** 语言当前值文案（根页与左栏共用）。 */
@Composable
internal fun settingsLanguageLabel(language: AppLanguage): String = when (language) {
    AppLanguage.SYSTEM -> stringResource(R.string.value_follow_system)
    AppLanguage.ZH -> stringResource(R.string.lang_chinese)
    AppLanguage.EN -> stringResource(R.string.lang_english)
}

/**
 * 语言三选一菜单（跟随系统 / 中文 / English）。根页与平板左栏共用同一实现，
 * 避免两处菜单选项/行为漂移；选择后先关菜单再回调上层（上层负责 store.setLanguage）。
 */
@Composable
internal fun SettingsLanguageMenu(
    expanded: Boolean,
    language: AppLanguage,
    onDismissRequest: () -> Unit,
    onLanguageChange: (AppLanguage) -> Unit,
) {
    AppMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
    ) {
        listOf(
            AppLanguage.SYSTEM to stringResource(R.string.value_follow_system),
            AppLanguage.ZH to stringResource(R.string.lang_chinese),
            AppLanguage.EN to stringResource(R.string.lang_english),
        ).forEach { (option, label) ->
            AppMenuItem(
                label = label,
                selected = option == language,
                singleChoice = true,
                onClick = {
                    onDismissRequest()
                    onLanguageChange(option)
                },
            )
        }
    }
}
