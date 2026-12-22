package com.simplechat.app

import android.app.Instrumentation
import android.content.ContextWrapper
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import com.simplechat.app.data.ChatRepository
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.db.AppDatabase
import com.simplechat.app.net.ChatApi
import com.simplechat.app.net.SseClient
import com.simplechat.app.net.anthropic.AnthropicApi
import com.simplechat.app.ui.onboarding.OnboardingScreen
import com.simplechat.app.ui.theme.SimpleChatTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.io.File

/**
 * First-run wizard end to end on a throwaway DataStore + in-memory Room:
 * WELCOME -> KEY (skip) -> BACKUP -> THEME (pick green) -> FEATURES (enable
 * cross-chat memory) -> finish. Drives the real Rust-backed OnboardingController
 * through the Compose UI and verifies the settings writes at completion.
 */
internal object OnboardingUiRegression {
    suspend fun run(instrumentation: Instrumentation, passed: (String) -> Unit) {
        val context = instrumentation.targetContext
        val root = File(context.cacheDir, "onboarding-ui-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val ctx = object : ContextWrapper(context) {
            override fun getFilesDir() = root
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            override fun getApplicationContext() = this
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = SettingsStore(ctx, PreferenceDataStoreFactory.create(scope = scope) { File(root, "settings.preferences_pb") })
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
        val repo = ChatRepository(db, ctx)
        val json = ChatApi.defaultJson()
        val client = ChatApi.defaultClient()
        val api = ChatApi(client, SseClient(client, json), AnthropicApi(client, json), json)
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        val automation = instrumentation.uiAutomation

        fun find(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
            fun visit(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                if (node.isVisibleToUser && predicate(node)) return node
                for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it)?.let { hit -> return hit } }
                return null
            }
            return automation.rootInActiveWindow?.let(::visit)
        }
        suspend fun await(label: String, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo =
            try {
                withTimeout(8_000) {
                    var node = find(predicate)
                    while (node == null) {
                        delay(50)
                        node = find(predicate)
                    }
                    node
                }
            } catch (error: Throwable) {
                throw AssertionError("Onboarding: missing $label", error)
            }
        suspend fun text(value: String) = await(value) { it.text?.toString() == value }
        suspend fun click(value: String) {
            val node = text(value)
            val clickable = generateSequence(node) { it.parent }.firstOrNull { it.isClickable } ?: node
            check(clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Could not click onboarding '$value'" }
            delay(450)
        }

        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    SimpleChatTheme { OnboardingScreen(store, api, repo) }
                }
            }
            text(activity.getString(R.string.onboarding_begin))
            click(activity.getString(R.string.onboarding_begin))
            text(activity.getString(R.string.onboarding_key_title))
            click(activity.getString(R.string.onboarding_later))
            text(activity.getString(R.string.onboarding_backup_title))
            click(activity.getString(R.string.onboarding_skip))
            text(activity.getString(R.string.onboarding_theme_title))
            val greenDescription = activity.getString(R.string.a11y_accent_color, activity.getString(R.string.theme_color_green))
            val green = await("green accent") { it.contentDescription?.toString() == greenDescription }
            val greenClickable = generateSequence(green) { it.parent }.firstOrNull { it.isClickable } ?: green
            check(greenClickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Could not pick green accent" }
            delay(350)
            click(activity.getString(R.string.onboarding_next))
            text(activity.getString(R.string.onboarding_more_features))
            text(activity.getString(R.string.settings_cross_chat_memory))
            click(activity.getString(R.string.settings_cross_chat_memory))
            click(activity.getString(R.string.onboarding_start))
            val completed = withTimeout(8_000) { store.flow.first { it.onboardingComplete } }
            check(completed.accentColorId == "GREEN") { "Theme selection was not written: ${completed.accentColorId}" }
            check(completed.crossChatMemory) { "Cross-chat memory switch was not written" }
            check(completed.apiKey.isEmpty()) { "Skipping the key must not write a provider key" }
            check(!completed.thinkingDisplay.expand && completed.thinkingDisplay.during.name == "FULL" &&
                completed.thinkingDisplay.after.name == "EXPAND") {
                "Default thinking display should survive the finish path: ${completed.thinkingDisplay}"
            }
            passed("Onboarding 6-step wizard: skip key, pick green, enable cross-chat memory, finish writes settings")
        } finally {
            instrumentation.runOnMainSync { activity.setContent {} }
            scope.cancel()
            db.close()
            root.deleteRecursively()
        }
    }
}
