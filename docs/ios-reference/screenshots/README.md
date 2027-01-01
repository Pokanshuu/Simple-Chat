# screenshots/ 目录说明（Android 参考截图）

> 当前状态（2027-01-02）：主代理已在 Android 模拟器（Pixel_8_Pro AVD，1344×2992，release `2.0.0-r`）上按本清单拍摄截图，图片直接放在本目录；逐文件覆盖情况、未拍项与原因见 [COVERAGE.md](COVERAGE.md)。文末“拍摄后更新约定”与 checklist 的分模块统计已同步更新。

## 1. 文件与命名

- 图片直接放在本目录下：`docs/ios-reference/screenshots/<file>`，文件名与 `manifest.csv` 的 `file` 列**逐字一致**。
- 命名格式：`<模块号>-<序号>-<slug>[-变体].png`
  - 模块号 = 00–10（见下表）；序号 = 两位（每模块内按界面分组，同一界面的状态共享序号）。
  - 变体后缀：`-dark`（深色）、`-en`（英文）、`-tablet`（平板/宽屏）、`-mid`（动效中间帧）、`-confirm` / `-dialog` 等；不加后缀 = 默认（手机、浅色、简体中文、标准字号）。
  - 例：`01-03-chat-conversation.png`、`03-01-drawer-dark.png`、`06-04-settings-tablet-two-usage.png`。
- 不要重命名清单中的文件名（iOS 文档按文件名互引）；确需新增请在模块文档、`manifest.csv`、`14-screenshots-checklist.md` 三处同步，并递增序号。
- 格式：PNG（无损）；动效可用 MP4/WebM 另存同名 `.mp4`（`manifest.csv` 的 notes 注明“录屏”）。截图保持原始分辨率，不裁剪、不压缩、不拼接；弹窗截图保留遮罩与背景页面（全屏对话框除外）。

## 2. 默认拍摄参数

| 项 | 默认 | 说明 |
|---|---|---|
| 设备 | 手机模拟器，约 360×800dp（如 1080×2400 @3x，或 1080×2340） | 与 Android 设计基准一致；像素密度不影响 dp 规格 |
| 方向 | 竖屏 | 横屏/平板另拍变体 |
| 主题 | 浅色 | 深色变体见文件名 `-dark` |
| 语言 | 简体中文 | 英文变体见 `-en` |
| 字号 | 标准（1.0×）、跟随系统开 | 字号/跟随系统另在专项检查（不必每屏拍 6 档） |
| 输入法 | 收起（除标注 `-keyboard` 的变体） | 需要展示键盘避让时按变体拍 |
| 通知/状态栏 | 干净（无调试通知、无个人通知） | 时间电量无妨；不要露出个人数据 |
| 内容 | 使用中性测试数据（不出现真实 API Key、真实聊天记录、个人姓名） | Key 用占位或以圆点遮罩；禁止把真实 Key 截进图 |
| 等待 | 动画结束后 ≥400ms 再截；流式/瞬时状态用录屏抽帧 | 列表滚动稳定后再截 |

## 3. 优先级定义（`manifest.csv` 的 `priority` 列）

- **P0（192 张）**：iOS 复刻的验收必拍。覆盖每个界面条目的主状态 + iOS 无法从代码推断的关键交互态（流式/错误/多选/对话框/面板/空态/开关组合等）。主代理优先完成。
- **P1（217 张）**：建议拍摄。深色/英文/平板变体、次要状态、条件性提示（如无 Key、缓存、键盘）。用于视觉验收与溢出检查；时间不足时可后补。
- **P2（122 张）**：可选/边界。动效中间帧、瞬时状态（滚动条拖动、搜索高亮、Toast）、极难构造的异常（具体 HTTP 错误、上传中、安装权限等）、少数 P2 是为取证保留。时间允许或对某处有争议时再拍。

> 计数来自 `manifest.csv`（共 531 行，1 行 = 建议的 1 张截图或 1 段同名动效）。`14-screenshots-checklist.md` 有按模块统计。
> **优先级不是“重要性”**：P2 也可能是重要动效（抽屉/大纲跟手），只是不能只靠静态截图验收。

## 4. 模块前缀

| 前缀 | 模块 | 文档 |
|---|---|---|
| `00-` | 启动、Splash、首次引导（6 步 + 导入方式） | [../02-launch-onboarding.md](../02-launch-onboarding.md) |
| `01-` | 主聊天（顶栏/空态/消息/流式/思考/时间线/错误/生图/Banner/滚动） | [../03-chat-main.md](../03-chat-main.md) |
| `02-` | 输入栏（经典/简洁/编辑/图片/语音/展开）、输入面板、输入框选区菜单 | [../04-composer-and-panels.md](../04-composer-and-panels.md) |
| `03-` | 历史抽屉、会话搜索、宽屏侧栏、右侧对话大纲、Reveal 动效 | [../05-history-search-outline.md](../05-history-search-outline.md) |
| `04-` | 消息长按菜单、操作栏、分享多选/删除多选、分享图、AI 编辑、删除、查看器、裁剪、来源、收藏夹面板 | [../06-message-actions-share-export.md](../06-message-actions-share-export.md) |
| `05-` | 收藏页、收藏夹面板、菜单、确认框、图片查看 | [../07-favorites.md](../07-favorites.md) |
| `06-` | 设置外壳（手机/平板）、首页、外观、对话、语音、第三方声音、预设 | [../08-settings-core-chat-voice.md](../08-settings-core-chat-voice.md) |
| `07-` | API 配置列表/编辑、API 对话框、工具 API（搜索/文件/生图） | [../09-settings-api.md](../09-settings-api.md) |
| `08-` | 数据管理、导入导出、DeepSeek 分享、回收站、用量、诊断 | [../10-settings-data-trash-usage.md](../10-settings-data-trash-usage.md) |
| `09-` | 关于、项目许可、开源许可、更新检查/新版本/下载 | [../11-settings-about-licenses-update.md](../11-settings-about-licenses-update.md) |
| `10-` | 自定义主题编辑器（裁切/调节/文字/界面）与会话壁纸编辑器 | [../12-theme-and-wallpaper-editor.md](../12-theme-and-wallpaper-editor.md) |

## 5. 清单字段（`manifest.csv`）

| 列 | 含义 |
|---|---|
| `file` | 目标文件名（与文档内引用一致） |
| `module` / `module_title` | 模块号与中文名 |
| `screen_ref` | 对应模块文档的条目编号（`S00-01` 等；与文档标题一致，便于互查） |
| `title` | 英文 slug 转写的简称（仅供列表浏览，中文解释以文档为准） |
| `theme` | `light` / `dark`（按文件名 `-dark` 推断） |
| `lang` | `zh` / `en`（按 `-en.png` 推断） |
| `device` | `phone` / `tablet/wide` / `wide` |
| `priority` | `P0` / `P1` / `P2`（见上） |
| `notes` | 拍摄提示：动效/瞬时/需构造错误/需发布数据等 |

可用 `Import-Csv docs/ios-reference/screenshots/manifest.csv | Where-Object priority -eq 'P0'` 过滤出 P0 清单。

## 6. 拍摄后更新约定

1. 把图片按文件名放入本目录；不改名。
2. 在 `14-screenshots-checklist.md` 对应模块勾选完成数；对因环境不可达而未拍的项写明原因（如“无可用 TTS 引擎”“需真实发布 Release”）。
3. 对文档中 `[V]` 结论：截图若证实/推翻，回到对应模块文档把该条改为“已确认（见 <file>）”或记录差异；**不要删掉 `[C]` 的代码依据**。
4. 若发现代码与文档不一致（例如实际显示与 `[C]` 描述不符），以代码为准修正文档，并在 14 文档“差异记录”追加一条（日期/文件/现象/处理）。
5. 截图仅作参考，不替代行为验收：动效、键盘、无障碍、系统选择器与性能需另有录屏/测试记录。
