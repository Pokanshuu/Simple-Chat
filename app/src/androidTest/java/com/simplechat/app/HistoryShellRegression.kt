package com.simplechat.app

import android.app.Instrumentation
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.simplechat.app.ui.theme.LocalWallpaper
import com.simplechat.app.ui.theme.WallpaperState
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import com.simplechat.app.data.ChatRepository
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.db.AppDatabase
import com.simplechat.app.net.ChatApi
import com.simplechat.app.net.SseClient
import com.simplechat.app.net.anthropic.AnthropicApi
import com.simplechat.app.ui.ChatRootContent
import com.simplechat.app.ui.chat.ChatViewModel
import com.simplechat.app.ui.chat.ConversationMode
import com.simplechat.app.ui.chat.MessageStatus
import com.simplechat.app.ui.favorites.FavoritesViewModel
import com.simplechat.app.data.FavoriteGroupMode
import com.simplechat.app.data.FavoriteSort
import com.simplechat.app.ui.history.HistoryViewModel
import com.simplechat.app.ui.theme.ApplySystemBarAppearance
import com.simplechat.app.ui.theme.InputStylePreset
import com.simplechat.app.ui.theme.MenuBackdropHost
import com.simplechat.app.ui.theme.SimpleChatTheme
import com.simplechat.app.ui.theme.ThemeMode
import com.simplechat.app.ui.theme.UiStylePreset
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Real post-onboarding shell, separate repository and preferences. The test
 * never changes the user's conversations or the app's current theme settings. */
internal object HistoryShellRegression {
    suspend fun run(test: Instrumentation, passed: (String) -> Unit, variant: String) {
        val wide = variant.startsWith("wide")
        val liquid = wide || variant.contains("liquid")
        val dark = wide || variant.contains("dark")
        val floating = variant.contains("floating")
        val clippedSearch = variant.contains("simple-search-clip")
        val realSettings = variant.contains("settings")
        val gridOnly = variant.contains("grid")
        val fixture = File(test.targetContext.cacheDir, "history-shell-${SystemClock.uptimeMillis()}").apply { mkdirs() }
        val context = object : ContextWrapper(test.targetContext) {
            override fun getApplicationContext() = this
            override fun getFilesDir() = fixture
        }
        val testWallpaper = mutableStateOf(WallpaperState())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = SettingsStore(context, PreferenceDataStoreFactory.create(scope = scope) { File(fixture, "settings.preferences_pb") })
        if (realSettings) {
            store.setUiStyle(if (liquid) "LIQUID" else "SIMPLE")
            store.setThemeMode(if (dark) "DARK" else "LIGHT")
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repo = ChatRepository(db, context)
        val client = ChatApi.defaultClient().newBuilder().addInterceptor { error("History test must not send network requests") }.build()
        val json = ChatApi.defaultJson()
        val firstTitle = "History row Alpha"
        val secondTitle = "History row Delta"
        val currentTitle = "History active thread"
        val alpha = repo.createConversation(ConversationMode.CREATIVE, "DEEPSEEK", "deepseek-flash", title = firstTitle)
        val delta = repo.createConversation(ConversationMode.CREATIVE, "DEEPSEEK", "deepseek-flash", title = secondTitle)
        if (floating || clippedSearch) repeat(36) { index ->
            repo.createConversation(ConversationMode.CREATIVE, "DEEPSEEK", "deepseek-flash", title = "Floating history row ${index + 1}")
        }
        val current = repo.createConversation(ConversationMode.CREATIVE, "DEEPSEEK", "deepseek-flash", title = currentTitle)
        val question = repo.appendUserMessage(current, "Review the fixture code")
        val reply = repo.beginAssistantMessage(current, question.id)
        val code = "CODE_SCROLL_START  " + (1..55).joinToString("  ") { "cell_$it" } + "  CODE_SCROLL_END"
        repo.finishMessage(reply, "```text\n$code\n```", null, MessageStatus.DONE)
        val chat = withContext(Dispatchers.Main) {
            ChatViewModel(ChatApi(client, SseClient(client, json), AnthropicApi(client, json), json), store, repo, "history-shell")
                .apply { openConversation(current) }
        }
        val history = withContext(Dispatchers.Main) { HistoryViewModel(repo, store) }
        val favorites = withContext(Dispatchers.Main) { FavoritesViewModel(repo, store) }
        val activity = test.startActivitySync(Intent(test.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val automation = test.uiAutomation
        fun find(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
            if (Build.VERSION.SDK_INT >= 33) automation.clearCache()
            fun visit(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                if (Build.VERSION.SDK_INT < 33 && !node.refresh()) return null
                if (node.isVisibleToUser && predicate(node)) return node
                for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it)?.let { hit -> return hit } }
                return null
            }
            return automation.rootInActiveWindow?.let(::visit)
        }
        suspend fun node(name: String, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo =
            try { withTimeout(10_000) {
                var result = find(predicate)
                while (result == null) { delay(50); result = find(predicate) }
                result
            } } catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Missing $name ($variant)", e) }
        fun label(id: Int) = activity.getString(id)
        fun matches(n: AccessibilityNodeInfo, text: String) = n.text?.toString() == text || n.contentDescription?.toString() == text
        suspend fun named(id: Int) = node(label(id)) { matches(it, label(id)) }
        suspend fun text(value: String) = node(value) { matches(it, value) }
        fun bounds(n: AccessibilityNodeInfo) = Rect().also(n::getBoundsInScreen)
        fun action(n: AccessibilityNodeInfo) = generateSequence(n) { it.parent }.first { it.isClickable }
        suspend fun tap(n: AccessibilityNodeInfo) {
            val label = n.text?.toString() ?: n.contentDescription?.toString()
            if (label == null) {
                check(action(n).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                delay(360)
                return
            }
            // MIUI/Android 12 may intermittently omit the clickable flag on the
            // merged tab node. Poll briefly; if the semantic action is missing,
            // record the accessibility tree and fall back to a real touch at
            // the label's centre so functional regressions can still proceed.
            var target: AccessibilityNodeInfo? = null
            val deadline = SystemClock.uptimeMillis() + 2_500
            while (SystemClock.uptimeMillis() < deadline && target == null) {
                target = find { matches(it, label) && generateSequence(it) { p -> p.parent }.any { p -> p.isClickable } }
                if (target == null) delay(50)
            }
            if (target != null) {
                check(action(target!!).performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Could not click $label" }
                delay(360)
                return
            }
            val textNode = find { matches(it, label) }
            val descendants = textNode?.let { leaf ->
                generateSequence(leaf) { it.parent }.take(8).joinToString(" <- ") { p ->
                    "${p.className?.toString()?.substringAfterLast('.')}(click=${p.isClickable},text=${p.text},desc=${p.contentDescription})"
                }
            }
            android.util.Log.w("HistoryTap", "no semantic click for '$label'; chain=$descendants")
            check(textNode != null) { "Missing tap target $label (no text node)" }
            val rect = bounds(textNode!!)
            val down = SystemClock.uptimeMillis()
            for (phase in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                if (phase == MotionEvent.ACTION_UP) SystemClock.sleep(70)
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), phase, rect.exactCenterX(), rect.exactCenterY(), 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
            }
            delay(360)
        }
        suspend fun back() {
            test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            delay(480)
        }
        fun save(name: String): Bitmap = checkNotNull(automation.takeScreenshot()).also { bitmap ->
            File(activity.cacheDir, "history-shell-$variant-$name.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        suspend fun drawer() {
            if (!wide) tap(named(R.string.topbar_history))
            named(R.string.history_manage_selection)
        }
        suspend fun drag(x: Float, y: Float, dx: Float, dy: Float) {
            val start = SystemClock.uptimeMillis()
            for (i in 0..18) {
                val phase = when (i) { 0 -> MotionEvent.ACTION_DOWN; 18 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), phase, x + dx * i / 18, y + dy * i / 18, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
                delay(16)
            }
            delay(600)
        }
        suspend fun verifyTrashBackdrop() {
            val ids = (1..24).map { index ->
                repo.createConversation(ConversationMode.CREATIVE, "DEEPSEEK", "deepseek-flash", title = "Recycle optical row $index")
            }
            repo.trashConversations(ids)
            node("populated trash") { it.text?.startsWith("Recycle optical row") == true }
            val title = bounds(named(R.string.trash_title))
            val tabs = bounds(named(R.string.trash_conversations_tab))
            val before = save("trash-filled-top")
            try {
                val view = Rect().also { activity.window.decorView.getWindowVisibleDisplayFrame(it) }
                drag(view.exactCenterX(), view.height() * .82f, 0f, -view.height() * .46f)
                check(bounds(named(R.string.trash_title)) == title) { "Trash title moved with the rows" }
                check(bounds(named(R.string.trash_conversations_tab)) == tabs) { "Trash tabs moved with the rows" }
                val coveredRow = find {
                    it.text?.startsWith("Recycle optical row") == true && bounds(it).top < tabs.bottom
                }
                if (liquid) check(coveredRow != null) { "Trash rows stopped below the floating header" }
                val after = save("trash-filled-scrolled")
                try {
                    val differences = (title.top until tabs.bottom step 2).sumOf { y ->
                        (20 until after.width - 20 step 2).count { x -> before.getPixel(x, y) != after.getPixel(x, y) }
                    }
                    if (liquid) check(differences > 80) { "Floating trash header did not respond to the scrolling backdrop: $differences pixels" }
                } finally { after.recycle() }
                tap(named(R.string.trash_messages_tab))
                named(R.string.trash_messages_empty)
                tap(named(R.string.trash_conversations_tab))
                if (liquid) node("preserved trash scroll position") { it.text?.startsWith("Recycle optical row") == true && bounds(it).top < tabs.bottom }
            } finally { before.recycle() }
            passed(if (liquid) "Liquid recycle bin: actual rows scroll behind fixed title/tabs; top backdrop updates; per-tab scroll position survives switching"
                else "Simple recycle bin: title and tabs stay fixed while the content viewport scrolls")
        }

        suspend fun verifyRecycleBin() {
            tap(named(R.string.settings_data))
            val scroller = generateSequence(named(R.string.trash_title)) { it.parent }.firstOrNull { it.isScrollable }
            repeat(5) {
                val entry = find { matches(it, label(R.string.trash_title)) && generateSequence(it) { n -> n.parent }.any { n -> n.isClickable } }
                if (entry == null && scroller != null) {
                    scroller.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    delay(400)
                }
            }
            tap(node("recycle bin entry") { matches(it, label(R.string.trash_title)) && generateSequence(it) { n -> n.parent }.any { n -> n.isClickable } })
            val conversations = named(R.string.trash_conversations_tab)
            val messages = named(R.string.trash_messages_tab)
            named(R.string.trash_empty_hint)
            save("trash-conversations").recycle()
            val left = bounds(conversations)
            val right = bounds(messages)
            node("correct trash tabs") { it.viewIdResourceName == if (liquid) "liquid-trash-tabs" else "simple-trash-tabs" }
            check(find { it.viewIdResourceName == if (liquid) "simple-trash-tabs" else "liquid-trash-tabs" } == null)
            if (liquid) {
                drag(left.exactCenterX(), left.exactCenterY(), right.exactCenterX() - left.exactCenterX(), 0f)
            } else {
                tap(messages)
                named(R.string.trash_messages_empty)
                tap(named(R.string.trash_conversations_tab))
                named(R.string.trash_empty_hint)
                val view = Rect().also { activity.window.decorView.getWindowVisibleDisplayFrame(it) }
                drag(view.width() * .8f, view.exactCenterY(), -view.width() * .62f, 0f)
            }
            named(R.string.trash_messages_empty)
            save("trash-messages").recycle()
            tap(named(R.string.trash_conversations_tab))
            named(R.string.trash_empty_hint)
            verifyTrashBackdrop()
            back()
            named(R.string.trash_title)
            back()
            named(R.string.settings_appearance)
        }

        suspend fun verifyThemeEditorTabs() {
            val settings = named(R.string.settings_custom_theme)
            tap(settings)
            named(R.string.wallpaper_editor_title)
            tap(named(R.string.theme_text_tab))
            named(R.string.theme_text_size)
            save("theme-editor-text").recycle()
            val from = bounds(named(R.string.theme_text_tab))
            val to = bounds(named(R.string.theme_glass_and_panels))
            if (liquid) drag(from.exactCenterX(), from.exactCenterY(), to.exactCenterX() - from.exactCenterX(), 0f)
            else tap(named(R.string.theme_glass_and_panels))
            save("theme-editor-after-tab-drag").recycle()
            named(R.string.theme_base_opacity)
            named(if (liquid) R.string.theme_liquid_blur else R.string.theme_acrylic_strength)
            save("theme-editor-interface").recycle()
            if (liquid) {
                val opacity = bounds(named(R.string.theme_base_opacity))
                val blur = bounds(named(R.string.theme_liquid_blur))
                val width = activity.window.decorView.width.toFloat()
                val delta = 24f * activity.resources.displayMetrics.density
                drag(width * .17f, opacity.bottom + delta, width * .38f, 0f)
                drag(width * .17f, blur.bottom + delta, width * .48f, 0f)
                save("theme-editor-adjusted").recycle()
                tap(named(R.string.action_save))
                withTimeout(6_000) { store.flow.first { it.wallpaperPanelAlpha > .50f && it.floatingGlass > .25f } }
                named(R.string.settings_custom_theme)
                passed("Liquid panel opacity and blur sliders apply and persist independently")
                return
            }
            named(if (dark) R.string.theme_text_switch_to_light else R.string.theme_text_switch_to_dark)
            back()
            named(R.string.settings_custom_theme)
        }

        suspend fun verifyAppearanceDropdowns() {
            val themeHeading = bounds(named(R.string.settings_accent))
            val interfaceRow = bounds(named(R.string.settings_ui_style))
            val composerRow = bounds(named(R.string.settings_input_style))
            check(themeHeading.bottom < interfaceRow.top && interfaceRow.bottom < composerRow.top) {
                "Both style rows must be under the Theme heading, in order"
            }
            check(find { matches(it, label(R.string.input_style_chatgpt)) } == null) { "GPT should not be an inline radio option" }
            save("settings-appearance").recycle()

            tap(named(R.string.settings_input_style))
            named(R.string.input_style_chatgpt)
            save("settings-composer-menu").recycle()
            if (liquid) {
                delay(300) // Measure the resting popup, not an opening transform frame.
                val from = bounds(named(R.string.input_style_simple))
                val to = bounds(named(R.string.input_style_chatgpt))
                val scale = activity.resources.displayMetrics.density
                val outer = bounds(node("Liquid popup surface") { it.viewIdResourceName == "liquid-menu-surface" })
                val row = bounds(node("Liquid popup row") { it.viewIdResourceName == "liquid-menu-item" })
                check(kotlin.math.abs(outer.width() - 192f * scale) <= 2f &&
                    kotlin.math.abs(row.height() - 46f * scale) <= 2f &&
                    kotlin.math.abs(row.left - outer.left - 3f * scale) <= 1.5f) {
                    "Compact Liquid popup changed its shape or hit height: $outer / $row at $scale"
                }
                val down = SystemClock.uptimeMillis()
                fun hover(phase: Int, x: Float, y: Float) {
                    val mouse = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
                    val where = MotionEvent.PointerCoords().apply { this.x = x; this.y = y }
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), phase, 1,
                        arrayOf(mouse), arrayOf(where), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
                    try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
                }
                val x = to.exactCenterX()
                val y = to.exactCenterY()
                val before = save("menu-hover-before")
                try {
                    hover(MotionEvent.ACTION_HOVER_ENTER, x, from.exactCenterY())
                    hover(MotionEvent.ACTION_HOVER_MOVE, x, from.exactCenterY())
                    delay(180)
                    hover(MotionEvent.ACTION_HOVER_MOVE, x, y)
                    delay(320)
                    val after = save("menu-hover-neutral")
                    try {
                        fun channels(image: Bitmap) = image.getPixel(x.toInt(), y.toInt()).let {
                            listOf(android.graphics.Color.red(it), android.graphics.Color.green(it), android.graphics.Color.blue(it))
                        }
                        val gain = channels(after).zip(channels(before)) { a, b -> a - b }
                        check(gain.max() - gain.min() <= 5 && if (dark) gain.min() >= 4 else gain.max() <= -4) {
                            "Hover reintroduced a theme tint or did not draw the moving mask: $gain, dark=$dark"
                        }
                    } finally { after.recycle() }
                    check(store.flow.first().inputStyleId == "SIMPLE") { "Mouse hover committed without a click" }
                    passed("Compact Liquid popup: shared 192dp width, retained 46dp rows, neutral animated mouse hover with no commit")
                } finally {
                    hover(MotionEvent.ACTION_HOVER_EXIT, x, y)
                    before.recycle()
                }
            }
            back()
            named(R.string.settings_input_style)
            check(store.flow.first().inputStyleId == "SIMPLE") { "Dismissing the dropdown changed the layout" }

            tap(named(R.string.settings_input_style))
            if (liquid) {
                val from = bounds(named(R.string.input_style_simple))
                val to = bounds(named(R.string.input_style_chatgpt))
                val down = SystemClock.uptimeMillis()
                fun pointer(action: Int, x: Float, y: Float) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
                }
                pointer(MotionEvent.ACTION_DOWN, from.exactCenterX(), from.exactCenterY())
                pointer(MotionEvent.ACTION_MOVE, to.exactCenterX(), to.exactCenterY())
                delay(200)
                save("menu-drag-while-held").recycle()
                check(store.flow.first().inputStyleId == "SIMPLE") { "Changed before releasing the menu" }
                pointer(MotionEvent.ACTION_UP, 1f, to.exactCenterY())
                delay(300)
                check(store.flow.first().inputStyleId == "SIMPLE") { "Menu committed after leaving its bounds" }
                named(R.string.input_style_chatgpt)
                drag(from.exactCenterX(), from.exactCenterY(), to.exactCenterX() - from.exactCenterX(), to.exactCenterY() - from.exactCenterY())
                passed("Popup: drag preview does not commit, release outside cancels, release in the second row selects it")
            } else tap(named(R.string.input_style_chatgpt))
            withTimeout(5_000) { store.flow.first { it.inputStyleId == "CHATGPT" && it.uiStyleId == (if (liquid) "LIQUID" else "SIMPLE") } }
            named(R.string.settings_ui_style)
            save("settings-appearance-gpt").recycle()

            tap(named(R.string.settings_ui_style))
            named(R.string.ui_style_liquid)
            save("settings-interface-menu").recycle()
            tap(named(R.string.ui_style_simple))
            withTimeout(5_000) { store.flow.first { it.uiStyleId == "SIMPLE" && it.inputStyleId == "CHATGPT" } }
            tap(named(R.string.settings_input_style))
            tap(named(R.string.input_style_simple))
            withTimeout(5_000) { store.flow.first { it.uiStyleId == "SIMPLE" && it.inputStyleId == "SIMPLE" } }
            tap(named(R.string.settings_ui_style))
            tap(named(if (liquid) R.string.ui_style_liquid else R.string.ui_style_simple))
            withTimeout(5_000) { store.flow.first { it.uiStyleId == (if (liquid) "LIQUID" else "SIMPLE") && it.inputStyleId == "SIMPLE" } }
            named(R.string.settings_input_style)
            passed("Appearance theme card: two separate dropdowns, dismissal leaves state unchanged, all four style/layout combinations persist")
        }

        suspend fun verifyFavoriteSheets() {
            suspend fun editDialog(value: String) {
                val editor = node("folder name editor") { it.isEditable }
                check(editor.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                }))
                node("updated folder input") { it.isEditable && it.text?.toString() == value }
                delay(450) // Let the IME finish moving the Dialog's hit region.
                save("folders-edit-ready").recycle()
                val saveAction = bounds(named(R.string.action_save))
                drag(saveAction.exactCenterX(), saveAction.exactCenterY(), 0f, 0f)
                save("folders-edit-after-save").recycle()
                try {
                    withTimeout(5_000) { repo.observeFavoriteFolders().first { rows -> rows.any { it.name == value } } }
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                    throw AssertionError("Folder did not persist '$value'. Existing folders: ${repo.observeFavoriteFolders().first().map { it.name }}", e)
                }
                node("saved folder name") { it.text?.toString() == value && !it.isEditable }
            }
            val folderName = "Optical folder"
            tap(named(R.string.favorites_manage))
            named(R.string.favorites_done)
            save("folders-manage").recycle()
            tap(named(R.string.favorites_new_folder))
            editDialog(folderName)
            text(folderName)
            tap(text(folderName))
            tap(named(R.string.action_rename))
            editDialog("Optical renamed")
            text("Optical renamed")
            save("folders-renamed").recycle()
            tap(named(R.string.favorites_done))
            named(R.string.favorites_filter)
            tap(named(R.string.favorites_manage))
            named(R.string.favorites_done)
            back()
            named(R.string.favorites_filter)

            fun wallpaperFile(name: String, color: Int): File {
                val image = Bitmap.createBitmap(240, 480, Bitmap.Config.ARGB_8888)
                image.eraseColor(color)
                return File(fixture, name).also { file ->
                    file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    image.recycle()
                }
            }
            val blue = wallpaperFile("sheet-blue.png", android.graphics.Color.rgb(25, 65, 210))
            val green = wallpaperFile("sheet-green.png", android.graphics.Color.rgb(20, 150, 40))
            test.runOnMainSync { testWallpaper.value = WallpaperState(file = blue, opacity = 1f) }
            delay(600)
            val favorite = node("favorite row long press") { it.text?.contains("Review the fixture code") == true }
            check(generateSequence(favorite) { it.parent }.first { it.isLongClickable }
                .performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
            tap(named(R.string.favorites_choose))
            named(R.string.action_save)
            save("folders-choose-blue").recycle()
            val before = save("folders-live-blue")
            try {
                test.runOnMainSync { testWallpaper.value = WallpaperState(file = green, opacity = 1f) }
                delay(700)
                val after = save("folders-live-green")
                try {
                    val sample = bounds(named(R.string.action_save))
                    val x = after.width / 2
                    val y = sample.centerY()
                    val first = before.getPixel(x, y)
                    val second = after.getPixel(x, y)
                    // Live backdrop sampling needs RenderEffect (API31+). On
                    // API29 Liquid intentionally falls back to a flat glass
                    // material without a live wallpaper source.
                    val liveGlass = liquid && android.os.Build.VERSION.SDK_INT >= 31
                    if (liveGlass) check(android.graphics.Color.blue(first) > android.graphics.Color.green(first) + 10 &&
                        android.graphics.Color.green(second) > android.graphics.Color.blue(second) + 10) {
                        "Open sheet lost its live backdrop or returned an untinted fill: $first -> $second"
                    }
                } finally { after.recycle() }
            } finally { before.recycle() }
            tap(text("Optical renamed"))
            tap(named(R.string.action_save))
            named(R.string.favorites_filter)
            val saved = checkNotNull(repo.favoriteForMessage(question.id))
            val folderId = repo.observeFavoriteFolders().first().first { it.name == "Optical renamed" }.id
            withTimeout(5_000) { repo.observeFavoriteMemberships().first { rows -> rows.any { it.favoriteId == saved.id && it.folderId == folderId } } }
            tap(named(R.string.favorites_manage))
            named(R.string.favorites_done)
            tap(text("Optical renamed"))
            tap(named(R.string.action_delete))
            tap(named(R.string.action_delete))
            withTimeout(5_000) { repo.observeFavoriteFolders().first { rows -> rows.none { it.id == folderId } } }
            tap(named(R.string.favorites_done))
            test.runOnMainSync { testWallpaper.value = WallpaperState() }
            named(R.string.favorites_filter)
            passed("Real Favorites sheet: create/rename, Done/system Back, select/apply and delete" +
                when {
                    liquid && android.os.Build.VERSION.SDK_INT >= 31 -> "; live wallpaper updates while open"
                    liquid -> " (Liquid flat fallback on API<31)"
                    else -> " (Simple)"
                })
        }

        suspend fun verifyHeaderGrid() {
            suspend fun tag(id: String) = bounds(node(id) { it.viewIdResourceName == id })
            val density = activity.resources.displayMetrics.density
            fun eq(actual: Int, dp: Int) = kotlin.math.abs(actual - dp * density) <= 1.5
            val row = tag("chat-header-row")
            val menu = tag("liquid-header-action-surface")
            check(eq(row.height(), 56) && eq(menu.height(), 36) && eq(menu.width(), 36)) {
                "Chat does not use Liquid header dimensions: $row / $menu"
            }
            check(kotlin.math.abs(row.exactCenterY() - menu.exactCenterY()) <= 1)
            val history = bounds(action(named(R.string.topbar_history)))
            val sound = bounds(action(named(R.string.auto_read_aloud_off)))
            // Wide layouts also have a New Chat action at the bottom of the
            // permanently visible drawer. Only compare members of the header.
            val add = bounds(action(node("chat header new conversation") {
                matches(it, label(R.string.topbar_new_chat)) && row.contains(bounds(it).centerX(), bounds(it).centerY())
            }))
            check(listOf(history, sound, add).all { eq(it.height(), 48) }) { "Header touch targets are not 48dp" }
            check(sound.right <= add.left && sound.centerY() == add.centerY()) { "Fused actions do not have separate aligned hit targets: $sound / $add" }
            if (!wide) drawer()
            val searchRow = tag("history-search-row")
            val search = tag("history-search-surface")
            check(eq(search.height(), 36) && searchRow.top == row.top && searchRow.bottom == row.bottom) {
                "History search and chat header are not on the same grid: $searchRow / $row / $search"
            }
            check(kotlin.math.abs(search.exactCenterY() - menu.exactCenterY()) <= 1)
            save("liquid-header-grid").recycle()
            tap(named(R.string.search_hint))
            val editingRow = tag("history-search-editor-row")
            val editing = tag("history-search-editor-surface")
            check(editingRow.top == row.top && editingRow.bottom == row.bottom && eq(editing.height(), 36)) {
                "Active search moved off the header grid: $editingRow / $row / $editing"
            }
            save("liquid-active-search-grid").recycle()
            passed("$variant: Liquid chat/history/search share the 56dp centerline, 36dp surfaces and distinct 48dp hit targets")
        }

        suspend fun verifySettingsAndFavorites() {
            drawer()
            tap(named(R.string.settings_title))
            val appearance = named(R.string.settings_appearance)
            val idle = save("settings-root")
            if (liquid) {
                // The appearance row is the first row of the "personal" SettingsCard.
                // `action(...)` resolves the clickable row even when `named` matched a text node.
                val row = bounds(action(appearance))
                val density = activity.resources.displayMetrics.density
                fun px(dp: Float) = (dp * density).toInt()
                check(row.width() > px(160f) && row.height() > px(36f)) {
                    "Settings appearance row has no usable bounds: $row"
                }
                val down = SystemClock.uptimeMillis()
                fun pointer(phase: Int) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), phase, row.exactCenterX(), row.exactCenterY(), 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
                }
                pointer(MotionEvent.ACTION_DOWN)
                try {
                    delay(350)
                    val held = save("settings-row-held")
                    try {
                        // 1) Geometry is untouched: the row keeps its exact bounds while held.
                        val heldRow = bounds(action(named(R.string.settings_appearance)))
                        check(heldRow == row) { "Holding a setting row moved its geometry: $row -> $heldRow" }

                        // 2) The row centre shows one flat neutral mask (no glass, lens or ripple).
                        //    Only the plain card surface is judged: glyph antialias edges legitimately
                        //    mix the foreground colour and may change by less than the mask alpha.
                        var changed = 0
                        var neutral = 0
                        var tinted = 0
                        var inRange = 0
                        for (y in row.top + px(9f) until row.bottom - px(9f) step 2) {
                            for (x in row.left + px(14f) until row.right - px(14f) step 2) {
                                val before = idle.getPixel(x, y)
                                val after = held.getPixel(x, y)
                                if (before == after) continue
                                changed++
                                val r0 = android.graphics.Color.red(before)
                                val g0 = android.graphics.Color.green(before)
                                val b0 = android.graphics.Color.blue(before)
                                val dr = android.graphics.Color.red(after) - r0
                                val dg = android.graphics.Color.green(after) - g0
                                val db = android.graphics.Color.blue(after) - b0
                                if (maxOf(r0, g0, b0) - minOf(r0, g0, b0) <= 6) {
                                    neutral++
                                    if (maxOf(dr, dg, db) - minOf(dr, dg, db) > 2) tinted++
                                    // Light theme darkens all channels equally; dark theme lightens.
                                    val moving = if (dark) minOf(dr, dg, db) else -maxOf(dr, dg, db)
                                    if (moving in 6..36) inRange++
                                }
                            }
                        }
                        check(changed > 400) { "Holding an ordinary settings row drew no mask: $changed changed pixels" }
                        check(neutral > 200) { "Neutral mask did not cover the row surface: only $neutral plain-surface samples changed" }
                        check(tinted == 0) { "Settings row feedback is tinted instead of neutral grey: $tinted samples" }
                        check(inRange * 10 >= neutral * 9) {
                            "Settings row mask is outside the 0.06-0.10 neutral range: $inRange of $neutral plain-surface samples"
                        }

                        // 3) Outside the mask nothing moves: the ring around the row (page margins,
                        //    the section label above, the divider + next row below) stays identical.
                        fun changedIn(x0: Int, y0: Int, x1: Int, y1: Int): Int {
                            var diff = 0
                            for (y in maxOf(0, y0) until minOf(idle.height, y1)) {
                                for (x in maxOf(0, x0) until minOf(idle.width, x1)) {
                                    if (idle.getPixel(x, y) != held.getPixel(x, y)) diff++
                                }
                            }
                            return diff
                        }
                        val ring = changedIn(row.left - px(12f), row.top - px(12f), row.left - px(2f), row.bottom + px(2f)) +
                            changedIn(row.right + px(2f), row.top - px(12f), row.right + px(12f), row.bottom + px(2f)) +
                            changedIn(row.left, row.top - px(12f), row.right, row.top - px(2f)) +
                            changedIn(row.left, row.bottom + px(2f), row.right, row.bottom + px(10f))
                        check(ring == 0) { "Settings row mask leaked outside the row: $ring pixels changed in the surrounding ring" }

                        // 4) The card's rounded clip trims the mask corners. This is the first row of
                        //    its SettingsCard; Liquid pads the card 4dp above it and MenuShape's radius
                        //    is 18dp, so the first 1.5dp x 1.5dp of both top corners are outside the
                        //    rounded card even though the mask rectangle covers them. They must stay
                        //    identical to idle (a square mask or no card clip would change them).
                        var corners = 0
                        for (y in row.top until row.top + px(1.5f)) {
                            for (x in row.left until row.left + px(1.5f)) {
                                if (idle.getPixel(x, y) != held.getPixel(x, y)) corners++
                            }
                            for (x in row.right - px(1.5f) until row.right) {
                                if (idle.getPixel(x, y) != held.getPixel(x, y)) corners++
                            }
                        }
                        check(corners == 0) { "Settings row mask was not clipped to the card's rounded corners: $corners corner pixels changed" }
                    } finally { held.recycle() }
                } finally { pointer(MotionEvent.ACTION_CANCEL) }

                // 5) Cancelling removes the mask again and leaves the row where it was.
                delay(320)
                val released = save("settings-row-released")
                try {
                    check(bounds(action(named(R.string.settings_appearance))) == row) { "Settings row moved after the press was cancelled" }
                    var leftovers = 0
                    for (y in row.top + px(2f) until row.bottom - px(2f)) {
                        for (x in row.left + px(2f) until row.right - px(2f)) {
                            if (idle.getPixel(x, y) != released.getPixel(x, y)) leftovers++
                        }
                    }
                    check(leftovers == 0) { "Settings row kept a pressed mask after the gesture was cancelled: $leftovers pixels" }
                } finally { released.recycle() }
                passed("$variant: holding an ordinary settings row draws one neutral grey mask inside its card clip; surrounding ring, rounded corners and geometry stay unchanged, cancel restores it")
            }
            idle.recycle()
            tap(appearance)
            verifyAppearanceDropdowns()
            verifyThemeEditorTabs()
            back()
            named(R.string.settings_appearance)
            verifyRecycleBin()
            back()
            text(currentTitle)
            drawer()
            tap(named(R.string.favorites_title))
            named(R.string.favorites_empty)
            if (liquid) {
                val target = bounds(node("favorites search target") { it.viewIdResourceName == "favorites-search-target" })
                val surface = bounds(node("favorites search surface") { it.viewIdResourceName == "favorites-search-surface" })
                val scale = activity.resources.displayMetrics.density
                check(kotlin.math.abs(target.height() - 48f * scale) <= 2f &&
                    kotlin.math.abs(surface.height() - 36f * scale) <= 2f &&
                    kotlin.math.abs(target.exactCenterY() - surface.exactCenterY()) <= 1f) {
                    "Favorites search does not share the 48/36dp centred header grid: $target / $surface"
                }
                passed("$variant Favorites search: 48dp target contains a centred 36dp Liquid surface")
            }
            save("favorites-empty").recycle()
            checkNotNull(repo.favoriteMessage(question.id))
            node("saved message") { it.text?.contains("Review the fixture code") == true }
            save("favorites").recycle()
            // Favorites search state is Rust-owned (query + generation); drive
            // the real field and verify results follow Rust snapshots, stale
            // rows disappear for a miss, and clearing restores the full list.
            val favoritesSearch = node("favorites search input") { it.isEditable && it.isVisibleToUser }
            check(favoritesSearch.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Review the fixture")
            }))
            withTimeout(5_000) {
                while (withContext(Dispatchers.Main) { favorites.query != "Review the fixture" || favorites.results == null }) delay(50)
            }
            node("filtered favorite") { it.text?.contains("Review the fixture code") == true }
            check(favoritesSearch.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "zzz-no-favorite-matches")
            }))
            withTimeout(5_000) {
                while (withContext(Dispatchers.Main) { favorites.query != "zzz-no-favorite-matches" || favorites.results?.isEmpty() != true }) delay(50)
            }
            check(find { it.isVisibleToUser && it.text?.toString()?.contains("Review the fixture code") == true } == null) {
                "Stale favorite row survived a miss query"
            }
            check(favoritesSearch.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            }))
            withTimeout(5_000) {
                while (withContext(Dispatchers.Main) { favorites.query != "" || favorites.results != null }) delay(50)
            }
            node("restored favorite") { it.text?.contains("Review the fixture code") == true }
            passed("$variant Favorites search: Rust query/results round-trip, miss clears rows, clearing restores")
            tap(named(R.string.favorites_filter))
            named(R.string.favorites_sort_oldest)
            tap(named(R.string.favorites_sort_oldest))
            withTimeout(5_000) { while (withContext(Dispatchers.Main) { favorites.sortMode != FavoriteSort.OLDEST }) delay(50) }
            withTimeout(5_000) { store.flow.first { it.favoritesSortId == "OLDEST" } }
            tap(named(R.string.favorites_filter))
            tap(named(R.string.favorites_group_folder))
            withTimeout(5_000) { while (withContext(Dispatchers.Main) { favorites.groupMode != FavoriteGroupMode.FOLDER }) delay(50) }
            withTimeout(5_000) { store.flow.first { it.favoritesGroupModeId == "FOLDER" } }
            node("favorite grouped by folder") { it.text?.contains("Review the fixture code") == true }
            tap(named(R.string.favorites_filter))
            tap(named(R.string.favorites_sort_newest))
            tap(named(R.string.favorites_filter))
            tap(named(R.string.favorites_group_conversation))
            withTimeout(5_000) { store.flow.first { it.favoritesSortId == "NEWEST" && it.favoritesGroupModeId == "CONVERSATION" } }
            passed("$variant Favorites menu: Rust sort/group updates through UI, persists to settings and restores")
            // Group collapse is Rust FavoritesUiState.collapsedGroupKeys: the
            // group header toggles it and hides/restores the favorite rows.
            tap(node("favorites group header") { it.viewIdResourceName == "favorites-group-header" })
            withTimeout(5_000) {
                while (find { it.isVisibleToUser && it.text?.contains("Review the fixture code") == true } != null) delay(50)
            }
            tap(node("favorites group header again") { it.viewIdResourceName == "favorites-group-header" })
            node("favorite after expanding") { it.text?.contains("Review the fixture code") == true }
            passed("$variant Favorites group collapse: Rust state hides and restores rows through the group header")
            save("favorites-menu").recycle()
            verifyFavoriteSheets()
            back()
            text(currentTitle)
            passed("Production routes: compact trash and theme-editor tabs tap and drag, nonempty Favorites and menu enter/return")
        }

        try {
            test.runOnMainSync {
                activity.setContent {
                    val saved = if (realSettings) store.flow.collectAsState(initial = null).value else null
                    SimpleChatTheme(
                        themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT,
                        uiStyle = saved?.let { UiStylePreset.fromId(it.uiStyleId) }
                            ?: if (liquid) UiStylePreset.LIQUID else UiStylePreset.SIMPLE,
                        inputStyle = InputStylePreset.fromId(saved?.inputStyleId),
                        liquidSettings = dev.simpleui.android.LiquidSettings.panels(saved?.floatingGlass ?: 0f,
                            saved?.wallpaperPanelAlpha ?: dev.simpleui.android.LiquidSettings.MinPanelOpacity),
                    ) {
                        ApplySystemBarAppearance()
                        MenuBackdropHost {
                            CompositionLocalProvider(LocalWallpaper provides testWallpaper.value) {
                            Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                            ChatRootContent(chat, history, favorites) { entry, onBack ->
                                if (realSettings) com.simplechat.app.ui.settings.SettingsScreen(
                                    onBack = onBack, modifier = androidx.compose.ui.Modifier, store = store, repository = repo,
                                ) else androidx.compose.material3.Text("Settings route: ${entry.name}")
                            }
                            }
                            }
                        }
                    }
                }
            }
            // Width comes from the actual emulator configuration, not a mocked LocalConfiguration.
            val config = activity.resources.configuration
            check(wide == (config.screenWidthDp >= 720 && (config.screenWidthDp > config.screenHeightDp || config.screenWidthDp >= 1000))) {
                "Wrong viewport for ${variant}: ${config.screenWidthDp} × ${config.screenHeightDp} dp"
            }
            node("current chat title") { matches(it, currentTitle) }
            if (gridOnly) { verifyHeaderGrid(); return }
            if (!wide) {
                val block = node("wide markdown code") { it.text?.toString()?.contains("CODE_SCROLL_START") == true }
                val rect = bounds(block)
                val before = save("code-before")
                drag(rect.left + rect.width() * .84f, rect.exactCenterY(), -rect.width() * .64f, 0f)
                val after = save("code-after")
                try {
                    val changed = (rect.top + 2 until rect.bottom - 2 step 2).sumOf { y ->
                        (rect.left + 4 until rect.right - 4 step 2).count { x -> before.getPixel(x, y) != after.getPixel(x, y) }
                    }
                    check(changed > 30) { "Horizontal swipe did not move the rendered code: $changed pixels" }
                    check(find { matches(it, label(R.string.action_close)) } == null) { "The chat page was displaced by an internal code swipe" }
                } finally { before.recycle(); after.recycle() }
                check(find { matches(it, label(R.string.history_manage_selection)) } == null)
                passed("Narrow production shell: horizontal code gesture scrolls text without revealing either sidebar")
            }
            if (realSettings) { verifySettingsAndFavorites(); return }
            drawer()
            val settings = bounds(action(named(R.string.settings_title)))
            val star = bounds(action(named(R.string.favorites_title)))
            val add = bounds(action(node("drawer new conversation") {
                matches(it, label(R.string.topbar_new_chat)) && bounds(it).centerY() in settings.top..settings.bottom
            }))
            check(settings.left < 32 * activity.resources.displayMetrics.density) { "Footer capsule not left aligned: $settings" }
            check(settings.right <= star.left && star.right < add.left) { "Footer targets overlap: $settings $star $add" }
            check(settings.centerY() == star.centerY() && star.centerY() == add.centerY()) { "Footer controls are not aligned" }
            check(settings.height() == star.height() && star.height() == add.height()) {
                "Footer capsule and new chat must be equal height: $settings $star $add"
            }
            val safe = androidx.core.view.ViewCompat.getRootWindowInsets(activity.window.decorView)
                ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            val viewport = Rect().also { activity.window.decorView.getGlobalVisibleRect(it) }
            if (safe != null) for (target in listOf(settings, star, add)) {
                check(target.bottom <= viewport.bottom - safe.bottom && target.left >= safe.left && target.right <= viewport.right - safe.right) {
                    "Footer action overlaps a system bar or cutout: $target viewport=$viewport insets=$safe"
                }
            }
            if (clippedSearch) {
                verifySimpleSearchClipping(::named, ::node, ::tap, ::save, text(currentTitle), passed)
                return
            }
            if (floating) {
                // Move to the middle so actual row content runs under the fixed
                // footer instead of measuring the final list padding.
                val row = text(currentTitle)
                val list = generateSequence(row) { it.parent }.first { it.isScrollable }
                val search = bounds(named(R.string.search_hint))
                val before = save("before-scroll")
                check(list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
                delay(800)
                val after = save("scrolled-footer")
                try {
                    check(bounds(named(R.string.search_hint)) == search) { "History search moved on scroll" }
                    // The overlay can hide the underlying row from accessibility.
                    // Instead verify its list viewport and actual rendered pixels
                    // underneath the fixed field, excluding status/time and shadow.
                    val viewport = bounds(list)
                    check(viewport.top < search.top) { "History viewport starts below the fixed search field: $viewport / $search" }
                    val diff = (search.top until search.bottom).sumOf { y ->
                        (search.left until search.right).count { x -> before.getPixel(x, y) != after.getPixel(x, y) }
                    }
                    check(diff > 20) { "No list pixels reached the search glass ($diff / $search)" }
                    passed("$variant: fixed search, underlying scrolling viewport $viewport, changed pixels under hint: $diff")
                } finally { before.recycle(); after.recycle() }
                val under = find {
                    it.text?.toString()?.startsWith("Floating history row") == true &&
                        bounds(it).bottom > settings.top && bounds(it).top < settings.bottom
                }
                check(under != null) { "History rows stop above the floating footer instead of continuing behind it" }
                check(bounds(action(named(R.string.settings_title))) == settings) { "Footer scrolled with the rows" }
                passed("$variant: equal-height fixed footer; real rows continue underneath; independently clickable capsule and circle")
                return
            }
            save("initial").recycle()
            check(!action(named(R.string.group_pinned)).isEnabled) { "Empty pinned header should remain visible without opening an empty section" }
            tap(named(R.string.history_manage_selection))
            check(!action(named(R.string.action_pin)).isEnabled) { "Batch action enabled with no rows selected" }
            tap(text(firstTitle)); tap(text(secondTitle)); tap(named(R.string.action_pin))
            withTimeout(8_000) { while (repo.findConversation(alpha)?.pinned != true || repo.findConversation(delta)?.pinned != true) delay(50) }
            val pinned = named(R.string.group_pinned)
            val pinnedTarget = bounds(action(pinned))
            check(pinnedTarget.width() > 40 && pinnedTarget.height() >= (44 * activity.resources.displayMetrics.density).toInt()) {
                "Pinned header does not have a comfortable shared target: $pinnedTarget"
            }
            drag(pinnedTarget.right - 6f, pinnedTarget.exactCenterY(), 0f, 0f)
            withTimeout(8_000) { while (find { matches(it, firstTitle) } != null) delay(50) }
            tap(named(R.string.group_pinned))
            text(firstTitle)
            tap(named(R.string.history_manage_selection))
            tap(text(firstTitle)); tap(text(secondTitle)); tap(named(R.string.action_delete))
            val confirmation = activity.getString(R.string.hist_delete_selected_title, 2)
            text(confirmation)
            check(repo.findConversation(alpha)?.deletedAt == null && repo.findConversation(delta)?.deletedAt == null)
            tap(named(R.string.action_cancel))
            check(repo.findConversation(alpha)?.deletedAt == null && repo.findConversation(delta)?.deletedAt == null)
            tap(named(R.string.action_delete))
            text(confirmation)
            tap(named(R.string.action_delete))
            withTimeout(8_000) { while (repo.findConversation(alpha)?.deletedAt == null || repo.findConversation(delta)?.deletedAt == null) delay(50) }
            check(repo.findConversation(current)?.deletedAt == null)
            named(R.string.history_manage_selection)
            passed("$variant real history: manage without pins, batch pin, shared pinned toggle, cancel/confirm batch trash and untouched current chat")
            tap(named(R.string.favorites_title)); named(R.string.favorites_empty)
            back(); drawer()
            tap(named(R.string.settings_title)); text("Settings route: ROOT")
            back(); drawer()
            tap(named(R.string.topbar_new_chat))
            withTimeout(8_000) { while (withContext(Dispatchers.Main) { chat.currentConversationId != null }) delay(50) }
            if (wide) named(R.string.search_hint) else check(find { matches(it, label(R.string.history_manage_selection)) } == null)
            save("new-chat").recycle()
            passed("$variant real history footer: settings, favorites and new-chat route independently; dock state correct")
        } finally {
            test.runOnMainSync { activity.finish(); chat.viewModelScope.cancel(); history.viewModelScope.cancel(); favorites.viewModelScope.cancel() }
            scope.cancel()
            db.close()
            fixture.deleteRecursively()
        }
    }
}

private suspend fun verifySimpleSearchClipping(
    named: suspend (Int) -> AccessibilityNodeInfo,
    node: suspend (String, (AccessibilityNodeInfo) -> Boolean) -> AccessibilityNodeInfo,
    tap: suspend (AccessibilityNodeInfo) -> Unit,
    save: (String) -> Bitmap,
    firstRow: AccessibilityNodeInfo,
    passed: (String) -> Unit,
) {
    fun bounds(n: AccessibilityNodeInfo) = Rect().also(n::getBoundsInScreen)
    fun scrollParent(n: AccessibilityNodeInfo) = generateSequence(n) { it.parent }.first { it.isScrollable }
    suspend fun checkFixedSearch(field: AccessibilityNodeInfo, list: AccessibilityNodeInfo, label: String) {
        val header = bounds(field)
        check(bounds(list).top >= header.bottom) { "$label list overlaps the search field: ${bounds(list)} / $header" }
        val before = save("$label-before-scroll")
        try {
            check(list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) { "$label cannot scroll" }
            delay(800)
            val after = save("$label-scrolled")
            try {
                val changes = (header.top until header.bottom).sumOf { y ->
                    (header.left until header.right).count { x -> before.getPixel(x, y) != after.getPixel(x, y) }
                }
                check(changes == 0) { "$label content painted behind the search field: $changes changed pixels" }
            } finally { after.recycle() }
        } finally { before.recycle() }
    }
    checkFixedSearch(named(R.string.search_hint), scrollParent(firstRow), "drawer")
    tap(named(R.string.search_hint))
    val editor = node("history search editor") { it.isEditable }
    check(editor.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply {
        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Floating history")
    }))
    val match = node("search result row") { it.text?.toString()?.startsWith("Floating history row") == true }
    checkFixedSearch(node("history search editor") { it.isEditable }, scrollParent(match), "results")
    passed("Simple drawer and search: scrolling rows start below the fixed field and never change pixels behind it")
}
