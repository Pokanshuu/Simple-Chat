# 07 收藏页与收藏夹（模块 05，截图前缀 `05-`）

> 源码：`ui/favorites/FavoritesScreen.kt`、`FavoritesHeader.kt`、`FavoritesScreenParts2–5.kt`、`FavoritesViewModel.kt`、`FavoritesView.kt`、`FavoritesUiController.kt`、`FavoritesUiMachine.kt`、`FavoriteOverlaysController.kt`、`FavoriteFoldersSheetController.kt`、`FavoritesOverlaysMachine.kt`、`ui/common/Selection.kt`、`ui/common/RowMenuStateController.kt`、`ui/common/Dialogs.kt`。
> 数据规则（收藏、收藏夹、成员关系、默认夹、排序/分组/搜索派生）在 Rust/FFI 与 `FavoritesView`；本文件只描述界面。相关：消息操作栏星标/长按收藏夹面板见 06/S04-01、S04-12；收藏页入口在抽屉底栏 ★（05/S03-01）。

## 0. 入口与结构

- **入口**：手机抽屉底栏 ★（`favorites_title`）；宽屏/平板侧栏底栏 ★。`RootScreen` 中 `Route.FAVORITES` 为全屏覆盖页：从右侧滑入、聊天页轻微左移视差（手机）；平板/宽屏同样为全屏覆盖页（未见内容宽度上限，`[V]` 平板下是否铺满整屏）。`[C]` 结构。
- 页面：`Column` 填满、`pageBackground` 底、`statusBarsPadding` + `navigationBarsPadding`；顶部 `FavoritesHeader`（返回+标题+筛选、搜索框、收藏夹胶囊行、多选计数）；下方列表（按分组吸附标题）；多选时底部 `SelectionActionBar`。
- 空态规则（按优先级）：`favorites.isEmpty() && query.isBlank()` → 空收藏（星形）；否则若 `view.visibleIds.isEmpty()`：`query` 非空 → 搜索无匹配（放大镜）；否则 `folderFilter != null` → 该收藏夹为空（收藏夹图标）；否则空列表（正常不会）。`[C]`
- 默认：按会话分组（`CONVERSATION`）、最新收藏在前（`NEWEST`）；两者持久化在设置里（`favoritesGroupModeId` / `favoritesSortId`）。`[C]`
- 收藏来源：消息操作栏星标（默认夹）、长按收藏夹面板（多夹归属）、笔记；收藏是**正文快照**（含附件/封面图/备注），原消息删除后仍在收藏里；点开原消息不可达时提示 `原消息已删除`（toast）。`[C]`

---

## S05-01 收藏页默认态

**截图**：`05-01-favorites-default.png`（主：有收藏、按会话分组、全部胶囊选中、含图片缩略图与备注）；变体：`05-01-favorites-many-groups.png`（P1：多会话分组、吸附标题、长列表）、`05-01-favorites-no-images.png`（P2 纯文本收藏行）、`05-01-favorites-dark.png`（P1 深色）、`05-01-favorites-en.png`（P1 英文）、`05-01-favorites-tablet.png`（P1 平板/宽屏铺满效果）。
**入口**：抽屉底栏 ★；或从消息操作栏长按星标打开面板后关闭不跳转。`[C]`
**布局**（自上而下）
1. **顶栏**（56dp，`statusBarsPadding`）：左侧 48dp 热区/32dp 圆面（`fieldBackground`）内 20dp `ChevronLeft`（`action_back`）；**返回行为**：多选态 → 退出多选；否则 `onBack` 回聊天。标题居中 `收藏`（`titleMedium`、`onSurface`）。右侧（非多选时）48/32dp 圆形 `Filter`（`favorites_filter`）→ 打开筛选菜单（S05-06）；多选态无右侧动作。`[C]`
2. **搜索框**（`FavoriteSearchField`）：左右 16dp、上 2dp/下 8dp；胶囊 `fieldBackground`；左右 14dp、上下 12dp；左 17dp `Search`（`placeholder`）+ 8dp + 占位 `搜索收藏内容…`（`bodyMedium`、`placeholder`）；非空时右侧 18dp 圆形 ✕（14dp `Close`，`action_clear`）；输入即过滤（不弹键盘特殊处理；点空白可收键盘由系统）。`[C]`
3. **收藏夹胶囊行**：左右 16dp、下 8dp；左侧横滑 `LazyRow`（间距 8dp）：`全部` 胶囊 + 每个收藏夹胶囊（`CapsuleButton`，选中 `capsuleSelected` 底 + 主题色文字，未选透明/描边；名称过长省略）；右缘当还能右滑时有 32dp 渐隐到 `pageBackground`；右侧固定两枚 32dp 圆形按钮（`Card`/`fieldBackground` 底、16dp 图标）：`FolderPlus`（`contentDescription=新建收藏夹`）→ 新建收藏夹对话框；`FolderStar`（`contentDescription=管理收藏夹`）→ 管理收藏夹底部面板（S05-10）。`[C]`
4. **多选计数**（仅多选态）：`已选择 N 项`（`labelMedium`、主题色；左侧 16dp、下 8dp）。`[C]`
5. **分组列表**（`LazyColumn`，底部 padding 24dp；多选时 96dp）：每个分组一个**吸附**组头 `FavoriteGroupHeader`（`pageBackground` 底、最小高 46dp、左右 16dp、间距 8dp；16dp 下/右箭头（展开向下，收起向右，`placeholder`）；组名 `labelMedium`、`processText`、单行省略；右侧条目数 `N 条`（`labelMedium`、`placeholder`）；整行可点折叠/展开；语义 heading + 已展开/已折叠）。`[C]`
   - 按会话分组：组名 = 会话标题（空则 `未命名收藏`）；按收藏夹分组：组名 = 收藏夹名，未归属任何夹的条目归入 `未分类` 组（`favorites_uncategorized`）。
   - `FavoriteRow`：整行全宽、无左右外边距；内边距左右 16dp、上下 12dp；选中底 `fieldBackground`；行内 `Row` 垂直居中、间距 12dp：
     - 多选态：左 18dp 勾选圈（`CircleCheck` 主题色 / `Circle` `placeholder`）。
     - 左侧文本列：第一行 `我 · MM-dd` 或 `AI · MM-dd`（`labelSmall`、`placeholder`；角色 + 消息创建日期，`SimpleDateFormat("MM-dd")` 本地化）右侧可带归属提示（按收藏夹分组时：`另在 N 个夹`；否则若所属夹非空：夹名以 ` / ` 连接；两者都 `labelSmall`、`placeholder` 单行省略）；第二行摘要（`bodySmall`、`processText`、最多 2 行省略）：收藏预览文本（`preview`），无预览时：有图 → `（图片）`；有附件名 → `（附件：名，未保存）`（`favorites_attachment_unsaved`，实际为“附件：X，未保存”）；否则 `（无正文）`；第三行（有备注时）：备注文本（`labelSmall`、`placeholder`、单行省略）。
     - 右侧缩略图（仅当有封面图或 `imageCount>0`）：64×64dp、圆角 14dp、`fieldBackground`；有图则 `ContentScale.Crop`，否则 22dp 图片占位图标；若 `imageCount>1`：右下角 `+N` 徽标（`#000` 带 scrim 底、圆角 6dp、白字 `labelSmall`）；有图且非多选时缩略图可点 → 图片查看器；多选时点击缩略图等同选行。
   - 行之间分隔线：左右 16dp 内缩、`colors.divider`（在行外/下方）；多选底栏贴底、`card` 底、上分隔线。
6. **空态**（S05-02/03/04）：`EmptyPlaceholder` 居中（图标 + 文案）。
**行为**：点行（非多选）→ 打开原消息：校验消息/会话仍可达 → 若可达：清搜索、关收藏页、打开会话并定位到该消息（`onOpen` → `chatViewModel.openConversation(conversationId, messageId)`）；不可达 → `原消息已删除` toast，留在收藏页。多选态点行 → 切换选中。长按行 → 菜单（S05-08）。`[C]`
**iOS 注意**：全屏页面，顶部不是系统导航栏（标题居中、返回/筛选为 32pt 圆面）；搜索框/胶囊行/分段列表都要自绘。吸附组头用 `LazyVStack(pinnedViews: [.sectionHeaders])` 最接近；组头底色必须是不透明 `pageBackground`（否则滚动内容透出）。返回按钮在多选态是“退出多选”，不是离开收藏页；必须拦截侧滑返回同样语义（可用 `NavigationStack` 自定义返回或覆盖页 + 手势；Android `BackHandler` 仅在多选时拦截，否则回聊天）。打开原消息需先校验可达（尤其消息被删/会话被清除时）。`[V]` 全部视觉、缩略图裁切、长列表性能；`[?]` 平板铺满观感/是否需要内容宽度上限。
**确认状态**：结构/规则/文案 `[C]`；视觉 `[V]`。

---

## S05-02 收藏空态

**截图**：`05-02-favorites-empty.png`（P1：无任何收藏：`Star` 图标 + `还没有收藏`；搜索框/胶囊行仍在）；变体：`05-02-favorites-empty-dark.png`（P2）。
**入口**：从未收藏；或全部取消收藏/删除。查询为空且无收藏夹筛选时。`[C]`
**布局**：头部照常（返回、标题、筛选、搜索框、`全部` 胶囊 + 默认收藏夹胶囊 + 新建/管理按钮）；列表区居中 `EmptyPlaceholder`：`Star` + `还没有收藏`。`[C]`
**iOS 注意**：空态不是整页空白，头部与“全部/默认收藏夹”胶囊仍可用；新建收藏夹按钮仍可点；“管理收藏夹”可进入管理面板（至少默认夹存在）。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S05-03 收藏夹内空态 / 搜索无匹配

**截图**：`05-03-favorites-folder-empty.png`（P1：选中某空收藏夹：`FolderStar` 图标 + `这个收藏夹还没有收藏`）；`05-03-favorites-search-no-match.png`（P1：搜索无结果：`Search` 图标 + `没有匹配的收藏`）；变体：`05-03-favorites-folder-empty-dark.png`（P2）。
**入口**：选中无条目的收藏夹（`folderFilter != null` 且可见集为空、查询为空）；或搜索词无匹配。`[C]`
**判定**：搜索无匹配优先于收藏夹空态（`query` 非空 → “没有匹配的收藏”）；收藏夹筛选 + 空搜索 → “这个收藏夹还没有收藏”。`[C]`
**iOS 注意**：当筛选到不存在的夹（如夹被删）时，`view.visibleIds` 可能非空但 groups 为空 → 会显示空列表而非空态（代码注释提到的旧行为）；正常 UI 不会进入此态，不要特意造。`[V]` 图标与文案。
**确认状态**：`[C]`；`[V]`。

---

## S05-04 按收藏夹分组 / 折叠

**截图**：`05-04-favorites-group-by-folder.png`（P1：组名=夹名/未分类；行右侧 `另在 N 个夹`；行内归属夹名省略）；变体：`05-04-favorites-group-collapsed.png`（P1 折叠某组：行隐藏，组头仍吸附）、`05-04-favorites-group-uncategorized.png`（P2：存在未归属夹的收藏 → `未分类` 组）。
**入口**：筛选菜单 →「按收藏夹分组」。`[C]`
**布局/状态**：分组 key = `${groupMode.id}:${group.key}`；折叠状态由 `FavoritesUiController.collapsedGroupKeys` 持有（默认展开，只存已折叠）；切换不重新查询、不清空数据；清空筛选/切换分组/搜索词变化会退出多选（`selection.exit()`）但折叠状态保留？——代码 `LaunchedEffect(folderFilter, query, groupMode)` 只退出多选；`collapsedGroupKeys` 按 key（含 groupMode）保存。`[C]`
- 按夹分组时组内行末尾：`另在 N 个夹`（同一收藏属于多个夹时，排除当前组夹后计数）；按会话分组时：所属夹名连接；不归属任何夹的收藏在“按夹分组”时落入 `未分类`；`全部` + 未筛选时也显示“未分类”组。`[C]`
**iOS 注意**：组排序由 `favoritesView` 决定（按夹/按会话），不要前端重排；折叠 key 要带 groupMode；折叠动画可省略（Android 是直接 if 隐藏？`[V]`）。组头吸附时背景必须不透明。`[V]` 视觉与长列表；`[?]` 无收藏夹归属的显示。
**确认状态**：`[C]`；`[V]`。

---

## S05-05 筛选菜单（排序 + 分组）

**截图**：`05-05-favorites-filter-menu.png`（P1：右上 Filter 展开菜单；4 个排序 + 分隔线 + 2 个分组，当前项带勾）。
**入口**：顶栏右侧 `Filter`（`favorites_filter`）。`[C]`
**菜单项（顺序）**：`最新收藏在前`（NEWEST，默认）/ `最早收藏在前`（OLDEST）/ `消息时间：新在前`（MESSAGE_NEWEST）/ `消息时间：旧在前`（MESSAGE_OLDEST）→ 分隔线 → `按会话分组`（MessageSquare 图标，CONVERSATION 默认）/ `按收藏夹分组`（FolderStar 图标，FOLDER）。当前排序与分组各自带右侧主题色勾（`singleChoice` 语义）；点击任一项即设值并关闭；点外部关闭。`[C]`
**iOS 注意**：菜单宽 208pt、行高 46pt；排序与分组之间固定分隔线（结构不随数据变）；选中勾在右侧。设值后如果清空多选（切排序不会退出多选？`LaunchedEffect` 只监听 folderFilter/query/groupMode，不监听 sortMode；切换分组会退出多选）。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S05-06 收藏多选态与批量操作

**截图**：`05-06-favorites-selection.png`（P1：勾选若干收藏；顶栏无筛选；`已选择 N 项`；行左侧勾选圈；底部 `收藏夹 / 取消收藏 / 取消`）；变体：`05-06-favorites-selection-none.png`（P2 未选？进入多选必须从某行“多选”初始选中 1 条，所以至少 1 项；取消选中后可 0 项 → 动作禁用）、`05-06-favorites-batch-delete-confirm.png`（P1：`取消收藏` 批量确认）、`05-06-favorites-pick-folders.png`（P1：批量“收藏夹”面板，确认按钮 `完成`）、`05-06-favorites-selection-dark.png`（P1）。
**入口**：行长按 →「多选」（以该条为初始选中）；或批量？——没有“全选”按钮；进入后顶栏右侧筛选隐藏，返回按钮变“退出多选”；底部 `SelectionActionBar`（`card` 底 + 顶部分隔线）：三格等宽图标+`labelMedium`：`收藏夹`（FolderStar）/ `取消收藏`（Trash，`danger`）/ `取消`（Close）；选中为空时前两格禁用（`placeholder`）。`[C]`
**行为**
- `收藏夹`：打开收藏夹面板（批量模式，`onApply=addFoldersToFavorites(selected, ids)`，只**追加**所选夹，不取消已有归属；确认按钮 `完成`）；选完退出多选。`[C]`
- `取消收藏`：打开确认框：`取消收藏` / `确定取消收藏这 N 条吗？副本与图片登记会一起删除。`（`favorites_batch_delete_body`）；确认 → 删除所选收藏（不可恢复），退出多选；取消保留多选。`[C]`
- `取消`：退出多选（不清数据）。返回键/返回按钮：退出多选。切筛选/分组/搜索词：自动退出多选。`[C]`
**iOS 注意**：批量“收藏夹”只添加不替换（与单条“保存”会覆盖归属不同），文案/按钮为“完成”；“取消收藏”是危险操作，确认框红色主按钮；底栏从列表下方浮起，列表底部 padding 要够（Android 96dp）；退出多选后底栏消失。`[V]` 视觉与计数。
**确认状态**：`[C]`；`[V]`。

---

## S05-07 收藏行长按菜单

**截图**：`05-07-favorites-row-menu.png`（P1：`选择收藏夹 / 编辑备注 / 多选 / 分隔线 / 取消收藏`（danger））。
**入口**：长按收藏行（非多选；多选态长按=切换勾选，不弹菜单）。菜单从落点弹出（`AppMenu` 样式同 01/05）。`[C]`
**菜单项**：`选择收藏夹`（FolderStar）→ 单条收藏夹面板（预勾选当前归属；保存覆盖）；`编辑备注`（Edit）→ 备注对话框；`多选`（ListChecks）→ 以该条为初始选中进入多选；分隔线；`取消收藏`（Trash，危险）→ 单条取消收藏确认。`[C]`
**iOS 注意**：顺序与危险项位置；长按已选状态在菜单打开时行有 hover 高亮？——收藏行的 `FavoriteRow` 用 `combinedClickable` 有 indication，无整行 hover 矩形（与消息不同，`[C]`）；`.contextMenu` 可近似但样式不同，要求一致需自绘。`[V]` 视觉/落点。
**确认状态**：`[C]`；`[V]`。

---

## S05-08 单条收藏夹选择面板（选择 / 批量）

**截图**：`05-08-favorites-folders-choose.png`（P1：标题 `选择收藏夹`，右上 `+` / `×`；每个夹带勾选圈与条目数；底部 取消/保存）；变体：`05-08-favorites-folders-choose-multi.png`（P2 勾选多个夹）、`05-08-favorites-folders-choose-batch.png`（P1 批量模式：确认按钮 `完成`）、`05-08-favorites-folders-choose-dark.png`（P1）。
**入口**：行长按 →「选择收藏夹」（单条，`single`）；多选底栏 →「收藏夹」（批量，`batch`）；消息长按 →「管理收藏」/星标长按（同组件，见 06/S04-12）。`[C]`
**布局**：底部面板（`Dialog` 全屏透明、底部对齐；遮罩 `scrim` 点击关闭；卡片上圆角 24dp、`card` 底、最大高 70% 屏高、`navigationBarsPadding`、上下 8dp）。
- 标题行：`选择收藏夹`（`titleSmall`、弹性）+（`onCreate != null` 时）30dp `PlusCircle` 圆钮（`contentDescription=新建收藏夹`）+ 30dp `Close` 圆钮（`action_close`）；左右 16dp/8dp。
- 名称错误行（仅新建/重命名失败后）：红字 `名称无效、重复，或收藏夹数量已达上限`（`labelSmall`、`danger`，左右 16dp）。
- 可滚动列表：每行（`FolderSheetRow`）：左右 8dp 外边距、圆角 14、最小高 46dp、水平 8dp；选中时 `capsuleSelected` 底（manageOnly 时不铺底）；左侧 18dp 勾选圈（选择模式）或 `FolderStar` 图标 18dp（管理）；名称 `bodyMedium` 单行省略；右侧条目数 `N 条`（`labelSmall`、`placeholder`）；整行可点（选择模式切换勾选；管理模式下点按打开行菜单：重命名/删除）；多选/长按：仅当提供管理回调时弹菜单（从收藏页进入的 manage/choose 都有管理回调，因此**长按行**也能弹出重命名/删除；默认收藏夹无删除项；从聊天消息进入的面板不提供改名/删除，长按无菜单）。`[C]`
- 分隔线 + 底部行（左右 16dp、上下 8dp，靠右）：非管理：`取消`（文字）+ `保存`（主色胶囊；批量模式文案 `完成`）；管理：`完成`（文字）。`[C]`
**行为**：点勾选切换临时集合；`保存/完成` → 关闭并写回（单条：`setFolders` 覆盖归属；批量：追加）；`取消`/×/外部：不保存关闭；`+`：本面板之上弹“新建收藏夹”对话框（S05-09），成功后新夹入列表并自动勾选，失败在面板显示错误行并保留对话框；长按/点管理行 → 菜单 `重命名` / 分隔线+`删除`（默认夹无删除）；重命名/删除对话框在面板之上再叠。多次快速点击有“关闭锁存”（`closing`），防止重复关闭/写入。`[C]`
**iOS 注意**：这是三层嵌套（面板 → 新建/重命名/删除对话框 → 错误行），iOS 上建议全部用自定义 overlay 在同一 `ZStack`/`.overlay` 中实现，避免 `.sheet` 叠 `.alert` 的层级/键盘问题；选择模式是“勾选圈”而非系统 Checkbox；行点击切换、长按菜单；默认收藏夹不可删除但仍可重命名？——`isDefault` 只隐藏删除项，重命名项仍显示（`[C]` 代码；`[?]` 默认夹重命名是否允许需确认）。
**确认状态**：`[C]`；`[V]`；默认夹重命名 `[?]`。

---

## S05-09 管理收藏夹面板

**截图**：`05-09-favorites-folders-manage.png`（P1：标题 `管理收藏夹`；每行 `FolderStar` + 名称 + 数量；底部仅 `完成`）；变体：`05-09-favorites-folder-row-menu.png`（P1：点/长按行弹出 `重命名 / 分隔线 / 删除`）、`05-09-favorites-folders-manage-dark.png`（P1）。
**入口**：收藏页胶囊行右端 `FolderStar`（`contentDescription=管理收藏夹`）；或选择面板内的管理入口（同一组件的 `manageOnly=true`；从收藏页“管理”打开时 `onCreate` 提供 `+`、`onRename/onDelete` 提供）。`[C]`
**布局/行为**：同 S05-08 的外壳；标题 `管理收藏夹`；行左侧为 `FolderStar` 图标（非勾选圈）+ 名称 + 数量；整行点按（`role=按钮`）→ 打开行菜单；长按也可；菜单：`重命名`（Edit）/ 分隔线 + `删除`（Trash，danger；仅非默认夹）；`+` 新建；底部仅 `完成`；新建/重命名失败：面板内红字错误 + 对话框保留；删除 → 确认框 `删除收藏夹` / `其中的收藏会移到默认收藏夹，收藏本身不会删除。` / `删除`（红色）/ `取消`；确认后删除夹，成员归默认夹，面板数量刷新。`[C]`
**iOS 注意**：管理模式下**没有勾选/保存**，点行=菜单而不是勾选；默认夹无删除；删除夹不是删除收藏（文案要准确）；“完成”只是关闭，操作即时保存。`[V]` 视觉；`[?]` 默认夹重命名。
**确认状态**：`[C]`；`[V]`。

---

## S05-10 新建 / 重命名 / 删除收藏夹（对话框）

**截图**：`05-10-favorites-new-folder.png`（P1：`新建收藏夹` 单行输入 + 取消/保存）；变体：`05-10-favorites-rename-folder.png`（P1：`重命名`，预填原名）、`05-10-favorites-delete-folder.png`（P1：`删除收藏夹` 确认）、`05-10-favorites-new-folder-error.png`（P2：重名/非法/超上限 → 对话框保留 + 面板错误行/toast）。
**入口**：收藏页胶囊行 `+`（新建）；管理面板标题 `+`（新建）；管理行菜单（重命名/删除）；选择面板内 `+`/行菜单（同）。`[C]`
**行为/文案**
- 新建：`AppTextInputDialog`：标题 `新建收藏夹`；空输入 + 占位无（`placeholder=""`）；自动聚焦；`取消`/`保存`。成功后关闭；失败（重名/非法/上限）**对话框不关**（`onCreate(name){ ok -> ... }`）：收藏页顶部入口的失败用 Toast `名称无效、重复，或收藏夹数量已达上限`；面板内入口的失败在面板标题下显示红字错误。`[C]`
- 重命名：标题 `重命名`；预填当前夹名；失败同样保留 + 面板错误行/Toast；成功后列表刷新。`[C]`
- 删除夹：`AppConfirmDialog(destructive=true)`：标题 `删除收藏夹`；说明 `其中的收藏会移到默认收藏夹，收藏本身不会删除。`；确认 `删除`（红）；取消。`[C]`
**iOS 注意**：错误时不要关闭输入框/清空输入；默认夹无删除；上限与重名错误文案统一；输入校验在提交时由 VM 返回成功/失败（不是即时校验）。`[V]` 视觉与 Toast 位置。
**确认状态**：`[C]`；`[V]`。

---

## S05-11 编辑备注 / 取消收藏（单条）

**截图**：`05-11-favorites-edit-note.png`（P1：`编辑备注` + 占位 `给这条收藏加一句说明` + 取消/保存）；`05-11-favorites-delete-confirm.png`（P1：`取消收藏` + `收藏的正文快照会被删除，无法恢复。` + 删除（红）/取消）。
**入口**：行菜单 →「编辑备注」/「取消收藏」。`[C]`
**行为**：备注保存为空则清空备注行；保存后行内第三行显示/隐藏备注；取消不改。取消收藏确认后删除该收藏（快照/图片登记一起删除，不可恢复），行消失；若在夹筛选内，空后显示对应空态。`[C]`
**iOS 注意**：单条取消收藏用危险红确认；批量确认文案不同（S05-06）。备注单行输入（`AppTextInputDialog` 单行），长备注在行内只显示一行省略。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S05-12 收藏图片查看器

**截图**：`05-12-favorites-image-viewer.png`（P1：收藏行缩略图点开 → 全屏查看；多图可翻页；长按保存原图）；变体：`05-12-favorites-image-viewer-multi.png`（P2 多图计数）。
**入口**：点行缩略图（有图且非多选）；或行菜单无“查看图片”？——代码只在缩略图点击（`onOpenImages`）→ 查看器；消息原图从收藏不直接支持（需打开原消息）。`[C]`
**行为**：复用 `AttachmentViewerDialog`（06/S04-10）：图片集合 = 收藏 attachments 解码结果，如果为空则用封面图；长按保存原图；无裁剪按钮；关闭回收藏页。`[C]`
**iOS 注意**：收藏的图片快照与原件可能不同（收藏保存时的图片副本）；缩略图加载失败时仍显示占位图标；查看器与消息查看器样式一致。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## 模块 05 待截图确认清单

- `[V]` 收藏页整体：头部（返回/标题/筛选）、搜索框、胶囊行（横滑渐隐、新建/管理按钮）、吸附组头、行布局（角色/日期/归属、摘要 2 行、备注 1 行、64dp 缩略图、+N）、分隔线；深色/英文/平板铺满。
- `[V]` 空态：无收藏、空收藏夹、搜索无匹配；头部是否仍完整。
- `[V]` 分组：按会话 vs 按收藏夹、`未分类`、`另在 N 个夹`、折叠与吸附；切换分组时多选退出。
- `[V]` 筛选菜单：当前排序/分组勾选、分隔线、点击后关闭。
- `[V]` 多选：初始选中、0 选中禁用、批量加夹面板（只追加）、批量取消收藏确认、退出多选路径（返回/取消/切筛选）。
- `[V]` 长按菜单与落点；单条/批量收藏夹面板的勾选/预选；管理面板菜单（默认夹无删除）；新建/重命名失败的错误行与 Toast；`[?]` 默认夹重命名是否允许。
- `[V]` 备注/单条删除确认；图片查看器多图与保存原图；`[?]` 原消息被删后的“原消息已删除”提示与收藏仍可浏览。
- 数据规则（收藏排序/分组/搜索派生、批量成员关系）以 Rust/FFI 与 `FavoritesView` 为准，UI 不要重算。
