# 设置页信息架构（Settings IA）

> 对应问题 6：「现在的设置界面功能有点多了，交互动线混乱，你帮我重新设计下交互，哪些放一级哪些放二级，怎么安排」。
> 本文描述设置页的**入口与层级**。API 配置页内部的分步表单由 `docs/API-CONFIG-FLOW.md` 专项说明；本文只负责它在设置里的位置与入口。
> 改动不涉及设置持久化、状态机、`SettingsPage` 枚举与 `parent` 关系。

## 1. 结论

设置首页按「我现在想改什么」收成 **5 组、9 行**：模型与账户 → 对话 → 外观与显示 → 数据 → 关于。
一级只放主题级入口、一个即时选择（语言）与状态摘要；所有开关、列表与危险操作都下沉到二级页，二级页内再用小节卡片分组。
导航完全复用现有 `SettingsPage`：**没有新增页面，没有改返回路径**。

## 2. 一级：设置首页（5 组 9 行）

| 分组 | 入口（中文 / English） | 去向 | 右侧摘要 | 备注 |
|---|---|---|---|---|
| 模型与账户 | API 配置 / API | `API_PROFILES` | 当前配置名 | 从原「账户」组保留；排在余额之前 |
| 模型与账户 | 账户余额 / Account balance（官方端点）或 用量统计 / Usage stats（非官方端点） | `USAGE` | 余额状态 / `—` | 完全沿用旧行为：自动查询、无 Key 显示「未配置 API Key」、非官方只给用量入口 |
| 对话 | 对话体验 / Chat experience | `CHAT` | —（仅入口） | 原「对话行为」，变成对话类设置的唯一 hub |
| 对话 | 语音与朗读 / Voice | `VOICE` | 已开启 · 音色 / 已关闭 | 承接原根页「朗读」与 CHAT 的「长按说话」；英文用更短的 Voice |
| 对话 | 预设 / Presets | `PRESETS` | 数量 / 空 | 从「个性化」移入：预设是拼进请求的对话上下文 |
| 外观与显示 | 外观 / Appearance | `APPEARANCE` | 主题模式 · 强调色 | 不变 |
| 外观与显示 | 语言 / Language | 行内菜单（不导航） | 跟随系统 / 中文 / English | 保留行内即时切换，不为它多开一层 |
| 数据 | 数据 / Data | `DATA` | 导入 · 导出 · 回收站 | 一级入口用短标签；二级页标题仍为 数据管理 / Data management。导出、导入、云同步(flag)、回收站、重置都在页内 |
| 关于 | 关于 SimpleChat / About SimpleChat | `ABOUT` | 版本号 `v…` | 许可、诊断、更新仍在二级页 |

根页不再出现：跨对话记忆、朗读（旧行）、对话行为、清空历史、云同步开关等；它们分别归入 对话体验 / 语音与朗读 / 数据管理。

## 3. 二级与三级映射

### 3.1 对话体验（`CHAT`，顶栏标题：对话体验 / Chat experience）

| 小节 | 行（中文 / English） | 去向 | 右侧摘要 |
|---|---|---|---|
| 回复与思考 | 思考过程 / Thinking | `THINKING` | 折叠 / 展开（沿用旧逻辑） |
| 回复与思考 | 思维链风格 / Reasoning style | `COT_STYLE` | — |
| 回复与思考 | 自动压缩 / Auto-compact | `AUTO_COMPACT` | 百分比 · token（短版 `96.8% · 968k`） |
| 回复与思考 | 加载词 / Loading phrases | `LOADING_WORDS` | 默认 / 自定义 · N 条（沿用） |
| 搜索与记忆 | 搜索设置 / Search settings | `SEARCH_SETTINGS` | — |
| 搜索与记忆 | 跨对话记忆 / Cross-chat memory | `MEMORY` | 已开启 / 已关闭 |
| 上下文 | 时间感知 / Time awareness（开关） | 本页开关 | — |

三级页内容（思考过程、思维链风格、自动压缩、加载词、搜索设置、跨对话记忆）未改；返回仍回 `CHAT`，因为枚举 parent 未动。
原来分散在「显示 / 对话风格 / 时间 / 搜索」四个小节里的 8 项，现在按「回复怎么生成与显示 / 搜索与记忆 / 上下文」三节收纳；**长按说话不在本页**。

### 3.2 语音与朗读（`VOICE`，顶栏标题：语音与朗读 / Voice）

| 小节 | 行 | 去向 / 行为 | 摘要 |
|---|---|---|---|
| 输入 | 长按输入框说话 / Hold input to talk（开关） | 本页开关，从 CHAT 迁入 `stored.holdToTalk` | — |
| 朗读 | 启用朗读 / Enable read aloud（开关） | 本页开关；关闭时停止当前朗读（逻辑未变） | — |
| 朗读 | 第三方声音 API / Third-party voice API | `VOICE_API` | 已启用 / 未启用 |
| 朗读音色（仅朗读开启后） | 系统默认、系统音色、DeepSeek 官方音色、第三方音色 | 点选即保存并试听；试听 / 停止逻辑未变 | 选中 ✓ 或正在试听 |

官方音色与第三方音色仍只在有内容时出现；「需联网」等由音色标签自己表达。`VOICE_API` 仍以 `VOICE` 为 parent。
本页删除常驻的「音色由系统引擎提供」「官方音色需要…」两段教学说明；错误、读取中、无引擎、试听中四类状态短句保留。

### 3.3 外观（`APPEARANCE`，顶栏标题：外观 / Appearance）

| 小节 | 控件 | 行为 |
|---|---|---|
| 主题 | 显示模式：跟随系统 / 浅色 / 深色（三选一平铺）；「主题色」小标题 + 7 个色块 | 点选即保存 |
| 界面 | 输入框风格（下拉）；图标风格（下拉） | 下拉选择；图标风格仍走既有重启提示 |
| 字体与壁纸 | 主题、字体与壁纸 → 自定义主题编辑器（overlay，不占 `SettingsPage`） | 打开原有编辑器 |

### 3.4 数据管理（`DATA`，顶栏标题：数据管理 / Data management）

| 小节 | 行 | 去向 / 行为 |
|---|---|---|
| 导出 | 导出 SimpleChat 备份（弹菜单选 JSON / ZIP）；导出 DeepSeek v3 官方格式 | 原导出逻辑与进度不变 |
| 导入 | 导入备份；从 DeepSeek 分享链接导入 | 原文件选择、解析、进度与恢复逻辑不变 |
| 云同步（仅 `FeatureFlags.CloudSyncEnabled`） | 云同步 → `SYNC` | flag 关闭时整组不显示（未变） |
| 回收站 | 回收站 → `TRASH` | 安全入口，单独成组 |
| 重置 | 删除所有历史对话（危险样式） | 仍弹原有确认对话框，确认逻辑未改 |

导出菜单项本身已说明 JSON 与 ZIP 的差别；导入只保留两条真正影响预期的边界短句（收哪些备份 / 分享链接丢什么），危险行保留「不可恢复」。

### 3.5 API 配置（`API_PROFILES`，顶栏标题：API 配置 / API）

- 入口：一级「模型与账户」→ API 配置，右侧显示当前配置名。
- 页面构成：上半是对话模型配置列表（点按切换、编辑、删除；末尾新建 / 复制），下半是「独立工具 API」（搜索 / 文件 / 生图）三个入口。
- 三级 `API_PROFILE`：按 1 基础信息（配置名称、服务商、API 协议、Base URL）→ 2 认证（API Key）→ 3 连接与模型（测试连接并获取模型列表、选择模型、模型能力与参数）渐进填写；智能搜索、地区收进默认折叠的「高级设置」。详见 `docs/API-CONFIG-FLOW.md`。
- 三级 `SEARCH_API`、`FILES_API`、`IMAGE_API`：三个独立工具 API 页；返回均回 `API_PROFILES`（parent 未动）。
- 本任务只改 ROOT 入口与分组名，不改本页内部结构；页内分步表单、配置列表与独立工具 API 的文案由 API 配置专项负责。

### 3.6 关于（`ABOUT`，顶栏标题：关于 / About）

`ABOUT` 页保持原有内容（版本、更新、许可 → `LICENSES`、诊断 → `DIAGNOSTICS` 等）。本任务只把版本号摘要放到一级行右侧。

## 4. 改动前后对比

| 维度 | 改动前 | 改动后 |
|---|---|---|
| 根页 | 账户 / 个性化 / 关于，3 组 10 行 | 模型与账户 / 对话 / 外观与显示 / 数据 / 关于，5 组 9 行 |
| 根页内容 | 数据、API、余额、外观、语言、预设、记忆、朗读、对话行为、关于 | API、余额/用量、对话体验、语音与朗读、预设、外观、语言、数据管理、关于 |
| 对话行为页（CHAT） | 8 项平铺在 4 个零散小节 | 3 节：回复与思考 4 项 / 搜索与记忆 2 项 / 上下文 1 个开关 |
| 长按说话 | CHAT 页中间的一行开关 | VOICE 页顶部「输入」小节 |
| 跨对话记忆 | 根页一行 + 二级页 | CHAT「搜索与记忆」一行 + 二级页，摘要改为 已开启/已关闭 |
| 朗读 / 语音 | 根页「朗读」行；语音页开关与音色列表混在一张卡 | 一级「语音与朗读」；页内 输入 / 朗读 / 朗读音色 三节 |
| 外观 | 显示模式 + 一张大「主题」卡（色块/输入框/图标/自定义主题） | 主题 / 界面 / 字体与壁纸 三节 |
| 数据页 | 备份、导入备份、云同步、回收站、重置，多段长说明 | 导出、导入、云同步(flag)、回收站、重置；删 3 段长说明，留 2 条边界短句 |
| 文案密度 | 导出 / 导入 / 声音 / 时间感知等长解释 | 「少说话」：靠标签、分组、选中态、value、菜单项引导，仅留必要短句 |

## 5. 设计原则

1. **一级按意图分组**：模型与账户（连得上、花多少）→ 对话（怎么回、怎么说、预设）→ 外观与显示（看起来怎样）→ 数据（进出与找回）→ 关于。不再按「账户 / 个性化」这种后台对象分类。
2. **渐进披露**：一级 = 入口 + 状态摘要；二级 = 小节卡片里的行与开关；三级 = 需要专门页面的详细配置。根页不堆开关。
3. **状态可见**：每行右侧一句当前状态，让人不点进去也知道现在是什么（配置名、余额、压缩阈值、朗读音色、主题、语言、预设数、版本）。
4. **危险操作隔离**：清空全部历史只在 `DATA` 的「重置」组，沿用危险样式与确认框；回收站是安全入口，单独成组，不与危险区混排。
5. **即时选择留在一级**：语言是三选一的即时菜单，高频且零成本；其余可选项都收进二级页，避免根页变成控制面板。
6. **少说话**：用分组、标签、选中态、value 摘要、控件本身和菜单项引导；删除教学式长说明与冗余副标题，只保留必要风险确认与真正有歧义的边界短句。
7. **导航稳定**：复用 `SettingsPage`，不改 parent 与深度；`SettingsNavControllerTest` 的锁定表继续通过，二级页滚动位置与转场不受影响。

## 6. 交互细节与取舍

- **为什么「长按说话」迁到「语音与朗读」**：它决定的是「说还是打字」（输入方式），和朗读同属声音的进与出。留在「回复与思考」旁边会让人在调回复行为时意外撞到一个输入开关；迁走后 CHAT 只回答「回复怎么生成、怎么显示」。
- **为什么「跨对话记忆」不在一级**：它是对话体验里的一个能力开关，还有条数限制等细节；放一级既占行数，又让「对话体验」这个 hub 失去意义。现在放 CHAT 的「搜索与记忆」小节，行右侧 已开启 / 已关闭 一眼可见（旧值在开启时显示「跨对话记忆」；放进 CHAT 后行标题就是「跨对话记忆」，沿用会重复，因此改为状态值）。
- **为什么「搜索设置」与「跨对话记忆」同节**：二者都在扩大模型「能拿到什么信息」；搜索范围在本次对话内，记忆跨对话，放在一起语义连续。
- **为什么「加载词」归「回复与思考」**：加载词是等待回复期间轮播的占位文案，跟随回复生命周期；和大模型思考无关，但都属于「回复呈现」。
- **为什么「预设」放「对话」**：预设是拼进请求的系统提示词，属于对话上下文资产，不是外观个性化。
- **为什么「时间感知」留在 CHAT**：它是回复上下文的开关，放进「上下文」小节；标签已足够说明，不再加说明句（旧长句与后加的一句短说明都已移除）。
- **账户余额行为不变**：官方端点才自动查 `/user/balance`；无 Key 显示「未配置 API Key」，非官方显示「用量统计」入口，点行都进 `USAGE`。`RootPage` 的 `LaunchedEffect` 查询、失败不打扰等逻辑原样保留；只是随入口挪到「模型与账户」组。
- **摘要选什么**：对话体验只作入口（自动压缩已能在页内一眼看到，不再放到根页）；语音与朗读 → 已开启 · 音色 / 已关闭；数据 → 导入 · 导出 · 回收站（不拿「清空」当卖点）；关于 → 版本号；预设 → 数量；外观 → 主题模式 · 强调色。
- **删了哪些说明**：数据页的 `settings_export_backup_summary`、`settings_export_deepseek_hint`、`settings_import_all_summary`（原三处长句）不再展示，`deepseek_share_hint` 压成「仅当前对话与思考；附件不可恢复」；导入备份改为「支持 SimpleChat、Chatbox 与 DeepSeek 备份」。语音页的 `tts_voice_hint`、`tts_voice_official_hint` 不再展示；空引擎提示压成「未找到系统语音引擎，请先安装 TTS 引擎」。随后又删掉：时间感知说明句、根页 Chat experience 的自动压缩摘要、API 配置列表的提示和新建/复制副标题（这些在收尾时统一精简）。新文案全部在 `strings_settings_ia.xml` / `values-en/strings_settings_ia.xml`；旧 `strings.xml` key 暂未批量删除。
- **外观为什么仍有「主题色」小标题**：显示模式与 7 个色块合进「主题」一张卡后，色块本身没有文字，紧跟「深色」一行会认不出是什么；这是一句标签，不是说明文字。
- **云同步为何不上一级**：它是低频、实验性（`FeatureFlags.CloudSyncEnabled` 可能关闭）的数据能力，留在数据页内聚；flag 行为未变。
- **没有新增枚举**：若为「语音与朗读」新建枚举，要同步改状态机、parent 表与锁定测试；而现有 `VOICE` 的 parent 就是 `ROOT`，`CHAT` 也是 `ROOT`，复用即可承载新层级。

## 7. 未做与后续建议

- **未新增一级页**：如把「搜索」独立成一级、或把对话体验再拆成回复 / 搜索 / 记忆三个入口，目前 5 组 9 行已够清晰，暂不做；将来设置项继续增加时，优先在二级页内加小节或三级页，而不是继续往根页堆行。
- **API 配置页分步表单**由 API 配置专项完成（见 `docs/API-CONFIG-FLOW.md`）；本任务只负责一级入口与分组名。
- **外观「字体与壁纸」仍是单一入口**：进入同一个自定义主题编辑器（overlay），未拆成「字体」「壁纸」两个入口；若后续发现难找，可再拆。
- **`VOICE_API` 声音 API 配置页**、`USAGE`、`PRESETS`、`MEMORY`、`ABOUT` 等三级页内容未精简。
- **设备验收未做**：按分工不操作真机/模拟器，中英文、浅色/深色与导航截图由 lead 统一验收；本任务以编译、JVM 单测与代码审查为准。
- **旧 key 待清理**：本次不再引用的旧 key 仍留在共享 `strings.xml` / `values-en/strings.xml`（未删，避免与并行代理冲突）：`settings_group_account`、`settings_group_personal`、`settings_data_summary`、`settings_chat_behavior`、`settings_read_aloud_off`、`settings_group_display`、`settings_group_conversation_style`、`settings_group_time`、`settings_group_backup`、`settings_memory_status_basic`、`settings_memory_status_closed`、`settings_time_awareness_hint`、`settings_export_backup_summary`、`settings_export_deepseek_hint`、`settings_import_all_summary`、`deepseek_share_hint`、`tts_voice_hint`、`tts_voice_official_hint`、`tts_voice_empty`。待其他代理收尾后可统一删除；`settings_group_search`、`settings_read_aloud` 仍被复用，勿删。

## 8. 改动文件

- `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts2.kt` — `RootPage` 5 组 9 行重组；新增行摘要 helper。
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts3.kt` — `AppearancePage` / `ChatBehaviorPage` 小节化。
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts6.kt` — `VoicePage` 小节化、迁入长按说话、精简提示。
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts7.kt` — `DataPage` 导出/导入分区与文案精简。
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts1.kt` — `CHAT` / `VOICE` 顶栏标题映射。
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenPageBody.kt` — `CHAT` / `VOICE` 接线（传 `onOpenMemory`、`holdToTalk`；去掉 `onToggleHoldToTalk` 与已无用的 `officialAvailable`）。
- `app/src/main/res/values/strings_settings_ia.xml`、`values-en/strings_settings_ia.xml` — 新增中英文文案（未与现有 key 重名）。
- `docs/SETTINGS-IA.md` — 本文。

## 9. 验证

- `:android-app:compileDebugKotlin`：**BUILD SUCCESSFUL**。
- `:android-app:testDebugUnitTest --tests "com.simplechat.app.ui.settings.*"`：**BUILD SUCCESSFUL**，14 个测试类共 151 项全部通过（含 `SettingsNavControllerTest` 39 项：页面表、parent/depth、返回路径均未动）。
- 未做：设备/模拟器截图验收（lead 统一做）；旧 key 清理与翻译文件同步不在本任务范围。
