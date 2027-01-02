# 06 消息操作、分享导出、编辑与图片查看（模块 04，截图前缀 `04-`）

> 源码：`ui/chat/MessageListParts1–4.kt`、`MessageShareControls.kt`、`MessageShareTools.kt`、`MessageShareImages.kt`、`MessageShareSelectionController.kt`、`ShareSelectionMachine.kt`、`MessageShare.kt`、`ShareExport.kt`、`ChatScreenParts2.kt`、`ChatScreenParts3.kt`、`MessageEditDialog.kt`、`AttachmentsParts2.kt`、`Attachments.kt`、`ui/common/ImageCropper.kt`、`ui/favorites/FavoritesScreenParts4–5.kt`（收藏夹面板）、`SourceSheet.kt`。
> 行为/后果以共享规则为准：分享分组与多选删除见 `docs/CHAT-PRESENTATION.md`；导出格式见 `docs/EXPORT-FORMATS.md`；分享图文本/分页见 `docs/SHARE-RENDER.md`；收藏夹见 07 文档。

## 0. 交互关系速查

| 手势/入口 | 用户消息 | 助手消息 | 备注 |
|---|---|---|---|
| 单击 | 进入“修改输入”（编辑态） | 切换 peek 元信息 | 流式中消息不可交互（无菜单/操作栏） |
| 双击 | — | 进入“选择文本”态 | 用户气泡无双击动作 |
| 长按 | 弹长按菜单 | 弹长按菜单 | 分享多选/文字选择态下不弹 |
| 操作栏 | 无 | 有（复制/续写/朗读/编辑/删除/收藏/版本/元信息/重新生成） | 仅非流式；消息操作栏见 S04-01 |
| 分享入口 | 长按菜单 →「分享」 | 同左 | 进入分享多选模式 |
| 多选删除入口 | 长按菜单 →「多选并删除」 | 同左 | 进入删除多选模式 |

---

## S04-01 助手消息操作栏（MessageActions）

**截图**：`04-01-actionbar-default.png`（主：复制/编辑/删除/收藏星(未收藏)/重新生成；无版本、无续写、无朗读或朗读可用时再加一颗）；变体：`04-01-actionbar-full.png`（P1：有版本 `‹ 2/3 ›`、有「继续生成」、朗读可用、已收藏星标主题色、peek 显示 `模型 · N tokens`）、`04-01-actionbar-speaking.png`（P2：朗读中图标变 Stop）、`04-01-actionbar-favorited.png`（P1 已收藏：星标实心主题色）、`04-01-actionbar-dark.png`（P1）。
**入口**：所有**非流式**助手消息下方（含错误/停止消息；流式期间只占位，不显示按钮）；不在分享多选/删除多选时显示。`[C]`
**布局**：`Row` 全宽、左对齐、高约 30dp，图标按钮 30×30dp、图标 16dp、间距 2dp（`ActionGap`），颜色 `processText`（删除为 `danger`；星标收藏后 / 朗读中为主色）。顺序（左→右）：
1. **版本切换器**（仅 `variantCount>1`）：`‹` 30dp / 计数 `2/3`（`labelSmall`、等宽 `tnum`，宽度按最大计数预留）/ `›`；第一版 `‹` 禁用（`placeholder`）。
2. **复制**（`Copy`，`action_copy`）→ 复制整条正文到剪贴板（无提示）。
3. **继续生成**（仅助手且 `canContinue`；`Play`，`msg_continue`）→ 续写当前回复（同一条追加内容；请求去重）。
4. **朗读**（仅助手且 `ReadAloudEnabled && readAloudAvailable`；播放中 `Stop` + `tts_stop`，否则 `Volume` + `tts_speak`）→ 播放/停止该条正文（跳过代码块/表格等由 TTS 分块规则决定）。
5. **编辑**（`Edit`，`action_edit`）→ 助手：打开 AI 编辑弹窗（S04-08）；用户消息无操作栏（编辑走单击）。
6. **删除**（`Trash`，`action_delete`，`danger`）→ 打开删除消息弹窗（S04-09）；仅当有删除权限（`canDeleteMessages`）。
7. **收藏**（星标：未收藏 `Star` `favorites_add`；已收藏 `StarFilled` 主题色 `favorites_remove`）→ 点按切换收藏（收藏时提示 toast `已收藏` / `已取消收藏`）；**长按**已收藏星标 → 打开收藏夹选择面板（S04-12，`favorites_choose`）；长按未收藏星标无动作？—— `onLongClick` 只在 `onFavoriteLongPress != null` 时绑定（星标钩子两个状态都挂，但 `favorites_choose` 语义只在已收藏时有意义；`[C]` 代码对所有星标都挂长按；`[?]` 未收藏时长按的实际行为待真机/测试确认，iOS 建议仅已收藏时开面板）。
8. **弹性空白区**：显示 peek 元信息 `模型名 · N tokens`（`labelSmall`、`placeholder`、单行省略，左边距 10dp；无模型名只显示 `N tokens`；有未知附件时再追加 ` · 另有 N 个附件大小未知`）。`[C]`
9. **重新生成**（钉在最右；`Refresh`，`msg_regenerate`）→ 用原文重新请求（锚点行为：跟底，不保留当前位置）。
**行为/状态**
- 操作栏随消息内容方向：助手左对齐。用户消息没有操作栏（用户消息下方只有版本切换器，见 03/S01-11）。
- 操作栏按钮统一 30dp/16dp；空态时不占位（流式中以 30dp 占位高度）。
- 点击操作后不滚动/不改变展开状态（除重新生成/继续生成/切版本各自的规则）；“朗读”只读正文，不读思考。
- 操作栏与文字/菜单之间的间距 12dp（`MessageGap`）。
**iOS 注意**：用 HStack 固定 30pt 的按钮 + 16pt 图标；星标需支持单击/长按两种手势（`simultaneousGesture` 或自定义按钮）；“继续生成/朗读/删除/版本”都是条件显示，避免占位错乱；peek 文本在弹性 Space 中，重新生成固定在尾部。`[V]` 实际间距/命中；`[?]` 未收藏长按星标的行为。
**确认状态**：顺序/条件/文案/图标 `[C]`；视觉 `[V]`；未收藏星标长按 `[?]`。

---

## S04-02 消息长按菜单

**截图**：`04-02-longpress-user-menu.png`（用户消息）；`04-02-longpress-assistant-menu.png`（助手：多“重新生成/继续生成”）；变体：`04-02-longpress-user-favorited.png`（已收藏 → “管理收藏”，P1）、`04-02-longpress-assistant-full.png`（P1 全部项）、`04-02-longpress-dark.png`（P1）。
**入口**：长按消息本体（用户气泡/助手正文或附件，非流式、非选择态、非分享多选）。菜单从**手指落点**弹出；**仅 AI 回复**在按下到菜单打开期间，内容+间距+操作栏叠一层 `onSurface` 8% 的**全宽直角** hover 矩形（`MessageHoverAlpha=.08`；横向补齐 16dp `contentPadding`，贴到屏幕/聊天 pane 两侧，无圆角；`hoverAlpha` 120ms 淡入），并关闭该块自身 ripple/pressed 以保证只有一层；**用户气泡不铺整行**，只在自身气泡形状内覆盖一层按压/hover 浅色并做 120ms 深浅过渡（透明度渐变），同样无水波纹；消息气泡不使用 Material 水波纹（长按期间持续重绘会拖慢菜单弹出）。点外部/滚动/关闭菜单后消失。`[C]`
**菜单项（自上而下；按条件显示）**：
1. `复制`（Copy）→ 复制消息正文。
2. `选择文本`（TextSelect）→ 进入该条“选择文本”态（S02-07）；菜单关闭后选区从按下的位置开始生长。
3. 未收藏 → `收藏`（Star）→ 切换为已收藏（默认收藏夹）；已收藏 → `管理收藏`（FolderStar）→ 打开收藏夹面板（S04-12）；**没有**“取消收藏”项（取消走操作栏星标）。
4. `分享`（Share）→ 进入分享多选并选中该消息所在问答组（S04-03）；仅当该组可分享（`available`）。
5. 助手：`重新生成`（Refresh）→ 重新请求。
6. 助手且可续写：`继续生成`（Play）。
7. `编辑`（Edit）→ 用户：进入输入栏编辑；助手：AI 编辑弹窗。
8. `从这里新建对话`（MessageSquarePlus）→ 以该消息为起点分叉出新会话。
9. 分隔线（仅当有删除相关项）。
10. `删除`（Trash，`danger`）→ 删除消息弹窗（S04-09）；仅当可删除。
11. `多选并删除`（ListChecks）→ 进入删除多选模式（S04-04）；仅当可删除且组可用。
**行为/状态**
- 流式消息不可长按（没有 `interactive`），其操作栏也只占位；消息为“已删除占位”时不可长按。
- “分享”与“多选并删除”互斥地取决于长按意图：一个是分享多选、一个是删除多选；两者不能同时进入。
- 菜单打开时点菜单外任意处关闭；返回键关闭；再次长按其他消息会先关旧菜单再开新菜单。
- 分享/文字选择/删除多选激活时：行不可点击/长按（`selectionActive`/`sharing` 屏蔽）；菜单不会出现。
- “分享”仅在共享组 `available` 时出现；不可用组（如被删除/不完整）没有分享/多选删除项。`[C]`
**iOS 注意**：优先用自绘菜单复刻（与抽屉/收藏同一套 `AppMenu` 外观），至少保留项顺序、条件显示、危险项分隔线与“跟手落点”。若用 `.contextMenu`，项顺序/分隔/颜色/宽度与 hover 高亮都不同，且与“双击选字 / 单击 peek”手势组合时要测试冲突。`[V]` 全部视觉与落点边界；`[?]` 连续长按不同消息时的切换。
**确认状态**：`[C]`；`[V]`。

---

## S04-03 分享多选模式

**截图**：`04-03-share-select-mode.png`（主：顶栏 `全选` + ✕；每条问答组左侧 26dp 勾选圈；底部 `已选 N 组` + 生成图片/导出 MD/复制文本/更多分享）；变体：`04-03-share-select-none.png`（P2：未选任何组 → 底部动作禁用）、`04-03-share-select-busy.png`（P2：导出中底部线性进度条 + 提示文字）、`04-03-share-select-all.png`（P1 全选态）、`04-03-share-select-dark.png`（P1）。
**入口**：长按消息 →「分享」。进入时自动选中发起消息所在问答组；顶部聊天顶栏换成 `MessageShareTopBar`，输入栏换成 `MessageShareBottomBar`；消息列表被 `ShareSelectableRow` 包裹（每问答组一行）。`[C]`
**布局**
- 顶栏（在聊天页顶部、状态栏安全区下）：左右 16dp、上下 8dp；左侧整行热区（胶囊）：26dp `ShareCheck`（选中=主题色实心圆 + 18dp 白勾；未选=1.5dp `outline` 圆环；不可用=35% alpha 描边）+ 12dp + `全选`（`titleMedium`、`onSurface`）；右侧 `IconCircleButton(Close, share_exit=退出选择)`（30dp 圆，`fieldBackground`）。删除多选模式下没有右侧关闭（由底栏“取消”退出）。
- 消息区：每个可选问答组整行 = `Row`（间距 12dp）：左侧 26dp 勾选圈（顶部对齐 8dp）+ 右侧消息内容；点击整行切换该组；整行消费子控件手势（分享模式下消息内的链接/图片/折叠/长按都不可用；不能弹出消息菜单）；滚动仍可（拖动/多指不切换）。不可用组置灰。**注意**：分享多选的勾选粒度是“问答组”（用户消息 + 对应助手回复/版本），不是单条消息。`[C]`
- 底栏（`MessageShareBottomBar`）：`card` 底、`navigationBarsPadding`、左右 16dp、上下 16dp，水平居中：`已选 N 组`（`titleSmall`、`onSurface`，N=选中组数；0 组时仍显示）→ 16dp → 一排 4 个分享动作（等宽，圆形 52dp、主题色 15% 底；禁用时 5% 底 + 30% 图标 + 40% 文字）：`生成图片`（Image）/ `导出 MD`（Download）/ `复制文本`（Copy）/ `更多分享`（More），下方标签 `labelSmall`；动作启用条件：`count>0 && !busy`。→ 导出中显示 `LinearProgressIndicator` 全宽（12dp 上间距）；有提示（`hint`）时显示 `bodySmall` 文案（如 `已复制所选问答`）。`[C]`
**行为**
- 生成图片：先弹出“图片形式”对话框（S04-05）；生成成功后进入全屏预览（S04-06）。
- 导出 MD：导出所选组为一份 Markdown 临时文件 → 拉起系统“保存文件”选择器（`CreateDocument text/markdown`），保存中/成功/失败在底栏显示进度/提示（`已导出到所选位置` / `分享失败：<原因>`）；取消保存器则无提示。
- 复制文本：构造纯文本（角色前缀 `我`/`AI`；图片附件以 `图片附件：名（W×H，正文导出版不含图片数据）` 呈现）→ 复制；超过容量上限时提示 `内容超过剪贴板容量，请使用 Markdown 导出完整内容`。
- 更多分享：生成 Markdown 文件后拉起系统分享面板（`ACTION_SEND` chooser）。
- 退出：顶栏 ✕ 或系统返回（`shareSelection.close()` + 退出删除多选标记）；退出后恢复普通顶栏/输入栏与消息交互。
- 导出过程中 `ShareExportRunner` 单飞：新请求取消/替换旧请求，迟到结果不覆盖新状态；取消保存器不产生提示。`[C]`
**iOS 注意**：分享是“在聊天页原地切换模式”，不是新页面；问答组选择逻辑与“分享分组”必须走共享规则（`chatShareGroupsResponse`，见 `docs/CHAT-PRESENTATION.md`），不要在 Swift 里重新按相邻消息分组。导出 Markdown 文本用 Rust `shareMarkdown` / 导出规则；`UIActivityViewController` 用于“更多分享”，`UIDocumentPicker` 用于保存。底部 4 动作等宽、52pt 圆、禁用态要清晰；进度/提示会改变底栏高度，消息列表底部要预留（Android 用 `inputAreaHeight` 自动测量）。`[V]` 全部视觉。
**确认状态**：`[C]`；`[V]`。

---

## S04-04 删除多选模式与确认

**截图**：`04-04-delete-select-mode.png`（主：顶部 `全选`（无关闭）；底部 `已选 N 条` + 取消/删除）；变体：`04-04-delete-select-none.png`（P2 未选 → 删除禁用）、`04-04-delete-select-confirm.png`（P1 确认框 `将所选消息移入回收站？`）、`04-04-delete-select-dark.png`（P1）。
**入口**：长按消息 →「多选并删除」。进入后自动选中该消息所在组；顶栏为 `MessageShareTopBar(showClose=false)`（只有 `全选`）；底栏换成 `MessageDeleteBottomBar`；消息列表同样以组为行加勾选圈。`[C]`
**布局/状态**
- 底栏：`card` 底 + `navigationBarsPadding` + 全宽、左右 16dp、上下 16dp，居中：`已选 N 条`（`titleSmall`，**注意单位是“条”**=所选组展开后的消息条数还是所选消息数？——`MessageDeleteBottomBar(shareSelection.selectedIds.size)` 传入的是**所选组数**（selectedIds 是组 id）；文案为 `已选 %d 条`。`[C]` 代码取值；`[V]` 实际显示与语义差异）→ 12dp → 两个等宽胶囊按钮（各 `weight(1f)`、最小高 48dp、左右 18dp、上下 13dp）：`取消`（透明底、`onSurface`）与 `删除`（`danger` 底、白字；`count==0` 禁用）。`[C]`
- 确认框：`AppConfirmDialog`（`destructive=true`）：标题 `将所选消息移入回收站？`；说明 `将所选 %1$d 条消息（连同对应的 AI 回复）的所有版本移入回收站。其他消息和分支会留在原会话。`（`N` = 展开后的真实删除消息数，含对应 AI 回复/所有版本）；主按钮 `移入回收站`（红色）；取消。`[C]`
**行为**：确认后：关闭确认框和分享多选/删除多选 → 删除（移入回收站）→ 刷新列表并锚定可见行；完成后提示 `已将 N 条消息移入回收站`（toast）。取消/外部点击：关确认框、仍留在多选模式；删除底栏 `取消`：退出多选回到普通模式；返回键退出选择。`[C]`
**iOS 注意**：删除多选的“所选条数”和确认框里的“实际删除条数”不是同一个数（确认框是展开后含 AI 回复/所有版本），要分别计算（用共享规则 `chatDeletionMessageIdsResponse`）；确认框用自绘（红色主按钮 + 取消），不能直接 `.alert` 的默认样式；删除后若当前阅读位置受影响要锚定/恢复跟底（Android 由 `anchorVisibleRows` 处理）。`[V]` 全部视觉与计数语义；`[?]` `已选 N 条` 在只选 1 组（2 条消息）时显示 1 还是 2（代码为组数）。
**确认状态**：`[C]`；`[V]`；计数语义 `[?]`。

---

## S04-05 分享图片选项对话框（MessageShareImageOptions）

**截图**：`04-05-share-image-options.png`（主：标题 `选择图片形式`；长截图/分页图片单选；`使用个性化样式`、`隐藏 SimpleChat 名称`、`隐藏思考内容` 复选；`生成`/`取消`）；变体：`04-05-share-image-options-pro.png`（P1：开了个性化且挂壁纸 → 显示提示“导出会带上主题色、字体和聊天壁纸”；壁纸文件丢失 → 黄色提示“壁纸文件不可用，将使用纯色背景”）、`04-05-share-image-options-pages.png`（P2 选中分页图片）、`04-05-share-image-options-dark.png`（P1）。
**入口**：分享多选底栏 →「生成图片」（`document()` 非空）。`[C]`
**布局**：居中 `Dialog`（默认平台宽度）内 `SimpleDialogCard`（`card` 底、24dp 圆角）+ 可滚动内容 20dp：标题 `选择图片形式`（`titleMedium`）→ 14dp → 两个单选项（每行 ≥48dp、圆角 14、左右 12dp/上下 10dp、选中 `capsuleSelected` 底；左 `SelectionCheckIcon` + 12dp；标题 `titleSmall`（选中主题色）：`长截图`（说明 `生成一张长图，超过上限自动改用分页图片`）/ `分页图片`（说明 `分成适合手机阅读的多张图片`；`bodySmall`、`onSurfaceVariant`））→ 分隔线（上下 8dp）→ 三个复选行（≥48dp、圆角 14、左右 12dp/上下 10dp；`SimpleCheckbox` + 12dp + `bodyMedium` 标签）：`使用个性化样式`（默认取设置；持久化：用户切换即写设置 `shareImage.usePersonalizedStyle`）；`隐藏 SimpleChat 名称`（默认关）；`隐藏思考内容`（**每次打开默认勾选**，不持久化；用户可取消以包含思考）。`[C]`
- 条件提示：
  - 当个性化开且当前有壁纸：`导出会带上主题色、字体和聊天壁纸`（`bodySmall`、`onSurfaceVariant`，左边距 34dp）。
  - 当个性化开且壁纸文件不可用：`壁纸文件不可用，将使用纯色背景`（`bodySmall`、`warning`）。
  - 提示各自显示在“使用个性化样式”行下方。
- 底部：`生成`（主色胶囊、白字、全宽、最小高 48dp）→ 4dp → `取消`（透明胶囊、`onSurface`、全宽、最小高 48dp）。`[C]`
**行为**：点 `生成` → 关闭本对话框 → 开始生成（底栏出现进度条/提示）→ 成功后全屏预览；失败在底栏显示 `分享失败：<原因>`；生成过程中可继续操作？单飞锁。`[C]`
**iOS 注意**：三个复选行与两项单选要自绘（系统 `confirmationDialog`/`ActionSheet` 无法表达）；“隐藏思考内容”每次默认勾选；“使用个性化样式”切换立即写设置；提示文字/黄色警告需按条件出现并随壁纸存在性更新；导出图渲染是 iOS 的大工程（Rust 提供文本计划/分块，渲染需 CoreGraphics/SwiftUI `ImageRenderer`，长图分页、壁纸、品牌行、数学/表格、思考隐藏——见 `docs/IOS-PORT-PLAN.md` 阶段 6 标红项与 `docs/SHARE-RENDER.md`）。首版可按计划“分享图先不做或实验”，但界面与选项需保留/或明确隐藏入口。`[V]` 全部视觉与生成结果。
**确认状态**：`[C]`；`[V]`；实际生成图 `[?]`（依赖渲染实现与长内容）。

---

## S04-06 分享图片预览（全屏对话框）

**截图**：`04-06-share-preview-long.png`（主：标题 `分享图片 · 1 张`（含壁纸时追加 ` · 含壁纸`）+ ✕；图片纵向预览；`保存图片`/`分享`）；变体：`04-06-share-preview-pages.png`（P1 多张分页列表）、`04-06-share-preview-busy.png`（P2 导出中按钮禁用 + 进度条）、`04-06-share-preview-dark.png`（P1）。
**入口**：分享图生成成功后自动弹出；摘录分享成功后同样进入本预览（文档标题为 `分享摘录`；摘录流程见 S04-07）。`[C]`
**布局**：全屏 `Dialog`（`usePlatformDefaultWidth=false`，`decorFitsSystemWindows=false`），`background`（页面底色）铺满 + `systemBarsPadding`；顶部行（12dp 内边距）：标题（`titleMedium`、`onSurface`，弹性）`分享图片 · N 张`，若带壁纸追加 ` · 含壁纸`；右侧 30dp 关闭圆钮（`Close`，`action_close`；`busy` 时不可关闭）；中间 `LazyColumn`（16dp 内边距）：图片按 1600px 高度分段按需解码，每块按宽高比占满宽度（`ContentScale.FillBounds`），最后一块后 16dp；底部（有 hint 时在按钮上方左右 16dp 显示 `bodySmall`）+ 底行（左右 16dp、上下 16dp、间距 12dp）：`保存图片`（透明胶囊、`onSurface`、`weight(1f)`）/ `分享`（主色胶囊、白字、`weight(1f)`）；`busy` 时底部全宽进度条。`[C]`
**行为**：`保存图片` → 系统目录选择器（`OpenDocumentTree`），把每张图写成 `SimpleChat-<时间戳>-<序号>.png` 到所选目录；完整成功后 `已保存到所选位置`（hint），失败 `分享失败：<原因>`/`导出失败`；`分享` → 系统分享面板（`image/png` 多文件）；关闭 ✕/返回：`busy` 时忽略；关闭后清空预览状态（摘录则同时清摘录）。`[C]`
**iOS 注意**：用全屏 `cover`/自定义全屏视图，而非 `.sheet`；预览要支持超长图分块加载（`CGImageSource` 增量/分块裁剪）；保存到相册用 `PHPhotoLibrary`（需权限）或文件 App；分享用 `UIActivityViewController` 多张图片。`[V]` 长图/多图/深色视觉；`[?]` 生成质量。
**确认状态**：`[C]`；`[V]`。

---

## S04-07 摘录导出进度对话框（ExcerptProgressDialog）

**截图**：`04-07-excerpt-progress-dialog.png`（P1：标题 `分享摘录` + 进度条；或错误文案 + 关闭）；`04-07-excerpt-error.png`（P2 错误态）。
**入口**：在“选择文本”态选中文字 → 系统菜单 `分享摘录` → 关闭菜单、收键盘/面板 → 打开本进度弹窗并开始生成长图（长截图模式，固定 `LONG`，不经过选项对话框）。`[C]`
**布局**：居中 `Dialog` → `SimpleDialogCard`（`card` 底、24dp 圆角；内边距左右 20dp、上下 22dp）：标题 `分享摘录`（`titleMedium`）；14dp；若尚无 hint → 全宽 `LinearProgressIndicator`；若有 hint（错误）→ `bodyMedium`、`processText` 文案（如 `分享失败：<原因>`）；12dp；右下角文字按钮 `关闭`（主色）。`[C]`
**行为**：导出完成后自动关闭本弹窗并进入全屏预览（S04-06）；失败时停留并显示错误 + 关闭；关闭进度弹窗会取消/清理摘录状态（`onCloseExcerpt`），导出协程若迟到完成不弹预览；若文档后来生成成功又会弹预览。`[C]`
**iOS 注意**：这是一个可关闭的“生成中”小弹窗，不要在后台静默；错误要能读；关闭后再完成不应弹预览（Android 用 `excerpt=null` + 协程取消/门控）。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S04-08 AI 回复编辑弹窗（AiEditDialog）

**截图**：`04-08-ai-edit-dialog.png`（主：标题 `修改回复` + ✕；`回复正文` 标签 + 多行输入；`思维过程` 标签 + 多行输入；`仅保存`/`保存并发送`）；变体：`04-08-ai-edit-dialog-no-reasoning.png`（P1：原回复无思考时只有正文输入，无小标题）、`04-08-ai-edit-dialog-empty.png`（P2：清空正文 → 两个动作禁用）、`04-08-ai-edit-dialog-keyboard.png`（P1 键盘弹起时卡片上移/内部滚动）、`04-08-ai-edit-dialog-dark.png`（P1）。
**入口**：助手消息操作栏「编辑」或长按菜单「编辑」；仅该消息非流式且当前会话匹配。`[C]`
**布局**：`Dialog` 全屏透明（`usePlatformDefaultWidth=false`、`decorFitsSystemWindows=false`）；外层 `Box` 全屏可点关闭（点外部取消）、`imePadding`、底部对齐；内容卡片 `SimpleSheetCard`（`card` 底、顶部圆角 24dp；全宽最大；`navigationBarsPadding` + 垂直滚动 + 左右 16dp/上下 14dp）：
- 标题行：`修改回复`（`titleSmall`、弹性）+ 30dp 关闭圆钮（`Close`、`fieldBackground`、`processText`）。
- 12dp；若原消息有可编辑思考（`initialReasoning != null`）：`回复正文` 小标题（`labelMedium`）+ 6dp；正文输入框（`fieldBackground`、圆角 14、内边距 12×10；最小高 88dp/最大 180dp；`bodyMedium`、`onSurface`；自动聚焦）。
- 12dp；若有思考：`思维过程` 小标题 + 6dp；思考输入框（同底，最小高 88/最大 180；`bodySmall`、`processText`）。
- 若无思考：正文输入框最小高 110dp/最大 300dp，且**不显示**“回复正文/思维过程”两个小标题。
- 14dp；动作行右对齐、间距 10dp：`仅保存`（透明胶囊、`onSurface`；`value.isNotBlank()` 启用）→ `保存并发送`（主色胶囊、白字；同条件启用）。`[C]`
**行为**：`仅保存`：保存正文（及思考，若有）为新版本，不触发新请求；`保存并发送`：保存并以编辑后内容重新请求续写（`requestResend`）；两者都先关弹窗；内容为空时两个动作禁用；点外部/✕/返回关闭且不保存（原内容不变）；键盘弹出时卡片不遮住按钮（内部滚动）。`[C]`
**iOS 注意**：这是底部大卡片而非居中弹窗；必须处理键盘避让（`keyboardLayoutGuide`/`ignoresSafeArea(.keyboard)` + 内部 ScrollView）；两个输入框的高度/滚动、动作按钮固定；有思考才显示两个小标题与思考框；空正文禁用保存。`[V]` 视觉/键盘。
**确认状态**：`[C]`；`[V]`。

---

## S04-09 删除消息确认（三选）

**截图**：`04-09-delete-message-dialog-assistant.png`（主：助手消息：标题 `删除这条消息？`；两段说明；三个动作 + 取消）；变体：`04-09-delete-message-dialog-user.png`（P1：用户消息，少第一段提示）、`04-09-delete-message-dialog-dark.png`（P1）。
**入口**：操作栏删除 / 长按菜单删除（可删除且非流式）。`[C]`
**布局**：`AppConfirmDialog`（`destructive=true`）居中卡片（24dp 圆角、`card` 底、左右 20dp/上下 22dp）：标题 `删除这条消息？`（居中 `titleMedium`）；8dp；说明（居中 `labelMedium`、`placeholder`，可多段）：
- 助手：`如果不满意这条回复，请使用「编辑」或「重新生成」功能。\n\n请选择删除范围。三种方式都会移入回收站，并可在 15 天内完整恢复。`
- 用户：`请选择删除范围。三种方式都会移入回收站，并可在 15 天内完整恢复。`
- 20dp；纵向堆叠的四个全宽胶囊动作（间距 6dp，高约 44–48dp）：① `删除当前版本并保留分支`（红色底白字）→ 删除当前版本、保留下游分支（`CURRENT_KEEP_BRANCHES`）；② `删除所有版本`（红字、透明底）→ 所有版本（`ALL_VERSIONS`）；③ `删除当前版本和后续分支`（红字、透明底）→ 当前及后代（`CURRENT_AND_DESCENDANTS`）；④ `取消`（`onSurface` 文字）。`[C]`
**行为**：三个删除动作都是“移入回收站”，可在 15 天内恢复；确认后关窗并执行，列表锚定可见行；取消/外部/返回仅关窗。`[C]`
**iOS 注意**：必须自绘（不能用 `.alert`：4 个纵向按钮+红色主按钮+红字次按钮+多段说明）；说明中的“15 天”是固定业务规则（回收站自动清理 15 天）；三个删除范围语义要分清，尤其“删除当前版本并保留分支”是唯一红色实心主按钮。`[V]` 视觉/长文案换行。
**确认状态**：`[C]`；`[V]`。

---

## S04-10 图片/附件查看器（AttachmentViewerDialog）

**截图**：`04-10-image-viewer.png`（主：全屏查看单图；顶部/底部计数 `1/1`、关闭 ✕；可长按保存原图）；变体：`04-10-image-viewer-multi.png`（P1：计数 `2/3`，左右滑动切图；P2 多图来源）、`04-10-image-viewer-pending-crop.png`（P1：待发图片查看时底部有 `裁剪` 按钮）、`04-10-image-viewer-save-menu.png`（P2：长按弹出的“保存原图”菜单）、`04-10-image-viewer-dark.png`（P1）。
**入口**：点消息附件图片/用户气泡图片/助手图片；点输入栏待发图片缩略图（可裁剪）；收藏图片查看（复用同一组件，无裁剪）。`[C]`
**布局/行为**（`AttachmentsParts2.kt`）：全屏 `Dialog`，深色/背景（近黑 `[V]`）；`HorizontalPager` 左右翻页（按需解码当前±1 页）；单指/双指缩放（1×–5×，双指或放大后拖动平移；双击？`[C]` 手势代码为双指/拖动；双击复位见裁剪器）；顶部/底部固定控件：关闭圆钮（`action_close`）、计数 `当前/总数`（`labelSmall`，如 `2/3`；Android 用 `pagerState.currentPage+1`）；`裁剪` 按钮（仅“待发附件”查看且 `allowCrop` 时，`crop_attachment`；点击进入裁剪器）；长按 → 菜单 `保存原图`（Download 图标；保存到相册/系统保存；成功 toast `原图已保存`，失败 `无法保存原图`）；图片区域/空白处左右滑动切图；关闭：✕/返回/点空白？——`[C]` 组件有 ✕ 与 pager；点空白是否关闭 `[V]`。`[C]`
- 多张：消息内连续图片（同一消息的图片附件）在消息查看时以“该消息的图片集合”为页（`chatViewer.openMessage(messageId, ordinal)`）；收藏查看传收藏的附件集合；待发查看传待发图片集合（含索引）。
- 消息为“多图只放大第一张”的提示：`attach_viewer_multi` 文案存在（`（本条共 N 张，此处只放大第一张）`）——用于旧版/特定入口？`[?]` 在查看器何处显示需截图确认（代码用于附件查看提示，当前入口按集合分页）。`[C]` 文案存在。
**iOS 注意**：用 `TabView(.page)` 或 `UIScrollView` 分页 + 每页 `UIScrollView` 缩放；保存原图走 `PHPhotoLibrary`（权限文案要加）；长按保存菜单用自定义 overlay 或 `.contextMenu`；`裁剪` 仅待发、且图片模式选参考图时 `allowCrop=false`。`[V]` 视觉与手势；`[?]` `attach_viewer_multi` 提示的显示位置。
**确认状态**：`[C]`；`[V]`；`[?]`。

---

## S04-11 图片裁剪器（ImageCropper，附件用）

**截图**：`04-11-image-cropper.png`（P1：深色全屏；标题 `裁剪`；比例胶囊行：`原图比例` / `1:1` / `4:3` / `3:4` / `16:9` / `9:16`；裁剪框 + 网格；底部提示 `拖动移动 · 双指缩放 · 双击复位`；`取消`/`完成`）；变体：`04-11-image-cropper-cropped.png`（P2 选 1:1 后）、`04-11-image-cropper-dark.png`（同深色）。
**入口**：待发图片查看器 → `裁剪`；壁纸选择/编辑里也用同一裁剪器（见 12，但比例固定为屏幕比例、带聊天预览、标题 `裁剪壁纸`）。`[C]`
**布局/行为**：全屏自定义（非系统裁剪）；近黑底；顶部标题 `裁剪`（`titleMedium`）；比例选择胶囊（`CropAspect`：`原图比例`(null) + 1:1、4:3、3:4、16:9、9:16；仅一项时不显示比例条）；居中裁剪框（框外区域压暗、三分线/九宫格 `CropGuides`）；图片始终铺满裁剪框（最小缩放=覆盖；平移被钳制，无拉伸/黑边）；单指拖动平移、双指缩放、双击复位（`crop_hint`）；底部提示文案 `拖动移动 · 双指缩放 · 双击复位`；底部 `取消`（深色胶囊）与 `完成`（主色胶囊，`crop_done`）。`[C]`
- 行为：点 `完成` → 以裁剪框内矩形（原图像素坐标）裁剪 → 替换待发附件；取消不变；返回/点外部关闭并丢弃。
**iOS 注意**：SwiftUI 无内置裁剪框；需自绘裁剪视图（`Image` + `GeometryReader` + 手势 + 遮罩）或使用 `UIImagePickerController` 的 allowEditing（不能自定义比例/样式，不推荐）；保持“图片始终铺满、不露黑边、无自由比例”。裁剪结果用 `CGImage.cropping(to:)`（注意 EXIF 方向）。`[V]` 视觉与手感。
**确认状态**：`[C]`；`[V]`。

---

## S04-12 收藏夹选择/管理底部面板（从聊天进入）

**截图**：`04-12-favorite-folders-sheet.png`（P1：从消息星标长按/“管理收藏”进入：标题 `选择收藏夹`；`+` 与 `×`；文件夹行带勾选圈与条目数；取消/保存）；变体：`04-12-favorite-folders-sheet-existing.png`（P1 已收藏且归属多个夹：预勾选）、`04-12-favorite-folders-sheet-dark.png`（P1）。
**入口**：已收藏消息的星标长按，或长按菜单「管理收藏」。`[C]`
**布局/行为**（组件见 07/S05-09 与 S05-10）：底部面板，最大高 70% 屏高，上圆角 24dp、`card` 底；遮罩 `colors.scrim` 点击关闭；标题行 `选择收藏夹` + `+`（新建夹，若提供 onCreate）+ `×`（关闭）；文件夹列表每行：18dp 勾选圈（已选 `CircleCheck` 主题色/未选 `Circle`）+ 名称（`bodyMedium`、单行省略）+ 条目数（`labelSmall`、`placeholder`）；已选行淡主题底；点击切换；底部 `取消`（文字）与 `保存`（主色胶囊）；点击 `+` 弹新建收藏夹对话框；名称无效/重复时列表上方出现红字错误（`名称无效、重复，或收藏夹数量已达上限`），对话框保持直到成功或取消。`[C]`
- 行为：`保存` 写回该消息收藏的文件夹归属（可多选；默认收藏夹 id 固定存在）；关面板；`取消`/外部/× 不保存；新建成功会自动勾选新夹（07/S05-09 有细节）；面板从聊天页 `chatOverlay.showFavoriteSheet(messageId)` 打开，收藏不存在时先？`[C]` 仅已收藏才有入口。
**iOS 注意**：用 `.sheet` + `presentationDetents([.fraction(0.7)])` 或自绘底卡；内部新建/重命名对话框在面板之上叠弹（Android 是 Dialog 叠 Dialog）；iOS 在 sheet 内再弹 Alert/自定义卡片可行，注意层级与键盘。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S04-13 附件预览与消息内附件（输入栏/消息共用）

**截图**：`04-13-message-attachments.png`（P1：用户气泡内图片网格 + 文件胶囊；助手消息附件行）；变体：`04-13-pending-attachments.png`（P1：输入栏待发预览，图片缩略图 + 删除徽标；文件胶囊带字数/“已上传到文件 API”）、`04-13-file-chip.png`（P2 单文件胶囊`.
**布局**：消息内附件在用户气泡/助手正文上方：图片以圆角缩略图排列（最多？由 `MessageAttachments` 决定，`[V]`）；文件为胶囊（`FileText` 图标 + 文件名 + 右侧小字 `N 字` 或 `已上传到文件 API`）；点击图片看大图，文件不打开？——代码：`MessageAttachments(onOpenImage=...)` 只对图片有回调，文件胶囊点击不动作/或复制名？`[V]`。待发行的移除徽标为小圆 ✕（`attach_remove`），覆盖缩略图右上角。`[C]` 结构。
**iOS 注意**：附件数据在本地以 base64/文件存在；iOS 需用文件/缩略图缓存；文件胶囊的“字数/已上传”状态来自附件元数据；移除徽标热区要足够大。`[V]` 全部视觉、多图网格列数。
**确认状态**：`[C]` 结构；`[V]` 细节。

---

## 模块 04 待截图确认清单

- `[V]` 操作栏：朗读可用/不可用、续写可用/不可用、版本切换、收藏开/关、peek 元信息、删除权限缺失（`canDeleteMessages=false` 时无删除/多选删除）等组合；`[?]` 未收藏星标长按。
- `[V]` 长按菜单：用户/助手/已收藏/无删除权限/不可用组；跟手落点靠边翻转；hover 高亮覆盖操作栏；深色。
- `[V]` 分享多选：全选/部分/未选；勾选圈与消息内容缩进；导出中进度与提示；生成的 Markdown 文件命名（未在 UI 显示）；`[?]` 超长文本复制的容量提示。
- `[V]` 删除多选：`已选 N 条` 的 N 在“1 组=2 条消息”时的显示；删除确认中的实际条数；确认后 toast 与列表定位；`[?]` 计数语义需产品确认（代码传组数却写“条”）。
- `[V]` 图片选项：两种形式、三个复选框、两种提示、默认值（隐藏思考每次默认勾）；实际生成图（长图/分页、壁纸、品牌、隐藏思考）。
- `[V]` 预览：1 张/多张、含壁纸标题、长图滚动、保存/分享/关闭；`[?]` 真实保存到目录/分享面板。
- `[V]` 摘录进度弹窗/错误/成功预览；`[?]` 长选区生成是否超限/失败。
- `[V]` AI 编辑：有/无思考、空内容禁用、键盘弹出；`[?]` 保存并发送后的版本/分支行为与消息定位（可结合数据验证）。
- `[V]` 删除消息三选弹窗：用户/助手、说明换行、四个按钮高度；三个删除动作各自的结果（回收站/分支保留）。
- `[V]` 图片查看器：单/多张、计数、裁剪按钮仅待发、长按保存菜单、`attach_viewer_multi` 提示位置 `[?]`。
- `[V]` 裁剪器：6 个比例、裁剪框、手势、提示、取消/完成；裁剪后待发缩略图。
- `[V]` 收藏夹面板（从聊天）：新建夹/错误提示/已选态/深色。
- `[V]` 消息内附件/待发附件：图片网格列数、文件胶囊形态与交互；`[?]` 文件胶囊点击行为。
- 分享/导出相关文案与结果需与 `docs/EXPORT-FORMATS.md`、`docs/SHARE-RENDER.md`、`docs/CHAT-PRESENTATION.md` 对拍；截图只验证界面呈现，不替代格式校验。
