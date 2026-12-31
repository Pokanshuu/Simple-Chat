# 标题生成（本地统一生成，停用官方内联 title）

- 状态：2026-12-31 落地（task-28）。Rust 单测已跑；Kotlin 测试已写，Gradle/JVM 由 lead 统一编译验证。
- 用户决策：“标题生成…用当前对话模型生成得了，不折腾官方 API 适配”。
- 结论：**标题不再依赖官方 DeepSeek 内联 `title` 扩展**；首轮回复落地后，用**当前对话模型 + 当前 profile + 当前实际协议**静默发一次最小标题请求。官方 DeepSeek（OpenAI / Responses / Anthropic）、第三方 OpenAI 兼容与第三方 Anthropic 路由一视同仁。

## 1. 行为变化（旧 → 新）

| 项 | 旧行为 | 新行为 |
| --- | --- | --- |
| 主聊天请求 `title` 扩展 | 官方 Flash 首轮由 `shouldRequestTitleImpl` 判定后传 `requestTitle=true`（Anthropic `title:{enabled:true}` / OpenAI `DeepSeekTitle`），服务端流里回 `title` 事件 | **主请求恒不请求**：OpenAI/Responses 调用不再传 `requestTitle`；Anthropic 装配 `requestTitle=false`；服务端不会收到 `title` 字段 |
| 谁起标题 | 官方 Flash：服务端内联；官方 Pro / Anthropic / 第三方 Anthropic：只有 derived 兜底；其余 OpenAI/Responses：本地额外请求 | **所有路由都在首轮回复后本地生成**；官方与 Anthropic 路由不再只有兜底 |
| 标题模型 | `titleModelImpl()` 优先挑目录里带 `flash` 的模型，否则当前模型 | **`settings.model`**（当前对话模型；按 `effectiveModelId(baseUrl, id)` 做与主请求一致的 wire 归一，例如官方端点 `deepseek-v4.1-flash` → `deepseek-flash`） |
| 标题协议 | OpenAI 兼容请求强制 `ApiStyle.OPENAI`（仅 Responses 保留） | 跟随当前实际生效协议：`OPENAI` / `OPENAI_RESPONSES` 走 `chatApi.streamChat(apiStyle = 实际协议)`；`ANTHROPIC` 走 `buildAnthropicRequest` + `chatApi.streamMessage` |
| 服务端内联标题记录 | `serverTitleRequestedFor` 记录已请求的会话 | 删除；`shouldRequestTitleImpl` 退出主路径并删除 |
| 服务端 `title` 事件 | 用于改名并跳过本地生成 | **兼容解析保留**：`StreamEvent.Title` 仍写入 `serverTitle`，收尾时 `<serverTitle ?: committed?.title>` 非空仍会落库并跳过本地生成；只是不再主动请求 |
| Rust `generation_plan` | `officialDeepSeekEndpoint || apiStyle=="ANTHROPIC"` 直接 SKIP | 去掉该 SKIP；仅保留流式/首轮单 user/非空 assistant/标题未改或 auto/derived/每会话一次护栏 |

### 1.1 兼容保留项（不要误解为仍在用）

- **Rust `conversation_title_plan` 的 `"request"` op / `should_request_title`**：旧“服务端内联标题是否该请求”的纯判定，语义未改。主路径已不调用，仅为旧契约/绑定兼容与测试保留。
- **Kotlin `data/ConversationTitle.kt` 的 `shouldRequestServerTitle`**：同上，调用 Rust `"request"` op；主路径不调用，KDoc 已标注为旧逻辑。
- **`planTitleGeneration` / Rust `generation_plan` 的 `officialDeepSeekEndpoint`、`apiStyle` 入参**：签名保持不变以兼容旧调用/FFI 测试；**不再影响判定**。Rust `PlanInput` 已移除这两个字段，serde 默认忽略 JSON 多余键；传什么值都 GENERATE。
- **Anthropic 请求 DTO 的 `requestTitle` / `title` 字段与相关测试**：作为 DTO/旧协议兼容保留（`AnthropicRequestBuilderTest` 的 title 用例仍有效）；主聊天与标题请求都传 `requestTitle=false`。
- **`serverTitle` 变量与 `StreamEvent.Title` 分支**：仅兼容旧服务端响应/历史流事件；新请求不触发。

## 2. 当前流程

```
首轮回复流结束（status == DONE，且是当前会话，非生图等待）
  └─ finalizeTurn():
       legacyTitle = (serverTitle ?: committed?.title)?.trim()
       ├─ 非空 → renameConversation（兼容旧服务端），跳过本地生成
       └─ 空 → maybeGenerateTitleImpl(conversationId)
                ├─ 1. Rust planTitleGeneration(...)  →  SKIP / MARK / GENERATE + material + fallback
                ├─ 2. MARK：记录 titleGeneratedFor，不覆盖用户标题
                ├─ 3. GENERATE：先记 titleGeneratedFor（每个会话只一次），取
                │       model = settings.model（wire 归一）
                │       baseUrl = stored.baseUrl.ifBlank { providerKind.defaultBaseUrl }
                │       officialDeepSeek = isOfficialDeepSeekEndpoint(baseUrl)
                │       channel = titleRequestChannel(apiStyle)
                ├─ 4. 发最小标题请求（见 §3），只收正文文本
                ├─ 5. cleanGeneratedTitle(文本) → null 则静默退出
                ├─ 6. 落库前再查库中标题：仍为 null 或等于 fallback 才 renameConversation
                └─ 所有异常 / 空输出 / 清洗为空 → 静默保留兜底标题
```

- 实现位置：Kotlin `ui/chat/ChatViewModelPartsRequest.kt` 的 `maybeGenerateTitleImpl` 及纯 helper
  （`titleRequestChannel` / `titleChatMessages` / `titleAnthropicRequest` / `titleTextFromEvent`）；
  调用点 `ChatViewModelPartsStreamFinalize.kt`；Rust 判定/素材 `chat-runtime::conversation_title_plan`。
- 落库后**不在本地同步顶栏**：`observeTitle` 的库流会把新标题送回来（沿用旧行为）。
- `titleJob` 仍是独立协程；用户在请求期间手动改名时，步骤 6 的库内标题复查会拒绝覆盖。

## 3. 请求构造（两种协议）

共同点：`system = titleSystemPrompt()`（`prompt_title_system`，随界面语言）；`user = material`
（Rust 拼接：`roleUserLabel\n` + 首条 user ≤600 UTF-16 + `\n\n` + `roleAssistantLabel\n` + 首条非空 assistant ≤600 UTF-16）；
**不带**历史、工具、附件、搜索、跨对话记忆、时间注记/提醒；`max_tokens = TITLE_MAX_TOKENS = 32`、
`temperature = 0.3`、`thinking = false`。

### 3.1 OPENAI / OPENAI_RESPONSES

`chatApi.streamChat(apiStyle = 当前实际协议, baseUrl, apiKey, model = 当前模型, messages = [system, user], thinkingEnabled = false, maxTokens = 32, temperature = 0.3, extraHeaders = providerKind.headersFor(openCodeSessionId))`。

- `apiStyle` 传实际解析后的协议（`OPENAI` 或 `OPENAI_RESPONSES`），不再无条件压成 `OPENAI`。
- `requestTitle` / `search` / `openAiSearch` / `readLink` / `generateImageTool` 等全部保持默认关闭；
  `streamChat` 内部因 `requestTitle=false` 不会构造 `DeepSeekTitle`。
- 收 `StreamEvent.Content` 文本。

### 3.2 ANTHROPIC

`titleAnthropicRequest(...)` → `buildAnthropicRequest(...)` → `chatApi.streamMessage(baseUrl, apiKey, request, extraHeaders)`：

- `model = 当前模型 id`、`systemPrompt = titleSystemPrompt()`、`path = [UiMessage("title-user", USER, material)]`
- `searchEnabled = false`、`thinkingEnabled = false`、`requestTitle = false`、`latestReminder = null`
- `maxTokens = 32`、`temperature = 0.3`、`deepSeekExtensions = isOfficialDeepSeekEndpoint(baseUrl)`
- `allowServerTools = false`、`includeAttachments = false`、`prefix = null`、`generateImageTool = false`、
  `promptCaching = false`、`turnContextNote = ""`
- 因 `allowServerTools=false`，即便官方扩展域也不会构造 `title` 字段或 `deepseek_*` 工具；
  官方域下 `thinking.type = "disabled"`，非官方域不发送 `thinking`。
- 文本收集：**Anthropic 块通道不发 `StreamEvent.Content`**，实际发 `BlockStart` / `TextDelta`；
  `titleTextFromEvent` 同时收 `Content`、`TextDelta` 与 `BlockStart(ReplyBlock.Text)`（首段随块头到达的少数实现），
  忽略 `Reasoning` / `ThinkingDelta` / 工具 / `Stopped` / `Error`。只认 `Content` 会让 Anthropic 标题永远为空。

## 4. 护栏（未变）

Rust `conversation_title_plan::generation_plan`：

1. **非流式**：`streaming == true` → SKIP（`maybeGenerateTitleImpl` 此时也只在收尾后调用）。
2. **仅首轮**：`USER` 消息恰好 1 条，否则 SKIP（第二问起不改名）。
3. **有非空 assistant**：取第一条 `ASSISTANT` 且内容非空白，否则 SKIP；空 `ASSISTANT` 跳过取下一条。
4. **标题仍可覆盖**：当前标题为 null / 空白 / `新对话` / `New chat`（auto）/ 等于 `derived_title(首条 user)` → 继续生成；
   否则返回 `MARK`（只记录尝试，不生成、不覆盖）。判空规则与 Kotlin `isBlank` 对齐（含 U+001C..U+001F，不含 U+0085）。
5. **每会话只尝试一次**：`generatedFor == conversationId` → SKIP；Kotlin 在发请求前写 `titleGeneratedFor`，失败也算一次。
6. **素材上限**：首条 user 与首条非空 assistant 各 600 个 UTF-16 码元（`take_utf16_units` 不劈代理对）。
7. **清理**：`cleanGeneratedTitle` 去“标题：/Title:”前缀、引号/书名号、结尾标点、换行后的解释段，超长截到 20 字；空/仅符号 → null。
8. **改名前确认**：请求返回后重新读库，库中标题既非 null 又不等于 `fallback` 时放弃覆盖（用户请求期间改名）。
9. **失败静默**：网络异常、HTTP/流错误、空输出、清洗为空、模型不支持文本/强制思考等，一律保留 derived/兜底标题；不弹错、不重试（`titleGeneratedFor` 已记）。

## 5. 成本与风险

- **成本**：每个会话仅首轮成功后 1 次额外请求，`max_tokens=32`、不思考、无工具/历史，输入仅 system 提示词 + ≤1200 字符素材。
  但模型从“目录里的 flash”改为**当前对话模型**：若用户选的是 Pro/大模型，单次标题请求的单价与生成耗时高于 flash
  （金额仍很小，主要是首轮标题出现更慢）。原来按路由跳过、根本没有 AI 标题的官方 Pro/Anthropic 用户，现在会多这一次调用。
- **Token 统计**：标题请求独立于主请求，不计入主回复的 usage/上下文统计（沿用旧本地标题行为）。
- **失败模式**：当前模型若被服务端强制思考、仅输出思考/工具、或路由不接受 `max_tokens=32`/`temperature`，标题请求会失败或正文为空
  → 静默保留 derived 标题，下一轮不再重试。第三方 Anthropic 若为“强制 adaptive thinking”的 Claude 模型，同样可能只有思考没有正文。
- **超时**：`runCatching` 只兜异常，不额外加超时（与旧实现一致）；底层流有连接/读超时，标题协程不阻塞输入与收尾。
- **协议判断**：标题通道取 `ChatViewModel.apiStyle`（与主请求同一解析结果）；`baseUrl` 用 `stored.baseUrl.ifBlank { providerKind.defaultBaseUrl }`，
  与 `resolveTurnToolPolicy` 的解析一致。若用户在一轮进行中切了 profile/模型，标题可能用新设置；护栏与旧实现相同，未加额外快照。
- **wire 模型归一**：`model = settings.model.copy(id = effectiveModelId(baseUrl, settings.model.id))`，避免官方端点上把别名原样发给 API；
  与主请求 `TurnToolPolicy.wireModelId` 保持一致。

## 6. 测试与验证

- Rust：`cargo test --offline -p chat-runtime conversation_title`（11 passed）。
  - `conversation_title_plan_tests.rs`：`generation_is_available_on_every_route_and_skips_ineligible_turns_and_attempts`
    钉住 `officialDeepSeekEndpoint=true`、`apiStyle="ANTHROPIC"` 及两者叠加均 `generate`；旧 `request` 门语义不变。
- Kotlin（待 lead 统一 Gradle/JVM）：
  - `app/src/test/java/com/simplechat/app/data/ConversationTitlePlanTest.kt`：官方/Anthropic → GENERATE；流式/单次/无 assistant/多 user 仍 SKIP；自定义标题 MARK；素材边界；旧 request 门兼容。
  - `app/src/test/java/com/simplechat/app/ui/chat/TitleRequestTest.kt`：协议映射（三枚举）、OpenAI 最小 system+user、Anthropic 官方/第三方最小请求
    （`title=null`、无工具、thinking 状态、`max_tokens=32`、`temperature=0.3`）、两种流编码的文本收集。
  - 现有 `AnthropicRequestBuilderTest` 的 `requestTitle=true` DTO/装配用例保留（只测构造器兼容，不再有生产调用）。
- 待编译/运行项：Android Kotlin 编译 + 上述 JVM 测试；JVM 测试需要 Gradle 的 `hostBridge` 重新 `cargo build -p chat-core-ffi`（Rust 已改，Gradle 测试任务会自动构建）。

## 7. 修改文件（task-28）

- `crates/chat-runtime/src/conversation_title_plan.rs`：模块注释；`PlanInput` 移除官方/apiStyle 字段；`generation_plan` 去掉路由 SKIP。
- `crates/chat-runtime/src/conversation_title_plan_tests.rs`：路由断言改为 GENERATE，其余护栏断言保留。
- `app/src/main/java/com/simplechat/app/data/ConversationTitle.kt`：`shouldRequestServerTitle` / `planTitleGeneration` 的 KDoc 改为兼容/全路由语义（签名不变）。
- `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModelPartsRequest.kt`：删除 `shouldRequestTitleImpl`、`titleModelImpl`；Anthropic 主请求 `requestTitle=false`；
  重写 `maybeGenerateTitleImpl`（当前模型 + 协议分支）并新增 4 个纯 helper。
- `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModelPartsStreamAttempt.kt`：两处主请求移除内联 title（OpenAI `requestTitle` 传参与 `optionalFieldsSent` 的 title 项；Anthropic `prepared.title` 项）。
- `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModelPartsStreamFinalize.kt`：兼容标题落库保留但不再写 `serverTitleRequestedFor`；本地标题注释更新。
- `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModel.kt`：删除 `serverTitleRequestedFor`；`apiStyle` 注释去掉“服务端标题”。
- `app/src/test/java/com/simplechat/app/data/ConversationTitlePlanTest.kt`、`app/src/test/java/com/simplechat/app/ui/chat/TitleRequestTest.kt`（新增）。
- `docs/TITLE-GENERATION.md`（本文件）。
- 未改 `net/ChatApi.kt`、`AnthropicRequestBuilder.kt`、`RootScreen/settings/ChatScreen/RevealScaffold/strings` 与任何工具/备份/上下文文件。
