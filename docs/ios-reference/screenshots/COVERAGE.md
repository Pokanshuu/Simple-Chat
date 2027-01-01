# iOS 参考截图覆盖报告（COVERAGE）

> 生成时间：2027-01-02（Round 38 收尾）；设备：Pixel_8_Pro AVD `emulator-5554`，Android 14（API 34），1344×2992 / 480dpi；应用：`com.simplechat.rust` 2.0.0-r (200) release（`r64/r65` 构建；仅启动路径、日志与生图返回 Toast 的差异，界面一致）。
> 拍摄方式：主代理脚本驱动 adb + uiautomator（`artifacts/capture_lib.py`，仅使用模拟器）；所有图均为模拟器实际截图，未裁剪/未压缩。

## 1. 覆盖总览

- 截图目录 PNG：**154** 张；与 `manifest.csv` 文件名逐字匹配：**146 / 531**（其余 8 张为 `extra-*` 或补充变体，见 §4）。
- 界面单元（`Sxx-yy`）：**94 / 137**（68%）至少有一张对应截图。
- 覆盖优先保证每个可到达界面至少一张；P0 中依赖真实 API/TTS/外网/预置消息数据或瞬时动效的条目未强行伪造，逐项原因见 §3。

| 模块 | 名称 | manifest 张数 | 已拍匹配张数 | P0 已拍/总 | 单元已拍/总 |
| --- | --- | ---: | ---: | ---: | ---: |
| 00 | 启动与引导 | 28 | 5 | 5/7 | 5/9 |
| 01 | 主聊天 | 59 | 5 | 5/16 | 5/16 |
| 02 | 输入栏与面板 | 68 | 8 | 8/18 | 8/15 |
| 03 | 抽屉/搜索/大纲 | 54 | 15 | 13/15 | 13/18 |
| 04 | 消息操作/分享/导出 | 51 | 9 | 9/16 | 8/13 |
| 05 | 收藏 | 36 | 8 | 7/19 | 8/12 |
| 06 | 设置：外壳/外观/对话/语音/预设 | 70 | 36 | 27/31 | 15/16 |
| 07 | 设置：API 配置 | 60 | 27 | 23/27 | 11/11 |
| 08 | 设置：数据/回收站/用量/诊断 | 50 | 11 | 9/20 | 8/10 |
| 09 | 设置：关于/许可/更新 | 21 | 9 | 6/7 | 5/7 |
| 10 | 主题编辑器/壁纸编辑器 | 34 | 13 | 13/16 | 8/10 |

## 2. 已拍清单（按模块）

- **00 启动与引导**（5）：`00-03-onboarding-welcome.png`、`00-04-onboarding-key-empty.png`、`00-06-onboarding-backup-idle.png`、`00-08-onboarding-theme.png`、`00-09-onboarding-features.png`
- **01 主聊天**（5）：`01-01-chat-topbar-auto-read.png`、`01-02-chat-empty.png`、`01-03-chat-conversation.png`、`01-14-chat-back-to-bottom.png`、`01-16-chat-search-highlight.png`
- **02 输入栏与面板**（8）：`02-01-composer-classic-empty.png`、`02-02-composer-concise-empty.png`、`02-03-composer-editing-user.png`、`02-08-panel-classic-attach.png`、`02-09-panel-concise-root.png`、`02-10-panel-thinking.png`、`02-11-panel-context.png`、`02-12-panel-conversation-settings.png`
- **03 抽屉/搜索/大纲**（15）：`03-01-drawer-dark.png`、`03-01-drawer-default.png`、`03-02-drawer-empty.png`、`03-03-drawer-no-pinned.png`、`03-03-drawer-pinned-collapsed.png`、`03-04-drawer-multiselect.png`、`03-05-drawer-row-menu.png`、`03-06-drawer-rename-dialog.png`、`03-07-drawer-delete-confirm.png`、`03-08-drawer-batch-delete-confirm.png`、`03-09-search-initial.png`、`03-10-search-no-result.png`、`03-11-search-results.png`、`03-14-wide-sidebar.png`、`03-16-outline-phone.png`
- **04 消息操作/分享/导出**（9）：`04-01-actionbar-full.png`、`04-02-longpress-assistant-menu.png`、`04-02-longpress-user-menu.png`、`04-03-share-select-mode.png`、`04-04-delete-select-confirm.png`、`04-05-share-image-options.png`、`04-06-share-preview-long.png`、`04-09-delete-message-dialog-assistant.png`、`04-12-favorite-folders-sheet.png`
- **05 收藏**（8）：`05-01-favorites-default.png`、`05-02-favorites-empty-dark.png`、`05-03-favorites-folder-empty.png`、`05-05-favorites-filter-menu.png`、`05-07-favorites-row-menu.png`、`05-08-favorites-folders-choose.png`、`05-09-favorites-folders-manage.png`、`05-10-favorites-new-folder.png`
- **06 设置：外壳/外观/对话/语音/预设**（36）：`06-01-settings-root-dark.png`、`06-01-settings-root.png`、`06-02-settings-language-menu.png`、`06-03-settings-tablet-single-child.png`、`06-03-settings-tablet-single-root.png`、`06-04-settings-tablet-two-appearance.png`、`06-04-settings-tablet-two-usage.png`、`06-06-appearance-dark-selected.png`、`06-06-appearance-icon-style-menu.png`、`06-06-appearance-input-style-menu.png`、`06-06-appearance.png`、`06-07-chat-experience.png`、`06-08-thinking-off.png`、`06-08-thinking-on.png`、`06-09-cot-style.png`、`06-10-auto-compact.png`、`06-11-search-settings.png`、`06-12-memory-off.png`、`06-12-memory-on.png`、`06-13-loading-words-add-dialog.png`、`06-13-loading-words-delete-confirm.png`、`06-13-loading-words-edit-dialog.png`、`06-13-loading-words-empty.png`、`06-13-loading-words-list.png`、`06-14-voice-error.png`、`06-14-voice-off.png`、`06-14-voice-on-system.png`、`06-15-voice-api-adapter-menu.png`、`06-15-voice-api-add-voice.png`、`06-15-voice-api-baseurl-dialog.png`、`06-15-voice-api-disabled.png`、`06-15-voice-api-enabled.png`、`06-15-voice-api-model-dialog.png`、`06-16-preset-delete-confirm.png`、`06-16-preset-editor-new.png`、`06-16-presets-list.png`
- **07 设置：API 配置**（27）：`07-01-api-profiles.png`、`07-02-api-profile-advanced.png`、`07-02-api-profile-scrolled.png`、`07-02-api-profile-test-failed.png`、`07-02-api-profile-top.png`、`07-03-files-api-disabled.png`、`07-03-files-api-enabled.png`、`07-03-image-api-disabled.png`、`07-03-image-api-error.png`、`07-03-image-api-gemini.png`、`07-03-image-api-model-picker.png`、`07-03-image-api-native.png`、`07-03-image-api-openai.png`、`07-03-image-api-qwen.png`、`07-03-search-api-disabled.png`、`07-03-search-api-enabled.png`、`07-04-dialog-api-style.png`、`07-04-dialog-provider.png`、`07-05-dialog-base-url.png`、`07-06-dialog-api-key.png`、`07-07-dialog-model-manual.png`、`07-07-dialog-model-picker.png`、`07-08-dialog-capabilities.png`、`07-09-dialog-profile-copy.png`、`07-09-dialog-profile-rename.png`、`07-10-dialog-profile-delete.png`、`07-11-dialog-location.png`
- **08 设置：数据/回收站/用量/诊断**（11）：`08-01-data-page.png`、`08-02-data-export-menu.png`、`08-03-data-export-done.png`、`08-06-data-delete-all-confirm.png`、`08-07-trash-conversation-menu.png`、`08-07-trash-conversations-list.png`、`08-08-trash-message-menu.png`、`08-08-trash-messages-list.png`、`08-09-usage-balance-failed.png`、`08-10-diagnostics-export-menu.png`、`08-10-diagnostics-page.png`
- **09 设置：关于/许可/更新**（9）：`09-01-about-dark.png`、`09-01-about.png`、`09-02-about-project-license.png`、`09-03-licenses-dark.png`、`09-03-licenses.png`、`09-04-license-detail-dark.png`、`09-04-license-detail.png`、`09-05-update-checking.png`、`09-05-update-up-to-date.png`
- **10 主题编辑器/壁纸编辑器**（13）：`10-01-theme-editor-crop-empty.png`、`10-02-theme-editor-crop-menu.png`、`10-02-theme-editor-crop.png`、`10-03-theme-editor-adjust.png`、`10-04-theme-editor-text-assistant.png`、`10-04-theme-editor-text-size.png`、`10-04-theme-editor-text-ui.png`、`10-04-theme-editor-text-user.png`、`10-05-theme-editor-font-menu.png`、`10-06-font-library.png`、`10-07-theme-editor-color-picker.png`、`10-08-theme-editor-effects-advanced.png`、`10-08-theme-editor-effects.png`

## 3. 未覆盖界面单元与原因

| 单元 | 标题 | 代表截图文件 | 原因 / 结论 |
| --- | --- | --- | --- |
| S00-01 | splash cold | `00-01-splash-cold.png` | 瞬时启动画面；需在冷启动 0–150ms 内抓帧/录屏，本轮未取。 |
| S00-02 | cold start crossfade mid | `00-02-cold-start-crossfade-mid.png` | Splash 淡出中间帧；需 screenrecord 抽帧，本轮未取。 |
| S00-05 | onboarding model dark | `00-05-onboarding-model-flash.png` | 模型选择步需先通过有效 API Key 校验；点「稍后输入」直接跳到备份步（跳过模型选择），本轮无可用 Key，未抓。 |
| S00-07 | onboarding import mode dialog | `00-07-onboarding-import-mode-dialog.png` | 点击「选择备份文件」直接进入系统 DocumentsUI 文件选择器，未出现应用内导入方式弹窗（docs 预期待核对）；系统选择器截图不作清单图。 |
| S01-04 | chat streaming body | `01-04-chat-streaming-thinking.png` | 需要真实 API 流式输出（当前无可用 Key，未构造流式 DB 数据）。 |
| S01-05 | chat thinking collapsed | `01-05-chat-thinking-collapsed.png` | 需要预置 reasoning 消息或真实 API 返回思考内容；本轮未构造。 |
| S01-06 | chat timeline done | `01-06-chat-timeline-done.png` | 需要含 timeline JSON 的预置消息或真实搜索/工具时间线。 |
| S01-07 | chat user expanded | `01-07-chat-user-folded.png` | 长用户消息折叠态：现有 20 条消息文本较短，未超过折叠阈值（需预置超长文本）。 |
| S01-08 | chat error basic | `01-08-chat-error-basic.png` | 错误消息态：需预置 status=ERROR 的消息或 API 错误（未构造）。 |
| S01-09 | chat image done | `01-09-chat-image-generating.png` | 图片生成消息：需图片生成 API 配置与附件资产。 |
| S01-10 | chat compaction boundary | `01-10-chat-compaction-boundary.png` | 压缩边界：需 compactions 记录/真实自动压缩触发。 |
| S01-11 | chat deleted navigation | `01-11-chat-peek-meta.png` | 已删除消息导航/变体切换：需预置已删除节点与多版本数据。 |
| S01-12 | source sheet dark | `01-12-source-sheet-multi.png` | 来源面板：需含来源/引用的时间线消息。 |
| S01-13 | chat banner attach error | `01-13-chat-banner-generic.png` | Banner 错误条：需附件上传/生图等失败事件。 |
| S01-15 | chat switching spinner | `01-15-chat-switching-spinner.png` | 切换会话的瞬时 spinner（瞬态，未抓）。 |
| S02-04 | composer image dark | `02-04-composer-image-empty.png` | 图片模式输入栏：需启用生图 API 并选择模型。 |
| S02-05 | composer expanded concise | `02-05-composer-expanded-concise.png` | 简洁输入框展开态：本轮未抓（可补拍）。 |
| S02-06 | voice cancelling | `02-06-voice-listening.png` | 语音识别中/取消：模拟器无可用 RecognitionService/麦权限，未抓。 |
| S02-07 | textselection handles | `02-07-textselection-menu.png` | 文本选择手柄：系统选择态瞬时，未抓。 |
| S02-13 | panel image models empty | `02-13-panel-image-models.png` | 生图模型面板：需生图 API 配置/模型目录。 |
| S02-14 | panel image ratios dashscope | `02-14-panel-image-ratios.png` | DashScope 画幅列表：需启用千问生图适配器。 |
| S02-15 | panel open mid | `02-15-panel-open-mid.png` | 面板开合中间帧（动效，需录屏）。 |
| S03-12 | search row menu | `03-12-search-row-menu.png` | 搜索行菜单（本轮未抓）。 |
| S03-13 | search load more | `03-13-search-load-more.png` | 搜索加载更多（本轮结果不足/未滚动触底）。 |
| S03-15 | wide sidebar search empty | `03-15-wide-sidebar-search.png` | 宽屏侧栏搜索空态（本轮未在宽屏下抓）。 |
| S03-17 | outline tablet empty | `03-17-outline-tablet.png` | 平板大纲空态（本轮右缘手势未成功触发大纲，未抓）。 |
| S03-18 | reveal end mid | `03-18-reveal-end-mid.png` | Reveal END 中间帧（动效，需录屏）。 |
| S04-07 | excerpt error | `04-07-excerpt-error.png` | 摘录错误（需文本选择/超限状态，未抓）。 |
| S04-08 | ai edit dialog dark | `04-08-ai-edit-dialog.png` | AI 编辑对话框（本轮未找到入口/未抓；普通「编辑」已抓 02-03）。 |
| S04-10 | image viewer dark | `04-10-image-viewer.png` | 图片查看器（需图片附件消息）。 |
| S04-11 | image cropper cropped | `04-11-image-cropper.png` | 图片裁剪（需附图消息/相册选图）。 |
| S04-13 | file chip | `04-13-message-attachments.png` | 文件/附件 chip（当前 DB 无附件消息）。 |
| S05-04 | favorites group by folder | `05-04-favorites-group-by-folder.png` | 按收藏夹分组：恢复基线后收藏为空；本轮仅短暂造过 1 条收藏 + 空 Demo 夹，未做跨夹分组。 |
| S05-06 | favorites batch delete confirm | `05-06-favorites-batch-delete-confirm.png` | 收藏批量删除确认（未进入多选态）。 |
| S05-11 | favorites delete confirm | `05-11-favorites-delete-confirm.png` | 删除收藏夹确认（未抓；管理面板已抓 05-09）。 |
| S05-12 | favorites image viewer multi | `05-12-favorites-image-viewer.png` | 收藏图片查看（无图片收藏）。 |
| S06-05 | settings phone mid slide | `06-05-settings-phone-mid-slide.png` | 手机设置滑入中间帧（动效，需录屏）。 |
| S08-04 | data import done | `08-04-data-import-mode-dialog.png` | 点击「导入备份」直接进入系统 DocumentsUI；未出现应用内导入方式弹窗（系统截图见 extra-data-import-system-picker.png）。 |
| S08-05 | deepseek share done | `08-05-deepseek-share-link.png` | DeepSeek 分享完成态：需外网生成分享链接；本轮未抓（数据页导出/导入入口与 DeepSeek 导出入口已抓）。 |
| S09-06 | update available cached | `09-06-update-available.png` | 新版本可用：迁移版未开放独立更新；点击「检查更新」只更新副标题为迁移版说明（见 09-05-update-updating/up-to-date 图），无新版本对话框。 |
| S09-07 | update downloading | `09-07-update-downloading.png` | 下载中：同上，当前构建无下载路径。 |
| S10-09 | conversation wallpaper adjust | `10-09-conversation-wallpaper-adjust.png` | 会话壁纸编辑：本轮未抓（全局主题编辑器已抓）。 |
| S10-10 | theme editor sidebyside | `10-10-theme-editor-sidebyside.png` | 主题编辑器宽屏并排：本轮在双栏设置里右栏未滚动到入口，未抓（双栏设置已抓 06-04-*）。 |

## 4. 非清单/补充截图与特殊说明

目录中还有以下不占用 manifest 文件名的补充截图：

- `00-04-onboarding-key-error.png`
- `01-03-chat-conversation-dark.png`
- `06-04-settings-tablet-two-root.png`
- `06-06-appearance-icon-switched-launcher.png`
- `07-03-image-api-enabled.png`
- `extra-data-export-system-picker.png`
- `extra-data-import-system-picker.png`
- `extra-onboarding-backup-system-picker.png`

实际观察（与文档/清单不一致处，已同步到 `14-screenshots-checklist.md` §7）：

1. **图标切换无重启确认框**：外观 →「图标风格」选「经典图标」/「Simple Cat」会直接切换启动器图标并退出到桌面（无对话框）；`06-06-appearance-icon-switched-launcher.png` 即切换后的桌面证据。`06-06-appearance-icon-restart.png` 不存在对应界面。
2. **检查更新无独立更新**：迁移版点击「检查更新」只把副标题改为「当前是 Simple Chat R 迁移版，尚未开放独立更新。请勿使用原版安装包升级。」，不弹更新/已是最新对话框（`09-05-update-checking.png` / `09-05-update-up-to-date.png` 为同一页面状态）。
3. **导入/导出使用系统 DocumentsUI**：点击「导出 SimpleChat 备份」→ 选 JSON/ZIP → 系统保存面板；「导入备份」直接打开系统文件选择器，没有应用内“导入方式”弹窗。系统面板截图以 `extra-*.png` 保存，iOS 只应参考应用内状态与文件名/格式提示。
4. **服务页返回校验**：生图 API 启用但未选模型时按返回，保存被拒绝（`error_no_model`），页面保留并在底部弹 Toast；截图 `07-03-image-api-error.png`。
5. **长按 hover**：消息长按期间整行（内容+操作栏）覆 8% `onSurface`、14dp 圆角（`04-02-longpress-assistant-menu.png`、`04-02-longpress-user-menu.png`）。

