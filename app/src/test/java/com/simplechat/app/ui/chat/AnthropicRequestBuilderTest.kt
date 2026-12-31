package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import com.simplechat.app.data.TimeContext
import com.simplechat.app.net.ChatApi
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.anthropic.AnthropicMessageParam
import com.simplechat.app.net.anthropic.AnthropicTool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 扩展通道的请求装配。
 *
 * 这一层错了只表现为「模型答非所问 / 搜索不触发 / 400」，从界面上完全看不出
 * 是哪一环 —— 所以每条协议规则都单独钉一个用例。
 */
class AnthropicRequestBuilderTest {

    private fun user(text: String, attachments: List<Attachment> = emptyList()) = UiMessage(
        id = "u-$text",
        role = MessageRole.USER,
        content = text,
        attachments = attachments,
        model = null,
    )

    private fun assistant(
        text: String,
        timeline: List<ReplyBlock> = emptyList(),
        stopReason: String? = null,
    ) = UiMessage(
        id = "a-$text",
        role = MessageRole.ASSISTANT,
        content = text,
        model = "deepseek-flash",
        timeline = timeline,
        stopReason = stopReason,
    )

    private fun build(
        path: List<UiMessage>,
        search: Boolean = false,
        thinking: Boolean = false,
        title: Boolean = false,
        reminder: String? = null,
        maxTokens: Int? = null,
        prefix: UiMessage? = null,
        system: String = "",
        reasoningEffort: String? = null,
    ) = buildAnthropicRequest(
        model = "deepseek-flash",
        systemPrompt = system,
        path = path,
        searchEnabled = search,
        thinkingEnabled = thinking,
        requestTitle = title,
        latestReminder = reminder,
        maxTokens = maxTokens,
        prefix = prefix,
        reasoningEffort = reasoningEffort,
    )

    // ── 系统提示词与工具 ──────────────────────────────────

    @Test
    fun `recovery retry keeps text history but omits attachments and server tools`() {
        val history = listOf(
            user("Earlier question", listOf(Attachment(Attachment.Kind.TEXT, "notes.txt", "text/plain", "", fileId = "file-api-1"))),
            assistant("Earlier answer", timeline = listOf(
                ReplyBlock.ToolUse("tool-1", "deepseek_read_url", "read_link", "read_link", url = "https://example.org"),
                ReplyBlock.FetchResult("tool-1", "read_link", "https://example.org", signature = "signed-payload"),
            )),
            user("Please continue"),
        )

        val request = buildAnthropicRequest(
            model = "deepseek-flash",
            systemPrompt = "",
            path = history,
            searchEnabled = true,
            thinkingEnabled = true,
            requestTitle = true,
            latestReminder = null,
            allowServerTools = false,
            includeAttachments = false,
        )
        val encoded = ChatApi.defaultJson().encodeToString(
            com.simplechat.app.net.anthropic.AnthropicRequest.serializer(), request,
        )

        assertTrue(encoded.contains("Earlier question"))
        assertTrue(encoded.contains("Earlier answer"))
        assertTrue(encoded.contains("Please continue"))
        assertTrue(request.tools.isEmpty())
        assertNull(request.title)
        assertTrue(!encoded.contains("file-api-1"))
        assertTrue(!encoded.contains("signed-payload"))
    }

    @Test
    fun `系统提示词为空时用身份说明兜底`() {
        val request = build(listOf(user("你好")))
        assertEquals(DefaultSystemPrompt, request.system)
    }

    @Test
    fun `系统提示词原样透出`() {
        val request = build(listOf(user("你好")), system = "  保持第三人称  ")
        assertEquals("保持第三人称", request.system)
    }

    @Test
    fun `读链接按当前消息声明，搜索受开关控制`() {
        val link = user("看看 https://example.com/page")
        val plain = user("你好")
        assertTrue(build(listOf(link, assistant("好的"), plain)).tools.isEmpty())
        assertEquals(listOf(AnthropicTool.ReadUrl), build(listOf(link)).tools)
        assertEquals(listOf(AnthropicTool.WebSearch), build(listOf(plain), search = true).tools)
        assertEquals(listOf(AnthropicTool.ReadUrl, AnthropicTool.WebSearch), build(listOf(link), search = true).tools)
        // G2: tool guidance is added to the trailing turn note by the Rust plan, not to
        // system; the system prefix must stay byte-identical with/without search.
        val withSearch = build(listOf(plain), search = true)
        val withoutSearch = build(listOf(plain), search = false)
        assertFalse(withSearch.system.contains("Distinguish failed, empty or unattempted search"))
        assertEquals(withoutSearch.system, withSearch.system)
    }

    @Test
    fun `official Flash combines the image function only with thinking search`() {
        fun request(thinking: Boolean, search: Boolean) = buildAnthropicRequest(
            model = "deepseek-flash", systemPrompt = "", path = listOf(user("Draw https://example.com/reference")),
            searchEnabled = search, thinkingEnabled = thinking, requestTitle = false,
            latestReminder = null, generateImageTool = true,
        )
        assertEquals(listOf("generate_image"), request(false, true).tools.map { it.name })
        assertEquals(listOf("deepseek_web_search", "generate_image"), request(true, true).tools.map { it.name })
        assertEquals(listOf("generate_image"), request(true, false).tools.map { it.name })
        // G2: image guidance moved out of system; it must not leak there and system
        // stays stable regardless of whether the image tool is present.
        assertFalse(request(true, true).system.contains("Do not claim that an image was generated"))
        assertEquals(request(true, false).system, request(true, true).system)
        assertTrue(request(true, true).tools.last().inputSchema.toString().contains("operation"))
    }

    @Test
    fun `思考开关映射到 thinking 字段`() {
        assertEquals("disabled", build(listOf(user("你好"))).thinking!!.type)
        assertEquals("enabled", build(listOf(user("你好")), thinking = true).thinking!!.type)
    }

    @Test
    fun `DeepSeek Anthropic 扩展通道传递 low 思考强度`() {
        val request = build(listOf(user("你好")), thinking = true, reasoningEffort = "low")
        assertEquals("low", request.outputConfig?.effort)
    }

    @Test
    fun `历史里的思考与签名都不回传给模型`() {
        val oldReply = assistant(
            "改前的回答",
            timeline = listOf(ReplyBlock.Thinking("旧回复的推导", signature = "old-signature", startedAt = 0, endedAt = 100)),
        )
        val inherited = inheritedThinkingFrom(oldReply).single()
        assertTrue(inherited.inherited)
        assertTrue(inherited.thinking.endsWith(InheritedThinkingSuffix))
        val fresh = ReplyBlock.Thinking("本轮自己的推导", signature = "new-signature")
        val request = build(
            listOf(
                user("改过的问题"),
                assistant("新回答", timeline = listOf(inherited, fresh, ReplyBlock.Text("新回答"))),
            ),
            thinking = true,
        )
        val encoded = ChatApi.defaultJson().encodeToString(
            com.simplechat.app.net.anthropic.AnthropicRequest.serializer(), request,
        )
        assertFalse("历史思考不再回传，当前轮的思考也不随历史重放", encoded.contains("本轮自己的推导"))
        assertFalse("历史思考签名不再回传", encoded.contains("new-signature"))
        assertFalse("沿用的旧思考不是本轮 assistant 输出，不能回传", encoded.contains("旧回复的推导"))
        assertFalse("来源标记是本地展示文字，不能回传", encoded.contains(InheritedThinkingSuffix))
        assertFalse("旧 signature 不能冒充新思考的签名", encoded.contains("old-signature"))
        assertTrue(encoded.contains("新回答"))
    }

    @Test
    fun `长文本和文件引用不附加额外请求选项`() {
        val text = " apple".repeat(36_000).trimStart()
        val file = Attachment(Attachment.Kind.TEXT, "large.json", "application/json", "", fileId = "file-test")
        val json = ChatApi.defaultJson()
        val inline = json.encodeToJsonElement(build(listOf(user(text)), title = true)).jsonObject
        val attached = json.encodeToJsonElement(build(listOf(user("继续讨论", listOf(file))), title = true)).jsonObject
        for (request in listOf(inline, attached)) {
            assertTrue("safety_check" !in request)
            assertTrue("tools" !in request)
            assertTrue("title" !in request)
        }
        assertEquals(text, inline.getValue("messages").jsonArray.single().jsonObject.getValue("content").jsonPrimitive.content)
        val blocks = attached.getValue("messages").jsonArray.single().jsonObject.getValue("content").jsonArray
        assertEquals("file-test", blocks.first().jsonObject.getValue("source").jsonObject.getValue("file_id").jsonPrimitive.content)
    }

    @Test
    fun `标题只在请求时才带`() {
        assertNull(build(listOf(user("你好"))).title)
        assertEquals(true, build(listOf(user("你好")), title = true).title?.enabled)
    }

    @Test
    fun `输出上限为 0 或空时不发`() {
        assertNull(build(listOf(user("你好")), maxTokens = null).maxTokens)
        assertNull(build(listOf(user("你好")), maxTokens = 0).maxTokens)
        assertEquals(8192, build(listOf(user("你好")), maxTokens = 8192).maxTokens)
    }

    // ── 时间地点提醒 ──────────────────────────────────────

    @Test
    fun `提醒插在本轮提问之前`() {
        val request = build(
            listOf(user("第一问"), assistant("第一答"), user("第二问")),
            reminder = "2026-11-14,星期六,杭州,Android,中文",
        )
        assertEquals(4, request.messages.size)
        assertEquals(AnthropicMessageParam.RoleReminder, request.messages[2].role)
        assertEquals("2026-11-14,星期六,杭州,Android,中文", request.messages[2].content.jsonPrimitive.content)
        assertEquals(AnthropicMessageParam.RoleUser, request.messages[3].role)
    }

    @Test
    fun `没有提醒时不插空消息`() {
        val request = build(listOf(user("你好")))
        assertEquals(1, request.messages.size)
    }

    /**
     * 真机 400 原文：
     * `messages.9: a 'latest_reminder' message must be immediately followed by a 'user' message`。
     *
     * 「编辑 AI 回复 → 保存并发送」正是这条路径：新回复还在流式、不在路径里，
     * 路径以**被编辑的那条 assistant** 结尾，而提醒原先插在"路径最后一条之前"——
     * 于是提醒后面跟的是 assistant，服务端直接拒。
     */
    @Test
    fun `只有一轮问答时提醒贴在本轮提问尾部`() {
        val request = build(
            listOf(user("问"), assistant("被改过的回答")),
            reminder = "2026-11-14,星期六,杭州,Android,中文",
        )
        val roles = request.messages.map { it.role }
        assertEquals(listOf("user", "assistant"), roles)
        // 日期不进 system：它是每天变化的内容，写进头部会让整段前缀缓存跨零点失效。
        assertTrue(!request.system.contains("2026-11-14,星期六,杭州"))
        val question = request.messages.first().content.jsonPrimitive.content
        assertTrue(question.startsWith("问"))
        assertTrue(question.contains("2026-11-14,星期六,杭州"))
    }

    @Test
    fun `续写时提醒不会挤到第一条用户消息前`() {
        val prefix = assistant("写到一半", timeline = listOf(ReplyBlock.Text("写到一半")))
        val request = build(
            listOf(user("写故事")),
            reminder = "2026-11-14,星期六,杭州",
            prefix = prefix,
        )
        val roles = request.messages.map { it.role }
        assertEquals(listOf("user", "assistant"), roles)
        assertTrue(!request.system.contains("2026-11-14,星期六,杭州"))
        assertTrue(request.messages.first().content.jsonPrimitive.content.contains("2026-11-14,星期六,杭州"))
    }

    // ── 前缀缓存：日期只能出现在尾部（跨零点不得让整段历史失效） ──

    /**
     * 1.2.5 / 1.2.6 用户反馈：过了本地零点，所有会话的缓存命中都归零。
     *
     * 根因是当天日期被写进了 `system` 头部（`systemContext`），前缀缓存从第一个
     * token 开始匹配，日期一变整段历史就要重新 prefill。这条用例把"跨零点只有
     * 尾部不同"钉死：system 与除最后一条以外的消息必须逐字节一致。
     */
    @Test
    fun `跨零点只改变尾部注记，系统提示词逐字节不变`() {
        val path = listOf(user("第一问"), assistant("第一答"), user("第二问"))
        fun requestOn(day: String) = buildAnthropicRequest(
            model = "deepseek-v4-pro",
            systemPrompt = "SYS",
            path = path,
            searchEnabled = false,
            thinkingEnabled = false,
            requestTitle = false,
            latestReminder = if (day == "2026-12-03") {
                "2026-12-03,星期三,杭州,App,中文"
            } else {
                "2026-12-04,星期四,杭州,App,中文"
            },
            turnContextNote = TimeContext.dateInstruction(java.time.LocalDate.parse(day)),
        )

        val before = requestOn("2026-12-03")
        val after = requestOn("2026-12-04")

        assertEquals("system 必须逐字节稳定，否则零点后整段前缀缓存失效", before.system, after.system)
        assertEquals(
            "除最后一条（贴注记的提问）外，消息历史必须完全一致",
            before.messages.dropLast(1),
            after.messages.dropLast(1),
        )
        assertTrue(!before.system.contains("2026-12-03"))
        assertTrue(after.messages.last().content.jsonPrimitive.content.contains("2026-12-04"))
    }

    @Test
    fun `落单的提醒会被整理掉`() {
        // 提醒后面只剩 assistant（合并 / 丢空消息之后可能出现）：留着就是 400
        val kept = sanitizeTurns(
            listOf(
                AnthropicMessageParam(AnthropicMessageParam.RoleReminder, JsonPrimitive("提醒")),
                AnthropicMessageParam(AnthropicMessageParam.RoleAssistant, JsonArray(emptyList())),
            ),
        )
        assertTrue(kept.none { it.role == AnthropicMessageParam.RoleReminder })
    }

    // ── 用户消息与附件 ────────────────────────────────────

    @Test
    fun `纯文本用户消息用字符串 content`() {
        val request = build(listOf(user("你好")))
        assertTrue(request.messages.single().content is JsonPrimitive)
    }

    @Test
    fun `图片走 base64 块，先图后文`() {
        val image = Attachment(
            kind = Attachment.Kind.IMAGE,
            name = "a.png",
            mime = "image/png",
            data = "QUJD",
        )
        val request = build(listOf(user("这是什么", listOf(image))))
        val blocks = request.messages.single().content.jsonArray
        assertEquals(2, blocks.size)
        val imageBlock = blocks[0].jsonObject
        assertEquals("image", imageBlock["type"]!!.jsonPrimitive.content)
        val source = imageBlock["source"]!!.jsonObject
        assertEquals("base64", source["type"]!!.jsonPrimitive.content)
        assertEquals("image/png", source["media_type"]!!.jsonPrimitive.content)
        assertEquals("QUJD", source["data"]!!.jsonPrimitive.content)
        assertEquals("这是什么", blocks[1].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun `文本附件拼进正文而不是单独成块`() {
        val file = Attachment(kind = Attachment.Kind.TEXT, name = "设定.md", data = "世界观")
        val request = build(listOf(user("按这个写", listOf(file))))
        val content = request.messages.single().content.jsonPrimitive.content
        assertTrue(content.startsWith("按这个写"))
        assertTrue(content.contains("世界观"))
    }

    // ── assistant 历史回传规则 ────────────────────────────

    @Test
    fun `历史里的思考不回传`() {
        val reply = assistant(
            "正文",
            timeline = listOf(
                ReplyBlock.Thinking("想过", signature = "sig"),
                ReplyBlock.Text("正文"),
            ),
        )
        val blocks = build(listOf(user("问"), reply)).messages[1].content.jsonArray
        assertEquals(1, blocks.size)
        assertEquals("text", blocks[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("正文", blocks[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun `历史里的搜索结果不回传`() {
        val reply = assistant(
            "正文",
            timeline = listOf(
                ReplyBlock.ToolUse("t1", "deepseek_web_search", "search", "search", listOf("q")),
                ReplyBlock.SearchResult("t1", "search", emptyList()),
                ReplyBlock.Text("正文"),
            ),
        )
        val blocks = build(listOf(user("问"), reply)).messages[1].content.jsonArray
        assertEquals(1, blocks.size)
        assertEquals("text", blocks[0].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `历史里的读链接工具块不再回传只保留正文`() {
        val reply = assistant(
            "正文",
            timeline = listOf(
                ReplyBlock.ToolUse(
                    id = "rl1",
                    name = "deepseek_read_url",
                    kind = ReadLinkKind,
                    action = "read_link",
                    url = "https://e.com",
                ),
                ReplyBlock.FetchResult(
                    toolUseId = "rl1",
                    kind = ReadLinkKind,
                    url = "https://e.com",
                    title = "页面",
                    signature = "sig-1",
                ),
                ReplyBlock.Text("正文"),
            ),
        )
        val blocks = build(listOf(user("问"), reply)).messages[1].content.jsonArray
        assertEquals(1, blocks.size)
        assertEquals("text", blocks[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("正文", blocks[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun `缺少有效签名的读链接整对丢弃`() {
        val reply = assistant(
            "正文",
            timeline = listOf(
                ReplyBlock.ToolUse(
                    id = "rl1",
                    name = "deepseek_read_url",
                    kind = ReadLinkKind,
                    action = "read_link",
                    url = "https://e.com",
                ),
                ReplyBlock.FetchResult(
                    toolUseId = "rl1",
                    kind = ReadLinkKind,
                    url = "https://e.com",
                    signature = null,
                ),
                ReplyBlock.Text("正文"),
            ),
        )
        val blocks = build(listOf(user("问"), reply)).messages[1].content.jsonArray
        assertEquals(1, blocks.size)
        assertEquals("text", blocks[0].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `没有时间线的老回复按一段正文回传`() {
        val reply = assistant("老消息")
        val blocks = build(listOf(user("问"), reply)).messages[1].content.jsonArray
        assertEquals(1, blocks.size)
        assertEquals("老消息", blocks[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun `内容为空的 assistant 不进请求`() {
        val empty = assistant("", timeline = emptyList())
        val request = build(listOf(user("问"), empty))
        assertEquals(1, request.messages.size)
    }

    @Test
    fun `相邻正文块合并成一块`() {
        val reply = assistant(
            "甲乙",
            timeline = listOf(ReplyBlock.Text("甲"), ReplyBlock.Text("乙")),
        )
        val blocks = build(listOf(user("问"), reply)).messages[1].content.jsonArray
        assertEquals(1, blocks.size)
        assertEquals("甲乙", blocks[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    // ── 续写前缀 ──────────────────────────────────────────

    @Test
    fun `续写把本轮回答作为末尾 assistant 发出去`() {
        val prefix = assistant(
            "写到一半",
            timeline = listOf(ReplyBlock.Text("写到一半")),
            stopReason = "max_tokens",
        )
        val request = build(listOf(user("写故事")), prefix = prefix)
        assertEquals(2, request.messages.size)
        assertEquals(AnthropicMessageParam.RoleAssistant, request.messages.last().role)
    }

    @Test
    fun `续写开启思考时带上本轮思考及其签名`() {
        val prefix = assistant(
            "正文",
            timeline = listOf(
                ReplyBlock.Thinking("想过", signature = "sig"),
                ReplyBlock.Text("正文"),
            ),
        )
        val blocks = build(listOf(user("问")), thinking = true, prefix = prefix)
            .messages.last().content.jsonArray
        assertEquals(2, blocks.size)
        assertEquals("thinking", blocks[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("sig", blocks[0].jsonObject["signature"]!!.jsonPrimitive.content)
    }

    @Test
    fun `续写前缀保留本轮读链接工具块与签名`() {
        val prefix = assistant(
            "正文",
            timeline = listOf(
                ReplyBlock.ToolUse(
                    id = "rl1",
                    name = "deepseek_read_url",
                    kind = ReadLinkKind,
                    action = "read_link",
                    url = "https://e.com",
                ),
                ReplyBlock.FetchResult(
                    toolUseId = "rl1",
                    kind = ReadLinkKind,
                    url = "https://e.com",
                    title = "页面",
                    signature = "sig-1",
                ),
                ReplyBlock.Text("正文"),
            ),
        )
        val blocks = build(listOf(user("问")), search = true, prefix = prefix)
            .messages.last().content.jsonArray
        assertEquals(3, blocks.size)
        assertEquals("server_tool_use", blocks[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("web_fetch_tool_result", blocks[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("sig-1", blocks[1].jsonObject["signature"]!!.jsonPrimitive.content)
        assertEquals("text", blocks[2].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `续写关闭思考时不带思考块`() {
        val prefix = assistant(
            "正文",
            timeline = listOf(
                ReplyBlock.Thinking("想过", signature = "sig"),
                ReplyBlock.Text("正文"),
            ),
        )
        val blocks = build(listOf(user("问")), thinking = false, prefix = prefix)
            .messages.last().content.jsonArray
        assertEquals(1, blocks.size)
        assertEquals("text", blocks[0].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `续写前缀为空时整条不追加`() {
        val prefix = assistant("", timeline = emptyList())
        val request = build(listOf(user("问")), prefix = prefix)
        assertEquals(1, request.messages.size)
    }

    // ── 图片：底线是"不发出服务端一定拒的块" ─────────────────

    private fun image(data: String, mime: String = "image/jpeg") = Attachment(
        kind = Attachment.Kind.IMAGE,
        name = "图",
        mime = mime,
        data = data,
        width = 10,
        height = 10,
    )

    @Test
    fun `图片按服务端要求的 base64 块发出`() {
        val request = build(listOf(user("看图", listOf(image("/9j/AAA")))))
        val blocks = request.messages.single().content.jsonArray
        assertEquals(2, blocks.size)
        assertEquals("image", blocks[0].jsonObject["type"]!!.jsonPrimitive.content)
        val source = blocks[0].jsonObject["source"]!!.jsonObject
        assertEquals("base64", source["type"]!!.jsonPrimitive.content)
        assertEquals("image/jpeg", source["media_type"]!!.jsonPrimitive.content)
        assertEquals("/9j/AAA", source["data"]!!.jsonPrimitive.content)
    }

    @Test
    fun `media_type 只认协议允许的四个值`() {
        // 历史数据里出现过 image/jpg、image/heic 之类：原样发出去就是 400
        val request = build(listOf(user("看图", listOf(image("/9j/AAA", mime = "image/heic")))))
        val source = request.messages.single().content.jsonArray[0]
            .jsonObject["source"]!!.jsonObject
        assertEquals("image/jpeg", source["media_type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `没有字节的图片不发出空块`() {
        /*
         * 落盘附件的 data 是空的，要靠 prepareRequestAttachments 读回。
         * 万一某条路径漏了那一步：宁可不发这张图，也不能发一个空 base64 ——
         * 服务端会回 unsupported image，而且这个会话**每一轮都会失败**。
         */
        val request = build(listOf(user("看图", listOf(image("")))))
        val content = request.messages.single().content
        assertEquals("看图", (content as JsonPrimitive).content)
    }

    /** 手上这份 JSON 是对象还是数组，读错了会静默空转，所以显式断言一次类型。 */
    private fun kotlinx.serialization.json.JsonElement.asObject(): JsonObject = jsonObject
    // ══════════════════════════════════════════════════════
    //  原版 Anthropic / 第三方兼容网关（deepSeekExtensions = false）
    // ══════════════════════════════════════════════════════

    private fun buildVanilla(
        path: List<UiMessage>,
        thinking: Boolean = false,
        temperature: Double? = null,
        maxTokens: Int? = null,
        reminder: String? = null,
        search: Boolean = true,
        title: Boolean = true,
    ) = buildAnthropicRequest(
        model = "claude-sonnet-4-5",
        systemPrompt = "",
        path = path,
        searchEnabled = search,
        thinkingEnabled = thinking,
        requestTitle = title,
        latestReminder = reminder,
        maxTokens = maxTokens,
        deepSeekExtensions = false,
        temperature = temperature,
        topP = 0.9,
    )

    @Test
    fun `原版目标不带 DeepSeek 专有字段`() {
        val request = buildVanilla(listOf(user("你好")))
        // 这些字段原版不认识，带上就是 400
        assertNull(request.title)
        assertTrue(request.tools.isEmpty())
        // 空系统提示词不再塞 DeepSeek 身份说明
        assertEquals("", request.system)
    }

    @Test
    fun `原版目标关闭思考时省略 thinking 字段`() {
        assertNull(buildVanilla(listOf(user("你好"))).thinking)
    }

    @Test
    fun `原版目标开启思考时带 budget_tokens 且 max_tokens 大于预算`() {
        val request = buildVanilla(listOf(user("你好")), thinking = true)
        val thinking = request.thinking!!
        assertEquals("enabled", thinking.type)
        assertEquals(4096, thinking.budgetTokens)
        val maxTokens = request.maxTokens!!
        assertTrue("max_tokens 必须大于 budget_tokens", maxTokens > thinking.budgetTokens!!)
    }

    @Test
    fun `原版目标 max_tokens 必填`() {
        assertEquals(8192, buildVanilla(listOf(user("你好"))).maxTokens)
        // 用户自己填的值优先
        assertEquals(2048, buildVanilla(listOf(user("你好")), maxTokens = 2048).maxTokens)
    }

    @Test
    fun `原版目标不把 DeepSeek 的提醒角色发出去`() {
        val request = buildVanilla(listOf(user("问")), reminder = "2026-11-14,星期六,杭州")
        assertEquals(1, request.messages.size)
        assertEquals(AnthropicMessageParam.RoleUser, request.messages.single().role)
    }

    @Test
    fun `原版目标开启思考时不发温度`() {
        assertNull(buildVanilla(listOf(user("你好")), thinking = true, temperature = 0.5).temperature)
    }

    @Test
    fun `原版目标关闭思考时发温度`() {
        assertEquals(0.5, buildVanilla(listOf(user("你好")), temperature = 0.5).temperature)
        // 没填就用协议默认值，不把 top_p 也塞进去
        assertEquals(1.0, buildVanilla(listOf(user("你好"))).temperature)
        assertNull(buildVanilla(listOf(user("你好"))).topP)
    }

    @Test
    fun `原版目标把 DeepSeek 工具块退化成纯正文`() {
        val reply = assistant(
            "正文",
            timeline = listOf(
                ReplyBlock.ToolUse("t1", "deepseek_read_url", "read_link", "read_link", emptyList(), url = "https://a.b"),
                ReplyBlock.FetchResult("t1", "read_link", url = "https://a.b", signature = "sig"),
                ReplyBlock.Text("正文"),
            ),
        )
        val blocks = buildVanilla(listOf(user("问"), reply)).messages[1].content.jsonArray
        assertEquals(1, blocks.size)
        assertEquals("正文", blocks[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    // ── 历史序列整理（换端点后继续聊） ─────────────────────

    @Test
    fun `相邻同角色消息合并`() {
        val request = buildVanilla(listOf(user("第一句"), user("第二句")))
        assertEquals(1, request.messages.size)
        assertEquals("第一句\n\n第二句", request.messages.single().content.jsonPrimitive.content)
    }

    @Test
    fun `以 assistant 开头的历史被截掉`() {
        // 导入 / 删消息后可能出现"开头是 AI 回复"，原版 Anthropic 要求第一条是 user
        val request = buildVanilla(listOf(assistant("旧的回答"), user("新问题")))
        assertEquals(1, request.messages.size)
        assertEquals(AnthropicMessageParam.RoleUser, request.messages.single().role)
    }

    @Test
    fun `空消息不会发出去`() {
        val request = buildVanilla(listOf(user("有内容"), assistant("")))
        assertEquals(1, request.messages.size)
    }

    @Test
    fun `同角色合并后仍然 user-assistant 交替`() {
        val request = buildVanilla(
            listOf(user("问一"), assistant("答一"), user("问二"), user("问三"), assistant("答二"), user("问四")),
        )
        val roles = request.messages.map { it.role }
        assertEquals(listOf("user", "assistant", "user", "assistant", "user"), roles)
    }

    // ── 提示词缓存断点（仅原版 Anthropic） ────────────────

    @Test
    fun `prompt caching marks the end of the stable history`() {
        val request = buildAnthropicRequest(
            model = "claude-sonnet", systemPrompt = "", path = listOf(user("hello")),
            searchEnabled = false, thinkingEnabled = false, requestTitle = false, latestReminder = null,
            promptCaching = true,
        )
        val block = request.messages.single().content.jsonArray.single().jsonObject
        assertEquals("text", block["type"]!!.jsonPrimitive.content)
        assertEquals("ephemeral", block["cache_control"]!!.jsonObject["type"]!!.jsonPrimitive.content)

        // Without the flag the wire shape is untouched (DeepSeek / gateways must not see the field).
        val plain = buildAnthropicRequest(
            model = "claude-sonnet", systemPrompt = "", path = listOf(user("hello")),
            searchEnabled = false, thinkingEnabled = false, requestTitle = false, latestReminder = null,
        )
        assertEquals(JsonPrimitive("hello"), plain.messages.single().content)
    }

    @Test
    fun `prompt caching puts the breakpoint on the last block of an image turn`() {
        val image = Attachment(Attachment.Kind.IMAGE, "x.png", "image/png", "AAAA", width = 10, height = 10)
        val request = buildAnthropicRequest(
            model = "claude-sonnet", systemPrompt = "", path = listOf(user("看图", listOf(image))),
            searchEnabled = false, thinkingEnabled = false, requestTitle = false, latestReminder = null,
            promptCaching = true,
        )
        val blocks = request.messages.single().content.jsonArray.map { it.jsonObject }
        assertEquals(2, blocks.size)
        assertNull(blocks[0]["cache_control"])
        assertEquals("text", blocks[1]["type"]!!.jsonPrimitive.content)
        assertEquals("ephemeral", blocks[1]["cache_control"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }
}
