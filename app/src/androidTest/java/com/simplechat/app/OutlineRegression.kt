package com.simplechat.app

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.simplechat.app.ui.chat.*
import com.simplechat.app.ui.theme.SimpleChatTheme
import com.simplechat.app.ui.theme.ThemeMode
import kotlinx.coroutines.*
import java.io.File

/** Uses real Android pointer dispatch with the production message list and overlay.
 * No provider, history, preferences or database fixtures are needed. */
internal object OutlineRegression {
    suspend fun run(test: Instrumentation, passed: (String) -> Unit) {
        val activity = test.startActivitySync(Intent(test.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val automation = test.uiAutomation
        val labels = listOf("周末去哪里散步？", "帮我安排路线", "带什么镜头？", "整理一份清单", "日落前回到车站", "下雨怎么办？")
        val replies = listOf("可以沿着河岸走一段，从旧街区出发，途经植物园，再到桥边看日落。", "建议午后出发。先去旧街区，再沿步道向西，最后在桥边休息。", "带一支轻便的定焦镜头就够了。", "水、充电宝、轻便雨衣和相机。", "最后一段预留半小时，步行到车站。", "可以改去美术馆。")
        var revision by mutableIntStateOf(0)
        var dark by mutableStateOf(false)
        lateinit var sheet: MessageIndexDragState
        lateinit var horizontal: ScrollState
        var ready = false
        var jumped: String? = null
        lateinit var viewport: Rect
        fun find(node: AccessibilityNodeInfo?, text: String): AccessibilityNodeInfo? {
            node ?: return null
            if (node.isVisibleToUser && node.text?.toString() == text) {
                val bounds = Rect().also { node.getBoundsInScreen(it) }
                if (bounds.left > viewport.width() * 0.63f && bounds.width() > 0) return node
            }
            for (i in 0 until node.childCount) find(node.getChild(i), text)?.let { return it }
            return null
        }
        suspend fun await(description: String, predicate: () -> Boolean) {
            withTimeout(8000) {
                while (!withContext(Dispatchers.Main) { predicate() }) delay(30)
            }
            passed(description)
        }
        suspend fun row(text: String): Rect = withTimeout(8000) {
            var node = find(automation.rootInActiveWindow, text)
            while (node == null) { delay(50); node = find(automation.rootInActiveWindow, text) }
            Rect().also { node.getBoundsInScreen(it) }
        }
        suspend fun touch(x: Float, y: Float, end: Float = x, cancel: Boolean = false, hold: suspend () -> Unit = {}) {
            val down = SystemClock.uptimeMillis()
            fun send(action: Int, pos: Float) {
                val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, pos, y, 0)
                e.source = InputDevice.SOURCE_TOUCHSCREEN
                try { check(automation.injectInputEvent(e, true)) } finally { e.recycle() }
            }
            send(MotionEvent.ACTION_DOWN, x)
            try {
                hold()
                if (x != end) for (i in 1..8) { delay(18); send(MotionEvent.ACTION_MOVE, x + (end - x) * i / 8) }
            } finally { send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, end) }
            test.waitForIdleSync()
        }
        fun capture(name: String) {
            val shot = checkNotNull(automation.takeScreenshot())
            try {
                File(activity.cacheDir, "outline-$name.png").outputStream().use { check(shot.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { shot.recycle() }
        }
        try {
            test.runOnMainSync {
                activity.setContent {
                    SimpleChatTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT) {
                        val messages = remember(revision) {
                            labels.flatMapIndexed { i, label -> listOf(
                                UiMessage("q$i-$revision", MessageRole.USER, if (revision != 0 && i == 1) "换一条路线" else label),
                                UiMessage("a$i", MessageRole.ASSISTANT, replies[i], parentId = "q$i-$revision"),
                            ) }
                        }
                        val entries = rememberMessageIndexEntries(messages, "fixture", revision, setOf("a1"))
                        val drag = rememberMessageIndexDragState()
                        val scroll = rememberScrollState()
                        SideEffect { sheet = drag; horizontal = scroll; ready = true }
                        val state = rememberLazyListState()
                        val rows = messageListEntries(messages, false)
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding().messageIndexDrag(drag)) {
                            MessageList(messages, Modifier.fillMaxSize(), rows = rows, listState = state)
                            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().fillMaxHeight(.12f)
                                .preferHorizontalScroll().horizontalScroll(scroll)) {
                                Spacer(Modifier.width(1800.dp).fillMaxHeight())
                            }
                            MessageIndexOverlay(drag, entries, state, { entry -> jumped = entry.id; drag.collapse() }, Modifier.fillMaxSize(), rows)
                        }
                    }
                }
            }
            await("measured outline") { ready && sheet.panelWidthPx > 0f }
            test.runOnMainSync { viewport = Rect().also { activity.window.decorView.getWindowVisibleDisplayFrame(it) } }
            val w = viewport.width().toFloat()
            val y = viewport.exactCenterY()
            touch(w * .25f, y, w * .65f)
            await("right swipe does not open the index") { !sheet.isOpen && sheet.progress == 0f }
            touch(w * .68f, viewport.bottom - viewport.height() * .07f, w * .3f)
            await("registered horizontal content scrolls without opening the index") {
                horizontal.value > 0 && !sheet.isOpen && sheet.progress == 0f
            }
            touch(w * .72f, y, w * .44f, cancel = true)
            await("cancelled drag returns to closed") { !sheet.isOpen && sheet.progress == 0f }
            touch(w * .72f, y, w * .44f)
            await("left swipe settles fully open") { sheet.isOpen && sheet.progress == 1f }
            val bounds = row(labels[1])
            delay(250); capture("light")
            val before = checkNotNull(automation.takeScreenshot())
            fun changedPixels(): Int {
                val current = checkNotNull(automation.takeScreenshot())
                return try {
                    var changed = 0
                    for (i in bounds.left until bounds.right step 3) for (j in bounds.top until bounds.bottom step 3) {
                        if (before.getPixel(i, j) != current.getPixel(i, j)) changed++
                    }
                    changed
                } finally { current.recycle() }
            }
            try {
                touch(bounds.left + bounds.width() * .22f, bounds.exactCenterY(), cancel = true) {
                    delay(560)
                    check(changedPixels() > 100) { "Missing held feedback" }
                    capture("pressed")
                }
                delay(320)
                check(changedPixels() < 10) { "Cancelled feedback still visible" }
                await("press draws feedback; cancellation clears it without a jump") { sheet.isOpen && jumped == null }
            } finally { before.recycle() }
            test.runOnMainSync { revision++; dark = true }
            val target = row("换一条路线")
            delay(300); capture("dark")
            touch(target.exactCenterX(), target.exactCenterY())
            await("same-size branch refresh selects new ID and collapses") { jumped == "q1-1" && sheet.progress == 0f && !sheet.isOpen }
            touch(w * .72f, y, w * .44f)
            await("reopens after a jump") { sheet.progress == 1f && sheet.isOpen }
            touch(w * .22f, y)
            await("scrim tap stays closed without a second settle") { sheet.progress == 0f && !sheet.isOpen }
        } finally { test.runOnMainSync { activity.finish() } }
    }
}
