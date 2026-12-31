# 错误分类 / 降级重试 / 请求预算 / Pricing（P1-2 + P2-6）

> 状态：Rust 规则、FFI 导出与单测已完成（2026-12-31）；Kotlin 薄适配与 JVM 测试已改好，**绑定尚未重生成、Gradle/JVM 尚未运行**（按本轮分工由 lead 统一执行）。见 §6。

## 1. 结论与归属

| 能力 | Rust 规则（唯一来源） | FFI（`chat-core-ffi/src/net_policy.rs`） | Kotlin 薄适配 |
| --- | --- | --- | --- |
| HTTP 状态码 → 类别 | `chat-core::error_rules::http_status_category` | `net_http_status_category` → `netHttpStatusCategory` | `net/NetworkErrors.kt::httpStatusRes`（类别 → `R.string`） |
| 服务商原文关键词 → 类别 | `error_rules::provider_hint`（关键词表 + 优先级） | `net_provider_hint` → `netProviderHint` | `NetworkErrors.kt::providerHintRes`（类别 → `R.string`） |
| 4xx 降级重试判定 | `error_rules::can_retry_without_attachments_and_tools` | `net_can_retry_without_attachments_and_tools` → `netCanRetryWithoutAttachmentsAndTools` | `NetworkErrors.kt::canRetryWithoutAttachmentsAndTools`（调用点不变） |
| 空消息拒绝 | `error_rules::is_empty_messages_rejection` | `net_is_empty_messages_rejection` | `NetworkErrors.kt::isEmptyMessagesRejection` |
| 明文拒绝消息判定 | `error_rules::is_cleartext_refusal` | `net_is_cleartext_refusal` | `NetworkErrors.kt::isCleartextRefusal`（异常 → kind 仍在宿主） |
| 旧版英文网络原文识别 | `error_rules::is_raw_network_error` | `net_is_raw_network_error` | `NetworkErrors.kt::isRawNetworkError` |
| 300 单元截断 | `error_rules::abbreviate_provider_message` | `net_abbreviate_provider_message` | `NetworkErrors.kt::abbreviateProviderMessage` |
| 提示合并/去重 | `error_rules::compose_provider_error_text` | `net_compose_provider_error_text` | `NetworkErrors.kt::composeProviderErrorText` |
| `httpErrorText` 分支选择 | `error_rules::http_error_plan`（JSON 计划） | `net_http_error_plan` | `NetworkErrors.kt::httpErrorText`（只取资源 + 渲染） |
| `serverErrorText` 分支选择 | `error_rules::server_error_plan`（JSON 计划） | `net_server_error_plan` | `NetworkErrors.kt::serverErrorText`（只取资源 + 渲染） |
| 压缩摘要请求失败分类 + 输入上限（P1-2 残余） | `error_rules::compaction_failure`（复用状态类别/provider 提示表 + 两个旧正则） | `net_compaction_failure_plan` → `netCompactionFailurePlan` | `ui/chat/CompactionResponse.kt::compactionFailure`（计划 → `CompactionRequestFailure`） |
| 发送前 token 估算（OpenAI / Anthropic） | `chat-core::request_budget` | `request_budget_estimate` / `request_budget_estimate_anthropic` | `net/RequestBudget.kt::estimatedInputTokens` + `contentTokens`（只组 wire JSON） |
| 预算校验 | `request_budget::verdict` | `request_budget_verdict` | `RequestBudget.kt::validateRequestBudget`（抛 `AppTextException`） |
| 费用估算 | `chat-core::pricing::cost` | `pricing_cost` → `pricingCost` | `data/Pricing.kt::cost`（`format` 留 Kotlin） |

**明确留在宿主（不是遗漏）**

- 异常类型 → kind：`UnknownHostException` / `SocketTimeoutException` / `InterruptedIOException` / `SSLException` / `IOException` 是 JVM 事实，`networkFailureRes` 与 `needsLargeRequestHint` 留在 `NetworkErrors.kt`；`IOException` 内再按 Rust 的 `isCleartextRefusal` 区分明文拒绝。iOS 用自身异常类型映射到同一组资源语义。
- 资源文案/资源 ID 表：类别码（camelCase 字符串）→ `R.string.*` 只在 Kotlin；Rust 不知道任何资源 ID 或本地化文本。
- 计划渲染：用当前语言文案填模板，以及「原文与**本地化后的**提示完全相同就不重复」这一步比较（见 §2.6）。
- `Pricing.format`（金额展示）、`AppTextException`、HTTP/SSE 传输与重试调度。

## 2. 错误分类与重试策略（P1-2）

源码：`crates/chat-core/src/error_rules.rs`（15 项单测）；FFI：`crates/chat-core-ffi/src/net_policy.rs`。

### 2.1 HTTP 状态码 → 类别

| 状态码 | 类别码 | Kotlin 资源（`httpStatusRes`） |
| --- | --- | --- |
| 400, 422 | `badRequest` | `error_http_bad_request` |
| 408 | `timeout` | `error_network_timeout` |
| 415 | `unsupportedFile` | `service_file_format` |
| 410 | `fileExpired` | `service_file_expired` |
| 401 | `unauthorized` | `error_http_unauthorized` |
| 402 | `paymentRequired` | `error_http_payment_required` |
| 403 | `forbidden` | `error_http_forbidden` |
| 404 | `notFound` | `error_http_not_found` |
| 413 | `tooLarge` | `error_http_too_large` |
| 429 | `rateLimited` | `error_http_rate_limited` |
| 500–599（含 529） | `serverBusy` | `error_server_busy` |
| 其它（418/499/600/…） | `None` | `null`（交给服务端原文或 `error_http_status` 兜底） |

### 2.2 服务商原文关键词 → 类别

顺序即优先级（先命中先返回），匹配前做 Kotlin `trim()` + 小写；子串匹配。关键词常量完整保留在 `error_rules.rs`（与旧 `NetworkErrors.kt` 逐项一致）。

| 优先级 | 条件（摘要） | 类别码 | Kotlin 资源（`providerHintRes`） |
| --- | --- | --- | --- |
| 1 | 任一 `content exists risk` / `content risk detected` / `content moderation rejected` | `contentRisk` | `error_provider_content_risk` |
| 2 | 同时含 `deepseek-v4-pro`、`unavailable` 与 `deepseek_web_search`/`deepseek_read_url`/`title generation` 之一 | `deepseekFlashFeature` | `error_deepseek_flash_feature` |
| 3 | 含 `file` 且含 `not found`/`expired`/`does not exist` | `fileExpired` | `service_file_expired` |
| 4 | 任一 `unsupported file` / `password-protected` / `failed to parse` / `file format` | `fileFormat` | `service_file_format` |
| 5 | 含 `purpose` | `badRequest` | `error_http_bad_request` |
| 6 | 无效 API Key 关键词表（`invalid api key`、`invalid_api_key`、`invalid api-key`、`incorrect api key`、`api key is invalid`、`api key is not valid`、`api_key_invalid`、`invalid key`、`key is invalid`） | `unauthorized` | `error_http_unauthorized` |
| 7 | 鉴权关键词表（`authentication fails`、`authentication failed`、`invalid api key`、`invalid_api_key`、`invalid api-key`、`incorrect api key`、`api key is invalid`、`unauthorized`） | `providerAuth` | `error_provider_auth` |
| 8 | `no available channel` / `no channel available` / `no channels available` / `channel not available` | `noChannel` | `error_provider_no_channel` |
| 9 | `model not found` / `model_not_found` / `does not exist` / `unknown model` / `no such model` | `modelNotFound` | `error_provider_model_not_found` |
| 10 | 明确额度词（`insufficient_quota`、`insufficient quota`、`quota exceeded`、`exceeded your quota`、`exceeded your current quota`、`quota has been exceeded`、`余额不足`、`额度不足`），或 `balance` + 不足语境（`insufficient`/`not enough`/`low balance`/`balance is low`/`balance low`/`depleted`/`exhausted`/`negative`/`不足`/`欠费`） | `quota` | `error_provider_quota` |
| 11 | `rate limit` / `rate_limit` / `too many requests` | `rateLimit` | `error_provider_rate_limit` |
| 12 | `request body too large` / `request entity too large` / `payload too large` / `request_too_large` / `request too large` / `request size exceeds` | `tooLarge` | `error_http_too_large` |
| 13 | 上下文关键词表（`context length`、`context_length`、`maximum context`、`context window`、`too many tokens`、`prompt is too long`、`prompt too long`、`input is too long`、`input too long`、`input token limit`、`max model len`、`上下文长度`、`上下文超`、`输入过长`） | `contextLength` | `error_provider_context_length` |
| 14 | 小写后含 `messages: at least one message is required` | `emptyMessages` | `error_provider_empty_messages` |
| 15 | 含 `invalid_request_error` | `badRequest` | `error_http_bad_request` |
| — | 其余/空白 | `None` | `null` |

说明：`balance` 单独出现不算欠费（`Please write a poem about balance` → `None`）；`balance` + 不足语境才算。`file` 单独出现不算文件过期（`The file is ready to download` → `None`）。DeepSeek 功能不可用必须同时满足三要素。`trim()` 使用 Kotlin `Char.isWhitespace()` 集合（含 NBSP，不含 U+0085），并有单测锁定。

### 2.3 异常 → kind（宿主）

| 异常 | `networkFailureRes` |
| --- | --- |
| `UnknownHostException` | `error_network_offline` |
| `SocketTimeoutException` / `InterruptedIOException` | `error_network_timeout` |
| `SSLException` | `error_network_insecure` |
| 其它 `IOException` 且 Rust `isCleartextRefusal(message)` | `error_network_cleartext` |
| 其它 `IOException`（如 `stream was reset: INTERNAL_ERROR`） | `error_network_interrupted` |
| 其它 `Throwable` | `error_network` |

`isCleartextRefusal(message)`：小写后同时包含 `cleartext` 与 `not permitted`（不 trim），`null` → false。
`needsLargeRequestHint(error, largeRequestBeforeResponse)`：`largeRequestBeforeResponse && error is IOException && error !is UnknownHostException && error !is SSLException && error !is ConnectException`；命中时 `networkText` 选择 `error_large_stream_before_reply`（已收响应头）/`error_large_send_before_reply`。这是 JVM 异常分类，留宿主。

### 2.4 降级重试（去附件/去工具再试）

`canRetryWithoutAttachmentsAndTools(code, serverMessage)`（Rust）：

1. `code` 必须存在且在 `400..=499`，且不是 `401` / `403` / `408` / `429`；
2. `serverMessage` 小写后必须非空白；
3. 若含任一「致命」关键词则 **false**：鉴权表、无效 Key 表、额度表（仅 `QUOTA_KEYWORDS`）、上下文表、模型缺失表；
4. 否则 true 当且仅当：含任一可选功能关键词（内容风险三条、`deepseek_web_search`、`deepseek_read_url`、`server-side tool calls`、`tool calls are unavailable`、`tool is not supported`、`unsupported tool`、`file_id`、`files api`、`unsupported image`、`images are not supported`、`file format`、`unsupported file`、`payload too large`、`request body too large`、`request_too_large`），**或** `code == 413` 且含任一 payload 关键词（`request body too large`、`request entity too large`、`payload too large`、`request_too_large`、`request too large`、`request size exceeds`）。

矩阵（Rust 单测 + FFI 单测 + Kotlin 契约测试三处表驱动）：

| 输入 | 结果 |
| --- | --- |
| `400` / `422` + `Content Exists Risk`、`deepseek_web_search …`、`unsupported tool` 等 | true |
| `413` + payload 关键词（或可选功能关键词） | true |
| `499` + `unsupported tool` | true（在 4xx 内且未排除） |
| `400` + `unknown model` / `context length` / `insufficient quota` / `Authentication Fails` / `invalid api key`（即便同时带可选功能词） | false |
| `401` / `403` / `408` / `429` / `500` / `503` / `399` / `600` / `null` | false |
| `413` + 不含 payload 词的普通文本 | false |
| `400` + `null` / `""` / `"   "` | false |

调用点：`ChatViewModelPartsStreamAttempt.sendError` 仍是
`if (optionalFieldsSent && canRetryWithoutAttachmentsAndTools(event.code, event.rawMessage ?: event.message)) canDegrade = true`；
`canRetryWithoutAttachmentsAndTools` 现在是 FFI 薄适配，判定本身在 Rust。**未改**该文件（也避免与 P1-1 对 `publicPage` 的小改冲突）。

> 不在 P1-2 范围：`SseClient` 的 `retryable = code == 429 || code >= 500`、`AnthropicApi.isRetryableStatus(code)`（429/500/502/503/504/529）与「首字前自动重发」编排仍在传输层；它们决定是否重发 HTTP 请求，不是这里的「去附件/去工具降级」。如后续要跨端一致，可再把这两张小表下沉。

### 2.5 其它纯判定

- `isEmptyMessagesRejection(message)`：小写后是否包含 `messages: at least one message is required`（**不 trim**；前缀/后缀不影响）。AnthropicApi 的日志判定使用。
- `isRawNetworkError(text)`：Kotlin `trim()` + 小写后是否包含任一「确定出自 OkHttp/socket/TLS」片段（`software caused connection abort`、`stream was reset`、`connection reset`、`connection abort`、`broken pipe`、`unexpected end of stream`、`failed to connect`、`connection refused`、`connection timed out`、`read timed out`、`connect timed out`、`timeout`、`sslhandshake`、`certificate`、`unknownhost`、`unable to resolve host`、`eofexception`）。`null`/空/普通文案（服务商报错、`Please write a poem about balance`、`这张图片不支持`）为 false。
- `isCleartextRefusal` 见 §2.3。

### 2.6 错误文案计划与渲染

`httpErrorPlan(code, serverMessage, largeRequest)` 与 `serverErrorPlan(serverMessage)` 返回 JSON 计划；字段：

| 字段 | 含义 |
| --- | --- |
| `kind` | `unauthorized` / `parameterDetail` / `providerHint` / `statusOrRaw` / `largeRequest`（`serverErrorPlan` 另有 `network` / `raw`；`unauthorized`、`providerHint` 共用） |
| `code` | HTTP 状态码；`serverErrorPlan` 固定 `0` |
| `status` | HTTP 状态类别码（可选）；`providerHint` 分支不含 `badRequest`（对应旧 `takeUnless { it == error_http_bad_request }`） |
| `provider` | 服务商类别码（可选） |
| `raw` | `serverMessage` 经 Kotlin `trim()` 后的非空原文（完整、未截断） |
| `rawAbbreviated` | `raw` 的显示形态：超过 300 UTF-16 单元时按 §2.6.1 截断；只要有 `raw` 就有该字段 |

`httpErrorPlan` 决策顺序（与旧 `httpErrorText` 逐分支一致）：

1. `code == 401 || provider == unauthorized` → `unauthorized`（无 `raw`/`status`/`provider`）。
2. `provider == None`：
   - `code ∈ {400, 422}` 且 `raw` 非空 → `parameterDetail`（`raw` + `rawAbbreviated`）；
   - 否则 `status = http_status_category(code)`；`largeRequest && code ∈ 500..=599` → `largeRequest`，否则 `statusOrRaw`（都带 `status`；`raw` 可选）。
3. `provider != None`：`status = http_status_category(code)` 且排除 `badRequest` → `providerHint`（`provider` + `raw`/`rawAbbreviated`，`status` 可选）。

`serverErrorPlan` 决策：

- `trim()` 后为空 → `network`（`{"kind":"network","code":0}`）；Kotlin 显示 `error_network`；
- 无 `provider` → `raw`（`raw` 完整返回，Kotlin 原样输出）；
- `provider == unauthorized` → `unauthorized`（Kotlin 显示 `error_http_unauthorized`）；
- 其它 `provider` → `providerHint`（无 `status`；Kotlin 显示「服务商提示 + （原文：截断后原文）」）。

Kotlin 渲染（`NetworkErrors.kt`，资源依赖留宿主）：

| `kind` | 渲染 |
| --- | --- |
| `unauthorized` | `Res.get(error_http_unauthorized)` |
| `parameterDetail` | `Res.get(error_parameter_detail, code, rawAbbreviated) + " " + Res.get(error_http_bad_request)` |
| `providerHint` | `statusHint` = `status` 的资源文本（可空）；`providerHint` = `provider` 的资源文本；`rawDetail` = 仅当 `raw != statusHint && raw != providerHint` 时 `Res.get(error_provider_raw, rawAbbreviated)`；再调 Rust `composeProviderErrorText(statusHint, providerHint, rawDetail, error_provider_separator)` |
| `largeRequest` | `inner` = `status` 文本 ?: `raw` ?: `Res.get(error_http_status, code)`；`Res.get(error_large_request_interrupted, inner)` |
| `statusOrRaw` | `status` 文本 ?: `raw` ?: `Res.get(error_http_status, code)` |
| `network` | `Res.get(error_network)` |
| `raw` | `raw` 原文（`orEmpty()`） |

**为什么原文去重比较在 Kotlin**：旧规则是比较 `serverMessage` 与 `Res.get(statusRes)` / `Res.get(providerRes)` 的**本地化文本**是否逐字相同；Rust 拿不到当前语言文案。因此计划同时给出完整 `raw`（用于比较）与 `rawAbbreviated`（用于展示），Kotlin 只做这一次比较和模板填充。测试中锁定了两种情况：`status` 与 `provider` 文案相同（如 410 + `File does not exist`）时只保留一次后再接原文。

#### 2.6.1 截断与合并

- `abbreviateProviderMessage(message)`：UTF-16 单元数 `<= 300` 原样返回；否则取前 300 单元，若第 300 单元是高代理位则回退到 299（不拆代理对），再对其做 Kotlin `trimEnd()`，末尾加 `…`。例：299 个 `a` + `😀` → 299 个 `a` + `…`；299 个 `a` + NBSP + `b` → 299 个 `a` + `…`；299 个 `a` + U+0085 + `b` → 保留 U+0085 再 `…`。
- `composeProviderErrorText(statusHint, providerHint, rawDetail, separator)`：`statusHint`（若非空白）与 `providerHint`（若非空白）按序去重后用 `separator` 连接，再**直接**追加 `rawDetail`（不再加分隔符）。`providerHint` 可为空白（被丢弃）；`rawDetail` 可空。

### 2.7 压缩摘要请求的失败分类（P1-2 残余，`CompactionResponse.kt`）

源码：`chat-core::error_rules::compaction_failure`（`CompactionFailureKind` / `CompactionFailurePlan` + 两个旧上限正则）；FFI `net_compaction_failure_plan` → `netCompactionFailurePlan`；Kotlin `CompactionResponse.kt::compactionFailure` 只把 JSON 计划 `{kind, inputLimit?}` 映射回 `CompactionRequestFailure(kind, event, inputLimit)`。

输入：`code: Int?`、`raw = rawMessage ?: message`（与旧实现一致，优先 rawMessage）、`retryable`。分类顺序与旧 Kotlin `when` 完全一致，**复用** `http_status_category` 与 `provider_hint`，不复制码表/关键词表：

| 顺序 | 条件（等价于旧 Kotlin） | kind |
| --- | --- | --- |
| 1 | `code` 类别 ∈ {unauthorized, paymentRequired, forbidden, notFound}（= 401/402/403/404），或 provider 提示 ∈ {providerAuth, quota, modelNotFound, noChannel} | `PERMANENT` |
| 2 | provider 提示 ∈ {contextLength, tooLarge}，或 `code` 类别 = tooLarge（= 413） | `INPUT_LIMIT` |
| 3 | `retryable`，或 `code` 类别 ∈ {rateLimited, serverBusy}（= 429/500–599），或 provider 提示 = rateLimit，或原文含 `overloaded`（大小写不敏感、不 trim） | `TRANSIENT` |
| 4 | 其它（400/408/418/600/未知…） | `PERMANENT` |

**保留的旧行为（单测锁定）**：

- provider 提示 `unauthorized`（invalid api key 文案）**不在** PERMANENT 提示集合；非 401–404 的状态 + `retryable=true` 时落 TRANSIENT（如 400 + `invalid api key` + retryable → TRANSIENT；`retryable=false` → PERMANENT）；429/500 状态本身即 TRANSIENT（即使文案是 invalid api key）。
- 401–404 状态或四类 PERMANENT 提示优先于 `retryable`/上限提示/`overloaded`；`contextLength`/`tooLarge` 提示或 413 优先于 429/5xx/`retryable`。
- `retryable=true` 可使普通 4xx（401/403/408/429 之外）与 400 + 普通文案归为 TRANSIENT；是否重发仍由调用方按 status/retryable 决定。

**输入上限提取**（仅 `kind == INPUT_LIMIT`；非 INPUT_LIMIT 一律无 `inputLimit`，即使原文含数字）：

- 两个旧正则按序、**各只取第一个匹配**，去掉千分位逗号后解析 `i32`（溢出即 `None`），返回第一个 `> 0` 的值：
  1. `(?:max(?:imum)?(?: context)?(?: length)?(?: is)?|limit(?: is)?)[: =]*([0-9][0-9,]*)\s*tokens`（`\s` = Java ASCII 空白 `[ \t\n\x0B\f\r]`）；
  2. `([0-9][0-9,]*)\s*(?:token)?\s*maximum`。
- 大小写不敏感（Unicode 折叠，如 `tokenſ` 匹配 `tokens`）；`max 0 tokens` / 溢出会跳过并尝试第二个正则；同一正则的后续匹配不再尝试；`8192 tokens maximum`（复数 + maximum）不匹配旧式 2；`max tokens 4096` 不匹配；前导零/逗号按旧 `replace(",", "")`/`toIntOrNull`；`max\n4096 tokens` 不匹配（`[: =]*` 不含换行）。
- 例子：`user input too long, 32942 tokens exceeds max 32768 tokens` → 32768；`maximum context length is 32,768 tokens` → 32768；`context length exceeded` → 无上限；`payload too large` + 413 → 无上限；`max 8192 tokens; 32768 token maximum` → 8192；`max 0 tokens; 4096 token maximum` → 4096；`max 99999999999 tokens; 4096 token maximum` → 4096；`0 token maximum; 4096 token maximum` → 无上限。

**仍留宿主（压缩编排/流收集边界，不属本次残余清单）**：`collectCompactionSummary` 消费 `Flow<StreamEvent>`、缓冲与 `maxChars` 上限（超限 → TRUNCATED + `client_character_limit`）、结束原因 → TRUNCATED/TRANSIENT/PERMANENT/EMPTY（`stop`/`end_turn`/`stop_sequence` 完成；`length`/`max_tokens` 截断；其它非空原因 PERMANENT；未完成 TRANSIENT；trim 后空 EMPTY）、`Done` 的 `onFinish("done")` 与日志回调。`CompactionRequestFailure(kind, event, inputLimit)` 与 `CompactionBatchSession.fail(kind.name, inputLimit)` 接口不变；`inputLimit` 仅来自 Rust 计划。

## 3. 请求预算（P1-2）

源码：`crates/chat-core/src/request_budget.rs`（12 项单测）；FFI 4 个导出；Kotlin `net/RequestBudget.kt`。

### 3.1 估算

- `estimatedInputTokens(messages)`：每条消息 `8 + contentTokens(content) + Σ contentTokens(toolCall) + (reasoningContent?.let(TokenEstimate::of) ?: 0)`。每项**分别取整**（工具调用逐条、reasoning 单独），与旧 Kotlin `sumOf` 一致。
- `estimatedInputTokens(AnthropicRequest)`：`TokenEstimate.of(system) + Σ (8 + contentTokens(message.content))`；Anthropic 消息不计 `toolCalls`/reasoning。
- `contentTokens(content)`：
  - 字符串/数字/布尔/`null` 原语 → 按其 Kotlin `JsonPrimitive.content` 文本做 `TokenEstimate.of`（`null` → 文本 `"null"`）；
  - 数组 → 逐项求和；
  - 对象且 `type` 为字符串 `"image"` 或 `"image_url"` → 固定 `1024`（base64 不算文本 token）；
  - 其它对象 → 递归累加除 `type`、`signature` 外的所有值（每层都排除）。
- 取整规则：`TokenEstimate.of(text)`（`chat_core::estimate_tokens`：按 UTF-16 权重，`round(weight / 12)`，权重 > 0 至少 1 token）。

Kotlin `contentTokens(JsonElement)` 通过 `content.toString()` 传入单个 JSON 元素；`JsonObject`/`JsonArray`/`JsonLiteral` 的 `toString()` 都是合法 JSON（字符串原语带引号）。

**wire 形状**（Kotlin 负责收集，Rust 忽略多余字段）：

- `requestBudgetEstimate`：`{"messages":[{"content":<JsonElement>,"toolCalls":[<JsonElement>,...]?,"reasoningContent":"..."?}]}`；`role`/`id` 等不参与。
- `requestBudgetEstimateAnthropic`：`{"system":"...","messages":[{"content":<JsonElement>}]}`。
- `requestBudgetContentTokens`：任意单个 JSON 元素。
- 非法 JSON / 缺必要字段 / 字段类型错 → `None`；Kotlin 适配器 `error(...)` 或 `?: error(...)`，**无 fallback**。

### 3.2 校验

`validateRequestBudget(inputTokens, maxTokens, contextWindow, maxOutputTokens = null)` → Rust `verdict`：

1. `contextWindow == null || contextWindow <= 0` → 放行；verdict `{allowed:true, inputTokens}`（`outputTokens`、`contextWindow` 省略）。
2. 否则 `defaultOutput = min(4096, contextWindow / 8, maxOutputTokens ?: Int.MAX_VALUE)`；
   `outputTokens = maxTokens`（当 `maxTokens > 0`）否则 `defaultOutput`。
3. `allowed = inputTokens + outputTokens <= contextWindow`（用 128 位整数/饱和逻辑避免 `Long.MAX_VALUE` 回绕）。

Kotlin 只在 `!allowed` 时抛 `AppTextException(R.string.error_context_budget, inputTokens, outputTokens, contextWindow)`（参数与旧实现逐项相同）；verdict 的 `outputTokens`/`contextWindow` 必非空。校验仍在建连前执行：`SseClient.stream` / `streamResponses`、`AnthropicApi.streamMessage` 均先调 `validateRequestBudget`，超限不打开连接（`RequestBudgetTest` 原两项拦截器测试保留）。

边界表（Rust 单测 + FFI 单测 + Kotlin 契约测试覆盖）：

| 输入 | outputTokens | allowed |
| --- | --- | --- |
| window `5048`, max `1000`, input `4048` | 1000 | true |
| window `5048`, max `1001`, input `4048` | 1001 | false |
| window `5048`, max `null`/`0`/`-7`, input `4048` | 631 | true（4048+631=4679 ≤ 5048） |
| window `5048`, max `null`, input `4418` | 631 | false |
| window `4096`, max `null` | 512 | input 3584 true / 3585 false |
| window `128000`, max `null` | 4096 | input 123904 true / 123905 false |
| window `128000`, maxOutput `2000`, max `null` | 2000 | input 126000 true / 126001 false |
| window `1000`, maxOutput `-5`, max `null` | -5（旧 `min()` 语义） | input 1005 true / 1006 false |
| window `7`, max `null` | 0（`7/8` 截断） | input 7 true / 8 false |
| window `1000`, max `1_000_000`, input `0` | 1_000_000 | false |
| window `null` / `0` / `-5`，任意 input（含 `Long.MAX_VALUE`） | 省略 | true |
| window `128000`, input `Long.MAX_VALUE` | 4096 | false（不回绕） |
| window `128000`, max `Int.MAX_VALUE`, input `Int.MAX_VALUE` | `Int.MAX_VALUE` | false |
| window `100`, input `-100` | 12 | true |

## 4. Pricing（P2-6）

源码：`crates/chat-core/src/pricing.rs`（7 项单测）；FFI `pricingCost`；Kotlin `data/Pricing.kt` 只保留 `cost` 薄适配与 `format`。

- 单价（每百万 token，CNY）：缓存命中输入 `0.50`、未命中输入 `2.00`、输出 `8.00`（常量在 Rust）。
- `cost(promptTokens, completionTokens, cacheHitTokens)`：
  - `prompt = max(promptTokens, 0)`；`hit = clamp(cacheHitTokens ?: 0, 0, prompt)`；`miss = prompt - hit`；
  - `completion = max(completionTokens, 0)`；
  - `hit / 1e6 * 0.50 + miss / 1e6 * 2.00 + completion / 1e6 * 8.00`（运算顺序与旧 Kotlin 一致，结果逐位一致）。
- `cacheHitTokens == null` → 全部输入按未命中价（估高，不假装知道命中）。
- 极小值保持正数（不在 Rust 侧格式化/取整）；`Pricing.format` 仍是平台展示（`< 0.01` 且 `> 0` 用四位小数，否则两位）。

## 5. FFI 导出与 Kotlin 适配

`crates/chat-core-ffi/src/net_policy.rs`（`lib.rs` 仅新增 `pub mod net_policy;` 一行）。P1-2/P2-6 主体新增 **15 个顶层函数、无新增记录/枚举/对象/错误类型**；P1-2 残余再新增 **1 个顶层函数** `net_compaction_failure_plan`（仍无新类型）；该文件还承载 P2-5 的 4 个 `search*` 导出。`bindings/` 尚未重新生成（按分工由 lead 统一执行 `bash scripts/gen-bindings.sh`）。

| Rust 导出（`#[uniffi::export]`） | 生成的 Kotlin（`com.simplechat.core`） | 参数 → 返回 |
| --- | --- | --- |
| `net_http_status_category` | `netHttpStatusCategory` | `(code: Int) -> String?` |
| `net_provider_hint` | `netProviderHint` | `(serverMessage: String?) -> String?` |
| `net_can_retry_without_attachments_and_tools` | `netCanRetryWithoutAttachmentsAndTools` | `(code: Int?, serverMessage: String?) -> Boolean` |
| `net_is_empty_messages_rejection` | `netIsEmptyMessagesRejection` | `(message: String?) -> Boolean` |
| `net_is_raw_network_error` | `netIsRawNetworkError` | `(text: String?) -> Boolean` |
| `net_is_cleartext_refusal` | `netIsCleartextRefusal` | `(message: String?) -> Boolean` |
| `net_abbreviate_provider_message` | `netAbbreviateProviderMessage` | `(message: String) -> String` |
| `net_compose_provider_error_text` | `netComposeProviderErrorText` | `(statusHint: String?, providerHint: String, rawDetail: String?, separator: String) -> String` |
| `net_http_error_plan` | `netHttpErrorPlan` | `(code: Int, serverMessage: String?, largeRequest: Boolean) -> String` |
| `net_server_error_plan` | `netServerErrorPlan` | `(serverMessage: String?) -> String` |
| `net_compaction_failure_plan`（P1-2 残余） | `netCompactionFailurePlan` | `(code: Int?, serverMessage: String?, retryable: Boolean) -> String`（JSON `{kind, inputLimit?}`） |
| `request_budget_estimate` | `requestBudgetEstimate` | `(payloadJson: String) -> Long?` |
| `request_budget_estimate_anthropic` | `requestBudgetEstimateAnthropic` | `(payloadJson: String) -> Long?` |
| `request_budget_content_tokens` | `requestBudgetContentTokens` | `(contentJson: String) -> Long?` |
| `request_budget_verdict` | `requestBudgetVerdict` | `(inputTokens: Long, maxTokens: Int?, contextWindow: Int?, maxOutputTokens: Int?) -> String` |
| `pricing_cost` | `pricingCost` | `(promptTokens: Int, completionTokens: Int, cacheHitTokens: Int?) -> Double` |

Kotlin 调用方均按位置传参（不依赖生成参数名）；新增 `import com.simplechat.core.*` 的函数在绑定重生成后才可解析。

改动文件：

- Rust 新增：`crates/chat-core/src/error_rules.rs`、`request_budget.rs`、`pricing.rs`；`crates/chat-core-ffi/src/net_policy.rs`。
- Rust 修改：`crates/chat-core/src/lib.rs`（+3 `pub mod`）、`crates/chat-core-ffi/src/lib.rs`（仅 `+ pub mod net_policy;`，该文件同时含其他代理的 `import_policy`/`turn_policy` 行）。
- Kotlin 修改：`app/src/main/java/com/simplechat/app/net/NetworkErrors.kt`、`net/RequestBudget.kt`、`data/Pricing.kt`。
- 测试修改/新增：`app/src/test/java/com/simplechat/app/net/NetworkErrorsTest.kt`（29 → 35 项）、`net/RequestBudgetTest.kt`（5 → 9 项）、新增 `data/PricingTest.kt`（8 项）。
- 文档：本文件（新增）。未改 `docs/SHARED-RULES.md`、`ARCHITECTURE.md`、`scripts/shared-rule-ownership.tsv` 等共享文件（由 lead 汇总）。

**P1-2 残余（`CompactionResponse.kt`）改动**：

- Rust：`crates/chat-core/src/error_rules.rs`（+`CompactionFailureKind`/`CompactionFailurePlan`/`compaction_failure`/`compaction_failure_plan_json`/上限提取 + 5 项单测）；`crates/chat-core-ffi/src/net_policy.rs`（+`net_compaction_failure_plan` + 1 项 FFI 单测）。无新 FFI 文件、无 `lib.rs` 改动。
- Kotlin：`app/src/main/java/com/simplechat/app/ui/chat/CompactionResponse.kt`（仅 `compactionFailure` 改薄适配并移除 `providerHintRes`/`R`/Kotlin 正则；`collectCompactionSummary` 行为不变）。
- 测试：`app/src/test/java/com/simplechat/app/ui/chat/CompactionResponseTest.kt`（原 6 项保留 + 新增 2 项 FFI 契约，表驱动状态/关键词/优先级/上限边界）。
- 文档：本文件 §1/§2.7/§5/§6/§7/§8 更新。

## 6. 验证

已执行（2026-12-31，`D:\Codes\Simple_Chat_R`）：

- `cargo test --offline -p chat-core --lib error_rules` → **15 passed**
- `cargo test --offline -p chat-core --lib request_budget` → **12 passed**
- `cargo test --offline -p chat-core --lib pricing` → **7 passed**
- `cargo test --offline -p chat-core-ffi --lib net_policy` → **4 passed**
- `cargo test --offline -p chat-core --lib` → **133 passed**（原 99 + 新 34）
- `cargo test --offline --workspace` → **707 passed, 0 failed**（`chat-core` 133；`chat-core-ffi` 78 单测 + 8 集成；`chat-runtime` 488；`uniffi-bindgen` 0）
- `python scripts/check_core_boundaries.py` → `CORE_BOUNDARY_CHECKS_PASSED`（无时钟/FS/网络/线程/随机 API；依赖图无网络/JNI/异步运行时）

**未执行（按本轮分工，交由 lead）**：

- `bash scripts/gen-bindings.sh` / `--check`（新增 15 个顶层函数；`bindings/kotlin/com/simplechat/core/chat_core_ffi.kt` 与 `bindings/swift/` 待更新；Kotlin 新 import 在此之前无法编译）。
- Gradle：`:android-app:compileDebugKotlin`、`:android-app:testDebugUnitTest --tests "com.simplechat.app.net.*" --tests "com.simplechat.app.data.PricingTest"`（以及受影响的 `RemoteModelCatalogTest` / `ContextCompactionTest` / `AnthropicApiTest` / `DeepSeekCompatibilityTest` / `ServiceApiTest` 回归）。
- 设备/模拟器。

Kotlin 测试改动原则：保留原断言语义（原方法不改断言；经薄适配走 FFI），并新增直接断言 FFI 契约的用例：类别码与资源映射、关键词优先级、4xx 重试矩阵与致命词否决、`httpErrorPlan`/`serverErrorPlan` JSON（含长原文/代理对/`largeRequest`/provider 优先级）、估算向量（4048 / 1332 / toolCalls 213 / 逐项取整）、预算边界（0/负/缺失/超大、窗口/最大输出/默认输出/`Int.MAX_VALUE` 溢出）、Pricing 单价/钳制/极小值/与 `pricingCost` 对拍/`format` 展示规则。

**P1-2 残余（`CompactionResponse.kt`）验证（2026-12-31）**：

- `cargo test --offline -p chat-core --lib error_rules` → **20 passed**（原 15 + 新增 5：词汇表、状态/关键词矩阵、上限表、仅 INPUT_LIMIT 提取、JSON 形状）
- `cargo test --offline -p chat-core --lib` → **138 passed**
- `cargo test --offline -p chat-core-ffi --lib net_policy` → **5 passed**（原 4 + 新增 `compaction_failure_plan_wire_contract`）
- `cargo test --offline -p chat-core-ffi --lib` → **87 passed** + 8 集成
- `python scripts/check_core_boundaries.py` → `CORE_BOUNDARY_CHECKS_PASSED`；`python scripts/check_shared_rule_ownership.py` → `SHARED_RULE_OWNERSHIP_CHECKS_PASSED`、`double implementation: 0 warning(s)`（TSV 未改，`CompactionResponse.kt` 仍为 PENDING 直到 lead 重分类；并行 P1-6 正在改 `ShareRenderPlan` 行，故基线告警不属本任务）
- 全工作区 `cargo test --offline --workspace` 在本收尾时点因并行 P1-6 `p13_content::export_formats` 的 2 项失败未全绿（`chat-runtime` 633 passed / 2 failed，均 `export_formats`）；本任务新增/相关测试全部通过，`chat-runtime::text_layout` 不受影响。
- 额外非 Gradle 编译检查：用 Gradle 缓存的 `kotlin-compiler-embeddable 2.4.10` + serialization 插件，对 `CompactionResponse.kt` + 拟定 `netCompactionFailurePlan`/`StreamEvent`/`apiProfileJson` 桩编译并运行适配探针（`P12_COMPACTION_ADAPTER_PROBE_OK`，验证 `{kind, inputLimit}` 解码与 `CompactionRequestFailure` 映射）；新增 2 项 FFI 契约测试抽到临时类对同一桩编译通过。
- **未执行**（交 lead）：`bash scripts/gen-bindings.sh`（新增 1 个顶层函数 `netCompactionFailurePlan`，无新类型/对象/错误）、Gradle/JVM（`CompactionResponseTest`、`ContextCompactionTest`、`CompactionCostTest`、`ChatViewModelPartsCompaction*` 相关）、设备。

## 7. 仍在 Kotlin（剩余边界）与后续

- `NetworkErrors.kt`：异常 → kind（`networkFailureRes`、`needsLargeRequestHint`、`networkText`）、类别 → 资源 ID、计划渲染（模板 + 原文与本地化提示比较）、`Res.get`/日志。
- `RequestBudget.kt`：DTO → wire JSON（`estimatedInputTokens`、`contentTokens`）、verdict 解码、`AppTextException`；`SseClient`/`AnthropicApi` 的调用点与额外附件成本（`outgoingAttachmentBudgetTokensImpl` 已走 `attachmentTokenSummary`）不变。
- `Pricing.kt`：`format` 展示；`ChatModels.usageCost`、`InputPanelsParts2`、`SettingsScreenParts16` 调用点不变。
- 传输层重试矩阵未迁：`AnthropicApi.isRetryableStatus`（429/500/502/503/504/529）与 `SseClient` 的 `code == 429 || code >= 500`、首字前重发编排。
- 压缩摘要流收集（编排边界，留宿主）：`ui/chat/CompactionResponse.kt::collectCompactionSummary` 消费 `Flow<StreamEvent>`、`maxChars` 缓冲上限、结束原因→TRUNCATED/TRANSIENT/PERMANENT/EMPTY、`trim`/空、`Done`/日志回调仍在 Kotlin；错误事件的失败分类与输入上限已走 Rust `error_rules::compaction_failure`（FFI `netCompactionFailurePlan`）。收尾批次后该文件已由 lead 重分类为 `RUST_WRAPPER`（`chat_core::error_rules | netCompactionFailurePlan`），PENDING 基线已收紧到 0/0。
- 共享清单：`scripts/shared-rule-ownership.tsv` 的 `Pricing.kt`、`NetworkErrors.kt`、`RequestBudget.kt` 均由 lead 改为 `RUST_WRAPPER`；当前 361 文件为 RUST_WRAPPER 84 / KEEP_PLATFORM 188 / UI_STATE 89 / PENDING 0，双实现探针 8/8 clear。`ChatViewModelPartsStreamAttempt.kt` 的重试判定经薄适配进入 Rust，但该文件仍是 UI/orchestration（其 `publicPage`→`publicUrl` 改动属 P1-1）。
- 绑定生成后需确认 `check_shared_rule_ownership.py` 对 `RUST_WRAPPER` 的 FFI 名解析（`netHttpErrorPlan` 等已在 `net_policy.rs` 导出）。

## 8. 风险与残余

- **未编译**：Kotlin 适配/测试按拟定导出名编写，尚未经绑定生成与 Gradle 编译；若生成参数名/签名与 §5 有偏差需按实际绑定微调（仅位置传参，风险较低）。
- **大 payload 序列化**：预算估算把待发消息（含 base64 图片的 `content`）序列化成 wire JSON 再交 Rust 解析，相比旧 Kotlin 内存遍历多一次大字符串的编码/解析；图片对象在 Rust 侧固定 1024、不分配其 base64 子串，但整段 JSON 仍会被复制。基线语义不变，后续如成为热点可让 `SseClient` 复用已序列化请求体或改 typed 结构。
- **数字原语**：`contentTokens` 对数字原语按 `serde_json` 规范文本计 token；旧 Kotlin `JsonPrimitive.content` 保留原始字面量（如 `1e3` 与 `1000.0`）。实际 `content` 为文本或图片块，不受影响。
- **Unicode 边界**：`trim`/`isBlank`/`trimEnd` 复刻 Kotlin `Char.isWhitespace()`；`lowercase` 用 Unicode 小写映射（等价于 Kotlin 的 invariant lowercase 的常见路径）。未配对代理项经 UniFFI 转换可能变成 U+FFFD（旧实现保留未配对单元）；正常网络文案不会出现。
- **原文去重比较**：`raw != statusHint && raw != providerHint` 仍在 Kotlin（需本地化文本）；Rust 计划单测锁定 `raw`/`rawAbbreviated` 与分支，Kotlin 侧该 3 行比较未在 JVM 覆盖（依赖 `Res`）。已有 `composeProviderErrorText` 单测覆盖合并/去重规则。
- **异常 → kind**：`UnknownHostException` / `ConnectException` / `SSLException` 的继承关系在个别 OkHttp 版本中有差异（旧实现同款 `when` 顺序，未改语义）。
- **并发编辑**：`crates/chat-core-ffi/src/lib.rs` 同时被 P1-1/P1-3 代理追加 `turn_policy`/`import_policy`；本轮仅加 `net_policy` 一行，已确认三行共存。
- **压缩失败分类的边界**：上限提取保留旧正则语义（各只取首个匹配、复数 `tokens maximum` 不匹配、`max 0 tokens` 跳过、i32 溢出跳过、Java ASCII `\s`、Unicode 大小写折叠）；`overloaded` 用 `to_lowercase().contains("overloaded")`（该词无特殊 Unicode 折叠字符）。未在真实绑定上编译前，Kotlin 侧仅经桩编译+探针验证；`collectCompactionSummary` 未改，结束原因分类仍是宿主编排（见 §7）。
