package com.simplechat.app

import android.app.Instrumentation
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import com.simplechat.app.data.ChatRepository
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.db.AppDatabase
import com.simplechat.app.net.ChatApi
import com.simplechat.app.net.SseClient
import com.simplechat.app.net.anthropic.AnthropicApi
import com.simplechat.app.ui.ChatRootContent
import com.simplechat.app.ui.chat.ChatViewModel
import com.simplechat.app.ui.chat.ConversationMode
import com.simplechat.app.ui.chat.MessageStatus
import com.simplechat.app.ui.favorites.FavoritesViewModel
import com.simplechat.app.ui.history.HistoryViewModel
import com.simplechat.app.ui.settings.SettingsScreen
import com.simplechat.app.ui.theme.ApplySystemBarAppearance
import com.simplechat.app.ui.theme.MenuBackdropHost
import com.simplechat.app.ui.theme.SimpleChatTheme
import com.simplechat.app.ui.theme.ThemeMode
import com.simplechat.app.ui.theme.UiStylePreset
import dev.simpleui.android.LiquidSettings
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Production shell frame timing for chat -> settings/favorites and back.
 *
 * This is a benchmark, not a screenshot test: it must stay small and use the
 * same ChatRootContent, SettingsScreen and history state as the app. The
 * report is intentionally one line per scenario so before/after logs can be
 * diffed and thresholds can be added at the call site.
 */
internal object ShellPerformanceRegression {
    private data class Sample(
        val totalNs: Long,
        val drawNs: Long,
        val layoutNs: Long,
        val inputNs: Long,
        val animationNs: Long,
        val syncNs: Long,
        val gpuNs: Long,
        val swapNs: Long,
        val delayNs: Long,
        val vsyncSlipNs: Long,
    )

    private fun percentile(sorted: List<Long>, p: Double): Long {
        if (sorted.isEmpty()) return 0L
        val rank = kotlin.math.ceil(p * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    private fun ms(ns: Long): String = String.format(Locale.US, "%.2f", ns / 1_000_000.0)
    private fun triplet(values: List<Long>): String {
        val sorted = values.sorted()
        return "${ms(percentile(sorted, .50))}/${ms(percentile(sorted, .90))}/${ms(percentile(sorted, .95))}"
    }

    suspend fun run(test: Instrumentation, passed: (String) -> Unit, variant: String) {
        val liquid = variant.contains("liquid")
        val dark = variant.contains("dark")
        // Diagnostic only: collect every scenario's metrics without letting a
        // single failed gate abort the remaining measurements. Default runs
        // still enforce the gates exactly as before.
        val relaxedGates = variant.contains("relaxed")
        val fixture = File(test.targetContext.cacheDir, "shell-perf-${SystemClock.uptimeMillis()}").apply { mkdirs() }
        val context = object : ContextWrapper(test.targetContext) {
            override fun getApplicationContext() = this
            override fun getFilesDir() = fixture
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = SettingsStore(context, PreferenceDataStoreFactory.create(scope = scope) {
            File(fixture, "settings.preferences_pb")
        })
        store.setUiStyle(if (liquid) "LIQUID" else "SIMPLE")
        store.setThemeMode(if (dark) "DARK" else "LIGHT")
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repo = ChatRepository(db, context)
        val client = ChatApi.defaultClient().newBuilder().addInterceptor { error("Shell performance test must not send network requests") }.build()
        val json = ChatApi.defaultJson()
        repeat(32) { index ->
            repo.createConversation(ConversationMode.CREATIVE, "DEEPSEEK", "deepseek-flash", title = "History performance row ${index + 1}")
        }
        val current = repo.createConversation(ConversationMode.CREATIVE, "DEEPSEEK", "deepseek-flash", title = "Performance active thread")
        repeat(18) { index ->
            val question = repo.appendUserMessage(
                current,
                "Performance fixture question ${index + 1}. " + "A realistic paragraph with enough text to wrap across two lines. ".repeat(4),
            )
            val reply = repo.beginAssistantMessage(current, question.id)
            repo.finishMessage(reply, "Performance fixture reply ${index + 1}. " + "Words and punctuation, kept deliberately modest. ".repeat(8), null, MessageStatus.DONE)
        }
        val chat = withContext(Dispatchers.Main) {
            ChatViewModel(ChatApi(client, SseClient(client, json), AnthropicApi(client, json), json), store, repo, "shell-perf")
                .apply { openConversation(current) }
        }
        val history = withContext(Dispatchers.Main) { HistoryViewModel(repo, store) }
        val favorites = withContext(Dispatchers.Main) { FavoritesViewModel(repo, store) }
        val activity = test.startActivitySync(Intent(test.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val automation = test.uiAutomation

        fun find(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
            if (Build.VERSION.SDK_INT >= 33) automation.clearCache()
            fun visit(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                if (Build.VERSION.SDK_INT < 33 && !node.refresh()) return null
                if (node.isVisibleToUser && predicate(node)) return node
                for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it)?.let { hit -> return hit } }
                return null
            }
            return automation.rootInActiveWindow?.let(::visit)
        }
        suspend fun node(name: String, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo =
            try {
                withTimeout(10_000) {
                    var result = find(predicate)
                    while (result == null) {
                        delay(50)
                        result = find(predicate)
                    }
                    result
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                throw AssertionError("Missing $name ($variant)", e)
            }
        fun label(id: Int) = activity.getString(id)
        fun matches(n: AccessibilityNodeInfo, text: String) = n.text?.toString() == text || n.contentDescription?.toString() == text
        suspend fun named(id: Int) = node(label(id)) { matches(it, label(id)) }
        suspend fun text(value: String) = node(value) { matches(it, value) }
        fun action(n: AccessibilityNodeInfo) = generateSequence(n) { it.parent }.first { it.isClickable }
        suspend fun tap(n: AccessibilityNodeInfo) {
            check(action(n).performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Could not click $n" }
            delay(360)
        }
        suspend fun back() {
            test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            delay(480)
        }
        suspend fun drawer() {
            tap(named(R.string.topbar_history))
            named(R.string.history_manage_selection)
            delay(180)
        }
        suspend fun swipeHistoryOpen() {
            val view = Rect().also { activity.window.decorView.getWindowVisibleDisplayFrame(it) }
            val startY = view.exactCenterY()
            val density = activity.resources.displayMetrics.density
            val fromX = 24f * density
            val toX = view.width() * .68f
            val started = SystemClock.uptimeMillis()
            for (i in 0..20) {
                val phase = when (i) { 0 -> MotionEvent.ACTION_DOWN; 20 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                val event = MotionEvent.obtain(started, SystemClock.uptimeMillis(), phase, fromX + (toX - fromX) * i / 20f, startY, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
                delay(16)
            }
        }

        val samples = LinkedBlockingQueue<Sample>()
        val metricsThread = HandlerThread("shell-perf-metrics").apply { start() }
        val metricsHandler = Handler(metricsThread.looper)
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            if (total >= 0L) {
                samples.add(Sample(
                    totalNs = total,
                    drawNs = metrics.getMetric(FrameMetrics.DRAW_DURATION),
                    layoutNs = metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION),
                    inputNs = metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION),
                    animationNs = metrics.getMetric(FrameMetrics.ANIMATION_DURATION),
                    syncNs = metrics.getMetric(FrameMetrics.SYNC_DURATION),
                    // Attribute the large TOTAL-vs-UI-phase gap: GPU wait,
                    // buffer swap and vsync scheduling. -1 = unsupported.
                    gpuNs = metrics.getMetric(FrameMetrics.GPU_DURATION),
                    swapNs = metrics.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION),
                    delayNs = metrics.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION),
                    vsyncSlipNs = metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP) -
                        metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP),
                ))
            }
        }

        suspend fun measure(name: String, block: suspend () -> Unit) {
            samples.clear()
            var attached = false
            try {
                test.runOnMainSync { activity.window.addOnFrameMetricsAvailableListener(listener, metricsHandler) }
                attached = true
                block()
            } finally {
                if (attached) test.runOnMainSync { activity.window.removeOnFrameMetricsAvailableListener(listener) }
                val drained = CountDownLatch(1)
                check(metricsHandler.post { drained.countDown() })
                check(drained.await(3, TimeUnit.SECONDS))
            }
            val slice = generateSequence { samples.poll() }.toList()
            check(slice.isNotEmpty()) { "No frames captured for $name" }
            val total = slice.map { it.totalNs }
            val over16 = total.count { it > 16_700_000L }
            val over33 = total.count { it > 33_000_000L }
            val over50 = total.count { it > 50_000_000L }
            // Measured on API34 software-rendered 540x1200 emulator. These are
            // regression ceilings, not the 16.7ms frame budget: Simple itself
            // settles at ~20-45ms p50 there. A Liquid-only regression (the old
            // 85-500ms single frames) must fail loudly.
            if (!name.contains("probe")) {
                val sortedTotal = total.sorted()
                val p50 = percentile(sortedTotal, .50) / 1_000_000.0
                val p90 = percentile(sortedTotal, .90) / 1_000_000.0
                val p95 = percentile(sortedTotal, .95) / 1_000_000.0
                val (maxP50, maxP90, maxP95) = if (name.startsWith("cold_")) {
                    // First Settings composition on a cold software-rendered
                    // emulator has one or two compilation frames; p50 stays the
                    // real gate (observed 34-50ms) while p90 fluctuates 84-115ms.
                    Triple(70.0, 130.0, 200.0)
                } else {
                    // p95 of a ~20-frame sample is effectively the worst frame;
                    // one post-reboot scheduling outlier must not fail the gate
                    // when p50/p90 stay inside the budget (observed 36.66/85.39
                    // with one 140.81ms sample; another run 42.08/69.50 with one
                    // 167.88ms sample). p50/p90 remain the real guards; p95 only
                    // catches a genuinely broken tail (old regressions were
                    // 250-500ms frames). Single-frame k6 scheduling outliers on
                    // the emulator are not a Liquid signal.
                    Triple(55.0, 110.0, 200.0)
                }
                if (!relaxedGates) {
                    check(p50 <= maxP50 && p90 <= maxP90 && p95 <= maxP95) {
                        "SHELL_PERF gate failed for $name: p50/p90/p95=%.2f/%.2f/%.2f ms (limits %.0f/%.0f/%.0f)".format(
                            Locale.US, p50, p90, p95, maxP50, maxP90, maxP95,
                        )
                    }
                } else if (p50 > maxP50 || p90 > maxP90 || p95 > maxP95) {
                    passed("SHELL_PERF_GATE_WOULD_FAIL $name p50/p90/p95=%.2f/%.2f/%.2f (limits %.0f/%.0f/%.0f)".format(
                        Locale.US, p50, p90, p95, maxP50, maxP90, maxP95,
                    ))
                }
            }
            passed(
                "SHELL_PERF $name frames=${slice.size} ms p50/p90/p95 TOTAL=${triplet(total)} " +
                    "DRAW=${triplet(slice.map { it.drawNs }.filter { it >= 0 })} " +
                    "LAYOUT=${triplet(slice.map { it.layoutNs }.filter { it >= 0 })} " +
                    "INPUT=${triplet(slice.map { it.inputNs }.filter { it >= 0 })} " +
                    "ANIM=${triplet(slice.map { it.animationNs }.filter { it >= 0 })} " +
                    "SYNC=${triplet(slice.map { it.syncNs }.filter { it >= 0 })} " +
                    "GPU=${triplet(slice.map { it.gpuNs }.filter { it >= 0 })} " +
                    "SWAP=${triplet(slice.map { it.swapNs }.filter { it >= 0 })} " +
                    "DELAY=${triplet(slice.map { it.delayNs }.filter { it >= 0 })} " +
                    "VSLIP=${triplet(slice.map { it.vsyncSlipNs }.filter { it >= 0 })} " +
                    ">16.7=$over16 >33=$over33 >50=$over50",
            )
        }

        try {
            test.runOnMainSync {
                activity.setContent {
                    val saved = store.flow.collectAsState(initial = null).value
                    SimpleChatTheme(
                        themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT,
                        uiStyle = saved?.let { UiStylePreset.fromId(it.uiStyleId) } ?: if (liquid) UiStylePreset.LIQUID else UiStylePreset.SIMPLE,
                        inputStyle = com.simplechat.app.ui.theme.InputStylePreset.fromId(saved?.inputStyleId),
                        liquidSettings = LiquidSettings.panels(saved?.floatingGlass ?: 0f,
                            saved?.wallpaperPanelAlpha ?: LiquidSettings.MinPanelOpacity),
                    ) {
                        ApplySystemBarAppearance()
                        MenuBackdropHost {
                            Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                                ChatRootContent(chat, history, favorites) { _, onBack ->
                                    SettingsScreen(onBack = onBack, modifier = Modifier, store = store, repository = repo)
                                }
                            }
                        }
                    }
                }
            }
            text("Performance active thread")
            delay(800)

            // Cold first visit: the first Settings composition is what a user sees
            // when opening settings after launch, before any route is retained.
            drawer()
            val coldSettings = action(named(R.string.settings_title))
            measure("cold_chat_to_settings") {
                check(coldSettings.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                delay(600)
            }
            named(R.string.settings_appearance)
            delay(120)
            measure("cold_settings_to_chat") {
                test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                delay(600)
            }
            text("Performance active thread")
            delay(400)

            // Warm up every route and read path once; measured rounds start after.
            drawer()
            tap(named(R.string.settings_title))
            named(R.string.settings_appearance)
            back()
            text("Performance active thread")
            delay(500)

            if (variant.contains("favoritesOnly")) {
                // Profiling/sampling mode: keep only Favorites transitions hot.
                repeat(6) { round ->
                    drawer()
                    val favoriteButton = action(named(R.string.favorites_title))
                    measure("favorites_probe_open_r${round + 1}") {
                        check(favoriteButton.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                        delay(520)
                    }
                    // Profiling mode may mount a reduced Favorites probe; do not
                    // require its empty-state semantics here.
                    measure("favorites_probe_close_r${round + 1}") {
                        test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                        delay(520)
                    }
                    text("Performance active thread")
                    delay(100)
                }
                return
            }

            repeat(2) { round ->
                drawer()
                val settings = action(named(R.string.settings_title))
                measure("chat_to_settings_r${round + 1}") {
                    check(settings.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    delay(560)
                }
                named(R.string.settings_appearance)
                delay(120)
                measure("settings_to_chat_r${round + 1}") {
                    test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                    delay(560)
                }
                text("Performance active thread")
                delay(160)
            }

            drawer()
            val favoritesNode = action(named(R.string.favorites_title))
            measure("chat_to_favorites") {
                check(favoritesNode.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                delay(560)
            }
            named(R.string.favorites_empty)
            delay(120)
            measure("favorites_to_chat") {
                test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                delay(560)
            }
            text("Performance active thread")
            delay(160)

            // Real swipe from the left edge once the prepared underlays are settled.
            measure("history_swipe_open") {
                swipeHistoryOpen()
                delay(650)
            }
            named(R.string.history_manage_selection)
            delay(150)
            measure("history_swipe_close") {
                test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                delay(600)
            }
            text("Performance active thread")
            delay(200)
            measure("history_swipe_open_again") {
                swipeHistoryOpen()
                delay(650)
            }
            named(R.string.history_manage_selection)
            delay(150)
            test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            delay(600)

            // Opening the history layer via its real top-bar button exercises the
            // same production underlay the swipe gesture reveals.
            val historyButton = action(named(R.string.topbar_history))
            measure("chat_to_history") {
                check(historyButton.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                delay(560)
            }
            named(R.string.history_manage_selection)
            delay(150)
            measure("history_to_chat") {
                test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                delay(560)
            }
            text("Performance active thread")
        } finally {
            test.runOnMainSync {
                activity.finish()
                chat.viewModelScope.cancel()
                history.viewModelScope.cancel()
                favorites.viewModelScope.cancel()
            }
            scope.cancel()
            db.close()
            fixture.deleteRecursively()
            metricsThread.quitSafely()
        }
    }
}
