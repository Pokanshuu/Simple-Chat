package com.simplechat.app.ui.settings

import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.math.max
import kotlin.math.min

/*
 * 设置页的响应式分级与浮层几何（纯 Kotlin，无 Android/Compose UI 依赖，JVM 单测直接锁定）。
 *
 * 用户口径（平板/宽屏设置改造）：
 * - 手机/窄屏保持原全屏逐级设置；
 * - 平板/宽屏改成居中悬浮面板（背景压暗、圆角浮层、关闭按钮）；
 * - “空间显示不下时只显示第一级界面，响应式看情况来”；
 * - 双栏（≥840dp 且足够高）默认 USAGE；单栏（600–839dp）首屏是一级目录（ROOT）。
 *
 * 分级只看窗口尺寸（configuration.screenWidthDp / screenHeightDp / smallestScreenWidthDp），
 * 与 RootScreen 现有宽屏判定同一数据源；面板几何再按安全区/IME 后的实际可用尺寸收缩。
 */

/**
 * 设置页的三种呈现方式。
 *
 * [COMPACT] — 现状全屏逐级（手机竖/横屏、极矮分屏、可折叠外屏）。
 * [FLOATING_SINGLE] — 居中悬浮面板，单栏逐级；首屏是一级设置目录 `ROOT`，
 *   进入一级页后返回回目录，目录返回/关闭关闭浮层。
 * [FLOATING_TWO] — 居中悬浮面板，左栏目录 + 右栏内容；首屏 `USAGE`，
 *   子页返回只回父页，一级页返回/关闭关闭浮层。
 */
enum class SettingsLayoutMode {
    COMPACT,
    FLOATING_SINGLE,
    FLOATING_TWO,
}

/** 进入悬浮面板的最小窗口宽度；低于它走现状全屏。 */
internal const val SettingsCompactMinWidthDp = 600
/** 双栏悬浮面板的最小窗口宽度；600–839dp 仍是单栏浮层。 */
internal const val SettingsTwoColumnMinWidthDp = 840
/**
 * 悬浮面板要求的最短边下限。
 *
 * 横屏手机（如 720×360dp）和很矮的分屏窗口保留现状全屏：这时硬塞浮层
 * 只会得到一个上下被压扁的面板，且横屏手机本来就不是“平板/宽屏”。
 */
internal const val SettingsFloatingMinShortSideDp = 480

internal const val SettingsPanelMinMarginDp = 24f
/**
 * 悬浮面板左右边距占比。
 *
 * 用户反馈（平板双栏）：整块面板与右栏都偏宽、不协调——“右边栏完全可以窄一点”。
 * 10% 时 1100dp 窗口面板 880dp、右栏内容 672dp（卡片约 608dp）显得铺得太满；
 * 调到 14% 后 1100dp 窗口面板约 792dp、左栏 208dp、右栏约 584dp（内容列上限 560dp，
 * 卡片约 496dp），更接近 DSH 设置那种居中的紧凑对话框比例。
 */
internal const val SettingsPanelHorizontalMarginFraction = 0.14f
internal const val SettingsPanelVerticalMarginFraction = 0.08f
internal const val SettingsPanelMaxWidthSingleDp = 640f
internal const val SettingsPanelMaxWidthTwoDp = 840f
internal const val SettingsPanelMaxHeightDp = 880f
internal const val SettingsPanelSidebarWideThresholdDp = 760f
internal const val SettingsPanelSidebarWideDp = 208f
internal const val SettingsPanelSidebarCompactDp = 188f
internal const val SettingsContentMaxWidthCompactDp = 640f
/** 双栏右栏的内容列上限；比面板上限收得更窄，避免宽屏下卡片铺满整个右栏。 */
internal const val SettingsContentMaxWidthTwoColumnDp = 560f

/** 悬浮设置压暗整个聊天层（含常驻侧栏）的 scrim 透明度；壁纸仍然连续可见。 */
internal const val SettingsFloatingScrimAlphaLight = 0.42f
internal const val SettingsFloatingScrimAlphaDark = 0.55f

/**
 * 判定设置页呈现级别。
 *
 * @param widthDp 窗口宽度（`Configuration.screenWidthDp`）。
 * @param heightDp 窗口高度（`Configuration.screenHeightDp`）。
 * @param smallestWidthDp `Configuration.smallestScreenWidthDp`，默认取 min(width, height)。
 *
 * 最短边 = `min(widthDp, max(heightDp, smallestWidthDp))`：
 * - IME 弹出时 `screenHeightDp` 可能临时缩到 450 以下，而 `smallestScreenWidthDp` 仍是
 *   设备/窗口的短边（如 800）→ 用 `max(height, smallest)` 还原未收缩的短边，平板不会因
 *   输入法在“浮层 ↔ 全屏”之间跳；
 * - 真正的横屏手机（720×360）与矮分屏窗口，其 `smallestScreenWidthDp` 本身就是 360/400
 *   这类短边 → 仍回退 COMPACT；
 * - 不传 `smallestWidthDp` 时（JVM 测试的普通二维调用）它等于 `min(width, height)`，
 *   最短边退化为 `min(width, height)`，与断点表一致。
 */
internal fun settingsLayoutMode(
    widthDp: Int,
    heightDp: Int,
    smallestWidthDp: Int = min(widthDp, heightDp),
): SettingsLayoutMode {
    if (widthDp < SettingsCompactMinWidthDp) return SettingsLayoutMode.COMPACT
    val shortSide = min(widthDp, max(heightDp, smallestWidthDp))
    if (shortSide < SettingsFloatingMinShortSideDp) return SettingsLayoutMode.COMPACT
    return if (widthDp < SettingsTwoColumnMinWidthDp) {
        SettingsLayoutMode.FLOATING_SINGLE
    } else {
        SettingsLayoutMode.FLOATING_TWO
    }
}

/**
 * 悬浮面板的实际几何（dp）。[settingsPanelMetrics] 以安全区/IME 处理后的
 * 可用宽高为输入，保证面板不越过可用区域，也不被系统栏/键盘遮挡。
 */
internal data class SettingsPanelMetrics(
    val mode: SettingsLayoutMode,
    val horizontalMarginDp: Float,
    val verticalMarginDp: Float,
    val panelWidthDp: Float,
    val panelHeightDp: Float,
    val sidebarWidthDp: Float,
    val contentMaxWidthDp: Float,
) {
    val twoColumn: Boolean get() = mode == SettingsLayoutMode.FLOATING_TWO
    val sidebarVisible: Boolean get() = twoColumn
}

/**
 * 计算面板几何：左右各留 max(24dp, 14%W)，上下各留 max(24dp, 8%H)；
 * 单栏面板宽上限 640dp，双栏 840dp，高上限 880dp；左栏 208dp（面板 ≥760dp）
 * 或 188dp，避免 840dp 窗口下把右栏挤到没法读。右栏内容上限：单栏 640dp /
 * 双栏 560dp（在右栏里居中，宽屏下不再把卡片铺满整个右栏）。
 */
internal fun settingsPanelMetrics(
    availableWidthDp: Float,
    availableHeightDp: Float,
    mode: SettingsLayoutMode,
): SettingsPanelMetrics {
    val width = availableWidthDp.coerceAtLeast(0f)
    val height = availableHeightDp.coerceAtLeast(0f)
    val horizontalMargin = max(SettingsPanelMinMarginDp, width * SettingsPanelHorizontalMarginFraction)
    val verticalMargin = max(SettingsPanelMinMarginDp, height * SettingsPanelVerticalMarginFraction)
    val single = mode != SettingsLayoutMode.FLOATING_TWO
    val widthCap = if (single) SettingsPanelMaxWidthSingleDp else SettingsPanelMaxWidthTwoDp
    val panelWidth = min((width - 2f * horizontalMargin).coerceAtLeast(0f), widthCap)
    val panelHeight = min((height - 2f * verticalMargin).coerceAtLeast(0f), SettingsPanelMaxHeightDp)
    val sidebarWidth = if (panelWidth >= SettingsPanelSidebarWideThresholdDp) {
        SettingsPanelSidebarWideDp
    } else {
        SettingsPanelSidebarCompactDp
    }
    return SettingsPanelMetrics(
        mode = mode,
        horizontalMarginDp = horizontalMargin,
        verticalMarginDp = verticalMargin,
        panelWidthDp = panelWidth,
        panelHeightDp = panelHeight,
        sidebarWidthDp = sidebarWidth,
        contentMaxWidthDp = if (single) SettingsContentMaxWidthCompactDp else SettingsContentMaxWidthTwoColumnDp,
    )
}

/** 悬浮设置压暗整个聊天层（含宽屏侧栏）的 scrim 透明度；浅深两套各一档。 */
internal fun settingsFloatingScrimAlpha(dark: Boolean): Float =
    if (dark) SettingsFloatingScrimAlphaDark else SettingsFloatingScrimAlphaLight

/**
 * 设置页当前是否处于“已打开”状态，由 RootScreen 提供。
 *
 * 设置层为了首次打开不冷启动会提前预热挂载（此时为 `false`）；默认 `true`
 * 让直接挂载 `SettingsScreen` 的既有设备测试/预览保持“已打开”语义。
 * `SettingsScreen` 只在 `false → true` 的打开帧做默认页重置，Activity 重建
 * （rememberSaveable 恢复）不会再次重置。
 */
internal val LocalSettingsOverlayActive = staticCompositionLocalOf { true }
