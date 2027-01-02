# 04 输入栏、输入面板与语音（模块 02，截图前缀 `02-`）

> 源码：`ChatScreen.kt`（组合、提交、图片模式、语音）、`InputBar.kt`、`InputBarParts1.kt`、`PromptComposer.kt`、`ComposerPolicy.kt`、`InputPanels.kt`、`InputPanelsParts1–4.kt`、`GptToolPanel.kt`、`VoiceComposer.kt`、`VoiceInput.kt`、`Attachments*.kt`、`ImageAspectRatios.kt`、`ComposerEdit*.kt`、`ComposerUiController.kt`。
> 先读：`docs/COMPOSER.md`（两风格与加号面板的由来）、`docs/API-CONFIG-FLOW.md`（API 入口）、`docs/CONTEXT-STATS.md`（统计口径）、`docs/PREESETS-COMPACTION.md`（压缩/预设）。本文件只描述界面与交互。

## 0. 输入区总装（自下而上）

```
聊天消息视口（03）
  ├─ ChatBanners（03/S01-13，位于输入栏上方）
  └─ Column（imePadding + navigationBarsPadding）
       ├─ InputBar（输入卡片：编辑标题行 / 待发附件 / 文本或语音 UI / 工具按钮行）
       ├─ ComposerToolPanel（紧贴输入栏下方展开的面板；经典/简洁两种外壳）
       └─ Spacer(8dp)
```

- 面板与输入栏是两块独立浮层：面板展开时输入栏阴影淡出、面板顶边离输入栏 10dp；面板有投影与 24dp 圆角，输入栏 28dp 圆角。`[C]`
- 点击消息区空白、顶栏、键盘收起等会关闭面板（透明遮罩吃掉这一击，防止顺手点到消息）；聚焦文本框也会关面板；点 ⊕（经典/简洁）切换/展开面板；切换内页不关闭外壳；点面板外或返回键关闭。`[C]`
- 面板打开时输入区 `panelExpanded=true`，输入栏投影淡出；面板顶部有展开/收起动画（300ms 展开、220ms 收起），切页淡出 120ms + 延迟 60ms 淡入 200ms + 260ms 尺寸过渡。`[C]`
- 待发附件预览在输入卡片内部、文本框**上方**（`PendingAttachmentsRow`），不占输入栏外空间。`[C]`
- 正在流式时：可继续编辑输入并排队发送？——发送键变停止；输入栏仍可输入（`[C]` 允许输入，发送会被停止按钮替代；停止后再发）。`[V]` 交互细节。

### 输入栏两种风格总表（`InputStylePreset` / `ComposerStyle`，设置 → 外观 → 输入框风格）

| 维度 | 经典（`SIMPLE`，默认） | 简洁（`CHATGPT`，中文“简洁”） |
|---|---|---|
| 持久化 id | `SIMPLE` | `CHATGPT` |
| 设置页名称 | `经典`（`input_style_simple`） | `简洁`（`input_style_chatgpt`） |
| 卡片内边距（inset / vertical） | 12dp / 12dp | 8dp / 4dp；有内容时 inset 动画到 10dp |
| 编辑区高度 | min 26dp，max 160dp（6 行后收缩在 6 行） | min 26dp，max 168dp |
| 工具行高 | 32dp | 44dp（加号热区 44dp）；发送圆钮 36dp |
| 工具行与编辑区间距 | 12dp | 6dp |
| 布局 | 文本行在上，工具行固定在下 | **空态单行**：[+] [占位/编辑区] [发送] 同一行；**有内容/附件/标题**：编辑区上移，[+] 与发送落到底行；编辑区与发送行弹性过渡（弹簧 540/阻尼 1） |
| 工具行内容（左→右） | ⚙（对话设置）、✦▾（思考档位）、◔ N（上下文）、弹性空白、⊕（附件）、发送/停止 | +（添加与工具）、弹性空白、发送/停止；其它入口都在加号面板里 |
| 工具行内容（编辑已发送用户消息） | 左 ✦▾；弹性空白；“✓ 仅保存”胶囊；发送箭头（修改并发送）。**不显示** ⚙、◔、⊕（`EditToolbar=[Spacer]`） | 同一套（简洁也如此）：[+] 隐藏，左侧 ✦▾，右侧仅保存 + 发送箭头 |
| 工具行内容（图片模式） | **图片模式强制用经典布局**（代码 `if (imageMode) InputStylePreset.SIMPLE`，因此 `gpt=false`）：编辑区在上；底行 = 图片模型胶囊 + 画幅胶囊 + ⊕（选参考图）+ 发送（停止）。空心 +/✕ 图标为经典 `CirclePlus` 样式；⊕ 只在参考图 <3 时可用 | 同左（图片模式忽略“简洁”设置） |
| 加号面板根页 | 直接是 3–4 个动作瓦片（拍照/相册/文件/[生成图片]） | 瓦片 + 三项列表（对话设置/思考与模型/上下文信息），见 S02-09 |
| 占位文案 | `发消息`；开启长按说话且可录音时 `发消息或按住说话` | 同（未按住时）；图片模式 `画面描述` |
| 展开按钮 | 当（已展开）或（有文本且视觉行数 ≥4）且非录音时，编辑区右上角 28dp 圆钮；展开后输入框接近全屏（保留状态栏/工具行空间） | 同规则；图标为对角展开/收起箭头；展开按钮 28dp、背景 `card` 80% alpha |
| 长按说话热区 | 当语音可用、编辑框为空、未展开、未聚焦时，整块编辑区可长按录音；单击则聚焦输入 | 同 |
| 语音/编辑态样式 | 两者共用（录音时卡片变主题色/危险色） | 同 |

> ⚠️ 截图设计：两种风格都要拍「空」「有字」「流式」「面板展开」「编辑态」；简洁还要拍「加号根页」与三个子页，经典拍三页 + 附件页。`[C]` 两风格的完整逻辑以 `PromptComposer.kt` / `InputBar.kt` 为准。

---

## S02-01 经典输入栏（SIMPLE）各状态

**截图**：`02-01-composer-classic-empty.png`（主：空、未聚焦、占位“发消息”）；变体：`02-01-composer-classic-typing.png`（有文本、发送激活、>4 行后出现展开钮，P1）、`02-01-composer-classic-pending.png`（P1：待发附件预览在文本上方、移除徽标；无字也可发送）、`02-01-composer-classic-expanded.png`（P1 点击展开：接近全屏 + 收起钮）、`02-01-composer-classic-streaming.png`（P1 停止键）、`02-01-composer-classic-hold-hint.png`（P2 长按说话开启时空态占位“发消息或按住说话”）。
**入口**：聊天页底部，默认风格。`[C]`
**布局**：外部左右 16dp；卡片全宽、28dp 圆角、`card`/玻璃底、浮动阴影、1dp `outline`×0.6 描边；内边距 12dp。内容：编辑区（`BasicTextField`，最小 26dp、最多 160dp，6 行后滚动；`bodyLarge`、`onSurface`；无字占位 `发消息`，颜色 `placeholder`；光标主题色）→ 间距 12dp → 工具行（高 32dp，间距 8dp）：
- 左：`SettingsToolbarButton`（32dp 圆，⚙ 18dp，描边常驻；面板开时 `capsuleSelected` 底 + 主题色描边/图标，否则 `onSurface`）→ `ThinkingToggle`（高 32dp、胶囊、左右 9dp；`Sparkles` 17dp + `ChevronDown` 14dp；开启思考=主题色图标/描边/`capsuleSelected` 底；关闭=`onSurface` 图标 + `outline` 描边；面板展开时箭头旋转 180°；无文本）→ `ContextMeterPill`（高 32dp 胶囊、左右 9dp；15dp 进度环 + `labelMedium` 已用 token 如 `12k`；环色：<warning 主题色、≥warning `warning`、≥danger `danger`；数字：贴近阈值/超限时跟环色，否则 `onSurface`；面板展开=主题色+`capsuleSelected`；若存在压缩摘要，数字后加 5dp 主题色圆点）→ 弹性空白 → `AttachToolbarButton`（32dp 圆形热区，24dp `CirclePlus` 图标；面板展开旋转 45° 变 ✕；描边热区不显示描边）→ `SendButton`（32dp 圆；空闲禁用=`fieldBackground` 底 + `placeholder` 箭头；可发送=主题色底 + 白色 19dp 上箭头；流式=主题色底 + 白色 16dp 停止方块；`contentDescription` 依序为发送/停止生成/生成图片/修改并发送，`imageMode` 时为“生成图片”）。
**状态与规则**
- 发送可用：`generating=false` 且（文本非空（trim 后）或 已挂附件数>0）；图片模式 `sendAllowed` 需可提交图片配置。禁用态按钮变浅灰（`fieldBackground` 底 + `placeholder` 图标）。`[C]`
- 思考/上下文胶囊的“开/激活”和“面板展开”是两种独立状态（例如面板开着但思考关闭，仍显示展开高亮）。`[C]`
- 面板展开时点输入框聚焦会关闭面板；点透明遮罩关闭面板；点 ⊕ 或 ⚙/✦/◔ 切换/打开对应页；再点同一入口/点 ⊕（旋转回 0°）收起面板。`[C]`
- 展开（全屏编辑）：`展开输入框` 圆钮（28dp/16dp 图标，背景 `card` 80% alpha、`onSurface` 72%）浮在编辑区右上角；展开高度=可用高度 − 20dp − 状态栏 − 24dp，至少为当前文本高度；占位与文字随之伸展；展开时若正在录音？不显示。`[C]`
- 有文本后按键盘发送（IME action）在代码中无显式 `KeyboardActions`；软键盘回车默认换行（多行）。`[C]`——iOS 建议 `TextEditor`/多行 `TextField`，回车换行，发送靠按钮。`[?]` 需截图/真机确认 Android 键盘 action 外观。
- 待发附件行（`PendingAttachmentsRow`）：缩略图（图片）或文件胶囊（文件名+字数/“已上传到文件 API”）；右上角移除徽标（`Close`，`attach_remove`）；点击图片 → 查看（可裁剪）；编辑态可挂附件。`[V]` 缩略图尺寸/横向滚动。
**iOS 注意**：用多行 `TextField(axis: .vertical)` 或 `TextEditor` + 自定义占位；保持“空态高度=行高 + 内边距”（约 52dp 卡片），随内容增高到上限；对 4 行阈值触发展开钮。工具行 32pt 圆形按钮需各自 44pt 热区（视觉 32、hit 44）。回车与中文输入法组合输入要用 `UITextView` 的 marked text 防抖。`[V]` 全部视觉。
**确认状态**：规则/文案/图标/尺寸 `[C]`；实际高度、字体、玻璃、阴影、深色 `[V]`。

---

## S02-02 简洁输入栏（CHATGPT / 简洁）各状态

**截图**：`02-02-composer-concise-empty.png`（主：单行 [+ 发消息 ↑禁用]）；变体：`02-02-composer-concise-typing.png`（P1：有字 → 文本上移、+ 与 ↑ 落底行；发送激活）、`02-02-composer-concise-pending.png`（P1：附件预览在上、+ 在底）、`02-02-composer-concise-expanded.png`（P1 展开）、`02-02-composer-concise-streaming.png`（P1 停止）、`02-02-composer-concise-plus-open.png`（P1：面板展开时 + 旋转 45° 成 ✕）。
**入口**：外观 → 输入框风格 → 简洁。`[C]`
**布局**：外框同为 28dp 圆角、左右 16dp、阴影/描边/玻璃；内边距 8dp×4dp（有内容内容时横向 10dp）。空态单行：[+（44dp 圆形热区，24dp `Plus` 图标）] [编辑区（占位“发消息”，居中于工具行高度）] [发送（36dp 圆，上箭头 19dp；禁用灰）]。有内容（文本非空/展开/附件/编辑标题）时：编辑区升到上方（上有附件/标题），底行左侧 [+]、右侧发送；+ 以弹簧与卡片圆角同圆心位移（空态 −4dp,0；有内容 −2dp,−2dp，按卡片高度实测）。`[C]`
**状态**
- + 点击：`chatgpt` 风格下，关闭时打开加号面板（根页见 S02-09）；已开时关闭。图片模式：+ 选择参考图（上限 3 张，达上限隐藏/禁用 `canAttach=false`），不弹面板。`[C]`
- 流式：发送键变停止（36dp，16dp 方块）；文本可继续编辑；面板与 + 仍可用（面板打开时点消息区/输入框关闭）。`[C]`
- 简洁的工具条没有 ⚙/✦/◔ 图标；这三项分别对应加号面板列表项“对话设置/思考与模型/上下文信息”。`[C]`
- 空态下长按整块编辑区说话（若开启）；单击聚焦输入。`[C]`
**iOS 注意**：空态单行 → 有内容双行的收合过渡是这一风格的核心识别点，建议用 `matchedGeometryEffect` 或自定义布局 + 弹簧动画（≈0.35s，阻尼 1、stiffness 540 对应 SwiftUI `.spring(response: 0.35, dampingFraction: 1.0)`），纯 `VStack` 切换会显得断裂。发送圆钮 36pt、+ 44pt 热区；+ 旋转 45°。`[V]` 全部。
**确认状态**：`[C]`；`[V]`。

---

## S02-03 编辑已发送的用户消息（输入栏态）

**截图**：`02-03-composer-editing-user.png`（主：标题行“修改输入”+ 取消圆钮；底部左侧 ✦▾；右侧“仅保存”胶囊 + 发送箭头）；变体：`02-03-composer-editing-user-with-attachments.png`（P2 带附件预览）、`02-03-composer-editing-user-dark.png`（P1）。
**入口**：点用户气泡；或长按用户气泡菜单 →「编辑」。`[C]`
**布局/状态**
- 进入编辑：编辑框自动填充该消息文本（光标落末尾），自动聚焦并弹键盘；待发附件为该消息附件（可增删，附件入口仍可用；经典风格 ⊕ 可见）；顶部标题行 `修改输入`（`labelMedium`、`placeholder`）+ 右侧 26dp 圆钮（`Close`，14dp，`processText`，`contentDescription=取消编辑`）；标题行下 6dp 再是编辑区。`[C]`
  - Round 39 光学基线：标题与正文同一左列（经典标题从内容左 12dp 右移 4dp 对齐正文 15.4dp 墨迹；简洁从 8dp 内容列右移 8dp 对齐正文 16dp 缩进）；关闭键不跟正文缩进，右墨迹距卡片边约 17dp；经典标题/关闭键上方由 12dp 收到 7dp（抵消 26dp 圆钮内图标/字体行盒下沉），简洁去掉编辑态额外的 10dp 顶部间隙、保留 4dp 内容顶距；无灰底标题带。`[C]`
- 工具行（两种风格相同）：左 `✦▾` 思考档位（`enabled = 思考/搜索任一开启`；仍可开面板，但面板里是当前设置与模型列表）；弹性空白；`✓ 仅保存` 胶囊（白/描边胶囊，高 32dp 左右，`Check` 14–16dp + `msg_edit_save_only`；点击保存修改、不触发新回复）；右侧 `SendButton`（上箭头；点击=“修改并发送”→ 保存并触发重发）。`contentDescription=修改并发送`。`[C]`
- **不显示** ⚙ 对话设置、◔ 上下文、⊕ 附件（两种风格都是：`EditToolbar = [Spacer]`，`Attach` 不在编辑工具行里；源码注释“编辑时也能挂/换附件”与当前渲染条件不一致，以代码为准）。但该消息原有附件会显示在输入卡片上方的待发附件预览行，可**移除**（不可新增）。`[C]`；`[V]` 待截图确认附件预览与移除行为。
- 取消：标题行 `✕`、返回键（`cancelEdit()`），或切换会话放弃编辑；进入编辑前的普通草稿被保存（`previousDraft`），取消后恢复原草稿。`[C]`
- 再次点同一条消息的“编辑”：输入栏轻跳（上 6dp → 回 0，90ms + 170ms）提示已在该条编辑中。`[C]`
- 保存并发送：`UserMessageEditAction.SEND_AND_REPLY`；仅保存：`SAVE`（不重发）。保存后清草稿、收键盘、退出编辑；附件随消息更新。`[C]`
**iOS 注意**：编辑是“输入栏就地编辑”，不是弹窗；顶部小标题行 + 底部动作组合要一起做。进入/退出编辑保存原草稿；发送按钮图标相同但语义不同（必须读取 `contentDescription`/无障碍标签）。`[V]` 有附件时布局、⊕ 是否显示 `[?]`。
**确认状态**：`[C]`；个别控件可见性 `[?]`。

---

## S02-04 图片生成模式（输入栏态）

**截图**：`02-04-composer-image-empty.png`（主：标题“生成图片”+ 取消；模型胶囊 + 画幅胶囊；占位“画面描述”；发送禁用）；变体：`02-04-composer-image-filled.png`（P1：提示词 + 参考图缩略图 + 发送激活）、`02-04-composer-image-dark.png`（P1）；（模型/画幅面板的截图见 S02-13/S02-14，不另列文件名）。
**入口**：经典/简洁 ⊕ 面板 →「生成图片」瓦片（仅当 `canShowImageGenerationInAttachPanel(showImageEntry, editingUserMessage)`：已配置独立生图或原生响应生图、路由准入允许、且不在编辑已发送消息时）；面板关闭并切到图片模式，文本输入栏内容可继承（若图片提示空且原输入非空，则复制过去）。`[C]`
**布局/状态**
- 顶部标题行：`生成图片`（`labelMedium`、`placeholder`）+ 右侧 26dp 取消圆钮（`Close`，`contentDescription=退出生图模式`）。`[C]`
- 输入卡片内（从上到下；**图片模式强制经典布局**，即使设置为“简洁”）：参考图预览行（最多 3 张，移除徽标；⊕ 在参考图 <3 时选择参考图；达到 3 张 `canAttach=false`，⊕ 不显示）→ 编辑区（占位 `画面描述` `image_prompt_label`，`bodyLarge`）→ 工具行：`图片模型` 胶囊（显示当前模型显示名，或 `选择模型`；尾部下箭头；面板开时高亮）→ `画幅` 胶囊（显示画幅如 `16:9`，或 `画幅`；空值/`默认`；尾部下箭头；无比例时禁用）→ 弹性空白 → ⊕ 参考图选择（32dp 圆形 `CirclePlus`，`contentDescription=添加图片或文件`）→ 发送（32dp 圆；`imageMode`，`contentDescription=生成图片`；流式时为停止）。`[C]`
- 生图期间：`vm.isStreaming`？生图在图片模式有独立状态；输入栏发送键在流式时切停止（`input_stop`），生成完成后消息出现在会话（生图消息见 03/S01-09）。`[C]` 结构。
- 发送可用（`sendAllowed`）：模型存在 +（独立生图启用 或 原生路由有 key）+ 路由准入允许；且 primary 还需文本非空或附件>0。**边界**：仅添加参考图、提示词为空时按钮可能呈可点（有附件）但提交被 `prompt.isBlank()` 拦截 —— 代码事实，`[?]` 用截图/交互确认是否算缺陷。`[C]` 条件 / `[?]` 表现。
- 模型/画幅面板：点胶囊在当前输入面板位置展开（S02-13/14），选中后关闭面板；切换模型会重算可用画幅；当前选中画幅不在新列表时回落为默认（空 → 显示 `画幅`）。`[C]`
- 取消：标题行 ✕ 或返回 → 退出图片模式（保留/清空图片模式的文本草稿按每会话独立；`imagePromptByConversation` 在主输入清空时清理）。`[C]`
**iOS 注意**：图片模式是同一输入栏的“模式”，不要做成新页面；参考图最多 3 张 + PhotosPicker；模型/画幅用面板而非 ActionSheet（贴近 Android）。发送按钮在生图时禁用条件较多，建议与 Android 对齐并在 iOS 上修掉“空提示词 + 参考图可点”的边界（标注 `[?]`）。`[V]` 全部视觉。
**确认状态**：条件/文案 `[C]`；边界与视觉 `[?]`/`[V]`。

---

## S02-05 展开输入框（全屏编辑）

**截图**：`02-05-composer-expanded.png`（P1：点击展开钮后输入框扩到近全屏，右上角收起钮；工具行仍在底部）；变体：`02-05-composer-expanded-concise.png`（P1 简洁风格展开）、`02-05-composer-expanded-longtext.png`（P2 长文本滚动）。
**入口**：编辑区≥4 个视觉行或已展开时右上角出现 28dp 展开钮（`ExpandComposer`）；点击切换；展开状态下按钮变 `CollapseComposer`；`contentDescription=展开输入框/收起输入框`。`[C]`
**布局/行为**
- 卡片高度扩展到可用高度（窗口高度 − 状态栏 − 24dp 左右），编辑区占据；附件预览/编辑标题仍在顶部；工具行保持在底部；收起按钮在编辑区右上角、不抢焦点。`[C]`
- 展开时若开启长按说话，热区失效（`offerRecord=false`）；展开钮仅在有文本或已展开时出现；录音中不出现。`[C]`
- 展开/收起为动画过渡；输入框聚焦时点展开不自动收键盘（`BasicTextField` 不夺焦）。`[C]`
- 返回键在展开时是否先收起？代码未见专门处理；`[?]` 待真机确认（iOS 建议返回先收起输入框）。
**iOS 注意**：用 `TextEditor` 高度约束 + `focused` 保持；展开时保证顶部/底部按钮不被键盘/状态栏遮挡；收键盘时回到普通高度。`[V]` 全部。
**确认状态**：`[C]`；`[V]`；返回行为 `[?]`。

---

## S02-06 语音输入（长按说话 / 点按模式）

**截图**：`02-06-voice-listening.png`（主：按住说话进行中，卡片主题色，白色声波/文案）；变体：`02-06-voice-cancelling.png`（P1：上滑取消中，卡片 `danger`，“松手取消”）、`02-06-voice-processing.png`（P1：“正在转写…”）、`02-06-voice-tap-listening.png`（P2 点按模式：“点击发送语音识别结果”）、`02-06-voice-tap-start.png`（P2：空态/点按入口“开始语音输入”）、`02-06-voice-tap-send.png`（P2 识别结果待发送）、`02-06-voice-permission-error.png`（P2：无麦克风权限的 Banner）。
**入口**：设置 → 语音与朗读 → 长按输入框说话开启；且语音可用（非流式、非编辑已发消息、有识别服务：DeepSeek 官方 ASR 配置或系统识别）、编辑框为空、未展开、未聚焦。`[C]`
**布局与状态**（`VoiceComposer.kt`、`VoiceInput.kt`）
- 触发：长按编辑区；开始录音成功 → 触觉反馈（LongPress 档）、关闭键盘与面板（若开着）、输入卡片底色切到**主题色**（140ms 渐入），所有普通文本/工具内容淡出（`composerReveal` 0），中心显示语音 UI；取消中（手指上滑超过阈值且仍在按住）底色切到 **`danger`**；松手时根据是否处于取消区决定发送或取消。`[C]`
- 语音 UI（`VoiceComposer`）：居中内容；文案（`titleSmall` 左右、白色）随状态：录音中 `语音识别中，松手发送`；取消中 `松手取消`；转写中 `正在转写…`；点按模式 `开始语音输入` / `点击发送语音识别结果`；另有提示 `上滑取消`（仅在按住且非取消、非点按模式时显示，白色 86% alpha）；下方/旁边有声波线（白色 95% alpha，转写中 54%，音频电平驱动）等图形；`[V]` 具体波形。`[C]` 文案/状态。
- 点按模式：点输入区开始（`voiceTapMode`），再次点卡片（`onVoiceTap`）发送识别结果；识别结果写入输入框，不自动发送？——`VoiceInput` 的 `onResult` 把识别文本写入 `inputState`（ChatScreen 中 `voice.start` 的 `onResult` 设置 `inputState` 文本），由用户再发送；点按模式时显示“点击发送语音识别结果”。`[C]` 结构 / `[V]` 交互。
- 权限被拒：`BannerBar` 显示 `未授予麦克风权限，语音输入不可用`（`voice_permission_denied`，`speechError` 槽→“关闭提示”）；撤销权限/设备无识别服务：`当前设备没有可用的语音识别服务` 等；识别失败：无听清/录音出错/需要网络/服务忙/服务出错，文案见 `voice_*`（`strings.xml`）；显示在输入栏上方 Banner（03/S01-13）。`[C]`
- 识别结果来源标识（无障碍/点按模式）：`DeepSeek 官方语音识别` 或 `Android 系统语音识别`（`voice_source_official/system`）；iOS 上需改成对应实现（如 `Apple 语音识别` / `第三方 ASR`），属文案适配决策 `[?]`。
- 结束方式：长按松手；上滑取消；切后台/锁屏（ON_PAUSE/ON_STOP）取消录音；输入栏被禁用（流式开始等）会取消；点按模式再点。`[C]`
**iOS 注意**：iOS 用 `AVAudioRecorder`/`AVAudioEngine` + `SFSpeechRecognizer` 或走 DeepSeek ASR（若 FFI/网络支持）；需要 `NSMicrophoneUsageDescription`、`NSSpeechRecognitionUsageDescription`；录音中要处理来电/中断/耳机路由变化并取消或恢复；上滑取消的手势阈值、触觉反馈（录音开始 1 次、取消阈值跨越 1 次）与 Android 对齐；输入卡片换色时所有工具/文字要淡出，不能只是叠一层色（文字可读性）。`[V]` 语音 UI 视觉、上滑取消手感、识别结果写入行为、权限弹窗文案。
**确认状态**：状态/文案/触发条件 `[C]`；`[V]`；系统 ASR 差异 `[?]`。

---

## S02-07 输入框/消息文本的选区菜单与“分享摘录”

**截图**：`02-07-textselection-menu.png`（在“选择文本”态选中一段正文后系统菜单：复制/全选 + 自定义“分享摘录”；Android 系统浮动工具栏；`[V]` 各 OEM 样式不同，P1）；变体：`02-07-textselection-handles.png`（P2：选区手柄可见）。
**入口**
- 消息：长按消息 →「选择文本」；或双击助手正文 → 进入该条选择文本态；`SelectionContainer` 下长按/拖动起选；Android 系统菜单默认提供 复制/全选（及可能的翻译等系统项），对**任意被选文本**额外提供 `分享摘录`（`LocalShareExcerpt`，仅消息行提供；仅选中非空时出现）。`[C]`
- 输入框：文本字段自身的系统文本操作菜单（复制/粘贴/全选等）；此菜单无自定义“分享摘录”。`[C]`
- 选区态无“完成”按钮、无提示条；点消息区空白即退出并清选区；切换会话/滚动到不可见/开始分享多选/打开输入面板等会结束；`SelectionState` 释放。`[C]`
**行为**
- 点 `分享摘录` → 读所选文本 → 关闭菜单/选区 → 关闭键盘/面板 → 生成一个仅含摘录（单条用户/助手角色按原消息角色）与脚注 `摘录于 YYYY-MM-DD`（只保留日期，不带 AI 提示）的 `MessageShareDocument` → 自动生成一张长图（长截图模式，无选项弹窗）并在该文档生成完成后弹出分享图预览（同 06 的预览，但标题为 `分享摘录`、`保存图片/分享/关闭` 可用）；生成中显示“分享摘录”进度弹窗（进度条或错误提示 + 关闭）。`[C]`
- 摘录分享的标题：`分享摘录`；脚注：`摘录于 <日期>`；预览、保存、分享行为与普通分享图一致；关闭预览会清理摘录状态。`[C]`
- 复制/全选由系统完成；`复制` 只在系统剪贴板，不触发应用内提示。`[C]`
**iOS 注意**：iOS 15+ `UIMenuController` 已推荐 `UIEditMenuInteraction`；SwiftUI `Text` 的 `.textSelection(.enabled)` 只允许整段选择，不能按“进入选择态 + 自定义菜单项”精确控制。建议：自绘/自建 `UITextView`（`isSelectable`、`isEditable=false`）承载消息正文，通过 `canPerformAction` 增加“分享摘录” custom action，并控制进入/退出的选择模式；或用 `AttributedString` + 自定义选择覆盖层（工作量大）。双击进入选择态、点空白退出、无提示条等行为需按上面实现。**摘录只取所选文字**，不要复制整条消息。`[V]` 系统菜单外观（Android OEM 各异，以功能与可见项为准）；`[?]` 跨 Markdown 块选取/表格选取的完整性（Android 已有回归 `selection`，iOS 需单独验证）。
**确认状态**：规则/文案/入口 `[C]`；系统菜单外观与跨块选区 `[V]`/`[?]`。

---

## S02-08 经典风格：附件面板（ATTACH 页）

**截图**：`02-08-panel-classic-attach.png`（4 瓦片：拍照/相册/文件/生成图片）；变体：`02-08-panel-classic-attach-3tiles.png`（P2：未配置生图时只有 3 个）、`02-08-panel-classic-attach-dark.png`（P1）。
**入口**：经典输入栏 ⊕（`未开面板` 时打开 ATTACH；已开任意面板时点 ⊕ 收起）；`contentDescription` 开时“收起附件菜单”、关时“添加图片或文件”。`[C]`
**布局**：`InputPanel` 外壳（左右 16dp、顶部 10dp 间隔、最大高 360dp、24dp 圆角、`card` 玻璃底、1dp `outline` 描边、浮动阴影）；内容区 16dp 内边距（`InputPanelContentInset`）；一行 4 个等宽瓦片（间距 6dp）：每瓦片圆角 8dp（24−16）、`fieldBackground` 底、上下 12dp/左右 2dp；上 22dp 图标（`processText`）+ 间距 6dp + `labelMedium` 标签（`onSurface`，单行省略，居中）。依次：`拍照`（Camera）/ `相册`（Image）/ `文件`（FileText）/ 可选 `生成图片`（ImageEdit）。`[C]`
**行为**：点瓦片先收面板再触发对应动作：拍照（系统相机→临时文件→附件）、相册（系统图片选择器，单选？多选见代码：`PickVisualMedia` 单张 image；`[C]` 结构，`[V]` 数量）、文件（系统文件选择器，多选；按服务配置决定是否上传为文件 API 引用，并显示上传中 Banner）；生成图片（切图片模式，若提示词空且主输入非空则继承）。`[C]`
**iOS 注意**：四宫格瓦片 8dp 圆角、图标 22、标签 12sp；相机/相册/文件分别用 `UIImagePickerController`/`PhotosPicker`/`.fileImporter`；面板最大 360pt（内容短则收紧），可收起动画一致。`[V]` 全部视觉；系统选择器样式差异不要求一致。
**确认状态**：结构/文案 `[C]`；`[V]`。

---

## S02-09 简洁风格：加号面板根页（添加与工具）

**截图**：`02-09-panel-concise-root.png`（主：4 瓦片 + 3 行列表：对话设置/思考与模型/上下文信息）；变体：`02-09-panel-concise-root-3tiles.png`（P2：无“生成图片”时 3 瓦片）、`02-09-panel-concise-root-dark.png`（P1）。
**入口**：简洁输入栏 +（面板开时 + 旋转 45° 成 ✕；`contentDescription`：开=“收起附件菜单”，关=“添加与工具” `input_tools`）。`[C]`
**布局**（`GptToolPanel.kt`）：面板外壳同 S02-08；内容区 16dp 内边距：
- 上部动作网格：`GptToolGrid`：有 4 个动作时 4 列，否则 3 列；瓦片最小高 76dp、圆角 `SoftShape`（14dp）、`fieldBackground` 底、左右 4dp/上下 10dp、图标 22dp（`processText`）+ 6dp + `labelMedium`（单行/最多 2 行省略）；瓦片间距 8dp；行间距 8dp。动作顺序：`拍照`（Camera，`attach_camera`）、`相册`（Image，`attach_gallery`）、`文件`（FileText，`attach_file`）、[`生成图片`（ImageEdit，`attach_generate_image`，条件同 S02-08）]。`[C]`
- 10dp 间距 → 一个无卡片/无分隔线的竖向列表（`GptToolList`）：3 行，行高 ≥48dp，左右 14dp/12dp、上下 6dp；图标 20dp（`processText`）+ 10dp + `bodyMedium`（`onSurface`，单行省略）+ 右侧 18dp `ChevronRight`（`placeholder`）。顺序固定：`对话设置`（Settings 图标）/ `思考与模型`（Sparkles）/ `上下文信息`（Info）。`[C]`
- 无“添加”“工具”小标题、无拖动把手、无分隔线（旧字符串 `gpt_panel_add/tools` 已不用）。`[C]`
**行为**：点动作瓦片：先收面板再触发（同 S02-08）；点列表行：**不关闭面板**，而是切到对应子页（S02-10/11/12），子页顶部带返回+标题。点面板外/输入框/返回关闭。`[C]`
**iOS 注意**：动作瓦片 4 列在 320pt 宽屏上每格约 66pt、标签可能换行（最大 2 行）；“生成图片”消失时变 3 列，不要留空列（用等宽 Spacer）。列表行无分隔线、48pt 高。`[V]` 瓦片高度/换行、英文标签。
**确认状态**：`[C]`；`[V]`。

---

## S02-10 思考档位页（经典无标题 / 简洁带“思考与模型”标题）

**截图**：`02-10-panel-thinking.png`（主：智能搜索开关 + 思考档位滑块 + 模型列表 + 拉取列表 + 配置 API；经典外壳）；变体：`02-10-panel-thinking-concise.png`（P1 简洁子页：返回 + 标题“思考与模型”）、`02-10-panel-thinking-model-refreshing.png`（P1 按钮变“拉取中…”）、`02-10-panel-thinking-models-empty.png`（P2 “暂无模型列表，点右上角拉取。”）、`02-10-panel-thinking-unsupported.png`（P1 当前模型不支持思考：标题右侧“该模型不支持”，滑块禁用，提示“当前模型不支持思考模式，切换模型后可用。”）、`02-10-panel-thinking-contract-invalid.png`（P2：顶部“工具契约”+ 说明 + “重建工具契约”按钮）、`02-10-panel-thinking-dark.png`（P1）。
**入口**：经典 ✦▾；或简洁加号面板 →「思考与模型」。`[C]`
**布局（自上而下；经典内容区 16dp 内边距，简洁在标题栏下再 16dp，可滚动，最高 360dp）**
1. **工具契约修复块**（仅契约损坏时）：小节标题 `工具契约`；说明 `工具契约已损坏，生图与记忆不可用`（`labelSmall`、`placeholder`）；胶囊按钮 `重建工具契约`（`Refresh` 图标；`enabled=repair.rebuildEnabled`）；16dp 间隔 + 分隔线 + 16dp。`[C]`
2. **智能搜索**（仅当当前通道支持 `supportsWebSearch`；不支持时整块不显示）：小节标题 `智能搜索`；一行 `智能搜索` + 右端 AppSwitch；整行可点（`enabled = !automaticWebSearch`；自动搜索时开关强制显示开且不可拨，行不可点）；开关值 `webSearchEnabled`；下方 12dp。`[C]`
3. **思考档位**：小节标题 `思考档位`，右侧当前档位文案（可用时为主色 `labelMedium`；模型不支持时显示 `该模型不支持`，`placeholder`）；4dp；滑块（`AppSlider`，值=档位下标，档位来自模型可用 levels；支持模型最低思考强度时过滤/映射；无档位或仅 1 档时可能不显示滑块）；8dp；提示小字：模型不支持→`当前模型不支持思考模式，切换模型后可用。`；始终思考→`此模型始终会思考。最左档使用模型支持的最低强度。`；否则→`档位越高，模型在回答前的思维链越长、耗时与成本越高。`（`labelSmall`、`placeholder`）。16dp + 分隔线 + 16dp。`[C]`
   - 档位标签（`ReasoningLevel`）：`关闭`(off) / `自动`? —— 代码 `reasoning_off=关闭`、`reasoning_default=默认`（部分模型在无显式 off 支持时把 OFF 显示为“默认”）、`low/low`…`max`、`minimal`、`medium`、`xhigh`、`ultra` 等，取决于模型 catalog；`[V]` 具体模型实际显示哪些档位（截图时选 DeepSeek 官方 Flash/Pro 与一个中转自定义模型各拍一张）。`[C]` 文案集合。
4. **模型**：小节标题 `模型`，右端胶囊按钮 `拉取列表`（`Refresh` 图标；请求中变 `拉取中…` 且禁用）；可选提示行 `modelHint`（`labelSmall`、`placeholder`，如获取失败原因/需先配置 Key 等）；8dp；模型列表：每行（圆角 14、内边距 10×10、选中底色 `capsuleSelected`；左：显示名 `titleSmall`（选中主题色/否 `onSurface`）+ 小字 `id · 识图? · 思考? · N K`（`labelSmall`、`placeholder`）；右：选中时 `Check` 14dp 主题色）；空列表显示 `暂无模型列表，点右上角拉取。`（`labelSmall`、`placeholder`）；选中即切换当前模型（即时影响下一轮；不关闭面板）。底部可选胶囊 `配置 API`（仅经典页有 `onConfigureApi`；点击先收面板再进设置 API_PROFILES；简洁页不显示该按钮？——`ChatThinkingPanelPage` 两风格都会传入 `onConfigureApi`，但简洁子页 `InputPanels.kt` 的 content 也会渲染；**以截图为准**）。`[C]` 结构。
**行为**：面板内所有选择即时保存到当前会话设置/全局设置（模型选择更新会话模型、思考档位存会话、搜索开关 live、拉取列表重新请求）；关闭/返回不撤销。`[C]`
**iOS 注意**：思考滑块是“离散档位”而非连续值（档位数量随模型变化），用分段式滑块/自定义刻度；切换模型后档位可能自动映射，要重建滑块。模型列表可能 45+ 项，必须可滚动（面板内滚动，不要顶出屏幕）；“拉取列表”是网络动作，显示进行中并防重复。错误提示在 `modelHint`（可能含服务端错误短句）。`[V]` 滑块刻度标签、模型行长 id 截断、英文。
**确认状态**：`[C]`；视觉与具体档位 `[V]`。

---

## S02-11 上下文页（ContextPanel：占用 / 统计 / 消耗 / 压缩）

**截图**：`02-11-panel-context.png`（主：上下文占用 % + 分段条 + tokens 估算 + “对话统计”若干行 + “上下文压缩”未压缩态）；变体：`02-11-panel-context-legend.png`（P1 展开“上下文构成”图例）、`02-11-panel-context-warning.png`（P1 接近/超出窗口：黄色/红色提示）、`02-11-panel-context-usage.png`（P1 本会话消耗：请求次数/输入/输出/缓存命中/估算费用）、`02-11-panel-context-compacting.png`（P1 压缩中：加载环 + “正在压缩上下文…”/状态文案 + 取消）、`02-11-panel-context-summary.png`（P1 已总结：摘要只读框 + “重新压缩”“编辑”“放弃” + 自动压缩剩余提示）、`02-11-panel-context-summary-editing.png`（P2 摘要编辑：多行输入框 + 取消/保存）、`02-11-panel-context-detail-menu.png`（P2 “重新压缩/压缩上下文”胶囊展开档位菜单：简洁/适中/详细）、`02-11-panel-context-concise.png`（P1 简洁子页“上下文信息”外壳）、`02-11-panel-context-dark.png`（P1）。
**入口**：经典 ◔N；或简洁加号面板 →「上下文信息」。`[C]`
**面板高度**：本页放宽至 `max(360dp, min(520dp, 屏高×62%))`，内容超出在本页滚动。`[C]`
**布局（自上而下；`ContextPanelContent`）**
1. **占用块**（可点：展开/收起“上下文构成”图例；整块圆角 14、语义为按钮）：
   - 小节标题 `上下文占用`，右侧百分比（`formatUsagePercent`：`0%`、`<0.1%`、一位小数或整数；颜色按比例：常规主题色、≥warning `warning`、≥danger `danger`）。`[C]`
   - 8dp → 7dp 高圆角分段条：按 segments（系统/已压缩对话/消息/附件/工具与调用/记忆/预留/可用空间等，只画 tokens>0 的段；颜色 `contextSegmentColor(kind)`；底 `outline`）。`[C]`
   - 8dp → 底部行：左列 `已用 / 窗口 tokens（估算）`（`labelSmall`、`placeholder`，如 `12.3k / 128k tokens（估算）`）；若有缓存命中率：下一行 `上下文缓存命中 N%`（`labelSmall`、`placeholder`）；若 `ratio ≥ warningRatio`：下一行黄色 `上下文快满了，建议先压缩。` 或（used ≥ window）红色 `对话太长，请先压缩上下文。`；若压缩节省：下一行主题色 `压缩已省下约 N tokens`；右列 16dp 上/下箭头（展开状态主题色，否则 `placeholder`）。`[C]`
   - 图例展开：`ContextBreakdownDetails`（列出各段名称/颜色/tokens/百分比；`[C]` 结构、`[V]` 具体排版）。`[C]`
   - 未知大小附件提示（若有）：`另有 N 个文档附件大小未知（服务端解析）`（`labelSmall`、`placeholder`）。`[C]`
   - 16dp + 分隔线 + 16dp。
2. **对话统计**（小节标题 `对话统计`）：行（左右：`labelMedium` `placeholder` 标签 / `onSurface` 值；行上下 5dp）：`本地内容合计`（`N tokens`）、`消息条数`（`N 条`）、`平均首字延迟`（`N ms` 或 `—`）、`平均生成速度`（`N tok/s` 或 `—`）、`累计思考时长`（`N 秒` 或 `—`）、缓存命中（最近一次，仅本次/上次服务端回报有缓存字段时）：`N / M · P%`；本会话消耗（仅 `usageReplies>0`）：`请求次数`（`N 次`）、`输入`、`输出`、`其中缓存命中`（>0 时）、`估算费用`（仅官方 DeepSeek 端点；价格按官方估算）。`[C]`
   - 说明：`stats_*` 的措辞如 `本地内容合计`/`消息条数` 等；口径见 `docs/CONTEXT-STATS.md`（不是本文件重点）。`[C]`
   - 16dp + 分隔线 + 16dp。
3. **上下文压缩**（`CompactionSection`）：小节标题 `上下文压缩`；说明 `只影响发给模型的内容，本地消息不受影响。压缩可能需要几分钟，甚至更久。`（`labelSmall`、`placeholder`）；12dp；
   - **未压缩**：行：`压缩上下文` 胶囊（`Collapse` 图标 + 尾部下箭头；点开档位菜单 `简洁 / 适中 / 详细`，选中即开始压缩——此按钮**不是**选中态）；右侧自动压缩提示 `距自动压缩还剩 N` 或 `已到自动压缩点`（`labelSmall`、`placeholder`，单行省略；`[C]`）；8dp；说明 `分批总结较早的对话，通常保留最近 6 条完整消息；近期内容过大时保留最新一轮。完成后可查看和编辑摘要，中断后重试将复用已保存的进度。`（`labelSmall`、`placeholder`）。`[C]`
   - **压缩中**：行：18dp 加载环 + 10dp + 状态/`正在压缩上下文…`（`labelMedium`、主题色；可由 `compactionStatus` 覆盖，如分批来源/已保存进度/限流等） + 右端 `取消` 胶囊；无自动压缩提示（该分支未显示）。`[C]`
   - **已有摘要**：`已总结较早的对话`（`labelSmall`、`placeholder`）；8dp；摘要只读框（圆角 14、`fieldBackground` 底、内边距 12×10、最大高 200dp 可滚动、`bodySmall`、`processText`）；10dp；第一行：`重新压缩` 胶囊（Refresh 图标 + 档位菜单；在已有摘要上再压）/ 右侧自动压缩提示；8dp；第二行：`编辑` 胶囊（Edit）/ `放弃` 胶囊（Close）。`[C]`
   - **摘要编辑**：多行输入框（圆角 14、`fieldBackground`、内边距 12×10、最小高 120dp/最大 260dp；`bodySmall`、`onSurface`）；8dp；右下 `取消` / `保存`（`保存` 选中主题色，空摘要禁用；保存后退出编辑并写回；取消恢复原摘要）。`[C]`
**行为**：压缩开始后输入栏上方仍可用；用户可继续对话？——压缩是后台任务，面板显示进度，可取消（取消后保留已保存进度）；完成/失败/中断的详细文案来自 `strings_compaction.xml`（如 `compact_interrupted`、`compact_deadline`、`compact_too_few`、`compact_failed_detail`、`auto_compacting` 等；多处会作为 `compactionStatus` 或提示显示；`[C]` 文案存在，具体显示位置以截图/日志确认 `[V]`）。`[C]`
**iOS 注意**：统计/压缩规则应走 Rust（`contextStatsPlan`、`compactionPlan`、`CompactionBatch`，见 `docs/IOS-PORT-PLAN.md` 阶段 4）；UI 只做展示/动作。分段条颜色种类多，需要统一调色板；图例/指标的可见条件（缓存/费用/压缩节省）严格按数据存在才显示，别显示假 0。滑块/胶囊不适用；注意长页内滚动与整体高度 62% 屏高。`[V]` 全部；`[?]` 压缩状态文案在真实压缩时的呈现。
**确认状态**：结构/条件/文案 `[C]`；图例与压缩状态视觉 `[V]`；真实压缩过程 `[?]`。

---

## S02-12 对话设置页（ConversationSettingsPanel）

**截图**：`02-12-panel-conversation-settings.png`（主：对话名称、记忆开关、系统提示词/预设、补充提示词、提示词预览、采样参数、当前壁纸、导出当前对话）；变体：`02-12-panel-conversation-settings-scrolled.png`（P1 滚到采样/壁纸/导出）、`02-12-panel-conversation-settings-new-chat.png`（P1 新对话未落库：名称可改（待用标题）；壁纸显示“发送第一条消息后可设置”；导出隐藏）、`02-12-panel-conversation-settings-memory-disabled.png`（P1 记忆不可用：开关置灰 + 原因“跨对话记忆已在设置中关闭”/“本对话未启用跨对话记忆，需新开对话启用”/“工具契约异常” + “重建工具契约”按钮）、`02-12-panel-conversation-settings-prompt-preview.png`（P2 展开最终提示词预览）、`02-12-panel-conversation-settings-export-menu.png`（P2 导出胶囊展开：Markdown 文稿 / JSON 备份）、`02-12-panel-conversation-settings-dark.png`（P1）；简洁外壳：`02-12-panel-conversation-settings-concise.png`（P1 带返回+标题“对话设置”）。
**入口**：经典 ⚙；或简洁加号面板 →「对话设置」。`[C]`
**布局（自上而下；内容区滚动）**
1. **对话名称**（当前接线总是显示，`onTitleChange` 始终传入；新对话也能先起“待用标题”）：小节标题 `对话名称`；8dp；单行输入框（圆角 14、`fieldBackground`、内边距 12×10、`bodyMedium`；占位 `给这个对话起个名字`）；输入停手 **400ms** 后落库（避免逐字写库让抽屉排序/标题乱跳）；外部改名（抽屉/AI 起名）在**未聚焦**时同步到输入框；新对话的待用标题在发送首条消息建会话时一并落库；空名的归一化行为由 VM 决定（`[?]` 是否回退默认标题）。12dp。`[C]`
2. **当前会话记忆设置**（仅当 `memoryEnabled != null`，即契约/全局允许显示时）：小节标题 `当前会话记忆设置`；8dp；行：`记忆对话`（`titleSmall`；不可用时 `placeholder`）+ AppSwitch（`checked=memoryEnabled`，`enabled=memoryToggleEnabled`）；4dp；提示小字：不可用原因（`跨对话记忆已在设置中关闭` / `本对话未启用跨对话记忆，需新开对话启用` / `工具契约异常`）或默认说明 `关闭后，本会话不会引用其他会话的记忆，其他会话也不会引用本会话的内容。`；若原因=契约损坏且有 `onRebuildContract`：8dp + `重建工具契约` 胶囊（`Refresh`，`enabled=memoryRepairEnabled`）；12dp。`[C]`
3. **系统提示词**：小节标题 `系统提示词`，右侧 `N/M 预设`（`labelSmall`、`placeholder`）；8dp；预设多选列表：每行（圆角 14、内边距 10×10、选中 `capsuleSelected`；左 18dp `CircleCheck`/`Circle`；10dp；名称 `titleSmall`（选中主题色）；下一行内容摘要 `labelSmall`、`placeholder`、单行省略）；点击切换挂载（按 `enabledPresetIds` 顺序拼接）；12dp；小节标题 `会话补充提示词`；8dp；多行输入框（圆角 14、`fieldBackground`、内边距 12×10、最小高 56dp/最大 140dp；占位 `本会话的设定，拼在预设之后`；`bodyMedium`）；10dp；预览开关行（胶囊热区）：`预览最终提示词` 或（最终为空时）`最终提示词：空`（`labelSmall`、主题色）+ 14dp 上/下箭头；展开：圆角 14、`fieldBackground`、12dp 内边距，显示拼接后的系统提示词（`bodySmall`、`processText`）；为空（无预设且无补充）显示 `（未启用预设，也没有补充提示词）`；16dp + 分隔线 + 16dp。`[C]`
4. **采样参数**：小节标题 `采样参数`；8dp；`温度 temperature` 滑块：值文本（两位小数/`formatFloat`）、范围 0–2、步进？`[C]`；`enabled = !thinkingEnabled`；禁用时下方说明 `思考模式下由服务端接管，不生效`；`top_p` 滑块：标签 `top_p`；范围：官方 Pro 为 0.01–1，其他 0.95–1；`enabled = 官方Pro ? !thinkingEnabled : thinkingEnabled`；禁用说明：官方Pro `?`（`pro_top_p_hint`）或 `仅思考模式生效`。`[C]` 逻辑；滑条样式 `[V]`。
5. **当前聊天壁纸**（16dp + 分隔线 + 12dp）：行：左列 `当前聊天壁纸`（`titleSmall`）+ 说明（存在会话时 `仅影响当前对话`；新对话未落库 `发送第一条消息后可设置`，`labelSmall`、`placeholder`）；右侧（仅可点时）`设置壁纸` 胶囊（Image 图标）；点击关面板、收键盘、打开会话壁纸编辑器（12 文档，标题“编辑聊天壁纸”，仅裁切/调节）。`[C]`
6. **导出当前对话**（16dp + 分隔线 + 12dp）：行：左列 `导出当前对话`（`titleSmall`；新对话无导出时 `placeholder` 色）+ 说明（`Markdown 文稿 · 或 JSON 备份` 或 `exportHint`，`labelSmall`、`placeholder`）；右侧（可导出时）`导出` 胶囊（Download 图标）→ 弹出 `AppMenu`：`Markdown 文稿`（Feather 图标）/ `JSON 备份`（Database 图标）；选择后拉起系统保存文档（`CreateDocument`），文件名=会话标题清洗（去除 `\/:*?"<>|`、截 40 字符、去尾部 `（([< ·-_`、空则 `conversation`）+ `.md`/`.json`；成功/失败在按钮下方说明行显示 `已导出到所选位置` / `导出失败：<原因>`（`exportHint`）；未落库的新对话两项都不显示（整行仍可见但不可点）。`[C]`
**行为**：所有更改即时保存（无保存按钮）；面板关闭后保留。`[C]`
**iOS 注意**：这是“会话级设置面板”，不要漏掉：名称（含未落库会话的待用标题）、记忆（含三种不可用原因/修复）、预设多选 + 补充提示词 + 最终预览、两个采样滑块的“禁用原因”、会话壁纸入口、导出（MD/JSON）。`[V]` 滚动长度、预设多时的列表高度、英文文案；`[?]` 官方 Pro 的 top_p 提示文案（`pro_top_p_hint`）。
**确认状态**：`[C]`；`[V]`。

---

## S02-13 图片模型列表页（IMAGE_MODELS）

**截图**：`02-13-panel-image-models.png`（P1：标题“选择模型” + 模型行 + 末尾“配置生图 API”）；变体：`02-13-panel-image-models-empty.png`（P2：无模型 + 配置生图 API）。
**入口**：图片模式 → 点“模型”胶囊。`[C]`
**布局/行为**：`ImageOptionRows(title=选择模型, options=图片模型列表, selected=当前)`：小节标题 + 8dp；每行圆角 14、内边距 10×12、选中 `capsuleSelected` 底、左文字 `titleSmall`（选中主题色/否 `onSurface`，单行省略）、右选中 `Check` 18dp（`contentDescription=当前模型`）；点选即关闭面板并应用。列表：独立生图开启时 = 配置的模型 ID + 已拉取且同一基地址的模型列表；否则 = 当前聊天模型 + 可用模型列表中具备原生图片生成适配器的模型（显示名）。若 `imageConfig.enabled || imageModels.isEmpty()`，底部显示胶囊 `配置生图 API`（`image_configure`），点击（由 ChatScreen 处理）→ 进入设置 → 生图 API（会收面板）。`[C]`
**iOS 注意**：模型名可能是长 ID（截断省略）；“配置生图 API”只在启用独立生图或没有任何模型时出现；选择后输入栏胶囊同步更新。`[V]` 视觉/空态。
**确认状态**：`[C]`；`[V]`。

---

## S02-14 画幅列表页（IMAGE_RATIOS）

**截图**：`02-14-panel-image-ratios.png`（P1：标题“画幅” + “默认” + 各比例行，带比例小图标）；变体：`02-14-panel-image-ratios-gemini.png`（P2：Gemini 8 个比例） / `02-14-panel-image-ratios-dashscope.png`（P2：DashScope 7 个比例）。
**入口**：图片模式 → 点“画幅”胶囊（列表非空才可点）。`[C]`
**布局/行为**：同 `ImageOptionRows`，`showAspectRatioIcons=true`：第一项 `默认`（id 空串）；之后为 `imageAspectRatios(adapter, model)` 列表（比例字符串如 `1:1`、`3:2`…）；每行左侧 22dp 画布绘制比例框（描边 1.5dp、圆角 2dp、按宽高比居中缩放；`默认` 项绘制正方形）；文字 `titleSmall`；选中 `Check`；点选即关闭面板并应用（`默认` → 清空 `imageAspectRatio`）。可选比例集合（`data/ImageAspectRatios.kt`）：基础 `1:1/3:2/2:3`；弹性追加 `4:3/3:4/16:9/9:16/21:9/9:21`；Gemini=弹性去掉 `9:21`（8 项）；DashScope=基础 + `4:3/3:4/16:9/9:16`（7 项）；OpenAI Images 默认 3 项（匹配 `gpt-image-2*` 时为弹性 9 项）；Responses 3 项。`[C]`
**iOS 注意**：比例框图标要按宽高比绘制并居中；比例列表随适配器/模型变化；如果当前比例失效则回落默认；iOS 端建议让“默认/画幅”保持与 Android 同样的可选集合（最终尺寸映射可复用 Rust/配置里的 imageSizes 规则）。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S02-15 面板开合/切页动效与遮挡（跨页证据）

**截图**：`02-15-panel-open-mid.png`（P2：面板展开中帧，录屏抽帧）；`02-15-panel-switch-mid.png`（P2：经典面板切页淡出/淡入中帧）。
**行为**：
- 打开/收起：`InputPanel` 外壳 `AnimatedVisibility`：展开 300ms（`MotionDurationMs`，`PanelOpenEasing`）+ 淡入；收起 220ms（`FoldAnimMs`）+ 淡出；阴影随 220ms 淡入淡出；高度上限由外壳固定，内部切页用 `SizeTransform`（260ms）驱动高度，旧页 120ms 淡出、新页延迟 60ms 后 200ms 淡入。`[C]`
- 经典：每页独立 `verticalScroll`，切页回到页顶；内容内边距 16dp。简洁：子页固定头部（6dp 顶 + 48dp 行：32dp 圆面返回 + 标题 `titleMedium`）+ 独立滚动体（内容短则收紧，最大高=总上限−头部）。`[C]`
- 点面板外透明遮罩关闭（不吃底下消息点击）；面板展开时输入栏投影淡出（两块一体）；面板内容高度超过上限时内部滚动。`[C]`
- 侧滑手势（抽屉/大纲）起手时若在输入栏内：`yieldAt` 让位，不触发；起手会 `composerUi.closePanel()` 并收键盘。`[C]`
**iOS 注意**：SwiftUI 默认的 `VStack` 插入/移除面板会瞬跳；需要 `withAnimation(.easeInOut(duration: 0.3))` + `transition(.move(edge: .bottom).combined(with: .opacity))` 或自定义；切页高度变化用 `matchedGeometryEffect`/`GeometryReader` 或简单 `animation(.easeInOut(duration: 0.26), value: page)`。面板与输入栏的“拼成一体”感来自阴影淡出 + 10pt 间距，注意别让面板底部被键盘盖住（面板在输入栏下方，键盘弹出时整个输入区被顶起；点输入框会收面板）。`[V]`/`[?]` 中间帧。
**确认状态**：`[C]`；中间帧 `[V]`。

---

## 模块 02 待截图确认清单

- `[V]` 经典 vs 简洁：空/有字/流式/展开/编辑/图片模式六态的卡片高度、圆钮位置（与圆角同心）、工具行间距、图标大小；简洁“空→有字”的上移过渡。
- `[V]` 经典面板三页（思考/上下文/对话设置）与附件页的高度（360dp 上限/统计页 62% 屏高）；内容长的页内滚动；切页高度过渡。
- `[V]` 简洁加号根页（4 瓦片/3 瓦片）与三个子页的固定头部（返回圆面 + 标题）；子页内容与经典页是否视觉一致。
- `[V]` 思考档位滑块在不同模型（官方 Flash/Pro、自定义端点）下的档位标签、禁用态与提示语；模型列表 45+ 项的滚动与截断。
- `[V]` 上下文页：图例展开、缓存/费用/压缩节省的显示条件、压缩各状态、摘要编辑与档位菜单；`[?]` 真实压缩过程的状态文案。
- `[V]` 对话设置页的完整长度：名称（含新对话待用标题）、记忆三种不可用原因与重建按钮、预设多选、提示词预览、温度/top_p 禁用原因、壁纸入口、导出菜单；`[?]` 官方 Pro 的 top_p 文案。
- `[V]` 图片模式：模型/画幅胶囊、参考图预览 + 添加/移除、生图模型与画幅页；`[?]` 仅参考图无提示词时发送按钮的可点性。
- `[V]` 语音：录音中主题色卡片/声波、取消红色、转写中、点按模式、权限错误 Banner；上滑取消阈值与触觉。
- `[V]` 文本选择：系统菜单外观（Android 各异）、分享摘录项与流程；跨 Markdown 块/表格选择。
- `[V]` 面板展开/收起/切页的过渡（录屏抽帧）；横屏/小窗/大字号下输入栏与面板是否可用。
- 标注 `[?]` 的条目要么构造数据/真实网络，要么由 lead 与产品确认后再定为预期行为。
