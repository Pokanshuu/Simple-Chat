package com.simplechat.app

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.graphics.Rect as AndroidRect
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.theme.MenuBackdropHost
import com.simplechat.app.ui.theme.SimpleChatTheme
import com.simplechat.app.ui.theme.ThemeMode
import com.simplechat.app.ui.theme.UiStylePreset
import dev.simpleui.android.LiquidGrid
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

private const val MENU_SURFACE_TAG = "liquid-menu-surface"
private const val MENU_ITEM_TAG = "liquid-menu-item"

private data class MenuSnapshot(
    val frames: List<AndroidRect>,
    val settled: AndroidRect,
)

/**
 * Real Liquid AppMenu motion, with both anchor modes driven by the same
 * production AppMenu/AppMenuItem composition used by the chat and drawer.
 * Frame selection is based on accessibility bounds, not a fixed delay, so
 * slower devices still observe the animation instead of failing a wall-clock
 * budget.
 */
internal object MenuMotionRegression {
    suspend fun run(test: Instrumentation, passed: (String) -> Unit) {
        val activity = test.startActivitySync(Intent(test.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
        val automation = test.uiAutomation
        val anchorSize = AtomicReference(IntSize.Zero)
        val clicks = AtomicReference(0)
        var expanded by mutableStateOf(false)
        var touchPoint by mutableStateOf<IntOffset?>(null)
        val density = activity.resources.displayMetrics.density
        val expectedWidth = LiquidGrid.menuWidth.value * density

        fun setExpanded(value: Boolean) = test.runOnMainSync { expanded = value }
        fun setTouchPoint(value: IntOffset?) = test.runOnMainSync { touchPoint = value }
        fun inject(phase: Int, downTime: Long, x: Float, y: Float) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), phase, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                check(automation.injectInputEvent(event, true)) { "Could not inject pointer phase=$phase" }
            } finally {
                event.recycle()
            }
        }

        fun checkOpeningAnimated(frames: List<AndroidRect>, settled: AndroidRect, label: String) {
            check(abs(settled.width() - expectedWidth) <= 3f) {
                "$label: Liquid menu settled away from LiquidGrid.menuWidth: ${settled.width()} vs $expectedWidth"
            }
            val intermediate = frames.filter { frame ->
                frame.width() > 1f && frame.height() > 1f &&
                    (frame.width() < settled.width() - 6f || frame.height() < settled.height() - 6f)
            }
            check(intermediate.isNotEmpty()) {
                "$label: menu appeared without a smaller intermediate surface frame; " +
                    "seen=${frames.map { "${it.width().toInt()}x${it.height().toInt()}" }.take(16)}"
            }
        }

        fun checkClosingAnimated(frames: List<AndroidRect>, settled: AndroidRect, label: String) {
            check(frames.isNotEmpty()) { "$label: menu window vanished without a closing frame" }
            val delta = if (label.startsWith("API29")) 1f else 4f
    check(frames.any { it.width() < settled.width() - delta || it.height() < settled.height() - delta }) {
                "$label: closing frames never animated away from the settled size; " +
                    "seen=${frames.map { "${it.width().toInt()}x${it.height().toInt()}" }.take(16)}"
            }
        }

        suspend fun tapFirstItemOnce(expectedBefore: Int, label: String, settled: MenuSnapshot? = null) {
            val item = awaitMenuItemBounds(automation)
            val downTime = SystemClock.uptimeMillis()
            inject(MotionEvent.ACTION_DOWN, downTime, item.exactCenterX(), item.exactCenterY())
            try {
                delay(70)
                check(clicks.get() == expectedBefore) { "$label: menu item committed on press instead of release" }
                if (settled != null) {
                    // New press spec: the shell, labels, icons and hover mask share
                    // one outer graphics layer, so the menu surface itself grows as
                    // one light group (~3.5%). Accessibility bounds include that
                    // layer transform (the same reason opening frames are smaller).
                    val targetWidth = settled.settled.width() + 2f
                    val targetHeight = settled.settled.height() + 2f
                    var pressed: AndroidRect? = null
                    val pressDeadline = SystemClock.uptimeMillis() + 450
                    while (SystemClock.uptimeMillis() < pressDeadline) {
                        val frame = menuSurfaceBounds(automation)
                        if (frame != null && frame.width() >= targetWidth && frame.height() >= targetHeight) {
                            pressed = frame
                            break
                        }
                        delay(8)
                    }
                    checkNotNull(pressed) {
                        "$label: pressed menu did not grow as one group; settled=${settled.settled}, " +
                            "pressed=${menuSurfaceBounds(automation)}"
                    }
                }
            } finally {
                inject(MotionEvent.ACTION_UP, downTime, item.exactCenterX(), item.exactCenterY())
            }
            withTimeout(1_500) { while (clicks.get() < expectedBefore + 1) delay(10) }
            delay(180)
            check(clicks.get() == expectedBefore + 1) {
                "$label: menu item action fired ${clicks.get() - expectedBefore} times for one release"
            }
            if (settled != null) {
                // Release/cancel must restore the whole group to its settled size.
                withTimeout(1_500) {
                    while (true) {
                        val restored = menuSurfaceBounds(automation)
                        if (restored != null && sameBounds(restored, settled.settled, 2.5f)) break
                        delay(16)
                    }
                }
            }
        }

        try {
            test.runOnMainSync {
                activity.setContent {
                    MenuMotionFixture(
                        expanded = expanded,
                        touchPoint = touchPoint,
                        onDismissRequest = { expanded = false },
                        onAction = { clicks.set(clicks.get() + 1) },
                        anchorSize = anchorSize,
                    )
                }
            }
            withTimeout(5_000) { while (anchorSize.get().width == 0) delay(20) }

            if (Build.VERSION.SDK_INT < 33) {
                // Old Compose accessibility snapshots may omit intermediate
                // graphicsLayer transforms. Verify settled layout and activation
                // here; the modern path below measures the actual motion frames.
                val anchor = anchorSize.get()
                for ((index, point) in listOf(null, IntOffset(anchor.width / 2, anchor.height / 2)).withIndex()) {
                    setTouchPoint(point)
                    setExpanded(true)
                    val menu = awaitStableMenuSurface(automation)
                    check(abs(menu.settled.width() - expectedWidth) <= 3f) {
                        "Fallback popup settled at ${menu.settled.width()} instead of $expectedWidth"
                    }
                    tapFirstItemOnce(index, "fallback popup ${index + 1}")
                    setExpanded(false)
                    awaitMenuRemoved(automation)
                }
                passed("Liquid fallback: dropdown and touch-point menus settle at the shared width, commit once on release, and dismiss")
                return
            }

            // 1. Click/dropdown anchor: touchPoint == null.
            setTouchPoint(null)
            setExpanded(true)
            val dropdown = awaitStableMenuSurface(automation)
            checkOpeningAnimated(dropdown.frames, dropdown.settled, "dropdown")
            tapFirstItemOnce(expectedBefore = 0, label = "dropdown", settled = dropdown)
            setExpanded(false)
            val dropdownClose = awaitMenuRemoved(automation)
            checkClosingAnimated(dropdownClose, dropdown.settled, "dropdown")
            passed("Liquid dropdown menu: smaller opening frames, stable LiquidGrid.menuWidth, window retained and shrunk on close, one release action")

            // 2. Long-press-style anchor: touchPoint is a real IntOffset trigger point.
            val anchor = anchorSize.get()
            setTouchPoint(IntOffset(anchor.width / 2, anchor.height / 2))
            setExpanded(true)
            var reversingAt: AndroidRect? = null
            val openDeadline = SystemClock.uptimeMillis() + 2_000
            while (SystemClock.uptimeMillis() < openDeadline) {
                val frame = menuSurfaceBounds(automation)
                // Reverse at a visibly grown mid-open frame: reversing at the
                // 18dp seed would leave no room to observe the close shrink.
                if (frame != null &&
                    frame.width() >= expectedWidth * .20f &&
                    frame.width() < expectedWidth - 6f &&
                    frame.height() > 1f
                ) {
                    reversingAt = frame
                    break
                }
                delay(6)
            }
            checkNotNull(reversingAt) { "touch-point menu never presented an opening intermediate frame to reverse" }
            val reversing = reversingAt!!

            setExpanded(false)
            var shrinkFrame: AndroidRect? = null
            val closeDeadline = SystemClock.uptimeMillis() + 1_500
            while (SystemClock.uptimeMillis() < closeDeadline) {
                val frame = menuSurfaceBounds(automation) ?: break
                if (frame.width() < reversing.width() - 2f || frame.height() < reversing.height() - 2f) {
                    shrinkFrame = frame
                    break
                }
                delay(5)
            }
            checkNotNull(shrinkFrame) {
                "touch-point menu disappeared too abruptly (or stalled) before the close could be reversed"
            }

            setExpanded(true)
            val reopened = awaitStableMenuSurface(automation)
            checkOpeningAnimated(reopened.frames, reopened.settled, "reversed touch-point")
            check(abs(reopened.settled.height() - dropdown.settled.height()) <= 3f) {
                "Liquid menu changed its settled height after reverse: " +
                    "${reopened.settled.height()} vs ${dropdown.settled.height()}"
            }
            tapFirstItemOnce(expectedBefore = 1, label = "touch-point", settled = reopened)
            setExpanded(false)
            val touchClose = awaitMenuRemoved(automation)
            checkClosingAnimated(touchClose, reopened.settled, "touch-point")
            passed("Liquid touch-point menu: close can reverse into open without sticking, settles to the same height, and still commits one action per release")
        } finally {
            test.runOnMainSync { activity.finish() }
        }
    }
}

@Composable
private fun MenuMotionFixture(
    expanded: Boolean,
    touchPoint: IntOffset?,
    onDismissRequest: () -> Unit,
    onAction: () -> Unit,
    anchorSize: AtomicReference<IntSize>,
) {
    SimpleChatTheme(themeMode = ThemeMode.LIGHT, uiStyle = UiStylePreset.LIQUID) {
        MenuBackdropHost {
            Box(
                Modifier.fillMaxSize().background(Color(0xffdedede))
                    .semantics { testTagsAsResourceId = true },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(48.dp)
                        .onSizeChanged { anchorSize.set(it) }
                        .semantics { testTagsAsResourceId = true },
                ) {
                    AppMenu(
                        expanded = expanded,
                        onDismissRequest = onDismissRequest,
                        touchPoint = touchPoint,
                    ) {
                        AppMenuItem(label = "First action", onClick = onAction)
                        AppMenuItem(label = "Second action", onClick = onAction)
                    }
                }
            }
        }
    }
}

private fun findMenuNode(
    automation: UiAutomation,
    id: String,
    visibleOnly: Boolean = false,
): AccessibilityNodeInfo? {
    if (Build.VERSION.SDK_INT >= 33) automation.clearCache()
    fun visit(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (Build.VERSION.SDK_INT < 33 && !node.refresh()) return null
        if ((!visibleOnly || node.isVisibleToUser) && node.viewIdResourceName == id) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            visit(child)?.let { return it }
        }
        return null
    }
    automation.rootInActiveWindow?.let { root -> visit(root)?.let { return it } }
    for (window in automation.windows) {
        val root = window.root ?: continue
        visit(root)?.let { return it }
    }
    return null
}

private fun screenBounds(node: AccessibilityNodeInfo): AndroidRect =
    AndroidRect().also(node::getBoundsInScreen)

private fun menuSurfaceBounds(automation: UiAutomation): AndroidRect? {
    val node = findMenuNode(automation, MENU_SURFACE_TAG) ?: return null
    return screenBounds(node).takeIf { !it.isEmpty }
}

private suspend fun awaitMenuItemBounds(automation: UiAutomation): AndroidRect {
    val deadline = SystemClock.uptimeMillis() + 2_000
    while (SystemClock.uptimeMillis() < deadline) {
        val node = findMenuNode(automation, MENU_ITEM_TAG, visibleOnly = true)
        if (node != null) {
            val bounds = screenBounds(node)
            if (!bounds.isEmpty) return bounds
        }
        delay(20)
    }
    error("No visible $MENU_ITEM_TAG within 2s")
}

private fun sameBounds(a: AndroidRect, b: AndroidRect, tolerance: Float = 1.5f): Boolean =
    abs(a.left - b.left) <= tolerance &&
        abs(a.top - b.top) <= tolerance &&
        abs(a.width() - b.width()) <= tolerance &&
        abs(a.height() - b.height()) <= tolerance

/** Poll actual rendered accessibility bounds until they stay steady over consecutive frames. */
private suspend fun awaitStableMenuSurface(
    automation: UiAutomation,
    timeoutMs: Long = 3_000L,
): MenuSnapshot {
    val frames = mutableListOf<AndroidRect>()
    var last: AndroidRect? = null
    var stableSince = -1L
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    while (SystemClock.uptimeMillis() < deadline) {
        val current = menuSurfaceBounds(automation)
        if (current == null) {
            last = null
            stableSince = -1L
        } else {
            frames += current
            if (last != null && sameBounds(last, current)) {
                if (stableSince < 0) stableSince = SystemClock.uptimeMillis()
                if (SystemClock.uptimeMillis() - stableSince >= 140L) {
                    delay(120)
                    val confirmed = menuSurfaceBounds(automation)
                    if (confirmed != null && sameBounds(current, confirmed)) {
                        frames += confirmed
                        return MenuSnapshot(frames, confirmed)
                    }
                    last = confirmed
                    stableSince = -1L
                }
            } else {
                last = current
                stableSince = -1L
            }
        }
        delay(6)
    }
    error("$MENU_SURFACE_TAG did not settle within ${timeoutMs}ms")
}

/** Poll until the popup window has actually been removed, returning its closing frames. */
private suspend fun awaitMenuRemoved(
    automation: UiAutomation,
    timeoutMs: Long = 3_000L,
): List<AndroidRect> {
    val frames = mutableListOf<AndroidRect>()
    var missing = 0
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    while (SystemClock.uptimeMillis() < deadline) {
        val current = menuSurfaceBounds(automation)
        if (current != null) {
            frames += current
            missing = 0
        } else if (++missing >= 4) {
            repeat(3) {
                delay(20)
                check(menuSurfaceBounds(automation) == null) { "$MENU_SURFACE_TAG reappeared after dismissal" }
            }
            return frames
        }
        delay(6)
    }
    error("$MENU_SURFACE_TAG did not dismiss within ${timeoutMs}ms")
}
