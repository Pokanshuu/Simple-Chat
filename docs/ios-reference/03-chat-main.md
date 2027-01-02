# 03 主聊天页（模块 01，截图前缀 `01-`）

> 源码：`ui/chat/ChatScreen.kt`（主体/布局）、`ChatScreenParts1–3.kt`、`TopBar.kt`、`EmptyState.kt`、`MessageList.kt`、`MessageListParts1–4.kt`、`ProcessPanel.kt`、`ThinkingHeader.kt`、`StickyThinkingHeader.kt`、`TimelinePanel.kt`、`ReplyTimelineView*.kt`、`TimelinePanelParts1.kt`、`SourceSheet.kt`、`MessageIndex.kt`、`ChatModels.kt`、`ChatScreenParts3.kt`（Banner/索引面板）。
> 入口：完成引导后即聊天页；或任何会话打开。历史/侧栏点会话、搜索命中、收藏“打开原消息”都进入同一页。
> 相关文档：输入栏与面板见 04；长按/分享/编辑见 06；大纲见 05；文案全集见 `app/src/main/res/values/strings.xml` 与 `strings_compaction.xml`。

## 0. 页面分层（自下而上）

1. **页面底 + 壁纸层**：`pageBackground`；若有全局/会话壁纸则绘制壁纸（含主题壁纸参数：暗化/亮度/对比度/饱和度/模糊/翻转，见 12）；壁纸在底部有 alpha 渐隐；消息内容有底部蒙版（有壁纸时用 alpha 蒙版让内容化开，无壁纸时用 pageBackground 渐变）。`[C]`
2. **消息视口**：`LazyColumn` 正序（最旧在下标 0，最新在末尾），进入会话时首帧定位到底部；内容左右 16dp（默认）或宽屏居中 720dp + 10dp 内边距；消息条目间 18dp（首条 0）；消息 footer 前 12dp。`[C]`
3. **顶部**：`ChatTopBar`（状态栏安全区 + 48dp 行）。
4. **底部**：`ChatBanners`（输入栏上方，贴输入栏）+ `InputBar` + 输入面板（04 文档）；`imePadding` + `navigationBarsPadding`。
5. **浮层**：回到底部按钮（右下，输入栏上方 12dp）、对话滚动条（右缘，仅滚动/拖动时可见）、消息长按菜单、来源底部面板、分享模式（换成分享顶栏/底栏）、索引面板（END 侧滑抓手由 RevealScaffold 提供，见 05）、图片查看/裁剪、AI 编辑、删除/收藏弹窗（06）。
6. **手势层**：`RevealScaffold` 包裹整页；向左滑打开右侧大纲、向右滑打开左侧抽屉。`yieldAt` 让输入栏区域不抢侧滑（在输入框上横向拖动是选词/光标）；横向滚动区（代码/表格）也豁免；输入栏有内容时从输入栏内起手不会触发侧滑。分享多选、文字选择、语音录音时禁用侧滑。`[C]`

> iOS 提示：整页手势与内部横向滚动（代码块/表格/输入框选词）冲突是最大风险点。至少做到：**从输入栏起手、从横向可滚动区起手不触发抽屉/大纲手势**；或改用边缘手势/按钮打开（记录为已知偏差）。

---

## S01-01 顶栏（ChatTopBar）

**截图**：`01-01-chat-topbar-auto-read.png`（有朗读能力：音量图标 + 新建对话）；变体：`01-01-chat-topbar-no-read.png`（关闭朗读后仅新建对话，P2）、`01-01-chat-topbar-long-title.png`（长标题省略，P1）、`01-01-chat-topbar-auto-read-on.png`（自动朗读开启：音量图标主题色，P1）。
**入口**：聊天页常驻。`[C]`
**布局**：`Row` 全宽、状态栏 padding、最小高 48dp、左右 8dp、子项间距 2dp、垂直居中：
- 左：48dp 圆形点击区 + 22dp `Menu`（☰，`contentDescription=历史对话`）。
- 中：会话标题，`titleSmall`（约 13.9sp Medium），`onBackground`，单行省略，左边距 8dp，占满剩余宽度。新对话未命名时标题为 `新对话`（`conversation_default_title`）；历史无标题回落 `未命名会话`（`history_untitled`）。
- 右：若朗读可用（`ReadAloudEnabled && readAloudAvailable`）：音量图标（自动朗读开：`volume-2`，主题色；关：`volume-x`，`onBackground`）与 `MessageSquarePlus`（新建对话）成对融合（`FusedIconPair`），各 22dp、48dp 热区；否则只显示新建对话图标。朗读不可用（设备无 TTS 引擎等）时音量按钮整颗不出现。
**交互/状态**
- 点 ☰：收键盘/面板，然后打开抽屉（宽屏则切换 256dp 常驻侧栏显隐）。`[C]`
- 点音量：切换当前会话/全局自动朗读（`autoReadAloud`）；关闭时会停止正在播放的朗读。`[C]`
- 点新建：触觉反馈（LongPress 档）→ 收键盘 → 新建会话 → 收面板 → 恢复跟底。`[C]`
- 双击顶栏（两次轻点，间隔在系统双击阈值内、位移在 touchSlop 内）：消息列表滚到顶部（不改变“跟底”状态，但会解除 detached 吗？代码：`scrollFollow.detach(); scrollToItem(0)`）。`[C]`
- 单击顶栏任意处：收键盘并清焦点（文字选择中除外）。`[C]`
- 标题过长：单行省略号。`[C]`
- 分享多选激活时顶栏换成 `MessageShareTopBar`（见 06）；删除多选时同样。`[C]`
**iOS 注意**：顶栏建议自定义 `HStack`（不要用系统导航栏默认大标题/毛玻璃背景），否则标题居中、图标大小、双击回顶语义都不同。图标 48pt 热区、22pt 视觉；标题居中需要“左图标 + 中间弹性标题 + 右侧动作”布局，标题可省略。自动朗读的两个图标状态放在同一组，不要把音量拆到别处。`[V]` 长标题在窄屏/英文/大字号下省略位置；深色下图标对比度。
**确认状态**：结构/文案/交互 `[C]`；视觉 `[V]`。

---

## S01-02 空态（EmptyState）

**截图**：`01-02-chat-empty.png`（默认 Simple Cat 图标）；变体：`01-02-chat-empty-classic-icon.png`（经典图标风格，P1）、`01-02-chat-empty-dark.png`（P1）、`01-02-chat-empty-wallpaper.png`（有壁纸/半透明，P1）、`01-02-chat-empty-en.png`（P1）。
**入口**：新建对话且无消息；删光当前会话消息后；首次引导完成进入。`[C]`
**布局**：在消息区域垂直居中（避开输入栏高度与底部安全区）：`Column` 水平居中、左右 32dp：44dp 图标（`SimpleCat` 或经典 `ClassicMessageSquare`，颜色=主题色）→ 18dp 间距 → 文案 `一起对话，开始创作吧`（`titleLarge`、`onBackground`、居中）。`[C]`
**状态**
- 图标风格由设置 → 外观 → 图标风格（`useSimpleCatIcon`）决定；默认 Simple Cat。`[C]`
- 当可用高度不足以放下内容时，空态按 `(可用高 - 内容高)/64dp` 线性淡出，避免压到输入栏。`[C]`
- 空态下没有建议问题、没有模式切换、没有副说明（设计上刻意只有一句）。`[C]`
- 此时消息区空白但顶栏、输入栏照常显示；历史会话存在时不影响空态（空态由当前会话消息数量决定）。`[C]`
**iOS 注意**：用消息区的 `overlay`/`ZStack` 居中，并减去输入栏高度；不要用 `Spacer` 把文案顶到屏幕正中导致被键盘/输入栏遮住。图标跟随“图标风格”设置；Simple Cat 需内嵌 SVG/PDF 资源（Android `ic_simple_cat`）。`[V]` 图标 44pt 的视觉、文字与壁纸叠加可读性、上下留白比例。
**确认状态**：结构/判定 `[C]`；视觉 `[V]`。

---

## S01-03 正常多轮对话（消息列表）

**截图**：`01-03-chat-conversation.png`（主：2–3 轮用户+助手，含列表/代码/公式/粗体/链接）；变体：`01-03-chat-long-markdown.png`（P1：表格、代码块、引用、任务列表、Mermaid、长回复）、`01-03-chat-dark.png`（P1 深色）、`01-03-chat-wallpaper.png`（P1 有壁纸）、`01-03-chat-en.png`（P1）、`01-03-chat-tablet-wide.png`（P1 平板 720dp 列宽 + 侧栏）。
**入口**：历史会话 / 新会话发送消息 / 收藏打开原消息 / 搜索命中。`[C]`
**布局**
- 用户消息：靠右；气泡最大宽 82% 屏宽；`BubbleShapeOut`（18/18/6/18，右下尾角小）；底 `userBubble`（或自定义气泡色，见 12）；内边距 14dp×11dp；附件在前、文字在后（8dp 间距）；文字 `bodyLarge` 用户字体/自定义颜色；可折叠（>10 行）。`[C]`
- 助手消息：靠左、占满内容宽（不画气泡底/边框，仅按压时 `fieldBackground` 高亮）；无头像；内容自上而下：附件（若有，先于正文；生图消息除外）→ 思考/时间线面板（若有）→ 生成图片（若生图消息）→ 正文（Markdown）→ 来源条（若有）→ 错误（若有）→ 操作栏（在消息本体之外、消息下方）。`[C]`
- 消息行之间 18dp；助手消息的正文与操作栏之间 12dp（代码 `MessageGap`）；操作栏左对齐，用户消息无操作栏。`[C]`
- 列表不做“用户/助手头像”、不做分隔线、不做时间戳分组（历史时间只在抽屉/搜索/收藏里）。`[C]`
**Markdown 渲染（`ui/markdown/*`）**：标题、段落、粗斜体、删除线、链接、行内代码、围栏代码块（语言标签/复制按钮/折叠长代码）、引用、有序/无序/任务列表、表格（横向滚动）、分割线、行内/块级 LaTeX 公式（含分段/方框兼容）、Mermaid 图（`assets/mermaid` + WebView 渲染，`[V]` 加载态/失败态）、引用角标 `[n]` 映射来源。`[C]` 结构 / `[V]` 视觉一致性。
**交互**
- 点用户气泡 → 进入“修改输入”（见 04/S02-09），输入栏轻跳 6dp 后回落；不是弹窗。`[C]`
- 点助手正文 → 切换“peek”：在该条操作栏中部显示 `模型名 · token 数`（`labelSmall`、`placeholder`）；再点收起；不打开菜单。`[C]`
- 双击助手正文 → 进入该条“选择文本”态（见 06/S04-xx 与 `docs` 选区说明）。`[C]`
- 长按消息 → 弹长按菜单（06 文档）。`[C]`
- 文字可点击：链接（系统浏览器/内置打开）、引用角标 → 来源面板（见 S01-12）、附件图片 → 图片查看器。
**iOS 注意**：用户气泡的 18dp 圆角 + 6dp 尾角、最大宽 82%；助手正文不套卡片。Markdown 的代码块/表格/公式是最大工作量：若用 `WKWebView` 做正文，必须处理高度自适应、长文滚动、文本选择/调出菜单与原生手势冲突；若用 `AttributedString` + 自定义布局，需补齐表格横向滚动/公式/Mermaid。建议先保证段落、标题、代码、列表、引用、行内代码正确，再补表格/公式/Mermaid。`[V]` 全部。
**确认状态**：结构/规则 `[C]`；Markdown 渲染、壁纸/玻璃、字号、深色 `[V]`。

---

## S01-04 等待首字与流式生成（Waiting / Streaming）

**截图**：`01-04-chat-streaming-thinking.png`（生成中：思考栏 + 加载/正文流式 + 停止按钮）；变体：`01-04-chat-waiting-first-token.png`（P1：仅等待占位、无思考）、`01-04-chat-streaming-no-thinking.png`（P1 模型不思考，只出正文流）、`01-04-chat-streaming-body.png`（P1 正文已开始、思考已收口）、`01-04-chat-streaming-dark.png`（P1）。
**入口**：发送消息后未完成；重新生成；继续生成；编辑并发送（重发）；切换模型/思考后发送。`[C]`
**布局与状态**
- **首 token 前**：助手正文位置显示 `WaitingIndicator`：与思考标题同一行位置（左对齐、左侧 8dp 内缩补偿）；15dp 旋转弧（或 Simple Cat 模式的小猫加载动画）+ 加载词（默认从 `reply_waiting_phrases` 随机选一条，或用户自定义加载词，末尾省略号按秒从 0 到 3 循环）；文字 `titleSmall`，颜色默认跟随主题色（`loadingWordsUseThemeColor`），否则 `processText`。`[C]`
- **生成中**：无“正在生成”文字；消息底部操作栏位置留空（不挂操作栏），避免结束时跳动；输入栏发送键变停止（■），`contentDescription=停止生成`。`[C]`
- **思考进行中**：显示思考标题（`Sparkles` 图标 + `正在思考` 或搜索/浏览步骤对应文案；无箭头，不可点）；下方流式内容按设置显示：`生成中=全部展开` 或 `显示部分（最后约 4 行）`（`TailContent` 高 96dp 上限、底部对齐、顶部渐隐；正文 `bodyMedium`、`processText`）；流式期间不播放展开/折叠高度动画。`[C]`
- **思考结束**：标题变 `已思考` / `已思考（用时 N 秒）`（只有真实思考文本才显示；可用于展开时出现箭头 `ChevronDown/Up`，可点展开/收起）。正文开始后，思考面板在流式结束前若 `生成结束=自动折叠` 立即收起；选“保持展开”则保留。`[C]`
- **正文流式**：正文实时 Markdown 渲染（非纯文本），随到达增高；滚动跟随逻辑：用户未离开底部时自动跟底，离开后不抢滚动；展开/收起任何折叠块会停止跟底。`[C]`
- 错误/停止见 S01-08；长内容、代码块、公式在流式中的样式与定稿一致（流式结束后不重排级变化）。`[C]` 设计 / `[V]` 视觉。
**iOS 注意**：流式更新必须**节流**（Android 按批/按帧采样；iOS 可每 30–50ms 或每 N 个字符刷新一次）；思考区与正文同属一条消息，注意状态：等待首字 → 思考流 → 思考结束/正文开始 → 完成。跟底采用“用户意图”模型：用户上滑即停止跟底，滚回底部恢复；流式增高时不要强制动画滚到底（用非动画 `scrollTo` 或底部锚定）。`[V]` 等待占位/思考尾巴/正文流式的视觉与掉帧。
**确认状态**：状态机与文案 `[C]`；流式渲染性能/视觉 `[V]`。

---

## S01-05 思考过程面板（ProcessPanel：OpenAI 通道 / 非时间线）

**截图**：`01-05-chat-thinking-collapsed.png`（已完成、折叠）；变体：`01-05-chat-thinking-expanded.png`（展开全文：左侧 1.5dp 竖线 + 文本）、`01-05-chat-thinking-sticky.png`（展开块滚出顶部后，标题吸附在消息区顶部，P1）、`01-05-chat-thinking-dark.png`（P1）。
**入口**：助手消息带 `reasoning`（非扩展通道时间线）。`[C]`
**布局**
- 标题行 `ThinkingHeader`：`Sparkles` 15dp（`processText`）+ 文案 `titleSmall` +（可点时）16dp 上/下箭头；整体 `PillShape`、点击热区（左右 8dp 上下 4dp）并向左偏移 8dp 使图标左缘与正文对齐。`[C]`
- 文案（`thinkingLabel`）：流式中 `正在思考`；完成且有秒数 `已思考（用时 N 秒）`；完成无秒数 `已思考`；非流式且没有正文 `已停止`。`[C]`
- 展开态：左 1.5dp 竖线（`thinkingRailColor`，`processBar` 系）、间距 13.5dp、内容 `ProcessChunkedText`（`bodyMedium`、`processText`）；超长按块渲染。折叠态不显示内容。流式中始终显示：展开→全文随流增长；非展开→尾巴 96dp（顶部淡出 22dp）。`[C]`
- 吸附标题 `StickyThinkingHeader`：展开思考块第一条可见且其标题已滚出视口顶部时出现，贴在消息区顶部（消息区裁剪顶部 inset）；显示 `Sparkles` + 已思考用时 + 向下箭头（点击收起该思考并停跟底）；不铺实色背景，壁纸/底色自然透出；当分享多选/文字选择/侧滑激活时禁用。`[C]`
**行为**：点标题切换该条思考展开/收起；手动状态按消息 ID 记忆（离开列表再回来仍保留）；点击会停止自动跟底；流式中标题不可点（没有箭头）。`[C]`
**iOS 注意**：`StickyThinkingHeader` 是容易漏掉的交互：需要根据第一条可见消息的思考面板位置做 overlay（可用 `GeometryReader`/`PreferenceKey` + 简单裁剪，或简化成 `.safeAreaInset` 固定在顶栏下）。若做，务必保证展开后正文向下生长、视口不跳。`[V]` 折叠/展开过渡、长思考渲染、吸附条与壁纸叠加。
**确认状态**：`[C]`；视觉/交互顺滑 `[V]`。

---

## S01-06 时间线面板（TimelinePanel：Anthropic/扩展通道）

**截图**：`01-06-chat-timeline-done.png`（思考 + 搜索步骤 + 正文 + 来源条）；变体：`01-06-chat-timeline-running.png`（P1：正在搜索/正在浏览/正在阅读步骤进行中）、`01-06-chat-timeline-expanded.png`（P1 展开全部步骤）、`01-06-chat-timeline-failed.png`（P1：步骤失败态）、`01-06-chat-timeline-stopped.png`（P1：停止后无正文的“已停止”）。
**入口**：消息 `timeline` 非空（OpenAI 兼容通道不产生；Anthropic 扩展/搜索/读链接会）。`[C]`
**布局与状态**
- 头部复用 `ThinkingHeader`（与 S01-05 同一套措辞）：有答案时 `已思考（用时 N 秒）`/`已思考`（仅当有真实思考块）；无答案未完成时按最后步骤：搜索进行中 `正在搜索`，思考/其他 `正在思考`；无答案且非流式 `已停止`；最后思考块已收口但正文未到 → `已思考（用时 N 秒）`。没有思考块时无标题，直接展示步骤。`[C]`
- 步骤列表（竖向间距 10dp；流式中始终显示，定稿后仅展开时显示）：
  - `ThinkingStep`：左侧圆点+细竖线（gutter），正文 `processText`；流式展开/尾巴节奏与 ProcessPanel 一致（设置 `duringFull`）。
  - `Preamble`：工具调用前的引导文字（`processText`、`bodyMedium`，淡入淡出 180/120ms）。
  - `SearchStep`：`Search` 图标 + 文案；进行中 `搜索 <关键词>`（`search_intro` + query）或 `正在搜索`；失败 `联网搜索暂不可用`；成功但有结果/无结果时 `搜索到 N 个网页` / `已阅读 N 个网页`（不同搜索种类）；无内容时 `未搜索到合适内容` / `未搜索到相关内容`；成功后右侧堆叠站点图标 + 可点开来源面板（`sources` 非空且状态非 WIP）。无结果/失败态显示 16dp `Close`（红）或 `Check`（红/成功）状态图标（`Chip`）。`[C]`
  - `OpenStep`：`Globe` 图标 + `浏览 N 个页面`（单页 `浏览 1 个页面`）；失败 `浏览页面失败`；可展开/点击 `PageChip` 打开页面？——展示页面标题/链接 chip（`[C]` 结构，`[V]` 视觉）。搜索打开失败提示 `浏览失败`（tooltip/行内）。
  - `FindStep`：`Globe` 图标 + `查找关键词`；失败 `查找失败` / `未查找到相关内容`。
  - `ReadLinkStep`：`MessageSquare` 图标 + `正在阅读`。
- 来源条 `SourcesStrip`（在正文下方、操作栏区域之前）：胶囊（`CircleShape`、`card` 底 × `LocalFloatingBaseOpacity`、内边距左右 11/5、上下 5）；左侧最多 4 个 18dp 站点图标叠放（步进 12dp，后出现的被先出现的压住）；右侧 `labelMedium` `N 个来源`（`processText`）；点击打开来源底部面板（全部来源）；正文引用角标 `[n]` 点击打开只含该来源的面板。`[C]`
- 生图步骤：`hasGeneratedImage` 时视为有正文，标题用思考用时。
**iOS 注意**：时间线的“步骤 + 来源 + 引用角标”是三个联动的层级，最容易漏的是：没有思考块但有搜索步骤时（无标题直接出步骤）、流式中时全部显示、定稿后只在展开时显示、来源角标 `[n]` 与来源编号一致。站点图标可能失败回退（`SiteIcons.kt`），要做占位/首字母。`[V]` 所有步骤样式与失败态。
**确认状态**：步骤类型/文案/条件 `[C]`；视觉与真实搜索结果 `[V]`/`[?]`。

---

## S01-07 长用户消息折叠

**截图**：`01-07-chat-user-folded.png`（>10 行，右下渐隐 + 半透明胶囊按钮）；变体：`01-07-chat-user-expanded.png`（P1 展开）、`01-07-chat-user-search-expanded.png`（P2 搜索命中自动展开）。
**入口**：用户消息超过 10 行（`UserBubbleCollapsedLines=10`）。`[C]`
**布局/状态**
- 收起：`Text` `maxLines=10`、`overflow=Clip`；右下 140dp 半径径向渐隐；右下角悬浮 40×22dp 半透明胶囊按钮（`card` 底 72% alpha，仅 14dp 向下箭头 `ChevronDown`，无文字；无障碍描述为“展开全部” `msg_expand_all`）；`[C]` 细节值见 `MessageListParts2.kt`。
- 展开：切成多块 `Text` 渲染（超长时），`animateContentSize` 220ms；胶囊按钮图标变为 `ChevronUp`，无障碍描述“收起”（`md_collapse`）；展开/收起触发停跟底。
- 搜索命中该消息正文时自动展开（`LaunchedEffect(search)`）。`[C]`
- 行数溢出检测由 `onTextLayout` 的 `didOverflowHeight` 驱动（始终组合收起态 Text）。`[C]`
**iOS 注意**：折叠判定要基于渲染后行数（`Text` 布局/`NSAttributedString` 行数）；渐隐用 `mask`（线形或径向）实现；展开时不要改变列表锚点（向下生长）。胶囊按钮不要拦截气泡的点击/长按。`[V]` 渐隐效果与按钮位置、长文本命中。
**确认状态**：`[C]`；视觉 `[V]`。

---

## S01-08 助手消息错误态

**截图**：`01-08-chat-error-basic.png`（红字 + “重试”）；变体：`01-08-chat-error-content-risk.png`（P1/`[?]`：内容风险 → “跳过附件和工具重试” + “重试”）、`01-08-chat-error-no-key.png`（P1：未配置 Key + “选择模型”/“重试”）、`01-08-chat-error-file-service.png`（P2：文件服务不匹配 → 额外“跳过附件和工具重试”）、`01-08-chat-error-dark.png`（P1）。
**入口**：请求失败/中断/上下文超限/模型拒绝等；消息 `status=ERROR` 且 `errorMessage` 非空。错误文案已本地化并持久化在消息里（切换语言后旧消息仍显示当时的文案）。`[C]`
**布局**：正文（可能为空）下方 8dp → 错误文字（`labelMedium`、`danger`，可多行）→ 6dp → `FlowRow`（间距 8dp/6dp）的胶囊按钮：
- 默认（非内容风险、非生图消息）：`选择模型`（打开输入面板的“思考与模型”页；`ChatScreen` 始终传入 `onChooseModel`，所以默认错误都有）→ `重试`（`Refresh` 图标，重新请求该条）。`[C]`
- 若错误是 `provider_content_risk`（内容风险）：**只**显示 `跳过附件和工具重试`（`error_retry_without_attachments_tools`；不显示 `选择模型`、`重试`）。
- 若错误是 `service_file_endpoint_mismatch`（文件服务不匹配）且可见文本严格等于当前/英文资源：在 `选择模型`/`重试` 之外**额外追加** `跳过附件和工具重试`（`onRetryWithoutAttachmentsAndTools`）。
- 图片生成消息的错误不显示普通“重试”胶囊（生图有自己的重试/停止控件，见 S01-09）；但 `选择模型` 仍可能按上面的非内容风险分支出现（生图错误不在内容风险时）。`[C]` 条件。
**常见错误文案（`strings.xml` `error_*`，由 `userMessage()` 归一化）**：`尚未配置 API Key。请在设置 → API 配置中填写后重试。`、`还没有选择模型。请在设置 → API 配置里选一个（自定义端点先「测试连接」拉取，或手动填写模型 id）。`、`API Key 无效或已过期，请到设置里重新填写`、`账户余额不足，请充值后重试`、`请求太频繁，请稍等片刻再试`、`连不上网络，请检查网络或代理后重试`、`连接超时，请稍后重试`、`对话太长，请压缩上下文后重试。`、`本轮内容超出模型上下文上限，请压缩上下文或减少附件` 等；具体归一化规则见 `docs/ERROR-POLICY.md`。`[C]`
**iOS 注意**：错误与消息同体持久化（不是一次性 toast）；错误消息的操作按钮状态由错误类型决定，不要用统一“重试”。`FlowRow` 在窄屏自动换行；中文长错误可能 2–3 行，注意与操作栏的间距。`[V]` 各种错误文案长度/按钮布局；`[?]` 真实触发内容风险/文件服务错误。
**确认状态**：条件与文案映射 `[C]`；视觉/真实错误 `[V]`/`[?]`。

---

## S01-09 图片生成消息（Assistant image generation）

**截图**：`01-09-chat-image-generating.png`（生成中：网格占位/加载）；变体：`01-09-chat-image-done.png`（P1：成品图，可点开查看；可能带提示/重试按钮）、`01-09-chat-image-failed.png`（P1/`[?]`：失败 + 重试）、`01-09-chat-image-stopped.png`（P2 已停止）。
**入口**：助手消息 `imageGeneration=true`（独立工具 API 生图或原生生成）。`[C]`
**布局/状态**（`AttachmentsParts1.kt`）
- 生成中：`ImageGenerationGrid(running=true)`（图片网格/占位骨架，`[V]` 视觉）；下方文案 `正在生成图片`。
- 失败：文案 `图片生成失败` + 按钮 `重试`；停止：`已停止生成` + 重试；完成：图片（`BubbleImage`/`GeneratedImageContent`，按请求画幅比例预览，点击 → 查看器）+（若这条来自未真正使用生图的请求，会有胶囊按钮 `直接生成`，`image_generate_direct`）。
- 生成中/失败时操作按钮：`重试` / `停止`（`SimpleTextAction` 样式，主色，`image_generate_retry`/`image_generate_stop`）；由 `GeneratedImageContent` 内部渲染。
- 该消息同样有操作栏（复制/编辑/删除/收藏/重新生成）；操作栏在图片消息下照常显示。
- 若本轮有生图但无可用图：`image_tool_not_called` 等错误文案（`本次没有收到有效的生图调用，未生成图片。` 等）进入错误态。
**iOS 注意**：图片消息的“模型名/尺寸/画幅”数据来自请求/附件；要保留比例占位避免流式/加载时布局跳动；生成中允许停止（会结束本轮并保留占位状态）。`[V]` 占位动画、失败/停止视觉、图片圆角。
**确认状态**：条件/文案 `[C]`；视觉 `[V]`；失败/停止态 `[?]` 需真实 API/loopback。

---

## S01-10 压缩边界标记

**截图**：`01-10-chat-compaction-boundary.png`（“已压缩”圆点+文字）；P1。
**入口**：当前对话存在活动压缩摘要（`activeCompaction.throughMessageId` 对应消息之后）。`[C]`
**布局**：在边界消息下方（有操作栏则在操作栏下方）居中一行：6dp 主题色圆点 + 6dp 间距 + `已压缩`（`labelSmall`、`placeholder`）；上下 6dp；无障碍合并朗读 `此前的消息已被压缩，模型看不到`。`[C]`
**行为**：纯展示；压缩后的旧消息仍在本地、仍可看（模型不可见）；与摘要编辑/放弃见 04 上下文面板。`[C]`
**iOS 注意**：边界标记位置由活动压缩的 `throughMessageId` 决定，不要硬编码“最后 N 条”；`已压缩` 标记与消息在多版本/分支切换后要跟随正确路径。`[V]` 位置/颜色。
**确认状态**：`[C]`；`[V]`。

---

## S01-11 消息元信息（peek）、版本切换、已删除占位

**截图**：`01-11-chat-peek-meta.png`（点助手正文后操作栏出现 `模型名 · N tokens`）；变体：`01-11-chat-variants.png`（`‹ 2/3 ›` 在操作栏左端，P1）、`01-11-chat-deleted-navigation.png`（`消息已删除` 占位，P1/P2）。
**元信息（peek）**：点助手正文切换；显示在操作栏中段（弹性空白区）：`模型名 · N tokens[ · 另有 M 个附件大小未知]`（`labelSmall`、`placeholder`，单行省略）；模型为空（老数据）只显示 token；token 只算进上下文的正文+附件，不算思维链。`[C]`
**版本切换**：`VariantSwitcher`：`‹` 圆钮（30dp/16dp 图标，第一版禁用）+ 计数 `index+1/count`（`labelSmall`、等宽数字 `tnum`、居中、最小宽按最大计数预留）+ `›`。出现在操作栏最左侧（若 `variantCount>1` 且不在分享多选）；如果消息是“末条独立操作栏”情况，用户消息的版本切换在消息下方右对齐，助手在左对齐；`deletedNavigation` 消息在版本切换旁显示 `消息已删除`（`processText`）。`[C]`
- 切版本会重建路径（旧分支下游让位）并锚定操作栏；`[C]`
**已删除占位**：删除“当前版本和后续分支”等操作后，被删消息作为导航占位显示 `消息已删除`（非真实消息）；无操作栏。`[C]`
**iOS 注意**：`VariantSwitcher` 的计数宽度必须预留（等宽数字），否则切换 9/10 时行跳动；切版本是修改当前活跃路径，不是只换展示（后续请求上下文随之变化）——复刻时以 Rust/共享规则为准。`[V]` 版本切换视觉、删除占位。
**确认状态**：`[C]`；`[V]`。

---

## S01-12 来源底部面板（SourceSheet）

**截图**：`01-12-source-sheet-multi.png`（多条来源，列表两行截断）；变体：`01-12-source-sheet-single.png`（单条：展开全文 snippet）、`01-12-source-sheet-empty.png`（`这次没有可展示的来源`，P2/`[?]`）、`01-12-source-sheet-dark.png`（P1）。
**入口**：点 `SourcesStrip`（全部来源）；点正文引用角标 `[n]`（只含该来源）。`[C]`
**布局**：全屏 `Dialog`（`usePlatformDefaultWidth=false`，底部对齐）：
- 遮罩 `colors.scrim` 全屏，点遮罩关闭；卡片吞点击。
- 底部卡片：全宽、顶部圆角 24dp、`card` 底、最大高 70% 屏高、`navigationBarsPadding`、上 14dp/下 8dp。
- 标题行：`搜索结果`（`titleSmall`、`onSurface`）+ 8dp + `N 个来源`（`labelMedium`、`placeholder`，复数）+ 弹性空白 + 30dp 圆钮（`fieldBackground` 底、16dp `Close`、`processText`）。
- 列表可滚动：每行左右 20dp、上下 11dp：
  - 第 1 行：站点图标 16dp + 站点名（`labelMedium`、`processText`，单行省略；空则 host）+（可选）`· 日期`（`labelSmall`、`placeholder`，取 `pageAge` 前 10 字符）+ 右侧编号徽标（`labelSmall`、`processText`、`markdownInlineCode` 底、圆角 50%、左右 6dp 上下 1dp）。
  - 5dp 间距；标题（`bodyMedium`、`onSurface`；单条来源时不限行数，多条时最多 2 行省略；标题空用 URL）；3dp 间距；摘要（`labelMedium`、`placeholder`；单条不限行，多条最多 2 行）。
  - 整行可点：打开 `source.url`（系统浏览器；空 URL 不打开）。`[C]`
- 空列表：标题行仍在，正文 `这次没有可展示的来源`（`bodyMedium`、`placeholder`，左右 20dp 上下 16dp）。`[C]`
**iOS 注意**：实现为 `.sheet` 时注意默认高度/圆角与“最大 70% 屏高”；Android 是底部卡片 + 自定义 scrim，可用 `.presentationDetents([.fraction(0.7)])`。点击来源要打开 Safari/`SFSafariViewController`（Android `ACTION_VIEW`），返回后仍停留聊天页；单条来源自动展开全文（不截断）。`[V]` 视觉、长站点名/标题、深色。
**确认状态**：结构/文案 `[C]`；视觉 `[V]`；空态 `[?]`（代码支持，正常流程不出现）。

---

## S01-13 输入栏上方提示条（Banners）与上传中指示

**截图**：`01-13-chat-banner-generic.png`（P1：普通提示条 + 关闭圆钮）；变体：`01-13-chat-banner-never-remind.png`（带“不再提醒”的图片跳过提示，P2/`[?]`）、`01-13-chat-banner-attach-error.png`（P2 附件错误）、`01-13-chat-banner-speech-error.png`（P2 朗读错误）、`01-13-chat-file-uploading.png`（P2：文件上传中“正在上传并解析文件…”）。
**入口/顺序**：输入栏 `ChatBanners`（在输入栏 Column 顶部，自上而下）：
1. 重试跳过提示（`retrySkipNotice`，可“不再提醒”→ 永久静音该提示）→ 2. 图片跳过提示（`imageSkipNotice`，可“不再提醒” `images_never_remind`）→ 3. 全局 `banner`（操作反馈/错误）→ 4. 附件错误（`attachError`）→ 5. 文件上传中（`fileUploads>0`，行内 `LoadingIndicator` 16dp + `正在上传并解析文件…`）→ 6. 朗读错误（`speechError`）。`[C]`
**布局**：`SimpleBannerBar`：外层左右 16dp、上下 8dp；内层胶囊/圆角容器，`containerColor`（通常 `fieldBackground`/`card` 或错误色淡底）、左右 14dp、上下 10dp；文字 `bodySmall`/`labelMedium`、`onSurface`；右侧 26dp 圆钮（15dp `Close`、`contentDescription=关闭提示`）；可选“不再提醒”文字按钮（Material TextButton 槽位，主题色）。`[C]` 容器圆角与精确颜色 `[V]`。
**行为**：点关闭按钮清除对应状态；点“不再提醒”同时关闭并把该提示类型写入永久静音（`retrySkipNotice`/`imageSkipNotice`）。Banner 不自动消失。`[C]`
**iOS 注意**：Banner 是输入栏上方、会挤压消息视口高度（不是 overlay），出现/消失时列表高度变化 → 保持底部锚点；最多同时多条（按上述顺序竖排）；错误提示不应自动消失。`[V]` 容器颜色/圆角与堆叠。
**确认状态**：来源/顺序/文案 `[C]`；视觉 `[V]`；各异常来源 `[?]` 需构造。

---

## S01-14 回到底部按钮与滚动条

**截图**：`01-14-chat-back-to-bottom.png`（P1：上滑离开底部后右下箭头按钮；生成中带进度环）；变体：`01-14-chat-scrollbar-drag.png`（P2/`[?]`：拖动滚动条时右侧粗条 + 目标消息预览胶囊）、`01-14-chat-scrollbar-thin.png`（P2 滚动中细条）。
**入口/行为**（`ChatScreenParts1.kt`、`ScrollBar*.kt`、`ScrollFollow*`）
- **回到底部**：32dp 圆形按钮（`card` 底 + 浮动阴影 + 1dp `outline` + 16dp `ArrowDown`，`processText` 图标），右下角距右 16dp、距输入栏上沿 12dp；仅在 `panel==NONE && !shareSelection.active && messages 非空 && detached && !atBottom` 时出现；生成中在外圈加 2dp 旋转环（1100ms 一圈、90° 主色弧 + 18% 轨道，不占布局尺寸）；点击 → 恢复跟底并滚到底部。出现/消失动画 120ms 淡入/90ms 淡出 + 缩放 0.85→1。
- **滚动条**：右缘；滚动时先细后粗；粗态右侧 **44dp** 为拖动命中带，细态滑块上下各 **20dp** 为抓取容差；按住/拖动显示目标消息首行预览胶囊；**跨过一条消息立即 `requestScrollToItem`（末行 `scrollToBottom`），拖动中内容跟手**；每跨一行给一次 `TextHandleMove` 轻触觉（按住变粗时另有一次 LongPress 震动）；手指落在命中带内（含长按候选期）时消息行抑制 hover/按压；松手若已在底部且无搜索定位则恢复跟底；分享多选/文字选择/侧滑/输入面板展开时禁用。滚动条到输入栏上沿为止（`bottomInsetPx`）。`[C]`
- 双击顶栏回顶与上述独立。
**iOS 注意**：iOS 原生滚动指示器不可定制，若要一致需自绘滚动条与拖拽预览（工作量大，可列 P1 降级：仅保留“回到底部”按钮）。**至少必须实现回到底部按钮**的显隐条件与“生成中进度环”。`[V]` 按钮在壁纸上的可见性、预览胶囊；`[?]` 拖动条状态。
**确认状态**：`[C]` 条件；`[V]`/`[?]` 视觉。

---

## S01-15 会话切换加载指示

**截图**：`01-15-chat-switching-spinner.png`（P2/`[?]`：切会话白屏转圈，长会话才出现）。
**入口**：切换会话/搜索结果跳转，等一会儿仍未就绪时（`switchingConversation` 延迟后显示）；居中 28dp 加载环、3dp 描边、`processText` 色；旧消息区不保留内容（避免显示错会话）。`[C]`
**iOS 注意**：切会话要在后台加载消息/压缩状态/草稿，短会话不应闪圈；加载期间避免显示已切换标题但旧消息（若用缓存的标题/消息，需与当前会话 ID 校验）。`[V]` 触发延迟/视觉。
**确认状态**：`[C]`；`[V]`/`[?]`。

---

## S01-16 会话内搜索命中高亮（跳转后的搜索态）

**截图**：`01-16-chat-search-highlight.png`（从搜索结果跳入，消息定位并高亮命中词；P1；高亮约 2.7s 后消失，拍摄要在跳转后立即抓）。
**入口**：抽屉/搜索页点结果，命中标题或正文/思考；若命中正文，有 `SearchTarget(messageId, query, request, ready, reasoningMatch)`。`[C]`
**行为/状态**
- 命中后自动滚动到该消息；若正文命中，还会把用户长气泡展开；以**绘制层**叠加高亮（不改变文字布局/语义）；淡入 180ms，保持 1800ms，淡出 900ms；完成后清除搜索目标；若在 4s 内没定位到则静默结束。`[C]`
- 没有额外的“搜索栏/上一条下一条/关闭”控件，也不改变顶栏；多选/分享模式下搜索高亮仍可能存在但消息不可交互。`[C]`
- 若命中在思考内容（`reasoningMatch`），会展开该条的思考面板并高亮思考文本。`[C]`
- 搜索结果的定位若不在底部，会停止自动跟底。`[C]`
**iOS 注意**：高亮时机延迟（1800ms 保持）仅 Android 验证过；iOS 若用 `AttributedString` 高亮，必须在淡出后恢复原属性且不重排布局（推荐在 Text 上叠绘制层或用临时属性 + 固定行高）；跳转滚动用非动画或短动画，确保高亮落在可视区。`[V]` 高亮颜色/词形与滚动位置。
**确认状态**：`[C]`；`[V]`。

---

## 模块 01 待截图确认清单

- `[V]` 顶栏：自动朗读图标开/关、不可用（无 TTS 引擎）时只显示新建对话；长标题/英文标题省略位置；双击回顶的可发现性（无提示，属隐性手势）。
- `[V]` 空态：默认 Simple Cat 与经典图标两态、有壁纸/无壁纸、深色、中文/英文；与输入栏的实际留白。
- `[V]` 消息列表：用户气泡/助手正文在有无壁纸、深浅色、6 档字号、自定义字体/颜色下的观感；长 Markdown 各元素（表格/代码块/公式/Mermaid）的实际渲染与滚动。
- `[V]` 流式：等待占位与思考标题的同一行位置；“正在思考”尾部模式 96dp 高度是否合适；停止按钮；正文流式时自动跟随不跳动；流式完成前后整体高度不跳（操作栏占位）。
- `[V]` 思考面板折叠/展开、吸附标题出现的时机与位置（需滚动后截图）；长思考展开是否掉帧。
- `[V]` 时间线：搜索/浏览/阅读各步骤进行中/成功/失败文案与图标；来源条叠放图标；引用角标跳转与单来源面板。
- `[V]` 长用户气泡 10 行折叠渐隐与胶囊按钮；展开后操作栏/下一条的锚定。
- `[V]` 错误态：各错误文案长度与按钮换行；`[?]` 内容风险、文件服务不匹配、无 Key 等需构造。
- `[V]` 生图消息：生成中/失败/停止/完成；`[?]` 失败与停止需真实 API 或 loopback。
- `[V]` 压缩边界标记在长对话中的位置与颜色（需生成压缩摘要）。
- `[V]` peek 元信息、版本切换（2/3、1/2、10/10 的宽度稳定）、已删除占位。
- `[V]` Banner 条：实际颜色/圆角/与输入栏间距；“不再提醒”按钮；文件上传中行；多条同时出现的堆叠。
- `[V]` 回到底部按钮（生成中环、壁纸上的可见性）；`[?]` 拖动滚动条预览胶囊（转瞬即逝，需录屏）。
- `[V]` 搜索高亮（需从搜索结果跳入后立即抓图/录屏）；命中思考时的展开与高亮。
- `[?]` 会话切换转圈（构造长会话，观察延迟出现）。
- 以上均需真实数据；任何文案/结构差异请回到源码核对并在 14 文档记录。
