package com.simplechat.app

import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import com.simplechat.app.data.*
import com.simplechat.app.db.AppDatabase
import com.simplechat.app.net.ChatApi
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.SseClient
import com.simplechat.app.net.anthropic.AnthropicApi
import com.simplechat.app.ui.chat.*
import com.simplechat.app.ui.markdown.splitMarkdownBlocks
import com.simplechat.core.renderRanges
import com.simplechat.core.tokenWeight
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okio.buffer
import okio.source

/** No user profile, remote endpoint, real key or production database is used. */
internal object RustFlowRegression {
    suspend fun run(context: Context, passed: (String) -> Unit) = coroutineScope {
        check(tokenWeight("🦀中")==14L)
        check(tokenWeight("🦀中\u0000")==17L)
        check(preview("## 🦀中\u0000A",4)=="🦀中\u0000A")
        check(renderRanges("🦀中\u0000\n\nA")==listOf(0,4,6,7))
        check(composerView(false,false,1,true,false,false,false,false,false,0,false,false).primary==ComposerPrimaryAction.Send)
        check(composerView(false,false,0,false,true,false,false,false,false,0,false,false).primary==ComposerPrimaryAction.Stop)
        val id = UUID.randomUUID().toString()
        val root = File(context.cacheDir, "rust-$id").apply { check(mkdirs()) }
        val ctx = object : ContextWrapper(context) {
            override fun getFilesDir() = root
            override fun getApplicationContext() = this
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = SettingsStore(ctx, PreferenceDataStoreFactory.create(scope = scope) { File(root, "fixture.preferences_pb") })
        val name = "rust-flow-$id.db"
        var db = AppDatabase.build(ctx, name)
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 15000 }
        val endpoint = "http://127.0.0.1:${server.localPort}/v1"
        val prompt = "Native round trip 🦀"
        val reply = "# 原文🦀\n\n```rust\nlet x = 1;\n```"
        val requestSeen = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val responder = async(Dispatchers.IO) {
            repeat(2) { turn ->
                server.accept().use { socket ->
                    socket.soTimeout = 10000
                    val reader = socket.source().buffer()
                    check(reader.readUtf8LineStrict().startsWith("POST /v1/chat/completions "))
                    var size = 0L
                    while (true) {
                        val header = reader.readUtf8LineStrict()
                        if (header.isEmpty()) break
                        if (header.startsWith("Content-Length:", true)) size = header.substringAfter(':').trim().toLong()
                    }
                    check(size in 1..1_000_000L && prompt in reader.readUtf8(size))
                    val out = socket.getOutputStream()
                    fun write(text:String) { out.write(text.toByteArray()); out.flush() }
                    write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n")
                    if (turn == 0) {
                        write(": ping\n\ndata: malformed\n\n")
                        val frame = """data: {"choices":[{"delta":{"reasoning_content":"思考","content":"# 原文🦀"}}]}""".toByteArray()
                        out.write(frame,0,frame.size-7);out.flush();delay(30);out.write(frame,frame.size-7,7);write("\n\n")
                        write("""data: {"choices":[{"delta":{"content":"\n\n```rust\nlet x = 1;\n```"},"finish_reason":"stop"}],"usage":{"prompt_tokens":12,"completion_tokens":6,"prompt_cache_hit_tokens":4}}""" + "\n\ndata: [DONE]\n\n")
                    } else {
                        write("""data: {"choices":[{"delta":{"content":"partial"}}]}""" + "\n\n")
                        requestSeen.complete(Unit)
                        withTimeout(15000) { finish.await() }
                    }
                }
            }
        }
        val client = ChatApi.defaultClient().newBuilder().addInterceptor { chain ->
            check(chain.request().url.host == "127.0.0.1" && chain.request().url.port == server.localPort)
            chain.proceed(chain.request())
        }.build()
        val json = ChatApi.defaultJson()
        val api = ChatApi(client, SseClient(client,json,root), AnthropicApi(client,json), json)
        val repo = ChatRepository(db,ctx)
        var vm: ChatViewModel? = null
        suspend fun until(label:String, ready:suspend ()->Boolean) {
            check(withTimeoutOrNull(14000) { while (!ready()) delay(35); true } == true) { "Timeout: $label" }
        }
        try {
            store.setProvider("OPENCODE_GO", endpoint, "deepseek-flash")
            store.setApiStyle("OPENAI")
            store.setTimeAwareness(false)
            val cid = repo.createConversation(ConversationMode.CREATIVE, "OPENCODE_GO", "deepseek-flash", title="Native fixture")
            val chat = withContext(Dispatchers.Main) { ChatViewModel(api,store,repo,"rust-test") }
            vm = chat
            until("settings") { withContext(Dispatchers.Main) { chat.attachmentSettings.baseUrl == endpoint } }
            withContext(Dispatchers.Main) { chat.openConversation(cid) }
            until("open") { withContext(Dispatchers.Main) { !chat.switching && chat.currentConversationId==cid } }
            withContext(Dispatchers.Main) { chat.send(prompt) }
            until("first answer") { repo.loadActivePath(cid).let { it.size==2 && it.last().status==MessageStatus.DONE } }
            val result=repo.loadActivePath(cid).last()
            check(result.content==reply && result.reasoning=="思考") { "Unexpected saved content or reasoning" }
            check(splitMarkdownBlocks(result.content).map { it.start }==listOf(0,8))
            val row=checkNotNull(db.messageDao().findById(result.id))
            check(row.tokensIn==12 && row.tokensOut==6 && row.cacheHitTokens==4)
            passed("HTTP loopback -> Rust SSE -> UI/Room: reasoning, split emoji, Markdown, usage")
            until("idle") { withContext(Dispatchers.Main) { !chat.isStreaming } }
            withContext(Dispatchers.Main) { chat.regenerate(result) }
            withTimeout(15000) { requestSeen.await() }
            until("visible partial") { withContext(Dispatchers.Main) { chat.messages.lastOrNull()?.content=="partial" && chat.isStreaming } }
            withContext(Dispatchers.Main) { chat.stop() }
            until("stop persisted") { repo.loadActivePath(cid).lastOrNull()?.status==MessageStatus.STOPPED }
            finish.complete(Unit);responder.await()
            val stopped=repo.loadActivePath(cid).last()
            check(stopped.content=="partial" && stopped.variantCount==2)
            check(repo.activateVariantAt(cid,result.parentId,0)==result.id)
            checkNotNull(repo.favoriteMessage(result.id))
            repo.saveDraft(cid,"draft 🦀")
            withContext(Dispatchers.Main) { chat.viewModelScope.cancel() }
            // Let Room finish cancelling its favorite/flow observers before the test
            // closes the database; Room deliberately throws if a query is still
            // awaiting a connection while `close()` runs (observed teardown race).
            delay(300)
            db.close(); db=AppDatabase.build(ctx,name)
            val reopened=ChatRepository(db,ctx)
            check(reopened.loadActivePath(cid).last().content==reply)
            check(reopened.favoriteForMessage(result.id)!=null && reopened.findDraft(cid)=="draft 🦀")
            check(reopened.searchConversations("原文").first().any {it.messageId==result.id})
            check(reopened.activateVariantAt(cid,result.parentId,1)==stopped.id)
            check(reopened.loadActivePath(cid).last().status==MessageStatus.STOPPED)
            passed("regenerate, stop, switch both branches, reopen DB, search, favorite and draft")

            // P1-2b: a row left STREAMING with a checkpoint (process killed mid-stream)
            // must be recovered through ConversationRuntime as Cancelled and keep its
            // partial content/timeline instead of being left stuck.
            val danglingConversation = reopened.createConversation(
                ConversationMode.CREATIVE, "OPENCODE_GO", "deepseek-flash", title = "Dangling fixture",
            )
            val danglingUser = reopened.appendUserMessage(danglingConversation, "dangling question")
            val danglingReply = reopened.beginAssistantMessage(danglingConversation, danglingUser.id, "deepseek-flash")
            reopened.checkpoint(danglingReply, "half written", "still thinking", listOf(ReplyBlock.Text("half written")))
            val recoveryVm = withContext(Dispatchers.Main) { ChatViewModel(api, store, reopened, "rust-test-recovery") }
            vm = recoveryVm
            withContext(Dispatchers.Main) { recoveryVm.openConversation(danglingConversation) }
            until("dangling recovered") {
                withContext(Dispatchers.Main) { !recoveryVm.switching && recoveryVm.currentConversationId == danglingConversation }
            }
            val settledRow = reopened.loadActivePath(danglingConversation).last()
            check(settledRow.id == danglingReply && settledRow.status == MessageStatus.STOPPED && settledRow.content == "half written") {
                "Dangling stream not recovered: id=${settledRow.id} status=${settledRow.status} content=${settledRow.content}"
            }
            check(settledRow.reasoning == "still thinking") { "Dangling reasoning lost: ${settledRow.reasoning}" }
            check(settledRow.timeline.any { it is ReplyBlock.Text && it.text == "half written" }) { "Dangling timeline lost" }
            check(withContext(Dispatchers.Main) {
                recoveryVm.messages.last().status == MessageStatus.STOPPED && recoveryVm.messages.last().content == "half written"
            }) { "Recovered display row is not STOPPED/half written" }
            passed("dangling STREAMING row recovered as Cancelled with partial content and timeline")
        } finally {
            finish.complete(Unit);server.close();responder.cancel()
            withContext(NonCancellable + Dispatchers.Main) { vm?.stop();vm?.viewModelScope?.cancel() }
            withContext(NonCancellable) { delay(300) }
            scope.cancel();db.close();context.deleteDatabase(name);root.deleteRecursively()
        }
    }
}
