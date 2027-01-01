# 设置页信息架构（Settings IA）

> 对应问题 6：「现在的设置界面功能有点多了，交互动线混乱，你帮我重新设计下交互，哪些放一级哪些放二级，怎么安排」。
> 本文描述设置页的**入口与层级**。API 配置页内部的分步表单由 `docs/API-CONFIG-FLOW.md` 专项说明；本文只负责它在设置里的位置与入口。
> 改动不涉及设置持久化与状态机。Round 38 仅修正 `SettingsPage.MEMORY` 的 `parent`（`ROOT` → `CHAT`），使返回/转场与它在「对话体验 → 搜索与记忆」的显示归属一致；其余 `SettingsPage` 与 `parent` 关系不变（见 §5）。

## 1. 结论

设置首页按「我现在想改什么」收成 **4 组、9 行**：连接与数据 → 对话 → 外观与显示 → 关于。
一级只放主题级入口、一个即时选择（语言）与状态摘要；所有开关、列表与危险操作都下沉到二级页，二级页内再用小节卡片分组。
导航完全复用现有 `SettingsPage`：**没有新增页面**（Round 38 仅把 `MEMORY` 的返回从旧的 `ROOT` 改为其实际父页 `CHAT`）。
用户后续反馈「设置切得有点太细，数据和 API 可以放一块、主题色可以单独一块」后做了两点收敛：① 把最初的「模型与账户」与「数据」并回 **连接与数据**（5 组 → 4 组，行数不变）；② 外观页的 **主题色** 从「主题」卡里拆出，独立成节 + 独立卡片（主题 → 主题色 → 界面 → 字体与壁纸）。

## 2. 一级：设置首页（4 组 9 行）

| 分组 | 入口（中文 / English） | 去向 | 右侧摘要 | 备注 |
|---|---|---|---|---|
| 连接与数据 | 数据 / Data | `DATA` | 导入 · 导出 · 回收站 | **用户要求放在 API 上方**；一级入口用短标签，二级页标题仍为 数据管理 / Data management；导出、导入、云同步(flag)、回收站、重置都在页内 |
| 连接与数据 | API 配置 / API | `API_PROFILES` | 当前配置名 | 先看「连哪个模型」；原「模型与账户」组 |
| 连接与数据 | 账户余额 / Account balance（官方端点）或 用量统计 / Usage stats（非官方端点） | `USAGE` | 余额状态 / `—` | 完全沿用旧行为：自动查询、无 Key 显示「未配置 API Key」、非官方只给用量入口 |
| 对话 | 对话体验 / Chat experience | `CHAT` | —（仅入口） | 原「对话行为」，变成对话类设置的唯一 hub |
| 对话 | 语音与朗读 / Voice | `VOICE` | 已开启 · 音色 / 已关闭 | 承接原根页「朗读」与 CHAT 的「长按说话」；英文用更短的 Voice |
| 对话 | 预设 / Presets | `PRESETS` | 数量 / 空 | 从「个性化」移入：预设是拼进请求的对话上下文 |
| 外观与显示 | 外观 / Appearance | `APPEARANCE` | 主题模式 · 强调色 | 不变 |
| 外观与显示 | 语言 / Language | 行内菜单（不导航） | 跟随系统 / 中文 / English | 保留行内即时切换，不为它多开一层 |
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
| 主题 | 显示模式：跟随系统 / 浅色 / 深色（三选一平铺） | 点选即保存 |
| 主题色 | 7 个强调色色块 + 选中环；独立小节、独立卡片 | 点选即保存 |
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

- 入口：一级「连接与数据」→ API 配置，右侧显示当前配置名。
- 页面构成：上半是对话模型配置列表（点按切换、编辑、删除；末尾新建 / 复制），下半是「独立工具 API」（搜索 / 文件 / 生图）三个入口。
- 新建配置：点「新建配置 / New profile」**立即创建并进入 `API_PROFILE`**（不再先弹名称对话框）。默认名取本地化 `api_profile_default_name`（新配置 / New profile）；已有同名时自动补序号（`新配置 2`、`新配置 3`…，规则见 `uniqueProfileName`）；名称在编辑页第一行随时可改（重命名弹窗）。复制当前配置仍先确认名称（默认带「副本 / (copy)」后缀），语义不变。
- 三级 `API_PROFILE`：按 基础信息（配置名称、服务商、API 协议、Base URL）→ 认证（API Key）→ 连接与模型（动作行“测试连接并获取模型列表”、选择模型、模型能力与参数，测试结果作该行副标题）渐进填写；分区标题不编号，测试连接不再用卡片内嵌的大胶囊按钮；智能搜索、地区收进默认折叠的「高级设置」。详见 `docs/API-CONFIG-FLOW.md`。
- 三级 `SEARCH_API`、`FILES_API`、`IMAGE_API`：三个独立工具 API 页；返回均回 `API_PROFILES`（parent 未动）。
- 本任务只负责 ROOT 入口、分组名与「新建配置」直达；页内分步表单由 API 配置专项完成（`docs/API-CONFIG-FLOW.md`）。

### 3.6 关于（`ABOUT`，顶栏标题：关于 / About）

`ABOUT` 页保持原有内容（版本、更新、许可 → `LICENSES`、诊断 → `DIAGNOSTICS` 等）。本任务只把版本号摘要放到一级行右侧。

## 4. 改动前后对比

| 维度 | 改动前 | 改动后 |
|---|---|---|
| 根页 | 账户 / 个性化 / 关于，3 组 10 行 | 连接与数据 / 对话 / 外观与显示 / 关于，4 组 9 行（初版 5 组；后按反馈把「模型与账户」与「数据」并回「连接与数据」） |
| 根页内容 | 数据、API、余额、外观、语言、预设、记忆、朗读、对话行为、关于 | API、余额/用量、数据、对话体验、语音与朗读、预设、外观、语言、关于 |
| 分组粒度 | 5 组：模型与账户、数据分开 | 4 组：API / 余额用量 / 数据管理同属「连接与数据」一张卡 |
| 新建 API 配置 | 先弹名称对话框（例：DeepSeek 日常），再创建并进入编辑页 | 点「新建配置」立即创建（本地化默认名 + 重名自动序号）并直达编辑页；名称在首行可改；复制仍先确认名称 |
| 对话行为页（CHAT） | 8 项平铺在 4 个零散小节 | 3 节：回复与思考 4 项 / 搜索与记忆 2 项 / 上下文 1 个开关 |
| 长按说话 | CHAT 页中间的一行开关 | VOICE 页顶部「输入」小节 |
| 跨对话记忆 | 根页一行 + 二级页 | CHAT「搜索与记忆」一行 + 二级页，摘要改为 已开启/已关闭 |
| 朗读 / 语音 | 根页「朗读」行；语音页开关与音色列表混在一张卡 | 一级「语音与朗读」；页内 输入 / 朗读 / 朗读音色 三节 |
| 外观 | 显示模式 + 一张大「主题」卡（色块/输入框/图标/自定义主题） | 主题 / 主题色 / 界面 / 字体与壁纸 四节（主题色独立成卡） |
| 数据页 | 备份、导入备份、云同步、回收站、重置，多段长说明 | 导出、导入、云同步(flag)、回收站、重置；删 3 段长说明，留 2 条边界短句 |
| 文案密度 | 导出 / 导入 / 声音 / 时间感知等长解释 | 「少说话」：靠标签、分组、选中态、value、菜单项引导，仅留必要短句 |

## 5. 设计原则

1. **一级按意图分组，组数克制**：连接与数据（连得上、花多少、数据进出）→ 对话（怎么回、怎么说、预设）→ 外观与显示（看起来怎样）→ 关于。不再按「账户 / 个性化」这种后台对象分类；用户反馈「切得有点太细」后，把同为「连接服务 / 处理数据」的 API、余额/用量与数据管理并回 **连接与数据** 一组（4 组 9 行）。合并的是分组，不是把开关搬回根页。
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
- **为什么把 API、余额/用量与数据并成「连接与数据」**：三者都在回答「这台 App 连了什么、花了多少、数据怎么进出」——API 配置定义连哪个模型，余额/用量是同一个账户的账，数据管理负责数据导出/导入/找回。原来拆成「模型与账户」与「数据」两组，根页因此多一个组标题、多一次纵向跳读；并成一组后 4 组 9 行，扫读更短。组内顺序是 API → 余额/用量 → 数据：先连上，再看花销，最后管数据。数据行用短标签「数据 / Data」（`settings_data_entry`），点进去的二级页标题仍是「数据管理 / Data management」（`settings_data`）。
- **账户余额行为不变**：官方端点才自动查 `/user/balance`；无 Key 显示「未配置 API Key」，非官方显示「用量统计」入口，点行都进 `USAGE`。`RootPage` 的 `LaunchedEffect` 查询、失败不打扰等逻辑原样保留；只是随入口挪到「连接与数据」组。
- **摘要选什么**：对话体验只作入口（自动压缩已能在页内一眼看到，不再放到根页）；语音与朗读 → 已开启 · 音色 / 已关闭；数据 → 导入 · 导出 · 回收站（不拿「清空」当卖点）；关于 → 版本号；预设 → 数量；外观 → 主题模式 · 强调色。
- **删了哪些说明**：数据页的 `settings_export_backup_summary`、`settings_export_deepseek_hint`、`settings_import_all_summary`（原三处长句）不再展示，`deepseek_share_hint` 压成「仅当前对话与思考；附件不可恢复」；导入备份改为「支持 SimpleChat、Chatbox 与 DeepSeek 备份」。语音页的 `tts_voice_hint`、`tts_voice_official_hint` 不再展示；空引擎提示压成「未找到系统语音引擎，请先安装 TTS 引擎」。随后又删掉：时间感知说明句、根页 Chat experience 的自动压缩摘要、API 配置列表的提示和新建/复制副标题（这些在收尾时统一精简）。新文案全部在 `strings_settings_ia.xml` / `values-en/strings_settings_ia.xml`；旧 `strings.xml` key 暂未批量删除。
- **为什么「主题色」单独成节成卡**：它和显示模式不是同一类决策——显示模式是「亮/暗」三选一，主题色是 7 个色块里的即时单选。合在「主题」一张卡里时，色块得靠一句小标题或说明才认得出；单独成节后，标题「主题色 / Accent color」自己说明，色块和选中环一眼可见，不用在显示模式行下面找。用户也明确提到「主题色倒是可以单独一块」。
- **为什么新建配置不再先填名称**：新建时用户往往还没想好名字，先弹名称对话框只是多一步；直接创建并进入编辑页，名称就在首行（`配置名称`），随时可改。默认名本地化（新配置 / New profile）并按 `uniqueProfileName` 自动避开重名（新配置 2、新配置 3…），列表里仍分得清。创建仍走与旧路径相同的 `store.createApiProfile(name, copyCurrent = false)`，默认字段（CUSTOM / 空地址 / 空模型 / 协议 AUTO）完全一致；复制当前配置仍先确认名称，因为需要「当前名 + 副本」作默认值。
- **云同步为何不上一级**：它是低频、实验性（`FeatureFlags.CloudSyncEnabled` 可能关闭）的数据能力，留在数据页内聚；flag 行为未变。
- **没有新增枚举**：若为「语音与朗读」新建枚举，要同步改状态机、parent 表与锁定测试；而现有 `VOICE` 的 parent 就是 `ROOT`，`CHAT` 也是 `ROOT`，复用即可承载新层级。

## 7. 未做与后续建议

- **未新增一级页**：如把「搜索」独立成一级、或把对话体验再拆成回复 / 搜索 / 记忆三个入口，目前 4 组 9 行已够清晰，暂不做；将来设置项继续增加时，优先在二级页内加小节或三级页，而不是继续往根页堆行，也不为「切细」另开组。
- **API 配置页**：分步表单由 API 配置专项完成（见 `docs/API-CONFIG-FLOW.md`）；本轮新增「新建配置直达编辑页」动线并同步该文档。复制当前配置仍先确认名称（需要「当前名 + 副本」作默认值）。
- **外观「字体与壁纸」仍是单一入口**：进入同一个自定义主题编辑器（overlay），未拆成「字体」「壁纸」两个入口；若后续发现难找，可再拆。
- **`VOICE_API` 声音 API 配置页**、`USAGE`、`PRESETS`、`MEMORY`、`ABOUT` 等三级页内容未精简。
- **设备验收未做**：按分工不操作真机/模拟器，中英文、浅色/深色与导航截图由 lead 统一验收；本轮只保证 `compileDebugKotlin`、`compileDebugAndroidTestKotlin` 与 settings 定向单测，androidTest 选择器同步后由 lead 在设备上跑回归。
- **旧 key 待清理**：本次不再引用的旧 key 仍留在共享 `strings.xml` / `values-en/strings.xml`（未删，避免与并行代理冲突）：`settings_group_account`、`settings_group_personal`、`settings_data_summary`、`settings_chat_behavior`、`settings_read_aloud_off`、`settings_group_display`、`settings_group_conversation_style`、`settings_group_time`、`settings_group_backup`、`settings_memory_status_basic`、`settings_memory_status_closed`、`settings_time_awareness_hint`、`settings_export_backup_summary`、`settings_export_deepseek_hint`、`settings_import_all_summary`、`deepseek_share_hint`、`tts_voice_hint`、`tts_voice_official_hint`、`tts_voice_empty`。待其他代理收尾后可统一删除；`settings_group_search`、`settings_read_aloud` 仍被复用，勿删（`settings_read_aloud` 现为语音页「朗读」小节标题）。本任务自己的 `settings_group_models`、`settings_group_data` 已从 `strings_settings_ia.xml` 移除。

## 8. 改动文件（问题 6 + 本轮反馈调整）

- `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts2.kt` — `RootPage`：5 组 → **4 组 9 行**（`连接与数据` 合并 API / 余额用量 / 数据）；行摘要 helper。
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts3.kt` — `AppearancePage`：主题色独立成节成卡（主题 → 主题色 → 界面 → 字体与壁纸）；`ChatBehaviorPage` 三节收拢；`CHAT` 文案精简后为「思维链风格」「自动压缩」。
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts6.kt` — `VoicePage` 小节化、迁入长按说话、精简提示。
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts7.kt` — `DataPage` 导出/导入分区与文案精简。
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts1.kt` — `CHAT` / `VOICE` 顶栏标题映射；新增 `createProfileAndOpen()`（去名称对话框、默认名去重、互斥串行、`stored = fresh` 后直达 `API_PROFILE`）。
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenPageBody.kt` — 新增 `onNewProfile` 接线（`API_PROFILES` 的 `onNew` 不再弹 `ApiProfileName`）；`CHAT` / `VOICE` 接线。
- `app/src/main/java/com/simplechat/app/ui/settings/SettingsProfileNames.kt`（新增）— `uniqueProfileName` 纯函数（base → base 2 → base 3…）。
- `app/src/test/java/com/simplechat/app/ui/settings/SettingsProfileNamesTest.kt`（新增）— 6 个用例锁定重名去重规则。
- `app/src/main/res/values/strings_settings_ia.xml`、`values-en/strings_settings_ia.xml` — 新增 `settings_group_connection_data`（连接与数据 / Connection & data）；移除不再用的 `settings_group_models`、`settings_group_data`。
- `app/src/main/res/values/strings_api_config.xml`、`values-en/strings_api_config.xml` — 新增 `api_profile_default_name`（新配置 / New profile）。
- `app/src/androidTest/java/com/simplechat/app/HistoryShellRegression.kt` — 根页点 `settings_data_entry`，并断言二级页顶栏 `settings_data`。
- `app/src/androidTest/java/com/simplechat/app/ServiceConfigUiRegression.kt` — 根页「语音与朗读」改用 `settings_voice_and_read_aloud`、关闭态摘要用 `settings_state_off`；移除已删除的 `service_shared_settings` 断言，改为验证 profile 行 / 工具分区；新增「新建配置直达编辑页」检查（仅编译，未在设备跑）。
- `docs/SETTINGS-IA.md`、`docs/API-CONFIG-FLOW.md` — 同步本轮结构与动线。

未改（有意）：`SettingsScreenParts8.kt` 的 `ApiPage` 分步表单（API 配置专项产物）、`SettingsNav*` / `SettingsPage` 枚举 / parent、共享 `strings.xml` / `values-en/strings.xml`（仅其他代理追加）。

## 9. 验证

- `:android-app:compileDebugKotlin`：**BUILD SUCCESSFUL**（最终代码树；期间两次失败为并行代理 `data/WallpaperFiles.kt`、`data/import/ChatboxV3.kt` 的临时编译错误，均在其修复后重跑通过）。
- `:android-app:compileDebugAndroidTestKotlin`：**BUILD SUCCESSFUL**（androidTest 选择器同步 + 新增「新建配置直达」断言可编译；未在设备/模拟器运行）。
- `:android-app:testDebugUnitTest --tests "com.simplechat.app.ui.settings.*"`：**BUILD SUCCESSFUL**，**15 个测试类共 157 项全部通过**（含新增 `SettingsProfileNamesTest` 6 项；`SettingsNavControllerTest` 39 项：页面表、parent/depth、返回路径均未动；`SettingsDialogsControllerTest` 12 项未受「不再弹新建对话框」影响——状态机仍保留复制/重命名所需的 `ApiProfileName` 路径）。首次运行先被 `RevealGeometryTest.kt`（并行代理编辑中的测试文件）与一次 `kspDebugUnitTestKotlin` 并发失败挡住，等待重试后通过。
- 未做：设备/模拟器截图与 androidTest 设备回归（lead 统一做）；旧 key 清理与翻译文件同步不在本任务范围。

## 10. 平板/宽屏响应式设置（悬浮面板）

> 详细设计与验证见 `docs/TABLET-SETTINGS.md`。本节只记录它和设置 IA 的关系：**一级/二级/三级映射、`SettingsPage` 枚举、parent 关系、所有入口与子页完全沿用前文，没有新增或删除任何页面**；变化的是“外壳”和“空间不足时的呈现”。

| 窗口 | 呈现 | 首屏（普通入口） | 一级入口怎么找 | 返回 |
|---|---|---|---|---|
| 宽 < 600dp 或最短边 < 480dp（手机、横屏手机、极矮分屏） | `COMPACT`：现状全屏逐级 | `ROOT`，与原行为一致（重开保留上次页） | 根页 4 组 9 行 | 原逻辑 |
| 600 ≤ 宽 < 840dp 且最短边 ≥ 480dp | `FLOATING_SINGLE`：居中悬浮面板、单栏 | `ROOT` 一级目录单栏（“空间不够只显示第一级界面”） | 首屏即 `ROOT` 目录；进入一级页后返回回目录 | 子页→父页；一级页→`ROOT`；`ROOT`/关闭/scrim→关闭浮层 |
| 宽 ≥ 840dp 且最短边 ≥ 480dp | `FLOATING_TWO`：居中悬浮面板、左栏 + 右栏 | `USAGE`（官方“账户余额”/非官方“用量统计”） | 左栏常驻，覆盖根页 4 组 9 个入口（语言为行内菜单） | 子页→父页（只回右栏）；一级页/`ROOT`/关闭/scrim→关闭浮层 |

- **每次打开**：浮层模式的普通入口每次打开都回到本模式默认页（单栏 `ROOT`、双栏 `USAGE`）；本次打开内记住当前页；Activity 重建（换语言）不重置。手机 `COMPACT` 保持“深链变化才跳页、普通重开保留上次页”的既有语义。
- **深链**：`startAtImageApi → IMAGE_API`、`startAtApiProfiles → API_PROFILES` 在所有模式下仍优先于默认页；深链页返回仍关闭浮层回聊天（沿用现有 `previousPage` 早退）。
- **左栏**：分组/顺序与根页一致——连接与数据（数据、API 配置、账户余额/用量统计）、对话（对话体验、语音与朗读、预设）、外观与显示（外观、语言行内菜单）、关于（关于）。子页高亮所属一级入口（`TRASH → DATA`、`API_PROFILE → API_PROFILES`、`CHAT` 子页 → `CHAT`、`VOICE_API → VOICE`、`LICENSES/DIAGNOSTICS → ABOUT`）。
- **`MEMORY`**：枚举 `parent = CHAT`（Round 38；入口在「对话体验 → 搜索与记忆」）；手机、单栏浮层、双栏左栏统一按 CHAT 子页处理——返回 `CHAT`、左栏高亮 `CHAT`，进入为前进转场、返回为后退转场。旧的「手机回 `ROOT`、浮层特判 CHAT」已删除。`SettingsNavControllerTest` / `SettingsTabletNavigationTest` 已同步锁定。
- **可点区域 = 视觉行（Round 38）**：主题编辑器的 `TextSwitch` 行改为整行 `toggleable(role=Switch)`、最小高度 48dp，右侧开关只保留视觉与拖拽手势（`clearAndSetSemantics {}`），不再出现「只有 38×22dp 开关能点、标签是死的」；展开/折叠行补 `stateDescription`（已展开/已折叠），API 与主题编辑器统一文案为「高级选项 / Advanced options」。
- **服务页返回校验有可见反馈（Round 38）**：`IMAGE_API` / `SEARCH_API` / `FILES_API` 的「返回时自动保存」若被校验拒绝（如启用生图 API 但未选模型 `error_no_model`），页面保持不离开，并在行内错误之外补一条 Toast（`ServiceApiDialog.kt`），不再出现「点返回没反应也没有提示」；截图 `07-03-image-api-error.png`。
- **不改设置内容**：`SettingsPageHost` 是唯一页面接线（只新增可选 `contentMaxWidth`，手机仍 640dp）；对话框、导入导出、主题编辑器、语言切换、回收站、API 编辑/工具 API、预设、诊断全部复用原实现。新增文案只有 `strings_tablet_settings.xml` 的 `settings_close`（关闭设置 / Close settings）。
- **壁纸/背景**：浮层模式下设置层透明、聊天层不做视差，整屏 scrim 统一压暗聊天页 + 宽屏侧栏，壁纸连续可见；面板内才用主题表面。手机全屏设置与收藏页的过渡不变。
- 测试：`SettingsLayoutTest`（断点/几何/scrim）+ `SettingsTabletNavigationTest`（默认页/打开重置/深链/返回策略/左栏高亮与覆盖）为 JVM 纯测试；设备截图与既有窄屏回归由 lead 统一验收。
