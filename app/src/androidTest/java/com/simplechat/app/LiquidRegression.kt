package com.simplechat.app

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.chat.*
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Production surfaces with offline sample messages, no user data or settings changes. */
internal object LiquidRegression {
    suspend fun run(test: Instrumentation, passed: (String) -> Unit) {
        val activity = test.startActivitySync(Intent(test.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val automation = test.uiAutomation
        val bounds = AtomicReference(Rect.Zero)
        var dark by mutableStateOf(false)
        var menu by mutableStateOf(false)
        var panel by mutableStateOf(false)
        val draft = TextFieldState("那蓝调时刻呢？")
        val messages = listOf(
            UiMessage("q", MessageRole.USER, "海边的日落，怎么拍才好看？"),
            UiMessage("a", MessageRole.ASSISTANT, "提前半小时到海边，找一片退潮后还留着薄水的沙滩。把镜头放低，让天空在脚下再出现一次。", parentId = "q"),
            UiMessage("q2", MessageRole.USER, "只带手机也可以吗？"),
            UiMessage("a2", MessageRole.ASSISTANT, "可以。先把手机切到 **1× 主摄**，再试试这三个角度：\n\n- **逆光剪影**：等人走进夕阳的倒影里。\n- **低机位**：贴近水面，拍浪花退去的纹路。\n- **留白**：把海平线放在画面下三分之一。", parentId = "q2"),
        )
        suspend fun capture(name: String, settle: Long = 800): Bitmap {
            delay(settle)
            test.waitForIdleSync()
            val image = checkNotNull(automation.takeScreenshot())
            File(activity.cacheDir, "liquid-$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            return image
        }
        try {
            test.runOnMainSync {
                activity.setContent {
                    val night = dark
                    SimpleChatTheme(themeMode = if (night) ThemeMode.DARK else ThemeMode.LIGHT, uiStyle = UiStylePreset.LIQUID) {
                        ApplySystemBarAppearance()
                        MenuBackdropHost {
                            val header = rememberBackdropSource(rememberLiveBlurAvailable())
                            val scene = rememberBackdropSource(rememberLiveBlurAvailable())
                            Box(Modifier.fillMaxSize()) {
                                Box(Modifier.matchParentSize().recordBackdrop(header).drawBehind { liquidSky(night) })
                                Column(Modifier.fillMaxSize().navigationBarsPadding()) {
                                    CompositionLocalProvider(LocalBackdropSource provides header) {
                                        ChatTopBar("海边摄影手记", { menu = true }, {})
                                    }
                                    CompositionLocalProvider(LocalBackdropSource provides scene) {
                                        Box(Modifier.fillMaxSize()) {
                                            Box(Modifier.fillMaxSize().backdropSource(scene) { liquidSky(night) }) {
                                                MessageList(messages, Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp, 22.dp, 18.dp, 220.dp))
                                            }
                                            Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)) {
                                                InputBar(fieldState = draft, expanded = false, onToggleExpanded = {},
                                                    thinkingEnabled = true, thinkingPanelOpen = panel, onOpenThinkingPanel = { panel = !panel },
                                                    settingsPanelOpen = false, onOpenSettingsPanel = {}, streaming = false, onSend = {}, onStop = {},
                                                    onAttachClick = {}, contextStats = ContextStats(0, 0, 0, 0, 0, null, null, null, false),
                                                    statsPanelOpen = false, onOpenStatsPanel = {}, panelExpanded = panel,
                                                    modifier = Modifier.onGloballyPositioned { bounds.set(it.boundsInWindow()) })
                                                InputPanel(visible = panel) {
                                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                                        androidx.compose.material3.Text("联网搜索", Modifier.weight(1f))
                                                        com.simplechat.app.ui.common.AppSwitch(true, {})
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                Box(Modifier.statusBarsPadding().padding(start = 24.dp).size(48.dp)) {
                                    AppMenu(expanded = menu, onDismissRequest = { menu = false }, alignEnd = false) {
                                        AppMenuItem("复制内容") {}
                                        AppMenuItem("从这里新建对话") {}
                                        AppMenuItem("分享") {}
                                    }
                                }
                            }
                        }
                    }
                }
            }
            withTimeout(12000) { while (bounds.get().isEmpty) delay(50) }
            val before = capture("light", 1500)
            val r = bounds.get()
            val t = SystemClock.uptimeMillis()
            fun pointer(action: Int) {
                val event = MotionEvent.obtain(t, SystemClock.uptimeMillis(), action,r.center.x, r.bottom - r.height * .29f, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
            }
            pointer(MotionEvent.ACTION_DOWN)
            val pressed = try { capture("pressed", 195) } finally { pointer(MotionEvent.ACTION_CANCEL) }
            var changed = 0
            for (y in r.top.toInt() until r.bottom.toInt() step 5) for (x in r.left.toInt() until r.right.toInt() step 5) {
                if (pressed.getPixel(x,y) != before.getPixel(x,y)) changed++
            }
            before.recycle()
            pressed.recycle()
            check(changed > 20) { "Missing press response ($changed samples)" }
            passed("Touch light changed $changed samples in the composer")
            test.runOnMainSync { panel = true }
            capture("panel").recycle()
            test.runOnMainSync { panel = false; dark = true }
            val nightShot = capture("dark", 1300)
            test.runOnMainSync { menu = true }
            val popup = capture("menu", 2400)
            var menuChanges = 0
            for (y in popup.height / 8 until popup.height / 3 step 6) {
                for (x in popup.width / 8 until popup.width / 2 step 6) {
                    if (popup.getPixel(x,y) != nightShot.getPixel(x,y)) menuChanges++
                }
            }
            popup.recycle()
            nightShot.recycle()
            check(menuChanges > 250) { "Popup not visible: $menuChanges samples" }
            passed("Menu changed $menuChanges samples over the conversation")
            check(draft.text.toString() == "那蓝调时刻呢？")
            passed("Liquid chat, panel, dark mode and popup rendered; draft retained")
        } finally { test.runOnMainSync { activity.finish() } }
    }
}
