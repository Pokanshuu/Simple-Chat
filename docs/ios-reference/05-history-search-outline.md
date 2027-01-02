# 05 历史抽屉、会话搜索、宽屏侧栏与对话大纲（模块 03，截图前缀 `03-`）

> 源码：`ui/RootScreen.kt`、`RootScreenParts1.kt`、`ui/history/HistoryDrawer.kt`、`HistoryDrawerParts1.kt`、`ConversationSearchPage.kt`、`HistoryGrouping.kt`、`HistorySearchController.kt`、`HistoryViewModel.kt`、`ui/RootSearchContent.kt`、`ui/chat/ChatScreenParts3.kt`（`ChatMessageIndexPanel`）、`MessageIndex.kt`、`MessageOutline.kt`、`ui/shell/ShellController.kt`、`ui/chat/RevealScaffold.kt`。
> 动效细节见 `docs/REVEAL-MOTION.md`；分组规则见 `HistoryGrouping.kt`；搜索规则与高亮见 `docs/SHARED-RULES.md` / `search*` FFI。

## 0. 结构总览

- **窄屏/手机**：START 侧滑或顶栏 ☰ 打开抽屉（屏宽 78%，从左侧滑入）；抽屉 = 壁纸/玻璃底板 + 固定顶部搜索框 + 列表 + 底部按钮区。点搜索框 → 抽屉撑到 100% 宽、内容淡切为搜索页（**不新增路由**）；退出搜索后抽屉保持打开并回到列表。`[C]`
- **宽屏聊天**（`width ≥ 720` 且（横屏 或 `width ≥ 1000`））：左侧 256dp **常驻侧栏**（默认可见），聊天区在右；顶栏 ☰ 变为开关侧栏；START 侧滑在此布局不启用。侧栏同样可在“列表 / 搜索”间切换（搜索页占满 256dp 侧栏，不撑满全屏）。`[C]`
- **平板竖屏**（600–719dp 宽或未达宽屏条件）：仍用抽屉（78% 宽），但底部按钮的渐隐改用内容蒙版、不显示“新对话”圆钮（顶栏已有）；底栏仅设置+收藏胶囊。`[C]`
- **对话大纲（END）**：手机（窗口 <600dp）用与 START 相同的 Reveal 侧滑：前景聊天页等比缩小 + 圆角 + 遮罩，大纲面板在右 40% 宽；平板/宽屏（≥600dp）用**覆盖层**：聊天页/侧栏保持不动（宽屏时左侧常驻侧栏也不被 scrim 覆盖），右侧 40% 宽面板滑入（朝聊天侧 28dp 圆角 + 12dp 单层投影 + 1dp rim + 玻璃底），仅聊天 pane 被 34% scrim 压暗。`[C]`

---

## 1. 抽屉列表（HistoryDrawerContent）

## S03-01 历史抽屉默认态（手机窄抽屉）

**截图**：`03-01-drawer-default.png`（主：含搜索框、置顶组、今天/昨天/7 天内/更早、当前会话高亮、底栏）；变体：`03-01-drawer-many.png`（P1 长列表滚动到底，验证底部渐隐与按钮）、`03-01-drawer-dark.png`（P1 深色）、`03-01-drawer-wallpaper.png`（P1 有壁纸/亚克力）、`03-01-drawer-en.png`（P1 英文）、`03-01-drawer-tablet-portrait.png`（P1 平板竖屏：无新对话圆钮、无 card 渐变）。
**入口**：聊天页右滑（START）或点顶栏 ☰；宽屏下不适用（见 S03-16）。`[C]`
**布局**（外壳由 `RootScreen` 的 reveal 层绘制，`HistoryDrawerContent` 只提供内容）：
- 面板宽 78% 屏宽、全高；底 = 壁纸（当前会话壁纸优先，否则全局壁纸）+ 玻璃/卡片叠加（`floatingPanelSurface(InterfaceControl.SIDEBAR)`）；手机窄抽屉底栏下缘另有 `card` 渐变（除非亚克力/内容蒙版生效）；状态栏/导航栏区域属同一底幕。`[C]` 观感 `[V]`。
- 顶部固定搜索框 `SearchBox`：全宽、左右 16dp、上下 8dp；高约 44dp 的胶囊（`fieldBackground` 底、圆角 50%）；左 17dp `Search`（`placeholder`）+ 8dp + 占位 `搜索对话内容…`（`bodyMedium`、`placeholder`，单行省略，不折行）；整条可点 → 进入搜索。下方列表加 `fadeTopContent`（滚动时顶部内容淡出，覆盖高度约搜索框高度）。`[C]`
- 列表（`LazyColumn`，顶部 2dp、底部 = footer 留白 + 8dp；有序分组）：
  - 多选态时最上方是 `SelectionHeader`（`已选择 N 项`，主题色 `labelMedium`，左右 16dp 上下 6dp）。
  - **置顶组**：`PinnedGroupHeader`：左侧胶囊（高约 34dp、`onSurfaceVariant` 文字 `置顶` `labelMedium` + 14dp 上/下箭头；整行热区 48dp、点击折叠/展开、`hasPinned=false` 时禁用、按下时胶囊有 12% 墨色状态层并叠加**裁剪在胶囊内的平台 ripple 动画**、hover/焦点 8% 墨色底）；右侧（非多选时）48dp 圆形 `ListChecks` 17dp 图标，`contentDescription=多选管理`，点击进入多选（即使没有置顶项也可用，用于批量管理）；`hasPinned=false` 时置顶行仍显示但不可点（`[V]` 需截图确认没有置顶时的视觉）。
  - 置顶行下方展开/收起有 220ms 高度+淡入淡出；收起时行仍占位不参与滚动锚点（动画高度到 0）。`[C]`
  - 其他分组标题 `GroupHeader`：`labelMedium`、`onSurfaceVariant`，左右 16dp、上下约 8dp；文案顺序：`今天`、`昨天`、`7 天内`、`更早`（`group_today/yesterday/week/older`）。`[C]`
  - 会话行 `ConversationRow`：外层左右 16dp；内层圆角 14dp、最小高 46dp、左右 12dp（有收藏星标时右 34dp）；当前会话底 `capsuleSelected`、标题主题色；选中（多选中）底 `fieldBackground`；普通透明；行距 10dp（图标/选择框与文字）；标题 `bodyMedium` 单行省略，默认 `onSurface`（当前为主题色）；未命名显示 `未命名会话`；若该会话含已收藏消息，右上角 18dp 圆（`capsuleSelected` 底）内 12dp `StarFilled`（主题色），`contentDescription=已收藏`。`[C]`
  - 当前行语义 `selected=true`；多选态左侧出现 18dp `CircleCheck`（主题色）/`Circle`（placeholder）。`[C]`
- 底部（非搜索、非多选）：左右 16dp、上下 8dp；左侧一个胶囊（高约 52dp，`FooterActionSize`；浮动阴影 + 玻璃 + 1dp 描边）内嵌两个 52dp 圆形图标按钮：⚙ `设置`（`settings_title`）与 ★ `收藏`（`favorites_title`），图标 19dp，`onSurface` 色；右侧（仅手机/非 docked 且 `width<600dp`）一个同尺寸圆形 + 按钮（`MessageSquarePlus`，`contentDescription=新建对话`）。`[C]`
- 多选态底栏：整条胶囊卡片（左右 16dp、上下 8dp；`card` 底 + 阴影 + 1dp 描边）内三等分：`置顶`（Pin）、`删除`（Trash，`danger`）、`取消`（Close）；每格图标 19dp + `labelMedium`（上下 10dp、间距 4dp）；未选任何会话时“置顶/删除”禁用（`placeholder`）；“取消”始终可用。`[C]`
- 空列表：不显示置顶标题；居中 `EmptyPlaceholder`（`MessageSquare` 图标 + `暂无会话`）；多选态时顶部仍有 `SelectionHeader`；底栏照常（可新建/设置/收藏）。`[C]`
**行为**：点行：多选态切换选中；普通态 → 关抽屉并打开该会话（宽屏侧栏则保留侧栏）；已打开的会话点后重新加载？按 `openConversation` 幂等。`[C]`
**iOS 注意**：手机抽屉建议自绘（拖拽跟手 + 缩放/圆角/遮罩），不要直接用系统 `Drawer` 的默认宽度/背景；搜索框必须“固定顶部 + 列表滚动渐隐”（iOS 用 `safeAreaInset(edge: .top)` 或 overlay + mask）。当前行高亮 + 标题主题色；收藏星标只在“会话内含收藏消息”时出现（不是“会话被星标”）。中文分组文案与英文（Today/Yesterday/Previous 7 days/Earlier）都要保留。`[V]` 全部视觉、壁纸/玻璃叠加、英文行宽。
**确认状态**：结构/分组/文案/交互 `[C]`；视觉 `[V]`。

---

## S03-02 空历史抽屉

**截图**：`03-02-drawer-empty.png`（P1：无会话时）。注：空列表下无法进入多选，因此不设“空多选”截图。
**入口**：全新安装（无历史）；删除全部会话后。`[C]`
**布局**：搜索框仍在顶部；列表区域居中：`EmptyPlaceholder`（详见 01 §4.2：40dp 线性 `MessageSquare` 图标、`placeholder` 色、12dp 间距、`bodySmall` `placeholder` 文案、左右 32dp、无圆形底） + 文案 `暂无会话`；不显示置顶标题/分组；底栏仍显示设置/收藏/新对话。`[C]`
**iOS 注意**：空态下仍保留搜索框与底部按钮；“新对话”按钮可直接新建（新建后此抽屉关闭进入空聊天）。`[V]` 图标/文字颜色与间距（`EmptyPlaceholder` 在 `ui/common/EmptyPlaceholder.kt`）。
**确认状态**：`[C]`；`[V]`。

---

## S03-03 置顶分组：展开/折叠/无置顶

**截图**：`03-03-drawer-pinned-collapsed.png`（P1：置顶组收起，Today 等随之上移）；变体：`03-03-drawer-pinned-expanded.png`（P1 展开）、`03-03-drawer-no-pinned.png`（P1：无置顶时标题行禁用态的视觉）、`03-03-drawer-pinned-long.png`（P2 多条置顶）。
**入口**：存在置顶会话（置顶状态来自长按菜单/多选底栏“置顶”）。`[C]`
**状态**：置顶组始终排在最前；折叠/展开状态由 `ShellController.pinnedGroupExpanded` 保存（进程/配置重建保留）；默认展开；收起/展开 220ms；“多选管理”按钮在非多选态可见，点击 `enterSelection()`（无初始选中）。`[C]`
**iOS 注意**：折叠的置顶行仍留在列表中（高度动画到 0）以保持滚动位置；用 `DisclosureGroup` 可能改变行位置/锚点，建议自定义 `if expanded` + `.animation(.easeInOut(duration: 0.22))`。无置顶时那行禁用但保留（最小 48dp 热区），不要整个隐藏（与空列表区分）。`[V]` 无置顶行视觉、hover/按压。
**确认状态**：`[C]`；`[V]`。

---

## S03-04 抽屉多选态

**截图**：`03-04-drawer-multiselect.png`（主：勾选若干会话、顶部“已选择 N 项”、底栏置顶/删除/取消）；变体：`03-04-drawer-multiselect-none.png`（P2：刚进入、未选 → 按钮禁用）、`03-04-drawer-multiselect-dark.png`（P1）。
**入口**：置顶标题右侧 `ListChecks`；或长按会话行 →「多选」；长按有置顶项时也可从“多选管理”（与首项共用同一按钮）。`[C]`
**布局/状态**：行左侧勾选圈（18dp）；选中行底 `fieldBackground`；顶部 `已选择 N 项`；底栏三格（置顶/删除/取消），未选时置顶/删除禁用；行点击=切换；长按=切换（不弹菜单）；关闭抽屉（`closeDrawer`）会退出多选；右侧导航返回键/Back 也会退出多选（`historyViewModel.exitSelection()` 的 BackHandler 宽屏；手机由关闭抽屉一并退出）。`[C]`
**行为**
- 置顶：把所选全部置顶（`pinSelected(true)`）；没有“取消置顶”多选项（要取消需逐个长按或进入多选？多选底栏只有置顶）。`[C]`
- 删除：打开批量删除确认（S03-08）；确认后删除所选；若当前会话在所选内 → 先回空态新对话再删。`[C]`
- 取消：退出多选。`[C]`
**iOS 注意**：多选态下没有“全选”按钮（与分享多选不同）；顶栏无变化；底栏三格等宽。注意关闭抽屉后多选态清除。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S03-05 会话行长按菜单

**截图**：`03-05-drawer-row-menu.png`（主：长按弹出的菜单）；变体：`03-05-drawer-row-menu-pinned.png`（P1：已置顶 → 菜单项变“取消置顶”+ PinOff）、`03-05-drawer-row-menu-dark.png`（P1）。
**入口**：长按会话行（非多选）；菜单从手指落点弹出（03 文档 01 的 AppMenu 规则）。`[C]`
**菜单项（顺序固定）**：`复制对话`（Copy 图标；抽屉内提供；搜索页不提供）→ `重命名`（Edit）→ `置顶`（Pin）或 `取消置顶`（PinOff，视状态）→ `多选`（ListChecks）→ 分隔线 → `删除`（Trash，`danger`）。`[C]`
**行为**：复制对话 → 立即复制（标题加后缀 `（副本）`/`（副本 N）`，视重名规则；`conversation_fork_suffix`）；重命名 → S03-06；置顶/取消置顶 → 即时切换并重排；多选 → 进入多选态并选中该会话（`enterSelection(it)`）；删除 → S03-07。`[C]`
**iOS 注意**：长按菜单建议自绘以保持 208dp 宽、46dp 行高、危险项红字与分隔线位置；`.contextMenu` 的项顺序与 destructive 颜色不同。已置顶会话的“取消置顶”必须替换（不是并列两项）。`[V]` 视觉与锚点。
**确认状态**：`[C]`；`[V]`。

---

## S03-06 重命名对话对话框

**截图**：`03-06-drawer-rename-dialog.png`（P1）；变体：`03-06-drawer-rename-empty.png`（P2：清空后能否保存？——`AppTextInputDialog` 无校验，空名确认会传空串，由 VM 决定回落/忽略 `[?]`）。
**入口**：行长按 →「重命名」；搜索页结果行长按 →「重命名」。`[C]`
**布局/行为**：`AppTextInputDialog`：居中卡片 24dp 圆角、`card` 底；标题 `重命名对话`（`titleMedium`）；单行胶囊输入框（`fieldBackground`、圆角 50%、水平 12dp/垂直 12dp）初始为当前标题、自动聚焦；底部右对齐 `取消`（`processText`）/ `保存`（主题色）；点外部/返回取消；保存后写库并关窗，抽屉/顶栏标题即时更新（AI 自动起名的标题不再覆盖手动标题）。`[C]`
**iOS 注意**：卡片实际宽度待截图；自动聚焦 + 键盘弹出时卡片上移（`imePadding`）；保存空值的行为需与产品确认（Android 代码未校验）。`[V]`/`[?]`。
**确认状态**：`[C]`；`[V]`；空值 `[?]`。

---

## S03-07 单条会话删除确认

**截图**：`03-07-drawer-delete-confirm.png`（P1）。
**入口**：行长按 →「删除」。`[C]`
**布局/文案**：`AppConfirmDialog`（非危险色）：标题 `移到回收站？`；说明 `15 天内可在「设置 › 数据管理 › 回收站」中恢复`（`labelMedium`、`placeholder`、居中）；主按钮 `移到回收站`（**主题色**底白字，非红）；取消（`onSurface`）。`[C]`
**行为**：确认：若删的是当前会话 → 先新建空对话；删除（移入回收站）；关窗；列表刷新。取消/外部/返回：关窗。`[C]`
**iOS 注意**：这是可恢复操作，不用红色；文案里的路径需与 iOS 的设置层级一致（iOS 设置首页行叫“数据” → “回收站”；可保留“设置 › 数据 › 回收站”，与 Android 中文“数据管理”略有差异，属本地化决策 `[?]`）。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S03-08 批量删除会话确认

**截图**：`03-08-drawer-batch-delete-confirm.png`（P1）。
**入口**：多选底栏 →「删除」。`[C]`
**文案**：标题 `将这 N 个对话移到回收站？`；说明 `15 天内可在「设置 › 数据管理 › 回收站」中恢复`；主按钮 `删除`（**主题色**，非红；`hist_delete_selected` 的 confirm = `cancel?` 代码用 `R.string.action_delete`）；取消。`[C]`
**行为**：确认 → 若当前会话在所选 → 回空态；删除所选；关窗；退出多选（由抽屉状态/VM）；取消 → 关窗仍保持多选。`[C]`
**iOS 注意**：批量确认的确认按钮文案是“删除”而不是“移到回收站”（与单条不同，代码事实）；颜色同为主题色。`[V]`。
**确认状态**：`[C]`；`[V]`。

---

## 2. 会话搜索页（ConversationSearchPage）

> 搜索页既是“抽屉的全宽状态”，也是宽屏侧栏内的搜索状态；内容组件相同（`ConversationSearchPage`）。背景 `colors.card`（不是 pageBackground）。`[C]`

## S03-09 搜索初始态

**截图**：`03-09-search-initial.png`（P1：搜索框自动聚焦、键盘、提示语）。`[?]` 键盘弹出时，结果区高度与提示位置。
**入口**：抽屉搜索框；宽屏侧栏搜索框（`autoFocus=true`）；从搜索结果返回后再进搜索可 `autoFocus=false`（当 `readingSearchResult`/目标已设置时）。`[C]`
**布局**：顶部固定头（`statusBarsPadding`）：左右 8dp/16dp、上下 10dp 的行：左 40dp 圆形返回（无底色，20dp `ChevronLeft`，`action_back`；点击收键盘并 `onBack` 退出搜索）；右侧占满的搜索胶囊（`fieldBackground`、圆角 50%、左右 14dp、上下 12dp）：17dp `Search` + 8dp + 输入区（占位 `搜索对话内容…`，`bodyMedium`，单行；`BasicTextField` 自动聚焦）+ 非空时 18dp 圆形 ✕（14dp `Close`，`action_clear`）。`[C]`
**内容（无结果区）**：查询为空且未在加载时，居中提示 `输入关键词，搜索标题和正文`（`labelMedium`、`placeholder`，左右 16dp 居中）。`[C]`
**行为**：输入即触发搜索（防抖/增量由 VM 决定；`isLoading`、结果页由 `HistoryViewModel` 驱动）；空查询不搜索；点结果行：清焦点、收键盘、回调打开会话 + 定位消息 + 高亮；行可长按（重命名/置顶/删除，无复制/无多选）。`[C]`
**iOS 注意**：搜索框用自定义 `HStack` + `TextField`（不要用 `.searchable`，样式/位置/返回按钮都不同）；自动聚焦并弹键盘（可用 `@FocusState`）；搜索防抖与分页走 FFI `search*` 规则。`[V]` 布局与键盘交互。
**确认状态**：`[C]`；`[V]`。

---

## S03-10 搜索加载 / 无结果 / 失败

**截图**：`03-10-search-loading.png`（P2：输入后尚在加载 → 居中 `搜索中…`）；`03-10-search-no-result.png`（P1：`没有匹配的对话或消息` + Search 图标）；`03-10-search-failed.png`（P2/`[?]`：`搜索失败，请重试`）。
**状态**：`hits` 为空时：
- 查询非空且 `failed` → 居中 `搜索失败，请重试`（`labelMedium`、`placeholder`）；
- 查询非空且 `!isLoading` → `EmptyPlaceholder(Search, 没有匹配的对话或消息)`；
- 否则 → 查询为空显示 `输入关键词，搜索标题和正文`；查询非空但仍在加载显示 `搜索中…`。`[C]`
**iOS 注意**：失败与无结果文案不同（失败可重试——重试方式为再次编辑/输入查询？代码无显式重试按钮，`[?]` 是否需在 iOS 加重试按钮待产品确认）；加载中不要闪空态。`[V]`/`[?]`。
**确认状态**：`[C]`；`[V]`。

---

## S03-11 搜索结果列表

**截图**：`03-11-search-results.png`（主：多个命中，含正文片段、角色/日期、变体号、收藏星标、标题命中）；变体：`03-11-search-results-title-only.png`（P1：只命中标题，无片段/无角色行）、`03-11-search-results-selected.png`（P2：点击中/当前结果高亮）、`03-11-search-load-more.png`（P2 底部“加载更多结果”）、`03-11-search-results-dark.png`（P1）、`03-11-search-results-en.png`（P1）。
**入口**：有查询且 `hits` 非空。`[C]`
**布局**：`LazyColumn` 顶部 4dp、底部 12dp；行复用 `ConversationRow`（见 S03-01）但：
- 行高由内容撑高（含元信息/片段）；外层左右 16dp；标题 `bodyMedium` 单行；命中词用主题色高亮（标题与片段中均高亮，忽略大小写）。
- 若 `searchDate != null`（消息命中/标题命中都带日期？——`searchDate = hit.messageCreatedAt ?: conversation.updatedAt`；因此**所有结果行**都有元信息行）：顶部小行：左 `用户消息` / `AI 回复` / `标题匹配`（`labelSmall`、`placeholder`）+ 可选 `· 变体 n/N`（`searchVariant` 当 `variantCount>1`）；右日期（`DateFormat.MEDIUM` 本地化日期，如“2027年1月2日”/“Jan 2, 2027”）；4dp 间距；标题；2dp + 片段（仅正文/思考命中时；命中标题时 `snippet=null` 不显示）。`[C]`
- 若该消息已收藏：右上角 18dp 星标圆点（同 S03-01，`favorited`）；行右内边距 34dp。
- 当前/选中结果（点击打开中的 key）：`currentFill`（`capsuleSelected`）底 + 标题主题色；`selectedResultKey` 由 shell 保存（返回时保持高亮/滚动）。`[C]`
- `hasMore=true`：列表末尾居中文字按钮 `加载更多结果`（`labelLarge`、主题色；`isLoading` 时禁用）。`[C]`
- 空结果不显示列表（见 S03-10）。
**行为**：点行 → 收键盘 → 打开会话、定位消息、高亮；长按行 → 同抽屉行菜单（复制对话/多选不出现；重命名/置顶/删除可用——`showMultiSelect=false`、`onDuplicate` 未传）；重命名/删除打开同一套历史对话框；删除后结果列表刷新。`[C]`
**iOS 注意**：结果行比抽屉行高很多（元信息+标题+片段），不能用固定 46pt；标题/片段高亮要保留搜索词着色且不破坏省略；日期用 `DateFormatter` 的 medium 风格；角色/变体行要精确。“标题匹配”表示命中会话标题，不应显示片段；正文命中才显示片段。`[V]` 全部视觉/长片段。
**确认状态**：`[C]`；`[V]`。

---

## 3. 搜索行菜单、加载更多

- **搜索行菜单**（S03-05 同款，`showMultiSelect=false`、无“复制对话”）：`重命名` / `置顶|取消置顶` / 分隔线 / `删除`。截图可复用 `03-05` 的变体（`03-12-search-row-menu.png`，P2）。
- **加载更多**：`03-13-search-load-more.png`（P2）同上；点击后追加结果（`loadMoreSearchResults`）；保持滚动位置。`[C]`
- 搜索页没有“全选/多选”；没有“搜索结果数 N”；没有按会话聚合（每条消息命中各占一行，同一会话可多次出现）。`[C]`
- **iOS 注意**：搜索结果为空/失败/加载中不要显示“加载更多”；分页去重与顺序按 VM/FFI 结果，不要前端重排。`[V]`。

---

## 4. 宽屏常驻侧栏

## S03-14 宽屏聊天：常驻侧栏 + 聊天

**截图**：`03-14-wide-sidebar.png`（P1：横屏/宽屏 256dp 侧栏 + 聊天；默认侧栏可见；当前会话高亮；底栏仅设置+收藏）；变体：`03-14-wide-sidebar-hidden.png`（P2：点 ☰ 收起侧栏，聊天区占满；动画中/后）、`03-14-wide-sidebar-wallpaper.png`（P1 有壁纸：侧栏与聊天共享一张壁纸）、`03-14-wide-sidebar-multiselect.png`（P2 侧栏多选：底栏三格）、`03-14-wide-sidebar-dark.png`（P1）。
**入口/条件**：窗口 `width ≥ 720dp` 且（`width > height` 或 `width ≥ 1000dp`）；进入时 `wideSidebarVisible` 默认 true。`[C]`
**布局**：左侧 256dp 侧栏（满高）：壁纸按整窗适配、侧栏与聊天各自裁切各自区域；叠玻璃/卡片 tint（有壁纸时 `card × WideSidebarWallpaperTint`，否则玻璃）；右缘 1dp `divider` 分隔线；内容同 S03-01（固定搜索框、置顶、分组、当前行高亮、收藏星标），但：**不显示“新对话”圆钮**（顶栏唯一入口）；底部固定“设置/收藏”胶囊（左右 16dp、上下 8dp）；列表底部用 alpha 蒙版淡出（不铺 card 渐变）；多选底栏胶囊卡片照常；顶部无状态栏 padding 叠加？——侧栏在 Row 内、Row 已应用左右安全区，顶部仍按系统状态栏可见（代码通过 `statusBarsPadding` 的搜索框等，需 `[V]` 确认）。`[C]` 结构。
**行为**：☰ 顶栏按钮 → 若侧栏可见则退出选择并 `toggleWideSidebar` 收起（`AnimatedVisibility` 水平展开/收起 300ms + 淡入淡出）；再点展开；收起时 START 侧滑仍不启用（宽屏布局）；点会话打开并保持侧栏；设置/收藏从侧栏底栏进入全屏覆盖页（设置在该布局可能是浮层，见 08）。`[C]`
**iOS 注意**：iPad 横屏优先用 `NavigationSplitView` 或自绘 HStack；侧栏与聊天的壁纸必须**同一张整窗适配后各裁一段**（否则接缝错位——Android 明确修过）；侧栏底部按钮的模糊/玻璃与内容淡出是难点，iOS 可用 `.ultraThinMaterial` + 渐隐 mask（注意与壁纸叠加）。若不做常驻侧栏而统一用抽屉，需产品确认（会与 Android 平板/横屏体验不一致）。`[V]` 全部。
**确认状态**：`[C]`；`[V]`。

---

## S03-15 宽屏侧栏搜索

**截图**：`03-15-wide-sidebar-search.png`（P1：256dp 侧栏内显示搜索页：返回 + 搜索框 + 结果）；变体：`03-15-wide-sidebar-search-initial.png`（P2）、`03-15-wide-sidebar-search-empty.png`（P2）。
**入口**：侧栏搜索框。`[C]`
**布局/行为**：`SearchContent` 填满 256dp 侧栏（`ConversationSearchPage` 同款）；返回退出搜索回到列表（侧栏保持显示）；命中结果：先选中 + 打开会话，若 `searchWasDocked` 则不退出搜索（保持搜索态与高亮），否则退出；同样会收键盘、跳到消息、高亮 03/S01-16；搜索页内点会话行仍走结果点击逻辑；没有 78%→100% 的宽度动画（侧栏宽度固定）。`[C]`
**iOS 注意**：窄侧栏里搜索框/结果行更挤：占位单行省略、日期/角色行可能换行或截断（`[V]`）；建议与手机搜索共用同一组件，只改容器宽度。`[V]` 视觉与英文溢出。
**确认状态**：`[C]`；`[V]`。

---

## 5. 对话大纲（ChatMessageIndexPanel）

## S03-16 手机：右滑大纲（END Reveal）

**截图**：`03-16-outline-phone.png`（主：右侧 40% 宽大纲；聊天页缩小+圆角+遮罩；当前条目高亮；收藏条目星标）；变体：`03-16-outline-phone-empty.png`（P1：`暂无消息`）、`03-16-outline-phone-mid-drag.png`（P2 拖动中帧：跟手位移、缩放、圆角）、`03-16-outline-phone-scrolled.png`（P1 大纲长列表滚动后自动高亮当前区段）、`03-16-outline-phone-dark.png`（P1）。
**入口**：在聊天区（非输入栏、非横向滚动区、非最右 16dp 系统返回让位区）向左拖动；无专门按钮。`[C]`
**布局**：大纲面板占聊天 pane 的 40% 宽（`RevealEndFraction=0.40`），贴右缘；面板自身绘制全高直边底板（`pageBackground` + `card` 玻璃 + 1dp 描边/rim），**手机形态下**圆角/裁剪由 RevealScaffold 加在前景聊天页上（大纲面板侧与前景圆角衔接）；聊天页整体等比缩小（fit 到安全区之间）、四角 28dp 圆角、叠主题相关遮罩（见 `docs/REVEAL-MOTION.md`）。`[C]`
**内容**（`MessageIndexContent`）：空 → 居中 `暂无消息`（`bodyLarge`、`placeholder`，左右 12dp）；非空 → `LazyColumn` 上下 16dp 内边距、两端 24dp 渐隐；行（`MessageIndexRow`）：左右 8dp 外边距、最小高 46dp、圆角 14dp、水平 12dp/垂直 2dp；当前（与聊天列表首条可见消息同区段）底 `onSurface` 10%、语义 `selected`；正文预览 `bodyLarge` 单行省略（`MessageIndexEntry.preview`，由 `MessageIndexModel` 生成：用户/助手消息首行/附件摘要等，空为 `（无内容）`，纯图片 `（图片）`，附件 `（附件 N）`，文件 `（文件·名）`）；已收藏条目右侧 13dp `StarFilled`（主题色，`contentDescription=已收藏`）。`[C]`
**行为**：拖动跟手 + 越界橡皮筋；松手判定：速度 ≥400dp/s 按方向开关；否则打开需拖过抽屉宽 25%（`RevealOpenThreshold=.25`）、已打开时反向拉离 ≥18%（`RevealCloseThreshold=.18`）即关闭；开合后当前项自动滚到对应位置；点条目 → 先收面板 → 滚动到该消息（`scrollToItem(rowIndex,0)`）→ 若非底部则停跟底；点聊天区遮罩/返回键/向右拖 → 关闭；输入面板展开/分享多选/文字选择/语音录音时禁止从聊天起手（打开后的关闭不受影响）。`[C]`
**iOS 注意**：这是“右侧拖出的大纲”，与系统返回手势（左缘）不冲突但和横向滑动内容可能冲突；至少要支持从消息区向左拖 + 键盘/面板打开时先收起；点条目滚动定位需映射消息 ID → 行索引（复杂列表需共享同一 data source）。如果首版只做平板覆盖层、手机改为按钮弹出，需产品确认（Android 手机无按钮入口）。`[V]` 全部视觉与手势；`[?]` 长列表大纲的滚动性能。
**确认状态**：`[C]`；`[V]`。

---

## S03-17 平板/宽屏：大纲覆盖层

**截图**：`03-17-outline-tablet.png`（主：≥600dp，聊天页保持原样，右侧 40% 面板自右滑入，内侧 28dp 圆角 + 12dp 投影 + 1dp rim；仅聊天 pane 被压暗）；变体：`03-17-outline-tablet-empty.png`（P2）、`03-17-outline-tablet-wide.png`（P1：宽屏有左侧常驻侧栏时，侧栏不被 scrim 覆盖、大纲只压暗聊天 pane）、`03-17-outline-tablet-mid-drag.png`（P2 拖动中）。
**入口/条件**：`revealEndOverlayForWindowWidth(widthDp) = width ≥ 600`；同样由聊天区向左拖打开。`[C]`
**布局**：面板宽 = 聊天 pane 的 40%（宽屏时 pane = 窗口−256dp 侧栏），贴 pane 右缘、满高；面板本身 `pageBackground` + 玻璃底；**面板外层**（RevealScaffold）统一加：朝聊天侧 28dp 圆角、单层 12dp 投影、1dp rim；聊天页/常驻侧栏保持原位（不缩放、不位移、不圆角）；scrim 只压聊天 pane（最大 34%，颜色随主题：浅色主题白/深色黑？代码 `revealScrimColor` 按主题），左侧常驻侧栏保持可点（点其他会话直接切换并收起覆盖层）。`[C]`
**行为**：拖动面板或点聊天区/返回关闭；点条目 → 关闭 + 滚动到目标；≥600 与 <600 切换（转屏/分屏）时按当前宽度即时换形态，已打开状态重置/关闭（`RevealSide` 在宽屏布局变化时处理）。`[C]`
**iOS 注意**：iPad 建议用 `.overlay(alignment: .trailing)` + 自定义拖拽与 scrim，保留聊天页可交互区域（左侧侧栏不被压暗）；不要在 iPad 复用手机的“整页缩小”形态。`[V]` 全部；`[?]` 旋转/分屏时的形态切换。
**确认状态**：`[C]`；`[V]`。

---

## 6. 侧滑/抽屉动效证据（跨模块）

| 截图 | 内容 | 优先级 |
|---|---|---|
| `03-18-reveal-start-mid.png` | 手机抽屉拖到一半：聊天页缩放/圆角/遮罩中帧、抽屉底幕与列表 | P2（录屏抽帧） |
| `03-18-reveal-start-overscroll.png` | 越过 100% 的橡皮筋阻尼帧 | P2 |
| `03-18-reveal-end-mid.png` | 手机大纲拖到一半（聊天页缩小 + 面板跟手） | P2 |
| `03-18-reveal-overscroll-close.png` | 关闭方向的阻尼帧 | P2 |

行为要点（详见 `docs/REVEAL-MOTION.md` 与 `RevealScaffold.kt` 当前常量）：抽屉/大纲宽度跟手；越过边界有阻尼；打开需拖过抽屉宽 25%，已打开时反向拉离 ≥18% 即关，速度 ≥400dp/s 按方向判定，松手速度带入落位弹簧；普通松手不回弹（仅手动越界回弹）；前景页在 START 与手机 END 路径等比缩小并加 28dp 圆角，圆角处有补片遮罩；纯图形层位移，内容不重排。`[C]` 结构（代码/文档） / `[V]` 实测跟手与帧率。

---

## 模块 03 待截图确认清单

- `[V]` 抽屉：有无置顶、置顶折叠、长列表底部渐隐、壁纸/玻璃、深色、英文；当前行高亮与收藏星标。
- `[V]` 抽屉多选：置顶/删除/取消三格在选中 0/1/N 时的禁用与颜色；批量删除确认后抽屉状态。
- `[V]` 菜单：长按落点弹出位置（靠边时横向钳制、底部翻上方）；已置顶项的“取消置顶”；深色。
- `[V]` 对话框：实际宽度、长标题换行、键盘弹出时的位置；`[?]` 空名称保存结果。
- `[V]` 搜索页：初始/加载/无结果/失败/结果/加载更多/当前选中；角色与日期排版、片段两行截断、标题高亮、收藏星标；`[?]` 搜索失败是否可重试。
- `[V]` 宽屏：侧栏 256dp 与聊天分界、共享壁纸接缝、底栏胶囊/无新对话、收起/展开过渡、侧栏内搜索与多选。
- `[V]` 大纲：手机 END 形态（聊天页缩小+圆角）与平板覆盖层形态（聊天页不动）；40% 宽的 320–400pt 窄栏下预览文本截断；当前项高亮；收藏星标；空态；点条目跳转定位；拖动中帧与越界回弹。
- `[V]` 旋转/分屏/窗口变化时宽屏↔窄屏、覆盖层↔Reveal 的切换是否闪跳（Android 已处理 600dp 阈值）。
- 所有条目均不可用“静态截图”替代手势/动效验收；请主代理对抽屉/大纲各录一段 3–5s 视频或抽帧。
