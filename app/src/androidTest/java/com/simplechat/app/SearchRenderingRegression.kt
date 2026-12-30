package com.simplechat.app

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.room.Room
import com.simplechat.app.data.ChatRepository
import com.simplechat.app.db.AppDatabase
import kotlinx.coroutines.flow.first
import com.simplechat.app.ui.chat.*
import com.simplechat.app.ui.markdown.LocalSearchHighlightObserver
import com.simplechat.app.ui.markdown.SearchHighlightState
import com.simplechat.app.ui.theme.SimpleChatTheme
import com.simplechat.app.ui.theme.ThemeMode
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

internal object SearchRenderingRegression {
    suspend fun run(instrumentation: Instrumentation, status: (String) -> Unit) {
        val context = instrumentation.targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val repository = ChatRepository(db, context)
            val conversation = repository.createConversation(ConversationMode.CREATIVE, "CUSTOM", "fixture")
            val parent = repository.appendUserMessage(conversation, "question")
            val hidden = repository.addActiveVariant(conversation, parent.id, MessageRole.ASSISTANT,
                "earlier answer", reasoning = "hidden-reasoning-keyword")
            val active = repository.addActiveVariant(conversation, parent.id, MessageRole.ASSISTANT,
                "current answer", reasoning = "current-reasoning-keyword")
            check(repository.searchConversations("reasoning-keyword").first().isEmpty())
            val hit = repository.searchConversations("reasoning-keyword", includeReasoning = true).first().single()
            check(hit.messageId == active.id && hit.reasoningMatch && hit.snippet == "current-reasoning-keyword")
            repository.favoriteMessage(active.id)
            val favoritedHit = repository.searchConversations("reasoning-keyword", includeReasoning = true).first().single()
            check(favoritedHit.messageFavorited) { "Search result did not expose the favorited message badge" }
            val allHits = repository.searchConversations("reasoning-keyword", includeInactiveBranches = true,
                includeReasoning = true).first()
            check(allHits.mapNotNull { it.messageId }.toSet() == setOf(active.id, hidden.id))
        } finally {
            db.close()
        }
        status("reasoning search uses independent reasoning and inactive branch settings")
        val automation = instrumentation.uiAutomation
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        suspend fun nodes(): List<AccessibilityNodeInfo> {
            runCatching { automation.clearCache() }
            var root = automation.rootInActiveWindow
            repeat(20) { if (root == null) { delay(100); root = automation.rootInActiveWindow } }
            val result = mutableListOf<AccessibilityNodeInfo>()
            fun visit(node: AccessibilityNodeInfo) { result += node; for (i in 0 until node.childCount) node.getChild(i)?.let(::visit) }
            visit(checkNotNull(root))
            return result
        }
        try {
            val paragraphs = (1..80).joinToString("\n\n") { "这是第 $it 段普通正文，含有 **正常加粗** 和可读文字。" }
            val cases = listOf(
                Triple("reasoning", MessageRole.ASSISTANT, "章鱼：搜索会自动展开思考内容。"),
                Triple("start", MessageRole.ASSISTANT, "**章鱼**：首条短消息也位于中间偏上。"),
                Triple("markdown", MessageRole.ASSISTANT, "### 保留正常标题\n\n$paragraphs\n\n- **章鱼**：这条命中必须保留加粗和列表排版。\n\n后文保持不动。"),
                Triple("code", MessageRole.ASSISTANT, "$paragraphs\n\n```kotlin\n" + (1..100).joinToString("\n") { "val line$it = $it" } + "\nval keyword = \"章鱼\"\n```"),
                Triple("table", MessageRole.ASSISTANT, "$paragraphs\n\n| 名称 | 描述 |\n| --- | --- |\n| 测试 | **章鱼** |"),
                Triple("user", MessageRole.USER, (1..80).joinToString("\n") { "用户输入第 $it 行" } + "\n章鱼：保留用户消息样式"),
                Triple("long", MessageRole.ASSISTANT, ("正常段落，保留长回复中的 Markdown 和公式。".repeat(10) + "\n\n").repeat(180) + "**章鱼**：连续长回复末尾的搜索命中。"),
            )
            var request = 0L
            for (theme in listOf(ThemeMode.DARK, ThemeMode.LIGHT)) {
              for ((name, role, body) in cases) {
                val query = "章鱼${name}${theme.name}"
                val reasoningMatch = name == "reasoning"
                val content = body.replace("章鱼", query)
                val message = UiMessage("search-$theme-$name", role,
                    content = if (reasoningMatch) "回答正文" else content,
                    reasoning = content.takeIf { reasoningMatch }, status = MessageStatus.DONE)
                val target = mutableStateOf<SearchTarget?>(SearchTarget(message.id, query, ++request, ready = true, reasoningMatch = reasoningMatch))
                var finished = false
                var obstruction = 0
                val highlightState = java.util.concurrent.atomic.AtomicReference<SearchHighlightState?>()
                instrumentation.runOnMainSync {
                    activity.setContent {
                        SimpleChatTheme(themeMode = theme) {
                            // 搜索命中思考内容时，MessageRow 通过 onSetThinkingExpanded 请求展开；
                            // 这里必须像 ChatScreen 一样提供真实可写的覆盖表，否则默认
                            // ThinkingDisplaySettings 会把思考区折叠，高亮锚点永远不会挂载。
                            val thinkingOverrides = remember { mutableStateMapOf<String, Boolean>() }
                            var overlayHeight by remember { mutableIntStateOf(0) }
                            val overlayPadding = with(LocalDensity.current) { overlayHeight.toDp() }
                            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                                CompositionLocalProvider(LocalSearchHighlightObserver provides { highlightState.set(it) }) {
                                MessageList(listOf(message), Modifier.fillMaxSize(), listState = rememberLazyListState(),
                                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = overlayPadding + 16.dp),
                                    thinkingOverrides = thinkingOverrides,
                                    onSetThinkingExpanded = { id, expanded -> thinkingOverrides[id] = expanded },
                                    searchTarget = target.value, searchBottomObstructionPx = { overlayHeight },
                                    onDismissSearch = { target.value = null; finished = true })
                                }
                                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                    .height(if (theme == ThemeMode.DARK) 220.dp else 340.dp)
                                    .onSizeChanged { overlayHeight = it.height; obstruction = it.height }
                                    .background(MaterialTheme.colorScheme.surfaceVariant))
                            }
                        }
                    }
                }
                suspend fun hit(): AccessibilityNodeInfo? = nodes().firstOrNull { it.text?.contains(query) == true && it.isVisibleToUser }
                // waitForIdleSync can outlast a short animation; observe the actual alpha, then
                // capture before doing accessibility traversal or writing PNGs.
                withTimeout(10_000) {
                    while (!kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        highlightState.get()?.let { it.located && it.alpha.value >= .95f } == true
                    }) delay(15)
                }
                val highlighted = checkNotNull(automation.takeScreenshot())
                val before = Rect().also { checkNotNull(hit()).getBoundsInScreen(it) }
                check(before.top >= 0 && before.height() > 0)
                val text = nodes().mapNotNull { it.text?.toString() }
                check(text.none { it.contains("原文模式") || it.contains("Return to normal view") || (role == MessageRole.ASSISTANT && it.contains("**$query**")) })
                highlighted.let { bitmap ->
                    File(instrumentation.targetContext.cacheDir, "search-${theme.name.lowercase()}-$name-highlight.png").outputStream().use {
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                    }
                }
                withTimeout(7_000) { while (!finished) delay(80) }
                instrumentation.waitForIdleSync()
                automation.takeScreenshot()?.let { bitmap ->
                    File(instrumentation.targetContext.cacheDir, "search-${theme.name.lowercase()}-$name-finished.png").outputStream().use {
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                    }
                    // 高亮带本身每行有密集的像素变化；正文/操作栏抗锯齿在淡出后也会
                    // 产生少量稀疏差异，不能把它们计入关键词的上下边界。
                    val rowChanges = IntArray(bitmap.height)
                    for (y in 120 until bitmap.height - obstruction) {
                        var count = 0
                        for (x in 8 until bitmap.width - 8) {
                            val a = highlighted.getPixel(x, y)
                            val b = bitmap.getPixel(x, y)
                            val difference = maxOf(kotlin.math.abs(android.graphics.Color.red(a) - android.graphics.Color.red(b)),
                                kotlin.math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(b)),
                                kotlin.math.abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(b)))
                            if (difference > 14) count++
                        }
                        rowChanges[y] = count
                    }
                    val changed = rowChanges.sum()
                    check(changed > 100) { "No visible keyword highlight: $theme/$name" }
                    val peakRow = rowChanges.indices.maxByOrNull { rowChanges[it] } ?: 120
                    val threshold = maxOf(120, rowChanges[peakRow] / 3)
                    var minY = peakRow
                    while (minY > 120 && rowChanges[minY - 1] >= threshold) minY--
                    var maxY = peakRow
                    val lastRow = bitmap.height - obstruction - 1
                    while (maxY < lastRow && rowChanges[maxY + 1] >= threshold) maxY++
                    val fraction = (minY + maxY) / 2f / (bitmap.height - obstruction)
                    check(fraction in 0.31f..0.45f) { "Keyword is not in upper center: $theme/$name fraction=$fraction bounds=$minY..$maxY" }
                    highlighted.recycle()
                    bitmap.recycle()
                }
                val after = Rect().also { checkNotNull(hit()) { "Keyword disappeared after fade: $theme/$name" }.getBoundsInScreen(it) }
                check(kotlin.math.abs(before.top - after.top) <= 3 && kotlin.math.abs(before.bottom - after.bottom) <= 3) {
                    "Layout shifted after fade: $before -> $after"
                }
                status("${theme.name}/$name: keyword at upper center above measured composer, normal rendering, automatic fade and stable layout")
              }
            }
        } finally { instrumentation.runOnMainSync { activity.finish() } }
    }
}
