package com.simplechat.app

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import com.simplechat.app.data.InterfaceControl
import dev.simpleui.android.FusedAction
import dev.simpleui.android.FusedIconPair
import dev.simpleui.android.ViewportEdge
import dev.simpleui.android.progressiveGlassEdge
import dev.simpleui.android.LiquidSettings
import dev.simpleui.android.SimpleUiStyle
import dev.simpleui.android.SurfaceRole
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.styledSurface
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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
                            // Match the production source graph: message controls
                            // only sample the static background, never their own recording.
                            val messageControls = rememberBackdropSource(rememberLiveBlurAvailable())
                            Box(Modifier.fillMaxSize()) {
                                Box(Modifier.matchParentSize().recordBackdrop(header).drawBehind {
                                    drawRect(if (night) androidx.compose.ui.graphics.Color(0xFF0F0F10) else androidx.compose.ui.graphics.Color.White)
                                })
                                Column(Modifier.fillMaxSize().navigationBarsPadding()) {
                                    CompositionLocalProvider(LocalBackdropSource provides header) {
                                        ChatTopBar("海边摄影手记", { menu = true }, {})
                                    }
                                    CompositionLocalProvider(LocalBackdropSource provides scene) {
                                        Box(Modifier.fillMaxSize()) {
                                            Box(Modifier.matchParentSize().recordBackdrop(messageControls).drawBehind {
                                                drawRect(if (night) Color(0xFF0F0F10) else Color.White)
                                            })
                                            Box(Modifier.fillMaxSize().backdropSource(scene) {
                                                drawRect(if (night) androidx.compose.ui.graphics.Color(0xFF0F0F10) else androidx.compose.ui.graphics.Color.White)
                                            }) {
                                                CompositionLocalProvider(LocalBackdropSource provides messageControls) {
                                                    MessageList(messages, Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp, 22.dp, 18.dp, 220.dp))
                                                }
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
            verifyNeutralPressLamp(test, activity, passed)
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                verifyViewportEdges(test, activity, passed)
                verifyFusedPair(test, activity, passed, 48)
                verifyFusedPair(test, activity, passed, 36)
                verifyNeighborLighting(test, activity, passed)
            }
        } finally { test.runOnMainSync { activity.finish() } }
    }

    private suspend fun verifyNeutralPressLamp(test: Instrumentation, activity: MainActivity, passed: (String) -> Unit) {
        val panel = AtomicReference(Rect.Zero)
        val action = AtomicReference(Rect.Zero)
        var dark by mutableStateOf(false)
        var accent by mutableStateOf(AccentColor.RED)
        // Use the same substrate in both modes so the measurement isolates exposure.
        val gray = Color(0xff646464)
        test.runOnMainSync {
            activity.setContent {
                SimpleChatTheme(if (dark) ThemeMode.DARK else ThemeMode.LIGHT, accent, UiStylePreset.LIQUID) {
                    Box(Modifier.fillMaxSize().background(gray), contentAlignment = Alignment.Center) {
                        Row(horizontalArrangement = Arrangement.spacedBy(48.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(96.dp).styledSurface(gray.copy(alpha = .40f), SurfaceRole.PANEL)
                                .onGloballyPositioned { panel.set(it.boundsInWindow()) })
                            Box(Modifier.size(48.dp).styledSurface(gray.copy(alpha = .40f), SurfaceRole.ICON_ACTION)
                                .onGloballyPositioned { action.set(it.boundsInWindow()) })
                        }
                    }
                }
            }
        }
        withTimeout(8000) { while (panel.get().isEmpty || action.get().isEmpty) delay(25) }
        fun pixel(at: Offset): List<Int> = checkNotNull(test.uiAutomation.takeScreenshot()).let { frame ->
            val c = try { frame.getPixel(at.x.toInt(), at.y.toInt()) } finally { frame.recycle() }
            listOf(android.graphics.Color.red(c), android.graphics.Color.green(c), android.graphics.Color.blue(c))
        }
        suspend fun exposure(at: Offset): Double {
            val before = pixel(at)
            val start = SystemClock.uptimeMillis()
            fun send(action: Int) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
                    .apply { source = InputDevice.SOURCE_TOUCHSCREEN }
                try { check(test.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
            }
            send(MotionEvent.ACTION_DOWN)
            val alpha = try {
                delay(300)
                val gain = pixel(at).zip(before) { after, prior -> after - prior }
                check(gain.min() >= 5 && gain.max() - gain.min() <= 2) { "White lamp cast a tint: $gain" }
                gain.average() / (255.0 - before.average())
            } finally { send(MotionEvent.ACTION_UP) }
            delay(280)
            return alpha
        }
        for (night in listOf(false, true)) {
            val seen = mutableListOf<Pair<Double, Double>>()
            for (swatch in listOf(AccentColor.RED, AccentColor.GREEN)) {
                test.runOnMainSync { dark = night; accent = swatch }
                delay(220)
                val panelGain = exposure(panel.get().center)
                val actionGain = exposure(action.get().center)
                val expectedPanel = if (night) .1125 else .15
                val expectedAction = if (night) .60 else .80
                check(kotlin.math.abs(panelGain - expectedPanel) < .035 && kotlin.math.abs(actionGain - expectedAction) < .045) {
                    "Wrong applied light caps (dark=$night): panel=$panelGain action=$actionGain"
                }
                seen += panelGain to actionGain
            }
            check(kotlin.math.abs(seen[0].first - seen[1].first) < .015 && kotlin.math.abs(seen[0].second - seen[1].second) < .015)
            passed("Press lamp dark=$night: measured panel/action exposure ${seen.first()}, neutral under red and green accents")
        }
    }

    /** Exercise the production wallpaper renderer, registered background source
     * and message material with a generated high-frequency image. */
    suspend fun wallpaper(test: Instrumentation, passed: (String) -> Unit) {
        val activity = test.startActivitySync(Intent(test.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val directory = File(activity.cacheDir, "wallpaper-regression").apply { mkdirs() }
        fun wallpaperFile(name: String, color: Int): File {
            val bitmap = Bitmap.createBitmap(600, 900, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint()
            paint.color = color
            canvas.drawColor(color)
            paint.color = android.graphics.Color.BLACK
            for (x in 0 until bitmap.width step 24) canvas.drawRect(x.toFloat(), 0f, x + 12f, bitmap.height.toFloat(), paint)
            return File(directory, name).also { file ->
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
        }
        val red = wallpaperFile("red.png", android.graphics.Color.rgb(235, 58, 40))
        val green = wallpaperFile("green.png", android.graphics.Color.rgb(30, 225, 70))
        var file by mutableStateOf(red)
        val bounds = AtomicReference(Rect.Zero)
        try {
            test.runOnMainSync {
                activity.setContent {
                    SimpleChatTheme(ThemeMode.LIGHT, uiStyle = UiStylePreset.LIQUID) {
                        val wall = WallpaperState(file = file, opacity = 1f)
                        val image = rememberWallpaperBitmap(wall)
                        val source = rememberBubbleBackdrop(image != null)
                        Box(Modifier.fillMaxSize().systemBarsPadding()) {
                            // Record only the backdrop, not the bubble that samples it.
                            Box(Modifier.matchParentSize().recordBubbleBackdrop(source).drawBehind {
                                image?.let { drawWallpaper(it, wall, Color.White) } ?: drawRect(Color.White)
                            })
                            CompositionLocalProvider(LocalBubbleBackdrop provides source) {
                                val surface = floatingPanelSurface(InterfaceControl.USER_BUBBLE)
                                Box(Modifier.align(Alignment.Center).width(260.dp).height(120.dp)
                                    .onGloballyPositioned { bounds.set(it.boundsInWindow()) }
                                    .userBubbleBackground(RoundedCornerShape(20.dp), surface)) {
                                    Text("背景壁纸", Modifier.align(Alignment.Center))
                                }
                            }
                        }
                    }
                }
            }
            withTimeout(15_000) {
                while (bounds.get().isEmpty) delay(50)
            }
            // Wallpaper decode and its GPU source both update asynchronously.
            delay(2500)
            val first = checkNotNull(test.uiAutomation.takeScreenshot())
            test.runOnMainSync { file = green }
            delay(2500)
            val second = checkNotNull(test.uiAutomation.takeScreenshot())
            try {
                val r = bounds.get()
                fun channels(bitmap: Bitmap): Pair<Double, Double> {
                    var redSum = 0L
                    var greenSum = 0L
                    var samples = 0
                    for (y in (r.top + r.height * .2f).toInt() until (r.top + r.height * .36f).toInt() step 2) {
                        for (x in (r.left + r.width * .2f).toInt() until (r.left + r.width * .8f).toInt() step 2) {
                            val pixel = bitmap.getPixel(x, y)
                            redSum += android.graphics.Color.red(pixel)
                            greenSum += android.graphics.Color.green(pixel)
                            samples++
                        }
                    }
                    return redSum.toDouble() / samples to greenSum.toDouble() / samples
                }
                val before = channels(first)
                val after = channels(second)
                check(before.first - before.second > 5 && after.second - after.first > 5) {
                    "Message surface did not update with wallpaper: before=$before after=$after"
                }
                fun variation(bitmap: Bitmap, start: Int, end: Int, y: Int): Double {
                    var sum = 0.0
                    for (x in start until end - 1) {
                        val a = bitmap.getPixel(x, y)
                        val b = bitmap.getPixel(x + 1, y)
                        sum += kotlin.math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(b))
                    }
                    return sum / (end - start)
                }
                val y = (r.top + r.height * .28f).toInt()
                val inside = variation(second, (r.left + r.width * .2f).toInt(), (r.left + r.width * .8f).toInt(), y)
                val outside = variation(second, 20, (r.left - 20).toInt(), y)
                check(outside > 5 && inside < outside * .8) {
                    "Wallpaper under bubble lacks live filtering: inside=$inside outside=$outside"
                }
                File(activity.cacheDir, "liquid-wallpaper-message.png").outputStream().use {
                    second.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                passed("Message glass filters the live wallpaper and updates when its colors change")
            } finally {
                first.recycle()
                second.recycle()
            }
        } finally {
            test.runOnMainSync { activity.finish() }
            directory.deleteRecursively()
        }
    }

    /** The top/bottom samples must actually lose spatial contrast. A plain tint
     * passes neither the alpha-zero measurement nor the sharp interior check. */
    private suspend fun verifyViewportEdges(test: Instrumentation, activity: MainActivity, passed: (String) -> Unit) {
        val drawing = AtomicReference(Rect.Zero)
        val active = mutableStateOf(false)
        test.runOnMainSync {
            activity.setContent {
                SimpleChatTheme(ThemeMode.LIGHT, uiStyle = UiStylePreset.LIQUID) {
                    SimpleUiStyle(VisualStyle.LIQUID, dark = false,
                        liquid = LiquidSettings(blurDp = 10f, bendDp = 0f, rimPercent = 0f, reflectionPercent = 0f)) {
                        val source = rememberBackdropSource(true)
                        val upper = rememberBackdropSource(true)
                        val lower = rememberBackdropSource(true)
                        Box(Modifier.fillMaxSize().systemBarsPadding().onGloballyPositioned { drawing.set(it.boundsInWindow()) }) {
                            Box(Modifier.matchParentSize().recordBackdrop(source).drawBehind {
                                drawRect(Color.White)
                                // A span of text-like and broader detail avoids a
                                // frequency-specific pass for one stripe width.
                                val band = size.width / 3f
                                for ((index, width) in listOf(4.dp, 14.dp, 16.dp).withIndex()) {
                                    val tile = width.toPx()
                                    var x = index * band
                                    while (x < (index + 1) * band) {
                                        drawRect(Color.Black, Offset(x, 0f), Size(tile, size.height))
                                        x += tile * 2f
                                    }
                                }
                            })
                            val canvas = Color.Transparent
                            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().fillMaxHeight(.30f)
                                .progressiveGlassEdge(source?.scene, ViewportEdge.TOP, canvas, upper?.scene) { if (active.value) 1f else 0f })
                            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.30f)
                                .progressiveGlassEdge(source?.scene, ViewportEdge.BOTTOM, canvas, lower?.scene) { if (active.value) 1f else 0f })
                            // The same real 10dp / 36% plate is present in both frames. Only
                            // the progressive veil behind it changes.
                            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth(.38f).fillMaxHeight(.11f)
                                .styledSurface(Color.Transparent, SurfaceRole.PANEL, upper?.scene))
                            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth(.38f).fillMaxHeight(.11f)
                                .styledSurface(Color.Transparent, SurfaceRole.PANEL, lower?.scene))
                        }
                    }
                }
            }
        }
        withTimeout(8_000) { while (drawing.get().isEmpty) delay(50) }
        delay(750)
        val unfiltered = checkNotNull(test.uiAutomation.takeScreenshot())
        test.runOnMainSync { active.value = true }
        delay(950)
        val blurred = checkNotNull(test.uiAutomation.takeScreenshot())
        try {
            val r = drawing.get()
            fun variation(b: Bitmap, yFraction: Float, xStart: Float = .72f, xEnd: Float = .90f): Double {
                val y = (r.top + r.height * yFraction).toInt()
                val x0 = (r.left + r.width * xStart).toInt()
                val x1 = (r.left + r.width * xEnd).toInt()
                var sum = 0.0
                for (x in x0 until x1 - 1) {
                    sum += kotlin.math.abs(android.graphics.Color.red(b.getPixel(x, y)) - android.graphics.Color.red(b.getPixel(x + 1, y)))
                }
                return sum / (x1 - x0)
            }
            for ((outer, middle, inner) in listOf(Triple(.05f, .19f, .31f), Triple(.95f, .81f, .69f))) {
                val original = variation(unfiltered, outer)
                val soft = variation(blurred, outer)
                val transition = variation(blurred, middle)
                val sharp = variation(blurred, inner)
                check(original > 8.0 && soft < original * .55 && soft < transition && transition < sharp && sharp >= original * .94) {
                    "Progressive blur lost its radius gradient: original=$original outer=$soft middle=$transition interior=$sharp"
                }
                // A 10dp lens already smooths neighboring pixels. Compare peak
                // contrast over several full stripes, not a single-pixel derivative.
                fun probeContrast(frame: Bitmap): Int {
                    val y = (r.top + r.height * outer).toInt()
                    val samples = ((r.left + r.width * .37f).toInt() until (r.left + r.width * .63f).toInt())
                        .map { x -> android.graphics.Color.red(frame.getPixel(x, y)) }
                    return samples.max() - samples.min()
                }
                val probeBefore = probeContrast(unfiltered)
                val probeAfter = probeContrast(blurred)
                check(probeBefore > 20 && probeAfter < probeBefore * .55) {
                    "A lens reintroduced raw detail above the veil: raw=$probeBefore composed=$probeAfter"
                }
            }
            File(activity.cacheDir, "liquid-progressive-edges.png").outputStream().use { blurred.compress(Bitmap.CompressFormat.PNG, 100, it) }
            passed("Both viewport edges blur live detail with a changing radius; top/bottom lenses preserve the veil and the center stays sharp")
        } finally {
            unfiltered.recycle()
            blurred.recycle()
        }
    }

    /** The same pointer light paints the pressed face and only the edge of
     * a distinct neighboring lens. Screenshots include content above the face. */
    private suspend fun verifyNeighborLighting(test: Instrumentation, activity: MainActivity, passed: (String) -> Unit) {
        val a = AtomicReference(Rect.Zero)
        val b = AtomicReference(Rect.Zero)
        val night = mutableStateOf(false)
        test.runOnMainSync {
            activity.setContent {
                SimpleChatTheme(if (night.value) ThemeMode.DARK else ThemeMode.LIGHT, uiStyle = UiStylePreset.LIQUID) {
                    val source = rememberBackdropSource(true)
                    Box(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = Alignment.Center) {
                        Box(Modifier.matchParentSize().recordBackdrop(source).drawBehind {
                            drawRect(if (night.value) Color(0xff111119) else Color(0xffd4e3ed))
                        })
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.size(80.dp).onGloballyPositioned { a.set(it.boundsInWindow()) }
                                .styledSurface(Color.White.copy(alpha = .18f), SurfaceRole.PANEL, source?.scene))
                            Box(Modifier.size(80.dp).onGloballyPositioned { b.set(it.boundsInWindow()) }
                                .styledSurface(Color.White.copy(alpha = .18f), SurfaceRole.PANEL, source?.scene))
                        }
                    }
                }
            }
        }
        withTimeout(8_000) { while (a.get().isEmpty || b.get().isEmpty) delay(50) }
        for (dark in listOf(false, true)) {
            test.runOnMainSync { night.value = dark }
            delay(600)
            val before = checkNotNull(test.uiAutomation.takeScreenshot())
            val first = a.get()
            val second = b.get()
            val tick = SystemClock.uptimeMillis()
            val x = first.right - first.width * .10f
            val y = first.center.y
            val down = MotionEvent.obtain(tick, tick, MotionEvent.ACTION_DOWN, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            check(test.uiAutomation.injectInputEvent(down, true))
            down.recycle()
            try {
                delay(400)
                val after = checkNotNull(test.uiAutomation.takeScreenshot())
                try {
                    fun difference(rect: Rect, x0: Float, x1: Float): Double {
                        var sum = 0.0
                        var count = 0
                        val startX = (rect.left + rect.width * x0).toInt()
                        val endX = (rect.left + rect.width * x1).toInt()
                        for (py in (rect.top + rect.height * .35f).toInt() until (rect.top + rect.height * .65f).toInt()) {
                            for (px in startX until endX) {
                                val p = before.getPixel(px, py)
                                val q = after.getPixel(px, py)
                                sum += kotlin.math.abs(android.graphics.Color.red(p) - android.graphics.Color.red(q)) +
                                    kotlin.math.abs(android.graphics.Color.green(p) - android.graphics.Color.green(q)) +
                                    kotlin.math.abs(android.graphics.Color.blue(p) - android.graphics.Color.blue(q))
                                count++
                            }
                        }
                        return sum / count
                    }
                    val face = difference(first, .55f, .75f)
                    fun lightness(frame: Bitmap): Int {
                        val rgb = frame.getPixel(first.center.x.toInt(), first.center.y.toInt())
                        return android.graphics.Color.red(rgb) + android.graphics.Color.green(rgb) + android.graphics.Color.blue(rgb)
                    }
                    check(lightness(after) > lightness(before)) { "Press must brighten, not darken ($dark): ${lightness(before)} -> ${lightness(after)}" }
                    val adjacentEdge = difference(second, .01f, .06f)
                    val adjacentFace = difference(second, .30f, .60f)
                    check(face > 2.0 && adjacentEdge > .3 && adjacentEdge > adjacentFace * 1.5) {
                        "Neighbor lighting ($dark): face=$face edge=$adjacentEdge interior=$adjacentFace"
                    }
                    File(activity.cacheDir, "liquid-neighbor-${if (dark) "dark" else "light"}.png").outputStream().use {
                        after.compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                } finally { after.recycle() }
            } finally {
                val up = MotionEvent.obtain(tick, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, x, y, 0)
                    .apply { source = InputDevice.SOURCE_TOUCHSCREEN }
                test.uiAutomation.injectInputEvent(up, true)
                up.recycle()
                before.recycle()
            }
            delay(350)
        }
        passed("Press lamp lights the active face and the separate neighbor edge in light and dark themes")
    }

    private suspend fun verifyFusedPair(test: Instrumentation, activity: MainActivity, passed: (String) -> Unit, diameter: Int) {
        val box = AtomicReference(Rect.Zero)
        val first = java.util.concurrent.atomic.AtomicInteger()
        val second = java.util.concurrent.atomic.AtomicInteger()
        test.runOnMainSync {
            activity.setContent {
                SimpleChatTheme(ThemeMode.LIGHT, uiStyle = UiStylePreset.LIQUID) {
                    val source = rememberBackdropSource(true)
                    Box(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = Alignment.Center) {
                        Box(Modifier.matchParentSize().recordBackdrop(source).drawBehind { drawRect(Color.Black) })
                        FusedIconPair(Color.White.copy(alpha = .5f), source?.scene,
                            FusedAction(onClick = { first.incrementAndGet() }) {},
                            FusedAction(onClick = { second.incrementAndGet() }) {},
                            surfaceSize = diameter.dp, modifier = Modifier.onGloballyPositioned { box.set(it.boundsInWindow()) })
                    }
                }
            }
        }
        withTimeout(8_000) { while (box.get().isEmpty) delay(50) }
        delay(650)
        val bounds = box.get()
        val y = bounds.center.y
        val x = bounds.left + bounds.height * .5f
        val b = bounds.right - bounds.height * .5f
        val gap = bounds.center.x
        fun at(shot: Bitmap, px: Float, py: Float) = android.graphics.Color.red(shot.getPixel(px.toInt(), py.toInt()))
        fun snapshot() = checkNotNull(test.uiAutomation.takeScreenshot())
        fun pointer(time: Long, action: Int, px: Float, py: Float = y) {
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, px, py, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(test.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        val rest = snapshot()
        try {
            check(at(rest, gap, y) < 12 && at(rest, x, y) > 60 && at(rest, b, y) > 60) { "Resting lenses must not fuse" }
            val tick = SystemClock.uptimeMillis()
            pointer(tick, MotionEvent.ACTION_DOWN, x)
            try {
                delay(245)
                pointer(tick, MotionEvent.ACTION_MOVE, x + bounds.height * .47f)
                delay(250)
                val moved = snapshot()
                try {
                    check(at(moved, gap, y) > 75 && at(moved, gap, y - bounds.height * .09f) > 55) {
                        "The optical field did not connect the active lenses (center ${at(moved, gap, y)})"
                    }
                    val outside = at(moved, gap, y - bounds.height * .72f)
                    check(outside < 12) { "Light or tint leaked beyond the joined contour: $outside" }
                    File(activity.cacheDir, "liquid-fused-actions.png").outputStream().use { moved.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } finally { moved.recycle() }
            } finally { pointer(tick, MotionEvent.ACTION_CANCEL, x + bounds.height * .47f) }
            delay(750)
            val returned = snapshot()
            try { check(at(returned, gap, y) < 12) { "Pair did not separate on release" } } finally { returned.recycle() }
            check(first.get() == 0 && second.get() == 0) { "Drag cancellation dispatched an action" }
            for (px in listOf(x, b)) {
                val time = SystemClock.uptimeMillis()
                pointer(time, MotionEvent.ACTION_DOWN, px)
                delay(60)
                pointer(time, MotionEvent.ACTION_UP, px)
                delay(130)
            }
            check(first.get() == 1 && second.get() == 1) { "A fused pair must retain separate click targets" }
            passed("Liquid ${diameter}dp action pair uses a joined sampled contour and separates after release; hit targets remain independent")
        } finally { rest.recycle() }
    }
}
