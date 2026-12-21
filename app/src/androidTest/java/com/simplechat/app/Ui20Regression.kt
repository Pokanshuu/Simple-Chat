package com.simplechat.app

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.simplechat.app.ui.settings.SettingsScreen
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.ui.theme.SimpleChatTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** End-to-end checks for 2.0 persistent style selection and settings retention. */
internal object Ui20Regression {
    suspend fun run(test: Instrumentation, passed: (String) -> Unit) {
        val context = test.targetContext
        val store = (context.applicationContext as App).container.settingsStore
        val initial = store.flow.first()
        val oldStyle = initial.uiStyleId
        val oldInput = initial.inputStyleId
        val activity = test.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val automation = test.uiAutomation
        suspend fun click(text: String) = withTimeout(15_000) {
            suspend fun find(node: AccessibilityNodeInfo?): Boolean {
                node ?: return false
                if (node.isVisibleToUser && (node.text?.toString() == text || node.contentDescription?.toString() == text)) {
                    var candidate: AccessibilityNodeInfo? = node
                    while (candidate != null) {
                        if (candidate.isClickable && candidate.isEnabled && candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                        candidate = candidate.parent
                    }
                }
                repeat(node.childCount) { i -> if (find(node.getChild(i))) return true }
                return false
            }
            while (!find(automation.rootInActiveWindow)) delay(50)
            test.waitForIdleSync()
        }
        suspend fun tap(rect: Rect) {
            val down = SystemClock.uptimeMillis()
            for ((action, time) in listOf(MotionEvent.ACTION_DOWN to down, MotionEvent.ACTION_UP to SystemClock.uptimeMillis() + 50)) {
                val event = MotionEvent.obtain(down, time, action, rect.exactCenterX(), rect.exactCenterY(), 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
            }
            test.waitForIdleSync()
        }
        suspend fun enterAppearance() {
            click(context.getString(R.string.settings_appearance))
        }
        suspend fun awaitSettings(predicate: (StoredSettings) -> Boolean, description: String): StoredSettings {
            return withTimeout(10_000) {
                while (true) {
                    val current = store.flow.first()
                    if (predicate(current)) return@withTimeout current
                    delay(50)
                }
                @Suppress("UNREACHABLE_CODE") error(description)
            }
        }
        try {
            test.runOnMainSync {
                activity.setContent {
                    SimpleChatTheme {
                        SettingsScreen(onBack = {}, modifier = Modifier.fillMaxSize())
                    }
                }
            }
            enterAppearance()
            for (style in listOf("Liquid", "Fluent", "Studio", "Simple")) {
                click(style)
                awaitSettings(
                    predicate = { it.uiStyleId == style.uppercase() },
                    description = "UI style '$style' was clicked but SettingsStore stayed at ${store.flow.first().uiStyleId}",
                )
                passed("UI style $style selects and persists")
            }
            click(context.getString(R.string.input_style_deepseek))
            awaitSettings(
                predicate = { it.inputStyleId == "DEEPSEEK" },
                description = "DeepSeek composer preset was not stored; current=${store.flow.first().inputStyleId}",
            )
            val persisted = withTimeout(5_000) { store.flow.first { it.uiStyleId == "SIMPLE" && it.inputStyleId == "DEEPSEEK" } }
            check(persisted.uiStyleId == "SIMPLE" && persisted.inputStyleId == "DEEPSEEK")
            passed("composer preset persists independently across Activity recreation")
        } finally {
            store.setUiStyle(oldStyle)
            store.setInputStyle(oldInput)
            test.runOnMainSync { activity.finish() }
        }
    }
}
