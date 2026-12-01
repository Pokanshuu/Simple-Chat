# SimpleChat · 待办

当前正式版为 v1.2.6。参阅 [发布说明](release-notes/RELEASE_NOTES_v1.2.6.md)。

## 2026-11-16 审查后的发布前重点

本地修复与验证详见 `docs/12-源码审查与修复报告-2026-11-16.md`。修复与新增功能纳入 v1.1.4/20，发布内容见 `release-notes/RELEASE_NOTES_v1.1.4.md`。新增功能设计见 `docs/13-自动朗读与API配置管理-2026-11-17.md`，v1.1.5/21 的真机反馈修复见 `docs/14-编辑保存与朗读收尾-2026-11-17.md` 与 `release-notes/RELEASE_NOTES_v1.1.5.md`。v1.1.5/23 的发布前收尾（通知权限、行高网格、产物命名）见 `docs/16-行高网格与发布前收尾-2026-11-17.md`。

- [ ] 多图长历史发送的内存预算；超大活跃分支按需读取正文。
- [ ] 导入/导出后台任务状态、空间预检、进程被杀后的恢复与重试。
- [ ] 统一重试/重新生成/续写/管理操作的异常出口与会话状态校验。
- [ ] 明确增量导入“仅新增会话”的语义，设计补齐已有会话的安全模式。
- [ ] 预设覆盖保留已有挂载关系；备份范围说明补齐草稿/压缩摘要的边界。
- [ ] 多厂商真机和 Android 8 回归。
- [x] v1.1.5 / 构建号 27 已完成自动验收及用户实机确认，推送并覆盖 Latest；发布记录和校验值见 `docs/21-构建号27验收-2026-11-18.md`。

> 只记录**待做**。已完成与历史记录归档于 `docs/11-实现记录.md`，版本变更见
> `docs/10-CHANGELOG.md`（下文的 `§` 编号即指这些公开文档）。

---

## 📌 待实现

### DeepSeek 午夜缓存命中率骤降（2026-12-01，待真机核实）

用户反馈：每天本地时间 0 点左右，服务端返回的缓存命中 token 会降到 0；用户确认观察的是服务端数据，并非客户端面板计算结果。当前不能仅据反馈断定服务端清缓存还是请求前缀变化，需要拿跨午夜请求样本区分。

- [ ] 记录同一会话跨午夜前后服务端原始 usage：`prompt_tokens`、`prompt_cache_hit_tokens`、`prompt_cache_miss_tokens`，以及请求时间、设备时区、模型 ID、API 协议和端点；不要记录 API Key 或对话正文。
- [ ] 对比跨午夜前后请求的稳定前缀与变化字段，重点核对日期/星期注记（普通 OpenAI/Responses 的尾部时间注记、官方 DeepSeek Anthropic 的 `latest_reminder`）是否仅造成尾部失配，还是导致大段历史失配。
- [ ] 比较不同本地时区的归零时刻：本地 00:00 跟随各自时区，优先怀疑日期进入请求；所有用户在同一 UTC 时刻归零，优先怀疑服务端缓存轮换/清理策略。
- [ ] 用服务端 `prompt_cache_hit_tokens` 与 `prompt_cache_miss_tokens` 原值确认命中变化；排除模型/端点切换、缓存 TTL、长时间闲置及当天第一条请求等因素。DeepSeek 缓存按前缀匹配且尽力而为，文档未说明每日固定清空：<https://api-docs.deepseek.com/zh-cn/guides/kv_cache/>。
- [ ] 根据样本判定根因；若请求日期字段造成不必要的前缀变化，评估调整/关闭日期注入并补跨午夜缓存回归；若请求体稳定而服务端原始命中归零，整理时间、request ID 与脱敏 usage 联系服务商确认服务端行为。

### 字体主题与壁纸

- [x] 更名为「字体主题与壁纸」；文字设置并入文字大小、气泡、回复和界面四个子选项卡。
- [x] 三类文字的字体选择和导入、HSL 自定义颜色、默认折叠的独立字号选项已接入；深浅色分别保存文字颜色。
- [x] 三类自定义颜色默认为关闭。气泡文字使用主题色时可独立切换；自定义色开启时主题色开关禁用，自定义关闭后恢复。
- [x] 任一类别独立字号开启时，全局字号控制置灰；其他类别仍用原全局字号，恢复全局时保留独立字号值。
- [ ] 真机复验不同导入字体、系统放大字号、长篇中英 Markdown/LaTeX、壁纸背景下对比度和行距。构建与 JVM 单测通过；未连接 Android 设备。

设计和验收记录见 [字体主题与壁纸设计方案](docs/36-字体主题与壁纸设计方案.md)。

### 收藏夹（MVP 已落地，待验收）

- [x] 收藏夹数据层、迁移 17 → 18、收藏/取消、多夹归属、搜索、图片引用保活与备份导入导出。
- [x] 抽屉底部入口、收藏页、收藏夹管理、消息操作栏/长按菜单收藏、跨会话跳转。
- [x] 长按操作栏收藏按钮选夹；多夹勾选、新建/重命名/删除夹、备注、搜索与空状态；删除会话后收藏正文与图片保留。
- [x] 按会话/按收藏夹双分组并持久化；右侧缩略图 + 全屏查看；多选批量取消收藏/加夹；设置→数据管理次入口；JSON/ZIP 备份含收藏。
- [x] 备份 ZIP/流式导入已恢复收藏：`OwnBackupStream` 解析 `favorites` / `favoriteFolders`，JSON 与 ZIP 两种备份一致。
- [ ] 真机复验大图收藏的封面缩略图、图片文件保活与备份恢复后的图片；补 TalkBack 全量朗读。

### 分享截图个性化样式（已落地，待视觉验收）

- [x] 默认勾选「使用个性化样式」：主题色、字体、字号、深浅色与壁纸进入渲染；取消勾选回到旧版浅色纯底；选择持久化。
- [x] 猫标 + 字标、标题/页脚跟随 UI 字体、预览页「含壁纸」与壁纸缺失提示。
- [x] 品牌行改为 Compose 渲染后贴图，猫标/字标同主题色、Medium 字重、像素中心对齐；捕获失败回落纯文字品牌行。
- [ ] 真机复验浅/深色、有/无壁纸、三种字体、长图/分页与表格/公式的视觉结果。

### 导入长对话续聊后切换 DeepSeek Pro 被拒（2026-11-20，待定位）

用户反馈从 DeepSeek 导入的长对话，在 SimpleChat v1.2.2 续聊后，升级到 v1.2.3-beta.3 并切换到 Pro 仍收到 `Content Exists Risk`。截图中的纯文字重试也收到相同错误。约 50K 是用户观察到的复现线索。用户从较短分支继续写后也曾超过 50K 并成功生成，因此尚无证据表明存在固定的 50K 上限。

- v1.2.2 的官方 Anthropic 请求曾可能把 Flash 专用功能和签名读链历史发给 Pro。beta.3 的 Chat Completions、Responses 和 Anthropic 路径均按当前模型限制内置搜索和读链，官方 Pro 的请求也不回传 Flash 的历史工具块或签名。独立搜索结果可作为文本加入普通请求，纯文字重试会跳过本轮独立搜索及附件处理。 [OpenAI 兼容请求](app/src/main/java/com/simplechat/app/net/ChatApi.kt#L80) · [Anthropic 请求](app/src/main/java/com/simplechat/app/ui/chat/AnthropicRequestBuilder.kt#L73) · [重试路径](app/src/main/java/com/simplechat/app/ui/chat/ChatViewModel.kt#L1818)
- DeepSeek 文档区分内容审核返回的 `400 Content Exists Risk` 与流式输出以 `refusal` 结束。未开启 `safety_check` 但声明联网工具的请求也可能以拒答结束。仅凭截图无法确认实际协议、HTTP 状态或触发字段。 [DeepSeek 内容安全说明](https://api-docs.deepseek.com/zh-cn/guides/safety/)
- 纯文字重试仍发送当前分支的历史正文和系统提示。应优先核对旧版新增的用户消息与助手正文，以及上一条带模型标记的助手回复来自 Flash 时注入的模型切换提示。已有约 27 万 token 的联网测试使用合成会话，未覆盖这条真实存档及拒绝场景。 [模型切换判断](app/src/main/java/com/simplechat/app/ui/chat/RequestOrdering.kt#L18) · [beta.3 验收记录](docs/29-v1.2.3-beta.3验收-2026-11-20.md#L23)

- [ ] 拿到原会话的本地复现后，记录实际模型 ID、供应商、端点、协议、HTTP 状态或流结束原因与请求编号。在同一模型、协议和分支下，对照正常发送与纯文字重试，并比较旧版续聊前后的消息角色、正文长度、系统字段、附件引用和工具声明。正文与 API Key 留在设备上。
- [ ] 若仍只有截图，请通过实际 API 供应商的支持渠道，凭普通请求与纯文字重试的编号查询拒绝阶段及触发字段。以实际请求对照或供应商回执为准，再确认根因和修复范围。

### 双通道协议的真机联调（⚠️ 最优先）

**现状**：Anthropic 兼容通道（智能搜索 / 链接阅读 / 引用 / 服务端标题 /
时间地点提醒）与续写、语音、公式、Mermaid、ZIP 归档的**逻辑层全部落地并有单测**，
本轮验收使用模拟接口，尚未使用实际长对话完成官方接口复测。

要验的六件事（按风险从高到低）：

- [ ] `POST /anthropic/v1/messages` 真实跑通：`thinking` / `tools` / `title` 三个字段
      服务端是否接受（`max_tokens` 没传，依赖服务端默认值）
- [ ] `latest_reminder` 角色被接受：这个角色只有该协议有，传错会是 400
- [ ] 搜索块真实下发：`server_tool_use` + `web_search_tool_result` 的字段名与
      本项目解析器逐项对上（尤其 `kind` / `content[].type`）
- [ ] 读链接的 `signature` 回传后，服务端能解密恢复网页上下文（第二轮提问时）
- [ ] 续写：末尾 assistant 前缀是否被当作续写（不是"重发一遍"）
- [ ] 引用角标：正文里 `[ⁿ]` 的位置与来源编号是否一一对应

> 排查顺序建议：先用「智能搜索关、思考关」发一条纯文本消息确认通道通了，
> 再逐项打开。任何一步 400 都先看响应体里的 `error.message`。

### 流式渲染的真机帧率验证（⚠️ 需要真机）

**背景**：渲染节拍从"数据层 50ms + 渲染层 50ms 两把尺子"改成
**数据层一帧一次（16ms）+ 渲染层按帧耗时自适应冷却**，对齐官方 Chat Demo 的
`requestAnimationFrame` + `useThrottleMarkdownRender`。逻辑有单测
（`MarkdownFrameBudgetTest`），但**帧率只能在真机上看**。

- [ ] 流式一篇 3000+ 字：肉眼应连续（≈每帧加一两个字），不能一跳一跳
- [ ] 流式一段 200 行代码块：不应掉帧；`adaptiveCooldownMs` 应自动降频而不是卡死
- [ ] 滚动手感：跟底是否仍平滑（`followBottom` 的 0.7 逼近是另一个已接受的取舍：
      它换来连续运动，代价是最新一行被裁掉不到一行）
- [ ] 低端机上若确认掉帧，先用 `Choreographer` / Macrobenchmark 量帧时间再回调
      `STREAM_THROTTLE_MS`，**不要凭感觉改回 50**（那会连"连续"一起丢掉）

### 语音 / 朗读 / 图表 / 归档 的真机验证

- [ ] 语音输入：权限授予 → 录音 → 中间结果回显 → 结果落进输入框
      （尤其**华为/小米**机型上系统识别服务是否可用，`isRecognitionAvailable` 返回值）
- [ ] 朗读：点朗读开始念、再点停止；退出界面后引擎被正确释放（不残留念白）
- [ ] Mermaid：` ```mermaid ` 能出图、高度自适应、深色模式下主题正确、
      渲染失败时退回源码；长列表里滚动是否因 WebView 掉帧
- [ ] 公式：`$…$` / `$$…$$` / `\\[…\\]` 三种写法都出图；正文里夹公式时段落是否被切开
      （已知取舍：行内公式独占一行，见 `MarkdownWithMath` 的注释）
- [ ] ZIP 归档：导出 → 换机导入 → 图片、分支、搜索时间线、引用角标全部还在


---

## 🗓 远期（不着急）

### 会话列表的状态指示 + 后台并行生成

列表页（会话抽屉）每个会话标题的**右侧**多一个状态位，**右对齐、与标题同行、不挤压标题**。
四种状态，**同时至多显示一个 —— 取优先级：圆环 > 绿点 > 黄点**（已定）。

| 优先级 | 状态 | 显示 | 出现 | 消失 |
|---|---|---|---|---|
| 1 | 正在生成 | ⭕ 加载圆环 | 该会话有流式在跑 | 流式结束 |
| 2 | 后台生成完毕 | 🟢 绿色小点 | 该会话在后台写完了回复，且**你没打开过** | 打开该会话 |
| 3 | 有草稿 | 🟡 黄色小点 | 该会话有未发送的输入 | 发出 / 清空该会话的草稿 |
| — | 一般 | 不显示 | — | — |

> **为什么不并排显示**：圆环是"正在动"、绿点是"有你没看的结果"，两者都属于
> "这件事还没完"，比草稿更该被看见；草稿是自己留的，输入框里随时看得见字，
> 藏掉的代价最小。代价是"正在生成 + 有草稿"时黄点不显示 —— 已接受。

**「后台并行生成」是前置能力**，不是顺手就能加的显示：现在 `openConversation()`
一进来就 `stop()`，流式只活在**当前**那个会话里 —— 切走等于掐断，列表也就无从
知道谁在生成、谁写完了。要先把流式改成**按会话持有、切走不中断**：

- [ ] 流式按会话持有，切会话不中断；停止按钮作用于**当前**会话
- [ ] 会话级状态机：`idle` / `streaming` / `finished-unseen` / `has-draft`
      （草稿已按会话落库（§35），这一格基本现成）
- [ ] 列表行的状态位：画在标题行右端，随分组标题与搜索框一起遵守 §15 的网格
- [ ] 按上表的优先级取一个显示，状态消失时机照上表
- [ ] 真机验收：四个状态各走一遍；两个状态同时命中时确认只显示优先级高的那个

---

## 📌 P2 · 其它

- [ ] **Macrobenchmark 回归门槛** —— 滚动 + 流式两个用例，钉住 `95th < 16.7ms`。
      现在多了两种重控件（WebView 图表 / Canvas 公式），门槛更应该立起来。
- [ ] **导出 TXT** —— Markdown 已够用，TXT 顺手补上。
- [ ] **最近图片条**（官方面板顶部那条）—— 需 `READ_MEDIA_IMAGES`；用户已确认暂时不用，暂缓。
- [ ] **续写也支持 OpenAI 兼容通道** —— 那条协议要用 `/beta` 端点 + `prefix: true`，
      而 `/beta` 不在本项目配置的 Base URL 上（见 `ContinuePolicy` 的注释）。
- [ ] **行内公式与文字混排** —— 现在行内公式独占一行。真要混排得把公式排版成
      `AnnotatedString` 塞进 Markdown 渲染器的内联流，是另一个量级的工程。
- [ ] **Mermaid 的懒加载** —— 3.4MB 的 mermaid.js 现在随包发布（离线可用），
      可以把时序图 / 类图等冷门语法再拆一层。

---

## 🐛 已知问题

### 2026-11-26：`file_id` 附件在上下文统计里几乎不计入

**现象**：开启文件 API 后附一个 3.18 MB 的 JSON（附件卡片显示「已上传到文件 API」），统计面板的
「上下文占用」仍只有 5.8k，其中的附件部分 4.1k / 0.4%。按 `TokenEstimate` 的规则（非 CJK
4 字符 ≈ 1 token），3.18 MB 的 JSON 应约 **79 万 token**，占 1M 窗口约 79% —— 差两个数量级。

> 这组数字来自真机统计面板截图（该版本把附件单列一行）。仓库当前 `main` 的面板没有这一行，
> 但**同一处估算缺陷在 `usedTokens` 里一模一样**，可直接用「带一个 `file_id` 附件的会话」
> 复现：圆环与「本地内容合计」都不涨。

**根因**：附件折算只读 `Attachment.data`（[附件估算](app/src/main/java/com/simplechat/app/ui/chat/RequestContent.kt#L103)）：

- 图片按每张 `ImageTokenUpperBound`（1024）计 —— 没问题；
- 非图片一律 `TokenEstimate.of(attachment.data)`，而走文件 API 的附件 `data` 是空串
  （字节在服务端，本地只有 `file_id`）→ 估算塌成 0。

`originalTextChars` 在上传时写进去了（[上传](app/src/main/java/com/simplechat/app/data/FileApiTextCache.kt#L45)），
但**全仓库没有任何地方读它**；「选文件即上传」那条路连字符数都没记
（[RemoteFileImport](app/src/main/java/com/simplechat/app/data/RemoteFileImport.kt#L46)）。
`Attachment.sizeBytes` 对这类附件同样是 0（`data` 为空，见
[Attachment](app/src/main/java/com/simplechat/app/data/Attachment.kt#L92)）。

**影响**：

- 圆环与面板低估上下文，用户看不到「这个文件已经吃掉大半窗口」；
- 与 v1.2.0 的约定矛盾 —— release notes 写明「文件引用可减少请求体积。**文件正文仍计入模型上下文和输入 token**」；
- 压缩切点（[compactionCutIndex](app/src/main/java/com/simplechat/app/ui/chat/ContextCompaction.kt#L24)）与
  单条消息的 token 标签（[MessageMeta](app/src/main/java/com/simplechat/app/ui/chat/MessageList.kt#L1390)）
  是同一套口径，所以「该压缩了」的提示会迟到；而发送前的预算校验按真实 payload 算，
  于是会出现「统计说没满、一发送就被拒」。

**修法（待做）**：

- [x] `Attachment` 增加持久化字段 `originalBytes: Long = 0`（附件是 JSON 列，带默认值，**不需要 DB 迁移**）。
      上传时写入：`RemoteFileImport` 记 `file.length()`，`FileApiTextCache` 记内容字节数；
      能解出正文的场合同时写 `originalTextChars`。
- [x] 把估算收成**一个**函数：图片（含 `remoteImage` 的文件 API 图片 —— 它按 `image` block 发送）按张 1024；
      有正文 → `TokenEstimate.of(data)`；只有引用 → 先用 `originalTextChars`，否则用 `originalBytes` 折算，
      二进制文档按「未知」处理（分类口径与存量回填见下一节），**任何情况下都不再是 0**。
- [x] `ContextStats` 增加「大小未知」的附件计数，供面板单列一行。
- [x] `ContextStats.usedTokens`（[累加处](app/src/main/java/com/simplechat/app/ui/chat/ChatViewModel.kt#L1351)）、
      面板的附件一行、`MessageMeta`、`compactionCutIndex` 全部调同一个函数，杜绝口径漂移。
- [x] 单测五种情况：`file_id` + 只有 `originalTextChars`、`file_id` + 只有字节数、`remoteImage`、
      本地文本附件、空附件列表。

**存量消息怎么补（已经上传过的附件没有 `originalBytes`）**：

先说结论：**不能靠「按 `file_id` 重新下载」修正**。官方文档写明「上传的原始文件和解析结果都不支持
下载」，所以拿不到正文、也拿不到解析结果，唯一可靠的来源是**元数据回查**：

- OpenAI 兼容：`GET {filesEndpoint}/{file_id}` → 文件对象里 `bytes` 必有
  （[查询文件](https://api-docs.deepseek.com/zh-cn/api/retrieve-file/)）。
- Anthropic 兼容：`GET /anthropic/v1/files/{file_id}` → 大小字段叫 `size_bytes`，且必须带
  `anthropic-beta: files-api-2025-04-14`（[Files API](https://api-docs.deepseek.com/zh-cn/guides/files_api/)）。
  解析时两种字段名都要认。
- 文件不可变 → 回查成功后**永久缓存**；失败（404 已过期 / 403 换账号 / 网络 / 文件 API 已关闭）
  存 10 分钟负缓存，避免每次开面板都打一遍。

- [x] `ServiceApi` 补一个 `retrieveFile(endpoint, key, fileId)`（GET，兼容 `bytes` / `size_bytes`），
      以及按 `fileEndpoint + fileAccount` 分组的批量回填（并发 ≤ 2）。
- [x] **打开会话时懒回填**：统计计算前对「`file_id` 附件且没有 `originalBytes`」的条目发一次回填，
      把结果写回附件 JSON（这类附件 `data` 为空，行很小）→ `snapshotFlow` 自然重算圆环。
      这样用户不必先发一条消息才看到正确数字。
- [x] **发送时顺手回填**：`outgoingAttachments` 本来就要校验 `fileEndpoint` / `fileAccount`，
      在同一段 IO 里带上回查，失败只记日志、**不阻塞也不失败发送**。

回填到 `bytes` 之后的估算口径（按类型分开，不要一刀切）：

| 附件 | 估算 | 理由 |
|---|---|---|
| 图片（含 `remoteImage`） | 按张 1024 | 与字节数无关，回查对图片没用，可跳过 |
| 纯文本类（txt / md / json / csv / 代码 / 日志，按 mime + 扩展名判） | `bytes / 4` | UTF-8 下 ASCII 正好 4 B/token，CJK ≈ 4.5 B/token，两种都落在 ~12% 内 |
| 二进制文档（pdf / doc(x) / ppt(x) / xls(x) / epub / mobi） | **不折算，标「未知」** | 3 MB 的 xlsx 与服务端解析出的 token 没有可靠换算；编一个数会把圆环彻底带偏 |

- [x] 兜底顺序固定为：`originalTextChars` → `originalBytes` → 回查 `bytes` → **未知（显式标注，永不 0）**。
- [x] 二进制文档未回填/不可估时，面板写「另有 N 个文档附件大小未知（服务端解析）」，不要塞进总数。
- [ ] 不建议用服务端 `tokensIn` 反推残留值：它只代表最近一次请求，还混入记忆、工具声明与逐轮指令，
      误差不可控 —— 最多进诊断日志，不进 UI。

**验收**：同一个 3.18 MB JSON，统计里的附件部分应显示约 790k（1M 窗口的 ~79%），圆环随之变色；
面板数字与发送前预算校验的输入估算一致。**老会话**（本次修复前上传的附件）在打开会话后，不发送新消息
也应显示同样的数字；断网 / 文件过期时退化为「大小未知」标注，而不是 0。

**待确认**：截图来自一台机器上**未提交**的本地构建（`上下文构成` / `自动压缩预留` / `可用空间`
这些文案在 `main`、全部远端分支、以及 v1.2.6-beta.4 的 release APK 里都不存在 —— 已按
UTF-8 / UTF-16LE 两种编码逐字节搜过 `resources.arsc` 与 `classes.dex`）。那部分改动推上来之后，
面板的附件一行要改成调用同一个函数，否则修完估算面板仍是错的。

### 2026-11-15 新增

| 问题 | 影响 | 计划 |
|---|---|---|
| DeepSeek 导出的搜索 / 读链步骤未导入 | 历史消息缺时间线（正文与思考在） | 下一阶段映射到 `timeline` |
| ~~单条消息附件超过 2 MB 只能截断读取~~ | 已解决（v1.1.2）：图片字节落盘，行里只留文件名 | — |
| 2000+ 会话时列表滚动与搜索未压测 | 可能出现卡顿 | 分批渲染 / 前缀索引 |`n| 落盘图片没有启动期 GC | 极端情况下（进程在删除中途被杀）会留孤儿文件 | 启动时按 `attachment_refs` 扫一遍 |
| 「覆盖同名」仅按标题判定 | 两个不同对话恰好同名时，本机那条会被删 | 升级为「标题 + 首条提问」 |
| 语音输入与朗读下线中 | 无语音入口 | 见 `ui/common/FeatureFlags.kt` 的开关与清单说明 |

### 更早

- [ ] **切换语言后状态栏不沉浸（真机：澎湃 OS3）** —— 切语言 = `recreate()`，重建后状态栏
      失去沉浸；**冷启动正常**（退出重进即恢复），模拟器（AOSP）复现不了。已排除：
      ① `enableEdgeToEdge` 本身没问题（解剖 activity-1.13.0 字节码确认它设
      `decorFitsSystemWindows(false)` / 系统栏上色 / `ContrastEnforced=false`）；
      ② 在 `ON_RESUME` 重施一遍 + 一帧 `decorView.post` 补刀 + 显式补写
      `isStatusBarContrastEnforced = false` —— **真机上仍复现**。嫌疑：MIUI / HyperOS
      自己的窗口管线在重建 / resume **之后**还会重设窗口属性，比 resume 更晚。
      以后可试的方向：`onWindowFocusChanged` 或更长延迟后重施；或干脆绕开
      `recreate()` —— 语言切换改成运行时换 locale（CompositionLocal + 取词路径跟走），
      没有重建就没有这条竞态。**影响小、有冷启动兜底，用户已接受**。

---

## ⚠️ 待补验

- [ ] **附件随压缩摘要、随会话分叉、随 Markdown 导出的实际产物** —— 逻辑已写，纯函数有单测，未在真机走完整流程。

---

## 🚫 明确不做

- 多图查看器翻页、工具调用（客户端可执行的那种；服务端搜索工具是另一回事，已支持）。
- 任务列表复选框的可点击交互（纯展示，不需要）。
- 自动备份、云同步、账号体系。
- 单条消息导出（用户判断没用）。
- Chatbox `messageForksHash` 分支展开（语义不同，刻意不导入，只取当时正在看的那条）。
- 删除 `conversations.provider` / `model` 两列死数据（删表会级联清空消息，收益不抵风险）。
- **把 OpenAI 兼容通道整体换成 Anthropic 兼容** —— 后者覆盖面窄得多（自建端点大多只有
  `/chat/completions`）。两条通道并存是刻意的，见 `ApiStyle` 的注释。
- **给数学公式引 WebView + KaTeX** —— 每个公式一个 WebView 实例，长列表滚动会明显掉帧，
  与「轻量流畅第一」直接冲突。

---

## 🌐 多语言支持

- [ ] **中英混排验证** —— 中英混排的间距与换行规则**真机**统一验证（文案抽离 / 中英双语 /
      切换入口 / 排版按语种分档四项已落地，记录见 `docs/11-实现记录.md`）

---

## 🧭 v1.1.3 遗留（已知，未做）

- [ ] **启动时清理无引用的附件文件**：当前只在删除会话 / 消息时删落盘图片；
      导入中途崩溃会留下孤儿文件（占空间，但不影响功能）。
- [ ] **DeepSeek 导出的搜索 / 读链步骤**（`TOOL_SEARCH` / `TOOL_OPEN` / `TOOL_FIND` /
      `READ_LINK`）仍未进 `timeline`：过程与引用角标会缺，正文不受影响。
- [ ] **非图片附件**（官方导出只有元数据、没有字节）仍未导入；可选做法是补一条
      "附件：name（导出未包含）"的占位说明。
- [ ] **导入失败的会话**目前只在对账文案里给出原因与最多 3 个标题；若反馈集中，
      可在数据管理页加一个"查看详情"列表。
- [ ] **朗读**只在模拟器上验过"无引擎"分支：真实音色、语速、长文断句仍需真机听感验收；
      音色列表取决于系统 TTS 引擎（不同厂商差异大）。
