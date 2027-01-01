# 02 启动与首次引导（模块 00，截图前缀 `00-`）

> 对应源码：`MainActivity.kt`、`res/values/themes.xml`、`res/values/colors.xml`、`ui/RootScreen.kt`、`ui/onboarding/OnboardingScreen.kt`、`OnboardingPages1–3.kt`、`OnboardingController.kt`、`OnboardingFeedback*.kt`、`OnboardingStateMachine.kt`。
> 从这里开始，每个条目按「截图 / 入口 / 布局 / 控件与状态 / iOS 注意 / 确认状态」组织。若截图名带“（变体）”表示另拍见清单。

## 0. 总览：首启流程与状态机

```
App 冷启动
  └─ 系统 Splash（Theme.SimpleChat.Splash）→ 交叉淡出 320ms
      └─ RootScreen 读 SettingsStore
          ├─ onboardingComplete == false → OnboardingScreen（本次只走这一个根）
          │     WELCOME → KEY ──(验证成功)──→ MODEL → BACKUP → THEME → FEATURES → finish()
          │                 └─(稍后输入)──────────────────→ BACKUP
          │                 回退：KEY→WELCOME；MODEL→KEY；BACKUP→有 key 时 MODEL 否则 KEY；THEME→BACKUP；FEATURES→THEME
          │     KEY 页内切到 BACKUP 的条件：key 为空或点“稍后输入”；清理 key 时若在 MODEL 页会被状态机送回 KEY
          └─ onboardingComplete == true → ChatRootContent（CHAT，见 03）
```

- `OnboardingStep` 枚举顺序：`WELCOME`、`KEY`、`MODEL`、`BACKUP`、`THEME`、`FEATURES`（`OnboardingController.kt`）。`[C]`
- 进度指示只对后 5 步计数（`current = step.ordinal`，`stepCount = 5`），语义文案为 `第 %1$d 步，共 %2$d 步`。`[C]`
- 引导页不走 `SettingsPage`、不写草稿；中途杀进程后重新进入会回到 `WELCOME`（`OnboardingController` 只是 `remember`，非 `rememberSaveable`；文件注释明确“与旧实现一致”）。`[C]`——iOS 是否要保留“中断即重来”还是持久化进度，是产品决策 `[?]`。
- 完成时写入顺序（`finish()`）：非空 key → `setProvider(DEEPSEEK, 默认 base, selectedModel)` → `setApiKey`；随后 `setAccentColor`、`setCrossChatMemory`、`setThinkingDisplay`，最后 `setOnboardingComplete()`；`RootScreen` 观察到后切到聊天。`[C]`

---

## S00-01 系统启动画面（Splash）

**截图**：`00-01-splash-cold.png`（冷启动；需录屏抽帧，模拟器启动时序难抓可标 P2）；深色不适用（系统 splash 固定浅色底）。
**入口**：冷启动（`savedInstanceState == null`）；热启动/后台恢复不出 Splash。`[C]`
**布局**：系统 SplashScreen API：背景色 `#FFF3F5F8`（`colors.xml` 的 `splash_background`），中央为应用启动图标（`@mipmap/ic_launcher`，即 Simple Cat 自适应图标）；无文字、无进度条。`[C]` 尺寸由系统主题决定 `[V]`。
**行为**：不调用 `setKeepOnScreenCondition`（不等待设置/首帧/壁纸）；首帧就绪即退出；退出时把 splash view 以 320ms `DecelerateInterpolator` 淡出后移除（`SplashExitFadeMs=320`）。`[C]`
**iOS 注意**：iOS 用 Launch Screen（Info.plist `UILaunchScreen` / storyboard）复刻：浅色 `#F3F5F8` 底 + 居中 Simple Cat 图标；iOS 不允许自定义启动动画时长，系统会自行切换。**不要**在 iOS 用首屏逻辑阻塞启动；聊天页应先渲染再异步读设置/预载壁纸（Android 明确不 hold splash）。`[V]` 图标在 iOS 启动屏上的实际大小/安全区。
**确认状态**：背景色/图标/320ms 淡出为 `[C]`；启动屏在真机上的实际观感为 `[V]`；该截图优先级 P2（可用录屏替代）。

---

## S00-02 冷启动到首屏的交接（可选，动效证据）

**截图**：`00-02-cold-start-crossfade-mid.png`（录屏抽帧；P2，仅在需要验证“不白屏/不黑屏”时拍）。
**入口**：冷启动 splash 淡出期间。`[C]`
**布局/行为**：Splash 之下已绘出首屏（首次安装为引导 WELCOME；已完成引导为聊天页/历史抽屉预热前的空白壳）。`RootScreen` 先等 `settingsStore.flow` 首次值（`onboarding == null` 时直接 return，不绘制）；首次值到达前无内容，但 Splash 仍在淡出。壁纸异步预载，慢时随后淡入。`[C]`
**iOS 注意**：Launch Screen 与 SwiftUI 首屏之间要避免闪白/闪黑：保持 Launch Screen 背景色与 App 根背景一致（`#F3F5F8` 浅色，深色首屏若系统外观为暗色需评估是否改用 `systemBackground` 或 Assets 动态色；Android 目前固定浅色 `[?]`）。设置读取应同步/极快（UserDefaults）再决定首屏，避免先闪一下引导再跳聊天。`[V]`
**确认状态**：`[C]` 时序；`[V]` 实际有无闪屏、壁纸淡入节奏。

---

## 引导页公共外壳（所有 S00-03…S00-09 共用）

**布局（`OnboardingScreen.kt` + `OnboardingPages1.kt`）**
- 根 `Box` 铺 `MaterialTheme.colorScheme.background`（浅色为 `pageBackground` 白，深色为 `#0F0F10`）；`Column` 填满 + `systemBarsPadding` + `imePadding` + 点空白收键盘；不显示状态栏遮罩/导航栏自绘。
- 顶栏 `OnboardingTopBar`：高 56dp，左右 8dp；左侧 48dp 位置放返回圆钮（仅当前步不是 WELCOME 时显示，图标 `ChevronLeft` 22dp；`busy` 时禁用）；中间为进度胶囊行（5 段，高 6dp、圆角 50%、段间距 6dp；当前段宽 24dp，其余 8dp；`i <= current` 用主题色，其余 `colors.outline`；宽/色均有 260ms 动画；无障碍朗读“第 N 步，共 5 步”）；右侧 48dp 占位。
- 中间 `AnimatedContent`：按步骤 ordinal 方向左右滑（260ms），页面主体是可滚动 `PageColumn`（左右 16dp、上 8dp、下 24dp，`verticalScroll`）。
- 页头 `PageHeader`：`titleLarge`（约 20.4sp Bold）标题 + 可选说明（`bodyMedium`、`onSurfaceVariant`）+ 与内容间隔 24dp。
- 底部固定操作区：左右 16dp、上 8dp、下 8dp。主按钮 `PrimaryAction` 全宽、最小高 48dp、胶囊（`PillShape`）；主色由调用方传（THEME/FEATURES 用当前所选主题色，其余为默认 primary）。按钮内容：可选 18dp 加载环（`loading` 时）+ `titleSmall` 文案 + 可选 18dp 尾部图标。KEY 页下方另有一个 48dp 最小高的次级文字按钮（“稍后输入，配置其他 API”），其余页该位置留空（高度仍保留）。`[C]`
- 状态区 `StatusArea`：全宽、最小高 48dp（错误/验证/进度出现或消失时上方控件不跳动）、顶部 8dp；`liveRegion=Polite`（TalkBack 自动播报），内容多条时间距 8dp。`[C]`
- 返回键：`BackHandler(enabled = step != WELCOME && !busy) { previous() }`；`previous()` 会先清错误再回退；`busy` 时返回键不生效。`[C]`
- 键盘：KEY 页输入时由 `imePadding` 顶起，可滚动。`[C]`
- 引导页没有“跳过全部”按钮，只有 KEY 页的“稍后输入，配置其他 API”以及 BACKUP 的“跳过”。`[C]`

**iOS 注意**
- 用 `TabView`/自定义 `ZStack` 做步骤切换时保留左右方向与 260ms；返回手势：从右缘返回 = 上一步，但 `busy` 时禁用；WELCOME 上禁用返回手势（避免退出 App）。
- 进度胶囊与“当前步”高亮必须与步骤枚举绑定；不要用 `PageTabViewStyle` 自带的圆点（样式不同）。
- 底部按钮位置在每页固定（“主按钮 + 次级位”预留），防止键盘/状态文案造成跳动；iOS 用 `safeAreaInset(edge: .bottom)` 固定底栏。
- 首次引导不要求用户登录；API Key 可稍后填。**不要**在 iOS 加“隐私政策勾选”等 Android 没有的步骤。

---

## S00-03 WELCOME（欢迎页）

**截图**：`00-03-onboarding-welcome.png`；变体：`00-03-onboarding-welcome-dark.png`（P1 深色）、`00-03-onboarding-welcome-en.png`（P1 英文，“Get started”）。
**入口**：首次安装（`onboardingComplete=false`）且未开始任何步骤；或从 KEY 返回。`[C]`
**布局**：`WelcomePage`：全屏可滚动 `Column`（左右 16dp、上下 24dp，水平/垂直居中）。顶部 56dp `MessageSquare` 图标（主题色）→ 24dp 间距 → 标题 `欢迎使用 SimpleChat！`（`titleLarge` 居中）。`[C]`
**控件与状态**
- 顶栏：无返回、无进度胶囊（只显示两侧 48dp 占位）。`[C]`
- 底部主按钮：`开始设置` + 尾部 18dp `ChevronRight`；主题色底白字；点击 → KEY。`[C]`
- 无输入、无错误、无次级按钮。`[C]`
- 图标为线性 `MessageSquare`（非 Simple Cat；Simple Cat 只用于空态/图标风格/分享图/主题预览）。`[C]`
**iOS 注意**：内容要能在小屏/横屏/大字号下滚动；图标可用 SF Symbol `message` 或内嵌图标；不要放额外欢迎文案/第三方登录。`[V]` 标题换行与图标视觉大小、按钮圆角。
**确认状态**：结构与文案 `[C]`；实际字号/间距观感、深色与英文变体 `[V]`。

---

## S00-04 KEY（输入 DeepSeek API Key）

**截图**：`00-04-onboarding-key-empty.png`（主）；变体：`00-04-onboarding-key-invalid-format.png`、`00-04-onboarding-key-verifying.png`、`00-04-onboarding-key-rejected.png`（`[?]` 需无效/被拒 Key 与网络）、`00-04-onboarding-key-filled.png`（P1）、`00-04-onboarding-key-dark.png`（P1）、`00-04-onboarding-key-en.png`（P1）。
**入口**：WELCOME 点“开始设置”；或 MODEL 页清空 Key 自动回 KEY；或从 MODEL 返回。`[C]`
**布局**：`PageColumn` → `PageHeader(title=输入您的 DeepSeek API Key, description=API Key 将加密后保存在本机，不会上传到 SimpleChat)` → 单行密码输入胶囊 → `StatusArea`（48dp 最小高）→ “没有 API Key？前往获取 ›”链接行 → 底部主按钮。`[C]`
**控件与状态**
- 输入框：`BasicTextField`，单行、密码掩码（`PasswordVisualTransformation`）、`KeyboardType.Password`、IME 动作 Done；空时占位 `sk-…`（`placeholder` 色）；背景 `fieldBackground`，1dp 边框：默认 `colors.outline`，有错误时 `MaterialTheme.colorScheme.error`（即 danger）；`titleSmall` 标签的无障碍描述为“DeepSeek API Key”；高 ≥48dp、圆角 50%、左右 16dp、上下 12dp；输入时 `busy` 禁用；输入变化立即清错。`[C]`
- 错误态：`StatusArea` 内 `bodySmall` 红色文字（左右 16dp）。两种文案：本地格式校验失败 `请检查 Key 格式，确认以 sk- 开头且只包含英文字符`；请求被拒 `验证失败，请检查 Key、账户状态和网络连接`。`[C]`
- “没有 API Key？前往获取”行：主题色 `bodyMedium` + 16dp `ChevronRight`，最小高 48dp，整行可点，打开 `https://platform.deepseek.com`（外部浏览器/App）。`[C]`
- 主按钮：空闲 `验证并继续`（主题色底白字）；`busy` 时 `正在验证…` + 18dp 加载环，禁用；验证成功自动进入下一步（有 key → MODEL；无 key → BACKUP）。`[C]`
- 次级按钮：`稍后输入，配置其他 API`，主题色 `bodyMedium`，48dp 高；`busy` 时禁用；点击清空 key/错误并跳到 BACKUP。`[C]`
- 校验规则（`verifyKey()`）：`key` 必须以 `sk-` 开头、长度 ≥12、所有字符码位在 `0x21..0x7e`；否则本地报错不发请求。通过后请求 DeepSeek 默认 Base URL 的 `/models` 做可用性验证（key 会 trim）；成功才前进。`[C]`
- 返回：回 WELCOME；`busy` 时禁用。键盘 Done 等同点主按钮。`[C]`
**iOS 注意**
- 输入用 `SecureField` 或自定义 `UITextField`（`isSecureTextEntry`）以支持粘贴与掩码；**不要**用密码自动填充强提示（保存 Key 到 Keychain 是应用行为，与系统密码填充不同）；建议 `textContentType = .password` 或 `.oneTimeCode` 避免 iOS 弹“保存密码？”——具体体验 `[V]`。
- 校验规则必须与 Android 一致（`sk-`、≥12、可见 ASCII）；校验失败不要关页；提交中禁用输入、返回、次级按钮。
- 键盘弹出时页面可滚动，主按钮与“稍后输入”不被遮挡（`imePadding` 等价）。`[V]`
- 真实粘贴长 Key 时 `SecureField` 可能只显示首尾；这是 iOS 系统行为，验收以“可粘贴、可提交、错误文案可见”为准。

---

## S00-05 MODEL（选择常用模型）

**截图**：`00-05-onboarding-model-flash.png`（默认：Flash 选中）；变体：`00-05-onboarding-model-pro.png`（P1 点选 Pro）；`00-05-onboarding-model-dark.png` / `-en.png`（P1）。
**入口**：KEY 验证成功；或 BACKUP“下一步/跳过”之前的返回（有 key 时 BACKUP 返回 MODEL）。`[C]`
**布局**：`PageColumn` → 页头 `选择常用模型` → 两个模型选项卡纵向排列（间距 12dp）→ 24dp 间距 → 小字说明 `之后可随时在 ✨ 菜单切换模型并调整思考强度`（`bodySmall`、`onSurfaceVariant`）。底部主按钮 `下一步`。`[C]`
**控件与状态**（顺序固定：**Pro 在上、Flash 在下**，与 controller 的 MODEL_IDS 顺序相反）
1. **Pro**：id `deepseek-v4-pro`；名称 `Pro`（`titleMedium`）；说明 `适合复杂文本任务。联网需启用独立搜索 API。`（`bodyMedium`）。
2. **Flash**（默认选中）：id `deepseek-flash`；名称 `Flash`；说明 `支持识图、内置联网搜索和读链接。`。`[C]`
- 每个选项：整行可点（单选 `Role.RadioButton`），圆角 `MenuShape`（18dp）、1dp 边框（选中主题色/未选 `outline`）、选中时 `capsuleSelected` 底；左侧 20dp 单选图标：选中 `CircleCheck`（主题色）/未选 `Circle`（`placeholder`）；中间 `Column` 名称 + id（`labelMedium`、`onSurfaceVariant`）+ 8dp 间距 + 描述；内边距 16dp。`[C]`
- 选中即保存到向导状态；没有“确定”按钮；点 Pro 后底部 `下一步` 仍可用。`[C]`
- 底部主按钮 `下一步` → BACKUP。无次级按钮（保留空位）。返回 → KEY（如果 key 被清空，状态机会送回 KEY）。`[C]`
**iOS 注意**：用自绘单选行而不是 `Picker`；保留 id 小字（它是用户可识别的模型标识，也方便排查）；两个选项必须保持 Pro 在上；不要加“跳过模型选择”。默认进入时 Flash 选中。`[V]` 高字号/英文下两个选项的高度与换行。
**确认状态**：顺序、文案、状态 `[C]`；实际卡片高度与选中对比 `[V]`。

---

## S00-06 BACKUP（导入备份）

**截图**：`00-06-onboarding-backup-idle.png`（主）；变体：`00-06-onboarding-backup-importing.png`（进度/读取中）、`00-06-onboarding-backup-imported.png`（完成）、`00-06-onboarding-backup-error.png`（`[?]` 用坏文件/损坏包）、`00-06-onboarding-backup-dark.png` / `-en.png`（P1）。
**入口**：MODEL 点“下一步”；或 KEY 点“稍后输入，配置其他 API”；或 THEME 返回。`[C]`
**布局**：`PageColumn` → 页头 `导入您的备份` + 说明 `支持 SimpleChat、Chatbox、DeepSeek 官方 ZIP 备份` → 48dp 间距（页头自带）→ “选择备份文件”上传行（最小高 56dp、圆角 `MenuShape` 18dp、1dp `outline` 描边、左右 16dp/上下 12dp；左 20dp `Upload` 图标、文字 `titleSmall`、右 18dp `ChevronRight`）→ `StatusArea`。底部主按钮 + 无次级。`[C]`
**控件与状态**
- 上传行：未导入文案 `选择备份文件`；已导入后变 `导入其他备份`；`busy` 时整行禁用、图标/文字 `placeholder`；点击打开系统文件选择器（`OpenDocument`，MIME `*/*`）。`[C]`
- 读取中（`busy && progress == null && pendingFile == null`）：`StatusArea` 内无限循环 `LinearProgressIndicator`（高约 4dp、圆角 50%、轨道 `outline`、前景主题色）+ 文案 `正在读取文件…`（`bodySmall`、`onSurfaceVariant`）。打开文件后先复制到 cache 临时文件，再弹“导入方式”对话框。`[C]`
- 导入中（`progress != null`）：确定进度条（0–1）+ 文案 `正在导入… N%`；**0% 不显示百分比**（`progress > 0f` 才显示），否则显示无限进度条 + `正在导入…`（`import_working`）。`[C]`
- 完成（`imported=true`）：`StatusArea` 一行：主题色 `CircleCheck` 18dp + 间距 8dp + `备份导入完成`（`bodyMedium`、`onSurface`）。主按钮由“跳过”（tonal 浅底）变为“下一步”（主色）。`[C]`
- 错误：`StatusArea` 显示 `导入失败：<原因>`（`bodySmall`、`danger`）；`busy=false` 后主按钮恢复可用（未导入则为 tonal “跳过”）。`[C]`
- 主按钮（未 busy）：未导入时 `跳过`（tonal：`capsuleSelected` 底、主题色文字；空内容时 `placeholder`），已导入时 `下一步`（主色）；点击清错并前进 THEME。`[C]`
- 返回：回 MODEL（有 key）或 KEY（无 key）；`busy` 时禁用返回键；解析期间不可取消导入。`[C]`
- 导入方式对话框与选中逻辑见 S00-07；导入结果统计会写入后续“数据管理”的状态区，不进本页。`[C]`
**iOS 注意**：用 `.fileImporter`（允许 `.zip/.json/.data` 或 `[.data]`，对应 Android `*/*`，具体类型建议 `.item`）；拷贝到临时目录后弹方式选择；大文件读取要显示不确定进度；导入用后台任务 + 进度（可复用 Rust FFI 的 plan/import 流程，详见 `docs/IOS.md` 阶段 5）。完成前不要切走；失败给出原因并可重试选择其他文件。`[V]` 系统文件选择器样式不强求一致；本页状态条出现的“占位高度不跳动”要在 iOS 上保留（固定 48pt 状态区）。
**确认状态**：流程/文案/状态 `[C]`；进度条/完成行的视觉、错误文案宽度、文件选择器返回行为 `[V]`。

---

## S00-07 导入方式对话框（ImportModeDialog）

**截图**：`00-07-onboarding-import-mode-dialog.png`（主；默认选中“增量”）；变体：`00-07-onboarding-import-mode-rename.png`（P2）。
**入口**：BACKUP 页选中文件、文件已复制到临时目录后自动弹出（`showImportModes=true`）。`[C]`
**布局**：居中 `Dialog`；卡片 `ContainerShape`（24dp）圆角、`colors.card` 底、`Column` 可滚动、上下 8dp；标题行 `导入方式`（`titleMedium`，左右 20dp、上下 12dp）；三行单选（每行最小高 48dp、左右 20dp、上下 12dp；左 20dp `CircleCheck`/`Circle`，间距 12dp，`bodyMedium` 文案）；底部右对齐文字按钮 `取消`（`onSurfaceVariant`）和 `开始导入`（主题色），高 ≥48dp、左右 16dp、上下 12dp。`[C]`
**选项（固定顺序）**：`增量（只导入本机没有的对话）`（默认选中 MERGE）/ `覆盖同名（同名对话替换为本包内容）`（REPLACE_SAME）/ `同名新命名（两条都留，新的加「副本」后缀）`（RENAME）。`[C]`
**行为**：点行只切换选中，不关闭；`开始导入` → 关闭弹窗 → 进入导入进度（`busy` 等）；`取消` / 点外部 / 返回 → 关闭并删除已选临时文件、取消读取状态；`busy` 不会在弹窗期间出现（弹窗前只是复制到 cache）。`[C]`
**iOS 注意**：这是“选文件后立刻要选策略”的二次确认，建议用自绘居中卡片（或 `.confirmationDialog`，但 Android 的默认选中与三行说明更接近自绘）。选择不立即提交；外部点击要清理临时文件（iOS 用临时文件 + `defer` 删除）。`[V]` 实际宽度/长选项换行。
**确认状态**：`[C]`；观感 `[V]`。

---

## S00-08 THEME（选择主题色）

**截图**：`00-08-onboarding-theme.png`（默认蓝色选中）；变体：`00-08-onboarding-theme-purple.png`（P2，选其他色后底部按钮变色）；`00-08-onboarding-theme-dark.png` / `-en.png`（P1）。
**入口**：BACKUP 点“下一步”或“跳过”；FEATURES 返回。`[C]`
**布局**：`PageColumn` → 页头 `选择主题色` → `FlowRow`（每项宽 64dp，列/行间距 8dp；每项上下 8dp）；每项：48dp 圆形外环位置（选中时画 2dp `onSurface` 圆环）→ 38dp 实心圆（主题色浅/深变体）+ 选中时叠 18dp 白色 `Check`；下方 8dp 间距 + `labelMedium` 色名（选中 `onSurface`，未选 `onSurfaceVariant`，最多 2 行居中）；整项单选，语义为“<色名> 主题色”。7 色顺序：蓝、绿、红、粉、紫、棕、灰。`[C]`
**状态/行为**
- 默认选中蓝色（`AccentColor.BLUE`）；点选即时保存到向导状态、无确认；色块用当前明暗下的主题色值（浅色用 Light 值，深色用 Dark 值）。`[C]`
- 底部主按钮 `下一步`，底色 = 当前所选主题色（`selectedTheme.primary(dark)`），文字白；点击 → FEATURES。`[C]`
- 返回 → BACKUP。`[C]`
- 文案色名来自 `theme_color_*`。`[C]`
**iOS 注意**：色环与白色勾要按明暗各取色；底部按钮换色但 App 其余部分此时不重绘（主题在 `finish()` 才写入设置）——iOS 复刻时不要提前改全局主题，否则回到引导页时整页换色与 Android 不同。`[V]` 7 色在浅/深下的对比（尤其黄色不存在：只有 7 色，无黄色）。
**确认状态**：色值/顺序/状态 `[C]`；色块观感 `[V]`。

---

## S00-09 FEATURES（更多功能）

**截图**：`00-09-onboarding-features.png`（默认：跨对话记忆关、显示思考过程关）；变体：`00-09-onboarding-features-expanded.png`（P1：打开“显示思考过程”，出现“生成中/生成结束”各两行；记忆开）；`00-09-onboarding-features-dark.png` / `-en.png`（P1）。
**入口**：THEME 点“下一步”；或从聊天前的最后一步。`[C]`
**布局**：`PageColumn` → 页头 `更多功能` → `SettingsCard`（白卡/深色卡、18dp 圆角、行高 46dp）内一行开关 `跨对话记忆`（左侧无图标、`titleSmall`、右端 AppSwitch）→ 分组标签 `思考过程`（`SettingsSectionLabel`：`labelMedium`、`onSurfaceVariant`，上 24/下 8、左 4dp）→ `ThinkingDisplayControls`：`SettingsCard` 内开关 `显示思考过程`；打开后出现“生成中”分组两行单选（`全部展开` / `显示部分（最后约 4 行）`，选中右侧主题色勾）与“生成结束”分组两行单选（`保持展开` / `自动折叠`）。`[C]`
**状态/行为**
- “跨对话记忆”默认关；打开/关闭即时保存到向导状态（不写库，等 `finish()`）。`[C]`
- “显示思考过程”默认关（`ThinkingDisplaySettings.expand=false`，隐藏的 during=FULL / after=EXPAND 保留）；关时只在这一行下方不显示子选项；打开后默认“全部展开”+“保持展开”。`[C]`
- 底部主按钮 `开始聊天吧`，底色 = 所选主题色；`busy` 时禁用；点击调用 `finish()`（写 provider/key/主题/记忆/思考展示 + onboardingComplete），成功后由 Root 切到聊天（首次会看到空态）。`[C]`
- 返回 → THEME。`[C]`
**iOS 注意**：这份“更多功能”与设置页同名项共用同一套存储字段（`crossChatMemory`、`thinkingDisplay`）；iOS 需确保引导写入与设置页读写同源。首次聊天页的主题色应在进入后立即生效。`[V]` `SettingsCard`/开关行在引导页底色上的对比。
**确认状态**：`[C]`；`[V]`。

---

## 引导流程待截图确认清单（模块 00）

- `[V]` 冷启动 Splash 与首屏交接是否存在闪屏；`[V]` 深色系统下 Splash 固定浅色是否突兀（产品决策 `[?]`）。
- `[V]` 各步底部按钮/次级位在键盘弹出（KEY）、大字体、横屏下是否错位。
- `[V]` KEY 页错误文案两行时是否推挤下方链接；密码输入的可视状态；`[?]` 网络失败/被拒的文案与重试体验（需真实请求）。
- `[V]` Model 两选项在英文/大字号下的高度与截断；选中态对比。
- `[V]` Backup 的读取中/进度/完成/错误四种状态条切换时是否跳动（代码已预留 48dp 最小高）；`[?]` 坏文件错误文案。
- `[V]` ImportModeDialog 实际宽度、三行说明换行；“开始导入”是否在底部可点。
- `[V]` Theme 7 色选中环在深色/浅色下是否清晰；`[?]` 7 色下底部按钮文字对比度（白字在粉色/绿色上）。
- `[V]` Features 展开后的卡片/分组间距；开关与单选行在英文下的截断。
- 以上界面均为 **代码确认结构**；截图前不要改源码，除非产品明确要修。
