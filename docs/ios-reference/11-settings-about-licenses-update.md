# 11 设置：关于、开源许可与更新（模块 09，截图前缀 `09-`）

> 源码：`ui/settings/SettingsScreenParts10.kt`（`AboutPage` 与更新流程）、`SettingsScreenParts11.kt`（`LicensesPage`/`LicenseRow`/`LicenseDetailDialog`、`SettingsTopBar` 等）、`SettingsScreenParts13.kt`（`LinkRow`/`InfoRow`）、`UpdateDialogs.kt`、`UpdateFlowState.kt`、`Licenses.kt`、`ui/settings/SettingsScreenParts2.kt`（根页“关于”行）、`ui/common/Dialogs.kt`（`AppConfirmDialog` 风格）、`net/UpdateChecker.kt`、`docs/IOS-PORT-PLAN.md`（更新/许可证不要求 iOS 照搬 Android 安装器）。
> 权限/说明：Android 更新是下载 APK + 系统安装器；**iOS 不允许下载安装 APK/自更新**。iOS 对应做法应是跳转 App Store 或 TestFlight / 外链发布页（见 §S09-05 的 iOS 注意）；界面文案需按平台改写（`[?]` 产品/本地化决策）。

## S09-01 关于页（ABOUT）

**截图**：`09-01-about.png`（主：版本/包名/检查更新；项目（项目地址、许可证、开源许可）；诊断；AI 免责声明）；变体：`09-01-about-update-notice.png`（P2：检查更新面板关闭后 `updateNotice` 一行，如 `已清理 12.3 MB` 或“当前是 Simple Chat R 迁移版，尚未开放独立更新…”）、`09-01-about-dark.png`（P1）、`09-01-about-en.png`（P1）、`09-01-about-tablet.png`（P1）。
**入口**：ROOT → `关于 SimpleChat`；标题 `关于`（`settings_about`）。`[C]`
**布局**（自上而下；`AboutPage`）
1) 标签 `版本`；卡片：
- `InfoRow`：`版本` → `<versionName> (<versionCode>)`（当前发布构建为 `1.3.0-beta.1 (83)`，见 `android-app/build.gradle.kts` 的 `appVersionName`/`appVersionCode`；右侧值视觉 `[V]`）；
- 分隔线；`InfoRow`：`包名` → `com.simplechat.app`（`BuildConfig.APPLICATION_ID`；`[C]` 见 `android-app/build.gradle.kts` 的 `applicationId`）；
   - 分隔线；`SettingsActionRow`：`检查更新`（副标题 `当前 v<versionName>`；`enabled = !updateState.isBusy`）→ 打开检查更新弹窗 S09-05。
   - 其下（`updateNotice` 非空时）：一行 `labelSmall`、`placeholder`，左 4dp、上 8dp（缓存清理、更新通知等；如 `已清理 <大小>`）。
2) 标签 `项目`；卡片：
   - `LinkRow`：`项目地址` → 值 `https://github.com/Pokanshuu/Simple-Chat`（`ProjectUrl`；主题色/链接样式；点击系统浏览器打开）；
   - 分隔线；`SettingsNavRow`（无图标）：`许可证` → 值 `MIT`（`APP_LICENSE`）→ 打开项目许可证对话框 S09-02；
   - 分隔线；`SettingsNavRow`（无图标）：`开源许可` → 值 `N 个组件`（`licenses_count`，N = `thirdPartyLicenses.size`）→ LICENSES 页。
3) 标签 `诊断`；卡片一行：`诊断`（Info 图标，值 null）→ DIAGNOSTICS 页。
4) 16dp + 免责声明：`生成内容由模型产出，请自行判断使用。请合法使用。`（`labelSmall`、`placeholder`，左右 4dp）。`[C]`
**弹窗/附加**：检查更新的三种状态与“有新版本”在 S09-05/06/07；项目许可证在 S09-02；许可证列表在 S09-03；诊断页在 10/S08-10。`[C]`
**iOS 注意**：iOS 的“包名”可换成 Bundle Identifier（或按产品隐藏该行）；版本号来自 `CFBundleShortVersionString`/`CFBundleVersion`；项目地址可打开 Safari；检查更新在 iOS 上不应下载 APK——建议：检查到新版本后显示“前往 App Store/发布页”而非“下载并安装 APK”，或者首版隐藏更新入口并保留关于/许可/诊断。免责声明与分组顺序保留。`[V]` 全部视觉、InfoRow/LinkRow 换行（长 URL）；`[?]` iOS 更新策略与文案。
**确认状态**：`[C]`；`[V]`；iOS 更新策略 `[?]`。

---

## S09-02 项目许可证对话框（SimpleChat · MIT）

**截图**：`09-02-about-project-license.png`（P1：标题 `SimpleChat · MIT`；MIT 全文滚动；关闭）。
**入口**：关于 → 项目 → 许可证（`MIT`）。`[C]`
**布局/行为**：居中 `Dialog`（默认平台宽度；内卡片最大宽 560dp）：`card` 底、圆角 24dp、20dp 内边距：标题 `SimpleChat · MIT`（`titleMedium`）；12dp；许可证全文（`Text`、`bodySmall`、`processText`、最大高 520dp、可滚动；来自 `res/raw/simplechat_license`，即 MIT 全文）；16dp；右上/右下 `关闭`（`TextAction`，主题色？默认 `onSurface`/主色按 `TextAction` 默认；`[V]`）。点外部/返回关闭。`[C]`
**iOS 注意**：许可证全文可内嵌文本文件读取；弹窗高度要限制并内部滚动；`SimpleChat · MIT` 标题与“关闭”按钮；项目是 MIT。`[V]` 视觉/实际正文长度。
**确认状态**：`[C]`；`[V]`。

---

## S09-03 开源许可页（LICENSES）

**截图**：`09-03-licenses.png`（主：第三方组件列表：每行组件名、`版本 · 许可证`、版权；参考实现条目）；变体：`09-03-licenses-scrolled.png`（P1：列表靠后组件与参考实现）、`09-03-licenses-dark.png`（P1）、`09-03-licenses-en.png`（P1）。
**入口**：关于 → 开源许可；标题 `开源许可`。`[C]`
**布局**（`LicensesPage`；内容为静态清单 `data/Licenses.kt` 的 `thirdPartyLicenses` + `referenceCredits`）
1) 标签 `第三方组件`；卡片：每个 `LicenseRow`（点击 → 详情对话框 S09-04；行最小高 46dp，左右 16dp/上下 12dp；左列：组件名 `titleSmall`、3dp、`版本 · 许可证`（`labelSmall`、主题色）、2dp、版权（`labelSmall`、`placeholder`、最多 2 行省略）；右侧 8dp + 16dp `ChevronRight`（`placeholder`））；行间分隔线内缩 16dp。`[C]`
2) 标签 `参考实现`；卡片：`referenceCredits` 逐条文本（`bodyMedium`、`processText`、左右 16dp/上下 12dp；行间分隔线内缩 16dp）。`[C]`
**iOS 注意**：iOS 版依赖清单与 Android 不同（例如会多出 Swift/Apple 组件、少掉 AndroidX/OkHttp/Compose 等）；**不要照抄 Android 的组件清单**——iOS 应维护自己的第三方组件清单（许可/版权/链接/全文），但页面结构与交互（按组件行 → 详情弹窗、版本 · 许可证、版权、参考实现分组）可复用。`[V]` 列表项视觉/长版权换行、参考实现文本。`[?]` iOS 清单内容需法务/依赖盘点后替换。
**确认状态**：页面结构 `[C]`；iOS 组件清单内容 `[?]`；视觉 `[V]`。

---

## S09-04 许可证详情对话框

**截图**：`09-04-license-detail.png`（P1：组件名标题；版本、许可证、版权所有、项目主页、许可证全文（链接行）；关闭）；变体：`09-04-license-detail-dark.png`（P1）。
**入口**：开源许可页点任一组件的行。`[C]`
**布局/行为**：居中 `Dialog`（默认平台宽度；内容可整体滚动；`card` 底、24dp 圆角、上下 16dp）：顶部组件名（`titleMedium`、左右 16dp）；12dp；`InfoRow`：`版本`（值）、分隔线、`许可证`（值）、分隔线、`版权所有`（值）；分隔线；`LinkRow`：`项目主页`（值 = `entry.projectUrl`，点击打开浏览器）；分隔线；`LinkRow`：`许可证全文`（值 = `entry.licenseUrl`，点击打开浏览器）；12dp；右下 `关闭`（`TextAction`）。点外部/返回关闭。`[C]`
**iOS 注意**：五项信息齐全（名称/版本/许可证/版权/项目链接/许可证全文）；长版权/长 URL 要截断或换行；链接用 `SFSafariViewController`/`openURL`；如无外链可改为应用内文本（需数据支持）。`[V]` 视觉。
**确认状态**：`[C]`；`[V]`。

---

## S09-05 “检查更新”对话框（检查中 / 已是最新 / 失败）

**截图**：`09-05-update-checking.png`（P1：`检查更新` 标题 + 无限进度条 + `正在检查更新…`；此时不可关闭）；变体：`09-05-update-up-to-date.png`（P1：`当前已是最新版本（x）` + 关闭）、`09-05-update-failed.png`（P2/`[?]`：红字 `检查失败：<原因>` + 重试 + 关闭）、`09-05-update-checking-cached.png`（P2：有已下载安装包时出现“清理已下载安装包（x）”）。
**入口**：关于 → 检查更新。`[C]`
**布局/行为**（`UpdateCheckDialog`；居中 `Dialog`，卡片最大宽 440dp、`card` 底、24dp 圆角、20dp 内边距）：
- 标题 `检查更新`（`titleMedium`）。
- 12dp；状态区：`Checking` → 全宽无限进度条 + 8dp + `正在检查更新…`（`labelMedium`、`placeholder`）；`UpToDate` → `当前已是最新版本（<当前版本>）`（`bodyMedium`、`processText`）；`Failed` → `检查失败：<原因>`（`bodyMedium`、`danger`）。
- 有缓存安装包且不在检查中：16dp + 文字动作 `清理已下载安装包（<大小>）`（`DialogTextAction`，`onClearCache`；清理后 `updateNotice` 记录 `已清理 <大小>`）。
- 16dp；右下动作：`失败` 时 `重试` + 8dp；`关闭`（主色）。检查中关闭无效（按钮可点但空操作；点外部/返回也被 `onDismissRequest` 拦截）。完成后关窗。
- 若检查到新版本 → 状态切到 `Available`，本对话框被 `UpdateAvailableDialog` 替代（S09-06），不在本面板显示。`[C]`
**iOS 注意**：iOS 更新检查可通过 App Store lookup API 或自有发布 JSON（若有）。本面板三态与不可关闭的检查中状态可保留；失败 `检查失败：<原因>`；`重试` 原地刷新同面板。`[V]` 视觉；`[?]` 在 iOS 上检查源/无可更新逻辑。
**确认状态**：状态/文案 `[C]`；视觉 `[V]`；真实网络 `[?]`。

---

## S09-06 “发现新版本”对话框（UpdateAvailableDialog）

**截图**：`09-06-update-available.png`（P1：标题 `发现新版本 <tag>`；`当前版本 → 新版本   大小`；`更新说明` 可滚动正文；`下载源` 三行（GitHub 直连 / 镜像 gh-proxy.org / 镜像 ghfast.top；当前带 ✓）；`取消`/`下载并安装`）；变体：`09-06-update-no-asset.png`（P2：红色 `这个版本没有挂 APK，请到发布页手动下载。`；主按钮变 `前往下载`）、`09-06-update-no-checksum.png`（P2：`这个版本未提供校验值，下载后无法校验完整性。` 提示）、`09-06-update-available-cached.png`（P2：显示 `清理已下载安装包（x）`）。
**入口**：检查更新发现有新版本（`UpdateFlowState.Available`）。`[C]`
**布局/行为**（`UpdateAvailableDialog`；居中 `Dialog`，卡片最大宽 560dp、`card`、24dp 圆角、20dp 内边距）：
- 标题 `发现新版本 <版本号>`（tag 去掉前导 v/V；`titleMedium`）；6dp；版本行 `<当前版本>  →  <新版本>   <大小>`（`labelMedium`、`placeholder`；无大小则省略）。
- 若有更新说明：14dp + `更新说明` 标签（`labelMedium`、`placeholder`）；6dp；正文（`bodySmall`、`processText`、最大高 220dp、可滚动；`plainNotes` 去除 markdown 符号）。
- 16dp + `下载源` 标签；6dp；三行单选（胶囊行：左右 12dp/上下 10dp；选中主题色文字 + 右侧 `✓`，未选 `processText`）：`GitHub 直连`（默认）/ `镜像 · gh-proxy.org` / `镜像 · ghfast.top`；点选切换（无确认）。
- 无 APK：12dp + 红字 `这个版本没有挂 APK，请到发布页手动下载。`；否则若无校验值：`这个版本未提供校验值，下载后无法校验完整性。`（`placeholder`）。
- 16dp；有缓存时 `清理已下载安装包（<大小>）` + 8dp；动作行右对齐：`取消` + 8dp +（有 APK）`下载并安装`（主色）/（无 APK）`前往下载`（主色）。
- 行为：取消/外部/返回关闭（状态回 Idle）；下载并安装 → 关闭本弹窗并进入下载中对话框（S09-07）；前往下载 → 关闭并打开 `release.pageUrl`（浏览器）。`[C]`
**iOS 注意**：**iOS 不能下载安装 APK**：建议保留“发现新版本”信息与更新说明，但把下载源/`下载并安装` 改为 `前往 App Store`/`前往发布页`（或首版不提供更新入口）；不要实现 APK 下载/安装或校验和逻辑。若做 App Store 内更新，用 `SKStoreProductViewController` 或外链；更新说明/版本/大小仍可展示。`[V]` 视觉；`[?]` iOS 更新策略/文案。
**确认状态**：`[C]`（Android 现状）；iOS 适配 `[?]`；视觉 `[V]`。

---

## S09-07 “正在下载更新”对话框（UpdateDownloadingDialog）

**截图**：`09-07-update-downloading.png`（P2：`正在下载更新` + 进度条 + `N%` 或 `…` + `取消`）。
**入口**：S09-06 点“下载并安装”。`[C]`
**布局/行为**：居中 `Dialog`（最大宽 440dp、`card`、24dp、20dp）：标题 `正在下载更新`；14dp；进度条（`progress<0` → 无限；否则确定进度）；8dp；`N%`（或 `…`，`labelMedium`、`placeholder`）；16dp；右下 `取消`。点外部/返回无效（`Dialog(onDismissRequest = {})`），只能点取消；取消会停止下载/删除部分文件（状态回 Idle，并可能有 `updateNotice`）。下载完成后进入安装（Android 拉起系统安装器；权限缺失 `已打开系统设置，请允许本应用安装未知应用后重试。`；失败 `无法拉起系统安装器。`/`下载失败：<原因>`）。`[C]`
**iOS 注意**：iOS 不做此对话框（无 APK 安装）；若未来做 App 内资源/模型下载，可复用“进度 + 取消 + 不可点外关闭”的模式。`[V]` 不适用 / 仅 Android 参考。
**确认状态**：Android 现状 `[C]`；iOS `[?]`（建议不实现）。

---

## S09-08 其他更新提示与缓存

- `updateNotice`（关于页内联一行）：`已清理 <大小>`（`update_cache_cleared`）；`当前是 Simple Chat R 迁移版，尚未开放独立更新。请勿使用原版安装包升级。`（`rust_update_channel_unavailable`，当更新通道不可用时）；下载失败/安装权限等也会提示。`[C]`
- 缓存清理入口只出现在更新相关对话框内（有缓存时），不在关于页常驻。`[C]`
- 图标风格切换“需要重新打开应用”对话框属于外观页（08/S06-06），不在本页。`[C]`
**iOS 注意**：若 iOS 一期不做应用内更新，这些提示/入口可一并隐藏；但关于页的“检查更新”行是否保留需产品决策（`[?]`）。`[V]` 不适用。

---

## 模块 09 待截图确认清单

- `[V]` 关于页：版本/包名/检查更新行、项目区三行、诊断、免责声明；`updateNotice` 行；深色/英文/平板；长 URL 换行。
- `[V]` 项目许可证对话框：MIT 全文滚动、最大高 520dp、关闭按钮位置；实际宽度。
- `[V]` 开源许可页：组件行三行文本（名称/版本·许可证/版权）在长版权下的截断；参考实现分组；列表长度；英文/深色。
- `[V]` 许可证详情：五项信息、链接行打开浏览器、长 URL/版权换行、整体滚动。
- `[V]` 检查更新三态：检查中不可关闭、已最新、失败（`[?]` 需断网/服务不可用）、缓存清理入口；实际检查源在 Android 是否可用（`rust_update_channel_unavailable` 可能直接提示，`[?]` 与当前构建/渠道有关）。
- `[V]` 新版本对话框：更新说明滚动、下载源三选（默认 GitHub）、无 APK/无校验提示、缓存清理；`[?]` 需要一个真实新版本 Release 才能触发；可用 mock/发布数据，但不要改源码。
- `[?]` 下载中对话框（需真实下载）；iOS 不应照搬 APK 安装。
- **iOS 决策项**：更新入口与文案（App Store/发布页/隐藏）、包名行是否改 Bundle ID、iOS 依赖许可清单；这些不属于“照抄 Android”，需 lead/产品确认后再实现与截图。
