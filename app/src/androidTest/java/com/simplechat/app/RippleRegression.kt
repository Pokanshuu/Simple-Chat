package com.simplechat.app

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.chat.AssistantBlock
import com.simplechat.app.ui.chat.MessageRole
import com.simplechat.app.ui.chat.UiMessage
import com.simplechat.app.ui.chat.UserBubble
import com.simplechat.app.ui.theme.SimpleChatTheme
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay

/**
 * Optional focused check (`-e ripple true`) that pressing a normal user bubble
 * and a normal AI reply body produces visible pressed-tint feedback and still
 * fires the click callback on release.
 *
 * Chat bubbles intentionally avoid Material ripple: a hold kept invalidating
 * the bubble during the popup animation (~90 frames vs 19 without ripple).
 * Large-message hit-testing is covered by LargeMessageUiRegression.
 */
internal object RippleRegression {
    suspend fun run(instrumentation: Instrumentation, passed: (String) -> Unit) {
        val context = instrumentation.targetContext
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        val userRect = AtomicReference(Rect.Zero)
        val aiRect = AtomicReference(Rect.Zero)
        val clicks = AtomicInteger()
        val origin = IntArray(2)
        try {
            instrumentation.runOnMainSync {
                activity.window.decorView.getLocationOnScreen(origin)
                activity.setContent {
                    SimpleChatTheme {
                        Column(
                            Modifier
                                .fillMaxSize()
                                .background(androidx.compose.ui.graphics.Color.White)
                                .padding(20.dp),
                        ) {
                            UserBubble(
                                message = UiMessage("ripple-user", MessageRole.USER, "按住用户气泡看按下底色"),
                                modifier = Modifier.onGloballyPositioned {
                                    val r = it.boundsInWindow()
                                    userRect.set(Rect(r.left + origin[0], r.top + origin[1], r.right + origin[0], r.bottom + origin[1]))
                                },
                                onClick = { clicks.incrementAndGet() },
                                onLongClick = {},
                            )
                            Spacer(Modifier.height(24.dp))
                            AssistantBlock(
                                message = UiMessage("ripple-ai", MessageRole.ASSISTANT, "按住 AI 回复正文看按下底色"),
                                modifier = Modifier.onGloballyPositioned {
                                    val r = it.boundsInWindow()
                                    aiRect.set(Rect(r.left + origin[0], r.top + origin[1], r.right + origin[0], r.bottom + origin[1]))
                                },
                                onClick = { clicks.incrementAndGet() },
                                onLongClick = {},
                            )
                        }
                    }
                }
            }
            instrumentation.waitForIdleSync()
            delay(600)
            val baseline = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "baseline screenshot failed" }
            try {
                val user = userRect.get()
                val ai = aiRect.get()
                check(user.width > 20 && user.height > 20) { "user bubble bounds not laid out: $user" }
                check(ai.width > 20 && ai.height > 20) { "AI body bounds not laid out: $ai" }

                suspend fun press(rect: Rect, xFraction: Float): Bitmap {
                    val down = SystemClock.uptimeMillis()
                    // UserBubble reports the full-width row; the bubble itself is end-aligned.
                    val x = rect.left + rect.width * xFraction
                    val y = rect.center.y
                    fun send(action: Int, eventTime: Long): Boolean {
                        val event = MotionEvent.obtain(down, eventTime, action, x, y, 0)
                        event.source = InputDevice.SOURCE_TOUCHSCREEN
                        return try {
                            instrumentation.uiAutomation.injectInputEvent(event, true)
                        } finally {
                            event.recycle()
                        }
                    }
                    check(send(MotionEvent.ACTION_DOWN, down)) { "ACTION_DOWN injection failed at ($x,$y)" }
                    delay(300)
                    val pressed = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "pressed screenshot failed" }
                    val up = SystemClock.uptimeMillis()
                    check(send(MotionEvent.ACTION_UP, up)) { "ACTION_UP injection failed at ($x,$y)" }
                    delay(450)
                    return pressed
                }

                fun differingPixels(other: Bitmap, rect: Rect): Int {
                    val left = rect.left.toInt().coerceAtLeast(0)
                    val top = rect.top.toInt().coerceAtLeast(0)
                    val right = rect.right.toInt().coerceAtMost(baseline.width)
                    val bottom = rect.bottom.toInt().coerceAtMost(baseline.height)
                    var count = 0
                    var y = top
                    while (y < bottom) {
                        var x = left
                        while (x < right) {
                            val a = baseline.getPixel(x, y)
                            val b = other.getPixel(x, y)
                            val delta = kotlin.math.abs(Color.red(a) - Color.red(b)) +
                                kotlin.math.abs(Color.green(a) - Color.green(b)) +
                                kotlin.math.abs(Color.blue(a) - Color.blue(b))
                            if (delta > 24) count++
                            x += 2
                        }
                        y += 2
                    }
                    return count
                }

                val userPressed = press(user, 0.85f)
                val userDiff = differingPixels(userPressed, user)
                userPressed.recycle()
                check(clicks.get() == 1) { "user bubble click did not fire: clicks=${clicks.get()}, diff=$userDiff" }
                check(userDiff > 40) { "user bubble press produced no visible feedback (differing pixels=$userDiff, clicks=${clicks.get()})" }

                val aiPressed = press(ai, 0.5f)
                val aiDiff = differingPixels(aiPressed, ai)
                aiPressed.recycle()
                check(clicks.get() == 2) { "AI reply click did not fire: clicks=${clicks.get()}, diff=$aiDiff" }
                check(aiDiff > 40) { "AI reply press produced no visible feedback (differing pixels=$aiDiff, clicks=${clicks.get()})" }

                passed("normal user bubble + AI reply body show pressed feedback; both clicks fire (user diff=$userDiff, ai diff=$aiDiff)")
            } finally {
                baseline.recycle()
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
