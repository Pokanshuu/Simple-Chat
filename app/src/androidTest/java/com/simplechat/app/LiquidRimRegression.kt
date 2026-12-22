package com.simplechat.app

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.chat.*
import com.simplechat.app.ui.theme.*
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** Identical real InputBar, neutral backdrop, only its accent changes. This
 * isolates the send control's reflected color from wallpaper/press lighting. */
internal object LiquidRimRegression {
    suspend fun run(test: Instrumentation, passed: (String) -> Unit) {
        val activity = test.startActivitySync(Intent(test.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        var accent by mutableStateOf(AccentColor.BLUE)
        var dark by mutableStateOf(true)
        val bounds = AtomicReference(Rect.Zero)
        val field = TextFieldState("输入框边缘反射测试")
        fun capture(tag: String): Bitmap = checkNotNull(test.uiAutomation.takeScreenshot()).also { image ->
            File(activity.cacheDir, "liquid-rim-$tag.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        try {
            test.runOnMainSync {
                activity.setContent {
                    SimpleChatTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, accent = accent,
                        uiStyle = UiStylePreset.LIQUID) {
                        val source = rememberBackdropSource(true)
                        Box(Modifier.fillMaxSize().systemBarsPadding()) {
                            Box(Modifier.matchParentSize().recordBackdrop(source).drawBehind {
                                drawRect(if (dark) Color(0xff101011) else Color.White)
                            })
                            CompositionLocalProvider(LocalBackdropSource provides source) {
                                InputBar(fieldState = field, expanded = false, onToggleExpanded = {},
                                    thinkingEnabled = false, thinkingPanelOpen = false, onOpenThinkingPanel = {},
                                    settingsPanelOpen = false, onOpenSettingsPanel = {}, streaming = false,
                                    onSend = {}, onStop = {}, onAttachClick = {},
                                    contextStats = ContextStats(0,0,0,0,0,null,null,null,false),
                                    statsPanelOpen = false, onOpenStatsPanel = {},
                                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)
                                        .onGloballyPositioned { bounds.set(it.boundsInWindow()) })
                            }
                        }
                    }
                }
            }
            withTimeout(8_000) { while (bounds.get().isEmpty) delay(50) }
            for (night in listOf(true, false)) {
                test.runOnMainSync { dark = night; accent = AccentColor.BLUE }
                delay(750)
                val blue = capture("${if (night) "dark" else "light"}-blue")
                test.runOnMainSync { accent = AccentColor.GREEN }
                delay(750)
                val green = capture("${if (night) "dark" else "light"}-green")
                try {
                    val r = bounds.get()
                    val density = activity.resources.displayMetrics.density
                    val right = r.right - 16 * density
                    var changed = 0
                    var strongest = 0
                    for (y in (r.bottom - 54 * density).toInt() until (r.bottom - 16 * density).toInt()) {
                        for (x in (right - 8 * density).toInt() until (right + 1).toInt()) {
                            val a = blue.getPixel(x, y)
                            val b = green.getPixel(x, y)
                            val blueChroma = android.graphics.Color.blue(a) - android.graphics.Color.green(a)
                            val greenChroma = android.graphics.Color.green(b) - android.graphics.Color.blue(b)
                            strongest = maxOf(strongest, blueChroma + greenChroma)
                            if (blueChroma > 3 && greenChroma > 3) changed++
                        }
                    }
                    check(changed > 10 && strongest > 14) {
                        "Send color missing from outer rim (dark=$night): colored=$changed strongest=$strongest"
                    }
                    val px = r.center.x.toInt()
                    val py = (r.top + 6 * density).toInt()
                    val a = blue.getPixel(px, py)
                    val b = green.getPixel(px, py)
                    val interiorChange = kotlin.math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(b)) +
                        kotlin.math.abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(b))
                    check(interiorChange < 6) { "Action color washed into the composer's interior: $interiorChange" }
                    // Locate unoccluded, saturated fill pixels rather than sampling
                    // the white arrow. Press the production Send button, then cancel.
                    val greenBody = mutableListOf<Pair<Int, Int>>()
                    for (y in (r.bottom - 54 * density).toInt() until (r.bottom - 6 * density).toInt()) {
                        for (x in (right - 52 * density).toInt() until (right - 7 * density).toInt()) {
                            val rgb = green.getPixel(x, y)
                            if (android.graphics.Color.green(rgb) - android.graphics.Color.red(rgb) > 65 &&
                                android.graphics.Color.green(rgb) - android.graphics.Color.blue(rgb) > 20) greenBody += x to y
                        }
                    }
                    check(greenBody.size > 80) { "Missing filled Send target" }
                    val cx = greenBody.map { it.first }.average().toFloat()
                    val cy = greenBody.map { it.second }.average().toFloat()
                    val start = SystemClock.uptimeMillis()
                    fun point(action: Int) {
                        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, cx, cy, 0)
                        event.source = InputDevice.SOURCE_TOUCHSCREEN
                        try { check(test.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
                    }
                    point(MotionEvent.ACTION_DOWN)
                    try {
                        delay(370)
                        val held = capture(if (night) "dark-send-held" else "light-send-held")
                        try {
                            fun intensity(frame: Bitmap) = greenBody.sumOf { (x, y) ->
                                val rgb = frame.getPixel(x, y)
                                (.213 * android.graphics.Color.red(rgb) + .715 * android.graphics.Color.green(rgb) +
                                    .072 * android.graphics.Color.blue(rgb))
                            } / greenBody.size
                            val gain = intensity(held) - intensity(green)
                            check(gain > 1) { "Pressed send got darker (dark=$night, gain=$gain)" }
                            val top = (r.top.toInt() until (r.top + 10 * density).toInt()).sumOf { y ->
                                ((r.left + 32 * density).toInt() until (r.center.x).toInt()).count { x ->
                                    green.getPixel(x, y) != held.getPixel(x, y)
                                }
                            }
                            check(top < 10) { "Pressing Send also moved the parent composer ($top pixels)" }
                            passed("Send dark=$night: mean pressed luma gain=$gain; stable parent ($top changed samples)")
                        } finally { held.recycle() }
                    } finally { point(MotionEvent.ACTION_CANCEL) }
                    passed("Real composer dark=$night: changing send from blue to green changes its facing rim ($changed colored pixels), interior stays neutral")
                } finally { blue.recycle(); green.recycle() }
            }
        } finally { test.runOnMainSync { activity.finish() } }
    }
}
