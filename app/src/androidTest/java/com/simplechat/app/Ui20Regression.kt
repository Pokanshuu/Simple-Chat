package com.simplechat.app

import android.app.Instrumentation
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import com.simplechat.app.ui.common.AppSwitch
import java.util.concurrent.atomic.AtomicReference
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.TextRange
import com.simplechat.app.ui.chat.InputBar
import com.simplechat.app.ui.chat.ContextStats
import com.simplechat.app.ui.theme.InputStylePreset
import com.simplechat.app.ui.theme.UiStylePreset
import java.util.concurrent.atomic.AtomicInteger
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
        var activity = test.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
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
        suspend fun enterAppearance() {
            click(context.getString(R.string.settings_appearance))
        }
        suspend fun awaitSettings(predicate: (StoredSettings) -> Boolean, description: String) {
            val found = withTimeoutOrNull(10_000) {
                var current = store.flow.first()
                while (!predicate(current)) {
                    delay(50)
                    current = store.flow.first()
                }
                current
            }
            checkNotNull(found) { description }
        }
        try {
            test.runOnMainSync {
                activity.setContent {
                    val current = store.flow.collectAsState(initial).value
                    SimpleChatTheme(
                        uiStyle = UiStylePreset.fromId(current.uiStyleId),
                        inputStyle = InputStylePreset.fromId(current.inputStyleId),
                    ) {
                        SettingsScreen(onBack = {}, modifier = Modifier.fillMaxSize())
                    }
                }
            }
            enterAppearance()
            for (style in listOf("Liquid", "Simple")) {
                click(style)
                awaitSettings(
                    predicate = { it.uiStyleId == style.uppercase() },
                    description = "UI style '$style' was clicked but SettingsStore stayed at ${store.flow.first().uiStyleId}",
                )
                passed("UI style $style selects and persists")
            }
            click(context.getString(R.string.input_style_chatgpt))
            awaitSettings(
                predicate = { it.inputStyleId == "CHATGPT" },
                description = "GPT composer preset was not stored; current=${store.flow.first().inputStyleId}",
            )
            val persisted = withTimeout(5_000) { store.flow.first { it.uiStyleId == "SIMPLE" && it.inputStyleId == "CHATGPT" } }
            check(persisted.uiStyleId == "SIMPLE" && persisted.inputStyleId == "CHATGPT")
            test.runOnMainSync { activity.finish() }
            val relaunched = test.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            check(relaunched !== activity && !relaunched.isFinishing)
            activity = relaunched
            awaitSettings(
                predicate = { it.uiStyleId == "SIMPLE" && it.inputStyleId == "CHATGPT" },
                description = "composer preset was not restored after relaunch",
            )
            passed("UI and composer presets survive Activity relaunch")

            val draft = "第一行 🐱\nsecond line"
            val selection = TextRange(1, 3)
            val field = TextFieldState(draft, selection)
            val preset = mutableStateOf(InputStylePreset.SIMPLE)
            val styleChoice = mutableStateOf(UiStylePreset.SIMPLE)
            val seenStyle = AtomicReference<UiStylePreset>()
            val clicks = AtomicInteger()
            test.runOnMainSync {
                activity.setContent {
                    SimpleChatTheme(uiStyle = styleChoice.value, inputStyle = preset.value) {
                        val activeStyle = dev.simpleui.android.LocalVisualStyle.current
                        androidx.compose.runtime.SideEffect { seenStyle.set(activeStyle) }
                        InputBar(
                            fieldState = field, expanded = false, onToggleExpanded = {},
                            thinkingEnabled = false, thinkingPanelOpen = false,
                            onOpenThinkingPanel = { clicks.incrementAndGet() },
                            settingsPanelOpen = false, onOpenSettingsPanel = {},
                            streaming = false, onSend = {}, onStop = {}, onAttachClick = { clicks.incrementAndGet() },
                            contextStats = ContextStats(0, 0, 0, 0, 0, null, null, null, false),
                            statsPanelOpen = false, onOpenStatsPanel = {},
                        )
                    }
                }
            }
            for (style in listOf(UiStylePreset.LIQUID, UiStylePreset.SIMPLE)) {
                test.runOnMainSync { styleChoice.value = style }
                withTimeout(5_000) { while (seenStyle.get() != style) delay(30) }
                test.runOnMainSync {
                    check(field.text.toString() == draft && field.selection == selection) { "Lost draft in $style" }
                }
                passed("Simple UI applies $style without losing the composer text or selection")
            }
            for (style in InputStylePreset.entries) {
                test.runOnMainSync { preset.value = style }
                test.waitForIdleSync()
                val expected = clicks.get() + 1
                click(context.getString(if (style == InputStylePreset.CHATGPT) R.string.input_tools else R.string.input_thinking))
                withTimeout(5_000) { while (clicks.get() != expected) delay(30) }
                test.runOnMainSync {
                    check(field.text.toString() == draft && field.selection == selection) { "Lost draft in $style" }
                }
                passed("$style preserves the selection and routes its tool action")
            }
            val bounds = AtomicReference(Rect.Zero)
            val checked = mutableStateOf(false)
            val changes = AtomicInteger()
            test.runOnMainSync {
                activity.setContent {
                    SimpleChatTheme {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            AppSwitch(checked.value, {
                                changes.incrementAndGet()
                                checked.value = it
                            }, Modifier.onGloballyPositioned { bounds.set(it.boundsInWindow()) })
                        }
                    }
                }
            }
            withTimeout(5_000) { while (bounds.get().isEmpty) delay(20) }
            suspend fun drag(from: Float, to: Float, cancel: Boolean = false) {
                val rect = bounds.get()
                val start = SystemClock.uptimeMillis()
                for (i in 0..9) {
                    val action = when (i) {
                        0 -> MotionEvent.ACTION_DOWN
                        9 -> if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
                        else -> MotionEvent.ACTION_MOVE
                    }
                    val x = rect.left + rect.width * (from + (to - from) * i.coerceAtMost(8) / 8f)
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, rect.center.y, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
                    delay(16)
                }
                test.waitForIdleSync()
                delay(220)
            }
            drag(0.2f, 0.8f)
            check(checked.value && changes.get() == 1) { "Drag right: ${changes.get()} changes" }
            drag(0.8f, 0.2f, cancel = true)
            check(checked.value && changes.get() == 1) { "Cancelled drag committed" }
            drag(0.8f, 0.2f)
            check(!checked.value && changes.get() == 2) { "Drag left: ${changes.get()} changes" }
            drag(0.5f, 0.5f)
            check(checked.value && changes.get() == 3) { "Tap must toggle exactly once" }
            passed("Switch commits once per drag or tap, cancellation preserves state")
        } finally {
            store.setUiStyle(oldStyle)
            store.setInputStyle(oldInput)
            test.runOnMainSync { activity.finish() }
        }
    }
}
