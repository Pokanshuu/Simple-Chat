# 工具开关、会话契约与上下文稳定性

> 研究日期：2026-12-31（Asia/Hong_Kong）｜范围：本机 DeepSeek Harness（DSH）`0.4.0-rc.2`、DeepSeek 官方 API/chat-demo、本仓库 `D:\Codes\Simple_Chat_R` 工作树。只读研究，未改产品代码、未 commit。
>
> 约定：`P` = 本机 DSH 安装内 `app.asar/dsh/node_modules/@deepseek-ai/`（只读查看）；仓库路径相对仓库根；行号是 2026-12-31 工作树快照（UI 目录有并行改造，行号可能漂移）。标注「推断/未验证」的结论不要当作已证实事实。

> **更新（task-17 及历史投影后续 + Round 7/8/9/11/12 协议与契约修复，2026-12-31，已实施）**：用户拍板「联网搜索、改模型、调思考档位是高频操作，必须实时无感；其余工具继续冻结」；随后又定下「工具调用不包含进上下文」，解决“搜索成功但模型答无法搜索”的上下文污染。现行行为以 **§10** 与 [`docs/LIVE-CONTROLS.md`](LIVE-CONTROLS.md) 为准；§4–§7 中把联网搜索当会话冻结项、建议“新开对话或新分段才能改”的结论仅保留为当时的研究记录。**G2 已代码修复（§10.7）：** Anthropic 工具说明移出 `system`、按实际 tools 追加到尾部 user note，system 跨轮稳定。**G4/G5 已代码修复（§10.6）：** OpenAI Chat Completions + thinking + tools 回放历史 `reasoning_content`，历史缺失时整轮禁用工具并提示（G4 的提取/守卫 Round 9 已迁入 Rust `prompt_assembly::plan`，Swift 复用 `promptPlan`）；Anthropic 同轮工具续写保留 thinking+signature+text+client tool_use 完整顺序（仍为 Kotlin 网络层，Swift 需实现同一契约）。**G8/G12 已代码修复并迁入 Rust `toolContractPlan`（§10.8）：** 跨对话记忆门控/开关 UI/预取注入与损坏契约修复入口由共享计划统一输出。**G14 已部分修复（§10.9，Round 12）：** 轮内工具预算闸门 `toolPolicyPlan` op `toolTurnBudget` 每轮按 `window − used − liveToolHistory` 与 10% 安全预留（下限 1024）决定是否继续暴露工具；拒绝时本轮后续撤回全部工具并记 `context_budget`；逐条工具结果截断/轮内压缩仍未做。**以上协议项均未经真实 API key 实测**，iOS 尚未在 Mac 编译验收。

## 0. 结论摘要

1. **API 允许中途换工具，但代价是缓存前缀和思考回放。** DeepSeek 官方文档明确：Chat Completions 的历史不记录工具定义，换工具就在下一次请求发完整的新 `tools` 数组；同时修改顶层非延迟工具会改变前导提示，可能导致旧缓存前缀失配。带 `tools` 且开启 thinking 时，Chat Completions 要求**所有历史轮次**的 `reasoning_content` 完整回传，否则 400。([Tool Calls](https://api-docs.deepseek.com/guides/tool_calls/)、[Thinking Mode](https://api-docs.deepseek.com/guides/thinking_mode/)，访问 2026-12-31)
2. **官方 chat-demo 的做法是「逐条回答快照开关 + 历史只保留干净文本」**：`read_url` 恒定声明，`web_search` 随该条回答的搜索开关声明；历史不带既往思考、搜索块和客户端工具，仅按签名回放 `read_link`。它没有自定义 function 工具，也没有跨轮 tool_result 配对问题，不能直接当作「中途增删客户端工具」的官方范例。([chat-demo store.ts](https://github.com/deepseek-ai/chat-demo/blob/main/src/services/chat/store.ts)、[reply.ts](https://github.com/deepseek-ai/chat-demo/blob/main/src/services/chat/reply.ts)，访问 2026-12-31)
3. **DSH 的「模式」是 Agent preset，且只允许在会话开始前切换**；开始后切换会重新装配工具/提示，新旧请求没有共用缓存前缀。`plan` 不是 preset，而是只加提示、**保持工具目录不变**的软模式；会话内真正的硬切换通过按步冻结、`tool-addition/removal` 增量或整表重发处理，压缩时强制校验工具配对。([agent-preset-registry](P/dsh-agent-preset-registry/src/index.ts:411)、[standard.patch.yml](P/dsh-web-app/presets/standard.patch.yml:64)、[tools README](P/dsh-tools/README.md:85))
4. **本仓库已经做对了最难的一半**：三个工具（`web_search`、`image_generation`、`cross_chat_memory`）在新会话冻结为持久化快照；快照缺失/损坏分别按 legacy / fail-closed 处理；每轮工具政策单一来源；轮内动态缩权、工具调用与结果始终配对、结果带签名约束、客户端工具历史不落库（仅官方 Flash 的签名 `read_link` 块随消息回放）、按轮指令放在最后一条 user 之前、缓存命中可观测。
5. **当前主要缺口不在「有没有冻结」，而在边界不一致和请求不稳定**：冻结快照没有绑定路由/模型/协议；Anthropic 通道把工具说明拼进 `system`；图片工具按「本轮意图」暴露导致工具表逐轮变化；OpenAI 兼容通道跨轮不回传 `reasoning_content`（带 tools + thinking 会 400）；记忆有三重门控但 UI 只反映其一；被冻结的开关禁用时没有任何解释；legacy / 损坏快照没有修复出口。
6. **推荐组合：A（会话级冻结 + 明确「新对话生效」+ 一键新开）立即落地；C（工具变更 = 显式新分段，下一条生效）作为产品化方向；B 的请求稳定化规则全部吸收进 A/C，不做无提示的纯逐条即时切换。** 详见 §5–§6。

## 1. 证据地图

| 来源 | 可复核位置 | 用途 |
|---|---|---|
| DSH 本机安装 | `P/dsh-web-app/presets/*.patch.yml`、`P/dsh-agent-preset-registry/src/index.ts`、`P/dsh-tools/README.md`、`P/dsh-compaction*/README*`、`P/dsh-plan-mode/README.zh.md`、`P/dsh-llm/src/content.ts` | 模式、切换、工具冻结、压缩配对 |
| DeepSeek 官方文档 | [Thinking Mode](https://api-docs.deepseek.com/guides/thinking_mode/)、[Tool Calls](https://api-docs.deepseek.com/guides/tool_calls/)、[Web Tools](https://api-docs.deepseek.com/guides/web_tools/)、[Anthropic API](https://api-docs.deepseek.com/guides/anthropic_api/)、[Context Caching](https://api-docs.deepseek.com/guides/kv_cache/)、[Models & Pricing](https://api-docs.deepseek.com/quick_start/pricing/) | 请求约束、配对、缓存、计费（均访问 2026-12-31） |
| DeepSeek 官方参考实现 | [deepseek-ai/chat-demo](https://github.com/deepseek-ai/chat-demo)：`src/services/chat/store.ts`、`reply.ts`、`settings.ts` | 官方工具开关/历史回放做法 |
| 本仓库 Kotlin | `app/src/main/java/com/simplechat/app/...`（下文相对此根） | 契约、请求、工具循环、UI |
| 本仓库 Rust | `crates/chat-runtime/src/...`、`crates/chat-core-ffi/src/...` | 冻结计划、搜索状态、Anthropic 装配、排序/压缩 |

方法说明：DSH 安装位于 `app.asar`，通过运行中的 Electron 以 Node 方式只读列目录/检索并用文件读取核对关键段落；`web_search` 当日返回 402，外部结论全部改用 `web_fetch` 直接抓官方页面/raw 文件核对；未改动任何 DSH 文件或 profile。

## 2. DSH 的聊天模式与工具管理

### 2.1 模式清单（本机默认 profile = `desktop`，未覆盖内置 preset，默认 `standard`）

| 模式（preset） | 模型可见工具集 | 系统提示/行为 | 权限与说明 |
|---|---|---|---|
| `standard` 标准 | bash/pwsh、fs、fs-search、jobs、schedule、skill、goal、plan-mode、compaction、subagent/fork/control、ask_user、todo、web(search+fetch)、cordis_inspect、present、document、plugin-manager 等（`P/dsh-web-app/presets/standard.patch.yml:11-126`） | persona「You are a coding agent powered by the {{model}} model.」；进度更新、仓库指令、时间上下文 | 权限按宿主 sandbox/approval，不由 preset 决定 |
| `ptc` PTC | 与 standard 基本相同的插件集，但用 `tool-registry-ptc` 替代原生注册，对模型只声明 `run_code` + SDK（`presets/ptc.patch.yml:50-126`；`P/dsh-tool-registry-ptc/README.md:28,69,111`） | 面向「批量调工具后筛选汇总」 | 同上；可经 run_code 使用同能力 |
| `chat` 聊天 | 只读 web：`tool-registry-native allow: [web_search, web_fetch]` + tool-web（`presets/chat.patch.yml:23-31`）；无 fs/shell/skill/plan/subagent/goal | 中文 DeepSeek 身份、`complete: true`、`includeRuntimeContext: false`，可选工作目录上下文、latest-reminder（`chat.patch.yml:11-41`） | UI 描述「不读写文件，也不运行命令」；最接近纯聊天产品 |
| `minimal` 极简 | 仅 `readImage` + 持久终端（terminal/persistent bash/pwsh）；无 web/skill/plan/todo/goal（`presets/minimal.patch.yml:11-78`） | helpful software engineer assistant | 终端仍受部署沙箱约束 |
| `cordis`（Creator/创造） | 约等于 standard，另启用 plugin-market 相关技能，保留 cordis_inspect/dsh-doc（`presets/cordis.patch.yml:12-128`） | standard persona +「You help the user customize DeepSeek Harness itself.」 | 用于改 DSH 自身 |

- **`plan` 不是聊天模式**：它是挂在 standard/ptc/cordis 上的 overlay（`/plan`、`/plan off`）。首次进入注入策略并追加 `plan/mode`；`exit_plan_mode` 首次进入后才注册；**不裁剪工具目录**，只做提示约束。`standard.patch.yml:64` 原文："The tool catalog stays the same across modes for request-cache stability."（`P/dsh-plan-mode/README.zh.md:12,32,85,136-150`）
- **未找到 `ask` / `agent` 作为聊天模式的证据**（五个 preset、registry README、UI locale 均无）；`ask_user_question` 是工具。
- **权限/审批与模式解耦**：preset 不配置 sandbox/approval；宿主 `dsh-base` 默认 `workspace-write` + `approval=ask`，三档 permission preset 为 read-only/ask、workspace-write/ask、danger-full-access/never（`P/dsh-base/cordis.patch.yml:272-316`；`P/dsh-permission-presets/README.md:12,32-64`）。

### 2.2 切换模式时发生什么

- **只在空会话允许**：`select()` 在「无运行中轮次，且没有轮次在已记录的 preset 下开始过」时才成功，否则抛 `agent-preset/locked`（`P/dsh-agent-preset-registry/src/index.ts:411-433`）；UI 也写「开始对话前可以切换模式」（`P/dsh-client-ui-agent-preset/src/client/locales.ts:105-107`）。无 preset 记录的旧日志例外。
- 切换动作是 `recompose()` 重新装配插件树 + 追加 `agent-preset/selected` 事件（`:404-433`）。**未找到清空/裁剪历史或旧 tool_use/tool_result 的逻辑**；旧工具调用留在日志里，但在新 preset 下如何回放/展示**未实测**。
- **缓存影响是确定的**：registry README 原文——为已有轮次的会话换 preset 会替换系统提示和工具 schema，因此下一次请求与此前请求没有共用缓存前缀（`P/dsh-agent-preset-registry/README.zh.md:95`）。
- 同一 preset 内的软变化不走「换模式」：plan、Team 提示、审批策略变更都以追加/替换通知进入后续步骤；轮次进行中的变更 pending 到下个可接受的 pre-step（`P/dsh-plan-mode/README.zh.md:85,150,164,178`；`P/dsh-user-approval/README.md:49,114`；`P/dsh-agent-team/README.zh.md:28`）。

### 2.3 工具声明、筛选、动态更新与配对

- **按步冻结**：AgentLoop 每步从 registry 取一次 `ToolStep`，本步提示与本步允许调用只用这批定义；模型响应期间新增/替换的工具下一步才生效；调用已撤回的工具返回 `UNKNOWN_TOOL`；重试沿用本步工具（`P/dsh-tools/README.md:85`；system-prompt README:80）。
- **过滤层级**：preset 的 native `allow` 白名单（省略=全部、空=全禁）；`ctx.tools.restrict({allow,deny})` 掩码；`guard()` 单调否决；`tools/pre-execute` 可 allow/deny/ask（`P/dsh-tool-registry-native/src/index.ts:14-43`；`P/dsh-tools/README.md:87,91,95`）。
- **请求头快照与增量**：`buildRequest` 发现 config/tools 变化就记录 `request/header`，并把工具增删写成 mid-history `developer/message` 的 `tool-addition/tool-removal`；路由不支持或历史不完整时去掉增量、整表重发当前 tools（`P/dsh-agent-loop/src/agent.ts:660-710`；`P/dsh-llm/src/content.ts:357-395`）。`deferLoading` 使工具 schema 不进前导提示、加载时追加在历史后，从而保缓存（`P/dsh-llm/src/types.ts:452-461`；`D/subsystems/llm-streaming.md:73`）。
- **工具 guidance 与 schema 同生共死**：guidance 仅当工具在作用域内可调用时进入系统提示；restrict 掉工具会同时隐藏 schema 和说明（`P/dsh-system-prompt/README.md:74,191`）。工具顺序（`toolOrder`/字典序）会改变 cache 形状（同前 `:54,199`）。
- **压缩与配对**：压缩边界必须落在「累计 tool-call 数归零」的切点；出现无前置调用的孤立 tool/result 视为 corrupt surface；checkpoint 压缩保留未答复工具轮次原文，被摘要区间内的工具调用以降级文本引用（`P/dsh-compaction/src/tool-pairing.ts:9-38,104-126`；`P/dsh-compaction-basic/README.md:70-76,92-94`）。中断轮次由 closer 补 error `tool/result`（`TOOL_NOT_STARTED` / `TOOL_OUTCOME_UNKNOWN`），不自动重试（`P/dsh-session/README.md:136-146`）。

### 2.4 可借鉴点

1. **软约束不动工具目录**：plan 模式只改提示、保持工具 schema 不变以保缓存；真正的权限限制交给独立的 sandbox/approval。对应到本 App：**思考档位、记忆注入、预算提示等「软状态」应尽量走尾部提示/参数，不要动 `tools` 数组与 `system` 头部**；工具集合的增删才值得一个显式分段。
2. **按步/按请求快照**：每步固定工具集与提示，运行中变化下一步生效；重试复用快照。
3. **变化可解释、可回放**：所有请求配置落日志（header）、变化以追加消息表达（tool-addition/removal、system update），旧消息不改写。这比「每轮重算整份请求」更利于缓存、审计与恢复。
4. **配对是一等约束**：压缩、中断恢复、历史投影都要校验/补齐 tool 配对；缺结果用 error 结果补齐，而不是删除调用或结果。

## 3. DeepSeek 官方 API 与官方 chat-demo

### 3.1 API 硬约束（官方文档，访问 2026-12-31）

| 主题 | 官方规则 | 对本 App 的含义 |
|---|---|---|
| `tools` 变更 | Chat Completions：历史不记录工具定义；要换工具就在下一次发送完整新数组；模型只能调用顶层 `tools` 中的工具，插入历史调用不会加载工具。所有协议均支持中途 `system` 消息，但 system 不能夹在 tool call 与结果之间。([Tool Calls](https://api-docs.deepseek.com/guides/tool_calls/)) | 逐轮开关搜索在协议上可行；但**不能靠历史文本「教会」模型某个已撤下的工具**。 |
| 配对 | Chat Completions：带 `tool_calls` 的 assistant 后必须紧跟每个 call 一条 `tool`（匹配 `tool_call_id`）；API 校验配对与重复 ID，但不校验调用是否由模型生成、工具是否仍在 `tools` 中。Anthropic：`tool_use` 后紧跟 `user` 且包含每个调用的 `tool_result`。([Tool Calls](https://api-docs.deepseek.com/guides/tool_calls/)、[Anthropic API](https://api-docs.deepseek.com/guides/anthropic_api/)) | 历史里的旧工具调用即使本轮未声明也合法；**配对绝不能拆**。 |
| 思考 + 工具（Chat Completions） | 请求携带 `tools` 时，**所有历史轮次**的 `reasoning_content` 必须完整回传（包括没调用工具的轮次），否则 400；不携带 `tools` 时忽略且不并入上下文。([Thinking Mode](https://api-docs.deepseek.com/guides/thinking_mode/)) | 打开 thinking + tools 时，跨轮历史必须能回放 reasoning；本仓库目前只在一轮内的工具循环回放。 |
| 思考 + 工具（Anthropic 格式） | 继续工具调用时保留并回传 assistant 完整 `content`，含 thinking 与 tool_use；缺失时服务端「可能」用 tool_call_id 恢复，恢复失败 400，官方说不要依赖自动恢复。([Anthropic API](https://api-docs.deepseek.com/guides/anthropic_api/)) | 同一轮工具循环里，assistant 的 thinking 块应与 tool_use 一起回传。 |
| 历史思考/搜索块 | 后续轮次只并入回答文本；历史搜索、打开页面和思考不进入后续上下文；仅 `read_link` 靠 `signature` 恢复网页正文。含网页工具块的历史也可以发给未声明这些工具的请求。([Web Tools - Multi-turn](https://api-docs.deepseek.com/guides/web_tools/)) | 历史不必为了「工具已关闭」而清洗；`read_link` 按原样回放是官方行为。 |
| 工具开关 | `tool_choice: none` 关闭全部工具（含 URL reading）；要仅保留读链就只声明 `deepseek_read_url`；`required`/具名工具在 thinking 下 400，且不能具名两个 web 工具。([Web Tools](https://api-docs.deepseek.com/guides/web_tools/)、[Anthropic API](https://api-docs.deepseek.com/guides/anthropic_api/)) | 「保留声明 + `tool_choice:none`」可作为不变更前缀的关停手段，但**不能只关搜索而保留读链**。 |
| 前缀缓存 | 只有完整匹配某个缓存前缀单元才命中；best-effort。修改顶层非延迟工具会改变前导提示，可能让旧缓存前缀失配；`defer_loading` 仅 flash 的 Anthropic/Responses 支持且**不能与 web tools 同用**。([Tool Calls](https://api-docs.deepseek.com/guides/tool_calls/)、[Context Caching](https://api-docs.deepseek.com/guides/kv_cache/)) | 会话内**任何** `tools`/头部 `system` 变化都可能让整段历史重新 prefill；工具能否缓存取决于请求前缀的实际组成，需实测。 |
| 计费/容量 | 2026-12-31 口径：flash 缓存命中 vs 未命中约 50×（off-peak $0.003 vs $0.15 / 1M；peak $0.006 vs $0.30）；上下文 1M。服务端搜索/抓取不再单独计费，结果并入 token；独立 Search/Fetch API 每千次成功 $0.75。([Models & Pricing](https://api-docs.deepseek.com/quick_start/pricing/)) | 长对话里一次「全前缀未命中」的边际成本远高于工具声明本身的 token；UI 应避免让用户无感地触发。 |

### 3.2 官方 chat-demo 的实际做法（[deepseek-ai/chat-demo](https://github.com/deepseek-ai/chat-demo)，MIT）

- **接口与工具**：只用 DeepSeek Anthropic 兼容 Messages API（`deepseek-flash`）；每个请求都带系统身份句；`serverTools(search)` 恒定声明 `deepseek_read_url`，搜索开启时再追加 `deepseek_web_search`（`src/services/chat/store.ts`，`serverTools`）。**没有自定义 function 工具**，客户端 `tool_use` 块被丢弃（`reply.ts` 的 `applyEvent` 注释「客户端工具内容不保存」），因此 demo 不存在自定义工具结果配对/回放实现。
- **开关粒度**：`createReply()` 在创建每条回答时把当前全局 `thinking`、`search` 快照写进该条 `AssistantMessage`；`streamReply` 发请求时用 `initial.thinking` / `serverTools(initial.search)`；`continueReply` 沿用旧回答快照（`store.ts` `createReply`、`streamReply`；`settings.ts` 存 localStorage）。**即「逐条回答可切换，但每条回答的请求配置固定」**。
- **历史投影**：`toAssistantParam` 只回传文本 + `read_link` 的 `server_tool_use`/`web_fetch_tool_result`（带 signature）；历史 thinking 与签名、搜索/开页块、无签名 read_link、客户端工具一律省略；`toRequestMessages` 只保留「提问 + 可用回答」成对轮次，失败/无回答轮次不进上下文；`latest_reminder` 以独立角色插入（`reply.ts`）。
- **官方产品开关**：未找到 chat.deepseek.com/App 的官方技术文档；[Build a Chatbot](https://api-docs.deepseek.com/guides/build_a_chatbot/) 把网页/App 的 Web search、Deep Thinking Search、URL reading 映射到上述三种声明方式；[DeepSeek-R1 README](https://github.com/deepseek-ai/DeepSeek-R1) 提到网页「DeepThink」按钮。demo 与官方文档可作为产品行为的代理证据。

### 3.3 小结：官方是怎么「避免上下文污染」的

1. demo **不把历史工具/思考块带进后续请求**，只留纯文本答案 + `read_link` 签名块；切换搜索只改当前请求的工具声明，不污染历史。
2. demo 没有客户端工具，所以没有「历史 tool_use 需要当前声明」的问题；DeepSeek 文档也明确「历史工具调用 + 当前未声明」是合法的。
3. 官方对缓存没有「保证」：它提供 `tool_choice:none`、延迟加载（不支持 web tools）等工具，但真正省缓存的做法是**保持前缀稳定、把变化放到尾部/增量**；demo 用「每条回答固定配置」保证单条回答内部（含多步服务端工具往返）请求稳定。

## 4. 本仓库现状审计

> 本仓库没有与 DSH preset 等价的「聊天模式」：`ConversationMode` 只剩 CREATIVE/ROLEPLAY 且切换 UI 已撤下（`ChatModels.kt:18-40`；`InputPanelsParts4.kt:163-167`）；用户感知的「模式」实际由模型/协议、思考档位、联网开关、会话级跨对话记忆与生图意图共同决定。以下审计围绕这些实际构成。

### 4.1 已经做对的

| # | 现状 | 证据 |
|---|---|---|
| A1 | **新会话冻结三项工具**：`web_search`、`image_generation`、`cross_chat_memory` 由 Rust 计划写入 `AgentSessionSnapshot`（schemaVersion=1、显式 `enabledToolIds`、provider/model/apiStyle/createdAt），编码/解析由 Rust 负责 | `data/AgentSession.kt:36-54,78-111,126-136`；`crates/chat-runtime/src/agent_session_plan.rs:62-103`；`ui/chat/ChatViewModelPartsConversation.kt:255-265,285-302` |
| A2 | **legacy 与损坏严格区分**：空列=legacy（不冻结）；非空但解析失败/版本不认识=fail-closed（空工具集 + invalid 标记 + 诊断日志），不静默放开 | `AgentSession.kt:12-27,58-75,113-126`；`ChatViewModelPartsConversation.kt:57-83`；`crates/chat-runtime/src/p13_states/chat_agent_session_state.rs:100-123` |
| A3 | **切换会话先 fail-closed**：加载目标契约前先冻结为空工具，读完再由 `restoreAgentSession` 覆盖，避免沿用上一会话快照 | `ChatViewModelPartsConversation.kt:100-107,196`；`ChatViewModel.kt:175-191` |
| A4 | **每轮单一政策来源**：`resolveTurnToolPolicy` 统一算路由、图片意图、自动搜索、快照门控；真实请求与上下文/费用估算共用同一结果，避免统计与请求漂移 | `ui/chat/TurnToolPolicy.kt:33-43,116-167`；`ChatViewModelPartsStream.kt:136-148`；`ChatViewModelPartsContextStats.kt:58-67,319-334`；`ui/chat/RequestOverheadEstimate.kt:52-111` |
| A5 | **轮内动态缩权且开关可中途生效**：每轮重算 runtime state；预算（最多 4 轮、2 次联网轮、1 次生图、每轮 4 次调用）与 textOnly 撤回工具；模型响应后再读一次开关，关闭后的调用以 `DISABLED` 结果答复而非执行；未吐正文前「关→开」搜索会作废重发 | `net/AgentHarness.kt:144-149,208-239,331-337`；`net/WebToolLoopParts1.kt:40-65,214-288,289-312`；`ChatViewModelPartsStreamAttempt.kt:130-138,366,493` |
| A6 | **工具调用/结果严格配对**：每个 call 都生成一条结果（含未知工具/重复 ID/参数截断/预算耗尽）；空白或重放 ID 被修复，保证 assistant(tool_calls) 与 tool 一一对应；Anthropic 侧同样逐 call 回 tool_result；Responses 侧回 function_call_output | `net/WebToolLoop.kt:178-215`；`net/WebToolLoopParts1.kt:214-227,242-288`；`net/AgentHarness.kt:208-264` |
| A7 | **历史工具上下文是「轮内临时」的**：本地只持久化 USER/ASSISTANT 两种角色；Chat Completions 的 tool 历史只在同轮多步循环里存在；下一轮历史重建为纯文本，不携带往日客户端 tool_calls/tool 消息 → 不存在「当前未声明却回放了自定义工具调用」的污染 | `MessageRole` 仅两项：`ChatModels.kt:43`；落库请求构造只生成 user/assistant：`ChatViewModelPartsRequest.kt:367-400`；轮内历史：`WebToolLoop.kt:45-65,205-215` |
| A8 | **跨轮历史只投影最终回答正文**（2026-12-31 后续收紧）：Anthropic 官方扩展/原版通道都不再回放历史 thinking、search/open 过程、signed `read_link` 与其它工具块；历史工具 token 恒为 0；当前轮内 `prefix` / `follow_up` 的工具循环保持原样。见 §10.5 | `crates/chat-runtime/src/anthropic_request.rs`（history 循环 `assistant_message(message, false, false)`）；`anthropic_content.rs` `outgoing_tool_history_tokens`；官方 [Web Tools - Multi-turn](https://api-docs.deepseek.com/guides/web_tools/) |
| A9 | **请求头稳定性设计（OpenAI 通道）**：每轮变化的说明（运行时状态、联网阶段、生图结果说明、时间上下文）作为 `system` 消息插在**最新 user 之前**；`system` 头部只放不随时间变化的内容；时间/地点走尾部注记；历史前缀尽量不动 | `net/ChatApi.kt:120-145`；`ChatViewModelPartsRequest.kt:31-38,96-110`；`ChatApi.kt:101-108` |
| A10 | **工具上下文可计量、缓存可观测**：工具声明/说明/轮内工具历史参与上下文估算与自动压缩；响应 `prompt_cache_hit_tokens`/`cached_tokens`/`cache_read_input_tokens` 落库并在 UI 展示命中率；本轮工具状态、工具结果按不可信材料处理并截断 | `RequestOverheadEstimate.kt:45-147`；`ChatViewModelPartsCompaction.kt:107-112`；`Entities.kt:174-175`；`ChatModels.kt:174-189`；`net/AgentHarness.kt:276-322`；`net/SearchAugmentation.kt:137-152` |
| A11 | **工具结果/URL 安全边界**：客户端搜索/读链结果以有界 JSON 证据返回；读链只允许用户消息或搜索结果中的公网 URL，且只读候选中 URL；多轮/标题/提醒等官方扩展字段仅官方域发送 | `net/SearchAugmentation.kt:103-153`；`ChatViewModelPartsRequest.kt:166-197`；`net/Provider.kt:303-313` |

### 4.2 缺口与风险（P = 优先级，高/中/低；「已确认」= 代码/文档可见）

| # | 优先级 | 问题 | 证据与影响 |
|---|---|---|---|
| G1 | 部分已修 / 按决策（**路由与模型切换为 live；契约只冻结工具授权位**） | 2026-12-31 后续：联网已改 live（§10）；图片/记忆按快照授权位；Round 16 G11 把图片/直连/显式全部改为「契约 ∧ 实时路由」，Round 20 G10 记忆回放与路由无关。**当前口径**：`providerId/modelId/apiStyleId` 仅记录契约创建时绑定，不参与运行期门控；模型/协议切换后图片能力按实时路由重新判定（不允许即隐藏入口），记忆按冻结位 + 开关；web 按 live。旧描述「冻结契约未绑定路由/模型/协议」指快照字段不重算，现作为**有意设计**保留（模型切换无感，不重签契约），残余影响是缓存前缀仍会因模型/协议变化而变化（需 cache 观测），不是权限绕过。快照保存 `providerId/modelId/apiStyleId`，但全仓库检索只在序列化/测试里出现，运行期门控只读 `enabledToolIds`；协议、模型、端点、思考强度均可中途改。模型切换还会改 API style（官方 DeepSeek↔第三方/Responses）与搜索路由。 | 快照字段：`AgentSession.kt:38-45`；门控只读 `allows`：`ChatViewModelPartsStream.kt:145-146`、`ChatViewModelPartsContextStats.kt:66-67,332-333`；`apiStyle` 随当前配置：`ChatViewModel.kt:322-326`；模型切换直接改 profile 设置：`ChatViewModelPartsSettings.kt:253-265`；模型行无确认：`InputPanelsParts1.kt:247-254`。影响：同一会话的工具声明/系统提示/缓存前缀可在「已冻结」状态下改变；快照声称可联网但新路由不支持、或快照禁止联网但新路由是自动搜索模型时，UI/行为不一致。 |
| G2 | 已修（代码/单测；真实 key 未实测） | **Anthropic 工具说明移出 `system`、改走尾部 turn note**。`system` 只保留配置/默认提示词，跨轮字节稳定；搜索/生图说明由**实际发送的 tools** 推导（`tool_instructions`），追加到最后一条 user 消息的尾部（初始请求与 follow-up 同理），生图/搜索工具撤回后对应说明随之消失（不再残留）。OpenAI 通道原本就走 `openaiInstructionsPlan` 的尾部插入，本项补齐 Anthropic。 | 官方 Anthropic 兼容文档支持 thinking/tool_use 与 messages 内文本；实现见 §10.7、`crates/chat-runtime/src/anthropic_request.rs`、`anthropic_request_tests.rs`（`g2_tool_instructions_move_to_tail_while_system_stays_byte_stable`）；**未用真实 API key 实测缓存命中变化**。 |
| G3 | 高 → **部分已修（原 intent 逐轮暴露已消除；Round 14 只读审计）** | 原描述「图片工具按单轮意图暴露、Flash 图片轮切搜索路由」在当前 HEAD 已不成立：`crates/chat-runtime/src/tool_policy.rs:366-370` 的 `image_tool_enabled` 只由 route 可用性/automatic search/`allow_client_tools`/`image_generation_allowed` 决定，不看 intent；`resolve_search_route` 只随 `image_tool_enabled` 与配置变化（`tool_policy.rs:380-386`、`search_route.rs:65-92`）；Flash 配置图片工具后文本轮与生图轮都声明 `generate_image` 且为 `FLASH_BRIDGE`（`turn_policy_tests.rs:682-687`、`TurnToolPolicyTest.kt:121-125`）。`image_intent` 只用于分类、显式生图兜底与 Gemini native 直连判定（生图轮直接原生生图、不发聊天请求，`ChatViewModelPartsStreamAttempt.kt:152-155`）。**仍会逐轮变化（非 intent）**：URL/`hasUrl`、联网开关、`textOnly`、G14 预算（`tool_policy.rs:475-500,534-560`、`WebToolLoopParts1.kt:50-72`）；图片 1 次/网页 2 轮（`AgentHarness.kt:147-149,311-312`）；G4 缺 reasoning 禁工具（`ChatViewModelPartsStreamAttempt.kt:469-493`）；prefix/omit 的 `allowClientTools=false`；旧生成图 `headContext` 进 system。真实长对话 `prompt_cache_hit_tokens` A/B 仍未做。 | `crates/chat-runtime/src/tool_policy.rs`、`search_route.rs`、`tool_definitions.rs`、`image_intent.rs`；`WebToolLoopParts1.kt`、`ChatViewModelPartsStreamAttempt.kt`、`AgentHarness.kt`。影响：普通提问/生图提问交替不再改工具表；开关/URL/预算/工具次数仍按设计逐轮变化，需用 `cacheHitRatio` 实测残余损失。 |
| G4 | 已修（**Rust 共享层** + JVM 契约/单测；真实 key 未实测） | **OpenAI 兼容通道跨轮回传 `reasoning_content`**。带 `tools` + thinking 的 Chat Completions 请求现在：① 历史 assistant 从**自有非 inherited 思考块**（timeline）或 `reasoning` 字段提取 reasoning_content；② 若任一实际发送的 assistant 缺少可回放 reasoning（旧数据/只带编辑沿用链/不完整历史），本轮**禁用全部工具**并用 banner 说明，不冒险发半套历史；③ 非 thinking、无工具、Responses/Anthropic 路径不发送该字段，保持旧字节。半轮内的 tool loop 仍由 `ChatCompletionsAgentAdapter` 带 reasoning。**Round 9 起提取/守卫在 `prompt_assembly::plan`，Swift 通过现有 `promptPlan` 直接复用。** | 官方 [Anthropic 兼容说明-工具结果](https://api-docs.deepseek.com/guides/anthropic_api/)（同轮完整 content）与 [Thinking Mode](https://api-docs.deepseek.com/guides/thinking_mode/)；实现见 §10.6、`prompt_assembly.rs`、`ChatViewModelPartsRequest.kt`、`ChatViewModelPartsStreamAttempt.kt`。**未用真实 API key 对 400 场景实测**。 |
| G5 | 已修（代码/单测；真实 key 未实测） | **Anthropic 同一轮工具续写保留完整 assistant content**：`agentLoop` 现在按流式块序号组装 thinking（含 signature）、text、客户端 `tool_use`；`AnthropicAgentAdapter` 用完整块数组发 assistant 消息，后接配对的 user `tool_result`。服务端 web 工具块（`server_tool_use`/搜索结果）按 DeepSeek Web Tools 多轮语义不回放。 | 官方 [Anthropic API · Returning tool results](https://api-docs.deepseek.com/guides/anthropic_api/)；实现见 §10.6、`WebToolLoopParts1.kt`、`WebToolLoop.kt`。**未用真实 API key 实测**。 |
| G6 | 已修 | **官方 Flash 扩展路径曾回放历史思考并让思考开关改变历史前缀**。后续历史投影改为纯正文后，历史 thinking 不再回传，思考档位不再改变历史；当前轮续写 `prefix` 仍保留本轮 thinking。 | `crates/chat-runtime/src/anthropic_request.rs`（history 只留 text；prefix 保留 thinking）；见 §10.5；官方 [Web Tools](https://api-docs.deepseek.com/guides/web_tools/)、[chat-demo reply.ts](https://github.com/deepseek-ai/chat-demo/blob/main/src/services/chat/reply.ts)。 |
| G7 | 已按决策处理 | **思考档位可中途修改但无「下一条生效」提示**：滑块直接 `updateSettings` → 写 profile 级设置；本轮的 `options` 在 `startStream` 已快照，所以运行中改只影响下一轮；UI 未说明。用户明确要“无感”，运行中改档下一轮生效属预期行为，故不加提示（§10）。 | `InputPanelsParts1.kt:183-198`；`ChatViewModelPartsSettings.kt:253-265`；`ChatViewModelPartsStream.kt:152`；文案只有「档位越高越慢越贵」(`res/values/strings.xml:677`)。影响：用户以为立即生效；与（legacy 会话）联网开关「吐正文前可重发」的语义也不一致。 |
| G8 | 已修（**Rust 共享层** + Kotlin 薄适配） | **跨对话记忆三重门控与 UI 一致**：准入 = 契约允许（legacy 视为允许；损坏 fail-closed）∧ 全局开 ∧ 会话开 ∧ limit>0；开关 `checked` 恒等于真实准入，`toggleEnabled` 只在拨动真能改变准入时为 true，每个不可用状态给原因（全局关 / 契约冻结为否 / 契约损坏）；全局关时不再隐藏或给出假可拨开关；预取结果在发送时重新门控。 | Rust `crates/chat-runtime/src/tool_contract.rs` + FFI `toolContractPlan`；Kotlin `ToolContractUx.kt` 仅类型/JSON 适配；覆盖 `ToolContractUxTest` 12 项、`ToolContractRebuildTest` 7 项与 Rust 10 项；见 §10.8。 |
| G9 | 已修 | **联网开关对新会话被禁用且无任何解释**（§10 已解除快照冻结）：`canToggle = supports && !automatic && !toolsFrozen`；所有新会话都有快照 → 开关永不可拨；`ThinkingPanelContent` 只禁用不解释，`strings.xml` 无「新对话生效/本会话已固定」类文案。结果反而是「用户无法在对话中切换联网」，与需求假设相反，但体验像坏了。 | `crates/chat-runtime/src/web_search_state.rs:36-61`；`ChatViewModelPartsSettings.kt:144-148`；`InputPanelsParts1.kt:139-165`；`ChatScreenParts3.kt:187-192`；`res/values/strings.xml` 检索无相关文案。 |
| G10 | 中 → **部分已修（Round 20：历史 user 记忆按消息落盘回放，前缀跨轮稳定；真实 key A/B 未做）** | 原问题：记忆只改最新一条 user 且不落库，下一轮重建历史时 `u_n` 恢复原文，只能匹配到 `u_n` 之前，长对话缓存命中低于预期（成本/性能问题，非正确性）。**修复**：Rust `prompt_assembly::plan` 输入新增 `memoryHistory:[{messageId,text}]`，对**历史 user 消息**回放其发送时落下的同一段记忆前缀（字节稳定），最新 user 仍用本轮 `memoryText`；输出 `memoryPrefixes`（每条命中 user 的 `{messageId,prefix}`）并保留旧 `memoryMessageId/memoryPrefix`。Kotlin 用 `MemoryReplayStore`（存储后端 `MemoryReplayStorage`；应用侧为私有 SharedPreferences `memory_replay_v1`，不进出备份/导出、不进 Room schema；JSON 用 kotlinx.serialization）按 `(conversationId,messageId)` 保存每轮解析出的记忆；发送前读取该 map 传给两种请求装配；Anthropic 路径按 `memoryPrefixes` 贴前缀，通用路径直接用 `promptPlan.messages`；`ContextStats` 的 memoryWeight 同时计入最新注入与历史回放。**仍存**：侧存在重装/换机/备份恢复后丢失（回退旧行为：仅最新 user 带记忆）；时间注记仍逐轮变化；真实长对话 `prompt_cache_hit_tokens` A/B 未做。 | `crates/chat-runtime/src/prompt_assembly.rs`（`memory_history`/`memory_prefixes` + 单测）；`ChatViewModelPartsRequest.kt`（`PromptMemoryHistoryInput`/`PromptMemoryPrefix`、两种 builder `memoryHistory`、Anthropic `memoryPrefixes` 贴前缀、`memoryReplayHistoryImpl`/`rememberInjectedMemoryImpl`）；`ChatViewModelPartsStreamAttempt.kt`（发送前读取/保存）；`ChatRepository.kt`（`MemoryReplayStore` 侧存，会话/全量/导入删除时清理）；`ChatViewModelPartsContextStats.kt`（memoryWeight 计入回放）。测试：Rust `prompt_assembly` 13 项（新增 `memory_history_replays_saved_prefixes_and_keeps_previous_turns_stable`），全量 Rust 887；Kotlin `PromptAssemblyPlanTest` 新增 G10 FFI 用例，全量 JVM 240 suites / 2694 tests。真实 key 未验。见 §10.11。 |
| G11 | 中 → **已代码修复（Round 16，共享 `imageAdmission`；真机/真实 key 未验）** | 原问题：`nativeGeminiTurn` 直接生图不检查 `imageGenerationAllowed`；显式「生图模式」/重试不受快照门控且入口只看图片 API 配置；会话后开图片 API 可让面板与自动工具不一致。**修复**：Rust `tool_policy::plan` 新增 op `imageAdmission`（复用 `toolPolicyPlan`，不新增导出）：输入同 `TurnPolicyInput`，输出 `allowExplicit = contract ∧ route`、`allowAutoTool`（同 `resolve_turn_tool_policy` 的 `image_tool_enabled`）、`allowNativeDirect = contract ∧ native Gemini route ∧ !imageGenApi.enabled`、`contractAllowed/routeAvailable/nativeAdapter/reason`；同时 `resolve_turn_tool_policy` 的 `native_gemini_turn` 增加 `image_generation_allowed` 条件，契约拒绝时不再直连生图、回落普通文本流程。Kotlin `TurnToolPolicy.imageAdmissionPlan` + `ChatViewModel.explicitImageAdmission`；`ChatScreen` 的 `showImageEntry`/`canSubmitImage` 需 `allowExplicit`；`generateImageImpl`（含重试）入口按 `allowExplicit` 拦截，契约拒绝用新文案 `image_generation_disabled_by_contract`。legacy 无快照会话保持允许；已冻结快照不含 `image_generation` 时本会话显式/自动/直连均不可用，需新开对话。iOS 调同一 op，并在显式/重试/直连三处使用。 | `crates/chat-runtime/src/tool_policy.rs`（`image_admission`、`resolve_turn_tool_policy`）；`TurnToolPolicy.kt`（`ImageAdmission`/`imageAdmissionPlan`）；`ChatViewModel.kt`（`explicitImageAdmission`）；`ChatScreen.kt`（`showImageEntry`/`canSubmitImage`）；`ChatViewModelPartsImages.kt`（`generateImageImpl`）；`strings.xml`/`values-en`（新增文案）。测试：Rust `tool_policy` 20 项（新增 `image_admission_gates_explicit_auto_and_native_direct_paths`，并更新 Gemini frozen 断言）；Kotlin `TurnToolPolicyTest` G11 FFI 用例。全量 Rust 886 / JVM 2692 通过。真机 UI（入口隐藏、banner）与真实 key 未实测。见 §10.10。 |
| G12 | 已修（损坏契约修复；legacy 保持不冻结） | **损坏 / 不支持快照有修复出口**：非空但解析失败 / schema 不认识 → fail-closed，仅损坏态显示「重建工具契约」入口；切换会话或重建中禁用；重建用当前设置经 `agentSessionPlan` 生成新契约，先写库成功且仍在目标会话才装入内存；写库失败保持 fail-closed。legacy（空列 / 旧会话）仍不冻结、不显示损坏提示，也不强制迁移（保持既有语义）；损坏原始串在重建前原样保留便于诊断。 | Rust `tool_contract.rs`（repair/installRebuilt）+ `agentSessionPlan`；Kotlin `ChatViewModelPartsConversation.kt` 的 `rebuildAgentSessionImpl` + `ToolContractUx.kt` 薄适配；见 §10.8。 |
| G13 | 部分已修 | **legacy 历史与新契约的交叉**（2026-12-31 后续已统一历史只发正文、不再回放 signed `read_link`；切换模型时一次性 `model_switch_context` 造成的头部变化仍在）：legacy 会话无快照，联网开关可变；Anthropic 官方 Flash 下旧的带签名 `read_link` 会继续回放（官方允许，即便本轮未声明工具），但若模型切到非 Flash/非官方域，历史签名块不再回放/计数；切模型时头部还会插入一次性 `model_switch_context`，下轮又消失，等于连续两次头部变化。 | `anthropic_content.rs:289-320`；`ChatViewModelPartsContextStats.kt:367-372`；`ChatViewModelPartsRequest.kt:334-338`；`crates/chat-runtime/src/request_ordering.rs:108-123`。影响：升级/切模型后命中率下降、旧工具证据在下轮消失；需要向用户解释或主动分段。 |
| G14 | 部分已修（**轮内工具预算闸门 + 单次工具结果字符预算**已进 Rust 共享层；轮内摘要/压缩后 cache 观测仍未做） | **自动压缩不处理轮内工具历史，且会引入头部 system**：自动压缩只在发送前基于消息估算；轮内多步工具结果仍进入历史。Round 12 新增共享 `toolTurnBudget`（`toolPolicyPlan` 新 op）：每轮开始前按 `window − used − liveToolHistory` 判断，剩余 ≤ `max(10% window, 1024)` 时**本轮后续不再提供任何工具**（含网页/生图），模型用已有证据收尾，并在 transcript 记 `context_budget`。**Round 15 扩展同一 op 返回 `resultCharBudget`**：未知窗口 12000；否则 `clamp((remaining − reserve) × 3, 2000, 12000)` 字符，宿主用它限制单次工具结果（独立搜索/抓取与 Flash 读链已接），长网页不再固定吃满 12k。**Round 17 增加 `maxToolCallsThisRound`**：未知窗口 4；`allowTools=false` 时 0；否则按 `resultCharBudget` 分档 1/2/3/4（≤2k→1、≤4k→2、≤8k→3、否则 4），`agentLoop` 本轮最多执行该数量工具调用，避免窗口紧张时一轮 4 个工具把预算打穿。**Round 23 增加轮内历史压缩**：`compactToolHistory`（live tokens > `max(remaining/2, 2048)`）、`keepRecentToolResults=2`、`oldToolResultCharLimit=clamp(resultCharBudget/4, 300, 1200)`；Kotlin `WebToolHistory.compactOldToolResults` 把更早的工具结果截为 excerpt+marker（保留最近 2 条、保持 tool_use/function_call id 与顺序），`agentLoop` 每轮开始时执行并记 `tool_history_compacted`。**Round 19 增加 `turnResultCharBudget`**（整轮累计结果字符预算：`resultCharBudget × 2`，钳 4000–24000；未知窗口为 `null` 表示沿用旧无上限）：`agentLoop` 每轮按上一次结果实际长度扣减，耗尽后本轮后续工具调用不执行（`BUDGET_EXCEEDED`）。仍不做轮内摘要；压缩摘要作为 system 插在系统提示之后，必然改变前缀（预期行为）。**缓存观测已具备**：每次请求（含压缩后的首个请求）的命中 token 由既有链路持久化到消息 `tokens_cache_hit`，`ContextStats` 汇总为 `usageCacheHitTokens` 并由 Rust `context_stats` 计算 `usageCacheHitRatio`；真实 key 长对话 A/B 仍未做。 | `crates/chat-runtime/src/tool_policy.rs`（`tool_turn_budget`）；Kotlin `TurnToolPolicy.kt` 的 `toolTurnBudget`/`toolTurnBudgetAllowsTools` + `AgentHarness.kt` 的 `ToolTurnBudget` + `WebToolLoopParts1.kt` 的 `turnBudget` 回调 + `SearchAugmentation.kt` 的 `resultCharBudget` + `ChatViewModelPartsStreamAttempt.kt` 传入 `contextStats.windowTokens/usedTokens` 与 `liveToolHistoryTokens(history)`；`ChatViewModelPartsContextStats.kt`、`ChatViewModelPartsCompaction.kt` 仍在宿主侧。影响：极端长网页 + 大历史时仍可能触发上下文超限（预算为近似保护）；压缩后的首轮费用上升。见 §10.9。 |
| G15 | 已修 | **文案/注释陈旧**（§10 已修正 `ChatViewModel.kt` 头部注释）：`ChatViewModel.kt:68` 仍写「本期不带 tools…无需回传 reasoning_content」，与现行工具/思考逻辑矛盾，易误导后续维护与审计。 | `ChatViewModel.kt:62-69`。 |

## 5. 策略选项与对比

| 维度 | A 会话级冻结 + 明确「新对话生效」+ 一键新开（现状强化） | B 轮次级工具集合 + 上下文稳定化（无分段 UI） | C 显式分段/恢复点：工具状态变更即开新段 |
|---|---|---|---|
| 用户心智 | 最清晰：本对话工具「创建时定死」；想改就新开 | 「下一条用新设置」，但旧消息与当前工具的关系需解释 | 清晰且连续：从某条起是新工具设置，旧消息属于旧段 |
| 中途开关 | 不允许原地改（搜索/生图等契约项）；思考/会话记忆例外，下一条生效 | 允许任意开关，下一条/下一轮生效；UI 需标注「本轮已发出的不算」 | 允许；开关动作产生分段边界与提示；旧段保持不变 |
| 缓存/费用 | 段内最稳；换能力需新会话，代价是一次性的上下文丢失而非重复 prefill | 每次开关都改 `tools`/说明 → 当轮全前缀未命中；频繁切成本高；固定声明 + `tool_choice:none` 仅在部分场景可缓解 | 段内稳定；跨段首轮全前缀未命中一次，之后新前缀可继续命中；比 B 可控 |
| 上下文正确性 | 高；但需修 G1–G6 才能兑现「同会话=同工具」 | 高（配对/历史合法），但 thinking/tools、`system` 注入、历史渲染必须一并修，否则仍 400/失配 | 高；最多「旧历史用了旧工具」，由段边界与运行时说明解释，配对不变 |
| 实现成本 | 低：快照已有；补快照完整性、UI 文案、一键新开、迁移即可 | 中高：要动冻结门控、每轮历史渲染、reasoning 回放、缓存排序；仍需 UI 语义 | 中：A 的快照 + 分段表/消息段号 + 分段 UI + 分段迁移；请求链路基本复用 |
| 迁移风险 | 低 | 中高（放开冻结会改变现有行为，长会话费用不可控） | 中（v1 快照升级、旧会话补段；可灰度） |
| 适合阶段 | **P0 立即落地** | 不建议单独上线；其稳定化规则作为公共底座 | **P1 产品化方向**（尤其是想要「保留上下文又改工具」时） |

**为什么不推荐纯 B 作为唯一方案**：协议上允许，但把「工具表变化 → 整段前缀失配」的成本完全暴露给用户，且 `thinking + tools` 要求历史 `reasoning_content` 完整回放、Anthropic 同轮要保留 thinking，任一处没修就会 400；用户也看不到「旧回答用了旧工具」的边界。纯 B 只有在这类平台（如官方 demo 的纯服务端工具、历史不带工具块）才简单，本 App 同时支持客户端工具、thinking、Anthropic/OpenAI 多协议，不适合。

## 6. 推荐方案：A 为立即落地，C 为演进，B 的稳定化规则全程复用

### 6.1 组合与阶段

- **P0（保留冻结，补齐契约与反馈）**：
  1. 新会话继续冻结；把快照升级为「契约 v2」：除三项工具能力外，记录**路由指纹**（provider、baseUrl 规范化后的 endpointId、wire model、api style）、**工具目录哈希**、`policy`（联网模式/生图是否按意图/记忆作用域）与 `origin`（created/migrated/segment）；运行期检测到路由/模型/协议变化时，要么把该会话视为「契约已过期」引导新开/新段，要么显式确认后再发（不得静默继续）。
  2. 「新建/切换会话」和「一键新开并应用当前工具设置」做成显式入口；冻结的开关不只置灰，要点按弹出说明和动作。
  3. 修复 G4（OpenAI 兼容通道在带 tools+thinking 时回放历史 `reasoning_content`；缺失且无法保证时本轮禁用工具并提示）、G5（Anthropic 同轮工具循环保留 thinking+signature+text+tool_use 完整内容）、G2（Anthropic 每轮工具说明改放尾部 / 或按段稳定，不再塞进 system）、G8（记忆门控单一真相，快照不允许时隐藏/禁用开关并给原因）、G11/G12（明确显式生图与自动工具边界；损坏快照提供「重建契约」按钮；legacy 首次打开时按当前设置生成契约）。
- **P1（分段，满足「保留上下文又改工具」）**：工具设置变更（联网/生图能力、模型/协议）→ 在**下一条消息**处新建 segment，保存新契约与工具目录哈希；消息列表插入分隔线；旧段历史原样保留（只保留文本 + 已回传的 `read_link` 块）。工具声明只在 segment 内稳定；`read_url` 这类「随最新消息有无 URL」的声明也改为段级/能力级稳定（或接受其小范围失配并实测）。
- **不做**：无提示的逐条即时切换；不删除/改写旧 tool 消息来「清理」上下文；不把历史 `tools` 声明塞进文本假装可用。

### 6.2 数据模型（建议）

```text
AgentSessionSnapshotV2 {            // conversations.agentSession 或 segments 表
  schemaVersion: 2
  origin: "created" | "migrated" | "segment"
  createdAt
  route: { providerId, endpointId, wireModelId, apiStyleId }
  enabledToolIds: ["web_search" | "image_generation" | "cross_chat_memory"]
  policy: { webSearchMode: "manual" | "automatic" | "off",
            imageToolExposure: "intent" | "always" | "off",
            memoryScope: "conversation" | "off" }
  toolCatalogHash: "<canonical JSON of tools per protocol, sorted stable>"
}
ConversationSegment { id, conversationId, index, startMessageId, agentSessionJson, createdAt }
TurnToolSnapshot {                   // 每次用户发送一行；重试/多步循环复用
  turnId, conversationId, segmentId, userMessageId, assistantMessageId,
  routeFingerprint, protocol, thinkingEnabled, reasoningEffort, searchSwitchOn,
  effectiveToolIds[], declaredToolNames[], toolCatalogHash,
  memoryInjected: bool, memoryHash: string?, webOutcome?: string, createdAt
}
```

- `enabledToolIds` 是「本段允许的能力」，`effectiveToolIds` 是「本段每个请求实际声明的工具」（受路由、意图、预算影响）；二者分开记录才可解释「快照说能联网，为什么这轮没搜」。
- 不改变 `messages` 表角色（仍只有 user/assistant）；轮内工具调用不落消息历史，`TurnToolSnapshot` 只记录审计/复现所需的 ID 与哈希（如需回放完整轮内历史，可另存压缩日志，不入请求）。

### 6.3 请求构造规则（与 DSH/官方约束逐条对齐）

1. **一段一契约**：segment 内 `tools` 的集合与顺序、系统提示的稳定部分保持字节一致；所有每轮变化的说明（联网阶段、生图说明、运行时状态、时间注记、模型切换说明）作为尾部 `system`（OpenAI/DeepSeek Chat Completions 支持 mid-conversation system）或最新 user 的尾注（Anthropic 原生格式）追加，绝不进头部 system。删掉 Anthropic `with_tool_system` 把工具说明并入 system 的做法；如必须放 system，则固定在段首并随段变更。
2. **工具声明稳定优先**：图片工具建议在「能力允许的段」内始终声明（`imageToolExposure:"always"`），由尾部说明 + 执行器按意图/预算 gate（非图片请求也声明会多花约 100–200 token，需实测与缓存收益比较）；或至少把生图轮的工具表变化纳入接受成本。`deepseek_read_url` 可随段稳定声明，避免「有没有 URL」导致工具表抖动。联网仍是段级开关：官方不允许只关搜索而保留读链又可缓存（要么改 tools，要么 `tool_choice:none` 连读链一起关），按段变更最干净。
3. **配对不变式**（贯穿所有协议）：
   - 每个 assistant tool call 必须紧跟对应结果；未知工具、重复 ID、参数截断、预算耗尽、用户中途关闭都生成配对的 error/blocked/disabled 结果（现状已满足，保持）；中断/取消也不删除已生成的调用，未完成的轮次不落请求历史。
   - 撤回工具时**不删除**先前轮次的调用/结果；保留并追加尾注说明（当前 `runtimeInstruction` 已含 `webBudgetExhausted`、`configured_but_disabled_by_user` 等，可保留并细化）。
4. **思考与工具**：
   - OpenAI 兼容 + tools + thinking：历史中每个有 `reasoning_content` 的 assistant 都带上它（本地 `reasoning` 已落库）；历史上缺失 reasoning 且无法确认服务端接受时，本轮去掉 `tools`（纯文本/无工具）或要求新段/新对话，绝不带着 tools 硬发（官方会 400）。`toolChoice:none` 也可作为「声明不变但禁用调用」的降级，但需确认该模型/协议下的 thinking 兼容。
   - Anthropic 同轮续写：assistant 消息按「thinking 块（带 signature）→ text → tool_use」原始顺序回传；至少保留本轮 thinking。历史轮次：对 DeepSeek 官方扩展通道按官方 demo **不回传历史 thinking/签名**（消除 G6 的开关失配与冗余 token）；原生 Anthropic 另按 Claude 规则处理（当前 `deepSeekExtensions=false` 已不保留，保持一致）。
   - 思考档位为「下一请求生效」参数，不新建段；但若从「无 tools」段切到「有 tools」段，需确保历史 reasoning 回放能力已满足（G4）。
5. **记忆**：把「本轮注入的记忆文本」按轮持久化（`memoryHash`/可选原文），下轮重建时**原样重放**，使上一轮请求的前缀也命中；关闭记忆只停止后续注入，不追溯改写旧消息、旧段。若产品要求「关闭即从上下文彻底移除」，则必须在关闭时开新段并接受重算，同时在 UI 明说。
6. **缓存断点与观测**：保留每轮记录 `toolsHash`、`systemHash`、历史末尾 hash；命中率变化时可在诊断日志区分「工具变更 / system 变更 / 历史末尾变更 / 压缩 / 模型切换」。Anthropic 原生 `cache_control` 断点仍打在稳定历史末尾，尾部注记在断点之后。

### 6.4 UI 与文案（具体到控件）

- **工具状态面板/「本对话工具」摘要**（设置页或输入面板的 THINKING 页顶部）：显示「联网：开（本对话创建时已固定）」「生图：自动（图片请求时可用）」「跨对话记忆：可检索」；被冻结/不支持的开关显示不可拨 + 原因，不呈现可拨但无效的假开关。
- **点击被冻结的开关**：不静默无反应；弹出选择：`新开对话并应用`（P0，默认）/ `从下一条起启用（新分段）`（P1）/ `取消`；说明「本对话已有的联网/不联网回答不会改变」。
- **思考档位**：保留可调，说明文案改为「对下一条消息生效；已生成内容不变」；运行中改动不重发当前轮。模型行：P0 就弹确认「切换模型会改变工具与缓存，建议新开对话」，提供「新开对话并切换」；P1 改为新分段。
- **分段分隔线**：在消息列表对应 user 上方显示「已开启联网搜索 · 从这条起生效」「已切换模型至 …」「思考档位：高（此后生效）」；同时保留旧段宽容说明。
- **本轮工具徽标**（可选）：在用户消息/回答头部小字「本轮：联网 + 生图」，数据来自 `TurnToolSnapshot`；方便用户理解「为什么上一条能搜、这条不能」。
- **记忆**：会话开关只在有效路径上展示；若快照或全局不允许，隐藏并显示「本对话创建于跨对话记忆关闭时，需新开对话启用」；文案补「关闭只影响后续消息，旧消息不追溯删除」。
- **异常提示**：`agentSessionInvalid` 时显示 banner「本会话工具配置损坏，已切到纯文本；新开对话可恢复」+ 重建按钮；legacy 首次打开时后台迁移并提示一次。
- **不要**在普通聊天流里常驻「缓存已失效/费用将上升」的警告；只在新段确认弹层用一句「会重新建立缓存，首条可能更慢/更贵」作为高级说明。

### 6.5 迁移

1. **DB**：新增 `conversation_segments` 与 `turn_tool_snapshots` 表（Room migration；新表可空/默认值，旧库无损）；`conversations.agentSession` 保留为「当前段契约」以兼容旧读取路径。
2. **v1 → v2**：打开/发送时若解析到合法 v1：保留 `enabledToolIds` 与 origin 标记；`route` 用**创建时快照里的 provider/model/apiStyle + 当前匹配的 endpoint** 填充（v1 已存这三项）；`policy` 按 enabledToolIds 推导（`web_search`→manual/automatic 由当前路由决定但写入策略；`image_generation`→intent；`cross_chat_memory`→conversation）；创建 segment 0。
3. **legacy（空列）**：首次打开或首次发送时按**当前**设置冻结为 segment 0 并写库（记 `origin:"migrated"`）；在旧会话里此刻的联网/生图/记忆状态被固化，发布说明写清「旧会话升级后工具设置将固定，如需更改请新开对话」；导入的备份同样在打开时迁移。
4. **损坏快照**：继续 fail-closed，不自动解冻；UI 提供「重建工具契约」→ 以当前设置生成新段/新契约并记录审计；原串保留在备份中。
5. **导出/备份/分叉/导入**：`Backup` 已带 `agentSession`（`data/Backup.kt:110-111`），补充导出 segments 与 turn snapshots（或按需只导出 contracts）；分叉复制当前段及之后段；外部导入的 `agentSession=null` 走第 3 条迁移。
6. **回滚**：旧版本读新库时 `agentSession` 仍是旧格式字段可忽略；新字段仅在新表；若需要回滚开关，保留 v1 读取路径一个版本周期。

### 6.6 测试与验收

- **契约/计划单测**：v2 计划在三种工具 × 路由/模型/协议组合下的 `enabledToolIds`/`route`/`toolCatalogHash`；v1→v2、legacy→v2、损坏→fail-closed + 重建；分叉/导入/备份往返；快照过期检测（改模型/改协议/改 endpoint）。
- **请求黄金测试**（序列化级）：同一段内两次请求的 `system`、`tools` 顺序与声明字节一致；生图意图切换只改变尾部说明/参数（若采用 always-declare）或只改变段首；记忆开/关只影响新段或新尾注；thinking 开关不改变 DeepSeek 官方扩展通道的历史思考（按推荐改为不回传）且原生 Anthropic 仍保留所需块。
- **工具循环**：中途关联网 → 已发出的调用得到配对 disabled 结果，下一轮 tools 去掉且尾注准确；预算耗尽；重复/空白 ID；未知工具；生图后撤回；全部现有 `WebToolLoop`/`AgentHarness` 用例回归。
- **思考/工具协议测试**：OpenAI 兼容带 tools+thinking、历史含 reasoning → 请求里每个 assistant 带 reasoning_content；历史缺 reasoning → 本轮工具被禁用并提示（或无 tools）；Anthropic 同轮续写 assistant 块顺序为 thinking→text→tool_use 且 signature 保留；模拟服务端 400 的降级路径。
- **兼容实测（真机/模拟器需另行排期）**：官方 DeepSeek Anthropic 通道生图工具 + thinking 开启/关闭；官方 OpenAI 兼容通道带 tools + thinking 多轮；第三方网关；legacy read_link 回放。（本轮不操作设备。）
- **缓存回归**：长对话（≥20 轮）分别做「无切换」「切一次思考」「切一次联网（新段）」「交替生图/普通提问」「开/关跨对话记忆」，对比 `prompt_cache_hit_tokens` 与 `cacheHitRatio`、首 token 延迟、费用；记录 `toolCatalogHash`/`systemHash` 变化点，验证「只有预期位置失配」。
- **UI/无障碍**：被禁用开关均有说明与可执行替代路径；分段线可被读屏朗读；弹层焦点与返回键；记忆开关不出现「可拨但无效」。
- **验收门槛**：同一段、无工具设置变化的连续两轮，`tools` 与 `system` 稳定部分字节一致；带 tools+thinking 的用例不再 400；损坏/legacy 有明确出口；任意开关变更都有「何时生效」的可见文案。

### 6.7 建议实施顺序

1. **P0-a**：修 G4、G5、G2（协议正确性与 Anthropic system 稳定化）——风险最高、改动局部。
2. **P0-b**：契约 v2 + 路由指纹/过期检测 + 记忆门控统一 + 生图边界（G1、G8、G11）。
3. **P0-c**：UI 解释 + 一键新开 + 记忆/思考/模型提示 + 异常 banner（G7、G9、G12）。
4. **P1-a**：分段表、分段 UI、工具/模型变更开新段、记忆按轮持久化回放（C + G10）。
5. **P1-b**：图片工具 always-declare / `tool_choice` 降级 / 工具目录稳定化的缓存实测与灰度（G3）；以命中率与 400 率作为发布门槛。

## 7. 需要用户拍板的问题（3 个，附建议默认）

1. **对话中途改工具（联网/生图能力、模型/协议）希望怎么生效？**
   - 选项：① P0 不允许原地改，点击即引导「新开对话并应用」；P1 再允许「从下一条起新分段」；② 直接做新分段（C）；③ 逐条即时生效（B，不建段）。
   - **建议默认：① → ②（P0 新开对话，P1 新分段），不做 ③**。理由：保住缓存与可控性，同时最终仍能给「保留上下文改工具」的体验。
2. **思考档位与「OpenAI 兼容 + tools + thinking」怎么处理？**
   - 选项：① 允许中途改档，下一条生效；同时修复历史 `reasoning_content` 回放，缺 reasoning 时本轮禁用工具并提示；② 思考档位随会话冻结，改档需新开；③ 允许改但该组合禁用工具（只发纯文本）。
   - **建议默认：①**。若 P0 想快速止血，可先上 ③ 作为短期保护、并行做 ①。
3. **「关闭跨对话记忆」和「显式生图」的语义边界？**
   - 选项：① 关闭记忆只影响后续注入，不追溯删除旧消息/旧段；已注入的旧轮次照旧保留在历史（建议）；显式「生图模式」不算会话工具契约，始终可用，仅自动生图工具受契约约束；② 关闭即从下一轮起重建历史、移除旧记忆痕迹（缓存重算）；显式生图也纳入契约冻结。
   - **建议默认：①**。理由：符合「历史不可变、只追加」的缓存/审计原则；显式生图是用户直接动作，与模型自主调用工具应分开管理。

## 8. 未验证项与限制

- **代码行号**：基于 2026-12-31 工作树；`ChatScreen.kt`、`InputPanels*`、`GptToolPanel.kt`、`ChatModels.kt`、`ContextStats*` 等正在被并行 UI 任务修改，合并后需按符号名重新定位。
- **G4 实际触发面**：官方文档要求已确认；本仓库现已回放 `reasoning_content` 并在历史缺失时禁用工具 + 提示。官方 DeepSeek 默认走 Anthropic 通道，显式选 OpenAI 兼容或第三方网关是否严格 400 **仍未用真实 key 实测**。
- **G5 服务端恢复**：本仓库现已保留完整 assistant content（thinking+signature+text+客户端 tool_use）；是否仍会触发服务端恢复、以及真实 key 下行为 **未实测**。
- **G6 历史思考是否计费/影响缓存**：文档称历史思考不进入后续上下文，本仓库实际仍把它放在 assistant content 中发送；服务端是否忽略、是否计入输入 token/缓存前缀 **未验证**，以实测为准。
- **G2/G3 缓存损失幅度**：G2 已把 Anthropic 工具说明移出 system（§10.7）；G3 的「图片工具按 intent 逐轮暴露 / Flash 图片轮切路由」在当前 HEAD 已消除（Round 14 审计：`image_tool_enabled` 只随配置/路由，Flash 文本轮与生图轮同为 `FLASH_BRIDGE` 且都声明 `generate_image`）。剩余逐轮变化来自 URL/联网开关/`textOnly`/G14 预算/工具次数/G4 缺 reasoning/prefix-omit，仍可能改工具表；未跑真实长对话 A/B，需按 §6.6 用 `prompt_cache_hit_tokens` 实测后再决定进一步稳定化（如 URL 仅执行期拒绝、`tool_choice` 降级等）。
- **DSH 旧工具回放**：preset 切换后旧工具调用在新 preset 下的实际回放/展示只做了源码与文档核对，未做 UI 实测；`ptc` 是否暴露 `cordis_inspect` 未在 patch 中找到。
- **官方网页/App 开关**：未找到 chat.deepseek.com/App 的官方技术文档；demo 与官方文档只能作为代理证据；官方 FAQ 为 SPA，未抓到条目。
- 外部链接与价格均为 **2026-12-31 访问口径**，模型名、价格、缓存规则可能随版本变化；引用时请保留访问日期。

## 9. 参考

**本仓库（相对 `D:\Codes\Simple_Chat_R`）**

- `app/src/main/java/com/simplechat/app/data/AgentSession.kt`
- `app/src/main/java/com/simplechat/app/ui/chat/TurnToolPolicy.kt`、`RequestOverheadEstimate.kt`、`AgentHarness.kt`（在 `net/`）、`WebToolLoop.kt`、`WebToolLoopParts1.kt`、`ChatApi.kt`、`AnthropicRequestBuilder.kt`、`RequestOrdering.kt`、`ContextUsage.kt`
- `app/src/main/java/com/simplechat/app/ui/chat/ChatViewModel*.kt`（`Conversation` / `Settings` / `Request` / `Stream` / `StreamAttempt` / `ContextStats` / `Compaction` / `Attachments` / `Images`）
- `app/src/main/java/com/simplechat/app/net/SearchAugmentation.kt`、`net/Provider.kt`、`db/Entities.kt`
- `crates/chat-runtime/src/agent_session_plan.rs`、`web_search_state.rs`、`tool_policy.rs`、`search_route.rs`、`anthropic_request.rs`、`anthropic_content.rs`、`request_ordering.rs`、`p13_states/chat_agent_session_state.rs`
- `docs/ARCHITECTURE.md`（工具链与请求装配概览）

**DeepSeek 官方（访问 2026-12-31）**

- Thinking Mode — https://api-docs.deepseek.com/guides/thinking_mode/
- Tool Calls — https://api-docs.deepseek.com/guides/tool_calls/
- Web Tools — https://api-docs.deepseek.com/guides/web_tools/
- Using the Anthropic API — https://api-docs.deepseek.com/guides/anthropic_api/
- Context Caching — https://api-docs.deepseek.com/guides/kv_cache/
- Models & Pricing — https://api-docs.deepseek.com/quick_start/pricing/
- Build a Chatbot — https://api-docs.deepseek.com/guides/build_a_chatbot/
- chat-demo 仓库 — https://github.com/deepseek-ai/chat-demo （`src/services/chat/store.ts`、`reply.ts`、`settings.ts`）
- DeepSeek-R1 README（网页 DeepThink/搜索 prompt 的历史说明）— https://github.com/deepseek-ai/DeepSeek-R1

**DSH 本机安装（只读）**

- `P = C:\Users\陈岸\AppData\Local\Programs\DeepSeek Harness\resources\app.asar\dsh\node_modules\@deepseek-ai\`
- `P/dsh-web-app/presets/{standard,ptc,chat,minimal,cordis}.patch.yml`、`P/dsh-web-app/README.md`
- `P/dsh-agent-preset-registry/src/index.ts`、`README.zh.md`；`P/dsh-agent-preset/README.zh.md`
- `P/dsh-tools/README.md`、`P/dsh-plan-mode/README.zh.md`、`P/dsh-compaction/src/tool-pairing.ts`、`P/dsh-compaction-basic/README.md`、`P/dsh-session/README.md`
- `P/dsh-llm/src/content.ts`、`P/dsh-llm/src/types.ts`、`P/dsh-agent-loop/src/agent.ts`
- 版本：`P/dsh/package.json` = `0.4.0-rc.2`；profile `C:\Users\陈岸\.dsh\profiles\desktop\cordis.patch.yml`（未覆盖内置 preset，默认 `standard`）

## 10. 用户决策与已实施：高频控制 live，其余工具冻结（task-17）

> 2026-12-31 后续实施。用户拍板：“主要是联网、改模型、调挡位是高频操作，其他的工具调用可以冻结，这三个得处理好，要让用户无感。”
> 因此 **§4.2 的 G1/G7/G9、§5/§6 的“联网随会话冻结、改设置需新开对话或新分段”建议被本节取代**；G2–G6、G8、G10–G15 的协议/缓存/记忆/生图结论仍有效。
> 用户可见行为速查见 [`docs/LIVE-CONTROLS.md`](LIVE-CONTROLS.md)。

### 10.1 已生效语义

| 控制 | 生效时机 | 口径 |
|---|---|---|
| **联网搜索** | 拨动后的**下一条消息**（同轮首个正文前拨动仍按既有规则作废重发） | live：显示、可拨性、请求工具声明、上下文/费用估算全部由当前模型/协议/profile/开关重算，不读会话快照 |
| **改模型** | **下一条消息** | live：不重建会话、不重建快照；搜索路由与联网开关可用性随新模型/协议重算；思考档位按 `resolveReasoningEffort` 就近钳制；历史不因换模型被改写 |
| **思考档位** | **下一条消息** | 保持原 live 语义；运行中改档不重发当前轮；不新增阻挡 UI |
| **图片生成 / 跨对话记忆** | 仍按会话创建时快照 | 继续冻结（`imageGenerationAllowed`、`TOOL_CROSS_CHAT_MEMORY` 门控保持原样） |

`AgentSessionSnapshot.enabledToolIds` 仍会记录创建时的 `web_search` 位，但**只作历史溯源**，`AgentSessionSnapshot.allows(TOOL_WEB_SEARCH)` 不再被任何请求/显示/统计路径调用（仅 `AgentSession` 自身测试仍验证序列化与解析）。

### 10.2 实际改动

**Rust**

- `crates/chat-runtime/src/web_search_state.rs`：
  - `can_toggle = supports && !automatic`（去掉 `tools_frozen`）；
  - `automatic = route == SearchRoute::Automatic`（不再看快照）；
  - `live_switch = activeProfileId == routeProfileId && manualSwitch`（保留 profile 归属规则：请求绑定在某个 profile 上时，不认另一个 profile 的开关）；
  - `effective = automatic || (supports && live_switch)`；
  - `snapshotAllowsWebSearch` 入参保留为兼容字段但显式忽略（注释说明），未改函数签名、未新增/修改任何 UniFFI 导出，因此未重新生成绑定。
- `crates/chat-runtime/src/agent_session_plan.rs`：仅模块/常量/注释更新（明确 `web_search` 位只作历史记录，不再门控；`image_generation`/`cross_chat_memory` 仍冻结）。`plan` 逻辑与输出不变，生成快照的既有测试保持通过。
- `crates/chat-runtime/src/web_search_state_tests.rs`：重写为 live 口径，覆盖：冻结快照 `false` 不阻止手动开关/不锁可拨性；冻结快照 `true` 不能自行开启；自动搜索不被快照关闭且不可拨；profile 归属；模型/协议变化后 route 重算（Flash→自动搜索→Responses→OpenAI→Pro；`gpt-5-search-api` 切协议）；独立搜索 API 与无路由；非法输入。

**Kotlin**

- `net/AgentHarness.kt`：`webSearchPlan` 去掉 `snapshotAllowsWebSearch` 参数与 wire 字段；注释改为 live 口径。
- `ChatViewModelPartsSettings.kt`：`webSearchStateImpl` 不再传快照；`liveSearchSwitchImpl`/`toggleWebSearchImpl` 注释与守卫按新 `canToggle`（仅“路由不支持 / 自动搜索”会挡住）。
- `ChatViewModel.kt`：`automaticWebSearch` / `effectiveWebSearch` / `canToggleWebSearch` / `agentSession` / `toolsFrozen` 注释更新；`toolsFrozen` 保留但仅表示“会话带冻结契约（图片/记忆仍受约束）”，不再用于联网；修正 `ChatViewModel` 头部陈旧的“不发送 reasoning_content”注释（G15）。
- `ChatScreenParts3.kt` / `InputPanelsParts1.kt`：`ThinkingPanelContent` 移除 `toolsFrozen` 参数；联网行与开关 `enabled = !automaticWebSearch`，不再被会话冻结禁用；未新增任何解释文案。
- `ChatViewModelPartsConversation.kt`：会话冻结注释更新（`web_search` 位仅历史记录；图片/记忆仍冻结）。
- **移除 `webSearchAllowed` 整条门控链**（不留“永远为 true”的假参数）：
  - `TurnToolPolicy.kt`：`TurnIntentContext` 与 `estimateToolContext` 去掉 `webSearchAllowed`；`automaticSearch = isOfficialOpenAiEndpoint(baseUrl) && usesAutomaticOpenAiSearch(wireModelId, apiStyle)`，即完全跟当前模型/协议；`imageGenerationAllowed` 保留并仍由快照给出。
  - `ChatViewModelPartsStream.kt`：不再向 `TurnIntentContext` 传 `webSearchAllowed`；`imageGenerationAllowed` 仍取 `agentSession.allows(TOOL_IMAGE_GENERATION)`。
  - `ChatViewModelPartsContextStats.kt`：`StatsInput` 去掉 `webSearchAllowed`；两处构造与 `estimateToolContext` 调用同步；`imageGenerationAllowed` 保留。
  - `RequestOverheadEstimate.kt`：`estimateToolContext` 去掉 `webSearchAllowed`，内部只用共享 `TurnToolPolicy`。
- **未改** `anthropic_request.rs` / `anthropic_content.rs` / `ContextUsage.kt` / `toolHistoryModelIdImpl` / 记忆/图片门控 / 历史 tool 块清理逻辑（历史投影收敛由 lead 另行实施）。

**测试（androidTest / JVM）**

- `app/src/test/.../net/WebSearchStateTest.kt`：按新签名更新，新增 live 路径（冻结不再参与、自动搜索锁、切模型重算、不支持路由不可拨）。
- `app/src/test/.../ui/chat/TurnToolPolicyTest.kt`：删除“冻结会话未允许自动搜索时不自动联网”，改为“自动搜索跟随实时模型/协议路由且不受快照门控”，并覆盖 `gpt-5-search-api` 换协议、Responses Native 手动开关开/关。
- `app/src/test/.../ui/chat/RequestOverheadEstimateTest.kt`：未改（签名兼容）。
- **androidTest**：`AgentSwitchRegression.kt` 原来用无快照的 legacy 会话，现改为**带冻结快照且不含 `web_search`** 的会话，仍断言 17 轮、16 种模型×联网状态转换全部按 live 生效（切换后 wire tools、回复模型、持久化与可见状态一致）——直接锁定“冻结快照不再挡联网/不决定工具”。grep 其余 androidTest（`DeepSeekLiveRegression`、`DataIntegrityRegression`、`HistoryShellRegression`、`ServiceConfigUiRegression` 等）未发现依赖“冻结后联网不可拨/请求被禁用”的断言；`DeepSeekLiveRegression` 创建的是 legacy 会话且只读写 `webSearch`，不受影响；`DataIntegrityRegression` 仅验证快照原样持久化/迁移，与门控无关。

### 10.3 实际执行的验证（2026-12-31，工作树）

- `cargo test -p chat-runtime web_search_state`：5 passed（`malformed_input_is_rejected`、`independent_search_supports_manual_switch_and_absent_route_disables_toggle`、`manual_switch_only_counts_on_the_request_profile_and_ignores_frozen_snapshots`、`automatic_search_is_live_and_cannot_be_suppressed_or_toggled_by_a_snapshot`、`route_is_recomputed_when_the_model_or_protocol_changes`）。
- `cargo test -p chat-runtime agent_session`：11 passed（含 `agent_session_plan` 既有快照计划测试）。
- `cargo test -p chat-runtime tool_policy`：4 passed。
- `cargo test -p chat-core-ffi routing_helpers`：1 passed（`web_search_state_plan` FFI 用例；未改导出）。
- `./gradlew :android-app:compileDebugKotlin :android-app:compileDebugAndroidTestKotlin`：BUILD SUCCESSFUL。
- `./gradlew :android-app:testDebugUnitTest --tests ...`：`WebSearchStateTest` 4/4、`TurnToolPolicyTest` 7/7、`RequestOverheadEstimateTest` 4/4 通过；相关回归 `AgentSessionTest` 10/10、`AgentSessionPlanTest` 4/4、`AgentLoopResilienceTest` 11/11 通过。`ContextUsageTest` 当时 15/16（`outgoingToolHistoryTokens` 已因历史投影改为 0 而测试未同步），已在 §10.5 的历史投影改动中更新并通过。
- 未操作真机/模拟器；androidTest 只做编译，未在设备上运行。

### 10.4 剩余风险与未做项

1. **G4（已修，代码/单测；真实 key/网关未实测）**：OpenAI Chat Completions + `tools` + thinking 现在会在历史中回放每个 assistant 的 `reasoning_content`；任一实际发送的 assistant 缺可回放 reasoning 时，本轮工具全部关闭并弹出说明 banner（`openai_tools_disabled_missing_reasoning`），下一轮重新评估。`inherited`（编辑沿用）思考不算可回放 reasoning。实现见 §10.6。**仍需在官方 OpenAI 兼容端点与第三方网关上用真实 key 复测**；默认官方 DeepSeek Anthropic 通道不受影响。
2. **G6（已修，历史投影）**：lead 随后已实现“历史只保留最终回答正文”（见 §10.5）：`anthropic_request.rs` 的历史循环固定 `assistant_message(message, false, false)`，不再回放历史 thinking/search/签名 `read_link` 工具块；`outgoingToolHistoryTokens` 恒为 0；当前轮 `prefix` / `follow_up` 保持原样。已污染的历史在请求投影时自动清洗，不需要迁移数据库。
3. **G5（已修，代码/单测；真实 key 未实测）**：Anthropic 同轮工具续写现在保留 thinking + signature、text 与客户端 tool_use 的完整顺序；见 §10.6。仍需真实 key 复测，尤其 thinking + 客户端工具组合。
4. **缓存/成本（既有 G2/G3 邻域）**：联网开关、模型切换、思考档位改动都会改变 `tools`/模型/尾部参数，下一次请求可能整段前缀未命中（官方缓存 best-effort）。本轮未做长对话 `prompt_cache_hit_tokens` A/B 实测；用户接受“下一条立即生效”的代价，但费用/首 token 影响应继续观测。
5. **`web_search` 快照位成为历史字段**：新会话仍按创建时状态写入 `enabledToolIds` 的 `web_search`；旧读取方若仍用 `allows(TOOL_WEB_SEARCH)` 做门控会误拦——本仓库已 grep 清除所有生产调用；后续如做快照 v2 建议将其改名为 provenance 字段或移除门控语义。
6. **自动搜索**：自动搜索模型恒开、开关不可拨（沿用现有路由语义）；切到自动搜索模型后无法手动关闭联网，属于预期产品行为而非本轮回归。
7. **未覆盖的设备验证**：`AgentSwitchRegression` 的“冻结快照 + live 切换”更新只通过编译，未在模拟器/真机执行；建议 lead 在设备验收阶段跑一遍。

### 10.5 后续加固：历史只投影最终正文（工具调用不进上下文）

> 触发：用户反馈“已经做到无感，但稳定性欠佳，仍有工具调用污染上下文”，并给出“联网搜索成功、模型却答无法搜索”的问题截图（本 App 会拦截该矛盾回答并显示守卫提示）。用户提出“工具调用不包含进上下文”，并询问官方是否有参考。

**官方依据**

- [Web Tools · Multi-turn](https://api-docs.deepseek.com/guides/web_tools/)：后续轮次只并入回答文本；历史搜索、打开页面和思考不进入后续上下文；只有 `read_link` 可凭 `signature` 恢复网页正文。历史工具块不是必须回传的。
- [chat-demo reply.ts](https://github.com/deepseek-ai/chat-demo/blob/main/src/services/chat/reply.ts) / [store.ts](https://github.com/deepseek-ai/chat-demo/blob/main/src/services/chat/store.ts)：官方实现连 thinking、search/open_page、无签名/失败 read_link 和客户端工具都不回放；仅额外回放带签名的 `read_link` 以跨轮恢复网页正文，且没有自定义客户端工具。
- [Tool Calls](https://api-docs.deepseek.com/guides/tool_calls/) / [Anthropic API](https://api-docs.deepseek.com/guides/anthropic_api/)：配对约束只在保留工具块时生效（OpenAI 的 assistant `tool_calls` 必须紧跟每个 `tool`；Anthropic 的 `tool_use` 必须紧跟含各 `tool_result` 的 user）。把整对工具块一起省略、历史只留 assistant `text` 完全合法；不能只删调用留结果，或反之。

**本仓库选择更严格的一档**：跨轮历史只留最终正文，**连官方 demo 回放的 signed `read_link` 也不留**。代价是旧网页正文不能跨轮解密复用，只能依赖当轮回答里的结论与引用；换来历史前缀不再随模型/联网开关/思考档位/`read_link` 有无而变化，消除了旧工具轨迹对模型的误导与配对/模型不匹配风险。当前轮内的多步工具循环（搜索→读链→回答、客户端工具、生图）仍按协议保留 thinking/工具块，并在同轮结束后丢弃。

**实现**

- Rust `anthropic_request.rs`：`plan` 遍历 `path` 的历史 assistant 时固定 `assistant_message(message, false, false)`（只输出 `text`）；`prefix` 分支仍按 `flash_extensions` / `keep_thinking` 构造本轮续写块；`follow_up` 不变。
- Rust `anthropic_content.rs`：`outgoingToolHistoryTokens` 恒返回 0（op/FFI 保留兼容）；当前轮临时工具历史仍由 `liveToolHistoryTokens` 单独计量。
- Rust `request_ordering.rs` / `p13_content/compaction_plan.rs`：新增 `contextExcluded` 行标记，`orderedOutgoingMessages`、模型切换来源与压缩候选一律跳过。
- Kotlin `ChatViewModelPartsStreamFinalize.kt`：联网矛盾守卫拦截答复时写入 `stopReason = "search_contradiction"`；`SearchConsistency.kt` 的 `isWithheldSearchAnswer` 同时识别新标记与旧版本的中英文守卫文案前缀；`RequestOrdering.kt` / `ContextCompaction.kt` 将布尔值传给 Rust。旧会话无需迁移：守卫提示只用于展示，不再作为 assistant 消息进入后续请求，也不会被压进摘要；`toolHistoryModelIdImpl()` 返回 null。
- 数据库里的 `timeline`、`sources`、引用仍保留用于展示、复制与导出；只是不再进入请求。

**“已经污染了的上下文”怎么办**

1. **旧工具块/思考/read_link**：无需清库。下一次发送时由新的历史投影自动剔除；旧会话时间线照常显示。
2. **被守卫拦截的本地提示**：新记录带 `stopReason` 标记，旧记录按守卫文案前缀识别，都在投影与压缩候选中自动排除，避免“守卫提示被当成上轮模型回答”二次污染。
3. **更早的坏回答正文**（未触发守卫、但模型已说错话或答非所问）：投影只清工具块，不会改写已存正文。可用现成的「重新生成 / 编辑重发 / 从该条新建分支」让新回答从干净历史重建；若整段历史已被带偏，新开对话或先做一次压缩/裁剪更稳妥。若旧摘要本身已被污染，需要重新生成摘要或新开对话（摘要就是压缩后的历史，本次不做自动摘要清洗）。

**验证（2026-12-31）**

- Rust：`cargo test -p chat-runtime anthropic` 29 passed（新增 `history_projection_sends_only_final_text_without_thinking_or_tool_blocks`、`prefix_keeps_current_turn_thinking_and_signed_read_link_blocks`，更新 outgoing token 用例）；`request_ordering` 5 passed（新增 `context_excluded_rows_never_enter_history_or_model_switch_source`）；`compaction_plan` 8 passed（候选排除 `contextExcluded`）。
- Kotlin：`SearchConsistencyTest`、`RequestOrderingTest`、`ContextCompactionTest`、`ContextUsageTest`、`AnthropicRequestBuilderTest` 定向运行通过（含历史纯正文、signed `read_link` 仅续写保留、守卫提示识别与排除、tool history token 为 0）。

### 10.6 协议修复：G4 历史 reasoning 回放 + G5 同轮完整 Anthropic content（Round 7；G4 于 Round 9 迁入 Rust 共享层）

> 触发：`完成所有任务为ios平台移植打好基础` Round 7。iOS 工具循环若要可用，G4/G5 是最后两项已知协议阻断；本轮先修代码并用 JVM 单测锁定，真实 API key 场景仍待 Mac/真机验收。

**官方依据（2026-12-31 重新核对）**

- [DeepSeek Anthropic API · Returning tool results](https://api-docs.deepseek.com/guides/anthropic_api/)：「When continuing tool calls in thinking mode, preserve and pass back the assistant's complete `content` array, including `thinking` and tool-use blocks. If thinking content is omitted, the service may recover it using the tool-call IDs; if recovery is required but fails, the request returns a `400` error. Do not rely on automatic recovery.」
- [DeepSeek Anthropic API · Tool Fields / Message Fields](https://api-docs.deepseek.com/guides/anthropic_api/)：`thinking`、`tool_use`、`tool_result` 均受支持；`search_result` 不支持；`server_tool_use` / `web_search_tool_result` / `web_fetch_tool_result` 仅用于服务端 web 工具流程。
- 多轮历史仍遵循 §10.5 的约定：跨轮只回放最终回答文本（不再把旧 tool_use/tool_result 塞回历史）；G4 回放的只是 OpenAI 兼容通道在 thinking+工具下要求的 `reasoning_content` 字段，**不是**工具调用轨迹。

**G4 实现（OpenAI Chat Completions + thinking + tools）**

| 位置 | 行为 |
| --- | --- |
| `crates/chat-runtime/src/prompt_assembly.rs`（**Round 9 迁入 Rust 共享层**） | `PromptMessageInput` 新增 `reasoning` / `timeline`（ReplyBlock JSON 字符串）；`PromptRequest` 新增 `apiStyle` / `thinkingEnabled` / `toolsWouldBeOffered`。`assistant_own_reasoning`：仅 assistant；优先拼接 `timeline` 中**非 inherited** 的 `thinking`；没有自有思考块且存在 inherited 块 → `None`（编辑沿用链不回放）；否则退回持久化 `reasoning`（空串视为缺失）。`g4_reasoning_plan` 只对 `apiStyle=="OPENAI"` 计算：输出 `reasoningByMessageId`、`sendableAssistantIds`、`missingReasoningIds`、`toolsDisabled`、`replayReasoning`。非 OpenAI Chat Completions 或 thinking/tools 不满足时为空/关闭。**Swift 通过现有 `promptPlan` FFI 直接复用同一判断。** |
| `ChatViewModelPartsRequest.kt` | `PromptMessageInput` 携带 assistant 的 `reasoning` 与 `ReplyBlocks.encode(timeline)`；`PromptPlanRequest` 传 `apiStyle=selectedApiStyle.name`、`thinkingEnabled`、`toolsWouldBeOffered`。`buildRequestMessagesImpl` 仅在 `promptPlan.replayReasoning` 时按 `reasoningByMessageId` 给 `OutMessageDto.reasoningContent` 赋值；返回 `OutgoingRequest(messages, g4ToolsDisabled, missingReasoningIds)`。Rust 的 sendable 过滤保证 inherited 链、被排除的守卫提示、未发送空消息都不会污染判断。 |
| `ChatViewModelPartsStreamAttempt.kt` | 用 `runtimeState().mayOfferTools()` 预先算 `toolsWouldBeOffered` 并传入 `buildRequestMessagesImpl`；Rust 返回的 `g4ToolsDisabled` 触发 `host.banner = R.string.openai_tools_disabled_missing_reasoning`，并把 agent loop 的 `runtime` 换成全 false 的 `AgentRuntimeState()`（本轮所有轮次不再声明/执行任何工具），下一轮重新评估历史。Kotlin 不再保留 reasoning 提取/guard 规则（原 `OpenAiReplay.kt` 已删除，归属回到 360 文件 / KEEP 187）。`AgentRuntimeState.mayOfferTools()` 仅是能力汇总（`net/AgentHarness.kt`）。 |
| `res/values*/strings.xml` | 新增 `openai_tools_disabled_missing_reasoning` 中英文说明，复用现有 `BannerBar` 可关闭提示。 |

**Round 9：G4 迁入 Rust 共享层（FFI 形状不变）**。`promptPlan` 的 JSON 请求新增可选字段：消息级 `reasoning`、`timeline`（`ReplyBlocks.encode(...)` 的 JSON 字符串），以及请求级 `apiStyle`（`OPENAI` 才启用 G4）、`thinkingEnabled`、`toolsWouldBeOffered`；响应新增 `reasoningByMessageId`、`sendableAssistantIds`、`missingReasoningIds`、`toolsDisabled`、`replayReasoning`。顶层导出数量不变（仍 258），Swift 直接调用现有 `promptPlan` 即可获得同样的 G4 决策；Kotlin 的 `OpenAiReplay.kt` 已删除，宿主只负责收集 `reasoning`/`timeline`、传入运行态 `toolsWouldBeOffered`、按 `toolsDisabled` 禁工具并展示 banner。旧调用方不传 `apiStyle` 时 G4 不启用，行为向后兼容。

**G5 实现（Anthropic 同轮工具续写保留完整 content）**

- `WebToolLoopParts1.kt`（`agentLoop`）：在流处理中记录 `thinkingIndices` / `textIndices`（来自 `BlockStart`）以及 `signatures`、`parts`；轮末按「thinking / text / 客户端 tool_use」的流式 index 排序构造 `contents: Map<Int, JsonObject>`，作为 `AgentModelTurn.blocks` 交给适配器：
  - thinking：`{type:thinking, thinking:<拼接后的文本>, signature:<拼接后的 signature>}`（空白文本跳过）；
  - text：`{type:text, text:<BlockStart+TextDelta>}`（空白跳过）；
  - tool_use：`{type:tool_use, id, name, input}`（`input` 从流式参数 JSON 解析，坏 JSON 退化为 `{}`，与旧适配器一致）。
- `WebToolLoop.kt`（`AnthropicAgentAdapter.appendToolTurn`）：assistant 消息的 content 直接取 `turn.blocks` 按 index 排序后的完整数组（只有手工构造且 `blocks` 为空时才回退到 tool_use-only 重建）；随后追加配对的 user `tool_result` 数组。`ChatCompletionsAgentAdapter` / `ResponsesAgentAdapter` 不使用 `blocks`，行为不变。
- 不发服务端 web 块（`server_tool_use` / `web_search_tool_result` / `web_fetch_tool_result`）到下一轮：DeepSeek Web Tools 多轮语义不要求回放；且 `ReplyBlock.SearchResult` 不含原始完整 wire 结构，重建有失真风险。若真实 key 测试显示某些组合需要它们，再单独设计保留原始块 JSON 的扩展。

**测试（本轮）**

- Rust `prompt_assembly`：`g4_plan_replays_own_thinking_or_reasoning_and_flags_missing_history`（自有 thinking 优先 / fallback / inherited-only / 非 sendable 排除 / 坏 timeline 回退）、`g4_plan_is_inactive_outside_openai_chat_completions_or_without_thinking_tools`（Responses/Anthropic/空 style、thinking 或 tools 关闭、无工具时不 replay）。
- Kotlin `OpenAiReplayTest`（5 项 FFI 契约，Round 9 重写）：`promptPlan` JSON 字段 `reasoningByMessageId`/`sendableAssistantIds`/`missingReasoningIds`/`toolsDisabled`/`replayReasoning` 的往返；自有 thinking/fallback/inherited-only 与缺失禁用；非 OPENAI/关闭 thinking 或 tools 时 G4 不活动；`ChatApi.defaultJson()` 下 `reasoning_content` 字段省略规则；`mayOfferTools` 能力组合。
- `AgentLoopResilienceTest.anthropicToolLoopReplaysCompleteAssistantContentInStreamOrder`：模拟 Anthropic 流（thinking delta + signature delta + text delta + client tool call），断言第二次请求的 assistant content 顺序为 `thinking → text → tool_use`，thinking 文本/`signature` 正确，tool_use id/name/input 正确，user 的 `tool_result.tool_use_id` 配对。
- 全量 JVM 结果见 [ARCHITECTURE.md](ARCHITECTURE.md) §6；设备回归（22 套）见同一节。

**剩余风险（诚实保留）**

1. **未用真实 API key 实测**：官方 DeepSeek OpenAI 兼容端点、第三方网关、Anthropic 客户端工具 + thinking 组合均未跑真网；本轮只按官方文档 + 单测验证。尤其要实测：① 带历史 reasoning 的 OpenAI Chat Completions 多轮是否 200；② 历史缺失时本轮禁工具 + banner 后是否仍正常回答；③ thinking + 客户端工具同轮续写是否不再 400。
2. **旧数据/编辑链的代价**：历史中只要有任一实际发送的 assistant 缺少可回放 reasoning，OpenAI+thinking 工具就会整轮禁用并提示；这比冒险发半套历史安全，但用户可能看到「联网暂不可用」。下一轮重新评估，若缺失持续存在则需对历史做修复/清理策略（不在本轮）。
3. **当前轮工具循环内**：`ChatCompletionsAgentAdapter` 仅在某轮 `turn.reasoning` 非空时带 `reasoning_content`；若服务端在 thinking+tools 下返回空 reasoning，下一轮可能仍触发 400。可在后续把「当前轮 reasoning 为空则用空串补齐」纳入真实 key 测试后再定，以免影响非 thinking 网关。
4. **G5 服务端块**：当前仅保证 thinking/text/客户端工具块；服务端 web 检索/读链块在跨轮仍按 §10.5 只留正文。若官方端点在同轮同时返回服务端工具块 + 客户端工具并要求完整回放，需进一步保留原始块 JSON。

### 10.7 G2 修复：Anthropic 工具说明移出 system、改走尾部 turn note（Round 8）

> 触发：`完成所有任务为ios平台移植打好基础` Round 8。G2 是剩余高优先级协议缺口中最局部、且位于 Rust 共享层的一项；修复后 iOS 直接复用同一 `anthropicRequestPlan` 行为。

**改动（`crates/chat-runtime/src/anthropic_request.rs`）**

- 删除 `with_tool_system`：初始请求的 `system` 现在**只**是 `effective_system`（配置提示词，或官方扩展且配置为空时的 `defaultSystemPrompt`），不再拼接搜索/生图工具说明。
- 新增 `tool_instructions(tools)`：从**实际发送的 tools** 推导说明——存在 `deepseek_web_search`（按 name 或 type）→ `SERVER_SEARCH_INSTRUCTION`；存在 `generate_image` → `IMAGE_TOOL_INSTRUCTION`。与旧的 `request.generate_image_tool` 判断不同，follow-up 撤回某个工具后，其说明不再残留。
- 初始 `plan`：`notes` 顺序为 `reminder_note`（若当前不是独立 reminder 消息）→ `tool_note`（搜索/生图说明）→ `turn_context_note`（放最后，时钟/上下文变化只影响尾部）；由 `with_trailing_turn_note` 追加到最后一条 user 消息。`system` 在搜索/图片工具开关变化时字节不变。
- `follow_up`：`system` 不再因为工具集变化而改写（旧代码只在 `!native_search_enabled` 时剥离旧后缀，属于对旧 base 请求的兼容残留；新 base 请求本身已无该后缀）。工具说明按本轮保留下来的 `tools` 计算，追加到尾部 notes（排在 `WEB_TOOL/IMAGE_ANSWER/runtime_instruction` 之后）。
- `prompt_caching`：cache breakpoint 仍在 `with_trailing_turn_note` 之前打到最后一条消息；因此尾部工具说明不会改变 system 前缀，也不破坏 cache 前缀的稳定性。
- 兼容性：旧客户端若仍把 `SERVER_SEARCH_INSTRUCTION` 拼在 `system` 里，follow-up 在 `nativeSearchEnabled=false` 时仍会剥离旧后缀；新客户端则完全没有该后缀，system 恒定。

**测试**

- Rust `anthropic_request`：10 passed。更新 `flash_tools_reminder_role_and_sampling_follow_extension_rules`（system 只含 `DEFAULT`，工具说明在最后 user 消息尾部）与 `follow_up_filters_tools_repairs_search_system_and_appends_round_notes`（保留 `IMAGE_TOOL_INSTRUCTION` 在尾注末尾，工具撤回即消失）；新增 `g2_tool_instructions_move_to_tail_while_system_stays_byte_stable`：无工具 / 搜索+生图两种请求 system 均 `DEFAULT`，后者尾注含两段说明；follow-up 撤回生图后尾部不再含生图说明、system 仍 `DEFAULT`。
- 全量 Rust：**873 passed**（core 138、runtime 638、core-ffi 97 = 89 单测 + 8 集成）。
- Kotlin `AnthropicRequestBuilderTest`：两个相关用例改为断言 builder 的 `system` 不再含工具说明、且搜索/图片工具开关变化前后 system 字节一致（原断言“system 里包含说明”与新 G2 行为冲突，属于预期契约更新）。
- 全量 JVM 与设备 22 套结果见 [ARCHITECTURE.md](ARCHITECTURE.md) §6（本批最终证据）。

**剩余风险**

1. **真实 key 缓存收益未测**：system 不再随工具变化，尾部说明仍会变化；需在官方 DeepSeek Anthropic 通道上跑长对话 A/B（图片/普通提问交替、搜索开关切换）看 `cacheHitRatio` 是否改善。工具说明从 system 移到 user 消息尾部，对模型的遵循程度也需真实回答抽样确认。
2. **`tool_context` 的统计口径**：`tool_context.rs` 仍按工具声明把 `SERVER_SEARCH_INSTRUCTION`/`IMAGE_TOOL_INSTRUCTION` 计入“工具声明/指令”估算；位置已变、总量不变。若后续要精确区分 system 与尾部 instruction，可再拆分口径（不影响请求）。
3. **服务端对 system/user 中工具说明的偏好**：DeepSeek 文档未限定工具说明必须在 system；若真实测试发现放尾部后模型工具使用率下降，可改为“按段稳定”的 system（按工具集分段）而非尾部，但需同步更新 iOS 契约。

### 10.8 G8/G12 修复迁入 Rust 共享层：`toolContractPlan`（Round 11）

> 触发：`完成所有任务为ios平台移植打好基础` Round 11。G8/G12 此前已在 Kotlin `ToolContractUx.kt` 实现并有单测，但文档仍标“未修”，且这套记忆门控/修复 UX 判定在 UI 层，iOS 只能照抄。本轮把纯规则迁入 Rust，iOS 复用同一 JSON 计划。

**边界**

| 位置 | 职责 |
| --- | --- |
| `crates/chat-runtime/src/tool_contract.rs` | 唯一规则实现：契约分类（legacy / allowed / denied / invalid）、真实准入（契约允许 ∧ 全局开 ∧ 会话开 ∧ `limit > 0`）、记忆开关 UI（`visible/checked/toggleEnabled/reason`）、预取注入计划（`SKIP/USE_PREFETCHED/RETRIEVE`）、修复入口（仅损坏契约显示，切换/重建中禁用）、重建后是否安装（写库成功且仍在目标会话）。 |
| `crates/chat-core-ffi/src/tool_contract.rs` | UniFFI 导出 `toolContractPlan(requestJson) -> String?`；仅非法 JSON/非对象/字段类型错误/未知枚举返回 `None`。 |
| `app/.../ui/chat/ToolContractUx.kt` | 归 `RUST_WRAPPER`：保留 Kotlin 枚举/数据类与调用签名，只做 JSON 适配，无规则副本。 |
| `ChatViewModelPartsConversation.kt` / `ToolContractRebuildTest` | 宿主负责实际读写 DB、调用 `agentSessionPlan` 生成新契约，并在 `installRebuilt` 为真时替换内存快照；写库失败/已切走保持原状。 |

**请求 / 输出（camelCase）**

请求字段（均可缺省，缺省为 false/null）：

- `contract`: `"LEGACY" | "ALLOWED" | "DENIED" | "INVALID"`（显式分类；缺省时由 `snapshotAllowsMemory` + `invalid` 推导）
- `snapshotAllowsMemory`: `bool?`（`null` = 无快照/legacy）
- `invalid`、`globalEnabled`、`conversationEnabled`、`switching`、`hasPrefetched`、`rebuilding`、`saved`
- `limit`: 检索上限（缺省 `i64::MAX`；`<=0` 拒绝）
- `allowed`: 可选；宿主已算出门控结果时用于 `injectionPlan`（不改变 `memoryAllowed` 的门控输出）
- `targetConversationId`、`currentConversationId`: 重建安装判定

输出：`memoryContract`、`contractAllowsMemory`、`memoryAllowed`、`memoryUi{visible,checked,toggleEnabled,reason}`、`injectionPlan`、`repair{visible,rebuildEnabled}`、`installRebuilt`。

**关键不变式**

- `memoryUi.checked` 恒等于真实准入（非 switching 时）；`toggleEnabled` 只在“拨动真能改变准入”时为 true；每个禁用态都有 `GLOBAL_OFF` / `CONTRACT_DENIED` / `CONTRACT_INVALID` 之一；switching 时不展示上一会话结论且不可拨。
- legacy 与显式允许记忆的合法快照在 UI/准入上完全一致；损坏快照 fail-closed（`INVALID`），不退回 legacy。
- 预取命中必须按发送时门控重新判定：`allowed=false` 时一律 `SKIP`，旧预取不会注入。
- 修复入口只在 `invalid && !switching` 时可见；`rebuilding` 时禁用；`installRebuilt` 仅在 `saved` 且（无目标 id 或仍停在目标会话）时为 true。

**测试与证据（本批最终计数以 ARCHITECTURE / 当前运行输出为准）**

- Rust：`tool_contract` 10 项（Rust 单测）+ `chat-core-ffi` 1 项；覆盖所有 gate 组合、切换/重建/安装、非法输入。
- Kotlin：`ToolContractUxTest` 12 项 + `ToolContractRebuildTest` 7 项（19 项）全部通过；它们现在经 `toolContractPlan` FFI 走 Rust 规则，原断言未放宽。
- iOS：绑定 259 顶层导出（新增 `toolContractPlan`）；`IOS_SMOKE_CONTRACT_PASS`；Swift 仍未在 Mac 编译。

**边界与遗留**

- 本轮未改 legacy 语义：legacy 仍“不冻结、按当前开关”，不强制迁移为新契约（G12 只提供损坏契约的“重建契约”出口；是否给 legacy 首次打开自动补契约仍属产品决策）。
- 真实 UI 验证仅 Android（JVM + 设备）；Swift 侧需在 Mac 按 `toolContractPlan` 接入记忆开关与修复入口并复测。
- G3 原 intent 机制已消除（Round 14 审计：部分已修；剩余 URL/开关/预算/工具次数等非 intent 逐轮变化与真实 key A/B 未完成）；G11 已代码修复（Round 16 共享 `imageAdmission`，原生直连/显式/重试全部受契约门控；真机/真实 key 未验）；G10 已部分修复（Round 20 历史 user 记忆按消息落盘回放，前缀跨轮稳定；侧存不进出备份、重装丢失回退旧行为；真实 key A/B 未做）；G14 已部分修复（Round 12/15/17/19 轮内预算 + 单次结果字符预算 + 本轮调用数 + 整轮累计字符预算；轮内摘要/压缩后 cache 观测未做）；真实 API key 的缓存/工具使用 A/B 仍未做。

### 10.9 G14 轮内工具预算闸门 + 单次结果字符预算（Round 12/15，Rust 共享；G14 部分修复）

> 触发：`完成所有任务为ios平台移植打好基础` Round 12。G14 原始问题是“自动压缩只在发送前、轮内多步工具历史可能把窗口撑满”。本轮先补**轮内预算闸门**：不新增 FFI 导出，复用现有 `toolPolicyPlan` 的 `op = "toolTurnBudget"`，Kotlin/Swift 共用同一规则。

**Rust 规则（`crates/chat-runtime/src/tool_policy.rs`）**

输入字段：`op: "toolTurnBudget"`、`windowTokens`、`usedTokens`、`liveToolHistoryTokens`（均 `i64`，缺省 0）。

- `windowTokens <= 0`（宿主不知道窗口）→ `knownWindow=false`、`allowTools=true`，保持旧行为；
- 否则 `reserveTokens = max(windowTokens / 10, 1024)`；`usedTokens = max(used,0) + max(live,0)`；`remainingTokens = max(window − used, 0)`；`allowTools = remainingTokens > reserveTokens`；`safetyTriggered = !allowTools`。
- 含义：已用（发送前估算）加本轮已累积工具历史后，若剩余空间不足以覆盖 10% 窗口（至少 1024 token）的安全余量，下一轮不再声明工具；模型只能基于已有证据回答。
- **Round 15 新增 `resultCharBudget`**：未知窗口（`windowTokens <= 0`）返回 12000（旧上限）；否则 `slack = max(remainingTokens − reserveTokens, 0)`，`resultCharBudget = clamp(slack × 3, 2000, 12000)`。3 字符/token 是混合中英文证据文本的保守估计；这是**宿主侧截断建议**，不是硬 token 保证，也不改变已累积的 `liveToolHistoryTokens`。
- **Round 23 新增 `compactToolHistory` / `keepRecentToolResults` / `oldToolResultCharLimit`**：`history_threshold = max(remainingTokens / 2, 2048)`；`compactToolHistory = liveToolHistoryTokens > history_threshold`；`keepRecentToolResults = 2`；`oldToolResultCharLimit = clamp(resultCharBudget / 4, 300, 1200)`。未知窗口返回 `false / 2 / 600`（沿用旧行为）。
- **Round 19 新增 `turnResultCharBudget`**：已知窗口 `= clamp(resultCharBudget × 2, 4000, 24000)`；未知窗口返回 `null`（宿主解析为无上限 `Int.MAX_VALUE`）。`agentLoop` 在本轮执行每个工具前用 `min(resultCharBudget, max(2000, 剩余累计预算))` 覆盖 `session.resultCharBudget`，执行后按 `outcome.message.length` 扣减；累计预算 ≤0 时后续调用不执行并记 `BUDGET_EXCEEDED`（"The in-turn tool result budget is exhausted"）。这是**不重写历史**的兜底：只限制后续结果，不会压缩已进入历史的工具结果。
- **Round 17 新增 `maxToolCallsThisRound`**：未知窗口（`windowTokens <= 0`）返回 4（策略默认）；`allowTools=false` 返回 0；否则按 `resultCharBudget` 分档：`≤2000 → 1`、`≤4000 → 2`、`≤8000 → 3`、`>8000 → 4`。宿主在 `agentLoop` 中取 `min(harness.policy.maxToolCallsPerRound, maxToolCallsThisRound)` 作为本轮可执行工具调用上限；超出部分不执行并记 `BUDGET_EXCEEDED`（文案注明剩余上下文预算）。

**Kotlin 接线**

- `TurnToolPolicy.kt` 的 `toolTurnBudget(...)` 解析 `allowTools` 与 `resultCharBudget` 为 `ToolTurnBudget`；`toolTurnBudgetAllowsTools(...)` 保留为仅取 `allowTools` 的便捷函数（既有测试/调用兼容）。
- `agentLoop` 新增可选 `turnBudget: (WebToolHistory) -> ToolTurnBudget = { ToolTurnBudget() }`：每轮进入时调用一次，`allowTools` 与 `round < maxRounds`、`!textOnlyAnswer` 共同决定 `canOfferTools`；预算拒绝时所有工具（网页/读链/搜索/生图/自动搜索）本轮撤回，并在 transcript 记 `STATE_CHANGE status=context_budget`。`resultCharBudget` 写入 `session.resultCharBudget`（`WebResearchSession`）；`compactToolHistory` 为 true 时调用 `history.compactOldToolResults(keepRecentToolResults, oldToolResultCharLimit)`，并把压缩条数记入 transcript `STATE_CHANGE status=tool_history_compacted`（只改工具结果文本，保留 id/role/顺序与配对）；`maxToolCallsThisRound` 与本轮 `AgentHarnessPolicy.maxToolCallsPerRound` 取小，作为本轮的调用数上限（`executedThisRound >= maxCallsThisRound` 的调用不执行，返回 `BUDGET_EXCEEDED`）；`turnResultCharBudget` 作为整轮累计字符预算，按每次结果实际长度递减，耗尽后后续调用同样不执行（Round 19）。
- `WebToolLoop.kt`：`WebToolHistory.compactOldToolResults(keepLatest, excerptChars, marker)` 分别处理 OpenAI Chat（role=tool 的 content）、Responses（`function_call_output.output`）与 Anthropic（user 消息里的 `tool_result.content`）；更早结果截为 `excerptChars + marker`，最近 `keepLatest` 条保持不变。marker 为 `CompactedToolResultMarker`（提示可重跑工具）。
- `ChatViewModelPartsStreamAttempt` 用 `host.contextStats.windowTokens` / `usedTokens` 作为窗口与发送前已用，用现有 `liveToolHistoryTokens(history)` 作为轮内工具历史，组成 `turnBudget` 传给 `agentLoop`；Anthropic 扩展路径与通用路径都接同一回调。回调同时更新 `liveToolResultCharBudget`：`SearchAugmentation.execute` 的 evidence 预算改为 `resultCharBudget.coerceIn(2000, 12000)`（替换固定 12000），Flash 读链 `lookupThroughFlash` 用 `minOf(4000, liveToolResultCharBudget)`。Round 17 起 `ToolTurnBudget` 还带 `maxToolCallsThisRound`，`agentLoop` 用 `minOf(policy.maxToolCallsPerRound, budget.maxToolCallsThisRound)` 限制本轮执行数。

**测试**

- Rust `tool_policy` 20 项（`tool_turn_budget_allows_tools_until_the_safety_reserve_is_reached` 覆盖未知/负窗口、10% 预留、边界、超窗、8k 下限以及 `resultCharBudget` 与 `maxToolCallsThisRound`；`image_admission_gates_explicit_auto_and_native_direct_paths` 覆盖 G11）。该用例现覆盖未知/负窗口、10% 预留、边界、超窗、8k 下限以及 `resultCharBudget`、`maxToolCallsThisRound`、`turnResultCharBudget`；Round 20/23 全量 Rust **887 passed**（`artifacts/r23-rust-full.log`）。
- Kotlin `TurnToolPolicyTest` 的 G14 FFI 契约用例同样经 `toolPolicyPlan` 往返，并断言 `resultCharBudget`（12000/2000/6000）；Round 15 定向运行该测试类通过；Round 16 全量 JVM 240 suites / 2692 tests（含 G11 新用例）通过；Round 19/23 新增 `AgentLoopResilienceTest` 的累计预算与历史压缩用例，Round 26 新增 `MemoryReplayStoreTest` 3 项，全量 JVM **241 suites / 2699 tests，0 failed / 13 skipped**（`artifacts/r26-jvm-full.log`），见 ARCHITECTURE。
- 全量 Rust / JVM / 设备计数见 [ARCHITECTURE.md](ARCHITECTURE.md) §6。

**边界 / 仍未做**

- Round 12 只做“何时停止继续给工具”的预算闸门；**Round 15 已补单次工具结果的动态字符预算**（`resultCharBudget`，2000–12000）；**Round 17 补轮内调用数降级**（`maxToolCallsThisRound`，0–4）；**Round 19 补整轮累计结果字符预算**（`turnResultCharBudget`，4000–24000；未知窗口无上限，按已执行结果长度扣减，耗尽后停止后续调用）；**Round 23 补确定性轮内历史压缩**（`compactToolHistory`，更早工具结果截为 excerpt+marker，保留最近 2 条与所有配对 id/顺序）。仍**没有模型化轮内摘要/压缩**，也**没有**强制模型立即收尾（若预算拒绝但模型不产出文本，循环仍会走到 `maxRounds`）；Flash 读链另有 4000 字符固定上限。
- `usedTokens` 是发送前本地估算（`ContextStats.usedTokens`），`liveToolHistoryTokens` 是当前轮临时工具历史；两者都不含本轮模型输出 token，10% 预留与 `3 chars/token` 的字符预算都是近似保护，不是硬保证。`resultCharBudget` 只约束下一次工具结果，不追溯裁剪已产生的历史。
- iOS 需在每轮调用同一 `toolPolicyPlan` op，传入相同窗口/估算/临时历史：`allowTools=false` 时撤回全部工具；`resultCharBudget` 应用到每次工具结果（独立搜索/抓取与原生读链）；`maxToolCallsThisRound` 限制本轮实际执行（或声明后可执行）的工具调用数（与策略上限取小）；`turnResultCharBudget` 作为整轮累计结果字符预算（未知窗口 `null`=无上限），按已执行结果长度扣减并在耗尽后停止后续工具调用。未知窗口沿 12000 / 读链 4000 / 4 次旧上限。真实长网页 + 大历史场景仍需真实 key 验收。
- G14 剩余：模型化轮内摘要仍未做（确定性历史压缩已于 Round 23 补上）；真实 key 长对话缓存 A/B 仍未做；G3 剩余非 intent 逐轮变化与真实 key A/B 未做；G10 已部分修复（Round 20 记忆回放；侧存不进备份、真实 key 缓存收益未验）；G11 已于 Round 16 代码修复（真机/真实 key 未验）。
### 10.10 G11 生图准入共享规则（Round 16，Rust 共享；已代码修复）

> 触发：`完成所有任务为ios平台移植打好基础` Round 16。原 G11 问题：原生 Gemini 直连生图绕过 `imageGenerationAllowed`；显式生图模式/重试不受会话契约门控；入口只看图片 API 配置，会话后开图片 API 会出现面板与自动工具不一致。

**Rust 规则（`crates/chat-runtime/src/tool_policy.rs`）**

- `toolPolicyPlan` 新 op `imageAdmission`（复用现有导出，不新增绑定/record 字段）；输入沿用 `TurnPolicyInput`（`providerId`/`baseUrl`/`modelId`/`apiStyle`/`apiStyleId`/`imageGenApi`/`imageGenerationAllowed` 等）。
- 输出：`contractAllowed`、`routeAvailable`、`nativeAdapter`、`allowExplicit = contractAllowed ∧ routeAvailable`、`allowAutoTool`（= `resolve_turn_tool_policy(...).image_tool_enabled`）、`allowNativeDirect = contractAllowed ∧ routeAvailable ∧ nativeAdapter == "GEMINI" ∧ !imageGenApi.enabled`、`reason ∈ {ok, contract_denied, route_unavailable}`。非法 `apiStyle` 返回 null。
- `resolve_turn_tool_policy` 的 `native_gemini_turn` 增加 `input.image_generation_allowed` 条件：契约拒绝时不再直接生图；`image_tool_enabled` 本就含 `image_generation_allowed`，因此该轮回落为普通文本请求（无直连、无工具）。

**Kotlin 接线**

- `TurnToolPolicy.kt`：`ImageAdmission` 数据类 + `imageAdmissionPlan(settings, route, apiStyle, imageGenerationAllowed)`。
- `ChatViewModel.explicitImageAdmission`（internal）：`imageGenerationAllowed = agentSession?.allows(image_generation) ?: true`（legacy 无快照→允许），带当前 `settings`/`stored`/`apiStyle`。
- `ChatScreen`：`showImageEntry` 与 `canSubmitImage` 都需 `allowExplicit`；契约拒绝时生图入口隐藏且发送禁用，避免「面板可用/自动工具不可用」。
- `ChatViewModelPartsImages.generateImageImpl`（含 retry）：入口先判 `allowExplicit`；契约拒绝 → banner `image_generation_disabled_by_contract`（中/英新增），路由不可用 → `image_model_unavailable`。
- 自动工具与原生直连由 Rust `image_tool_enabled` / `native_gemini_turn` 直接门控，无需额外分支。

**测试**

- Rust：`tool_policy::image_admission_gates_explicit_auto_and_native_direct_paths`（Gemini 允许/契约拒绝/独立图片 API/无路由）；`turn_policy_tests` 更新 frozen Gemini 断言为 `!native_gemini_turn`。全工作区 **887 passed**（core 138、runtime 651、core-ffi 98，`artifacts/r23-rust-full.log`）。
- Kotlin：`TurnToolPolicyTest` 新增 G11 FFI 用例（显式/直连/自动、契约拒绝、route_unavailable）。Round 16 全量 **240 suites / 2692 tests**；Round 19 全量 **240 suites / 2694 tests，0 failed / 13 skipped**（`artifacts/r23-jvm-full.log`）。

**边界 / 未验**

- **设备验证（Round 21 / Round 25）**：Round 21 含 G10/G11 的 APK 定向 `agentSwitches` 18 + `composer` 7 + `dataIntegrity` 1 + `appearanceMatrix` 5 = **31 PASS**（`artifacts/r21-*.log`）；Round 25 含 G14 轮内压缩 + G10 侧存清理的 APK 定向 `agentSwitches` 18 + `composer` 7 + `dataIntegrity` 1 = **26 PASS**（`artifacts/r25-*.log`，每份末尾 `ALL DEVICE REGRESSIONS PASSED`）；未跑设备全量。
- 已冻结快照不含 `image_generation` 时，本会话显式/重试/自动/直连均不可用，需新开对话启用；legacy 无快照会话维持旧行为（允许）。
- 新增文案中文 `本对话未启用图片生成，需新开对话启用` / 英文 `Image generation is off for this chat; start a new chat to use it`。
- 真机 UI（入口隐藏、banner、重试按钮）与真实 API key 未实测；iOS 需调同一 op，并在显式模式、重试、原生直连三处使用（`allowExplicit` / `allowNativeDirect`）。
### 10.11 G10 记忆按消息落盘与回放（Round 20，Rust 共享规则 + 宿主侧存）

> 触发：`完成所有任务为ios平台移植打好基础` Round 20。原 G10：记忆只注入最新 user 且不落库，下一轮该 user 恢复原文，导致上一轮交换落在缓存前缀之外（成本/性能，不是正确性）。

**Rust 规则（`crates/chat-runtime/src/prompt_assembly.rs`）**

- 请求新增 `memoryHistory: [{messageId, text}]`（缺省空；空白 text 忽略）。
- 输出消息时：**历史 user** 若在 `memoryHistory` 中，则前缀其保存的 `text + "\n\n"`（字节稳定，跨轮不变）；**最新 user** 一律使用本轮 `memoryText`（空白则无前缀；重试/关闭记忆不会注入旧文本）；其他消息不变。
- 输出新增 `memoryPrefixes: [{messageId, prefix}]`（本轮所有获得前缀的 user，顺序同消息）；旧 `memoryMessageId/memoryPrefix` 保留（值反映最新 user 实际前缀）。
- 该规则不改变落库消息与 UI；只是请求装配时的确定性投影。

**Kotlin 接线**

- `ChatRepository.kt`：新增 `MemoryReplayStore` + `MemoryReplayStorage`（应用侧 SharedPreferences `memory_replay_v1`，每个会话 JSON `messageId→text`；内存缓存；不进出备份/导出、不改 Room schema）。Round 26 将存储抽成接口、JSON 改为 kotlinx.serialization，可纯 JVM 测试；`MemoryReplayStoreTest` 3 项覆盖保存/覆盖/会话隔离、clear/clearAll、损坏/空白回退。
- `ChatViewModelPartsRequest.kt`：`PromptMemoryHistoryInput`/`PromptMemoryPrefix` 与两种请求 builder 的 `memoryHistory` 入参；Anthropic 路径按 `promptPlan.memoryPrefixes` 给 `preparedPath` 贴前缀（替换旧的单目标逻辑）；通用路径直接使用 `promptPlan.messages`；`memoryReplayHistoryImpl` / `rememberInjectedMemoryImpl` 适配。
- `ChatViewModelPartsStreamAttempt.kt`：每轮先读取会话的 replay map（只含此前消息），解析出本轮 `memoryText` 后保存 `latestUser.id → memoryText`，再把 map 传给两种 builder。
- `ChatViewModelPartsContextStats.kt`：`memoryWeight` 计入最新注入 + 历史回放文本（空白/未发送不计）。

**测试**

- Rust `prompt_assembly` 13 项（新增 `memory_history_replays_saved_prefixes_and_keeps_previous_turns_stable`：首轮/次轮/第三轮历史前缀字节相同、最新轮到当前值、重试取当前值、空白 history 忽略）；全量 Rust **887 passed**（core 138、runtime 651、core-ffi 98，`artifacts/r23-rust-full.log`）。
- Kotlin `PromptAssemblyPlanTest` 新增 G10 FFI 用例；Round 26 新增 `MemoryReplayStoreTest` 3 项（`artifacts/r26-jvm-full.log`）；全量 JVM **241 suites / 2699 tests，0 failed / 13 skipped**。

**边界 / 未验**

- **设备验证（Round 21）**：含 G10/G11 的 APK 在 API29 模拟器定向跑 `agentSwitches` 18 + `composer` 7 + `dataIntegrity` 1 + `appearanceMatrix` 5 = **31 PASS**（`artifacts/r21-*.log`）；未跑设备全量。
- replay 侧存是**缓存性质**：重装、换机、备份恢复、清数据后丢失 → 自动回退旧行为（只有最新 user 带记忆）；不写进备份/导出，也不改 Room schema。
- 时间注记（`turnTailNote`）仍逐轮变化；压缩摘要仍作为头部 system 变化；真实长对话 `prompt_cache_hit_tokens` A/B 未做。
- **侧存清理（Round 24）**：删除会话（`deleteConversations`）、删除全部会话（`deleteAllConversations`）与导入的删除/替换路径（`applyImportDelete`）都会同步清除对应/全部 memory replay 条目；单条消息删除不单独清理（不影响正确性，随会话删除一并清）。
- iOS 需传递相同的 `memoryHistory`、应用规则 `promptPlan` 输出 `memoryPrefixes` 贴前缀，并在宿主侧持久化 `(conversationId,messageId)→memoryText`。
