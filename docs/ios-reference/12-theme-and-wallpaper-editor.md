# 12 主题编辑器与会话壁纸编辑器（模块 10，截图前缀 `10-`）

> 源码：`ui/settings/CustomThemeEditor.kt`、`WallpaperEditorParts1.kt`、`WallpaperEditorParts2.kt`、`ThemeTextEditor.kt`、`TypefacePicker.kt`、`FontLibraryDialog.kt`、`ThemeEditorStateController.kt`、`WallpaperEditStateController.kt`、`ui/theme/Wallpaper.kt`、`WallpaperDraw.kt`、`CustomFonts.kt`、`tokens/ThemeTokens.kt`、`FloatingGlass.kt`、`ui/chat/InputPanels.kt`（`InterfaceControl` 列表见 `tokens`）。
> 入口：设置 → 外观 → 字体与壁纸 → `主题、字体与壁纸`（全屏 overlay，**不是** SettingsPage）；聊天 → 输入面板 → 对话设置 → `当前聊天壁纸` → `设置壁纸`（会话壁纸编辑器）。
> 两个编辑器共用 `ThemeEditorLayout`：主题编辑器 `showInterfaceTab=true`（四 tab + 文字编辑）；会话壁纸编辑器 `showInterfaceTab=false`（仅裁切/调节，无文字/界面 tab）。`[C]`

## 0. 总览

- 全屏 `Dialog`（`usePlatformDefaultWidth=false`、`decorFitsSystemWindows=false`），背景 `settingsBackground`、`safeDrawing` 左右 + 状态栏/导航栏 padding；点击外部无效；`X` 或系统返回关闭；**无“是否放弃修改”确认**——未点保存即丢弃草稿（已保存的壁纸文件在保存流程中才写/删）；保存中（`saving`）X / 保存禁用，返回被忽略。`[C]`
- 顶栏：左 48dp 圆形 `X`（`Close`，`action_cancel`；saving 禁用）；中间标题（`titleMedium`，居中）：主题编辑器 `编辑主题`、会话壁纸 `编辑聊天壁纸`；右 `保存`（胶囊文字动作：`editorAction`，可保存=主题色底白字；不可用=card 底 `placeholder` 字；点击保存）。`[C]`
- 预览区（`ThemeChatSample`）：用真实聊天组件（顶栏 + 假消息 + 输入栏/气泡/思考/来源等）画一个静态聊天样例，应用当前草稿的字体、字号、自定义颜色、主题色、明暗、壁纸与面板参数；非裁切 tab 时可滚动；主题编辑器预览旁有明暗切换圆钮（预览明/暗，不影响系统主题；`contentDescription=切换至浅色/深色预览`）。`[C]`
- 布局：宽 ≥680dp 或（宽 ≥580dp 且宽 > 高）→ 左右并排（预览左、工具右，工具宽 ≤360dp/48%）；否则上下（预览在上、工具在下；工具区限高：界面/文字页 ≤ min(360dp, 高×50%)，内部滚动）。`[C]`
- Tab 行（胶囊组，可横滑）：`裁切` / `调节` / `文字` / `界面`（主题编辑器）；会话壁纸只有 `裁切` / `调节`；右侧明暗预览切换圆钮（仅主题编辑器且 `textEditor != null`）。切换 tab 方向滑入（300ms 级）。`[C]`
- 文字 tab 另有子 tab（`文字大小` / `我的发言` / `回复文字` / `界面文字`，胶囊组横滑，位于工具区下方/旁边的固定位置）。`[C]`
- 保存：主题编辑器保存壁纸图（若裁切变更）/壁纸外观/面板参数/字体字号（`store.saveCustomTheme`）；会话壁纸保存壁纸与外观并清除/保留全局关系（`vm.saveConversationWallpaper`）；保存中进行中禁用；失败 toast `保存失败`（`diagnostics_save_failed`）并留在页面；成功后关闭。`[C]`
- 图片选择：`VendorAwarePickVisualMedia`（系统图片选择器）；解码失败 toast `无法读取这张图片`（`wallpaper_import_failed`）；选择新图后自动切到 `裁切` tab 并标记裁剪变更；移除壁纸（菜单）后 `hasWallpaper=false` → 自动回 `裁切`。`[C]`

---

## S10-01 主题编辑器：裁切 tab（无壁纸）

**截图**：`10-01-theme-editor-crop-empty.png`（P1：无壁纸时 `裁切` tab：预览为纯色背景 + 聊天样例；工具区只有居中的 `选择壁纸` 胶囊）。
**入口**：外观 → 字体与壁纸；首次（未设壁纸）默认落在 `裁切`。`[C]`
**布局**：顶栏（X/编辑主题/保存不可用灰态）；预览框（圆角 14dp `SoftShape`、按窗口宽高比 fit、聊天样例）；下方/右侧 tab 行（裁切选中）；工具区：无壁纸时只有 `选择壁纸` 胶囊（`EditorPill`）。`[C]`
**行为**：点 `选择壁纸` → 系统图片选择器；选图成功 → 解码 → 新图 → 切 `裁切`、出现裁切框与工具；取消选择无变化。`[C]`
**iOS 注意**：用 `PhotosPicker`；预览必须用真实 SwiftUI 聊天组件（或等价缩小版）渲染，否则字体/面板效果无法所见即所得；无壁纸时“保存”应只保存字体/面板等（或禁用？——保存可用性取决于 `canSave = !saving && (!cropChanged || (source != null && frameSize > 0))`；无裁剪变更时允许保存）。`[V]` 视觉/布局断点。
**确认状态**：`[C]`；`[V]`。

---

## S10-02 主题编辑器：裁切 tab（有壁纸）

**截图**：`10-02-theme-editor-crop.png`（P1：壁纸预览 + 裁剪框/网格；工具行：`更换图片`、`水平翻转`、`复位`、`更多`；`更多` 菜单展开见下）；变体：`10-02-theme-editor-crop-guides.png`（P2 裁切中拖动/缩放后）、`10-02-theme-editor-crop-menu.png`（P1：更多菜单 `移除壁纸`（danger））、`10-02-theme-editor-crop-dark.png`（P1 深色预览）。
**入口**：裁切 tab 且已有壁纸/新选图片。`[C]`
**布局/行为**
- 预览：当前壁纸（若新图未保存则用新图；已有裁切用 `savedCrop` 还原）；按当前预览窗口宽高比裁剪；裁切模式叠 `CropGuides`（暗化框外 + 网格/参考线）；`isNewImage || !hasWallpaper` 自动进裁切；进入裁切会准备源图（`onPrepareCrop`）并显示最近一次保存的裁剪区域（按缩放/平移还原）。`[C]`
- 手势：双指缩放（1×–5×，最低覆盖）+ 拖动平移（受约束不露底）；双击复位；任何操作会 `cropChanged=true`；复位回中/1×；裁切结果 = `cropRect(frameSize)`，保存时把原图按该矩形裁切后落盘。`[C]`
- 工具区（`FlowRow`，左右 16dp/上下 8dp，间距 8dp）：`更换图片`（`wallpaper_change`；有壁纸时）/ `选择壁纸`（无壁纸）；有壁纸时：`FlipHorizontal` 圆形按钮（`水平翻转`；选中时主题色底 + 白图标；点击切 `flipH`）、`Refresh` 圆形按钮（`复位`，`enabled=cropActive`，取消当前裁切变化回到已存/初始？`resetCrop()` 置 1×/居中并 `cropChanged=true`）、`More` 圆形按钮（`壁纸选项`）→ 菜单 `移除壁纸`（Trash/无图标？`destructive=true`；会话壁纸编辑器为 `使用全局壁纸`）。`[C]`
- 保存可用性：`canSave = !saving && (!cropChanged || (source != null && frameSize > 0))`；无裁剪变更时保存保存其余参数。`[C]`
**iOS 注意**：这是“全屏壁纸裁剪 + 实时聊天预览”：需自绘裁剪（图片 cover 缩放 + pan/zoom + 框外暗化 + 网格）、双击复位、双指缩放 1–5×；裁切结果用 `CGImage.cropping`（原图像素坐标，注意方向/EXIF）；新选图自动进裁切、菜单移除后自动回裁切；保存时才写文件并删除旧文件。`[V]` 全部视觉/手势/性能。
**确认状态**：`[C]`；`[V]`。

---

## S10-03 主题编辑器：调节 tab

**截图**：`10-03-theme-editor-adjust.png`（P1：有壁纸：滑杆（当前工具）+ `按住对比原图` 圆形按钮 + 6 个工具瓦片：不透明度/暗化/模糊/亮度/对比度/饱和度及当前值）；变体：`10-03-theme-editor-adjust-empty.png`（P2 无壁纸：只有 `选择壁纸` 胶囊）、`10-03-theme-editor-adjust-blur.png`（P2 当前工具=模糊，滑杆 0–最大）、`10-03-theme-editor-adjust-dark.png`（P2 深色预览）。
**入口**：标题 tab `调节`。`[C]`
**布局/行为**
- 无壁纸：工具区居中 `选择壁纸` 胶囊（点击选图）。`[C]`
- 有壁纸：顶部一行（高 ≥52dp、左右 16dp）：左滑杆（当前工具的 `AppSlider`）+ 右 40dp 圆形 `CompareButton`（`按住对比原图`：按住显示原图——无调色/无模糊/无暗化，松手恢复；`pointerInput` 按下/松手；`[C]`）+ 下方/右侧的水平工具瓦片（`ToolTile`：标签 + 当前值，选中态；可横滑/换行）。`[C]`
- 6 个工具及范围/显示（`Tool` 枚举顺序：OPACITY、DIM、BLUR、BRIGHTNESS、CONTRAST、SATURATION）：
  1. `不透明度`（`theme_wallpaper_overlay`；控 `baseOpacity` 0..1；显示 `N%`；注意内部 `baseOpacity = 1 − 当前壁纸不透明度`，滑到 100% 即壁纸完全不可见/全遮）。
  2. `暗化`（`wallpaper_dim`；0..0.6；显示 `N%`）。
  3. `模糊`（**代码标签用 `floating_glass_title` = `亚克力效果`**；范围 0..`MaxWallpaperBlur`；显示百分比（相对最大值的百分比；>0 且四舍五入为 0 时显示 `<1%`））——`[C]` 代码事实、`[V]`/`[?]` 截图确认标签是否确实显示“亚克力效果”（可能是资源复用/缺陷）。
  4. `亮度`（0.6..1.4；中值 1.0；显示相对值 `+N`/`-N`/`0`）。
  5. `对比度`（0.6..1.4；同上）。
  6. `饱和度`（0..1.6；显示相对值）。
  - 滑杆在 1.0 附近有“吸附中值”（±0.03 → 1.0）；`onChange` 即时改预览；无保存按钮（随总保存）。
- 预览：调色只作用在预览的壁纸层（不改变聊天样例面板）；对比按住时忽略调色/模糊/暗化。`[C]`
**iOS 注意**：6 个工具 + 单滑杆切换 + 当前值显示 + 按住对比；滑杆范围各不相同（不是全 0–1）；中值吸附；图像滤镜需实时预览（可用 `CIFilter`/`ImageRenderer` 或 Core Image 链 + 缓存，注意大图性能）；`按住对比原图` 是 press-and-hold 不是切换。`[V]` 全部视觉；`[?]` “模糊”工具标签。
**确认状态**：`[C]`；`[V]`；标签 `[?]`。

---

## S10-04 主题编辑器：文字 tab（4 个子页）

**截图**：`10-04-theme-editor-text-size.png`（P1：子 tab `文字大小` 选中；`跟随系统` 开关 + 字号滑块（6 档，当前档文案）+ 全局影响提示）；变体：`10-04-theme-editor-text-user.png`（P1：`我的发言`：字体选择行（字体名 + 预览行）+ `使用主题色` 开关 + `自定义颜色` 开关 + 颜色行（当前预览文字色 + 28dp 色块）+ `高级选项` 折叠 → 单独调整文字大小 + 滑块）、`10-04-theme-editor-text-assistant.png`（P1：`回复文字`：字体选择 + 自定义颜色 + 高级选项）、`10-04-theme-editor-text-ui.png`（P1：`界面文字`：字体选择 + 自定义颜色 + 高级选项；无“使用主题色”）、`10-04-theme-editor-text-user-color.png`（P2 自定义颜色开启后显示色块行）、`10-04-theme-editor-text-user-advanced.png`（P2 展开高级选项：单独调整文字大小开关 + 字号滑块）、`10-04-theme-editor-text-dark.png`（P2 深色预览）。
**入口**：主题编辑器 → `文字`；再选子 tab。`[C]`
**布局/行为**
- 子 tab 行：`文字大小` / `我的发言` / `回复文字` / `界面文字`（胶囊选项；横滑；切换保留各子页滚动位置？`[V]`）。
- **文字大小**（`TextPane.SIZE`，slot=null）：`跟随系统` 开关（`followSystemFont`；`enabled = !typography.hasFontSizeOverride` —— 若任一类目单独覆盖了字号则全局“跟随系统”不可操作、置灰）；字号滑块（`FontScaleSlider`：档位 6 档：`小`(0.85×)/`较小`(0.925×)/`标准`(1.0×)/`较大`(1.10×)/`大`(1.20×)/`特大`(1.30×)，上方显示当前档位文字；`enabled = 全局可用 && !followSystemFont`）；当全局不可用（被类目覆盖）时显示提示（代码用 `theme_text_custom_size_hint` 文案“开启后，此类别不再跟随全局文字大小”——语义上像类目提示，`[?]` 是否显示为通用提示待截图）。`[C]` 逻辑 / `[V]` 视觉。
- **我的发言 / 回复文字 / 界面文字**（slot=USER/ASSISTANT/UI）：自上而下：
  1. `TypefacePicker` 行：18dp `FontSize` 图标 + 字体名（已导入字体显示名，未选=`系统默认`；`titleSmall` 单行省略）+ 预览行（`字体预览 · The quick brown fox 0123`，`labelSmall`，已选字体用于预览）+ 16dp `ChevronRight`；点击弹菜单（S10-05）。`[C]`
  2. 仅 `我的发言`：`使用主题色` 开关（`enabled = !category.customColorEnabled`；开启=气泡文字用主题色（气泡色经过 `bubbleThemeTextColor` 调暗处理）；关闭/自定义颜色时禁用）；其下（若开启自定义颜色）颜色行：`当前预览文字色`（`bodyMedium`）+ 右侧 28dp 圆形色块（当前自定义色/初始色；点击弹 HSV 取色菜单 S10-07）。`[C]`
  3. 三个类目都有：`自定义颜色` 开关（`enabled` 总是？`TextSwitch(R.string.theme_text_custom_color, category.customColorEnabled)` 没有 enabled 参数→可用）；开启时若没有存过颜色，会把初始色（USER 且使用主题色→主题色；否则默认文字色 `TextPrimaryLight/Dark`）写入该明暗的颜色字段；关闭仅隐藏（保留颜色值？）。`[C]`
  4. 颜色行（仅开启自定义颜色时，见上；位置在“自定义颜色”开关下方）。
  5. `高级选项` 行（点击折叠/展开，上下 16dp、右 20dp chevron）：展开后：`单独调整文字大小` 开关（`overrideFontSizeEnabled`；开启会用全局 scale 初始化类目 scale）；`FontScaleSlider`（类目字号 6 档；`enabled=overrideFontSizeEnabled`；未开启时显示全局 scale 的值）。`[C]`
- 文字预览：工具区上方/旁边的 `ThemeChatSample` 使用 `TypographyPreview(draft, fonts, dark, systemFontScale)`：按各类目（用户气泡/助手正文/界面）应用草稿字体、字号、颜色；预览明暗由右上切换按钮控制（`dark` 状态，初始=当前系统主题）。`[C]`
- 文字页的所有开关行（`TextSwitch`）整行 ≥48dp 可点（点标签也切换），右侧 AppSwitch 只负责视觉/拖拽，语义合并到整行（避免 TalkBack 双焦点）；`高级选项` 折叠行暴露 `stateDescription`（`已折叠`/`已展开`）。`[C]`
- 字体导入：`TypefacePicker` 菜单 → `导入字体`（`fonts_add`）→ 系统文件选择器（`OpenDocument */*`；支持 TTF/OTF，可一次多个？代码选择器单次，`[V]`）→ 解码/导入成功则加入字体库并自动应用到当前类目；失败 toast `导入失败：不是有效的字体文件`（`fonts_import_failed` 或 `fonts_import_failed` 变体）。`[C]`
- 字体库管理：菜单 → `管理字体` → `FontLibraryDialog`（S10-06）。`[C]`
**iOS 注意**：iOS 不能像 Android 一样在运行时直接注册任意字体文件用于 SwiftUI `Font`（可用 `CTFontManagerRegisterFontsForURL` 注册进程内字体，再按 PostScript 名使用）；文字子页的“类目字体/字号/颜色覆盖”要落到统一 Typography 环境；`跟随系统` 与6档字号、类目覆盖优先级要明确（Android：类目覆盖会禁用全局跟随系统）；颜色选择是 HSV（见 S10-07），不是 HSL；预览必须是真实聊天组件。`[V]` 全部视觉/字体渲染差异；`[?]` 全局提示文案、字体多选。
**确认状态**：`[C]`；`[V]`；细节 `[?]`。

---

## S10-05 字体选择菜单（TypefacePicker）

**截图**：`10-05-theme-editor-font-menu.png`（P1：点击字体行后菜单：`系统默认`（选中带勾）+ 已导入字体列表 + 分隔线 + `添加字体`（PlusCircle）+ `管理字体`（Settings）；列表超长可滚动（最大高 280dp））。
**入口**：文字 tab 任一有类目的子页（我的发言/回复文字/界面文字）→ 字体行。`[C]`
**布局/行为**：`AppMenu`（默认宽 208dp）；内容可滚动（`heightIn(max=280.dp)`）：首项 `系统默认`（未选字体时带勾）；已导入字体若干（选中当前带勾）；分隔线；`添加字体`（打开文件选择器导入并应用）；`管理字体`（打开字体库对话框）。选中某字体：关菜单、应用该字体到当前类目（`onSelect(id)`），即时预览；选 `系统默认`：清空该类目字体（`onSelect(null)`）。`[C]`
**iOS 注意**：菜单内滚动列表（max 280pt）+ 底部两个动作；系统默认/已导入/添加/管理四段结构；添加字体失败提示；iOS 需注意导入字体的 PostScript 名与显示名（显示名可用文件名/内部名）。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S10-06 字体库对话框与移除确认

**截图**：`10-06-font-library.png`（P1：标题 `自定义字体`；空态提示 `支持 TTF / OTF，可一次导入多个`；每行：字体显示名 + 预览行（`字体预览 · The quick brown fox 0123`）+ 右侧删除圆钮；**底部**居左/靠左的关闭圆钮）；变体：`10-06-font-library-list.png`（P1：已导入多个字体）、`10-06-font-library-empty.png`（P2 空态）、`10-06-font-remove-confirm.png`（P2：确认框标题 `移除`；说明=字体显示名；确认 `删除`（主题色，非红，`destructive` 未设）；取消）、`10-06-font-library-dark.png`（P2）。
**入口**：字体菜单 → `管理字体`。`[C]`
**布局/行为**：全宽 `Dialog`（`usePlatformDefaultWidth=false`；卡片左右各留 16dp；最大高 560dp、`card` 底、24dp 圆角、内边距 16dp、内容整体可滚动）：标题 `自定义字体`（`titleMedium`）；若字体为空：`支持 TTF / OTF，可一次导入多个`（`bodyMedium`；用 `fonts_empty_hint`；`fonts_empty`“还没有导入字体”未用于此空态）；字体行（`Row` SpaceBetween）：左列 `显示名\n预览行`（`bodyMedium`），右 `Trash` 圆钮（`danger`，`contentDescription=移除`）；列表之后是 `Close` 圆钮（`action_close`，靠左，放在卡片底部，**不是**右上角）；点击删除 → `AppConfirmDialog`：标题 `移除`、说明=字体显示名、确认 `删除`（未设 destructive → 主题色）、取消；确认后移除字体、从所有类目解绑并删除字体文件；取消不变。`[C]`
**iOS 注意**：字体库为空时要有导入提示；移除要确认（删除字体文件并解除引用）；管理对话框与导入/选择菜单不是同一层；iOS 字体注册/注销（`CTFontManagerUnregisterFontsForURL`）与预览；"可一次导入多个"在 Android 实际导入流程是否支持多选待确认（`[?]`）。`[V]` 全部视觉/文案。
**确认状态**：`[C]` 结构；`[V]`；文案细节 `[?]`。

---

## S10-07 自定义文字颜色选择器（HSV 菜单）

**截图**：`10-07-theme-editor-color-picker.png`（P2：点击“当前预览文字色”色块后右对齐菜单：2D 饱和度/明度渐变方块（136dp 高、圆角 8dp、指针环）、色相条（28dp 高、胶囊）、当前色 22dp 圆 + `#RRGGBB` + `保存` 胶囊）。
**入口**：文字 tab 类目子页 → 开启“自定义颜色” → 点色块。`[C]`
**布局/行为**：`AppMenu(alignEnd=true, width=320.dp)`（菜单内 8dp 内边距、纵向间距 8dp）：2D 面板（横轴 Saturation 0–1，纵轴 Value 1–0；拖动更新）；色相条（横轴 Hue 0–360）；底部行：22dp 当前色圆 + hex 文本（`#` + 6 位大写）+ `保存` 胶囊（选中态主题色）；**点保存才应用**（`onConfirm(selected)` 更新该明暗的自定义色）并关菜单；点外部关闭不保存；拖动即时更新选中色预览但不改草稿。`[C]`
**iOS 注意**：iOS 用自绘 HSV 取色（`ColorPicker` 系统控件样式/交互不同，且无法嵌入菜单；可用自定义 popover）；保存才生效；注意 HEX 显示大写 6 位；hue/sat/val 与 HSL 的转换要一致；深色下取色器本身用固定颜色不随主题。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S10-08 主题编辑器：界面 tab（面板参数）

**截图**：`10-08-theme-editor-effects.png`（P1：`面板不透明度` 滑杆（含 清透/厚重 刻度，值显示）；`亚克力效果（推荐）` 开关 + `亚克力强度` 滑杆（25%/75% 刻度）；`应用主题色` 开关 + `主题色浓度` 滑杆；`高级选项` 折叠行）；变体：`10-08-theme-editor-effects-acrylic-off.png`（P2：关闭亚克力 → 强度滑杆禁用/置灰；无实时模糊设备显示“当前设备无法实时模糊…”提示）、`10-08-theme-editor-effects-accent-on.png`（P2：开启应用主题色）、`10-08-theme-editor-effects-advanced.png`（P1：展开高级选项：表头 `不透明度 / 亚克力效果 / 主题色` + 8 行控件矩阵，每行 3 个复选方框）、`10-08-theme-editor-effects-dark.png`（P2 深色预览）。
**入口**：主题编辑器 → `界面`。`[C]`
**布局/行为**（`PanelControls` + `AdvancedControlOptions`；在 `EFFECTS` tab 内，上下滚动限高见 §0）
1. `面板不透明度`（`theme_base_opacity`）：滑动 0..1；刻度 50%（`清透`）/85%（`厚重`）；值显示：默认值 `默认`（`theme_slider_default`）或 `清透/厚重 N%` / `N%`。控制 `panels.opacity`（悬浮表面不透明度）。`[C]`
2. `亚克力效果（推荐）` 开关（`floating_glass_title + " " + theme_recommended`；`panels.acrylicEnabled`）；开启后 `亚克力强度` 滑杆（`theme_acrylic_strength`，0..1，默认 25%；刻度 25% `清透` / 75% `厚重`；`enabled=acrylicEnabled`；值显示同上）；若开启但设备不支持实时模糊（Android <12）：显示说明 `当前设备无法实时模糊（需 Android 12 及以上）。悬浮控件仍可调整混色和底色不透明度。`（`floating_glass_note_fallback`）。`[C]`
3. 分隔线；`应用主题色` 开关（`theme_apply_accent`；`panels.accentEnabled`）；`主题色浓度` 滑杆（`theme_panel_accent_opacity`；0..`MaxPanelAccentOpacity`；`enabled=accentEnabled`）。`[C]`
4. 分隔线；`高级选项` 折叠行（标题 `titleSmall` + 上下箭头）：展开 → 表头行（左空白占位，随后三列 `不透明度` / `亚克力效果` / `主题色`，`labelMedium` 居中）；8 行控件（`InterfaceControl.entries` 顺序：输入框、输入扩展面板、侧边栏、弹出菜单、回到底部按钮、用户消息气泡、对话大纲、侧边栏底部按钮）；每行：控件名（`bodyMedium`，占 1.4 权重）+ 三个 `SimpleCheckbox`（分别控制该控件是否使用 不透明度 / 亚克力 / 主题色；`checked=effects.usesOpacity(control)` 等；“亚克力”列在 `acrylicEnabled=false` 时禁用，“主题色”列在 `accentEnabled=false` 时禁用）；勾选即改面板配置并在预览生效（例如侧边栏/菜单/输入框/气泡/大纲的玻璃/底色/强调色）。`[C]`
- 所有滑杆/开关即时改变预览并保存在草稿 `panels`，最后随“保存”一起提交（`store.saveCustomTheme` 的 `panels`）；关闭不保存则丢弃。`[C]`
**iOS 注意**：Android 的亚克力/实时模糊是 Haze + Android 12 RenderEffect；iOS 用 `.ultraThinMaterial`/`UIVisualEffectView` 或 Metal/CoreImage 自定义模糊；面板不透明度/亚克力强度/主题色浓度的语义要在 iOS 设计里给出近似实现，保持“面板/输入框/侧边栏/菜单/按钮/气泡/大纲/抽屉底栏”8 个控件的三列矩阵开关（可先实现为整体预设+矩阵但语义保持一致）。高级选项默认折叠；`应用主题色` 关闭时第三列禁用；`亚克力` 关闭时第二列禁用；无实时模糊时显示回退说明。`[V]` 全部视觉/模糊效果/矩阵；`[?]` iOS 对“亚克力强度”的映射与性能。
**确认状态**：`[C]`；`[V]`；`[?]` iOS 模糊映射。

---

## S10-09 会话壁纸编辑器（ConversationWallpaperEditor）

**截图**：`10-09-conversation-wallpaper-crop.png`（P1：标题 `编辑聊天壁纸`；仅 `裁切/调节` 两个 tab；无明暗切换、无文字/界面 tab；`保存`）；变体：`10-09-conversation-wallpaper-adjust.png`（P1：调节 tab：6 工具 + 对比原图）、`10-09-conversation-wallpaper-menu.png`（P2：更多 → `使用全局壁纸`（danger））、`10-09-conversation-wallpaper-empty.png`（P2：当前会话无壁纸 → 裁切 tab 显示 `选择壁纸`；预览用全局？——会话无自定义时 `current=null`，编辑器初始显示选择壁纸/全局背景？`[V]`）、`10-09-conversation-wallpaper-dark.png`（P2）。
**入口**：输入面板“对话设置” → `当前聊天壁纸` → `设置壁纸`（仅当前会话已落库；新对话提示 `发送第一条消息后可设置` 且按钮不显示）；或从？无其他入口。关闭/保存仅作用于当前会话。`[C]`
**布局/行为**
- 与主题编辑器同一 `ThemeEditorLayout`，`showInterfaceTab=false`、`textEditor=null`：tab 仅 `裁切`/`调节`；标题 `编辑聊天壁纸`；顶栏 `X` / `保存`；预览为聊天样例（带当前会话壁纸设置与全局主题/字体/面板参数——`ConversationWallpaperEditor` 用 `ThemeEditorStateController(initialTab = if (current != null) ADJUST else CROP)`；`previewTheme` 传入全局主题/字体包装（`ThemeChatSample` 显示真实主题）；`onCommit` 调 `vm.saveConversationWallpaper(conversationId, state)`；`onDismiss` 关 overlay）。`[C]`
- 无会话自定义壁纸（current=null）：初始 tab `裁切`，`hasWallpaper` 取决于 `currentWallpaper.active`（全局壁纸是否存在）；若全局有壁纸，可能显示全局壁纸并可裁剪？代码 `currentWallpaper = LocalWallpaper.current`（在 `ChatScreen` 中调用编辑器时 `current=conversationWallpaper`，但编辑器内部 `currentWallpaper` 形参接收什么？`ConversationWallpaperEditor(current = conversationWallpaper...)`；`WallpaperEditDialog(currentWallpaper = state)` where state = `current?.toWallpaperState`? Let me not overstate: `[?]` 未设会话壁纸时的预览基底需截图确认（可能是全局壁纸或纯色）。`[V]`/`[?]`。
- 更多菜单：`使用全局壁纸`（`conversation_wallpaper_use_global`，危险色）→ 移除会话壁纸（回全局）；`移除壁纸` 在会话编辑器不出现（用“使用全局壁纸”）。
- 保存：写入会话壁纸（新裁切/调色/面板？——会话只保存壁纸外观，不保存面板/字体；`onCommit` 签名仅 `(path, appearance, panels, recropped)` 但 `ConversationWallpaperEditor` 的 `onDismiss`/`onCommit` 见 `CustomThemeEditor.kt` 156-200：`onCommit` 调 `vm.saveConversationWallpaper(conversationId, state)`，其中 state 只含壁纸路径/外观；面板参数不随会话保存）。`[C]` 结构。
**iOS 注意**：会话壁纸是全局主题之外的 per-conversation 覆盖：入口只在“对话设置”面板；编辑器不提供文字/界面设置（用全局），不提供明暗切换；关闭/保存只影响当前会话；`使用全局壁纸` 清空覆盖；预览应带全局主题+当前会话壁纸。`[V]` 未设会话壁纸时的预览、实际保存后的聊天页/抽屉/分享图是否带上会话壁纸（分享图已按当前会话壁纸取，见 06）。
**确认状态**：`[C]`；`[V]`；初始基底 `[?]`。

---

## S10-10 主题编辑器宽屏并排布局

**截图**：`10-10-theme-editor-sidebyside.png`（P2：窗口宽 ≥680dp 或（≥580 且横屏）：预览左、工具右并排；工具宽 ≤360dp；无纵向滚动条）。
**入口**：大屏/横屏打开主题编辑器。`[C]`
**布局/行为**：`sideBySide = maxWidth >= 680.dp || (maxWidth >= 580.dp && maxWidth > maxHeight)`；Row：预览 `weight(1f)` 填满高 + 工具列（宽 `toolsWidth=min(360, maxWidth*0.48)`，右侧 12dp）；工具列内：`toolContent weight(1f).verticalScroll`（可滚）+（文字 tab 时）子 tab 行 + tab 行；预览填满剩余高度（居中或底部对齐视 `sideBySide`）。`[C]`
**iOS 注意**：iPad 横屏/大窗用左右分栏，竖屏/手机用上下；断点按窗口宽度/宽高比（680 / 580+横屏）实现；工具列内部滚动、预览不滚（或可滚 `ThemeChatSample` 非裁切时）。`[V]` 各尺寸下预览比例与工具可用性。
**确认状态**：`[C]`；`[V]`。

---

## 模块 10 待截图确认清单

- `[V]` 两个编辑器的整体：全屏背景、顶栏、预览（真实聊天样例在明/暗、有无壁纸、自定义字体/颜色下）、tab/子 tab；手机竖屏、横屏、平板并排；保存可用/禁用/保存中；返回与 X 丢弃草稿不确认。
- `[V]` 裁切：无壁纸/有壁纸/新选图；裁剪框与网格；拖动/缩放/双击复位；翻转；复位；更多菜单（移除壁纸/使用全局壁纸）；保存后文件与预览；`[?]` 原图缺失/解码失败的提示。
- `[V]` 调节：6 工具的真实标签与值（尤其“模糊”工具是否显示“亚克力效果”`[?]`）；范围与中值吸附；按住对比；无壁纸时只有“选择壁纸”。
- `[V]` 文字：4 子页内容、6 档字号、跟随系统/类目覆盖的禁用与提示、自定义颜色开/关、色块、高级选项展开、字体菜单、导入失败、字体库空/列表/移除确认、取色器（HSV 两轴 + hex + 保存）。
- `[V]` 界面：两把滑杆（面板不透明度、亚克力强度）+ 两开关；无实时模糊设备上的回退说明；高级矩阵 8 行 × 3 列复选（禁用列）；勾选后面板/气泡/菜单/侧栏预览变化。
- `[V]` 会话壁纸编辑器：仅两 tab、标题、菜单“使用全局壁纸”、无会话壁纸时的初始预览；保存后聊天页/抽屉/分享图是否带上；`[?]` 初始基底。
- `[?]` iOS 的亚克力/模糊实现与参数映射；字体导入/注册机制；Dynamic Type 与 6 档字号/类目覆盖的兼容；这些是平台差异，需在实现前由 lead 确认降级策略。
- 以上视觉均需真机截图；颜色/字体/壁纸组合多，建议每组至少拍“浅色+深色”各一张，并在有壁纸 + 自定义字体/颜色下再拍一张。
