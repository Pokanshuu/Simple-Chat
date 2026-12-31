package com.simplechat.app.ui.theme

import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/**
 * 系统栏（状态栏 / 导航栏，含 MIUI · HyperOS 的「小白条」）跟着**本 App 的主题**走，
 * 并且**不许系统在导航栏后面自己补底**。
 *
 * ### 为什么需要额外做这件事
 *
 * `enableEdgeToEdge()` 只负责「让布局伸到系统栏后面」，剩下两件它按**系统**的来：
 *
 * 1. **系统栏图标的明暗**取自 `detectDarkMode(resources)`，也就是系统的深浅。
 *    本 App 的主题模式是独立的（设置页可强制浅色 / 深色），于是「系统浅色 + App 深色」
 *    时状态栏图标和「小白条」会反色 —— 深色底上一排看不见的图标。
 *
 * 2. **导航栏的对比度兜底**。API 29–34 上走 AndroidX 的 `EdgeToEdgeApi29.setUp`，
 *    它按导航栏样式的 `nightMode` 写 `window.isNavigationBarContrastEnforced = (nightMode == MODE_NIGHT_AUTO)`；
 *    API 35+ 的 `EdgeToEdgeApi35` 同样按这个布尔值决定要不要叠 `ProtectionLayout` 的保护色。
 *    而 `SystemBarStyle.auto(...)` 的 `nightMode` 就是 `MODE_NIGHT_AUTO`(0)，
 *    于是这句被设成 **true** —— 系统（App 进程里的 DecorView）就获准往导航栏后面加一层
 *    `0xE6FFFFFF`（浅色）/ `0x801B1B1B`（深色）的对比度遮罩。
 *    三键导航下这就是底部那条「跟界面对不上」的浅色/深色带（用户在浅色 + 壁纸 + 平板设置
 *    浮层下实测到 `242,242,244`，正是 `0xE6FFFFFF` 以 90% 不透明度盖在压暗后的壁纸/聊天上）。
 *    官方文档也明说：要一个透明的导航栏，就把 `isNavigationBarContrastEnforced` 设成 false。
 *
 * ### 现在的做法（三层保险）
 *
 * 1. **样式不再用 `auto`**：直接按 App 深浅给 `SystemBarStyle.light(...)` / `dark(...)`。
 *    这样 `enableEdgeToEdge()` 自己算出来的 `nightMode` 就不是 0，它*自己*会把
 *    `isNavigationBarContrastEnforced` 写成 false（API 29+ 字节码已核对），
 *    不依赖「先 enableEdgeToEdge 打开兜底、再手动关掉」的顺序。
 *    系统栏颜色仍是全透明，图标明暗仍跟 App 主题。
 * 2. **显式再关一遍**两个对比度开关 + 去掉导航栏分割线（不让调用顺序/厂商差异影响结果）。
 * 3. **多处重施**：`SideEffect`（主题/重组）、配置与安全区 insets 变化（`LaunchedEffect`）、
 *    `ON_RESUME`、窗口重新获得焦点（对话框 / 系统面板 / 输入法 / 切后台回来）。
 *    这样「系统或某个窗口操作把窗口属性重设回去」的竞态不会把浅色带留在屏幕上；
 *    平板浮层开关时由 [ReassertSystemBarAppearance] 再补一次。
 *
 * ### 为什么放在 `SideEffect` + `ON_RESUME` 里，而不是 `onCreate` 调一次
 *
 * 主题在设置页随时可改，改完必须重新施加。`SideEffect` 每次重组都跑，`dark` 一变就重来一遍；
 * 它设的都是几个窗口属性，重设的代价可以忽略。
 *
 * `ON_RESUME` 那一遍是**竞态兜底**（真机：澎湃 OS3 上「换语言后状态栏不沉浸」）：
 * 换语言 = `recreate()`，系统会在重建 / resume 前后把窗口属性重设回它那套
 * （`decorFitsSystemWindows`、对比度兜底），而那次重设落在最后一次 `SideEffect`
 * **之后**，界面又是静止的设置页、没有下一次重组来纠正 —— 就停在"不沉浸"上；
 * 冷启动时序不同，退出重进反而正常。resume 是重建 / 切后台回来 / 跳出去再回来
 * 都必然经过的点，在它之后重施一遍就能赢下这场竞态，再补一帧 `decorView.post`
 * 兜住"重设发生在 resume 之后一拍"的时序。
 *
 * 导航栏这条带子还要多防两类时机：
 * - **旋转 / `wm size` / 分屏 / 三键↔手势切换**：清单里声明了 `configChanges`，Activity 不会重建，
 *   既不会走 `onCreate` 也不一定再走 `ON_RESUME`；所以读 `LocalConfiguration` 与
 *   `WindowInsets.navigationBars`，一变就重施。这里刻意不读 `safeDrawing`/IME insets：
 *   输入法动画期间 insets 可能逐帧变化，会让本 composable 每帧重施窗口属性。
 * - **窗口重新拿回焦点**：全屏 Dialog / 系统面板 / 输入法收起后，DecorView 会重排 color view；
 *   焦点回调里重施一遍（并 `post` 一帧），避免停在对比度兜底的版本上。
 *
 * ### 布局侧的前提（这里不负责）
 *
 * 只把系统栏变透明还不够，**内容必须真的铺到它后面**：各页面根容器已经是
 * `fillMaxSize()` + 自己的底色（如 `ChatScreen` 的 `pageBackground`），
 * 底部再按 `navigationBarsPadding()` 主动避让。三条缺一不可。
 */
@Composable
fun ApplySystemBarAppearance() {
    val dark = LocalIsDarkTheme.current
    val activity = LocalActivity.current as? ComponentActivity ?: return

    /*
     * 让本 composable 跟着配置与导航栏 insets 重组：
     * 旋转 / 改分辨率或密度 / 三键↔手势 / 导航栏显隐都会换一份值；
     * 下面的 LaunchedEffect 据此重施窗口属性（见类注释「旋转 / wm size / 分屏」）。
     */
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val navigationBarInsets = WindowInsets.navigationBars
    val insetsKey = with(density) {
        listOf(
            navigationBarInsets.getLeft(this, layoutDirection),
            navigationBarInsets.getTop(this),
            navigationBarInsets.getRight(this, layoutDirection),
            navigationBarInsets.getBottom(this),
        )
    }

    SideEffect { applySystemBarAppearance(activity, dark) }

    LaunchedEffect(configuration, insetsKey) {
        applySystemBarAppearance(activity, dark)
    }

    // 竞态兜底：resume / 窗口重新获得焦点时重施一遍（机制见类注释「ON_RESUME 那一遍」）
    val latestDark by rememberUpdatedState(dark)
    DisposableEffect(activity) {
        val decorView = activity.window.decorView
        val reapply = {
            applySystemBarAppearance(activity, latestDark)
            // 兜住"重设发生在回调之后一拍"的时序
            decorView.post { applySystemBarAppearance(activity, latestDark) }
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) reapply()
        }
        activity.lifecycle.addObserver(lifecycleObserver)

        // 全屏 Dialog / 系统面板 / IME 关闭后窗口重新拿到焦点时再校一次。
        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (hasFocus) reapply()
        }
        decorView.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)

        onDispose {
            activity.lifecycle.removeObserver(lifecycleObserver)
            decorView.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
        }
    }
}

/**
 * 在路由 / 浮层状态切换时补一次系统栏重施（由 `RootScreen` 在 `route` / 布局模式变化时调用）。
 *
 * 平板设置浮层、全屏设置、收藏页之间的切换不一定会改 insets 或触发 resume，
 * 但会重排整棵页面层；这里只按 `key` 触发一次，不做每帧工作。
 */
@Composable
fun ReassertSystemBarAppearance(key: Any?) {
    val dark = LocalIsDarkTheme.current
    val activity = LocalActivity.current as? ComponentActivity ?: return
    LaunchedEffect(key, dark) { applySystemBarAppearance(activity, dark) }
}

/**
 * `MainActivity.onCreate` 在 `setContent` 之前先把窗口设成 edge-to-edge 的入口。
 *
 * 与 [ApplySystemBarAppearance] 同一套样式（全透明 + 关对比度兜底），初始深浅先跟系统
 * `uiMode`；Compose 首帧组合后由 [ApplySystemBarAppearance] 按 App 主题再校一次。
 * 这样从窗口创建到首帧之间也不会出现 `enableEdgeToEdge()` 默认 `auto` 样式带来的
 * 对比度兜底被打开、随后才被关掉的空档。
 */
internal fun applyInitialSystemBarAppearance(activity: ComponentActivity) {
    val uiMode = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    applySystemBarAppearance(activity, dark = uiMode == Configuration.UI_MODE_NIGHT_YES)
}

/** 施加系统栏样式。`SideEffect`、`ON_RESUME`、焦点/配置/insets 重施共用这一份，别让几处各写一遍。 */
private fun applySystemBarAppearance(activity: ComponentActivity, dark: Boolean) {
    val window = activity.window

    activity.enableEdgeToEdge(
        statusBarStyle = transparentBar(dark),
        navigationBarStyle = navigationBar(dark),
    )

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        /*
         * 两个对比度兜底都关掉：系统给系统栏垫的「半透明底」正是肉眼看到的
         * 「不沉浸」。上面的 light()/dark() 样式已让 AndroidX 自己写 false，
         * 这里显式再写一遍，不依赖调用顺序，也覆盖厂商自己重设的情况。
         */
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
    }

    // MIUI 还会在导航栏上沿画一条 1px 的分割线，一并去掉
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        window.navigationBarDividerColor = Color.TRANSPARENT
    }
}

/**
 * 状态栏：任何版本都透明（内容从它后面铺过去），明暗跟随 App 主题。
 *
 * 用 `light()` / `dark()` 而不是 `auto(..., detectDarkMode)`：两者颜色都是透明，
 * 但前者的 `nightMode` 不是 0，`enableEdgeToEdge()` 不会顺手打开导航栏对比度兜底。
 */
private fun transparentBar(dark: Boolean): SystemBarStyle =
    if (dark) {
        SystemBarStyle.dark(Color.TRANSPARENT)
    } else {
        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
    }

/*
 * API 29 以下给导航栏垫的那层遮罩。
 *
 * 就是 AndroidX `EdgeToEdge` 里 `DefaultLightScrim` / `DefaultDarkScrim` 的值 ——
 * 那两个常量是 private，只能照抄（`Color.argb(0xe6, 0xFF,0xFF,0xFF)` / `Color.argb(0x80, 0x1b,0x1b,0x1b)`）。
 */
private const val LegacyLightScrim = 0xE6FFFFFF.toInt()
private const val LegacyDarkScrim = 0x801B1B1B.toInt()

/**
 * 导航栏。
 *
 * API 29 起一律透明 —— 那时系统栏本来就在内容后面，且 `light()/dark()` 样式会让
 * `enableEdgeToEdge()` 自己把 `isNavigationBarContrastEnforced` 写 false。
 *
 * API 29 以下（minSdk 26）**保留上面那层遮罩**：那时的三键导航键是画在导航栏底色上的，
 * 全透明会让它在浅色页面里彻底消失。这层遮罩只在这个区间存在，不影响新系统上的沉浸效果；
 * 这里同样用 `light()/dark()` 按 App 主题显式选遮罩，不再走 `detectDarkMode`。
 */
private fun navigationBar(dark: Boolean): SystemBarStyle =
    when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> transparentBar(dark)
        dark -> SystemBarStyle.dark(LegacyDarkScrim)
        else -> SystemBarStyle.light(LegacyLightScrim, LegacyDarkScrim)
    }
