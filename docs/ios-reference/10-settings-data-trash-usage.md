# 10 设置：数据管理、回收站、用量、诊断与云同步（模块 08，截图前缀 `08-`）

> 源码：`ui/settings/SettingsScreenParts7.kt`（`DataPage`）、`SettingsScreenParts16.kt`（`UsagePage`）、`DailyUsageChart.kt`、`SettingsRecycleBin.kt`、`SettingsTrashPages.kt`、`SettingsUsageDiagnostics.kt`、`SyncPage.kt`、`SettingsScreenActions.kt`、`SettingsScreenDialogs.kt`、`ui/common/FeatureFlags.kt`、`data/import/*`、`net/DeepSeekBalance.kt`、`docs/ERROR-POLICY.md`、`docs/EXPORT-FORMATS.md`、`docs/IMPORT-CONFLICT.md`、`docs/DEEPSEEK-IMPORT.md`、`docs/CHATBOX-BACKUP.md`、`docs/OWN-BACKUP.md`。
> 格式/对账/冲突规则以专题文档与 Rust/FFI 为准，本文件只做界面映射。**云同步当前被 flag 关闭**，见 S08-12。

## S08-01 数据管理页（DATA）默认态

**截图**：`08-01-data-page.png`（主：手机、无进度/提示；导出 2 行、导入 2 行、回收站、重置）；变体：`08-01-data-page-dark.png`（P1 深色）、`08-01-data-page-en.png`（P1 英文）、`08-01-data-page-tablet.png`（P1 单栏/双栏浮层内）。
**入口**：ROOT → 数据；或聊天等其他入口？无。标题 `数据管理`。`[C]`
**布局**（自上而下；`DataPage`）
1) 标签 `导出`；卡片：
   - 动作行 `导出 SimpleChat 备份`（无图标、无副标题；点击打开格式菜单 S08-02）。
   - 分隔线；动作行 `导出 DeepSeek v3 官方格式`（无图标、无副标题；点击直接准备 DeepSeek ZIP → 系统保存文件）。
2) 标签 `导入`；卡片：
   - 动作行 `导入备份`（`Import` 图标；副标题 `支持 SimpleChat、Chatbox 与 DeepSeek 备份`）；点击系统文件选择器（`*/*`）。
   - 分隔线；动作行 `从 DeepSeek 分享链接导入`（`Link` 图标；副标题 `仅当前对话与思考；附件不可恢复`）；点击打开链接输入对话框。
3) 【仅当 `CloudSyncEnabled`】标签 `云同步` + 卡片一行 `云同步` → SYNC。**当前 flag=false：整组不显示**。`[C]`
4) 进度与提示区（条件显示，位于卡片下方）：
   - `exportProgress != null`：12dp 间距 + 左 4dp 的 `Column`：全宽确定进度条 + 6dp + `正在生成备份：N%`（导出准备，`exportSaving=false`）或 `正在保存文件：N%`（写入目标，`exportSaving=true`）（`labelMedium`、`placeholder`）。`[C]`
   - `reading || progress != null`（导入）：12dp + 左 4dp：`reading=true` → 无限进度条 + `读取中…（大文件需要一会儿）`；否则 → 确定进度条 + `已处理 N%`（`progress` 0..1；0% 时？DataPage 会显示 `已处理 0%`；与引导不同，`[C]` 代码 `if (progress != null)` 即显示，`[V]` 观感）。`[C]`
5) 标签 `回收站`；卡片一行 `回收站`（Trash 图标；值 null）→ TRASH。`[C]`
6) 标签 `重置`；卡片一行 `删除所有历史对话`（动作行；副标题 `不可恢复`；`destructive=true`，标题/图标红色；`enabled` 仅在无导入导出时）→ 确认框 S08-07。`[C]`
7) `message != null`：12dp + 左 4dp 文本（`labelMedium`、`placeholder`，可多行）——导出/导入结果、失败原因、已导出到所选位置等；成功后常驻直到下次操作。`[C]`
**禁用规则**：导入/导出或读取进行中，导出/导入/删除动作行全部禁用（`enabled=false`），顶栏返回/关闭被吞掉（`guardedBack`/`requestClose`），防中断大文件读写。`[C]`
**iOS 注意**：导出导入是长任务，必须后台执行 + 进度/提示；按钮在忙时禁用；`删除所有历史对话` 用红字/危险行但仍在“重置”组；成功/失败结果在页内常驻（不是一次性 toast）；注意“取消保存文件”要清理临时文件并清状态、不显示“失败”。`[V]` 全部视觉、长消息换行、深色。
**确认状态**：`[C]`；`[V]`。

---

## S08-02 导出 SimpleChat 备份：格式菜单

**截图**：`08-02-data-export-menu.png`（P1：动作行下弹出菜单：`JSON 备份（单文件，图片内联）` / `ZIP 备份（另附 Markdown 文稿）`）。
**入口**：数据管理 → `导出 SimpleChat 备份`。`[C]`
**布局/行为**：`AppMenu`（宽 300dp，`alignEnd=true` 右对齐锚点，位于动作行下方；向下/上翻转同通用规则）；两项菜单（`labelMedium`/`bodyMedium`，图标：FileText / Download）：
- `JSON 备份（单文件，图片内联）` → 生成 JSON → 系统保存文件（建议名 `simplechat-<日期时间>.json` 由准备逻辑决定 `[V]`）→ 进度（见 S08-03）→ 结果。
- `ZIP 备份（另附 Markdown 文稿）` → 生成 ZIP → 保存文件（`.zip`）→ 进度 → 结果。`[C]`
菜单点击外部关闭；选一项后先关菜单再启动导出。`[C]`
**iOS 注意**：菜单宽 300pt（比默认 208 宽）；两项的括号说明是区分点；生成备份涉及压缩/附件 base64，需后台任务与进度（Rust `ownBackup*`，见 `docs/OWN-BACKUP.md`）；iOS 保存用 `.fileExporter`/`UIDocumentPicker`，取消要清理临时文件。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S08-03 导出进度与结果

**截图**：`08-03-data-export-preparing.png`（P1：`正在生成备份：N%` + 确定进度条）；变体：`08-03-data-export-saving.png`（P1：`正在保存文件：N%`）、`08-03-data-export-done.png`（P1：页面下方 `已导出到所选位置`）、`08-03-data-export-failed.png`（P2/`[?]`：`导出失败：<原因>`，或校验失败文案）。
**入口**：S08-02 选择格式、系统保存位置确认后。`[C]`
**行为/文案**
- 准备阶段：`archiveProgress` 从 0→1（按打包/编码进度）；文案 `正在生成备份：%1$d%%`。
- 保存阶段：向目标 URI 写出；`exportSaving=true`；进度按写出进度；文案 `正在保存文件：%1$d%%`。
- 成功：提示 `已导出到所选位置`（`export_done`），进度消失。
- 失败：`导出失败：<原因>`；若写出后校验目标为 0 字节：`导出失败：文件写入后校验失败（目标为 0 字节），当前系统的文件管理器可能不支持保存到这个位置`（`export_verify_failed`，拼在 `export_failed` 的 `%1$s` 中）；保存失败会尝试删除半成品目标文件。
- 用户在系统保存器点取消：清理暂存文件、清空进度与提示、不显示失败。`[C]`
**iOS 注意**：iOS 的保存位置/文件名选择是 `.fileExporter` 或 UIDocumentPicker；取消同样不应显示失败；进度分“准备/保存”两段；导出期间禁止返回与关闭；`导出失败`/`已导出` 文案保留在页内。`[V]` 实际进度粒度/文案；`[?]` 失败路径（如无存储/只读位置/写入失败）。
**确认状态**：`[C]`；`[V]`；失败 `[?]`。

---

## S08-04 导入备份：读取 → 选择方式 → 进度 → 结果

**截图**：`08-04-data-import-reading.png`（P1：读取中：无限进度条 + `读取中…（大文件需要一会儿）`）；变体：`08-04-data-import-mode-dialog.png`（P1：`导入方式` 单选弹窗：三项、无默认选中、点一项即开始）、`08-04-data-import-progress.png`（P1：`已处理 N%` + 进度条）、`08-04-data-import-done.png`（P1：`导入完成（来源）：会话 N 个 · 消息 M 条` 等）、`08-04-data-import-failed.png`（P2/`[?]`：`导入失败：<原因>`）、`08-04-data-import-mode-dark.png`（P2）。
**入口**：数据管理 → 导入备份 → 系统文件选择器选文件。`[C]`
**流程**
1) 选文件后：流式复制到 cache（64KB 块、不读入内存），期间 `reading=true` → DataPage 显示无限进度条 + `读取中…（大文件需要一会儿）`。复制失败/空文件 → `导入失败：<原因>`（如 `读取文件失败`）；过程中无取消（只能等/退出应用？返回被吞）。`[C]`
2) 复制完成 → 打开 `ChoiceDialog`（Settings 的 `ImportMode`，**与引导不同**）：标题 `导入方式`；选项三项、`selected=null`（无默认选中）：`增量（只导入本机没有的对话）` / `覆盖同名（同名对话替换为本包内容）` / `同名新命名（两条都留，新的加「副本」后缀）`；**点一项立即开始导入并关闭弹窗**（没有“开始导入”按钮）；点外部/返回 → 关闭并删除临时文件、取消整次导入（不显示失败）。`[C]`
3) 导入中：`importProgress` 0..1 → `已处理 N%` + 确定进度条；**导入结果 message** 在完成后显示在页面下方（可能很长）：
   - 成功：`导入完成（<来源/文件名?>）：会话 N 个 · 消息 M 条`（`import_done`），可能追加：` · 已有 N 个`（重复会话跳过）、` · 归档共 N 个会话`（若预期数不同）、` · N 个未能导入：<明细>`、` · 无法核验归档索引，不能确认会话清单完整`。
   - 部分完成：`导入未完整完成（<来源>）：成功 N 个会话 · M 条消息，请查看导入报告`（`import_partial`）；明细可通过诊断页“导出最近一次导入报告”获取。
   - 失败：`导入失败：<原因>`（`error_import_failed` + `userMessage()`），如 `没有可导入的消息`、`归档缺少会话文件`、`会话文件过大`、`设备存储空间不足…`、`设备可用内存不足…`。
   - 其它结果：`已导入 DeepSeek 对话，共 N 条消息`？——那是分享导入的；备份导入见上。`[C]` 文案集合。
4) 完成后清空进度、进入可交互；若导入含当前会话/数据变更，聊天页会在 `onMessagesRestored` 后刷新回收站等。`[C]`
**iOS 注意**：导入大文件不能整包读入内存；`.fileImporter` 的 URL 是安全作用域，先拷贝到临时目录；导入方式必须“点选即开始”（不要先选再确认）；读取/导入/写库失败分别给出对应文案；结果可很长（含失败明细/标题），iOS 要允许页内换行显示；临时文件要 `defer` 清理；导入中的返回/关闭要禁用。`[V]` 弹窗/进度/结果视觉；`[?]` 失败/部分完成/大量失败明细的真实截图（需构造坏包/冲突包）。
**确认状态**：`[C]`；`[V]`；异常 `[?]`。

---

## S08-05 从 DeepSeek 分享链接导入

**截图**：`08-05-deepseek-share-link.png`（P1：标题 `从 DeepSeek 分享链接导入`；输入框占位 `https://chat.deepseek.com/share/…`；取消/保存）；变体：`08-05-deepseek-share-invalid.png`（P1：非官方链接 → 红字 `请输入 DeepSeek 官方分享链接`）、`08-05-deepseek-share-downloading.png`（P2：下载中进度 `已处理 N%`）、`08-05-deepseek-share-preview.png`（P1：`预览 DeepSeek 对话`：标题/消息数/附件不可恢复数/节选 + `导入对话`/取消）、`08-05-deepseek-share-importing.png`（P2）、`08-05-deepseek-share-done.png`（P1：`已导入 DeepSeek 对话，共 N 条消息`）、`08-05-deepseek-share-error.png`（P2：错误提示/结果，如 `此分享链接的对话已导入`、`此分享超过 1 GB，无法导入`、`DeepSeek 暂时拒绝访问或限制了请求。请稍后重试。`、`DeepSeek 请求失败（HTTP N）`、`无法识别 DeepSeek 返回的分享数据`、`此分享中没有可导入的文字消息`、`此 DeepSeek 分享暂不可用，请检查链接。`）。
**入口**：数据管理 → 从 DeepSeek 分享链接导入。`[C]`
**流程与行为**
1) `TextInputDialog`：标题 `从 DeepSeek 分享链接导入`；初始空；占位 `https://chat.deepseek.com/share/…`；校验 `DeepSeekShare.idFromLink(link) != null`，否则红字 `请输入 DeepSeek 官方分享链接`、不关窗；通过则关窗并开始下载到 cache 临时文件。`[C]`
2) 下载：`importProgress` 给百分比（DataPage 显示 `已处理 N%`；`reading` 未置位）；下载完成后 `repository.previewDeepSeekShare(staged, id, "DeepSeek 分享对话" 默认标题)` → 打开预览。
3) 预览：`AppConfirmDialog`：标题 `预览 DeepSeek 对话`；说明模板 `%1$s\n%2$d 条消息 · %3$d 个附件原件不可恢复\n\n%4$s`（标题、消息数、附件数、节选）；主按钮 `导入对话`（主题色；非危险）；取消（**注意 `AppConfirmDialog` 默认有取消**）。取消/外部：关闭、删除临时文件、清 `pendingShare`；不导入。`[C]`
4) 确认导入：关窗；进度 0→1（`已处理 N%`）；完成后 message `已导入 DeepSeek 对话，共 N 条消息`（`deepseek_share_done`）；临时文件 finally 删除。`[C]`
5) 错误：请求/解析/重复/上限等 → message/提示显示对应文案；重复导入时不会重复创建（`deepseek_share_duplicate`）。错误文案集合见 `strings.xml`（`deepseek_share_*`）。`[C]` 文案 / 实际显示位置 `[V]`（`[?]` 部分错误可能走全局 banner/toast）。
**iOS 注意**：下载需处理 HTTP 错误/重定向/超时/超大；预览要展示“附件不可恢复”的数量与节选；确认前不得写库；取消要清理临时文件；导入结果走页内 message；iOS 网络请求走 `URLSession`/Rust 解析（`DeepSeekSessionScanner`/`DeepSeekShareScanner`，见 `docs/DEEPSEEK-IMPORT.md` 与 `docs/IOS-PORT-PLAN.md` 阶段 5）。`[V]` 全部视觉；`[?]` 各类错误与重复导入。
**确认状态**：`[C]`；`[V]`；真实网络/错误 `[?]`。

---

## S08-06 删除所有历史对话

**截图**：`08-06-data-delete-all-confirm.png`（P1：标题 `删除全部历史对话？`；说明 `所有会话、消息与版本都会被清除，且无法恢复。建议先导出一份备份。`；`全部删除`（红）/取消）；变体：`08-06-data-delete-all-done.png`（P1：页内 `已删除全部历史对话`）。
**入口**：数据管理 → 重置 → `删除所有历史对话`。`[C]`
**行为**：`AppConfirmDialog(destructive=true)`；确认 → `repository.deleteAllConversations()`；成功 message `已删除全部历史对话`；失败 `删除失败：<原因>`；取消不变。此操作清除所有会话/消息/版本（非移入回收站、不可恢复）；预设/收藏/API 配置等是否保留？——`deleteAllConversations` 语义以仓库/Rust 为准，`[C]` 界面文案明确“所有会话、消息与版本”；建议不删除设置；`[?]` 收藏/附件/回收站是否受影响按实现，文档不作推断。`[C]`
**iOS 注意**：必须是不可恢复的强确认（红主按钮 + 文案提醒先备份）；执行后清理内存态与页面（聊天页回空态）；操作完成前禁用；iOS 建议同时提示当前无法撤销。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`；数据影响范围 `[?]` 以规则为准。

---

## S08-07 回收站：会话 tab（TRASH）

**截图**：`08-07-trash-conversations-empty.png`（P1：tab `会话` 选中；空态 `删除的会话会先放到这里，15 天后自动清理`）；变体：`08-07-trash-conversations-list.png`（P1：多会话行：标题、`删除于 <日期> · 还剩 N 天`、底部 `清空回收站` 动作；行内只有“更多”圆钮）、`08-07-trash-conversation-menu.png`（P1：行尾更多 → `恢复` / 分隔线 / `彻底删除`）、`08-07-trash-conversation-purge-confirm.png`（P1：`彻底删除` + `「标题」将被永久删除，无法恢复。` + 级联提示）、`08-07-trash-empty-all-confirm.png`（P1：`清空回收站` 确认）、`08-07-trash-dark.png`（P1）。
**入口**：数据管理 → 回收站；标题 `回收站`。布局：顶部 `SegmentedSwitch` 两 tab：`会话` / `消息`（紧凑模式；默认停在 `会话` 页 0；左右滑动可切页，`HorizontalPager`）。`[C]`
**会话 tab 布局（`TrashPage`）**
- 空：居中 `EmptyPlaceholder(Trash 图标, 删除的会话会先放到这里，15 天后自动清理)`（用的是 `trash_empty_hint`；`trash_empty`“回收站是空的”当前未用于此空态）。`[C]`
- 非空：标签 `已删除的会话（保留 15 天）`；卡片内每个会话一行 `RecycleBinRow`：
  - 左列：标题 `titleSmall` 单行省略（空=未命名会话）；预览 `bodySmall`、`processText`（收藏/最后消息预览；空=`无正文预览`）；详情 `labelSmall`、`placeholder`：`删除于 <格式化日期>`（`formatTrashDate`：当年 `MM-dd HH:mm`？跨年 `yyyy-MM-dd HH:mm`？`[C]` 函数待截图确认格式 `[V]`）。
  - **行内没有独立的“恢复”按钮**：右侧只有一个 46dp 的 `More` 圆钮（18dp 图标，`contentDescription=「标题」的操作`）→ 菜单两项：`恢复`（Check 图标）→ 立即恢复该会话（不等确认）；分隔线；`彻底删除`（Trash，danger）→ 确认框。`[C]`
  - 详情行：`删除于 <日期>`，有 `deletedAt` 时追加 ` · 还剩 N 天`（`trash_days_remaining` 复数；N 向上取整、最小 0）；**剩余 ≤2 天时详情文字用 `warning` 色**（`warning=true`）；无 `deletedAt` 显示 `—`。日期格式：当年 `MM-dd HH:mm`，跨年 `yyyy-MM-dd HH:mm`。`[C]`
- 底部（非空）：独立卡片内 `清空回收站` 动作行（Trash 图标、副标题 `永久删除回收站里的全部会话`、`destructive=true`），确认框：标题 `清空回收站`；说明 `回收站里的所有会话都会被永久删除，无法恢复。\n这些会话下已移入回收站的消息也会一并清除。`（`trash_empty_all_confirm` + `\n` + `trash_conversation_cascade`）；确认按钮 `清空回收站`。**注意：代码未传 `destructive=true` → 确认按钮是主题色而非红色**（与消息 tab 的红色不同，`[C]` 代码事实，`[?]` 是否算缺陷待产品确认）。`[C]`
- 单个彻底删除确认：标题 `彻底删除`；说明 `「%1$s」将被永久删除，无法恢复。\n这些会话下已移入回收站的消息也会一并清除。`；确认按钮 `彻底删除`（**同样未设 destructive → 主题色**）；取消。`[C]`
**状态/失败**：操作失败可能显示 `trash_message_failed`（`无法更新回收站`，红字/`[V]` 位置）；加载中/空/有数据；`onRestore`/`onPurge` 由仓库异步执行，结束后列表刷新。`[C]`
**iOS 注意**：回收站数据是会话 + 消息两类；会话页的恢复/彻底删除/清空都是即时操作（除确认）；15 天自动清理是后台规则；分页/自动清理后的过期项不保证立刻从界面消失（`[?]`）；列表项要同时容纳标题+预览+日期+恢复+更多，窄屏下恢复按钮与更多按钮的位置需截图确认。`[V]` 全部视觉与日期格式。
**确认状态**：`[C]`；`[V]`。

---

## S08-08 回收站：消息 tab

**截图**：`08-08-trash-messages-empty.png`（P1：`没有已删除的消息`）；变体：`08-08-trash-messages-list.png`（P1：按删除批次分组的行：标题、`共 N 条消息 · MM-dd HH:mm`、预览、更多）、`08-08-trash-message-menu.png`（P2：更多菜单 `恢复这次删除` / 分隔线 / `彻底删除`）、`08-08-trash-message-purge-confirm.png`（P1：`彻底删除` + `将彻底删除这次操作移入回收站的全部消息。此操作不可撤销。`，确认按钮为红色）、`08-08-trash-messages-clear.png`（P1：`清空已删除消息` 行）、`08-08-trash-messages-clear-confirm.png`（P1：`彻底删除回收站中列出的消息？此操作不可撤销。`）、`08-08-trash-messages-dark.png`（P2）。
**入口**：回收站 → 消息 tab（或左滑）。`[C]`
**布局/状态**
- 空：`EmptyPlaceholder(Trash, 没有已删除的消息)`（代码 `trash_messages_empty`）。
- 非空：标签 `消息`；卡片内行（`RecycleBinRow`）：
  - 标题=会话标题（空=未命名会话）；详情 `共 N 条消息 · <日期>`（`trash_message_versions` + ` · ` + `formatTrashDate`；**没有“删除于”前缀**）；预览=正文预览（空=`无正文预览`，最多 2 行）；行尾仅 `More` 圆钮 → 菜单 `恢复这次删除`（Check 图标；恢复该批删除操作移入回收站的全部消息，含版本）→ 分隔线 → `彻底删除`。`[C]`
  - 底部/末尾动作：`清空已删除消息`（危险动作行）→ 确认框 `彻底删除回收站中列出的消息？此操作不可撤销。`（`trash_messages_clear_confirm`；无级联附加？）；确认清空全部删除消息记录（永久）。
  - 单个彻底删除：确认标题 `彻底删除`；说明 `将彻底删除这次操作移入回收站的全部消息。此操作不可撤销。`；确认按钮 `彻底删除`（**`destructive=true` → 红色**；清空全部时同为红色）；取消。`[C]`
- 失败：`无法更新回收站`（红字）。
- 恢复后：若恢复涉及当前聊天，会通过 `onMessagesRestored` 刷新聊天页消息；列表行移除。`[C]`
**iOS 注意**：消息回收站以“一次删除操作/批次”为单位（一次多选删除/单条删除产生的条目），不是按单条消息逐行；`恢复这次删除` 与 `彻底删除` 的粒度都是整个批次；会话标题空时回退 `未命名会话`；日期格式与详情分隔符 ` · `。`[V]` 全部视觉；`[?]` 失败态。
**确认状态**：`[C]`；`[V]`。

---

## S08-09 用量与余额页（USAGE）

**截图**：`08-09-usage-official.png`（主：官方端点、余额已加载、全部会话消耗、近 30 天图表）；变体：`08-09-usage-nonofficial.png`（P1：非官方端点：无余额卡；标题/入口名 `用量统计`；无估算费用行）、`08-09-usage-balance-loading.png`（P2：余额显示 `…` + 刷新/外链）、`08-09-usage-balance-failed.png`（P2：`查询失败`）、`08-09-usage-balance-nokey.png`（P1：`未配置 API Key`）、`08-09-usage-daily-empty.png`（P2：`近 30 天暂无服务端上报的用量。`）、`08-09-usage-dark.png`（P1）。
**入口**：ROOT → 账户余额（官方端点）/ 用量统计（非官方端点）；标题：官方 `用量与余额`，非官方 `用量统计`（手机顶栏；浮层顶栏/左栏用 `账户余额` / `用量统计`）。`[C]`
**布局**（`UsagePage`；左右 16dp）
1) 仅官方端点显示：标签 `DeepSeek 账户余额`；卡片（左右 16dp、上下 12dp）：一行：大号金额/状态（`headlineSmall`、`onSurface`，弹性）：加载中 `…`；成功 `¥12.34`（符号映射同首页）；`未配置 API Key`；`仅官方端点支持`（不会在官方分支出现，`[C]` 状态映射）；`查询失败`；右侧两个 36dp 圆钮：`Refresh`（`contentDescription=刷新余额`；点击重新查询）与 `ExternalLink`（`contentDescription=打开 DeepSeek 充值页面`；打开 `https://platform.deepseek.com/usage`）。`[C]`
2) 标签 `全部会话消耗`；卡片（内边距 16dp/12dp，行距 6dp；`UsageStatRow`：左标签 `labelMedium`、`placeholder`；右值 `labelMedium`、`onSurface`）：
   - `请求次数` → `N 次`
   - `输入` → `N tokens`
   - `输出` → `N tokens`
   - `其中缓存命中` → 仅当 `cacheHitTokens>0`
   - 仅官方：`估算费用` → `Pricing.format(cost)`（按 DeepSeek 官方定价估算）
   - 仅官方：说明 `来自服务端回报的 usage；价格按 DeepSeek 官方定价估算，仅供参考。`（`labelSmall`、`placeholder`）
3) 标签 `近 30 天 · 每日 Token`（仅当 `daily != null`，即加载成功）：卡片内 `DailyUsageChart(firstDay, rows)`：图表/柱状；空数据文案 `近 30 天暂无服务端上报的用量。`；无数据/数据点提示格式 `MM-dd · N tokens`（`stats_usage_daily_value`）。`[C]` 文案 / `[V]` 图表样式（`DailyUsageChart.kt`）。
4) 本地读取失败（`loadTotals` 异常）：全部为 0 并静默（无错误 UI？`UsageTotalsUi(failed=true)`；`[V]` 是否显示失败）。`[C]`
**行为**：进入即查余额与统计；刷新按钮重新拉取余额（并重算今日/全部？`refreshTick` 同时触发 daily/totals）；外链打开浏览器；无 Key 不请求余额（显示状态）；非官方端点不显示余额分组、不显示费用/说明；余额查询失败不弹窗。`[C]`
**iOS 注意**：余额查询只在官方 DeepSeek 端点 + 有 Key；iOS 跳转充值页用 `SFSafariViewController`/`openURL`；费用估算走 Rust `pricingCost`，不要在 Swift 重算价格；近 30 天图表可先用简单柱状/列表，保留空态文案与数据点格式；整页在手机/双栏右栏都只是内容（无自己的顶栏）。`[V]` 图表视觉、长金额/大数字、英文。
**确认状态**：`[C]`；`[V]`；网络失败 `[?]`。

---

## S08-10 诊断日志页（DIAGNOSTICS）

**截图**：`08-10-diagnostics-page.png`（主：有日志：导出日志动作行 + 计数；清空；备份诊断（导出最近一次导入报告）；最近日志多行）；变体：`08-10-diagnostics-empty.png`（P1：暂无日志时的空态文案）、`08-10-diagnostics-export-menu.png`（P1：`复制全部` / `导出日志` / `导出到文件`）、`08-10-diagnostics-copied.png`（P2：`已复制诊断信息` toast）、`08-10-diagnostics-exporting.png`（P2：进度条 + 导出报告消息）、`08-10-diagnostics-dark.png`（P1）。
**入口**：关于 → 诊断（`about_diagnostics_group`）；标题 `诊断`。`[C]`
**布局**（`DiagnosticsPage`；左右 16dp）
- 标签 `诊断`；卡片：动作行 `导出日志`（副标题 `N 条记录`，`diagnostics_count`；点击弹菜单）→ 菜单三项：`复制全部`（Copy；复制完整诊断文本并 toast `已复制诊断信息`）/ `导出日志`（Share；系统分享纯文本，主题 `SimpleChat diagnostics`）/ `导出到文件`（Download；系统保存 `.txt`，文件名 `SimpleChat-diagnostics-yyyyMMdd-HHmmss.txt`）；分隔线；动作行 `清空`（无副标题；**无确认**，直接清空内存日志 + 崩溃日志并刷新列表）。`[C]`
- 标签 `备份诊断`；卡片：动作行 `导出最近一次导入报告`（副标题 `查看各会话的导入状态与失败原因`；`enabled=!exportBusy`）；导出准备/保存中显示全宽进度条（`exportBusy`）+ 结果/提示文字（`exportMessage`，`bodySmall`、`processText`，左右 16dp 上下 12dp）——包含“已导出到所选位置”或 `暂无导入报告，请先执行一次导入` 等。`[C]`
- 标签 `最近日志`：空 → `暂无日志。复现问题后再回来看看。`（`labelMedium`、`placeholder`，左右 16dp 上下 12dp）；非空 → 最新在前（`takeLast(300).asReversed()`），每条 `labelSmall`+等宽字体、`processText`、左右 16dp、上下 2dp（不换行截断策略 `[V]`；长行可能折行）。完整内容（最多 2000 条）仅用于复制/导出，页面只展示最近 300 条。`[C]`
**iOS 注意**：日志导出/复制/保存三出口；清空无确认但仅清内存缓冲（应用退出即清；崩溃日志单独清）；导入报告导出复用设置导出流程与顶栏返回保护；iOS 的“导出日志”分享 `UIActivityViewController`；“导出到文件”用 `.fileExporter`；日志使用等宽字体且最新在上。`[V]` 视觉、长行/长日志滚动性能。
**确认状态**：`[C]`；`[V]`。

---

## S08-11 导出/导入报告（跨页）

- 入口：诊断页 → 导出最近一次导入报告（`onStartReportExport`）；产出 `.json`（`CreateDocument application/json`）经系统保存器；准备/保存中进度条与结果消息显示在诊断页（`exportBusy`/`exportMessage`）。
- 失败/无报告文案：`暂无导入报告，请先执行一次导入`、`导出失败：<原因>`、`详细对账文件未能保存…`（见 `import_report_missing/not_saved` 等）。
- 用途：导入部分完成/失败后，用户可导出报告对账（每个会话的导入状态与失败原因）。`[C]` 入口/流程；格式见 `docs/IMPORT-CONFLICT.md`。

---

## S08-12 云同步页（SYNC）——当前不可达

**状态**：`FeatureFlags.CloudSyncEnabled = false` → 数据页不显示“云同步”分组，设置根页/侧栏也没有 SYNC 入口；**默认构建无法进入此页，不应为它拍验收截图**。以下为代码中保留的页面与对话框，供后续版本打开 flag 时参考（或供 iOS 决定是否在首版实现）。`[C]`（`FeatureFlags.kt`）
**页面（`SyncPage.kt`）**，标题 `云同步`：
- 标签 `账号`；卡片 4 行：`服务器地址`（Globe；值=已存地址或 `未设置`；输入对话框占位 `https://dav.jianguoyun.com/dav/`）；`账号`（值）；`应用密码`（值 `已保存` / `未设置`；输入为**密码但不清空回显**，空值不保存；输入对话框占位 `留空保持当前密码`）；`同步目录`（Folder；值=目录，输入占位 `SimpleChat`）。`[C]`
- 标签 `同步`；卡片：动作行 `立即同步`/`同步中…`（`running` 时文案变 `正在同步…` 且禁用；`hint` 为状态：`从未同步` / `上次同步：<时间>` / `同步中 N%` / `同步后结果：上传 N · 下载 N · 删除 N · 冲突 N`（可能追加 ` · N 项失败`）/ 失败文案）；`enabled = configured && !running`（需服务器/账号/密码齐全）。`[C]`
- 标签 `危险操作`；卡片：动作行 `退出同步`（副标题 `只清除本机的同步账号与同步状态，聊天记录不会删除。`；运行中禁用）→ 确认框 `退出同步` / 同副标题 / `退出`（红）/取消。`[C]`
- 失败状态：页尾红字失败原因（`sync_err_*`：鉴权/网络/冲突/配额/HTTPS 要求/非 WebDAV/解析/证书/过大/繁忙等）；不泄露密码/令牌。`[C]`
- 输入错误/保存失败（`无法安全保存同步密码`）显示于页内（`[V]`）。
**iOS 注意**：若实现：WebDAV 传输走 `URLSession` + Rust `dav*`/`syncPlan`；同步密码进 Keychain；不提供“删除云端数据”；首版是否实现与 flag 由产品决定（Android 当前明示“beta 隐藏”）。`[V]` 不适用（不可达）；`[?]` 开启 flag 后的视觉与网络结果。
**确认状态**：代码 `[C]`；当前构建不可达；截图清单标为 N/A。

---

## 模块 08 待截图确认清单

- `[V]` 数据页：全部动作行与分组、无进度默认态、深色/英文/平板；各动作在忙碌时的禁用视觉。
- `[V]` 导出菜单（300dp 宽）、准备/保存进度文案、成功/失败/校验失败消息；用户取消保存器的界面（应无失败提示）。
- `[V]` 导入：读取中、导入方式对话框（**无默认选中、点选即开始**）、`已处理 N%`、完成/部分完成/失败长消息；`[?]` 坏包、冲突、部分失败（需构造 fixture）。
- `[V]` DeepSeek 分享：链接输入/校验错误、下载进度、预览（标题/消息数/附件数/节选）、导入结果；`[?]` HTTP/拒绝/重复/1GB/无文字等错误。
- `[V]` 清空历史确认与完成消息；确认范围文案。
- `[V]` 回收站：两 tab、空态、行布局（标题/预览/日期/恢复/更多）、行菜单、单个/清空确认（含级联提示）、日期格式与失败提示；切换 tab 的动效/滑动。
- `[V]` 用量：官方/非官方两种标题与内容、余额四态、刷新/外链、全部会话消耗（缓存/费用显示条件）、近 30 天图表（有/无数据）、大数字/英文；`[?]` 网络失败的静默行为是否可接受。
- `[V]` 诊断：导出菜单三项、复制 toast、导出到文件/分享、清空（无确认）、导出报告行、日志空态/多行（长行折行、最近 300 条）、进度/结果消息。
- `SYNC`：当前不可达，**不拍**；如产品决定打开 flag，另按 S08-12 补拍并更新清单。
- 以上导出/导入格式与冲突结果以 `docs/EXPORT-FORMATS.md`、`docs/IMPORT-CONFLICT.md`、`docs/OWN-BACKUP.md`、`docs/CHATBOX-BACKUP.md`、`docs/DEEPSEEK-IMPORT.md` 为准，截图不替代格式对拍。
