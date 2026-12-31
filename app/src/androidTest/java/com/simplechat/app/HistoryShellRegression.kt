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
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Real post-onboarding shell (Simple UI only; the Liquid variant was removed
 * with the UI style switch), separate repository and preferences. The test
 * never changes the user's conversations or the app's current theme settings. */
internal object HistoryShellRegression {
    suspend fun run(test: Instrumentation, passed: (String) -> Unit, variant: String) {
        val wide = variant.startsWith("wide")
        val dark = wide || variant.contains("dark")
        val floating = variant.contains("floating")
        val clippedSearch = variant.contains("simple-search-clip")
        val realSettings = variant.contains("settings")
        val fixture = File(test.targetContext.cacheDir, "history-shell-${SystemClock.uptimeMillis()}").apply { mkdirs() }
        val context = object : ContextWrapper(test.targetContext) {
            override fun getApplicationContext() = this
            override fun getFilesDir() = fixture
        }
        val testWallpaper = mutableStateOf(WallpaperState())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = SettingsStore(context, PreferenceDataStoreFactory.create(scope = scope) { File(fixture, "settings.preferences_pb") })
        if (realSettings) {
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
            val view = Rect().also { activity.window.decorView.getWindowVisibleDisplayFrame(it) }
            drag(view.exactCenterX(), view.height() * .82f, 0f, -view.height() * .46f)
            check(bounds(named(R.string.trash_title)) == title) { "Trash title moved with the rows" }
            check(bounds(named(R.string.trash_conversations_tab)) == tabs) { "Trash tabs moved with the rows" }
            save("trash-filled-scrolled").recycle()
            tap(named(R.string.trash_messages_tab))
            named(R.string.trash_messages_empty)
            tap(named(R.string.trash_conversations_tab))
            passed("Simple recycle bin: title and tabs stay fixed while the content viewport scrolls")
        }

        suspend fun verifyRecycleBin() {
            // 根页入口用短标签「Data / 数据」（settings_data_entry）；「Data management / 数据管理」
            // 仍是二级页顶栏标题（settings_data），点进去后单独断言，避免两者混用。
            tap(named(R.string.settings_data_entry))
            named(R.string.settings_data)
            val scroller = generateSequence(named(R.string.trash_title)) { it.parent }.firstOrNull { it.isScrollable }
            repeat(5) {
                val entry = find { matches(it, label(R.string.trash_title)) && generateSequence(it) { n -> n.parent }.any { n -> n.isClickable } }
                if (entry == null && scroller != null) {
                    scroller.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    delay(400)
                }
            }
            tap(node("recycle bin entry") { matches(it, label(R.string.trash_title)) && generateSequence(it) { n -> n.parent }.any { n -> n.isClickable } })
            val messages = named(R.string.trash_messages_tab)
            named(R.string.trash_empty_hint)
            save("trash-conversations").recycle()
            node("correct trash tabs") { it.viewIdResourceName == "simple-trash-tabs" }
            tap(messages)
            named(R.string.trash_messages_empty)
            tap(named(R.string.trash_conversations_tab))
            named(R.string.trash_empty_hint)
            val view = Rect().also { activity.window.decorView.getWindowVisibleDisplayFrame(it) }
            drag(view.width() * .8f, view.exactCenterY(), -view.width() * .62f, 0f)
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
            tap(named(R.string.theme_glass_and_panels))
            save("theme-editor-after-tab-drag").recycle()
            named(R.string.theme_base_opacity)
            named(R.string.theme_acrylic_strength)
            save("theme-editor-interface").recycle()
            named(if (dark) R.string.theme_text_switch_to_light else R.string.theme_text_switch_to_dark)
            back()
            named(R.string.settings_custom_theme)
        }

        suspend fun verifyAppearanceDropdowns() {
            val themeHeading = bounds(named(R.string.settings_accent))
            val composerRow = bounds(named(R.string.settings_input_style))
            check(themeHeading.bottom < composerRow.top) {
                "Composer style row must be under the Theme heading"
            }
            check(find { matches(it, label(R.string.settings_ui_style)) } == null) {
                "Removed interface style row is still visible"
            }
            check(find { matches(it, label(R.string.input_style_chatgpt)) } == null) { "GPT should not be an inline radio option" }
            save("settings-appearance").recycle()

            tap(named(R.string.settings_input_style))
            named(R.string.input_style_chatgpt)
            save("settings-composer-menu").recycle()
            back()
            named(R.string.settings_input_style)
            check(store.flow.first().inputStyleId == "SIMPLE") { "Dismissing the dropdown changed the layout" }

            tap(named(R.string.settings_input_style))
            tap(named(R.string.input_style_chatgpt))
            withTimeout(5_000) { store.flow.first { it.inputStyleId == "CHATGPT" } }
            named(R.string.settings_input_style)
            save("settings-appearance-gpt").recycle()

            tap(named(R.string.settings_input_style))
            tap(named(R.string.input_style_simple))
            withTimeout(5_000) { store.flow.first { it.inputStyleId == "SIMPLE" } }
            named(R.string.settings_input_style)
            passed("Appearance theme card: composer dropdown only; dismissal and layout persistence unchanged")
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
            test.runOnMainSync { testWallpaper.value = WallpaperState(file = blue, opacity = 1f) }
            delay(600)
            val favorite = node("favorite row long press") { it.text?.contains("Review the fixture code") == true }
            check(generateSequence(favorite) { it.parent }.first { it.isLongClickable }
                .performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
            tap(named(R.string.favorites_choose))
            named(R.string.action_save)
            save("folders-choose-blue").recycle()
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
            passed("Real Favorites sheet: create/rename, Done/system Back, select/apply and delete (Simple)")
        }

        suspend fun verifySettingsAndFavorites() {
            drawer()
            tap(named(R.string.settings_title))
            val appearance = named(R.string.settings_appearance)
            val idle = save("settings-root")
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
            save("favorites-empty").recycle()
            checkNotNull(repo.favoriteMessage(question.id))
            node("saved message") { it.text?.contains("Review the fixture code") == true }
            save("favorites").recycle()
            // Favorites search state is owned by the Kotlin UI state machine
            // (query + generation); drive the real field and verify results
            // follow snapshots, stale rows disappear for a miss, and clearing
            // restores the full list.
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
            // Group collapse is Kotlin FavoritesUiState.collapsedGroupKeys: the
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
                        inputStyle = InputStylePreset.fromId(saved?.inputStyleId),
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
