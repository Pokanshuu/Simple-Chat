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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.chat.*
import com.simplechat.app.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** The production hold gesture and composer. Recording callbacks are local so
 * testing never turns on a microphone or calls a transcription service. */
internal object VoiceGlassRegression {
    suspend fun run(test: Instrumentation, passed: (String) -> Unit) {
        val activity = test.startActivitySync(Intent(test.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        var voice by mutableStateOf(VoiceInputState(systemAvailable = true))
        var cancel by mutableStateOf(false)
        var dark by mutableStateOf(false)
        var phaseColor by mutableStateOf(false)
        val bounds = AtomicReference(Rect.Zero)
        val outcomes = mutableListOf<Boolean>()
        val field = TextFieldState()
        fun screenshot(name: String) = checkNotNull(test.uiAutomation.takeScreenshot()).also { image ->
            File(activity.cacheDir, "voice-glass-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        fun point(t: Long, action: Int, x: Float, y: Float) {
            val e = MotionEvent.obtain(t, SystemClock.uptimeMillis(), action, x, y, 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(test.uiAutomation.injectInputEvent(e, true)) } finally { e.recycle() }
        }
        try {
            test.runOnMainSync {
                activity.setContent {
                    SimpleChatTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT,
                        uiStyle = UiStylePreset.LIQUID) {
                        val scene = rememberBackdropSource(true)
                        Box(Modifier.fillMaxSize().systemBarsPadding()) {
                            Box(Modifier.matchParentSize().recordBackdrop(scene).drawBehind {
                                drawRect(if (dark) Color(0xff111112) else Color.White)
                                val tile = 16.dp.toPx()
                                var x = 0f
                                while (x < size.width) {
                                    drawRect(if (phaseColor) Color(0xff45b96d) else Color(0xffca855b), Offset(x, 0f), Size(tile, size.height))
                                    x += tile * 2f
                                }
                            })
                            CompositionLocalProvider(LocalBackdropSource provides scene) {
                                InputBar(fieldState = field, expanded = false, onToggleExpanded = {},
                                    thinkingEnabled = false, thinkingPanelOpen = false, onOpenThinkingPanel = {},
                                    settingsPanelOpen = false, onOpenSettingsPanel = {}, streaming = false, onSend = {}, onStop = {},
                                    onAttachClick = {}, contextStats = ContextStats(0,0,0,0,0,null,null,null,false),
                                    statsPanelOpen = false, onOpenStatsPanel = {}, holdToTalkEnabled = true,
                                    voiceState = voice, voiceLevel = { .45f }, voiceCancelling = cancel,
                                    onVoiceHoldStart = { voice = VoiceInputState(true, holding = true); true },
                                    onVoiceHoldFinish = { outcomes.add(it); voice = VoiceInputState(true) },
                                    onVoiceSlide = { cancel = it },
                                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp)
                                        .onGloballyPositioned { bounds.set(it.boundsInWindow()) })
                            }
                        }
                    }
                }
            }
            withTimeout(8_000) { while (bounds.get().isEmpty) delay(50) }
            for (night in listOf(false, true)) {
                test.runOnMainSync { dark = night; phaseColor = false }
                delay(700)
                val r = bounds.get()
                val x = r.center.x
                val y = r.top + r.height * .30f
                val t = SystemClock.uptimeMillis()
                point(t, MotionEvent.ACTION_DOWN, x, y)
                try {
                    withTimeout(5_000) { while (!voice.holding) delay(30) }
                    delay(300)
                    val held = screenshot("${if (night) "dark" else "light"}-held")
                    test.runOnMainSync { phaseColor = true }
                    delay(250)
                    val updated = screenshot("${if (night) "dark" else "light"}-sample")
                    try {
                        // Sample an empty strip above the waveform. Live backdrop color
                        // should change through the theme-colored glass paint.
                        val yy = (bounds.get().top + bounds.get().height * .10f).toInt()
                        val differences = (r.left.toInt() + 60 until r.right.toInt() - 60 step 3).count { xx ->
                            val a = held.getPixel(xx, yy)
                            val b = updated.getPixel(xx, yy)
                            kotlin.math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(b)) > 6
                        }
                        check(differences > 10) { "Voice surface is opaque in dark=$night ($differences backdrop samples)" }
                    } finally { held.recycle(); updated.recycle() }
                    val targetX = (r.right + 30).coerceAtMost(activity.resources.displayMetrics.widthPixels - 2f)
                    repeat(9) { step -> point(t, MotionEvent.ACTION_MOVE, x + (targetX - x) * (step + 1) / 9, y); delay(25) }
                    delay(250)
                    screenshot("${if (night) "dark" else "light"}-drag").recycle()
                    check(voice.holding && !cancel) { "Horizontal contour drag cancelled voice" }
                    point(t, MotionEvent.ACTION_UP, targetX, y)
                    withTimeout(5_000) { while (voice.active) delay(30) }
                    check(outcomes.lastOrNull() == true) { "Release should send the held voice" }
                } finally {
                    if (voice.active) point(t, MotionEvent.ACTION_CANCEL, x, y)
                }
                delay(600)
                val next = bounds.get()
                val tt = SystemClock.uptimeMillis()
                val px = next.center.x
                val py = next.top + next.height * .3f
                point(tt, MotionEvent.ACTION_DOWN, px, py)
                try {
                    withTimeout(5_000) { while (!voice.holding) delay(30) }
                    val top = py - 100 * activity.resources.displayMetrics.density
                    repeat(9) { step -> point(tt, MotionEvent.ACTION_MOVE, px, py + (top - py) * (step + 1) / 9); delay(25) }
                    withTimeout(3_000) { while (!cancel) delay(30) }
                    screenshot("${if (night) "dark" else "light"}-cancel").recycle()
                    point(tt, MotionEvent.ACTION_UP, px, top)
                    withTimeout(5_000) { while (voice.active) delay(30) }
                    check(outcomes.lastOrNull() == false) { "Upward gesture should cancel voice" }
                } finally { if (voice.active) point(tt, MotionEvent.ACTION_CANCEL, px, py) }
                passed("Liquid voice dark=$night: theme glass samples live backdrop; hold/drag persists, release sends and upward release cancels")
            }
        } finally { test.runOnMainSync { activity.finish() } }
    }
}
