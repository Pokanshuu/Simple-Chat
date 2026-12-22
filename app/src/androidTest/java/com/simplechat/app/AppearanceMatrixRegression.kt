package com.simplechat.app

import android.app.Instrumentation
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.content.ContentValues
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.FrameMetrics
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.simplechat.app.ui.theme.LocalWallpaper
import com.simplechat.app.ui.theme.WallpaperState
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import com.simplechat.app.data.ChatRepository
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.db.AppDatabase
import com.simplechat.app.net.ChatApi
import com.simplechat.app.net.SseClient
import com.simplechat.app.net.anthropic.AnthropicApi
import androidx.lifecycle.viewModelScope
import com.simplechat.app.ui.chat.ChatScreen
import com.simplechat.app.ui.chat.ChatViewModel
import com.simplechat.app.ui.chat.ConversationMode
import com.simplechat.app.ui.chat.MessageStatus
import com.simplechat.app.ui.history.HistoryDrawerContent
import com.simplechat.app.ui.theme.ApplySystemBarAppearance
import com.simplechat.app.ui.theme.InputStylePreset
import com.simplechat.app.ui.theme.SimpleChatTheme
import com.simplechat.app.ui.theme.ThemeMode
import com.simplechat.app.ui.theme.UiStylePreset
import dev.simpleui.android.RevealSide
import dev.simpleui.android.RevealState
import dev.simpleui.android.rememberRevealState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.Locale
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

private data class RevealFrameSample(
    val totalNs: Long,
    val drawNs: Long,
    val layoutMeasureNs: Long,
    val inputHandlingNs: Long,
    val animationNs: Long,
    val syncNs: Long,
)

/** Nearest-rank percentile over an ascending list of frame durations. */
private fun revealPercentile(sortedNs: List<Long>, percentile: Double): Long {
    if (sortedNs.isEmpty()) return 0L
    val rank = kotlin.math.ceil(percentile * sortedNs.size).toInt().coerceIn(1, sortedNs.size)
    return sortedNs[rank - 1]
}

private fun revealMs(ns: Long): String = String.format(Locale.US, "%.2f", ns / 1_000_000.0)

private fun revealTriplet(sortedNs: List<Long>): String =
    "${revealMs(revealPercentile(sortedNs, .50))}/${revealMs(revealPercentile(sortedNs, .90))}/${revealMs(revealPercentile(sortedNs, .95))}"

/** Uses the production chat screen and history list with disposable offline data. */
internal object AppearanceMatrixRegression {
    suspend fun run(
        test: Instrumentation,
        passed: (String) -> Unit,
        systemPicker: Boolean = false,
        liveScene: Boolean = false,
        revealMotion: Boolean = false,
        photoPicker: Boolean = false,
        revealPerformance: Boolean = false,
    ) {
        val activity = test.startActivitySync(Intent(test.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val sandbox = File(activity.cacheDir, "matrix-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(test.targetContext) {
            override fun getFilesDir() = sandbox
            override fun getApplicationContext() = this
        }
        val storageScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = SettingsStore(context, PreferenceDataStoreFactory.create(scope = storageScope) {
            File(sandbox, "settings.preferences_pb")
        })
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repo = ChatRepository(db, context)
        val visual = mutableStateOf(UiStylePreset.SIMPLE)
        val layout = mutableStateOf(InputStylePreset.SIMPLE)
        val mode = mutableStateOf(ThemeMode.LIGHT)
        val wallpaper = mutableStateOf(WallpaperState())
        val manage = mutableStateOf(false)
        val selected = mutableStateOf<List<String>>(emptyList())
        val pinnedOpen = mutableStateOf(true)
        val automation = test.uiAutomation
        val revealState = AtomicReference<RevealState?>()
        val title = "Coastal study fixture"
        val prompt = "海边记录：\n保留选区和两行输入。"
        // A loading indicator can render continuously. Wait for the specific UI state
        // below, never for the whole activity to become idle.
        suspend fun settle(ms: Long = 400) { delay(ms) }
        fun find(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
            if (android.os.Build.VERSION.SDK_INT >= 33) automation.clearCache()
            fun scan(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                if (Build.VERSION.SDK_INT < 33) node.refresh()
                if (node.isVisibleToUser && predicate(node)) return node
                for (i in 0 until node.childCount) node.getChild(i)?.let { scan(it)?.let { hit -> return hit } }
                return null
            }
            return automation.rootInActiveWindow?.let(::scan)
        }
        suspend fun node(description: String, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
            return try { withTimeout(8_000) {
                var hit = find(predicate)
                while (hit == null) { delay(50); hit = find(predicate) }
                hit
            } } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                runCatching {
                    automation.takeScreenshot()?.let { image ->
                        try { File(activity.cacheDir, "matrix-missing-node.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                        finally { image.recycle() }
                    }
                }
                throw AssertionError("Missing $description in ${mode.value}/${visual.value}/${layout.value}; " +
                    "viewport ${activity.resources.configuration.screenWidthDp}×${activity.resources.configuration.screenHeightDp}dp", e)
            }
        }
        fun label(id: Int) = activity.getString(id)
        fun match(n: AccessibilityNodeInfo, text: String) = n.text?.toString() == text || n.contentDescription?.toString() == text
        suspend fun named(id: Int) = node(label(id)) { match(it, label(id)) }
        fun bounds(n: AccessibilityNodeInfo) = Rect().also(n::getBoundsInScreen)
        suspend fun activate(n: AccessibilityNodeInfo, settleAfter: Boolean = true) {
            val target = generateSequence(n) { it.parent }.first { it.isClickable }
            check(target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Could not activate $n" }
            if (settleAfter) settle()
        }
        suspend fun touch(
            x: Float, y: Float, toX: Float = x, toY: Float = y, cancel: Boolean = false,
            stepDelay: Long = 24, after: Long = 500, held: (suspend () -> Unit)? = null,
        ) {
            val started = SystemClock.uptimeMillis()
            fun event(action: Int, px: Float, py: Float) {
                val e = MotionEvent.obtain(started, SystemClock.uptimeMillis(), action, px, py, 0)
                e.source = InputDevice.SOURCE_TOUCHSCREEN
                try { check(automation.injectInputEvent(e, true)) } finally { e.recycle() }
            }
            event(MotionEvent.ACTION_DOWN, x, y)
            try {
                if (toX != x || toY != y) for (i in 1..9) {
                    delay(stepDelay)
                    event(MotionEvent.ACTION_MOVE, x + (toX - x) * i / 9, y + (toY - y) * i / 9)
                }
                held?.invoke()
            } finally { event(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, toX, toY) }
            if (after > 0) settle(after)
        }
        fun capture(name: String): Bitmap = checkNotNull(automation.takeScreenshot()).also { bitmap ->
            File(activity.cacheDir, "matrix-$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
        fun shot(name: String) { capture(name).recycle() }
        fun ime() = ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        suspend fun editor() = node("composer editor") { it.isEditable }
        suspend fun replace(text: String) {
            val input = editor()
            input.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            check(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }))
            settle(650)
            if (text.isNotEmpty()) node("edited composer") { it.isEditable && it.text?.toString() == text }
        }
        suspend fun back() { test.runOnMainSync { activity.onBackPressedDispatcher.onBackPressed() }; settle() }
        suspend fun verifySystemPicker() {
            check(Build.VERSION.SDK_INT >= 29)
            val resolver = activity.contentResolver
            val filename = "chat-picker-${SystemClock.uptimeMillis()}.txt"
            val item = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            try {
                checkNotNull(resolver.openOutputStream(item)).use { it.write("真实附件测试".toByteArray(Charsets.UTF_8)) }
                resolver.update(item, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                val pickerPackage = activity.packageManager.resolveActivity(Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 0)?.activityInfo?.packageName
                    ?: "com.android.documentsui"
                suspend fun checkDraft() {
                    val current = node("draft after system picker or layout change") { it.isEditable && it.text?.toString() == prompt }
                    check(current.textSelectionStart == 1 && current.textSelectionEnd == 4) {
                        "Selection changed to ${current.textSelectionStart}..${current.textSelectionEnd}"
                    }
                }
                suspend fun openPicker(preset: InputStylePreset) {
                    val trigger = if (preset == InputStylePreset.CHATGPT) R.string.input_tools else R.string.input_attach_add
                    activate(named(trigger))
                    activate(named(R.string.attach_file), settleAfter = false)
                    node("system document picker") { it.packageName?.toString() == pickerPackage }
                }
                suspend fun chooseDocument() {
                    val doc = find { match(it, filename) } ?: run {
                        val nav = node("picker navigation button") { it.packageName?.toString() == pickerPackage &&
                            it.className?.toString() == "android.widget.ImageButton" && it.isClickable }
                        activate(nav)
                        val menu = activity.packageManager.getResourcesForApplication(pickerPackage)
                        val downloadsRes = menu.getIdentifier("root_downloads", "string", pickerPackage)
                        val downloads = if (downloadsRes != 0) menu.getString(downloadsRes) else "Downloads"
                        activate(node("Downloads location") { match(it, downloads) })
                        node("download $filename") { match(it, filename) }
                    }
                    activate(doc, settleAfter = false)
                }
                for (style in UiStylePreset.entries) for (preset in InputStylePreset.entries) {
                    test.runOnMainSync { visual.value = style; layout.value = preset }
                    settle()
                    replace(prompt)
                    check(editor().performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 1)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 4)
                    })) { "Cannot set composer selection" }
                    openPicker(preset)
                    automation.executeShellCommand("input keyevent 4").close()
                    checkDraft()
                    check(find { match(it, filename) } == null) { "Cancel added a pending attachment" }
                    openPicker(preset)
                    chooseDocument()
                    checkDraft()
                    node("pending attachment $filename") { match(it, filename) }
                    shot("${style.name.lowercase()}-${preset.name.lowercase()}-attachment")

                    test.runOnMainSync {
                        visual.value = UiStylePreset.entries.first { it != style }
                        layout.value = InputStylePreset.entries.first { it != preset }
                    }
                    settle()
                    checkDraft()
                    node("attachment after changing both styles") { match(it, filename) }
                    activate(named(R.string.attach_remove))
                    check(find { match(it, filename) } == null) { "Attachment was not removed" }
                    passed("$style × $preset: real picker cancel/import, draft and selection retention, pending attachment survives style/layout switch")
                }
            } finally {
                resolver.delete(item, null, null)
            }
        }
        suspend fun verifyPhotoPicker() {
            check(Build.VERSION.SDK_INT >= 33)
            val resolver = activity.contentResolver
            val filename = "composer-photo-${SystemClock.uptimeMillis()}.png"
            val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/SimpleChatAcceptance")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            try {
                val image = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
                try {
                    image.eraseColor(0xff386b9e.toInt())
                    checkNotNull(resolver.openOutputStream(uri)).use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { image.recycle() }
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                val intent = Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")
                val owner = checkNotNull(activity.packageManager.resolveActivity(intent, 0)).activityInfo.packageName
                suspend fun open(preset: InputStylePreset) {
                    activate(named(if (preset == InputStylePreset.CHATGPT) R.string.input_tools else R.string.input_attach_add))
                    activate(named(R.string.attach_gallery), settleAfter = false)
                    node("system Photos picker") { it.packageName?.toString() == owner }
                    // The photo provider shows an education sheet on first use.
                    val resources = activity.packageManager.getResourcesForApplication(owner)
                    val okay = resources.getIdentifier("picker_got_it", "string", owner)
                    if (okay != 0) find { match(it, resources.getString(okay)) }?.let { activate(it) }
                }
                suspend fun retained() {
                    val field = node("draft after Photos") { it.isEditable && it.text?.toString() == prompt }
                    check(field.textSelectionStart == 1 && field.textSelectionEnd == 4) { "Photos changed the draft selection" }
                }
                for (style in UiStylePreset.entries) for (preset in InputStylePreset.entries) {
                    test.runOnMainSync { visual.value = style; layout.value = preset }
                    settle()
                    replace(prompt)
                    check(editor().performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 1)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 4)
                    }))
                    val emptyHeight = bounds(node("composer surface before photo") { it.viewIdResourceName == "chat-composer-surface" }).height()
                    open(preset)
                    test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                    retained()
                    check(find { match(it, label(R.string.attach_remove)) } == null) { "Cancelled photo picker left an attachment" }
                    open(preset)
                    shot("photos-picker")
                    // Pick a real media tile by system view id. It includes its
                    // timestamp/selection description rather than the filename.
                    val tile = node("photo media tile") {
                        it.packageName?.toString() == owner && it.viewIdResourceName?.endsWith("/icon_thumbnail") == true
                    }
                    touch(bounds(tile).exactCenterX(), bounds(tile).exactCenterY())
                    val add = node("confirm selected photo") {
                        it.packageName?.toString() == owner && it.viewIdResourceName?.endsWith("/button_add") == true
                    }
                    activate(add, settleAfter = false)
                    retained()
                    val remove = named(R.string.attach_remove)
                    val badge = bounds(remove)
                    val scale = activity.resources.displayMetrics.density
                    // Thumbnail decoding is asynchronous. Compare a region
                    // inside the tile, not the accessibility bounds of its badge.
                    suspend fun hasFixturePixels(): Boolean {
                        val probe = checkNotNull(automation.takeScreenshot())
                        try {
                            val width = (80 * scale).toInt()
                            var matches = 0
                            for (y in badge.top.coerceAtLeast(0) until (badge.top + width).coerceAtMost(probe.height) step 3) {
                                for (x in (badge.right - width).coerceAtLeast(0) until badge.right.coerceAtMost(probe.width) step 3) {
                                    val rgb = probe.getPixel(x, y)
                                    if (kotlin.math.abs(android.graphics.Color.red(rgb) - 56) <= 8 &&
                                        kotlin.math.abs(android.graphics.Color.green(rgb) - 107) <= 8 &&
                                        kotlin.math.abs(android.graphics.Color.blue(rgb) - 158) <= 8) matches++
                                }
                            }
                            return matches > 25
                        } finally { probe.recycle() }
                    }
                    try { withTimeout(5_000) { while (!hasFixturePixels()) delay(120) } }
                    catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                        shot("photos-tile-failure")
                        throw AssertionError("Imported Photos tile is missing the disposable image's pixels near $badge", e)
                    }
                    val surface = bounds(node("composer surface with photo") { it.viewIdResourceName == "chat-composer-surface" })
                    val previews = bounds(node("photo previews inside composer") { it.viewIdResourceName == "chat-composer-attachments" })
                    check(surface.contains(previews) && surface.height() > emptyHeight + (50 * scale).toInt()) {
                        "Photo is outside the input card or the card failed to grow: $surface / $previews, before=$emptyHeight"
                    }
                    check(previews.bottom <= bounds(editor()).top) { "Photo overlaps the editor" }
                    check(surface.contains(bounds(named(R.string.input_send)))) { "Photo pushed Send outside the input card" }
                    shot("${style.name.lowercase()}-${preset.name.lowercase()}-photo")
                    test.runOnMainSync {
                        visual.value = UiStylePreset.entries.first { it != style }
                        layout.value = InputStylePreset.entries.first { it != preset }
                    }
                    settle()
                    retained()
                    val persisted = named(R.string.attach_remove)
                    activate(persisted)
                    check(find { match(it, label(R.string.attach_remove)) } == null)
                    val shrunk = bounds(node("composer after removing photo") { it.viewIdResourceName == "chat-composer-surface" })
                    check(shrunk.height() < surface.height()) { "Composer did not shrink after photo removal" }
                    passed("$style × $preset: enclosed Photos picker cancel/import, selection retention and pending photo survive style/layout change")
                }
            } finally { resolver.delete(uri, null, null) }
        }

        suspend fun verifyLongGptDraft(prefix: String, multiline: Rect) {
            val longDraft = List(28) { "长段落 ${it + 1}：继续输入并保持发送键可用。" }.joinToString("\n")
            replace(longDraft)
            val node = editor()
            val field = bounds(node)
            val scale = activity.resources.displayMetrics.density
            check(field.height() >= multiline.height() && field.height() <= 240 * scale) {
                "Long composer is not bounded: two-lines=$multiline, long=$field"
            }
            val send = named(R.string.input_send)
            check(send.isEnabled && bounds(send).top >= field.bottom) { "Long editor hid the GPT action row" }
            check(node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, longDraft.length)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, longDraft.length)
            }))
            settle()
            check(editor().textSelectionEnd == longDraft.length) { "Long editor could not reach its last line" }
            shot("$prefix-long")
            replace(prompt)
        }
        suspend fun verifyLiveScene() {
            check(Build.VERSION.SDK_INT >= 33)
            fun wall(name: String, right: Int): File {
                val bitmap = Bitmap.createBitmap(240, 480, Bitmap.Config.ARGB_8888)
                val paint = android.graphics.Paint()
                val canvas = android.graphics.Canvas(bitmap)
                canvas.drawColor(0xff554331.toInt())
                paint.color = right
                canvas.drawRect(135f, 0f, 240f, 480f, paint)
                paint.color = 0x28ffffff
                for (y in 0 until 480 step 21) canvas.drawRect(0f, y.toFloat(), 240f, y + 4f, paint)
                return File(sandbox, "$name.png").also { output ->
                    output.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    bitmap.recycle()
                }
            }
            fun meanChroma(bitmap: Bitmap, area: Rect): Double {
                var sum = 0L
                var count = 0
                for (y in area.top until area.bottom step 2) for (x in area.left until area.right step 2) {
                    val pixel = bitmap.getPixel(x, y)
                    sum += android.graphics.Color.blue(pixel) - android.graphics.Color.green(pixel)
                    count++
                }
                return sum.toDouble() / count
            }
            fun pixelChanges(a: Bitmap, b: Bitmap, area: Rect): Int {
                var changes = 0
                for (y in area.top until area.bottom) for (x in area.left until area.right) {
                    val p = a.getPixel(x, y)
                    val q = b.getPixel(x, y)
                    if (kotlin.math.abs(android.graphics.Color.red(p) - android.graphics.Color.red(q)) +
                        kotlin.math.abs(android.graphics.Color.green(p) - android.graphics.Color.green(q)) +
                        kotlin.math.abs(android.graphics.Color.blue(p) - android.graphics.Color.blue(q)) > 12) changes++
                }
                return changes
            }
            test.runOnMainSync { visual.value = UiStylePreset.LIQUID; layout.value = InputStylePreset.CHATGPT; mode.value = ThemeMode.DARK }
            settle(1100)
            val history = bounds(named(R.string.topbar_history))
            val send = bounds(named(R.string.input_send))
            val display = Rect().also { activity.window.decorView.getGlobalVisibleRect(it) }
            val width = display.width()
            val height = display.height()
            val top = Rect(history.right + 8, history.top - 12, width - history.right * 3, history.bottom + 28)
            val bottom = Rect(width / 4, send.top - 18, width * 3 / 4, send.bottom + 10)
            val baseline = capture("live-scene-at-bottom")
            try {
                var topChanged = false
                var bottomChanged = false
                repeat(3) { index ->
                    touch(width * .53f, height * .43f, width * .53f, height * (.59f + .035f * index))
                    settle(450)
                    check(bounds(named(R.string.topbar_history)) == history && bounds(named(R.string.input_send)) == send)
                    val scrolling = capture("live-scene-scroll-${index + 1}")
                    try {
                        topChanged = topChanged || pixelChanges(baseline, scrolling, top) > 100
                        bottomChanged = bottomChanged || pixelChanges(baseline, scrolling, bottom) > 100
                    } finally { scrolling.recycle() }
                }
                check(topChanged && bottomChanged) { "Production optical strips did not react to scroll: top=$topChanged bottom=$bottomChanged" }
            } finally { baseline.recycle() }
            passed("Production ChatScreen: fixed header and composer backdrop pixels change as actual messages scroll")
            val blueWall = wall("blue", 0xff344eae.toInt())
            val greenWall = wall("green", 0xff35954a.toInt())
            // Open the production outline and change only the real wallpaper.
            test.runOnMainSync { wallpaper.value = WallpaperState(file = blueWall, opacity = 1f, fit = "STRETCH") }
            settle(1700)
            touch(width * .73f, height * .48f, width * .31f, height * .48f)
            node("wallpaper outline row") { it.text?.toString()?.startsWith("海岸观测") == true && bounds(it).left >= width * .60f }
            val first = capture("live-scene-outline-blue")
            test.runOnMainSync { wallpaper.value = WallpaperState(file = greenWall, opacity = 1f, fit = "STRETCH") }
            settle(1700)
            val second = capture("live-scene-outline-green")
            try {
                // Past the text end, but safely inside the right panel and off the outer rim.
                val probe = Rect(width * 94 / 100, height * 34 / 100, width * 98 / 100, height * 75 / 100)
                val blue = meanChroma(first, probe)
                val green = meanChroma(second, probe)
                check(blue > 7 && green < -7) { "Outline did not sample the right wallpaper strip: blue=$blue green=$green" }
            } finally { first.recycle(); second.recycle() }
            back()
            named(R.string.topbar_history)
            passed("Production right outline samples the right portion of the chat wallpaper and updates it in place")
        }
        suspend fun verifyRevealMotion() {
            test.runOnMainSync { visual.value = UiStylePreset.LIQUID; layout.value = InputStylePreset.CHATGPT }
            replace(prompt)
            if (ime()) {
                automation.executeShellCommand("input keyevent 4").close()
                withTimeout(8_000) { while (ime()) delay(35) }
            }
            val view = Rect().also { activity.window.decorView.getWindowVisibleDisplayFrame(it) }
            val w = view.width().toFloat()
            val mid = view.top + view.height() * .45f
            suspend fun waitSide(wanted: RevealSide?) = withTimeout(5_000) {
                while (withContext(Dispatchers.Main) {
                    val state = checkNotNull(revealState.get())
                    state.side != wanted || (wanted != null && state.fraction < .995f)
                }) delay(20)
            }
            suspend fun partial(side: RevealSide, name: String) {
                val state = withContext(Dispatchers.Main) { checkNotNull(revealState.get()).let { it.side to it.fraction } }
                check(state.first == side && state.second in .03f.. .97f) { "Expected a continuous in-flight $side: $state" }
                shot(name)
            }
            suspend fun verifyClosed() {
                waitSide(null)
                check(find { match(it, label(R.string.history_manage_selection)) } == null)
                node("draft after revealing sidebar") { it.isEditable && it.text?.toString() == prompt }
            }
            // Deliberately slow and too short to fling open.
            touch(w * .40f, mid, w * .50f, mid, stepDelay = 57, after = 0) { partial(RevealSide.START, "reveal-below-threshold") }
            verifyClosed()
            touch(w * .72f, mid, w * .57f, mid, cancel = true, after = 0) { partial(RevealSide.END, "reveal-outline-cancelled") }
            verifyClosed()
            repeat(2) { i ->
                touch(w * .27f, mid, w * .70f, mid, after = 0) { partial(RevealSide.START, "reveal-history-held-$i") }
                waitSide(RevealSide.START)
                named(R.string.history_manage_selection)
                check(find { it.isEditable && it.text?.toString() == prompt } == null) { "Editor exposed to accessibility behind the History side" }
                touch(w * .92f, mid, w * .28f, mid, after = 0)
                verifyClosed()
                touch(w * .75f, mid, w * .50f, mid, after = 0) { partial(RevealSide.END, "reveal-outline-held-$i") }
                waitSide(RevealSide.END)
                check(find { match(it, label(R.string.history_manage_selection)) } == null) { "Both underlays visible to accessibility" }
                test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                verifyClosed()
            }
            touch(w * .47f, view.top + view.height() * .31f, w * .48f, view.top + view.height() * .66f, after = 0)
            verifyClosed()
            val restored = bounds(editor())
            touch(restored.exactCenterX(), restored.exactCenterY())
            withTimeout(5_000) { while (!ime()) delay(35) }
            shot("reveal-editor-refocus")
            passed("Liquid sidebars: below-threshold and cancel settle closed, held gestures move continuously, repeated left/right and Back preserve draft and editor accessibility")
        }

        /**
         * Dedicated reveal-cost measurement. Unlike [verifyRevealMotion], this
         * path never takes screenshots, writes files or waits for full idle
         * while FrameMetrics is attached, so those actions cannot inflate the
         * reported frame durations. The existing revealMotion entry is untouched.
         */
        suspend fun verifyRevealPerformance() {
            test.runOnMainSync { visual.value = UiStylePreset.LIQUID; layout.value = InputStylePreset.CHATGPT }
            settle(300)
            suspend fun awaitNode(description: String, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
                return try {
                    withTimeout(8_000) {
                        var hit = find(predicate)
                        while (hit == null) {
                            delay(40)
                            hit = find(predicate)
                        }
                        hit
                    }
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                    throw AssertionError("Missing $description during reveal performance", e)
                }
            }
            suspend fun requireDraft() {
                awaitNode("draft after reveal performance") { it.isEditable && it.text?.toString() == prompt }
            }
            suspend fun setPrompt() {
                val input = awaitNode("composer editor") { it.isEditable }
                input.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                check(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, prompt)
                })) { "Could not set reveal performance draft" }
                settle(650)
                requireDraft()
            }
            setPrompt()
            if (ime()) {
                automation.executeShellCommand("input keyevent 4").close()
                withTimeout(8_000) { while (ime()) delay(35) }
            }
            check(!ime()) { "IME must stay hidden during reveal performance measurement" }

            val view = Rect().also { activity.window.decorView.getWindowVisibleDisplayFrame(it) }
            val w = view.width().toFloat()
            val mid = view.top + view.height() * .45f
            suspend fun waitSide(wanted: RevealSide?) = withTimeout(5_000) {
                while (withContext(Dispatchers.Main) {
                    val state = checkNotNull(revealState.get())
                    state.side != wanted || (wanted != null && state.fraction < .995f)
                }) delay(20)
            }
            suspend fun partialState(side: RevealSide, min: Float = .03f, max: Float = .97f) {
                val state = withContext(Dispatchers.Main) {
                    checkNotNull(revealState.get()).let { it.side to it.fraction }
                }
                check(state.first == side && state.second in min..max) {
                    "Expected continuous in-flight $side, got $state"
                }
            }
            suspend fun openHistory() {
                touch(w * .27f, mid, w * .70f, mid, after = 0)
                waitSide(RevealSide.START)
            }
            suspend fun closeHistory() {
                touch(w * .92f, mid, w * .28f, mid, after = 0)
                waitSide(null)
            }
            suspend fun openOutline() {
                touch(w * .75f, mid, w * .50f, mid, after = 0)
                waitSide(RevealSide.END)
            }
            suspend fun closeOutline() {
                touch(w * .50f, mid, w * .95f, mid, after = 0)
                waitSide(null)
            }

            // Warm up the drawer, outline, gestures and wallpaper first. These
            // frames intentionally stay out of the measured sample.
            openHistory()
            closeHistory()
            openOutline()
            closeOutline()

            check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                "FrameMetrics reveal performance requires API 24+"
            }
            val samples = java.util.ArrayList<RevealFrameSample>()
            val dropped = AtomicLong(0)
            val metricsThread = HandlerThread("appearance-reveal-performance").apply { start() }
            val metricsHandler = Handler(metricsThread.looper)
            val listener = Window.OnFrameMetricsAvailableListener { _, metrics, droppedSinceLast ->
                dropped.addAndGet(droppedSinceLast.toLong())
                val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
                if (total >= 0L) {
                    val sample = RevealFrameSample(
                        totalNs = total,
                        drawNs = metrics.getMetric(FrameMetrics.DRAW_DURATION),
                        layoutMeasureNs = metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION),
                        inputHandlingNs = metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION),
                        animationNs = metrics.getMetric(FrameMetrics.ANIMATION_DURATION),
                        syncNs = metrics.getMetric(FrameMetrics.SYNC_DURATION),
                    )
                    synchronized(samples) { samples.add(sample) }
                }
            }
            var attached = false
            var snapshot: List<RevealFrameSample> = emptyList()
            var droppedFrames = 0L
            try {
                test.runOnMainSync {
                    activity.window.addOnFrameMetricsAvailableListener(listener, metricsHandler)
                }
                attached = true
                // 8 rounds of both sides, using real injected touch gestures and
                // waiting only for the reveal state itself to settle.
                repeat(8) {
                    openHistory()
                    closeHistory()
                    openOutline()
                    closeOutline()
                }
                test.runOnMainSync {
                    activity.window.removeOnFrameMetricsAvailableListener(listener)
                }
                attached = false
                val drained = CountDownLatch(1)
                check(metricsHandler.post { drained.countDown() }) { "FrameMetrics handler rejected drain" }
                check(drained.await(3, TimeUnit.SECONDS)) { "FrameMetrics handler did not drain" }
                snapshot = synchronized(samples) { samples.toList() }
                droppedFrames = dropped.get()
            } finally {
                if (attached) {
                    runCatching {
                        test.runOnMainSync {
                            activity.window.removeOnFrameMetricsAvailableListener(listener)
                        }
                    }
                }
                metricsThread.quitSafely()
            }
            check(snapshot.isNotEmpty()) { "FrameMetrics captured no reveal frames" }
            check(snapshot.size >= 30) { "FrameMetrics captured too few frames: ${snapshot.size}" }

            // Correctness checks happen after the listener is removed, so their
            // accessibility/delay frames cannot affect the recorded numbers.
            requireDraft()
            touch(w * .40f, mid, w * .50f, mid, stepDelay = 57, after = 0) {
                partialState(RevealSide.START)
            }
            waitSide(null)
            check(find { match(it, label(R.string.history_manage_selection)) } == null) {
                "Below-threshold drag left the history side open"
            }
            requireDraft()
            touch(w * .72f, mid, w * .57f, mid, cancel = true, after = 0) {
                partialState(RevealSide.END)
            }
            waitSide(null)
            check(find { match(it, label(R.string.history_manage_selection)) } == null) {
                "Cancelled right drag left a sidebar visible"
            }
            requireDraft()

            // One final real open/close checks that repeated rounds still leave
            // the drawer and editor in their actual interactive states.
            openHistory()
            awaitNode("history selection action after repeated reveals") {
                match(it, label(R.string.history_manage_selection))
            }
            check(find { it.isEditable && it.text?.toString() == prompt } == null) {
                "Editor was exposed behind the History side after repeated reveals"
            }
            closeHistory()
            requireDraft()

            val total = snapshot.map { it.totalNs }.sorted()
            val draw = snapshot.map { it.drawNs }.filter { it >= 0L }.sorted()
            val layout = snapshot.map { it.layoutMeasureNs }.filter { it >= 0L }.sorted()
            val input = snapshot.map { it.inputHandlingNs }.filter { it >= 0L }.sorted()
            val animation = snapshot.map { it.animationNs }.filter { it >= 0L }.sorted()
            val sync = snapshot.map { it.syncNs }.filter { it >= 0L }.sorted()
            val over16 = total.count { it > 16_700_000L }
            val over33 = total.count { it > 33_000_000L }
            val over50 = total.count { it > 50_000_000L }
            passed(
                "Liquid GPT reveal performance: frames=${snapshot.size} dropped=$droppedFrames; " +
                    "ms p50/p90/p95 TOTAL=${revealTriplet(total)} DRAW=${revealTriplet(draw)} " +
                    "LAYOUT_MEASURE=${revealTriplet(layout)} INPUT_HANDLING=${revealTriplet(input)} " +
                    "ANIMATION=${revealTriplet(animation)} SYNC=${revealTriplet(sync)}; " +
                    "TOTAL >16.7ms=$over16 >33ms=$over33 >50ms=$over50",
            )
        }

        var fixture: ChatViewModel? = null
        val release = AtomicReference(CountDownLatch(0))
        val observedRequest = AtomicReference<String?>(null)
        suspend fun verifyMatrix(vm: ChatViewModel, id: String) {
            for (theme in listOf(ThemeMode.LIGHT, ThemeMode.DARK))
                for (style in UiStylePreset.entries) for (preset in InputStylePreset.entries) {
                test.runOnMainSync { visual.value = style; layout.value = preset; mode.value = theme }
                settle()
                replace("")
                val empty = Rect(bounds(editor().also { it.refresh() }))
                val emptySend = Rect(bounds(named(R.string.input_send)))
                val prefix = "${style.name.lowercase()}-${preset.name.lowercase()}-${theme.name.lowercase()}"
                shot("$prefix-empty")
                val gpt = preset == InputStylePreset.CHATGPT
                val tools = if (gpt) R.string.input_tools else R.string.input_thinking
                replace(prompt)
                val full = Rect(bounds(editor().also { it.refresh() }))
                shot("$prefix-typed")
                val send = named(R.string.input_send)
                check(send.isEnabled && full.bottom <= bounds(send).centerY()) { "Actions overlap the full editor: $full / ${bounds(send)}" }
                if (gpt) {
                    check(find { match(it, label(R.string.voice_input)) } == null) { "Standalone voice action in GPT layout" }
                    val separation = full.bottom < bounds(send).top
                    val sharedRow = kotlin.math.abs(empty.centerY() - emptySend.centerY()) < 30 * activity.resources.displayMetrics.density
                    check(separation && sharedRow) { "GPT must place text above actions when occupied: empty=$empty full=$full send=${bounds(send)}" }
                }
                val caret = full
                touch(caret.exactCenterX(), caret.exactCenterY())
                withTimeout(8_000) { while (!ime()) delay(100) }
                shot("$prefix-ime")
                automation.executeShellCommand("input keyevent 4").close()
                withTimeout(8_000) { while (ime()) delay(50) }
                settle()
                if (gpt) verifyLongGptDraft(prefix, full)
                // Use a non-empty selection; routing between tool pages must
                // not replace the editor or collapse the selection on blur.
                check(editor().performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 1)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 4)
                }))
                activate(named(tools))
                if (gpt) {
                    named(R.string.attach_gallery)
                    named(R.string.attach_file)
                    named(R.string.stats_context_usage)
                    shot("$prefix-tools")
                    activate(named(R.string.input_settings))
                    named(R.string.action_back)
                    back()
                    named(R.string.attach_file)
                    activate(named(R.string.input_thinking))
                    named(R.string.action_back)
                    activate(named(R.string.action_back))
                    named(R.string.attach_file)
                    activate(named(R.string.stats_context_usage))
                    named(R.string.context_legend_expand)
                    shot("$prefix-context")
                    back()
                    named(R.string.attach_file)
                }
                back()
                val retained = node("retained prompt") { it.isEditable && it.text?.toString() == prompt }
                check(retained.textSelectionStart == 1 && retained.textSelectionEnd == 4) {
                    "Tool navigation collapsed the selection in $theme/$style/$preset: ${retained.textSelectionStart}..${retained.textSelectionEnd}"
                }
                val sendMarker = "Composer send ${theme.name} ${style.name} ${preset.name}"

                replace(sendMarker)
                observedRequest.set(null)
                val gate = CountDownLatch(1)
                release.set(gate)
                try {
                    val sendBeforeStream = node("Send before starting request") { match(it, label(R.string.input_send)) }
                    activate(sendBeforeStream, settleAfter = false)
                    withTimeout(8_000) { while (observedRequest.get() == null) delay(60) }
                    check(observedRequest.get()?.contains(sendMarker) == true) { "Composer sent the wrong draft" }
                    val stop = named(R.string.input_stop)
                    check(stop.isEnabled) { "Stop is visible but not actionable in $style/$preset" }
                    shot("$prefix-streaming-stop")
                    test.runOnMainSync {
                        visual.value = UiStylePreset.entries.first { it != style }
                        layout.value = InputStylePreset.entries.first { it != preset }
                    }
                    settle()
                    check(withContext(Dispatchers.Main) { vm.isStreaming }) { "Changing UI style or layout stopped the request" }
                    activate(named(R.string.input_stop), settleAfter = false)
                } finally {
                    gate.countDown()
                }
                withTimeout(8_000) {
                    while (withContext(Dispatchers.Main) { vm.isStreaming } ||
                        repo.loadActivePath(id).lastOrNull()?.status != MessageStatus.STOPPED) delay(50)
                }
                node("Send after stop") { match(it, label(R.string.input_send)) }
                val path = repo.loadActivePath(id)
                check(path.any { it.content == sendMarker }) { "Sent prompt did not persist for $style/$preset" }
                test.runOnMainSync { visual.value = style; layout.value = preset }
                settle()
                shot("$prefix-final-edge")
                passed("$theme × $style × $preset: layout, IME, tool selection retained; streaming survives both style changes and can stop")
            }
            // Sidebar gestures are shared across composer layouts.
            replace(prompt)
            val history = named(R.string.topbar_history)
            val topX = bounds(history).centerX()
            val frame = Rect().also { activity.window.decorView.getWindowVisibleDisplayFrame(it) }
            val mid = frame.exactCenterY()
            val w = frame.width().toFloat()
            touch(w * .28f, mid, w * .74f, mid, cancel = true)
            check(find { match(it, label(R.string.history_manage_selection)) } == null)
            touch(w * .28f, mid, w * .74f, mid)
            named(R.string.search_hint)
            activate(named(R.string.group_pinned))
            check(find { it.text?.toString() == title } == null) { "Collapsed pinned row remains visible" }
            activate(named(R.string.group_pinned))
            node("pinned history item") { it.text?.toString() == title }
            activate(named(R.string.history_manage_selection))
            node("multi-select cancel") { match(it, label(R.string.action_cancel)) }
            activate(named(R.string.action_cancel))
            named(R.string.favorites_title)
            named(R.string.settings_title)
            named(R.string.topbar_new_chat)
            shot("history-underlay")
            // Drag the visible foreground back, then exercise system back on
            // the same real screen. Both must restore the same editor instance.
            touch(w * .90f, mid, w * .20f, mid)
            check(bounds(named(R.string.topbar_history)).centerX() == topX)
            node("draft after reversing history") { it.isEditable && it.text?.toString() == prompt }
            touch(w * .28f, mid, w * .74f, mid)
            named(R.string.search_hint)
            back()
            named(R.string.topbar_history)
            node("draft after system back") { it.isEditable && it.text?.toString() == prompt }
            touch(w * .73f, mid, w * .31f, mid)
            node("outline section") { it.text?.toString()?.startsWith("海岸观测") == true && bounds(it).left >= (w * .60f).toInt() }
            shot("outline-underlay")
            touch(w * .50f, mid, w * .95f, mid)
            named(R.string.topbar_history)
            node("draft after reversing outline") { it.isEditable && it.text?.toString() == prompt }
            touch(w * .73f, mid, w * .31f, mid)
            val headingAfterReverse = node("outline section after reopening") {
                it.text?.toString()?.startsWith("海岸观测") == true && bounds(it).left >= (w * .60f).toInt()
            }
            activate(headingAfterReverse)
            named(R.string.topbar_history)
            node("draft after jumping to an outline section") { it.isEditable && it.text?.toString() == prompt }
            touch(w * .47f, frame.height() * .33f, w * .48f, frame.height() * .67f)
            check(find { match(it, label(R.string.history_manage_selection)) } == null)
            passed("History and outline reveal, reverse drag, system back and jump preserve the draft")
        }
        try {
            store.setProvider("OPENCODE_GO", "https://matrix.invalid", "deepseek-flash")
            val id = repo.createConversation(ConversationMode.CREATIVE, "OPENCODE_GO", "deepseek-flash")
            repo.renameConversation(id, title)
            repo.setPinned(id, true)
            repeat(12) { i ->
                val ask = repo.appendUserMessage(id, "海岸观测 ${i + 1}：潮汐与风向")
                val reply = repo.beginAssistantMessage(id, ask.id)
                repo.finishMessage(reply, "退潮后沿沙滩观察。海面、石头和浪纹是重要的背景。\n".repeat(3), null, MessageStatus.DONE)
            }
            val conversations = listOf(checkNotNull(repo.findConversation(id)))
            store.setApiStyle("OPENAI")
            val client = ChatApi.defaultClient().newBuilder().addInterceptor { chain ->
                val request = chain.request()
                check(request.url.host == "matrix.invalid") { "Appearance fixture must not reach a remote service" }
                observedRequest.set(Buffer().also { request.body?.writeTo(it) }.readUtf8())
                release.get().await(90, TimeUnit.SECONDS)
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("data: [DONE]\n\n".toResponseBody("text/event-stream".toMediaType())).build()
            }.build()
            val json = ChatApi.defaultJson()
            val api = ChatApi(client, SseClient(client, json), AnthropicApi(client, json), json)
            val vm = withContext(Dispatchers.Main) {
                ChatViewModel(api, store, repo, "appearance-matrix").apply { openConversation(id) }
            }
            fixture = vm
            test.runOnMainSync {
                activity.setContent {
                    SimpleChatTheme(themeMode = mode.value, uiStyle = visual.value, inputStyle = layout.value) {
                        ApplySystemBarAppearance()
                        val reveal = rememberRevealState()
                        androidx.compose.runtime.SideEffect { revealState.set(reveal) }
                        // RootScreen normally owns the history-back handler. The
                        // fixture hosts ChatScreen directly and supplies that route.
                        androidx.activity.compose.BackHandler(enabled = reveal.side == RevealSide.START) { reveal.close() }
                        CompositionLocalProvider(LocalWallpaper provides wallpaper.value) {
                        ChatScreen(vm, { reveal.open(RevealSide.START) }, {}, modifier = Modifier.semantics { testTagsAsResourceId = true }, reveal = reveal, historyUnderlay = {
                            HistoryDrawerContent(
                                conversations, id, manage.value, selected.value, pinnedOpen.value,
                                onTogglePinnedGroup = { pinnedOpen.value = !pinnedOpen.value }, onSearchClick = {},
                                onClick = { reveal.close() }, onEnterSelection = { manage.value = true },
                                onToggleSelection = { key -> selected.value = if (key in selected.value) selected.value - key else selected.value + key },
                                onRename = {}, onTogglePin = {}, onDelete = {},
                                onExitSelection = { manage.value = false; selected.value = emptyList() },
                                onPinSelected = {}, onDeleteSelected = {}, onOpenFavorites = {}, onOpenSettings = {},
                                onManageSelection = { manage.value = true }, onNewConversation = { reveal.close(); vm.newConversation() },
                            )
                        })
                        }
                    }
                }
            }
            withTimeout(10_000) { while (withContext(Dispatchers.Main) { vm.switching || vm.messages.isEmpty() }) delay(50) }
            if (revealPerformance) {
                verifyRevealPerformance()
                return
            }
            if (revealMotion) {
                verifyRevealMotion()
                return
            }
            if (liveScene) {
                verifyLiveScene()
                return
            }
            if (photoPicker) {
                verifyPhotoPicker()
                return
            }
            if (systemPicker) {
                verifySystemPicker()
                return
            }
            verifyMatrix(vm, id)
        } finally {
            release.get().countDown()
            test.runOnMainSync {
                // Detach the test composition before tearing down Room observers.
                activity.setContent {}
                activity.finish()
            }
            fixture?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
            storageScope.coroutineContext[Job]?.cancelAndJoin()
            db.close()
        }
    }
}
