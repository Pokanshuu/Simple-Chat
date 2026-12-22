package com.simplechat.app

import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.markdown.MarkdownText
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.SimpleChatTheme
import com.simplechat.app.ui.theme.ThemeMode
import com.simplechat.app.ui.theme.UiStylePreset
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlin.math.roundToInt

/** The real renderer must draw one outer fill, without an extra rounded body. */
internal object MarkdownCardRegression {
    suspend fun run(test: Instrumentation, passed: (String) -> Unit) {
        val activity = test.startActivitySync(Intent(test.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val automation = test.uiAutomation
        val mode = mutableStateOf(ThemeMode.DARK)
        val visual = mutableStateOf(UiStylePreset.SIMPLE)
        val line = "FENCE_CARD_LINE"
        val content = """
            ~~~text
            $line
            ~~~

            Indented code:

                INDENTED_CARD_LINE

            ```mermaid
            flowchart LR
                A[Start] --> B[Finish]
            ```
        """.trimIndent()
        fun find(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
            if (Build.VERSION.SDK_INT >= 33) automation.clearCache()
            fun visit(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                if (n.isVisibleToUser && predicate(n)) return n
                for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it)?.let { hit -> return hit } }
                return null
            }
            return automation.rootInActiveWindow?.let(::visit)
        }
        fun shot(name: String): Bitmap = checkNotNull(automation.takeScreenshot()).also { bitmap ->
            File(activity.cacheDir, "markdown-card-$name.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        suspend fun findText(value: String): AccessibilityNodeInfo = try {
            withTimeout(8_000) {
                var n = find { it.text?.toString() == value || it.contentDescription?.toString() == value }
                while (n == null) {
                    delay(60)
                    n = find { it.text?.toString() == value || it.contentDescription?.toString() == value }
                }
                n
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            shot("missing-node").recycle()
            throw AssertionError("Missing Markdown node: $value", e)
        }
        fun bounds(n: AccessibilityNodeInfo) = Rect().also(n::getBoundsInScreen)
        suspend fun clickText(value: String) {
            val target = withTimeout(8_000) {
                var n = find {
                    (it.text?.toString() == value || it.contentDescription?.toString() == value) &&
                        generateSequence(it) { parent -> parent.parent }.any { parent -> parent.isClickable }
                }
                while (n == null) {
                    delay(60)
                    n = find {
                        (it.text?.toString() == value || it.contentDescription?.toString() == value) &&
                            generateSequence(it) { parent -> parent.parent }.any { parent -> parent.isClickable }
                    }
                }
                n
            }
            val at = bounds(target)
            val now = SystemClock.uptimeMillis()
            for (phase in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), phase, at.exactCenterX(), at.exactCenterY(), 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
            }
            delay(200)
        }
        try {
            test.runOnMainSync { activity.setContent {
                SimpleChatTheme(themeMode = mode.value, uiStyle = visual.value) {
                    Column(Modifier.fillMaxSize().background(LocalChatColors.current.pageBackground)
                        .systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        MarkdownText(content, Modifier.fillMaxWidth())
                    }
                }
            } }
            val px = activity.resources.displayMetrics.density
            val code = bounds(findText(line))
            val header = bounds(findText("text"))
            findText(activity.getString(R.string.md_code_label))
            findText("INDENTED_CARD_LINE")
            check(kotlin.math.abs(code.left - header.left) <= 1) { "Header and code lost their shared left grid: $header vs $code" }
            for (theme in ThemeMode.entries.filter { it != ThemeMode.SYSTEM }) for (style in UiStylePreset.entries) {
                test.runOnMainSync { mode.value = theme; visual.value = style }
                delay(350)
                val title = bounds(findText("text"))
                val body = bounds(findText(line))
                val image = shot("${theme.name.lowercase()}-${style.name.lowercase()}")
                try {
                    // Sample outside the text lanes but well inside the card.
                    val x = image.width - (86 * px).roundToInt()
                    val top = image.getPixel(x, title.centerY())
                    val bottom = image.getPixel(x, body.centerY())
                    check(top == bottom) { "Body repainted its own fill ($theme/$style): $top vs $bottom" }
                    check(top != image.getPixel(1, title.centerY())) { "Card fill disappeared" }
                } finally { image.recycle() }
                passed("$theme × $style: fenced/indented blocks render with aligned header and a single fill")
            }
            clickText(activity.getString(R.string.mermaid_show_code))
            withTimeout(8_000) {
                while (find { it.text?.contains("flowchart LR") == true } == null) delay(60)
            }
            shot("mermaid-code").recycle()
            clickText(activity.getString(R.string.mermaid_show_diagram))
            findText(activity.getString(R.string.mermaid_show_code))
            clickText(activity.getString(R.string.md_copy_code))
            delay(250)
            var copied: String? = null
            test.runOnMainSync {
                copied = (activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .primaryClip?.getItemAt(0)?.text?.toString()
            }
            check(copied == line) { "Copy must use the parsed code, not the fence markers: $copied" }
            passed("Code copy matches the parsed body; Mermaid toggles between diagram and source in the shared card")
        } finally {
            test.runOnMainSync { activity.finish() }
        }
    }
}
