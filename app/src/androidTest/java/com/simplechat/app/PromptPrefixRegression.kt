package com.simplechat.app

import android.app.Instrumentation
import android.content.ContextWrapper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import com.simplechat.app.data.*
import com.simplechat.app.db.AppDatabase
import com.simplechat.app.net.*
import com.simplechat.app.net.anthropic.AnthropicApi
import com.simplechat.app.ui.chat.*
import java.io.File
import java.time.LocalDate
import java.util.Collections
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * 跨零点前缀缓存回归（1.2.5 / 1.2.6 的真实事故）。
 *
 * 用户反馈：本地零点之后"所有缓存都要重新命中"，关掉时间感知也没用。根因是当天
 * 日期被写进了请求**头部**（OpenAI 通道的第一条 `system` 消息），而前缀缓存从
 * 第一个 token 开始匹配 —— 日期一变，整段历史重新 prefill。
 *
 * 这个用例不测纯函数，而是走**真实的 ViewModel + 真实序列化请求体**：
 *
 * 1. 头部（第一条 system）里不能出现当天日期；
 * 2. 日期只出现一次，且紧邻最新一条 user（尾部注记）；
 * 3. 两轮请求的头部逐字节一致（跨零点只该改尾部）；
 * 4. 关闭时间感知后日期仍然给到模型（退到尾部锚点），头部依旧不含日期。
 */
internal object PromptPrefixRegression {
    suspend fun run(instrumentation: Instrumentation, status: (String) -> Unit) {
        val root = File(instrumentation.targetContext.cacheDir, "prompt-prefix-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val ctx = object : ContextWrapper(instrumentation.targetContext) {
            override fun getApplicationContext() = this
            override fun getFilesDir() = root
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val prefs = PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(root, "prompt-prefix.preferences_pb") })
        val store = SettingsStore(ctx, prefs)
        // 官方 DeepSeek + Flash：searchRoute 不是 UNAVAILABLE，正是 1.2.5 注入日期的条件。
        store.setProvider("DEEPSEEK", "https://api.deepseek.com", "deepseek-flash")
        store.setApiStyle("OPENAI")
        store.setApiKey("mock-key")
        delay(300)
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
        val repo = ChatRepository(db, ctx)
        val payloads = Collections.synchronizedList(mutableListOf<JsonObject>())
        val client = ChatApi.defaultClient().newBuilder().addInterceptor { chain ->
            val buffer = okio.Buffer().also { chain.request().body!!.writeTo(it) }
            payloads += Json.parseToJsonElement(buffer.readUtf8()).jsonObject
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("data: {\"choices\":[{\"delta\":{\"content\":\"mock reply\"}}]}\n\ndata: [DONE]\n\n"
                    .toResponseBody("text/event-stream".toMediaType()))
                .build()
        }.build()
        val json = ChatApi.defaultJson()
        val vm = withContext(Dispatchers.Main) {
            ChatViewModel(ChatApi(client, SseClient(client, json), AnthropicApi(client, json), json), store, repo, "prompt-prefix")
        }
        lateinit var conversationId: String
        suspend fun send(text: String) {
            val before = payloads.size
            withContext(Dispatchers.Main) { vm.send(text) }
            val finished = withTimeoutOrNull(15_000) {
                while (payloads.size == before || withContext(Dispatchers.Main) { vm.isStreaming }) delay(30)
                true
            }
            check(finished == true) {
                "turn never reached the wire: requests=${payloads.size - before} " +
                    "streaming=${withContext(Dispatchers.Main) { vm.isStreaming }} " +
                    "banner=${withContext(Dispatchers.Main) { vm.banner }}"
            }
            check(withContext(Dispatchers.Main) { vm.messages.last().status == MessageStatus.DONE }) {
                "turn did not finish: ${withContext(Dispatchers.Main) { vm.messages.last().errorMessage }}"
            }
        }
        fun wire(index: Int): List<JsonObject> =
            payloads[index]["messages"]!!.jsonArray.map { it.jsonObject }
        fun contentOf(message: JsonObject): String = when (val content = message["content"]) {
            is JsonPrimitive -> content.content
            is JsonArray -> content.joinToString("") { block ->
                (block as? JsonObject)?.get("text")?.jsonPrimitive?.content.orEmpty()
            }
            else -> ""
        }
        val today = LocalDate.now().toString()
        try {
            conversationId = repo.createConversation(ConversationMode.CREATIVE, "DEEPSEEK", "deepseek-flash", title = "Prefix regression")
            // 固定系统提示词：头部就是它，跨轮必须逐字节一致。
            repo.setConversationSettings(conversationId, "STABLE SYSTEM PROMPT", emptyList())
            withContext(Dispatchers.Main) { vm.openConversation(conversationId) }
            withTimeout(10_000) { while (withContext(Dispatchers.Main) { vm.switching }) delay(30) }
            withTimeout(10_000) {
                while (withContext(Dispatchers.Main) { vm.settings.model.id } != "deepseek-flash") delay(30)
            }
            withTimeout(10_000) {
                while (withContext(Dispatchers.Main) { vm.settings.systemPrompt } != "STABLE SYSTEM PROMPT") delay(30)
            }

            send("第一问")
            send("第二问")
            check(payloads.size >= 2) { "expected at least two captured requests, got ${payloads.size}" }

            val first = wire(0)
            val second = wire(1)
            check(first.first()["role"]?.jsonPrimitive?.content == "system") { "first wire message must be the system prompt" }
            val head = contentOf(first.first())
            check(head.contains("STABLE SYSTEM PROMPT")) { "unexpected head: ${head.take(200)}" }
            check(!head.contains(today)) { "system prompt leaked the date: $head" }
            val dateAt = first.withIndex().filter { contentOf(it.value).contains(today) }.map { it.index }
            check(dateAt.size == 1) { "date must appear exactly once, at $dateAt" }
            check(dateAt.single() == first.size - 2) {
                "date note must sit immediately before the latest user turn (index ${first.size - 2}), was ${dateAt.single()}"
            }
            check(first.last()["role"]?.jsonPrimitive?.content == "user") { "last message must be the user turn" }
            check(contentOf(second.first()) == head) {
                "head changed between turns; prefix cache would miss\n" +
                    "turn1=${head.take(400)}\nturn2=${contentOf(second.first()).take(400)}"
            }
            status("head stays date-free and byte-identical across turns; the date note rides just before the latest user turn")

            // 关闭时间感知：日期仍要喂给模型（退到尾部锚点），头部依旧不得出现日期。
            store.setTimeAwareness(false)
            withTimeout(5_000) { while (withContext(Dispatchers.Main) { vm.timeAwareness }) delay(30) }
            send("第三问")
            val third = wire(payloads.size - 1)
            val offHead = contentOf(third.first())
            check(!offHead.contains(today)) { "system prompt leaked the date with time awareness off: $offHead" }
            val offDateAt = third.withIndex().filter { contentOf(it.value).contains(today) }.map { it.index }
            check(offDateAt.size == 1) { "date must still reach the model when time awareness is off, was $offDateAt" }
            check(offDateAt.single() == third.size - 2) {
                "date note must stay in the tail with time awareness off, was ${offDateAt.single()}"
            }
            check(contentOf(third.first()) == head) { "head changed when the switch flipped; prefix cache would miss" }
            status("with time awareness off the date still rides the tail anchor and the head stays byte-identical")
        } finally {
            withContext(Dispatchers.Main) { vm.stop() }
            db.close()
            scope.cancel()
        }
    }
}
