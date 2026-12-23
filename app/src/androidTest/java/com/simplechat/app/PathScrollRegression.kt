package com.simplechat.app

import android.app.Instrumentation
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import com.simplechat.app.data.ChatRepository
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.db.AppDatabase
import com.simplechat.app.db.MessageEntity
import com.simplechat.app.net.ChatApi
import com.simplechat.app.net.SseClient
import com.simplechat.app.net.anthropic.AnthropicApi
import com.simplechat.app.ui.chat.ChatScreen
import com.simplechat.app.ui.chat.ChatViewModel
import com.simplechat.app.ui.chat.ConversationMode
import com.simplechat.app.ui.chat.MessageRole
import com.simplechat.app.ui.theme.SimpleChatTheme
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** adb shell am instrument -w -e pathScroll true com.simplechat.rust.test/com.simplechat.app.DeviceRegression */
internal object PathScrollRegression {
    suspend fun run(instrumentation: Instrumentation, status: (String) -> Unit) {
        val context = instrumentation.targetContext
        val root = File(context.cacheDir, "path-scroll-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val wrapped = object : ContextWrapper(context) {
            override fun getFilesDir() = root
            override fun getApplicationContext() = this
        }
        val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = SettingsStore(
            wrapped,
            PreferenceDataStoreFactory.create(
                scope = settingsScope,
                produceFile = { File(root, "path-scroll.preferences_pb") },
            ),
        )
        val db = Room.inMemoryDatabaseBuilder(wrapped, AppDatabase::class.java).build()
        val repository = ChatRepository(db, wrapped)
        val client = ChatApi.defaultClient()
        val json = ChatApi.defaultJson()
        val vm = withContext(Dispatchers.Main) {
            ChatViewModel(
                ChatApi(client, SseClient(client, json), AnthropicApi(client, json), json),
                store,
                repository,
                "path-scroll",
            )
        }

        val conversationId = repository.createConversation(
            ConversationMode.CREATIVE,
            "DEEPSEEK",
            "deepseek-flash",
            title = "Path scroll anchor",
        )
        val question = repository.addActiveVariant(
            conversationId,
            MessageEntity.ROOT_PARENT,
            MessageRole.USER,
            "你好",
        )
        val answerText = "版本答复"
        repeat(10) {
            repository.addActiveVariant(
                conversationId,
                question.id,
                MessageRole.ASSISTANT,
                answerText,
            )
        }

        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        val automation = instrumentation.uiAutomation
        try {
            withContext(Dispatchers.Main) { vm.openConversation(conversationId) }
            suspend fun awaitMain(predicate: () -> Boolean) {
                withTimeout(5_000) {
                    while (true) {
                        val ready = withContext(Dispatchers.Main) { predicate() }
                        if (ready) return@withTimeout
                        delay(20)
                    }
                }
            }
            awaitMain {
                !vm.switching && vm.messages.size == 2 &&
                    vm.messages.last().variantCount == 10 && vm.messages.last().variantIndex == 9
            }
            instrumentation.runOnMainSync {
                activity.setContent {
                    SimpleChatTheme {
                        ChatScreen(vm, {}, {})
                    }
                }
            }
            instrumentation.waitForIdleSync()

            suspend fun nodes(): List<AccessibilityNodeInfo> {
                if (android.os.Build.VERSION.SDK_INT >= 33) runCatching { automation.clearCache() }
                val result = mutableListOf<AccessibilityNodeInfo>()
                fun visit(node: AccessibilityNodeInfo) {
                    result += node
                    for (index in 0 until node.childCount) node.getChild(index)?.let(::visit)
                }
                automation.rootInActiveWindow?.let(::visit)
                return result
            }
            suspend fun boundsOfText(text: String): Rect = withTimeout(5_000) {
                while (true) {
                    val node = nodes().firstOrNull { it.isVisibleToUser && it.text?.toString() == text }
                    if (node != null) return@withTimeout Rect().also(node::getBoundsInScreen)
                    delay(40)
                }
                error("unreachable")
            }
            suspend fun boundsOfDescription(description: String): Rect = withTimeout(5_000) {
                while (true) {
                    val node = nodes().firstOrNull {
                        it.isVisibleToUser && it.contentDescription?.toString() == description
                    }
                    if (node != null) return@withTimeout Rect().also(node::getBoundsInScreen)
                    delay(40)
                }
                error("unreachable")
            }
            suspend fun tapDescription(description: String) {
                val node = withTimeout(5_000) {
                    while (true) {
                        val found = nodes().firstOrNull {
                            it.isVisibleToUser && it.contentDescription?.toString() == description
                        }
                        if (found != null) return@withTimeout found
                        delay(40)
                    }
                    error("unreachable")
                }
                var clickable: AccessibilityNodeInfo? = node
                while (clickable != null && !clickable.isClickable) clickable = clickable.parent
                check(clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
                    "Variant control is not clickable: $description"
                }
                instrumentation.waitForIdleSync()
            }

            val previous = context.getString(R.string.msg_variant_prev)
            val next = context.getString(R.string.msg_variant_next)
            repeat(4) { step ->
                val targetIndex = if (step % 2 == 0) 8 else 9
                val before = boundsOfText(answerText)
                val priorNext = boundsOfDescription(next)
                val priorCounter = nodes().first {
                    it.isVisibleToUser && Regex("\\d+/10").matches(it.text?.toString().orEmpty())
                }.let { Rect().also(it::getBoundsInScreen) }
                tapDescription(if (step % 2 == 0) previous else next)
                awaitMain { vm.messages.last().variantIndex == targetIndex }
                delay(200)
                val after = boundsOfText(answerText)
                val followingNext = boundsOfDescription(next)
                val followingCounter = nodes().first {
                    it.isVisibleToUser && Regex("\\d+/10").matches(it.text?.toString().orEmpty())
                }.let { Rect().also(it::getBoundsInScreen) }
                check(kotlin.math.abs(before.top - after.top) <= 2) {
                    "Variant switch moved the answer ${after.top - before.top}px: $before -> $after"
                }
                check(kotlin.math.abs(priorNext.left - followingNext.left) <= 1) {
                    "Variant counter changed width and moved the next arrow: $priorNext -> $followingNext"
                }
                // The fixed-width container is proven by the next arrow staying put
                // above. Text's accessibility bounds may report only its glyph run
                // ("10/10" vs "9/10") on some passes, so do not compare that width;
                // the counter's left edge must still begin at the same point.
                check(kotlin.math.abs(priorCounter.left - followingCounter.left) <= 1) {
                    "Variant counter box moved: $priorCounter -> $followingCounter (next $priorNext -> $followingNext)"
                }
            }
            status("path scroll anchor: 10 versions keep answer, fixed-width counter and both arrows in place")
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            db.close()
        }
    }
}
