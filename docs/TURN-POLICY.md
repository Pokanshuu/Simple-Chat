# 回合工具策略与可读 URL 规则（P1-1）

> 范围：`ui/chat/TurnToolPolicy.kt` 的 `resolveTurnToolPolicy` 组合判定，以及
> `net/SearchAugmentation.kt` 的 `publicPage` / `readablePageUrls` / 候选链接收集。
> 迁移后**唯一规则来源**是 Rust `chat_runtime::tool_policy`；Kotlin 只收集输入、调用 FFI、
> 映射回现有 `TurnToolPolicy` / `WebResearchSession`。网络抓取、重试、HTTP、超时与
> 工具循环仍在 Kotlin，不变。

## 1. 归属与文件

| 层 | 文件 | 职责 |
| --- | --- | --- |
| 规则 | `crates/chat-runtime/src/tool_policy.rs` | `resolve_turn_tool_policy`（整轮组合）、`turn_tool_policy_plan`（JSON 入口）、`public_page`、`readable_page_urls`、`web_candidate_urls` |
| 规则测试 | `crates/chat-runtime/src/turn_policy_tests.rs` | 297 条 OkHttp 对拍 URL 表 + 路由/图片/搜索/URL 矩阵（14 项） |
| FFI | `crates/chat-core-ffi/src/turn_policy.rs` | 新独立文件：`TurnToolPolicyPlan` 记录 + 3 个函数；`lib.rs` 仅加 `pub mod turn_policy;` |
| Kotlin 适配 | `ui/chat/TurnToolPolicy.kt` | 构造请求 JSON、`turnToolPolicyPlan`、字段映射；`runtimeState` 仍走既有 `toolPolicyPlan` |
| Kotlin 适配 | `net/SearchAugmentation.kt` | `registerLinks` → `webCandidateUrls`；搜索/抓取 URL → `publicUrl`；网络编排不变 |
| Kotlin 调用点 | `ui/chat/ChatViewModelPartsStreamAttempt.kt:304` | 仅把 `net.publicPage(raw)` 换成 `core.publicUrl(raw)` |
| Kotlin 测试 | `ui/chat/TurnToolPolicyTest.kt`、`net/PublicUrlRulesTest.kt` | 原有 7 项保留 + 新增 FFI/URL/矩阵契约 |

`TurnToolPolicy.kt` 的 `resolvedRoute` 是旧实现的
`route.copy(baseUrl = baseUrl, modelId = wireModelId)`；Rust 不重新序列化整份
`StoredSettings`，而是输出 `baseUrl` / `wireModelId`，由 Kotlin 做同样的机械 `copy`。
其余字段全部来自 `TurnToolPolicyPlan`，Kotlin 不再保留路由/工具准入条件或 fallback。

## 2. FFI 契约

```rust
#[derive(uniffi::Record)]
pub struct TurnToolPolicyPlan {
    pub api_style: String,              // ANTHROPIC / OPENAI / OPENAI_RESPONSES
    pub base_url: String,
    pub wire_model_id: String,
    pub image_intent: String,           // NONE / CAPABILITY / CREATE / EDIT
    pub native_image_adapter: Option<String>, // GEMINI / RESPONSES
    pub image_route_available: bool,
    pub native_gemini_turn: bool,
    pub automatic_search: bool,
    pub image_tool_enabled: bool,
    pub search_route: String,           // UNAVAILABLE / INDEPENDENT / FLASH_NATIVE / FLASH_BRIDGE / RESPONSES_NATIVE / AUTOMATIC
    pub official_deepseek: bool,
    pub official_flash: bool,
    pub flash_extensions: bool,
    pub has_url: bool,
    pub readable_page_urls: Vec<String>, // 最多 6 个，首次出现顺序，规范化后去重
    pub allow_client_session: bool,
}

#[uniffi::export]
pub fn turn_tool_policy_plan(request_json: String) -> Option<TurnToolPolicyPlan>;

#[uniffi::export]
pub fn public_url(raw: String) -> Option<String>;

#[uniffi::export]
pub fn web_candidate_urls(text: String) -> Vec<String>;
```

生成后的 Kotlin 名称：`turnToolPolicyPlan` / `TurnToolPolicyPlan`、`publicUrl`、
`webCandidateUrls`。`publicUrl` 刻意不命名成 `publicPage`：旧 Kotlin helper 已删除，且
`check_shared_rule_ownership.py` 的 `publicPage` 双实现探针要求 `app/src/main` 不再出现该符号；
Rust 规则函数仍叫 `pub fn public_page`。`turnToolPolicyPlan` 对非法 JSON 或未知 `apiStyle`
返回 `None`（Kotlin 适配层 `error("Native turn tool policy returned null")`，与既有
`toolPolicyPlan` 失败方式一致）。

### 2.1 请求 JSON

`TurnPolicyInput`（`serde(default)`；除 `apiStyle` 外全部有旧 Kotlin 默认值）：

```json
{
  "providerId": "DEEPSEEK",
  "baseUrl": "https://api.deepseek.com",
  "modelId": "deepseek-flash",
  "apiStyle": "ANTHROPIC",
  "apiStyleId": "AUTO",
  "imageGenApi": { "enabled": false, "modelId": "", "nativeResponsesEnabled": false },
  "searchApi": { "enabled": false, "reuseChatKey": true, "baseUrl": "", "searchPath": "/v1/tools/search" },
  "chatKeyPresent": true,
  "encryptedKeyPresent": false,
  "question": "……",
  "hasAttachedImages": false,
  "hasPreviousGeneratedImage": false,
  "allowClientTools": true,
  "imageGenerationAllowed": true
}
```

- `modelId` 是 `ConversationSettings.model.id`（可能是旧别名，如 `deepseek-v4.1-flash`）；
  route 的 `modelId` 不参与规则（旧实现同样只用它做 `copy` 的底稿）。
- `chatKeyPresent` = `route.apiKey.isNotBlank()`，`encryptedKeyPresent` =
  `route.searchApi.apiKeyEncrypted.isNotBlank()`；**明文/密文密钥都不跨 FFI**。
- `apiStyle` 是调用点传入的显式协议；`apiStyleId` 是 `StoredSettings.apiStyleId`。
  旧实现里 `nativeImageAdapter` 用的是 `resolvedRoute.resolvedApiStyle`（由
  `apiStyleId` + baseUrl 重新解析），而 `automaticSearch` / `searchRoute` 用显式 `apiStyle`；
  Rust 逐项保持这一区别（见 `turn_policy_tests::native_adapter_uses_route_resolved_style_not_the_explicit_api_style`）。
- 缺省 `allowClientTools` / `imageGenerationAllowed` 为 `true`（旧 `TurnIntentContext` 默认）。

### 2.2 组合规则（逐项对应旧 `resolveTurnToolPolicy`）

1. `provider`：`providerId` 必须是 `DEEPSEEK` / `OPENCODE_GO` / `CUSTOM`，其他值按旧
   `runCatching { valueOf }.getOrDefault(DEEPSEEK)` 回退 `DEEPSEEK`。
2. `baseUrl`：`ifBlank { provider.defaultBaseUrl }`；默认值来自
   `chat_core::model_registry::provider_default_base_url`（单一来源）。
3. `wireModelId = effectiveModelId(baseUrl, modelId)`（仅官方 DeepSeek 端点把旧别名改成
   `deepseek-flash`）。
4. `nativeAdapter = nativeImageAdapter(imageGenApi.nativeResponsesEnabled,
   imageGenApi.enabled, wireModelId, resolvedApiStyle)`（Rust `image_route`）。
5. `imageRouteAvailable = imageGenApi.enabled ? imageGenApi.modelId.isNotBlank() : nativeAdapter != null`。
6. `imageIntent = allowClientTools ? imageGenerationIntent(question,
   hasAttachedImages || hasPreviousGeneratedImage) : NONE`（Rust `image_intent`）。
7. `nativeGeminiTurn = (imageIntent in {CREATE, EDIT}) && !imageGenApi.enabled && nativeAdapter == "GEMINI"`。
8. `automaticSearch = isOfficialOpenAiEndpoint(baseUrl) && usesAutomaticOpenAiSearch(wireModelId, apiStyle)`。
9. `imageToolEnabled = imageRouteAvailable && !nativeGeminiTurn && !automaticSearch &&
   allowClientTools && imageGenerationAllowed`。
10. `hasConfiguredSearchApi = search_api_configured(...)`（复用 `agent_session_plan` 的
    同一判定与 `service_api_endpoint`）；`searchRoute = resolve_search_route(baseUrl,
    wireModelId, apiStyle, imageToolEnabled, hasConfiguredSearchApi)`（Rust `search_route`）。
11. `officialDeepSeek = isOfficialDeepSeekEndpoint(baseUrl)`；`officialFlash =
    official_flash(baseUrl, wireModelId)`；`flashExtensions = officialDeepSeek &&
    wireModelId == "deepseek-flash"`。
12. `hasUrl = HttpLink.containsMatchIn(question)`；`readablePageUrls` 见 §3；
    `allowClientSession = allowClientTools`。

`TurnToolPolicy.runtimeState(webSwitchOn, textOnly)` 没有改变：仍由既有 FFI
`toolPolicyPlan({op:"runtimeState", ...})` 推导，使用本计划的字段，供真实请求、统计、
`WebToolLoop` 共同调用。

## 3. URL 规则

### 3.1 `public_page` / `publicUrl`

与旧 Kotlin `publicPage(raw)` + OkHttp `HttpUrl.toHttpUrlOrNull()` 同口径：

- 长度按 **UTF-16 code unit** 计：`raw.length <= 2048`（非 BMP 字符占 2）；超限拒绝。
- 只接受 `http` / `https`（scheme 大小写不敏感；`https:/x`、`https:x`、`https:///x` 等
  OkHttp 接受的形式也接受）。
- 凭据：`username` / `password` 任一非空即拒绝；空凭据（`https://@example.com`）接受。
- host 判定（先按旧代码 `trimEnd('.')` 后检查）：
  - 必须含 `.`，不能含 `:`；
  - 最后一段必须含 ASCII 小写字母 `a..z`（因此 `a.b.1`、`1.2.3.4`、纯数字 TLD 拒绝）；
  - 拒绝 `.localhost` / `.local` / `.internal` / `.onion` 后缀（含尾点形式）；
  - 拒绝空标签（`example.com..`、`example..com`、`.example.com`）。
- 去掉 fragment 后返回规范化字符串；其余规范化与 OkHttp 对齐：
  scheme/host 小写、IDN → punycode（`例子.测试` → `xn--fsqu00a.xn--0zwm56d`）、
  默认端口删除、尾部根点保留、点段折叠、反斜杠当路径分隔符、
  路径/查询百分号编码（含 `|` 在路径编码为 `%7C`、查询中保留字面量）、
  端口 0 拒绝（OkHttp 有效端口 1..=65535）。
- 兼容处理（`url` crate 与 OkHttp 的已知差异，已由 297 条对拍表锁定）：
  - OkHttp 只在两端裁剪 `space / \t / \n / \r / \x0C`；其他前导 C0/空白（如 `\x0B`、NBSP）
    拒绝；尾部 `\x0C`、`\t`、`\n`、`\r` 被移除，其他尾部 C0 控制保留并百分号编码；
  - scheme/authority 中出现 `\t / \n / \r / \x0C` 拒绝（`url` crate 原本会静默删掉）；
  - 路径/查询内部的 `\t / \n / \r / \x0C` 移除；
  - 路径中的 `|` 补编码为 `%7C`（`url` crate 原本保留字面量、OkHttp 编码）。

> 残余风险：OkHttp 与 `url` crate 的 IDN/WHATWG 实现均可能随版本演进；当前已覆盖
> IDN（ß / 全角 / 中日文）、控制字符、端口、点段、反斜杠、尾点、百分号/查询编码等反例。
> 新发现差异时把用例加入 `turn_policy_tests.rs` 的 `PUBLIC_PAGE_CASES` 并修 `public_page`。

### 3.2 `readable_page_urls`（`TurnToolPolicy.readablePageUrls`）

- 正则 `HttpLink = https?://[^\s<>]+`（Kotlin `IGNORE_CASE` 仅 ASCII、`\s` 仅 ASCII；
  Rust 用 `[hH][tT][tT][pP][sS]?` + 显式 ASCII 空白类，避免 Rust `\s` 把 NBSP 当空白）。
- **先**取前 6 个匹配，**再**逐个 `trimEnd('.', ',', '。', '，', ')', '）')` 并做
  `public_page`；前 6 个全无效时第 7 个不会补位。
- 结果去重（规范化后相同视为相同）并保留首次出现顺序（旧 `.toSet()` 为 `LinkedHashSet`）。
- `hasUrl` 独立由同一正则的 `containsMatchIn` 决定：即使 URL 都不可读或落在第 7 个之后，
  `hasUrl` 仍为 `true`。

### 3.3 `web_candidate_urls`（`SearchAugmentation.registerLinks`）

- 正则 `explicitWebLink = https?://[^\s<>"）)]+`：除空白/`<`/`>` 外还排除 `"`、`)`、`）`；
  因此闭括号不会进入 token。
- 先取前 6 个匹配，再 `trimEnd('.', ',', '。', '，')`（不含括号，因为正则已截断），
  再做 `public_page`；去重保留首次出现顺序，对应旧 `candidates.putIfAbsent`。
- `SearchAugmentation` 搜索结果与 `web_fetch` 参数直接调 `publicUrl(raw)`（对应旧
  `publicPage(field("url"))` / `publicPage(value)`，不做裁剪）。

## 4. 仍留在 Kotlin / 不在本次范围

- `WebResearchSession` 的 HTTP 搜索/抓取、18s 超时、尝试上限、证据材料截断与排序；
- 工具循环/预算/超时/`WebToolLoop` 动态缩权、请求 DTO、SSE/HTTP；
- `SearchConsistency.kt`（P2-5）、`TurnToolPolicy.runtimeState` 的既有 `toolPolicyPlan` 调用；
- 本地化文案、`ToolDefinitions`、用户消息/附件整理等既有平台职责；
- 未改 `ChatViewModelPartsStream.kt` / `RequestOverheadEstimate.kt` / 其他代理的
  `NetworkErrors` / `RequestBudget` / `Pricing` / 导入冲突 / 导航 / iOS 文件。

## 5. 验证

- **Rust 单测**：`cargo test --offline -p chat-runtime --lib tool_policy` → 18 passed
  （原 4 项 runtime/token + 14 项 P1-1）；`-p chat-core-ffi --lib turn_policy` → 1 passed。
- **URL 对拍**：297 条用例由真实 OkHttp 5.5.0（JBR + 缓存 `okhttp-android` classes）跑旧
  `publicPage` 得到期望值，全部与 `public_page` 一致；用例含 scheme/凭据/host 规则/端口/
  IDN/控制字符/fragment/2048-2049 边界。
- **Kotlin 旧规则对拍**：`artifacts/p11-turn-policy/` 下暂存旧 `resolveTurnToolPolicy` 原文
  编译的 Kotlin oracle（子步骤走既有 FFI，`publicPage` 走真实 OkHttp）与 Rust
  `turn_tool_policy_plan` 对比 **6,378 个矩阵用例 × 16 字段 = 102,048 次比较，0 差异**。
- **Kotlin 测试**：`TurnToolPolicyTest` 10 项（原 7 + 新增 FFI 字段/URL/Flash 图片搜索矩阵）、
  `PublicUrlRulesTest` 3 项；**未运行 Gradle**（按分工由 lead 统一重生成绑定后编译执行）。
- **待 lead 完成**：`scripts/gen-bindings.sh` 生成 `turnToolPolicyPlan` / `publicUrl` /
  `webCandidateUrls` / `TurnToolPolicyPlan`；随后 `:android-app:testDebugUnitTest` 定向与全量；
  并更新 `scripts/shared-rule-ownership.tsv` 两行（`TurnToolPolicy.kt`、`SearchAugmentation.kt`
  降基线为 `RUST_WRAPPER`，FFI 列补 `turnToolPolicyPlan` / `publicUrl` / `webCandidateUrls`）。
- **探针说明**：`publicPage` 探针将转为 clear（Rust `pub fn public_page` 存在、Kotlin 已无该符号）；
  `resolveTurnToolPolicy` 探针仍会命中 Kotlin 薄包装与既有调用点（为兼容保留），不是规则副本，
  建议 lead 将该探针收窄为“Kotlin 已无组合规则”或接受此一条 warning。
