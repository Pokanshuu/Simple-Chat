package com.simplechat.app

import android.app.Instrumentation
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.TextRange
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
import com.simplechat.app.ui.chat.ChatScreen
import com.simplechat.app.ui.chat.ChatViewModel
import com.simplechat.app.ui.chat.ContextStats
import com.simplechat.app.ui.chat.ConversationMode
import com.simplechat.app.ui.chat.MessageStatus
import com.simplechat.app.ui.chat.InputBar
import com.simplechat.app.ui.theme.SimpleChatTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.io.File
import java.util.concurrent.atomic.AtomicReference

internal object ComposerRegression {
    suspend fun run(instrumentation: Instrumentation, passed: (String) -> Unit) {
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        val automation = instrumentation.uiAutomation
        val draft = (1..30).joinToString("\n") { "Draft line $it" }
        val field = TextFieldState(draft)
        var expanded by mutableStateOf(false)
        var focusCount = 0
        var barBounds = androidx.compose.ui.geometry.Rect.Zero
        var lastToggleBounds = android.graphics.Rect()
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    SimpleChatTheme {
                        Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.BottomCenter) {
                            InputBar(
                                fieldState = field,
                                expanded = expanded,
                                onToggleExpanded = { expanded = !expanded },
                                thinkingEnabled = false,
                                thinkingPanelOpen = false,
                                onOpenThinkingPanel = {},
                                settingsPanelOpen = false,
                                onOpenSettingsPanel = {},
                                streaming = false,
                                onSend = {},
                                onStop = {},
                                onAttachClick = {},
                                contextStats = ContextStats(0, 0, 0, 0, 0, null, null, null, false),
                                statsPanelOpen = false,
                                onOpenStatsPanel = {},
                                onTextFieldFocused = { focusCount++ },
                                modifier = Modifier.onGloballyPositioned { barBounds = it.boundsInWindow() },
                            )
                        }
                    }
                }
            }
            fun findNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
                if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
                fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                    // API29 normally returns live wrappers, but MIUI API31 can
                    // hand back a cached node whose bounds/text do not follow
                    // the new layout until refreshed.
                    if (android.os.Build.VERSION.SDK_INT < 33 && !node.refresh()) return null
                    if (predicate(node)) return node
                    for (i in 0 until node.childCount) node.getChild(i)?.let { find(it)?.let { hit -> return hit } }
                    return null
                }
                return automation.rootInActiveWindow?.let(::find)
            }
            fun expandedNow(): Boolean {
                var value = false
                instrumentation.runOnMainSync { value = expanded }
                return value
            }
            suspend fun awaitNodeLabeled(
                what: String,
                predicate: (AccessibilityNodeInfo) -> Boolean,
            ): AccessibilityNodeInfo = try {
                withTimeout(5_000) {
                    var node = findNode(predicate)
                    while (node == null) {
                        delay(50)
                        node = findNode(predicate)
                    }
                    node
                }
            } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
                throw IllegalStateException(
                    "Timed out awaiting $what; expanded=${expandedNow()} toggle=$lastToggleBounds visible=" +
                        (automation.rootInActiveWindow?.let { root ->
                            val out = mutableListOf<String>()
                            fun collect(n: AccessibilityNodeInfo) {
                                n.text?.toString()?.takeIf { it.isNotBlank() }?.let { out += it }
                                for (i in 0 until n.childCount) n.getChild(i)?.let(::collect)
                            }
                            collect(root); out.take(24)
                        } ?: emptyList<String>()),
                    error,
                )
            }
            suspend fun awaitNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo =
                awaitNodeLabeled("node", predicate)
            fun AccessibilityNodeInfo.bounds() = Rect().also(::getBoundsInScreen)
            fun tap(x: Int, y: Int) {
                val down = SystemClock.uptimeMillis()
                for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    if (action == MotionEvent.ACTION_UP) SystemClock.sleep(70)
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
                    event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
                }
            }
            fun imeVisible(): Boolean {
                var visible = false
                instrumentation.runOnMainSync {
                    visible = ViewCompat.getRootWindowInsets(activity.window.decorView)
                        ?.isVisible(WindowInsetsCompat.Type.ime()) == true
                }
                return visible
            }
            suspend fun pressToggle(labelId: Int) {
                val label = activity.getString(labelId)
                val node = awaitNodeLabeled("toggle $label") { it.contentDescription?.toString() == label }
                val bounds = node.bounds()
                lastToggleBounds = bounds
                val expect = labelId == R.string.composer_expand
                if (android.os.Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)) {
                    android.util.Log.i("ComposerDiag", "shell tap '$label' center=${bounds.centerX()},${bounds.centerY()} expanded=${expandedNow()}")
                    // Real MIUI devices can drop instrumentation-injected pointers;
                    // use the shell input path (same one adb input tap uses).
                    val pfd = automation.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}")
                    try { java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes() } } finally { pfd.close() }
                    var settled = false
                    repeat(20) {
                        if (expandedNow() == expect) { settled = true; return@repeat }
                        delay(30)
                    }
                    if (!settled) {
                        android.util.Log.w("ComposerDiag", "shell tap did not set expanded=$expect (now ${expandedNow()}); trying sendPointerSync")
                        tap(bounds.centerX(), bounds.centerY())
                    }
                } else {
                    tap(bounds.centerX(), bounds.centerY())
                }
                android.util.Log.i("ComposerDiag", "after tap '$label' expanded=${expandedNow()}")
            }
            fun assertDuringResize(expectedIme: Boolean) {
                instrumentation.runOnMainSync {
                    check(field.selection == TextRange(draft.length - 2)) { "Caret moved to ${field.selection}" }
                    check(field.text.toString() == draft)
                    check(focusCount == 1) { "Text input refocused $focusCount times" }
                }
                check(imeVisible() == expectedIme) { "IME visibility changed during resize" }
            }

            // Opening a large viewport on an unfocused draft must not bring up the IME.
            val narrowUnfocused = awaitNodeLabeled("narrow editable") { it.isEditable }.bounds()
            pressToggle(R.string.composer_expand)
            delay(350)
            val tallUnfocused = awaitNodeLabeled("tall editable after expand") { it.isEditable }.bounds()
            check(tallUnfocused.height() > narrowUnfocused.height()) {
                "Expand did not grow composer: expanded=${expandedNow()} narrow=$narrowUnfocused tall=$tallUnfocused toggle=$lastToggleBounds"
            }
            check(tallUnfocused.width() == narrowUnfocused.width())
            check(!imeVisible())
            pressToggle(R.string.composer_collapse)
            delay(350)

            val initial = awaitNodeLabeled("initial editable after collapse") { it.isEditable }.bounds()
            tap(initial.centerX(), initial.centerY())
            withTimeout(5_000) { while (!imeVisible()) delay(50) }
            instrumentation.runOnMainSync { field.edit { selection = TextRange(draft.length - 2) } }
            delay(700)
            val compact = withContext(Dispatchers.Main) { barBounds }
            check(awaitNode { it.isEditable && it.isFocused }.bounds().height() > 0)
            pressToggle(R.string.composer_expand)
            repeat(7) { delay(50); assertDuringResize(expectedIme = true) }
            val tall = withContext(Dispatchers.Main) { barBounds }
            // Some IMEs adjust their inset as the selection UI updates. Allow small inset
            // changes while still checking that the card grows from its bottom edge.
            val insetTolerance = 16 * activity.resources.displayMetrics.density
            check(tall.top < compact.top && kotlin.math.abs(tall.bottom - compact.bottom) <= insetTolerance &&
                tall.width == compact.width) {
                "Composer should grow up in place. Compact $compact, expanded $tall"
            }
            pressToggle(R.string.composer_collapse)
            repeat(7) { delay(50); assertDuringResize(expectedIme = true) }
            val collapsed = withContext(Dispatchers.Main) { barBounds }
            check(collapsed.height == compact.height && collapsed.width == compact.width &&
                kotlin.math.abs(collapsed.bottom - compact.bottom) <= insetTolerance) {
                "Composer did not return to its compact size. Initial $compact, collapsed $collapsed"
            }
            passed("composer grows upward at the same width and returns to size, preserving cursor, focus and IME")
            editAndResend(instrumentation, activity, ::awaitNode, ::tap, passed)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private suspend fun verifySaveOriginal(
        instrumentation: Instrumentation,
        activity: MainActivity,
        awaitNode: suspend ((AccessibilityNodeInfo) -> Boolean) -> AccessibilityNodeInfo,
        passed: (String) -> Unit,
    ) {
        val bitmap = android.graphics.Bitmap.createBitmap(48, 32, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.BLUE)
        val original = java.io.ByteArrayOutputStream().use { output ->
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output))
            output.toByteArray()
        }
        bitmap.recycle()
        val attachment = com.simplechat.app.data.Attachment(
            com.simplechat.app.data.Attachment.Kind.IMAGE,
            "original-regression-${java.util.UUID.randomUUID()}.png",
            "image/png",
            android.util.Base64.encodeToString(original, android.util.Base64.NO_WRAP),
        )
        instrumentation.runOnMainSync {
            activity.setContent {
                SimpleChatTheme {
                    com.simplechat.app.ui.chat.AttachmentViewerDialog(listOf(attachment), attachment, {})
                }
            }
        }
        awaitNode { it.contentDescription?.toString() == attachment.name }
        val automation = instrumentation.uiAutomation
        fun blueHeight(): Int {
            val shot = checkNotNull(automation.takeScreenshot())
            return try {
                (0 until shot.height).count { y ->
                    val pixel = shot.getPixel(shot.width / 2, y)
                    android.graphics.Color.blue(pixel) > 150 && android.graphics.Color.red(pixel) < 60
                }
            } finally { shot.recycle() }
        }
        val fitHeight = withTimeout(5_000) {
            var height = blueHeight()
            while (height <= 100) { delay(100); height = blueHeight() }
            height
        }
        val screen = activity.window.decorView
        fun pinch(start: Float, end: Float) {
            val downTime = SystemClock.uptimeMillis()
            fun send(action: Int, distance: Float, count: Int) {
                val properties = Array(count) { i -> MotionEvent.PointerProperties().apply {
                    id = i
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                } }
                val coords = Array(count) { i -> MotionEvent.PointerCoords().apply {
                    x = screen.width / 2f + if (i == 0) -distance else distance
                    y = screen.height / 2f
                    pressure = 1f
                    size = 1f
                } }
                val event = MotionEvent.obtain(
                    downTime, SystemClock.uptimeMillis(), action, count, properties, coords,
                    0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0,
                )
                try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
            }
            send(MotionEvent.ACTION_DOWN, start, 1)
            send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), start, 2)
            for (i in 1..8) send(MotionEvent.ACTION_MOVE, start + (end - start) * i / 8f, 2)
            send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), end, 2)
            send(MotionEvent.ACTION_UP, end, 1)
        }
        val near = screen.width * 0.10f
        val far = screen.width * 0.20f
        pinch(near, far)
        delay(150)
        check(blueHeight() > fitHeight * 1.5f) { "Pinch did not enlarge the displayed image" }
        pinch(far, near)
        delay(150)
        check(kotlin.math.abs(blueHeight() - fitHeight) < 12) { "Pinch did not restore the fit size" }
        passed("full-screen photo enlarges and returns to fit using two-finger gestures")

        val saveLabel = activity.getString(R.string.image_save_original)
        val longPress = awaitNode { node -> node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK && it.label == saveLabel } }
        check(longPress.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
        val menuLabel = awaitNode { it.text?.toString() == saveLabel }
        val item = generateSequence(menuLabel) { it.parent }.first { it.isClickable }
        check(item.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        val images = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val resolver = activity.contentResolver
        fun savedUri(): android.net.Uri? = resolver.query(images, arrayOf("_id"), "_display_name = ? AND is_pending = 0",
            arrayOf(attachment.name), null)?.use {
            if (it.moveToFirst()) android.content.ContentUris.withAppendedId(images, it.getLong(0)) else null
        }
        val target = withTimeout(5_000) {
            var uri = savedUri()
            while (uri == null) { delay(50); uri = savedUri() }
            checkNotNull(uri)
        }
        try {
            check(resolver.openInputStream(target)?.use { it.readBytes() }?.contentEquals(original) == true)
            passed("full-screen photo long press saves a byte-for-byte copy to the gallery")
        } finally {
            resolver.delete(target, null, null)
        }
    }

    private suspend fun editAndResend(
        instrumentation: Instrumentation,
        activity: MainActivity,
        awaitNode: suspend ((AccessibilityNodeInfo) -> Boolean) -> AccessibilityNodeInfo,
        tap: (Int, Int) -> Unit,
        passed: (String) -> Unit,
    ) {
        val original = "Original prompt"
        val edited = "Edited prompt"
        val draft = "Separate unsent draft"
        val context = instrumentation.targetContext
        val root = File(context.cacheDir, "composer-edit-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val ctx = object : ContextWrapper(context) {
            override fun getFilesDir() = root
            override fun getApplicationContext() = this
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = SettingsStore(ctx, PreferenceDataStoreFactory.create(scope = scope) { File(root, "settings.preferences_pb") })
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
        val repo = ChatRepository(db, ctx)
        val request = AtomicReference<String>()
        val client = ChatApi.defaultClient().newBuilder().addInterceptor { chain ->
            val body = Buffer().also { chain.request().body!!.writeTo(it) }
            request.set(body.readUtf8())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("data: {\"choices\":[{\"delta\":{\"content\":\"Edit reply\"}}]}\n\ndata: [DONE]\n\n"
                    .toResponseBody("text/event-stream".toMediaType())).build()
        }.build()
        val json = ChatApi.defaultJson()
        val api = ChatApi(client, SseClient(client, json), AnthropicApi(client, json), json)
        try {
            store.setProvider("OPENCODE_GO", "https://composer-test.invalid", "deepseek-flash")
            store.setApiStyle("OPENAI")
            store.setImageGenApi(com.simplechat.app.data.ImageGenConfig(enabled = true, modelId = "fixture-image-model"))
            val id = repo.createConversation(ConversationMode.CREATIVE, "OPENCODE_GO", "deepseek-flash")
            val otherId = repo.createConversation(ConversationMode.CREATIVE, "OPENCODE_GO", "deepseek-flash")
            val originalImageRequest = com.simplechat.app.data.ImageRequest(
                "Tool-generated prompt", "fixture-image-model", "OPENAI_IMAGES", independent = true, size = "1536x1024",
            )
            val imageParent = repo.appendUserMessage(otherId, "Render this")
            val imageReply = repo.beginAssistantMessage(otherId, imageParent.id)
            repo.markImageGeneration(imageReply, originalImageRequest)
            repo.resolveDanglingStreams(otherId)
            val restoredImage = repo.loadActivePath(otherId).last()
            check(restoredImage.status == MessageStatus.STOPPED && restoredImage.imageRequest == originalImageRequest)
            passed("interrupted image tool request preserves its prompt, model and aspect ratio after reload")
            val target = repo.appendUserMessage(id, original)
            val oldReply = repo.beginAssistantMessage(id, target.id)
            repo.finishMessage(oldReply, "Previous reply", null, MessageStatus.DONE)
            repo.saveDraft(id, draft)
            val vm = withContext(Dispatchers.Main) {
                ChatViewModel(api, store, repo, "composer-edit").apply { openConversation(id) }
            }
            instrumentation.runOnMainSync {
                activity.setContent { SimpleChatTheme { ChatScreen(vm, {}, {}) } }
            }
            suspend fun find(label: String, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo =
                try {
                    awaitNode { it.isVisibleToUser && predicate(it) }
                } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
                    throw AssertionError("Could not find $label", error)
                }
            suspend fun editor(text: String) = find("composer containing '$text'") {
                it.isEditable && it.text?.toString() == text
            }
            suspend fun tapNode(label: String, predicate: (AccessibilityNodeInfo) -> Boolean) {
                val bounds = Rect().also(find(label, predicate)::getBoundsInScreen)
                tap(bounds.centerX(), bounds.centerY())
            }
            suspend fun openOriginalBubble() {
                val bubble = find("original message bubble") { node ->
                    node.isClickable && (0 until node.childCount).any {
                        node.getChild(it)?.text?.toString() == original
                    }
                }
                check(bubble.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            }
            editor(draft)
            suspend fun clickNode(label: String, predicate: (AccessibilityNodeInfo) -> Boolean) {
                val node = find(label, predicate)
                val action = generateSequence(node) { it.parent }.first { it.isClickable }
                check(action.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            }
            clickNode("attachment button") { it.contentDescription?.toString() == activity.getString(R.string.input_attach_add) }
            clickNode("generate image tile") { it.text?.toString() == activity.getString(R.string.attach_generate_image) }
            clickNode("image model capsule") { it.text?.toString() == "fixture-image-model" }
            find("image model drawer") { it.text?.toString() == activity.getString(R.string.image_api_pick_model) }
            clickNode("image model selected in drawer") { it.text?.toString() == "fixture-image-model" && it.parent?.isClickable == true }
            delay(300)
            clickNode("aspect ratio capsule") { it.text?.toString() == activity.getString(R.string.image_aspect_ratio_label) }
            clickNode("landscape ratio") { it.text?.toString() == "3:2" }
            find("selected ratio capsule") { it.text?.toString() == "3:2" }
            check(editor(draft).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Image-only draft")
            }))
            clickNode("exit image mode") { it.contentDescription?.toString() == activity.getString(R.string.image_exit_mode) }
            editor(draft)
            check(repo.findDraft(id) == draft)
            passed("image mode reuses the composer, shows its model, changes ratio and restores the chat draft")
            openOriginalBubble()
            check(editor(original).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, edited)
            }))
            editor(edited)
            openOriginalBubble()
            instrumentation.waitForIdleSync()
            editor(edited)

            withContext(Dispatchers.Main) { vm.openConversation(otherId) }
            find("other conversation composer") { it.isEditable && it.text?.toString() != edited }
            withContext(Dispatchers.Main) { vm.openConversation(id) }
            editor(edited)
            withTimeout(5_000) { while (withContext(Dispatchers.Main) { vm.switching }) delay(50) }
            tapNode("edit and send button") { it.contentDescription?.toString() == activity.getString(R.string.msg_edit_and_send) }

            withTimeout(10_000) {
                while (withContext(Dispatchers.Main) { vm.messages.lastOrNull()?.status != MessageStatus.DONE ||
                    vm.messages.lastOrNull()?.content != "Edit reply" }) delay(50)
            }
            val path = repo.loadActivePath(id)
            check(path.first().content == edited && path.first().id != target.id && path.first().variantCount == 2)
            val submitted = checkNotNull(request.get())
            check(edited in submitted && original !in submitted && draft !in submitted)
            editor(draft)
            check(repo.findDraft(id) == draft)
            passed("edited prompt survives reopening the bubble and switching conversations, then reaches the API and database")
            // New conversations have no persisted id yet: their composer key is
            // the empty string (DraftEntity.NewConversation), mapped across the
            // Rust boundary as a reserved token. The first message must send,
            // persist a real conversation and keep the draft empty.
            withContext(Dispatchers.Main) { vm.newConversation() }
            delay(500)
            val freshComposer = find("new conversation composer") { it.isEditable && it.isVisibleToUser && it.text?.toString().isNullOrEmpty() }
            check(freshComposer.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "First message in a fresh conversation")
            }))
            editor("First message in a fresh conversation")
            request.set(null)
            tapNode("send button in new conversation") { it.contentDescription?.toString() == activity.getString(R.string.input_send) }
            withTimeout(10_000) {
                while (withContext(Dispatchers.Main) {
                        vm.switching || vm.currentConversationId == null ||
                            vm.messages.lastOrNull()?.content != "Edit reply"
                    }) delay(50)
            }
            val freshRequest = checkNotNull(request.get()) { "Fresh conversation send never reached the API" }
            check("First message in a fresh conversation" in freshRequest)
            check(repo.loadActivePath(checkNotNull(withContext(Dispatchers.Main) { vm.currentConversationId })).first().content ==
                "First message in a fresh conversation")
            // The switch from the empty new-conversation key to the freshly
            // persisted id flushes the old draft slot asynchronously.
            // The draft flush is an IO coroutine; under emulator load it can
            // take longer than a few seconds. Allow a generous bound and only
            // assert the eventual empty slot.
            withTimeout(10_000) {
                while (withContext(Dispatchers.IO) { repo.findDraft("")?.isNotEmpty() == true }) delay(50)
            }
            check(repo.findDraft("").isNullOrEmpty()) { "Empty-key draft survived the send: '${repo.findDraft("")}'" }
            passed("new conversation sends its first message and persists it using the empty composer key")
            if (android.os.Build.VERSION.SDK_INT >= 29) verifySaveOriginal(instrumentation, activity, awaitNode, passed)
        } finally {
            instrumentation.runOnMainSync { activity.setContent {} }
            scope.cancel()
            db.close()
            root.deleteRecursively()
        }
    }
}
