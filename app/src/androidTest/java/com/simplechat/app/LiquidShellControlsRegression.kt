package com.simplechat.app

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import dev.simpleui.android.LiquidGrid
import dev.simpleui.android.SurfaceRole
import dev.simpleui.android.styledIconAction
import dev.simpleui.android.styledSurface
import com.simplechat.app.ui.common.AppSlider
import com.simplechat.app.ui.common.AppSwitch
import com.simplechat.app.ui.common.SegmentedSwitch
import com.simplechat.app.ui.theme.SimpleChatTheme
import com.simplechat.app.ui.theme.ThemeMode
import com.simplechat.app.ui.theme.UiStylePreset
import dev.simpleui.android.layeredPageTransform
import dev.simpleui.android.layeredPageShade
import dev.simpleui.android.RevealScaffold
import dev.simpleui.android.RevealSide
import dev.simpleui.android.RevealState
import dev.simpleui.android.rememberRevealState
import androidx.compose.ui.Alignment
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Real app controls and the shared page transition; no persisted settings. */
internal object LiquidShellControlsRegression {
    suspend fun run(test: Instrumentation, passed: (String) -> Unit) {
        val activity = test.startActivitySync(Intent(test.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
        val slider = AtomicReference(Rect.Zero)
        val toggle = AtomicReference(Rect.Zero)
        val segments = AtomicReference(Rect.Zero)
        var value by mutableFloatStateOf(0f)
        var checked by mutableStateOf(false)
        var selected by mutableIntStateOf(0)
        var style by mutableStateOf(UiStylePreset.LIQUID)
        fun save(tag: String): Bitmap = checkNotNull(test.uiAutomation.takeScreenshot()).also { image ->
            File(activity.cacheDir, "shell-controls-$tag.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        fun point(t: Long, action: Int, x: Float, y: Float) {
            val e = MotionEvent.obtain(t, SystemClock.uptimeMillis(), action, x, y, 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(test.uiAutomation.injectInputEvent(e, true)) } finally { e.recycle() }
        }
        suspend fun move(r: Rect, from: Float, to: Float, name: String, verifyWhileHeld: () -> Unit) {
            val y = r.center.y
            val x = r.left + r.width * from
            val target = r.left + r.width * to
            val t = SystemClock.uptimeMillis()
            point(t, MotionEvent.ACTION_DOWN, x, y)
            try {
                for (i in 1..8) { delay(26); point(t, MotionEvent.ACTION_MOVE, x + (target - x) * i / 8, y) }
                delay(220)
                verifyWhileHeld()
                save("$name-drag").recycle()
            } finally { point(t, MotionEvent.ACTION_UP, target, y) }
            delay(420)
            save("$name-release").recycle()
        }
        try {
            test.runOnMainSync {
                activity.setContent {
                    SimpleChatTheme(uiStyle = style) {
                        Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 28.dp),
                            verticalArrangement = Arrangement.spacedBy(32.dp)) {
                            Spacer(Modifier.height(100.dp))
                            AppSlider(value, { value = it }, intervals = 2,
                                modifier = Modifier.onGloballyPositioned { slider.set(it.boundsInWindow()) })
                            AppSwitch(checked, { checked = it },
                                modifier = Modifier.onGloballyPositioned { toggle.set(it.boundsInWindow()) })
                            SegmentedSwitch(listOf(0, 1, 2), selected, { selected = it }, { "Option $it" },
                                modifier = Modifier.onGloballyPositioned { segments.set(it.boundsInWindow()) })
                        }
                    }
                }
            }
            withTimeout(8_000) { while (segments.get().isEmpty || toggle.get().isEmpty || slider.get().isEmpty) delay(50) }
            for (theme in listOf(UiStylePreset.LIQUID, UiStylePreset.SIMPLE)) {
                test.runOnMainSync { style = theme; checked = false; value = 0f; selected = 0 }
                delay(400)
                val prefix = theme.name.lowercase()
                save("$prefix-idle").recycle()
                move(slider.get(), .10f, .91f, "$prefix-slider") { check(value == 1f) { "Slider lost snapping: $value" } }
                move(toggle.get(), .18f, .90f, "$prefix-switch") { check(!checked) { "Switch committed before release" } }
                check(checked) { "Switch drag did not commit on release" }
                move(segments.get(), .17f, .91f, "$prefix-segments") { check(selected == 0) { "Segment committed before release" } }
                check(selected == 2) { "Segment drag did not select destination: $selected" }
                passed("$theme: slider snaps to its last detent; switch and segmented selector commit only on release")
            }
            var page by mutableIntStateOf(0)
            test.runOnMainSync {
                activity.setContent {
                    val progress = updateTransition(page, label = "layeredVerification")
                    progress.AnimatedContent(modifier = Modifier.fillMaxSize().systemBarsPadding().clipToBounds(), transitionSpec = {
                        layeredPageTransform(targetState > initialState, 1600, LinearEasing)
                    }) { shown ->
                        Box(Modifier.fillMaxSize().then(layeredPageShade(shown == 0, 1600, LinearEasing))
                            .background(if (shown == 0) Color(0xffd8ebfd) else Color(0xffe67358)))
                    }
                }
            }
            delay(450)
            val before = save("transition-rest")
            try {
                for (target in listOf(1, 0)) {
                    test.runOnMainSync { page = target }
                    delay(650)
                    val mid = save("transition-${if (target == 1) "push" else "pop"}")
                    try {
                        val y = mid.height / 2
                        val left = mid.getPixel(mid.width / 8, y)
                        val right = mid.getPixel(mid.width * 7 / 8, y)
                        val original = before.getPixel(mid.width / 8, y)
                        check(android.graphics.Color.blue(left) < android.graphics.Color.blue(original) - 8 &&
                            android.graphics.Color.blue(left) > android.graphics.Color.red(left) &&
                            android.graphics.Color.red(right) > android.graphics.Color.blue(right) + 60) {
                            "Layered navigation $target did not show a dimmed underlying page and opaque top page: $left / $right"
                        }
                    } finally { mid.recycle() }
                    delay(1200)
                }
            } finally { before.recycle() }
            passed("Layered navigation: push and pop keep the deeper page opaque above the dimmed shallower page")

            verifyHeaderShadows(test, activity, passed, ::save)
            verifyFooterShadows(test, activity, passed, ::save)
            verifyDeferredSegmentedSelection(test, activity, passed, ::save, ::point)

            val area = AtomicReference(Rect.Zero)
            val sidebarMark = AtomicReference(Rect.Zero)
            val reveal = AtomicReference<RevealState>()
            val rear = Color(0xffee5050)
            val front = Color(0xff0ea550)
            test.runOnMainSync {
                activity.setContent {
                    SimpleChatTheme(uiStyle = UiStylePreset.LIQUID) {
                        Box(Modifier.fillMaxSize().systemBarsPadding()) {
                            val state = rememberRevealState()
                            SideEffect { reveal.set(state) }
                            RevealScaffold(state, front, "Close", startFraction = { .8f },
                                modifier = Modifier.onGloballyPositioned { area.set(it.boundsInWindow()) },
                                start = {
                                    Box(Modifier.fillMaxSize().background(rear)) {
                                        Box(Modifier.align(Alignment.CenterStart).padding(start = 55.dp)
                                            .size(8.dp, 24.dp).background(Color.Blue)
                                            .onGloballyPositioned { sidebarMark.set(it.boundsInWindow()) })
                                    }
                                },
                            ) {}
                        }
                    }
                }
            }
            withTimeout(5000) { while (area.get().isEmpty) delay(30) }
            val a = area.get()
            val x = a.left + a.width * .28f
            val y = a.center.y
            val xEnd = x + a.width * .36f
            val tick = SystemClock.uptimeMillis()
            point(tick, MotionEvent.ACTION_DOWN, x, y)
            val heldMark: Float
            try {
                for (i in 1..10) { delay(35); point(tick, MotionEvent.ACTION_MOVE, x + (xEnd - x) * i / 10f, y) }
                delay(350)
                heldMark = sidebarMark.get().left
                val held = save("reveal-held")
                try {
                    val fraction = reveal.get().fraction
                    check(reveal.get().side == RevealSide.START && fraction in .25f.. .65f) { "Wrong reveal fraction: $fraction" }
                    val red = android.graphics.Color.red(held.getPixel(a.left.toInt() + 6, y.toInt()))
                    check(red in 150..225) { "Lower page was not dimmed: $red" }
                    // The first 2 physical pixels inside the leading box edge
                    // show the red backing at the corner, not green foreground.
                    val edge = (a.left + a.width * .8f * fraction).toInt() + 2
                    val top = a.top.toInt() + 2
                    val corner = held.getPixel(edge, top)
                    val center = held.getPixel(edge + 6, y.toInt())
                    check(android.graphics.Color.red(corner) > android.graphics.Color.green(corner) &&
                        android.graphics.Color.green(center) > android.graphics.Color.red(center) + 60) {
                        "Foreground rectangle did not clip at its leading corner: $corner / $center"
                    }
                } finally { held.recycle() }
            } finally { point(tick, MotionEvent.ACTION_UP, xEnd, y) }
            withTimeout(5000) { while (reveal.get().fraction < .999f) delay(30) }
            delay(180)
            val opened = save("reveal-opened")
            try {
                check(sidebarMark.get().left > heldMark + 10f) { "Underlay did not travel at a different rate" }
                val red = android.graphics.Color.red(opened.getPixel(a.left.toInt() + 6, y.toInt()))
                check(red >= 233) { "Underlay stayed dark at rest: $red" }
            } finally { opened.recycle() }
            passed("Side reveal: underlay moves with parallax and brightens at rest; the front page clips to its rounded corner")
        } finally { test.runOnMainSync { activity.finish() } }
    }

    private suspend fun verifyHeaderShadows(
        test: Instrumentation,
        activity: ComponentActivity,
        passed: (String) -> Unit,
        capture: (String) -> Bitmap,
    ) {
        val circle = AtomicReference(Rect.Zero)
        val field = AtomicReference(Rect.Zero)
        test.runOnMainSync {
            activity.setContent {
                SimpleChatTheme(uiStyle = UiStylePreset.LIQUID) {
                    val glass = Color.White.copy(alpha = LiquidGrid.headerTintAlpha)
                    Box(Modifier.fillMaxSize().background(Color(0xffdedede)), contentAlignment = Alignment.Center) {
                        Row(horizontalArrangement = Arrangement.spacedBy(30.dp)) {
                            Box(Modifier.size(LiquidGrid.headerSurface).styledIconAction(glass, onClick = {})
                                .onGloballyPositioned { circle.set(it.boundsInWindow()) })
                            Box(Modifier.width(140.dp).height(LiquidGrid.headerSurface)
                                .styledSurface(glass, SurfaceRole.SEARCH)
                                .onGloballyPositioned { field.set(it.boundsInWindow()) })
                        }
                    }
                }
            }
        }
        withTimeout(5000) { while (circle.get().isEmpty || field.get().isEmpty) delay(30) }
        delay(240)
        val frame = capture("header-shadow-match")
        try {
            fun red(rect: Rect, fraction: Float) = android.graphics.Color.red(frame.getPixel(
                rect.center.x.toInt(), (rect.bottom + rect.height * fraction).toInt(),
            ))
            // Compare actual rendered falloff at equivalent bottom offsets.
            val a = circle.get()
            val b = field.get()
            check(a.height == b.height)
            check(red(a, .12f) < 220 && red(b, .12f) < 220) { "Missing circle or search shadow" }
            for (fraction in listOf(.12f, .20f, .32f, .58f)) {
                check(kotlin.math.abs(red(a, fraction) - red(b, fraction)) <= 2) {
                    "Circle and search shadow disagree at $fraction: " + red(a, fraction) + " / " + red(b, fraction)
                }
            }
            passed("Liquid header: return circle and search pill match at four shadow offsets")
        } finally { frame.recycle() }
    }

    /**
     * Sidebar footer parity: a round styledIconAction and the two-hit-capacity
     * ACTION_GROUP capsule must have the same height and the same soft shadow
     * falloff at the bottom center. They are laid out as independent siblings
     * with a gap wider than the shadow radius so neither can contaminate the
     * other's centre column or the unpolluted backdrop probe.
     */
    private suspend fun verifyFooterShadows(
        test: Instrumentation,
        activity: ComponentActivity,
        passed: (String) -> Unit,
        capture: (String) -> Bitmap,
    ) {
        val circle = AtomicReference(Rect.Zero)
        val capsule = AtomicReference(Rect.Zero)
        val glass = Color.White.copy(alpha = LiquidGrid.headerTintAlpha)

        test.runOnMainSync {
            activity.setContent {
                SimpleChatTheme(themeMode = ThemeMode.LIGHT, uiStyle = UiStylePreset.LIQUID) {
                    FooterShadowFixture(Color(0xffdedede), glass, circle, capsule)
                }
            }
        }
        withTimeout(5_000) { while (circle.get().isEmpty || capsule.get().isEmpty) delay(30) }
        delay(240)
        val frame = capture("footer-shadow-match")
        try {
            val round = circle.get()
            val group = capsule.get()
            val density = activity.resources.displayMetrics.density
            val expectedHeight = LiquidGrid.footerSurface.value * density

            check(kotlin.math.abs(round.height - group.height) <= .5f) {
                "Footer circle and ACTION_GROUP capsule differ in height: ${round.height} / ${group.height}"
            }
            check(kotlin.math.abs(round.top - group.top) <= .5f &&
                kotlin.math.abs(round.bottom - group.bottom) <= .5f) {
                "Footer circle and ACTION_GROUP capsule are not aligned on one baseline: " +
                    "${round.top}..${round.bottom} / ${group.top}..${group.bottom}"
            }
            check(kotlin.math.abs(round.height - expectedHeight) <= 2f) {
                "Footer circle did not use LiquidGrid.footerSurface: ${round.height} vs $expectedHeight"
            }

            fun redAt(rect: Rect, fraction: Float): Int = android.graphics.Color.red(frame.getPixel(
                rect.center.x.toInt(),
                (rect.bottom + rect.height * fraction).toInt(),
            ))
            // The middle of the 96dp gap is >45dp away from both shadow centres.
            fun backdropAt(fraction: Float): Int = android.graphics.Color.red(frame.getPixel(
                ((round.right + group.left) / 2f).toInt(),
                (round.bottom + round.height * fraction).toInt(),
            ))

            for (fraction in listOf(.12f, .20f, .32f, .58f)) {
                val circleRed = redAt(round, fraction)
                val capsuleRed = redAt(group, fraction)
                check(kotlin.math.abs(circleRed - capsuleRed) <= 2) {
                    "Footer circle and ACTION_GROUP shadow disagree at $fraction: " +
                        "$circleRed / $capsuleRed"
                }
            }
            // Prove the probe is looking at rendered shadow, not a uniformly
            // darkened screenshot: the gap keeps the backdrop value while both
            // controls are measurably darker at the near shadow offsets.
            for (fraction in listOf(.12f, .20f)) {
                val backdrop = backdropAt(fraction)
                check(backdrop >= 219) {
                    "Footer fixture backdrop was darkened before shadow comparison at $fraction: $backdrop"
                }
                check(redAt(round, fraction) <= backdrop - 2) {
                    "Footer circle shadow is missing at $fraction: ${redAt(round, fraction)} vs $backdrop"
                }
                check(redAt(group, fraction) <= backdrop - 2) {
                    "Footer ACTION_GROUP shadow is missing at $fraction: ${redAt(group, fraction)} vs $backdrop"
                }
            }
            passed("Liquid footer: circle and ACTION_GROUP capsule share LiquidGrid.footerSurface height and match real shadow falloff at four bottom-centre offsets")
        } finally { frame.recycle() }

        circle.set(Rect.Zero)
        capsule.set(Rect.Zero)
        test.runOnMainSync {
            activity.setContent {
                SimpleChatTheme(themeMode = ThemeMode.DARK, uiStyle = UiStylePreset.LIQUID) {
                    FooterShadowFixture(Color(0xff141414), glass, circle, capsule)
                }
            }
        }
        withTimeout(5_000) { while (circle.get().isEmpty || capsule.get().isEmpty) delay(30) }
        delay(240)
        val darkFrame = capture("footer-shadow-dark")
        try {
            val round = circle.get()
            val group = capsule.get()

            fun pixelAt(rect: Rect, fraction: Float): Int = darkFrame.getPixel(
                rect.center.x.toInt(),
                (rect.bottom + rect.height * fraction).toInt(),
            )
            fun darkBackdropAt(fraction: Float): Int = darkFrame.getPixel(
                ((round.right + group.left) / 2f).toInt(),
                (round.bottom + round.height * fraction).toInt(),
            )
            fun luma(color: Int): Float =
                .2126f * android.graphics.Color.red(color) +
                    .7152f * android.graphics.Color.green(color) +
                    .0722f * android.graphics.Color.blue(color)

            for (fraction in listOf(.08f, .12f, .20f, .32f)) {
                val backdrop = luma(darkBackdropAt(fraction))
                for ((name, rect) in listOf("circle" to round, "capsule" to group)) {
                    val sample = luma(pixelAt(rect, fraction))
                    check(sample <= backdrop + 1.5f) {
                        "Dark footer $name has a bright outer halo at $fraction: $sample vs backdrop $backdrop"
                    }
                }
            }
            passed("Liquid footer dark: circle and ACTION_GROUP capsule have no bright outer halo below the surface")
        } finally { darkFrame.recycle() }
    }

    /**
     * A controlled parent (Pager.settledPage) may only publish the new selected
     * value after its async animation completes. Release must therefore keep
     * the dragged target on screen while the old selected value is still
     * authoritative, commit once, and align with the destination when the
     * parent finally publishes it. A manual gate makes the interval explicit
     * instead of depending on a device-speed-sensitive sleep.
     */
    private suspend fun verifyDeferredSegmentedSelection(
        test: Instrumentation,
        activity: ComponentActivity,
        passed: (String) -> Unit,
        capture: (String) -> Bitmap,
        point: (Long, Int, Float, Float) -> Unit,
    ) {
        val bounds = AtomicReference(Rect.Zero)
        val selectedSlot = AtomicReference(0)
        val commits = AtomicReference(0)
        val gate = AtomicReference<CompletableDeferred<Unit>?>(null)

        test.runOnMainSync {
            activity.setContent {
                SimpleChatTheme(themeMode = ThemeMode.LIGHT, uiStyle = UiStylePreset.LIQUID) {
                    DeferredSegmentedFixture(bounds, selectedSlot, commits, gate)
                }
            }
        }
        withTimeout(5_000) { while (bounds.get().isEmpty || gate.get() == null) delay(30) }
        delay(240)

        val rect = bounds.get()
        val density = activity.resources.displayMetrics.density
        val y = rect.center.y
        val xDown = rect.left + rect.width * .14f
        val xUp = rect.left + rect.width * .86f
        val downTime = SystemClock.uptimeMillis()
        point(downTime, MotionEvent.ACTION_DOWN, xDown, y)
        try {
            for (i in 1..8) {
                delay(26)
                point(downTime, MotionEvent.ACTION_MOVE, xDown + (xUp - xDown) * i / 8f, y)
            }
            delay(60)
            check(selectedSlot.get() == 0) { "Segmented selection changed while the drag was held" }
            check(commits.get() == 0) { "SegmentedSwitch committed before pointer release" }
        } finally {
            point(downTime, MotionEvent.ACTION_UP, xUp, y)
        }
        withTimeout(1_000) { while (commits.get() < 1) delay(10) }
        check(selectedSlot.get() == 0) { "Controlled parent confirmed before the deferred gate open" }
        check(commits.get() == 1) { "Segment drag release should commit once, got ${commits.get()}" }
        // Let the release spring settle onto the pending slot while the
        // controlled parent is still gated on the old selected value.
        delay(220)

        fun luma(color: Int): Float =
            .2126f * android.graphics.Color.red(color) +
                .7152f * android.graphics.Color.green(color) +
                .0722f * android.graphics.Color.blue(color)

        fun segmentCenterX(index: Int): Float {
            val inset = 3f * density
            val segment = (rect.width - inset * 2f) / 3f
            return rect.left + inset + (index + .5f) * segment
        }

        // Probe above the text glyphs inside the top of the indicator. The
        // track is uniform there, so the longest run differing from the
        // row's median luminance is the indicator's rounded cross-section.
        fun indicatorCenterX(frame: Bitmap): Float {
            val inset = 3f * density
            val probeY = (rect.top + inset + 3f * density).toInt().coerceIn(0, frame.height - 1)
            // At 3dp below the indicator's top the pill's rounded corner cuts
            // ~9.5dp from each end; 11dp keeps the probe just inside both the
            // indicator and track interior without touching outside backdrop.
            val startX = (rect.left + inset + 11f * density).toInt().coerceIn(0, frame.width - 1)
            val endX = (rect.right - inset - 11f * density).toInt().coerceIn(startX + 1, frame.width - 1)
            val row = (startX..endX).map { x -> luma(frame.getPixel(x, probeY)) }.sorted()
            val backdrop = row[row.size / 2]
            val threshold = maxOf(5f, backdrop * .02f)
            var bestStart = -1
            var bestEnd = -1
            var runStart = -1
            for (x in startX..endX) {
                val differs = kotlin.math.abs(luma(frame.getPixel(x, probeY)) - backdrop) > threshold
                if (differs) {
                    if (runStart < 0) runStart = x
                } else if (runStart >= 0) {
                    if (x - 1 - runStart > bestEnd - bestStart) {
                        bestStart = runStart
                        bestEnd = x - 1
                    }
                    runStart = -1
                }
            }
            if (runStart >= 0 && endX - runStart > bestEnd - bestStart) {
                bestStart = runStart
                bestEnd = endX
            }
            check(bestStart >= 0) { "Could not find the segmented indicator at probeY=$probeY" }
            return (bestStart + bestEnd) / 2f
        }

        val targetCenter = segmentCenterX(2)
        val oldCenter = segmentCenterX(0)
        val pending = capture("segments-deferred-pending")
        try {
            check(selectedSlot.get() == 0) { "Parent value changed during the unconfirmed interval" }
            check(commits.get() == 1) { "The pending interval re-called onSelect: ${commits.get()}" }
            val center = indicatorCenterX(pending)
            check(kotlin.math.abs(center - targetCenter) <= 4f * density) {
                "Segmented indicator bounced toward the old selected value: center=$center " +
                    "target=$targetCenter old=$oldCenter"
            }
            check(kotlin.math.abs(center - oldCenter) > 10f * density) {
                "Segmented indicator did not leave the old selected segment: center=$center old=$oldCenter"
            }
        } finally { pending.recycle() }

        checkNotNull(gate.get()).complete(Unit)
        withTimeout(3_000) { while (selectedSlot.get() != 2) delay(20) }
        delay(360)
        val settled = capture("segments-deferred-settled")
        try {
            val center = indicatorCenterX(settled)
            check(kotlin.math.abs(center - targetCenter) <= 3f * density) {
                "Segmented indicator did not align with the confirmed parent target: center=$center " +
                    "target=$targetCenter"
            }
            check(selectedSlot.get() == 2) { "Controlled parent never published the target value" }
            check(commits.get() == 1) { "Confirming the parent value re-called onSelect: ${commits.get()}" }
        } finally { settled.recycle() }
        passed("Liquid segmented: async controlled selection holds the released target during the unconfirmed interval, then aligns with the parent without bouncing or re-committing")
    }
}

/**
 * Isolated footer material fixture: one round styledIconAction and one
 * two-slot ACTION_GROUP styledSurface, both sized with the production footer
 * token. The 96dp gap exceeds the soft shadow radius for clean centre probes.
 */
@Composable
private fun FooterShadowFixture(
    backdrop: Color,
    tint: Color,
    circle: AtomicReference<Rect>,
    capsule: AtomicReference<Rect>,
) {
    Box(Modifier.fillMaxSize().background(backdrop), contentAlignment = Alignment.Center) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(96.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(LiquidGrid.footerSurface)
                    .styledIconAction(tint, onClick = {})
                    .onGloballyPositioned { circle.set(it.boundsInWindow()) },
            )
            Row(
                Modifier.height(LiquidGrid.footerSurface)
                    .styledSurface(tint, SurfaceRole.ACTION_GROUP)
                    .onGloballyPositioned { capsule.set(it.boundsInWindow()) },
            ) {
                // Two independent 48dp hit slots in production; two equal
                // spacers reproduce the capsule's 2 * footerSurface width.
                Spacer(Modifier.size(LiquidGrid.footerSurface))
                Spacer(Modifier.size(LiquidGrid.footerSurface))
            }
        }
    }
}

@Composable
private fun DeferredSegmentedFixture(
    bounds: AtomicReference<Rect>,
    selectedSlot: AtomicReference<Int>,
    commits: AtomicReference<Int>,
    gate: AtomicReference<CompletableDeferred<Unit>?>,
) {
    var selected by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val release = remember { CompletableDeferred<Unit>() }
    SideEffect {
        selectedSlot.set(selected)
        gate.set(release)
    }
    Box(
        Modifier.fillMaxSize().background(Color(0xffdedede)).padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        SegmentedSwitch(
            options = listOf(0, 1, 2),
            selected = selected,
            onSelect = { target ->
                commits.set(commits.get() + 1)
                scope.launch {
                    release.await()
                    selected = target
                }
            },
            label = { "Option $it" },
            modifier = Modifier.onGloballyPositioned { bounds.set(it.boundsInWindow()) },
        )
    }
}
