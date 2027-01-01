# 09 设置：API 配置与独立工具 API（模块 07，截图前缀 `07-`）

> 源码：`ui/settings/SettingsScreenParts8.kt`（`ApiPage`/`ApiProfilesPage`）、`SettingsScreenDialogs.kt`、`SettingsScreenParts13.kt`（`LinkRow`/`InfoRow`/`choice`）、`SettingsScreenParts14.kt`（`ChoiceDialog`/`PillField`/`VoiceEntryDialog`）、`SettingsScreenParts15.kt`（`TextInputDialog`）、`ServiceApiDialog.kt`（`ToolApisPage`/`Search`/`Files`/`ImageGenApiPage`）、`ui/settings/ServiceFormStateController.kt`、`net/Provider.kt`、`net/ModelCatalog`（模型目录）、`ui/common/Dialogs.kt`。
> 动线说明见 `docs/API-CONFIG-FLOW.md`；模型/能力解析见 `docs/MODEL-CATALOG.md`；脱敏 Key 由 Android Keystore/安全存储负责，iOS 用 Keychain（`docs/IOS.md` §7）。

## 0. 概况

- 入口：设置首页「连接与数据」→ `API 配置`；聊天输入面板的 `配置 API` 深链到 `API_PROFILES`；生图配置快捷入口深链到 `IMAGE_API`（见 05/08）。`[C]`
- 页面角色：
  - `API_PROFILES`：对话模型配置列表 + 独立工具 API 三个入口。
  - `API_PROFILE`：单个配置的编辑表单（无保存按钮，改动即时保存）。**新建配置点“新建配置”立即创建并进入编辑页**（不再先弹名称）；复制当前配置仍先弹名称。
  - `SEARCH_API` / `FILES_API` / `IMAGE_API`：独立工具 API；返回时自动保存（有改动才写），保存失败留在页内并显示错误；保存中禁用返回/关闭；顶栏有返回时先保存再返回。`[C]`

---

## S07-01 API 配置列表页（API_PROFILES）

**截图**：`07-01-api-profiles.png`（主：手机；2+ 配置；当前配置高亮；各配置行含编辑/删除图标；下方“新建配置/复制当前配置”；“独立工具 API”三行）；变体：`07-01-api-profiles-single.png`（P2：仅 1 个配置 → 无删除图标）、`07-01-api-profiles-long-name.png`（P2 长名称/长地址省略）、`07-01-api-profiles-dark.png`（P1）、`07-01-api-profiles-en.png`（P1）、`07-01-api-profiles-tablet.png`（P1 双栏：左栏高亮 API 配置）。
**入口**：ROOT → API 配置；或聊天「配置 API」深链（深链打开时顶栏带返回、返回直接关设置回聊天）。`[C]`
**布局**（`ApiProfilesPage` + `ToolApisPage`）
1) 标签 `API 配置管理`（`api_profiles_title`）；若有错误（读取/保存失败）：红字 `danger` 一行。`[C]`
2) 配置卡片：每个配置为一行（行间分隔线内缩 16dp；行尾留 8dp）：
   - 左列（可点，占满、左右 16dp、上下 12dp）：名称 `titleSmall`（当前配置=主题色，其它 `onSurface`）；第二行 `服务商显示名` + 可选 ` · 模型 id`（`labelSmall`、`placeholder`、单行省略）；若 baseUrl 非空：第三行 baseUrl（同色，单行省略）；第四行状态：`正在使用`（当前）或 `Key 已加密保存`（有 Key）或 `未配置`（无 Key）（`labelSmall`、`placeholder`）。点左列=切换到该配置（立即写 `selectApiProfile`；无需确认）。`[C]`
   - 右侧图标：36dp 圆钮 `Edit`（18dp，`contentDescription=编辑配置`）→ 进入 `API_PROFILE`；若配置数 >1：36dp 圆钮 `Trash`（18dp，`contentDescription=删除配置`）→ 删除确认。`[C]`
3) 16dp；单独卡片：`新建配置`（PlusCircle 图标，无副标题）→ **立即创建**一份默认名 `新配置`（重名自动 `新配置 2`/`新配置 3`…；本地化名 `api_profile_default_name`），默认字段 `CUSTOM`/空地址/空模型/协议 `AUTO`，并直接进入编辑页；`复制当前配置`（无副标题）→ 弹名称对话框（S07-09）。`[C]`
4) 标签 `独立工具 API`（`service_group`）；卡片三行（无图标，值在右，ChevronRight）：`搜索与网页读取 API`（值 `已启用`/`未启用`）→ SEARCH_API；`文件 API`（值 `已启用`/`未启用`）→ FILES_API；`生图 API`（值：独立生图启用 → `OpenAI Images/Gemini/Qwen Image` + ` · <模型或 未选择>`；否则原生生图可用 → `聊天模型原生生图`；否则 `未启用`）→ IMAGE_API。`[C]`
**行为**：点按行切换当前配置（示例：对话页当前模型/请求路由随之改变）；编辑/删除不改变当前配置除非删除的是当前配置（自动切到另一份）；列表在配置变化时刷新；空配置列表按理总有至少一份（默认 DeepSeek），不提供空态界面。`[C]`
**iOS 注意**：列表行是“点按切换 + 编辑/删除独立按钮”的复合交互，iOS 需避免整行点击与子按钮冲突；当前配置高亮名称主题色 + `正在使用`；长地址/长名称要省略；删除图标仅在配置 >1 时出现；“新建配置”一步直达编辑页（不要先弹名称）；“复制当前配置”才弹名称（预填“当前名 + （副本）”）。`[V]` 全部视觉、英文长名。
**确认状态**：`[C]`；`[V]`。

---

## S07-02 单个 API 配置编辑页（API_PROFILE）

**截图**：`07-02-api-profile-top.png`（主：基础信息 + 认证 + 连接与模型 · 折叠的高级选项）；变体：`07-02-api-profile-scrolled.png`（P1：滚到连接与模型/高级选项）、`07-02-api-profile-advanced.png`（P1：展开高级选项：智能搜索开关（支持的通道）/ Pro 提示 / 地区行）、`07-02-api-profile-advanced-pro-hint.png`（P2：官方 DeepSeek + Pro → 不显示开关，显示 Pro 提示）、`07-02-api-profile-model-unset.png`（P1：未选模型 → 值 `未选择` + 空提示 `先测试连接，或手动填写模型`）、`07-02-api-profile-testing.png`（P1：测试中：动作行 `正在测试并获取模型列表…` 禁用）、`07-02-api-profile-test-ok.png`（P1：副标题 `连接成功，可用模型 45 个`）、`07-02-api-profile-test-failed.png`（P1：副标题红字 `连接失败：<原因>`）、`07-02-api-profile-error.png`（P2：顶部红字错误）、`07-02-api-profile-new-custom.png`（P2：新建配置刚打开：基础信息取自定义/空/未设置；测试连接行 + 模型空提示）、`07-02-api-profile-dark.png`（P1）、`07-02-api-profile-en.png`（P1）。
**入口**：API 配置列表点某行编辑/新建/复制后进入；或聊天“配置 API”进入列表后再进。标题 = 配置名（`editingProfile?.name`；改名后顶栏即时变化）。`[C]`
**布局（自上而下，页面可滚动）**
- 若 `profileError != null`：顶部红字（`danger`、`labelMedium`、左右 4dp、上下 4dp）。`[C]`
- 标签 `基础信息`；卡片 4 行（无图标；值+chevron）：
  1. `配置名称`（值=配置名；→ 重命名对话框 S07-09）。
  2. `服务商`（值=`DeepSeek 官方` / `OpenCode Go` / `自定义`；→ 服务商选择 S07-04）。
  3. `API 协议`（值=`自动（按端点选择）` / `OpenAI 兼容` / `OpenAI Responses` / `Anthropic 兼容（扩展）`；→ 协议选择 S07-04）。
  4. `Base URL`（值=配置地址，空时显示该服务商默认地址，仍空则 `未设置`；→ 输入对话框 S07-05）。
- 标签 `认证`；卡片：`API Key`（值 `Key 已加密保存` 或 `未配置`；不回显任何明文/密文；→ 输入 S07-06）。
- 标签 `连接与模型`；卡片：
  1. 动作行 `测试连接并获取模型列表`（`testing` 时变 `正在测试并获取模型列表…` 且禁用；无图标；`hint`=测试结果：`连接成功，可用模型 N 个` 或 `连接失败：<原因>`；失败时 `hintIsError=true` 红色）；点击发请求、成功后把模型列表（ids/contextWindows/metadata）落库并作为“选择模型”的数据源。`[C]`
  2. 分隔线；`选择模型`（值=当前模型 id，空则 `未选择`；→ 模型选择 S07-07）。
  3. 若当前模型为空且没有任何可选模型（`hasPickableModels=false`）：提示 `先测试连接，或手动填写模型`（`labelMedium`、`placeholder`，左右 16dp、下 12dp）。`[C]`
  4. 若当前模型能解析出能力：分隔线；行 `模型能力与参数`（标题 + 能力摘要副标题，可点 → 模型能力列表 S07-08）：摘要由 `ModelCatalog.find` 得：`上下文 X` + 可选 `最大输出 Y` + `视觉`（若支持）+ `思考`（若支持），用 ` · ` 连接；摘要为空则只有标题。`[C]`
- 16dp；卡片：`高级选项` 值行（上下箭头，默认折叠；整行可点；无障碍 `stateDescription` = `已折叠`/`已展开`，文案 `settings_disclosure_collapsed/expanded`）：
  - 展开后（若当前配置支持智能搜索）：分隔线 + 开关 `智能搜索`（`stored.supportsWebSearch` 才显示；即写 `profile.webSearch`；无图标）—— 搜索开关属于该配置；`[C]`
  - 否则若官方 DeepSeek 端点且模型=Pro：分隔线 + 文本 `Pro 需启用独立搜索 API；内置搜索请改用 Flash。`（`bodySmall`、`placeholder`）；`[C]`
  - 分隔线 + `地区`（值=配置的 locationRegion，空则 `用于时间地点提醒`；→ 输入 S07-11）。`[C]`
**行为/状态**
- 所有字段改动即时写库（除“服务商/协议/Base URL/Key/模型”变更会清空已拉取的模型列表/能力元数据等，需重新测试/选择）；无保存按钮。`[C]`
- 测试连接进行中禁用动作行；测试结果保留直到下次测试或相关字段（provider/baseUrl/model/apiKey/协议）改变时清除（`LaunchedEffect(stored.activeApiProfileId, stored.baseUrl)` 清结果；`[C]` 结构）。
- 测试成功/失败不弹窗；失败原因在副标题红字（`连接失败：<原因>`），成功显示模型数量。`[C]`
- 返回：回 API 配置列表（`API_PROFILES`）；若是从聊天深链/复制/新建进入且未经过列表？——parent 为 API_PROFILES；新建/复制后进入，返回回列表（顶栏显示 `API 配置`/`API`）；深链直接到列表再进入，所以仍回列表。`[C]`
**iOS 注意**：这是“逐项点开输入/选择”的表单，不是内嵌 TextField；值+chevron 行被点后弹对话框/选择器；即时保存而不是“保存”按钮；测试连接动作行的结果作为副标题（红/灰）保留；模型能力行仅在模型可解析时出现；高级选项默认折叠（且 `Pro` 提示只在展开后显示）；不要把“智能搜索”放到根页。`[V]` 全部视觉、长 Base URL/长模型 id、英文；`[?]` 测试连接真实成功/失败（需可用 Key 或本地 mock）。
**确认状态**：`[C]`；`[V]`；真实网络结果 `[?]`。

---

## S07-03 独立工具 API：搜索 / 文件 / 生图

### S07-03a 搜索与网页读取 API 页（SEARCH_API）

**截图**：`07-03-search-api-disabled.png`（P1：仅启用开关关闭）；变体：`07-03-search-api-enabled.png`（P1：启用后：连接（Base URL、接口路径、网页读取路径）、提示说明、鉴权（复用聊天 API Key、独立 API Key）、搜索（搜索结果数量 1–50））、`07-03-search-api-error.png`（P2：返回/保存失败的红字错误，如数量无效 `搜索结果数量无效。请输入 1 到 50 之间的整数。`）、`07-03-search-api-dark.png`（P2）。
**入口**：API 配置列表 → 独立工具 API → 搜索与网页读取 API；标题 `搜索与网页读取 API`。返回自动保存。`[C]`
**布局（自上而下）**
- 错误（若有）在页面顶部红字（`ServiceNote`，isError；`bringIntoView` 自动滚到可见处）。`[C]`
- 卡片：开关 `启用搜索 API`（`service_enable_search`；无图标；`enabled` 本地草稿；关时下面不显示）。`[C]`
- 启用后：
  - 标签 `连接`；卡片：`Base URL` 字段（`ServiceField`：标题 `titleSmall` + 输入框；`KeyboardType.Uri`；提示 `留空跟随聊天地址。独立地址可填写 DeepSeek 官方或兼容服务；接口路径会追加到此地址。复用聊天密钥前，请确认该服务可信且支持此密钥。`）；分隔线；`接口路径`（Uri）；分隔线；`网页读取路径`（Uri）。
  - 说明 `兼容 DeepSeek Search / Fetch 协议。启用独立接口后，聊天中的联网搜索会先检索资料，再生成回答，也会读取问题中的网页链接。关闭独立接口后，如果当前聊天 API 支持内置搜索（如 DeepSeek 官方 API 的 Anthropic 兼容通道），仍可在聊天中开启联网搜索。请核对来源，搜索和网页读取可能单独计费。`（`labelSmall`、`placeholder`，`ServiceNote`）。`[C]`
  - 标签 `鉴权`；卡片：开关 `复用聊天 API Key`（`service_reuse_key`）；未复用时：分隔线 + `独立 API Key` 字段（密码掩码，提示 `留空保留已保存密钥；密钥加密存储。`）。`[C]`
  - 标签 `搜索`；卡片：`搜索结果数量（1–50）` 字段（数字键盘；默认值？代码 `original.count`，服务默认见 Rust/模型；界面初始为配置值）。`[C]`
**行为**：字段为本地草稿（不即时保存），**返回/关闭时保存**：校验（数量 1–50、Base URL/路径合法性、启用且不复用 Key 时必须有 Key）→ 失败：留在页面、顶部红字、不返回；成功：写入并返回上一页（`onSaved` → `onPreviousPage()`）。未改动时直接返回。返回键与顶栏返回同一路径；保存中禁用。`[C]`
**iOS 注意**：工具 API 三个页面都是“草稿 + 离页保存”模式（与对话配置的即时保存不同），且关闭/返回前必须校验；iOS 需要拦截返回手势与按钮统一走保存；`ServiceField` 是标签在上、输入在下（不是值行+对话框）；输入框圆角 14、底 `fieldBackground`、高 ≥46dp、左右 16dp；无密码明文回显；Key 复用开关控制独立 Key 字段显示。`[V]` 全部视觉/键盘。
**确认状态**：`[C]`；`[V]`；校验失败的实际触发 `[?]`。

### S07-03b 文件 API 页（FILES_API）

**截图**：`07-03-files-api-disabled.png`（P1）；变体：`07-03-files-api-enabled.png`（P1：连接（Base URL、接口路径）、文件提示、鉴权、文档解析方式（仅识别文字 / 识别文字和插图 + 长文本转文件阈值 4000–1,000,000））、`07-03-files-api-error.png`（P2：阈值非法 `请输入 4,000 到 1,000,000 之间的字符数。默认 16,000 字符。`）。
**入口**：API 配置列表 → 独立工具 API → 文件 API；标题 `文件 API`。`[C]`
**布局/行为**：与搜索页同骨架，差异：
- 开关 `启用文件 API`；连接卡片只有 `Base URL` 与 `接口路径`（无“网页读取路径”）；无“搜索数量”。
- 说明 `启用后，选择文件会上传原件并引用文件 ID；图片选择仍使用本地压缩。支持 DeepSeek /files 及相同协议的服务。文件与聊天必须使用同一服务和同一账号，DeepSeek 请使用 deepseek-flash。文件将保留在服务端，解析可能计费；取消等待后服务端仍可能完成上传。`（`service_files_hint`）。`[C]`
- 鉴权同搜索。
- 标签 `文档解析方式（文本、表格和电子书自动使用 user_data）`；卡片：两行单选 `仅识别文字`（`purpose="text_recognition"`）/ `识别文字和插图`（`purpose="rich_layout_recognition"`）；分隔线；`长文本转文件阈值（字符）` 字段（数字键盘；提示：默认 16000、范围 4000–1,000,000）。`[C]`
- 保存/校验/错误同搜索（`service_threshold_invalid`）。`[C]`
**iOS 注意**：文件 API 与搜索 API 共用 `ServiceApiForm(files=true/false)`；文档解析方式为单选行（无勾选圈，右侧对勾）——同设置单选；阈值校验范围；这些配置会影响聊天页附件上传、长文本转文件与工具行为，但 UI 仅在此配置。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

### S07-03c 生图 API 页（IMAGE_API）

**截图**：`07-03-image-api-disabled.png`（P1：生图服务卡片：`使用独立生图 API` 关、`允许聊天模型原生生图` 关）；变体：`07-03-image-api-openai.png`（P1：独立生图开启 + 协议 OpenAI Images：Base URL/复用 Key/API Key/测试连接/模型与输出（默认图片尺寸））、`07-03-image-api-gemini.png`（P1：协议 Gemini：Base URL 默认 `https://generativelanguage.googleapis.com`、Gemini 画幅字段 + 默认图片尺寸三选 1K/2K/4K）、`07-03-image-api-qwen.png`（P2：Qwen Image/DashScope：默认 base `https://dashscope.aliyuncs.com`；尺寸文本）、`07-03-image-api-native.png`（P1：`允许聊天模型原生生图` 开启 → 提示 `网关需要提供 Gemini 原生生图或兼容的 Responses 生图接口。`；独立生图开关禁用）、`07-03-image-api-testing.png`（P2）、`07-03-image-api-test-ok.png`（P2 `连接成功，可用模型 N 个`）、`07-03-image-api-test-failed.png`（P2 红字失败）、`07-03-image-api-model-picker.png`（P2 选择模型对话框 + 手动填写）、`07-03-image-api-error.png`（P2 顶部红字错误）、`07-03-image-api-dark.png`（P2）。
**入口**：API 配置列表 → 独立工具 API → 生图 API；或聊天图片模式“配置生图 API”（深链到本页，返回关闭设置回聊天）。标题 `生图 API`。`[C]`
**布局/行为**（`ImageGenApiPage`；**草稿 + 返回/关闭时保存**，校验失败不离开）
1) 顶部错误（若有）红字。`[C]`
2) 标签 `生图服务`；卡片：开关 `使用独立生图 API`（`enabled`；开启会关闭原生开关；`enabled = !nativeResponsesEnabled`）；分隔线；开关 `允许聊天模型原生生图`（`nativeResponsesEnabled`；开启会关闭独立开关；`enabled = !independent`）；若原生开启：说明 `网关需要提供 Gemini 原生生图或兼容的 Responses 生图接口。`（`labelSmall`、`placeholder`）。`[C]`
3) 仅独立生图开启时：
   - 标签 `接口协议`；卡片三行单选：`OpenAI Images` / `Gemini` / `Qwen Image`（`DASHSCOPE`）；切换适配器时重置 Base URL 为适配器默认（Gemini `https://generativelanguage.googleapis.com`；Qwen `https://dashscope.aliyuncs.com`；OpenAI 空）、清空模型/Key 草稿、`reuseChatKey` 在默认地址为空时置 true。`[C]`
   - 标签 `连接`；卡片：`Base URL` 字段（提示 `留空以使用聊天 API 地址`）；分隔线；开关 `复用聊天 API Key`；未复用时：分隔线 + `生图 API Key` 值行（已保存/未配置；→ 密码输入对话框）；分隔线；动作行 `测试连接`（`form.testing` 时 `正在测试…` 且禁用；测试成功后把模型列表写入本地 `models`，并显示 `连接成功，可用模型 N 个`；失败 `连接失败：<原因>`）→ 下方 `ServiceNote(status, isError)`（灰/红）。`[C]`
   - 标签 `模型与输出`；卡片：`选择模型` 值行（值=已选模型或 `未选择`；→ 模型选择对话框 S07-03d）；分隔线；若 Gemini：`Gemini 画幅，例如 1:1、16:9` 字段（文本）+ 分隔线 + `默认图片尺寸` 标签 + 三行单选 `1K`/`2K`/`4K`（写入 `geminiImageSize`）；否则：`默认图片尺寸` 字段（文本，写入 `size`）。`[C]`
4) 对话框：模型选择 `ChoiceDialog`（标题 `选择模型`；空提示 `还没有模型列表。先点「测试连接」拉取这个端点的模型，也可以手动填写。`；额外动作 `手动填写模型`）；手动模型 `TextInputDialog`（占位 `生图模型 ID`）；生图 Key `TextInputDialog`（密码/掩码、占位 `留空保留已保存密钥；密钥加密存储。`）；测试连接中/结果；错误在顶部红字并自动滚动可见。`[C]`
**保存/校验**：返回/关闭（顶栏返回、系统返回、浮层关闭、点 scrim）前：若草稿/密钥/模型列表未变 → 直接离开；否则保存：若启用，需能解析连接（复用聊天 Key 或独立 Key 非空）且 `Base URL` 合法等，失败 → `form.failBack(...)` 留在页内显示错误、取消返回；成功后写设置并 `onSaved`（关/回）。保存中禁用交互。`[C]`
**iOS 注意**：生图页是三个工具 API 里最复杂的一页：两种路由互斥（独立/原生生图）、三种适配器导致字段差异（Gemini 多“画幅”+尺寸三选；其它是“默认图片尺寸”文本）、模型需先测试拉取或手动填、Key 复用；离页自动保存/校验失败拦截返回；生图模型的上下文（供聊天图片模式、工具调用、自动生图准入）都在这里配置。实现上建议把“草稿模型”放一个 `@Observable` 配置对象，返回时调用共享保存逻辑，失败留在页面并显示顶部红字。`[V]` 全部视觉；`[?]` 测试连接/真实模型列表/保存失败。

### S07-03d 生图模型选择/手动填写

- 模型选择：`ChoiceDialog`（标题 `选择模型`；列表来自测试成功后的模型；空提示见上；额外动作 `手动填写模型` 主题色行）→ 点选即写草稿并关闭；点“手动填写模型”切到输入框。
- 手动模型：`TextInputDialog`（标题 `手动填写模型`；占位 `生图模型 ID`；初始=当前草稿模型；取消/保存）；保存后写 `draft.modelId`。
**iOS 注意**：与 API 配置的模型选择/手动填写复用同一套视觉组件与文案（标题/占位/空提示不同仅体现在上面已列出的文案）。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S07-04 服务商选择 / 协议选择（ChoiceDialog）

**截图**：`07-04-dialog-provider.png`（P1：标题 `服务商`；`DeepSeek 官方` / `OpenCode Go` / `自定义`；当前带勾）；`07-04-dialog-api-style.png`（P1：标题 `API 协议`；`自动（按端点选择）` / `OpenAI 兼容` / `OpenAI Responses` / `Anthropic 兼容（扩展）`；当前带勾）；变体：`07-04-dialog-provider-dark.png`（P2）。
**入口**：API 配置编辑页 → 服务商 / API 协议行。`[C]`
**布局/行为**：`ChoiceDialog`：居中 `Dialog`（默认平台宽度）；卡片 `card` 底、24dp 圆角、上下 8dp；标题（`titleMedium`，左右 20dp、上下 12dp）；选项列表（可滚动，最大高 420dp；每行 ≥46dp、左右 20dp、上下 12dp；`ChoiceOptionContent`：标签 `bodyLarge`、选中主题色 + 右侧 18dp 主题色勾；未选 `onSurface`，无勾）；**无取消按钮**；点选项即回调并关闭；点外部/返回关闭不选择。`[C]`
**选择后行为**
- 服务商：若改变 → 设置 `providerId`、`baseUrl=新服务商默认地址`、`modelId=新服务商默认模型`，并清空 `modelIds/modelContextWindows/modelMetadata/modelOverrides`；若选回当前服务商则不改。`[C]`
- 协议：改变 → 设置 `apiStyleId` 并清空模型列表/能力元数据（保留所选模型 id？代码只清 modelIds/modelContextWindows/modelMetadata；模型 id 保留）；相同则不改。`[C]`
**iOS 注意**：选择即生效并关闭（没有“确定”）；iOS 可用自绘单选列表弹窗（`.confirmationDialog` 样式与滚动/勾选不同）；列表长（协议 4 项、模型最多 45+）必须可滚动且不超出屏幕；`[V]` 实际宽度/行高。
**确认状态**：`[C]`；`[V]`。

---

## S07-05 Base URL 输入对话框

**截图**：`07-05-dialog-base-url.png`（P1：`Base URL`；输入框预填当前/默认地址，占位 `https://api.deepseek.com`；取消/保存）；变体：`07-05-dialog-base-url-empty.png`（P2 清空后保存：地址置空、模型列表清空、Base URL 行回显默认地址或 `未设置`）。
**入口**：API 配置 → Base URL 行。`[C]`
**布局/行为**：`TextInputDialog`（居中卡片；标题 `Base URL`；单行输入胶囊；占位 `https://api.deepseek.com`；无校验；保存时 trim，若与当前相同不改，否则写 `baseUrl` 并清空模型列表/能力元数据/覆盖（`modelIds/modelContextWindows/modelMetadata/modelOverrides`）；空串保存即改回“使用默认地址/未设置”）。`[C]`
**iOS 注意**：URL 键盘类型（Android 未显式设置键盘类型，默认文本；iOS 建议 `.URL`）；不做格式校验（由测试连接报错）；保存空值语义=清除自定义地址。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S07-06 API Key 输入对话框

**截图**：`07-06-dialog-api-key.png`（P1：`API Key`；多行掩码输入；占位 `sk-…`；取消/保存）；变体：`07-06-dialog-api-key-invalid.png`（P2：含非法字符 → 红字 `含非法字符 0xXXXX，请粘贴纯英文 Key。`，对话框不关）、`07-06-dialog-api-key-saved.png`（P2 保存后行变 `Key 已加密保存`）。
**入口**：API 配置 → API Key 行。`[C]`
**布局/行为**：`TextInputDialog`（标题 `API Key`；初始=当前编辑中的 Key 明文草稿；占位 `sk-…`；`secret=true` → 掩码 + 允许多行粘贴（`singleLine = !secret`），但 `KeyboardType` 未显式设为 Password `[C]`；保存时：`ApiKey.firstIllegalChar(ApiKey.normalize(value))` → 非空则红字 `含非法字符 0x%04x，请粘贴纯英文 Key。` 并**不关窗**；合法则：关闭、清空明文草稿、写 `apiKeyEncrypted`（空串=清除）并清空模型列表/元数据（保留 Key 本身）。`[C]`
**行为**：输入时清除错误；取消不保存；保存空值=移除 Key（后续请求会提示未配置 Key）；Key 永不明文显示在设置页（仅 `Key 已加密保存`）。`[C]`
**iOS 注意**：用密文 `SecureField` 或受控 `UITextField.isSecureTextEntry`；粘贴长 Key 时需允许（可多行容器但视觉一行/多行换行）；校验非法 ASCII 与 Android 一致；错误红字在按钮上方、不关窗；Key 存 Keychain，不写 UserDefaults/备份。`[V]` 视觉；`[?]` 实际非法字符报错显示。
**确认状态**：`[C]`；`[V]`。

---

## S07-07 模型选择 / 手动填写

**截图**：`07-07-dialog-model-picker.png`（P1：`选择模型`；模型列表（远端拉取在前 + 内置目录在后）；当前模型带勾；底部“手动填写模型”）；变体：`07-07-dialog-model-picker-empty.png`（P1：空列表 → 提示 `先测试连接，或手动填写模型` + “手动填写模型”；注：`api_flow_model_empty`）、`07-07-dialog-model-picker-manual.png`（P2 点“手动填写模型”后）、`07-07-dialog-model-manual.png`（P1：`手动填写模型` 输入框，占位=当前服务商默认模型，如 `deepseek-flash`）、`07-07-dialog-model-picker-dark.png`（P2）。
**入口**：API 配置 → 选择模型。`[C]`
**布局/行为**
- 选择对话框：`ChoiceDialog`（标题 `选择模型`；选项 = `ModelCatalog.pickerModels(provider, 已拉取 modelIds, contextWindows, metadata, overrides)`：远端已拉取的在前，内置已知模型补在后；每项显示 `displayName`（`bodyLarge`），选中右侧勾）；空提示 `先测试连接，或手动填写模型`；额外动作 `手动填写模型`（主题色行，有选项时上方有分隔线）→ 关闭本框并打开手动输入框。`[C]`
- 点模型：关闭并写 `modelId`（保留旧覆盖/元数据？“编辑配置”的 modelOverrides 其它模型保留，`modelId` 指向新模型；`[C]`）。`[C]`
- 手动填写：`TextInputDialog`（标题 `手动填写模型`；初始=当前 `modelId`；占位=当前服务商默认模型 id（`provider.defaultModel`，空则 `deepseek-flash`）；保存时 trim，空值**不覆盖**（直接关窗，不改变模型）；非空则写 `modelId`）。`[C]`
**iOS 注意**：模型列表可能 45+ 项、名称重复/很长，必须可滚动、单行或按 Android `ChoiceOptionContent` 单行省略？——`ChoiceOptionContent` 的 label 为 `bodyLarge`，未设 maxLines；`[V]` 实际换行/截断（长模型显示名可能换行，列表高 420dp 上限内滚动）。空列表状态要显示提示与“手动填写模型”。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S07-08 模型能力列表与单项设置

**截图**：`07-08-dialog-capabilities.png`（P1：标题 `模型能力与参数`；行：`图像输入 · 支持/不支持/自动`、`深度思考 · …`、`上下文上限（token） · 自动：N`、可选 `思考请求格式 · 自动`）；变体：`07-08-dialog-cap-vision.png`（P2：标题 `图像输入`；`自动 / 支持 / 不支持`，当前带勾）、`07-08-dialog-cap-thinking.png`（P2 同结构）、`07-08-dialog-cap-context.png`（P2：标题 `上下文上限（token）`；输入框，占位 `自动：N`；非法 → 红字 `请输入正整数，或留空使用自动值。`）、`07-08-dialog-cap-wire.png`（P2：标题 `思考请求格式`；`自动` + `thinking (DeepSeek)` / `reasoning_effort` / `reasoning` / `enable_thinking` 带勾）、`07-08-dialog-capabilities-dark.png`（P2）。
**入口**：API 配置 → 模型能力与参数行（仅当当前模型可解析）。`[C]`
**布局/行为**
- 能力列表：`ChoiceDialog`（标题 `模型能力与参数`；选项为四行文案，选中无勾；无空提示）：`图像输入 · <自动/支持/不支持>`、`深度思考 · <…>`、`上下文上限（token） · <手动值 或 自动：N>`，以及仅当实际协议解析为 `OPENAI` 时多一行 `思考请求格式 · <手动 wire label 或 自动>`；点任一行 → 进入该字段对话框。`[C]`
- 单字段：
  - `图像输入` / `深度思考`：`ChoiceDialog`（标题=字段名；选项：`自动`(null) / `支持`(true) / `不支持`(false)；当前手动值带勾；选择即保存覆盖并返回能力列表）。`[C]`
  - `上下文上限（token）`：`TextInputDialog`（标题=字段名；初始=手动值或空；占位 `自动：N`；校验：空白或正整数 → 通过，否则红字 `请输入正整数，或留空使用自动值。`；保存写入覆盖并返回能力列表）。`[C]`
  - `思考请求格式`：`ChoiceDialog`（标题=字段名；选项：`自动`(null) + 4 个 wire 标签；当前带勾；选择即保存并返回）。`[C]`
- 保存逻辑：对 `modelOverrides[当前模型id]` 应用变更；若变更后等于默认空覆盖则移除该 id 条目；保存后**返回能力列表**（不是关闭全部）；能力列表对话框重开（`dialog = ModelCapabilities`）。`[C]`
**iOS 注意**：这是“选择列表 → 返回选择列表”的两级弹窗结构（不是直接关掉）；覆盖只作用于当前模型；`上下文上限` 自动值为当前模型解析出的上下文窗口；`思考请求格式` 只在 OpenAI 兼容协议下出现（Anthropic/Responses 下不出现）；文案里 `自动：N` 的 N 是实际上下文窗口数字。`[V]` 视觉与 45+ 模型下的操作。
**确认状态**：`[C]`；`[V]`。

---

## S07-09 配置名称对话框：重命名 / 复制

**截图**：`07-09-dialog-profile-rename.png`（P1：`重命名配置`，预填当前名，占位 `例如：DeepSeek 日常、自建服务器`）；变体：`07-09-dialog-profile-copy.png`（P1：`复制当前配置`，预填 `当前名（副本）`）、`07-09-dialog-profile-copy-empty.png`（P2：清空保存 → 不生效、不关窗）。
**入口**：配置编辑页 → 配置名称行（重命名）；配置列表 → 复制当前配置（复制）。`[C]`
**布局/行为**：`TextInputDialog`（标题 `重命名配置` / `复制当前配置`；初始=配置名 / 当前配置名 + `（副本）`（`conversation_fork_suffix`）；占位 `例如：DeepSeek 日常、自建服务器`；无格式校验；确认逻辑：**仅在非空时**才关闭并执行：重命名 → `renameApiProfile(id, value)`；复制 → `createApiProfile(value, copyCurrent=true)` 并在 `API_PROFILES` 页时切到新配置并进入编辑页；空值：不关窗、不提交、无错误提示（`[C]`，`[?]` 空值交互体验）；取消/外部关闭不生效）。`[C]`
**iOS 注意**：重命名后顶栏标题/根页 API 行摘要随之更新；复制会复制地址/模型/协议/Key（加密 Key 一并复制）并生成本地新配置；空值保存无提示是 Android 现状（建议 iOS 禁用保存或在按钮上方提示，标 `[?]`）。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`；空值 `[?]`。

---

## S07-10 删除配置确认

**截图**：`07-10-dialog-profile-delete.png`（P1：`删除配置`；`删除“<名>”及其中保存的 Key？对话记录会保留。删除当前配置后将切换到另一份配置。`；`删除`（红）/取消）。
**入口**：API 配置列表行尾的垃圾桶（仅配置数 >1 时显示）。`[C]`
**布局/行为**：`AppConfirmDialog(destructive=true)`（标题 `删除配置`；说明模板 `删除“%1$s”及其中保存的 Key？对话记录会保留。删除当前配置后将切换到另一份配置。`；`删除` 红色主按钮；取消）。确认 → 删除配置（含加密 Key）；若是当前配置，自动切换到另一份；若配置只剩 1 份，删除入口消失。取消/外部不变。`[C]`
**iOS 注意**：删除当前配置会改变后续请求（自动切到另一个）；对话记录保留；Keychain 中对应 Key 要删除；只剩 1 份时不能再删。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S07-11 地区输入（Location）

**截图**：`07-11-dialog-location.png`（P2：`地区` 输入框，初始当前地区，占位 `城市或国家，例如「杭州」`；取消/保存）。
**入口**：API 配置 → 高级选项 → 地区。`[C]`
**布局/行为**：`TextInputDialog`（标题 `地区`；单行；占位 `城市或国家，例如「杭州」`；无校验；保存写 `locationRegion`（trim 与否按 `setLocationRegion`；保存空串=清除）；取消不变）。地区用于“时间地点提醒”（随请求注入）。`[C]`
**iOS 注意**：地区值是自由文本（不是系统定位/地图选择），iOS 不要自行改成定位权限；保存后立即影响下一轮时间地点提示词（`timeContext*` 规则走 FFI）。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## 模块 07 待截图确认清单

- `[V]` 配置列表：多配置/单配置、当前高亮与 `正在使用`、长名称/长地址省略、编辑/删除按钮位置与点击区、新建/复制入口、工具 API 三行状态（含生图三种状态）；深色/英文/平板。
- `[V]` 配置编辑页：四个分区与全部行的顺序；值回显（默认 Base URL、`未设置`、`Key 已加密保存`、`未配置`、`未选择`、各协议文案）；空提示；能力摘要行（有/无最大输出/视觉/思考）；高级选项折叠/展开的三种内容；测试中/成功/失败副标题；顶部错误红字；长 URL。
- `[V]` 所有对话框：服务商/协议/模型/能力列表的实际宽度与滚动；模型列表多行/长名称；能力字段的“自动/支持/不支持/自动：N/wire 标签”；Key 掩码与非法字符错误；复制预填 `（副本）`；空名保存行为；删除确认。
- `[V]` 搜索/文件 API：启停、字段、复用 Key、数量/阈值、提示长文案、错误红字与自动滚动可见。
- `[V]` 生图 API：独立/原生互斥、三个适配器差异（Gemini 画幅 + 1K/2K/4K、Qwen/OpenAI 尺寸文本）、复用 Key、Key 行、测试连接结果、模型选择（空态/手动）、默认 Base URL 切换、保存失败拦截、顶栏关闭/返回/浮层点 scrim 时的保存提示。
- `[?]` 真实测试连接成功/失败、模型列表（DeepSeek 官方/中转站/自定义）、协议探测结果；这些依赖网络或 mock，截图时用可控端点。
- 以上结构/文案/条件均可在源码核对；视觉与真实网络结果必须由截图/设备确认。
