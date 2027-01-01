package com.simplechat.app.ui.settings

import com.simplechat.app.R

/*
 * 平板/宽屏设置浮层的纯导航规则（JVM 单测锁定）。
 *
 * 这里只描述“打开哪一页 / 返回去哪 / 左栏高亮哪一项 / 转场方向”，不持有 Compose 状态：
 * 真正的页面切换仍走现有 `SettingsNavController`（SettingsPage / parent 表）。
 *
 * 视觉父级与枚举 parent 完全一致：`MEMORY` 的入口在「对话体验 → 搜索与记忆」，
 * 其 parent 也就是 CHAT（手机、单栏、双栏共用；不再有 ROOT 特判）。
 */

/** `SettingsScreen` 现有的深链 key（来自 startAtImageApi / startAtApiProfiles）。 */
internal const val SettingsDeepLinkRoot = "root"
internal const val SettingsDeepLinkImageApi = "image_api"
internal const val SettingsDeepLinkApiProfiles = "api_profiles"

/**
 * 每次打开设置（或深链变化）时的默认页。
 *
 * - 深链优先：图片 API → `IMAGE_API`，API 配置 → `API_PROFILES`（两者同时为 true
 *   时保持现有顺序：图片 API 优先）；
 * - 双栏浮层（≥840dp）：普通入口 → `USAGE`（官方端点显示账户余额，非官方显示用量统计）；
 * - 单栏浮层（600–839dp）：普通入口 → 一级目录 `ROOT`（“空间不够只显示第一级界面”）；
 * - 手机 COMPACT：普通入口 → `ROOT`（现状不变）。
 */
internal fun settingsOpenPage(
    mode: SettingsLayoutMode,
    startAtImageApi: Boolean,
    startAtApiProfiles: Boolean,
): SettingsPage = when {
    startAtImageApi -> SettingsPage.IMAGE_API
    startAtApiProfiles -> SettingsPage.API_PROFILES
    mode == SettingsLayoutMode.FLOATING_TWO -> SettingsPage.USAGE
    else -> SettingsPage.ROOT
}

/**
 * 页面转场方向：目标页比当前页更深就是前进（新页从右进、旧页向左退），
 * 否则按返回处理（新页从左进）。`MEMORY` 的 parent 已是 CHAT，因此
 * `CHAT -> MEMORY` 为前进、`MEMORY -> CHAT` 为后退。
 */
internal fun settingsForward(from: SettingsPage, to: SettingsPage): Boolean = to.depth > from.depth

/**
 * `SettingsScreen` 在 `(active, deepLinkKey)` 变化帧里要不要重置当前页；返回 null 表示保留当前页。
 *
 * - 深链 key 变化：手机 COMPACT 保持既有行为（即使此刻设置已隐藏也立刻把隐藏页
 *   重置到深链页 / 根，下次打开照旧）；浮层在“已打开”时立刻跳深链页，关闭动画
 *   期间（inactive）只同步游标不切页，避免淡出时闪一下别的页——下次打开本来就会
 *   回到该级别的默认页/深链页。
 * - 浮层（单栏/双栏）每次“打开”（`!lastActive && active`）都回到默认页；本次打开内
 *   的切换被记住。Activity 重建时 `lastActive` 由 rememberSaveable 恢复为 true，
 *   所以不会把用户正在看的页面重置掉。
 * - 手机 COMPACT：普通入口重开保留上次页面（既有语义）。
 */
internal fun settingsOpenTargetOnFrame(
    active: Boolean,
    lastActive: Boolean,
    mode: SettingsLayoutMode,
    deepLinkKey: String,
    rememberedDeepLinkKey: String,
): SettingsPage? {
    val openedNow = active && !lastActive
    val linkChanged = deepLinkKey != rememberedDeepLinkKey
    val page = when (deepLinkKey) {
        SettingsDeepLinkImageApi -> settingsOpenPage(mode, startAtImageApi = true, startAtApiProfiles = false)
        SettingsDeepLinkApiProfiles -> settingsOpenPage(mode, startAtImageApi = false, startAtApiProfiles = true)
        else -> settingsOpenPage(mode, startAtImageApi = false, startAtApiProfiles = false)
    }
    if (linkChanged) {
        return if (active || mode == SettingsLayoutMode.COMPACT) page else null
    }
    if (!openedNow) return null
    if (mode == SettingsLayoutMode.COMPACT) return null
    return page
}

/**
 * 页面的“视觉父级”：返回再去哪一页、左栏高亮哪一项。
 * 与 [SettingsPage.parent] 完全一致（保留该函数作为浮层导航的单一读取入口）。
 */
internal fun settingsVisualParent(page: SettingsPage): SettingsPage? = page.parent

/** 是否一级入口（直接挂在一级目录 ROOT 下面）。`MEMORY` 属于 CHAT，不算一级入口。 */
internal fun settingsIsRootLevel(page: SettingsPage): Boolean =
    page != SettingsPage.ROOT && settingsVisualParent(page) == SettingsPage.ROOT

/** 当前页所属的左栏一级入口；`ROOT` 没有高亮项。 */
internal fun settingsRootAncestor(page: SettingsPage): SettingsPage? {
    if (page == SettingsPage.ROOT) return null
    var current = page
    while (true) {
        val parent = settingsVisualParent(current) ?: return current
        if (parent == SettingsPage.ROOT) return current
        current = parent
    }
}

/** 返回 / 关闭的纯决策结果：二选一，关闭浮层或跳到某页。 */
internal data class SettingsBackPlan(
    val closeOverlay: Boolean,
    val target: SettingsPage? = null,
) {
    init {
        require(closeOverlay == (target == null)) { "closeOverlay and target are mutually exclusive" }
    }
}

/**
 * 返回键 / 顶栏返回的目标。
 *
 * 共同规则：深链直接打开的 `IMAGE_API` / `API_PROFILES` 返回关闭浮层（沿用现有
 * `previousPage` 的深链早退，回到聊天页）；`ROOT` 返回关闭浮层。
 *
 * - COMPACT：普通页沿用枚举 parent（`MEMORY → CHAT`，与显示归属一致）。
 * - FLOATING_SINGLE：一级入口返回回一级目录 `ROOT`；子页返回回父页。
 * - FLOATING_TWO：一级入口（及其子页回到一级后）再返回关闭浮层；子页返回回父页。
 */
internal fun settingsBackPlan(
    page: SettingsPage,
    mode: SettingsLayoutMode,
    startAtImageApi: Boolean,
    startAtApiProfiles: Boolean,
): SettingsBackPlan {
    val deepLinkedPage = (startAtImageApi && page == SettingsPage.IMAGE_API) ||
        (startAtApiProfiles && page == SettingsPage.API_PROFILES)
    if (deepLinkedPage) return SettingsBackPlan(closeOverlay = true)
    if (page == SettingsPage.ROOT) return SettingsBackPlan(closeOverlay = true)
    if (mode == SettingsLayoutMode.COMPACT) {
        return SettingsBackPlan(closeOverlay = false, target = page.parent ?: SettingsPage.ROOT)
    }
    val parent = settingsVisualParent(page)
    if (mode == SettingsLayoutMode.FLOATING_SINGLE && (parent == null || parent == SettingsPage.ROOT)) {
        return SettingsBackPlan(closeOverlay = false, target = SettingsPage.ROOT)
    }
    return if (parent == null || parent == SettingsPage.ROOT) {
        SettingsBackPlan(closeOverlay = true)
    } else {
        SettingsBackPlan(closeOverlay = false, target = parent)
    }
}

/** 浮层顶部左侧动作：`NONE` 无返回（一级入口/目录本身）；`BACK` 执行 [settingsBackPlan]。 */
internal enum class SettingsPanelNav { NONE, BACK }

/**
 * 浮层顶栏左侧按钮。
 *
 * - 单栏：目录 `ROOT` 不显示返回；其余页都显示返回（一级页回目录、子页回父页、
 *   深链页关闭浮层）。
 * - 双栏：左栏目录始终可见，一级入口不显示返回；子页显示返回回父页；深链页
 *   保留“返回关闭浮层”的明确出口。
 * - COMPACT 不使用（保留原 `SettingsTopBar`）。
 */
internal fun settingsPanelNav(
    page: SettingsPage,
    mode: SettingsLayoutMode,
    startAtImageApi: Boolean,
    startAtApiProfiles: Boolean,
): SettingsPanelNav {
    if (mode == SettingsLayoutMode.COMPACT) return SettingsPanelNav.BACK
    if (page == SettingsPage.ROOT) return SettingsPanelNav.NONE
    if (mode == SettingsLayoutMode.FLOATING_SINGLE) return SettingsPanelNav.BACK
    val deepLinked = (startAtImageApi && page == SettingsPage.IMAGE_API) ||
        (startAtApiProfiles && page == SettingsPage.API_PROFILES)
    if (deepLinked) return SettingsPanelNav.BACK
    return if (settingsIsRootLevel(page)) SettingsPanelNav.NONE else SettingsPanelNav.BACK
}

/**
 * 双栏左栏一级入口清单。
 *
 * 顺序与根页 `RootPage` 一致（用户要求：数据 → API → 余额/用量，数据入口在 API 上方），
 * 分组标签复用根页的 `settings_group_*` 字符串；语言不是 `SettingsPage`，由侧栏在
 * 「外观」之后单独渲染一行行内菜单（共 9 个入口：8 个页面 + 语言）。
 */
internal data class SettingsSidebarGroup(
    /** 分组标签；`null` 表示该组不显示标签，只在前面画一条分隔线（关于：单入口，标签与行名同为“关于”会重复）。 */
    val labelRes: Int?,
    val pages: List<SettingsPage>,
)

internal val settingsSidebarGroups: List<SettingsSidebarGroup> = listOf(
    SettingsSidebarGroup(
        R.string.settings_group_connection_data,
        listOf(SettingsPage.DATA, SettingsPage.API_PROFILES, SettingsPage.USAGE),
    ),
    SettingsSidebarGroup(
        R.string.settings_group_dialogue,
        listOf(SettingsPage.CHAT, SettingsPage.VOICE, SettingsPage.PRESETS),
    ),
    SettingsSidebarGroup(
        R.string.settings_group_appearance_display,
        listOf(SettingsPage.APPEARANCE),
    ),
    SettingsSidebarGroup(
        null,
        listOf(SettingsPage.ABOUT),
    ),
)

internal val settingsSidebarRootPages: List<SettingsPage> =
    settingsSidebarGroups.flatMap { it.pages }

/** 侧栏总入口数：8 个页面入口 + 语言行 = 9。 */
internal const val SettingsSidebarLanguageEntries = 1
internal val settingsSidebarEntryCount: Int
    get() = settingsSidebarRootPages.size + SettingsSidebarLanguageEntries

/**
 * USAGE 的入口名 / 浮层标题：官方端点叫「账户余额 / Account balance」，
 * 非官方端点叫「用量统计 / Usage stats」（与根页 `BalanceRow` / 用量行一致）。
 */
internal fun settingsUsageLabelRes(officialDeepSeekEndpoint: Boolean): Int =
    if (officialDeepSeekEndpoint) R.string.settings_balance else R.string.settings_usage_only
