# API 配置动线（循序渐进）

> 对应需求：用户原话——“比如 api 配置可以参考这个动线，先填写名称，base url，api 协议之类的，再填写 api key，然后‘测试连接并获取模型列表’，再去选择模型，再去可以进一步地设置模型的参数能力等，循序渐进。”
>
> 参考截图（仅作动线参考，不照搬字段）：`artifacts/reference/api-config-ref-1.png`（第三方模型提供商）、`api-config-ref-2.png`（自定义模型 API）、`api-config-ref-3.png`（模型参数）。
>
> 同时执行全局 UI 原则：**界面少说话**——靠步骤顺序、分组、占位、状态与折叠层级引导，不写教学段落；只保留必要的限制/风险提示，并尽量短。
>
> **Round 36 修订**：用户反馈「1/2/3 是什么意思、界面里套按钮是啥意思，直接把按钮做成列表里的一条不行吗」。已去掉分区编号（改为与设置首页一致的普通分组标题），并把「测试连接并获取模型列表」从卡片内的大胶囊按钮改成卡片里的普通动作行：测试中禁用并显示进行中文案，结果直接作为该行副标题（失败红字），与「选择模型 / 模型能力与参数」同一列表节奏。

## 1. 结论

`SettingsPage.API_PROFILE`（`ApiPage`）从“字段平铺、协议/联网/地区压在最后”改为：

1. **基础信息**：配置名称 → 服务商 → API 协议 → Base URL（先定义“连什么”）；
2. **认证**：API Key（只显示已加密保存 / 未配置）；
3. **连接与模型**：动作行“测试连接并获取模型列表”（结果作为该行副标题，失败红字）→ “选择模型” →（选中后）“模型能力与参数”；
4. **高级设置**：默认折叠，只放智能搜索（按原条件显示）与地区。

关键取舍：

- 数据模型里只有一个协议字段 `apiStyleId`。**可编辑入口只保留一个**，放在“基础信息”的“API 协议”，继续打开原有 `SettingsDialog.ApiStyle`（`AUTO` / `OPENAI` / `OPENAI_RESPONSES` / `ANTHROPIC` 原样保留）。高级设置里不再重复协议或放只读“API 通道”行——同一设置出现两处会让人误以为能分别修改；实际生效通道由该行的当前值表达。
- 没有新增“保存 / 完成 / 取消”按钮：原有即时保存模型不变，顶部返回键即收尾。
- 新建配置直达编辑页（task-9）：点「新建配置 / New profile」立即用本地化默认名创建并进入 `ApiPage`，不再先弹名称对话框；名称在编辑页首行随时可改，重名自动补序号（见 §3.1）。创建仍走原有 `store.createApiProfile(name, copyCurrent = false)`，默认字段不变。
- 所有回调、持久化、协议解析与 API 路由均未改动；`SettingsNav` 状态机、页面枚举未动。`SettingsScreenPageBody.kt` 在 task-6 未改，task-9 仅新增 `onNewProfile` 接线（`onNew = onNewProfile`）。
- 未新增任何数据字段；参考图里本 App 数据模型不支持的部分（多模型集合、输入类型、推理档位编辑等）明确不做，详见 §5。

## 2. 改动前的动线

`ApiPage` 旧顺序（`SettingsScreenParts8.kt` 原 206–326 行）：

| 顺序 | 区块 | 内容 |
| --- | --- | --- |
| 0 | 页面顶部 | `profileError` 红字 |
| 1 | 单卡 | 重命名配置（值 = 配置名称） |
| 2 | 服务 | 服务商 → Base URL → 模型 → 模型能力（仅已选模型时） |
| 3 | 鉴权 | API Key → 测试连接 |
| 4 | 卡片外 | 测试结果（`testResult`，灰色小字） |
| 5 | 协议通道 | 协议通道 → 智能搜索开关 / 官方 Pro 提示 → 地区 |

问题：

- **协议在最后，但它是“连什么”的一部分**：测试连接、模型列表都依赖协议；切换协议还会清空已拉取的 `modelIds / modelContextWindows / modelMetadata`（现有行为）。用户被要求先看到“测试连接”，却到最后才能改协议。
- **认证夹在模型中间**：服务 → 模型 → 模型能力 → API Key → 测试连接，基础信息、认证、模型三段交错。
- **测试与选模型被高级项隔开**：测试结果下面不是“选择模型”，而是协议、联网、地区；模型能力入口又出现在测试之前。
- **高级项与核心项同权平铺**：协议、搜索、地区占满首屏，和必填的地址/Key 混在一起。
- **文案偏多**：模型空态提示两句、配置列表提示两句、Pro 提示两句，都在解释操作；地区行还保留着简短用途说明“用于时间地点提醒”（本次保留，它只有六个字且能避免“地区是干什么的”这一疑问）。

## 3. 改动后的动线

### 3.1 进入配置（新建 / 复制 / 编辑）

`ApiProfilesPage` 只保留配置列表 + 新建/复制两行；顶部引导文案与新建/复制两行的副标题已删除（配置行本身已足够表达）。

- **新建配置（直达编辑页，task-9）**：点「新建配置 / New profile」**立即创建一份新配置并进入 `ApiPage`**，不再先弹名称对话框。
  - 默认名：本地化 `api_profile_default_name` = 新配置 / New profile；已有同名时由 `uniqueProfileName` 依次补序号（`新配置 2`、`新配置 3`…，取第一个空位；比较忽略首尾空白）。
  - 默认字段：仍走 `store.createApiProfile(name, copyCurrent = false)` → 与旧对话框新建路径完全一致（provider `CUSTOM`、空 Base URL、空 `modelId`、协议 `AUTO`、无 Key、无已拉取模型列表）；创建后自动激活。
  - 改名：进入编辑页后，第一行「配置名称」通过 `onRename` 打开原重命名对话框，即时保存；名称在首行右侧可见。重命名仍不校验重名（既有行为）。
  - 连点保护：`SettingsScreenParts1.createProfileAndOpen()` 用 `Mutex` 串行，并在创建前重新读取最新列表再算默认名；连点两次得到 `新配置`、`新配置 2`，不会出现两份同名。写入后先 `stored = fresh` 再 `openProfile`，避免编辑页在 store 回流前读到空 `editingProfile`。
  - 返回：编辑页顶部返回 / 系统返回都回 `API_PROFILES`（parent 未变）。
- **复制当前配置**：仍先确认名称（默认值 = 当前配置名 + 本地化「副本 / (copy)」后缀），确认后 `createApiProfile(name, copyCurrent = true)` 创建并进入 `ApiPage`；语义未变。
- **编辑已有配置**：列表行点击编辑图标进入 `ApiPage`；顶部标题即配置名称，返回键回到配置列表。

### 3.2 `ApiPage` 主路径

| 步骤 | 行 / 控件（实际文案） | 当前值展示 | 行为（原有回调，签名不变） |
| --- | --- | --- | --- |
| 1 基础信息 | **配置名称** | `profile.name` | `onRename` → `ApiProfileName(profile = …)`；重命名即时保存 |
| 1 基础信息 | **服务商** | `provider.displayName` | `onPick(Provider)` → 切换服务商；现有行为：同时重置为该服务商默认 Base URL/默认模型并清空已拉取模型列表与覆盖（未改） |
| 1 基础信息 | **API 协议** | `ApiStylePreference` 当前档位文案（如“自动（按端点选择）”） | `onPick(ApiStyle)` → 原有四档；切换后清空已拉取模型列表（未改） |
| 1 基础信息 | **Base URL** | `stored.baseUrl`，空白时显示 `provider.defaultBaseUrl`；`CUSTOM` 且都为空时显示“未设置” | `onPick(BaseUrl)` → 原有输入框；改动后清空已拉取模型列表（未改） |
| 2 认证 | **API Key** | “Key 已加密保存” / “未配置” | `onPick(ApiKey)` → 原有密文输入框（`secret = true` 的 `TextInputDialog`）；保存后清空已拉取模型列表（未改）。**任何状态下都不回显 Key 明文/密文** |
| 3 连接与模型 | **测试连接并获取模型列表**（主按钮） | — | `onTest`（原有）：`fetchModelCatalog` → 成功后把 `ids / contextWindows / metadata` 写回当前配置 → `testResult` = `api_test_ok` 或 `api_test_failed`；`testing` 时按钮禁用并显示“正在测试并获取模型列表…” |
| 3 连接与模型 | 测试结果（紧贴按钮下方、居中一行） | 成功：`连接成功，可用模型 N 个`；失败：`连接失败：<原因>`（红字） | 只读；不新增结果面板/说明。异常仍走 `profileError`（页面顶部红字），保持原逻辑 |
| 3 连接与模型 | **选择模型** | `stored.modelId`，空白显示“未选择” | `onPick(Model)` → 原 `ChoiceDialog`：`ModelCatalog.pickerModels`（远端列表优先 + 内置目录补齐），底部有“手动填写模型”；空态提示缩短为“先测试连接，或手动填写模型” |
| 3 连接与模型 | 模型为空且选择器无任何可选项时，行下一句短引导 | “先测试连接，或手动填写模型” | 仅 `modelId` 为空且 `modelIds` 无有效项、`knownModels(provider)` 为空（即 `CUSTOM` 尚未拉到列表）时显示；其余未选模型场景靠“选择模型 / 未选择”行本身引导，不再加字 |
| 3 连接与模型 | **模型能力与参数**（仅已选模型时） | 标题 + 一行摘要：如 `上下文 1M · 视觉 · 思考`；有最大输出信息时再带 `最大输出 Nk`，拿不到的项省略 | 整行可点 → `onPick(ModelCapabilities)` → 原能力对话框（图像输入 / 深度思考 / 上下文上限，OpenAI 风格时还有思考请求格式）；未选模型时不显示该入口 |

测试结果为什么能变红但不改 `SettingsScreenPageBody.kt`：失败消息由 `api_test_failed`（`连接失败：%1$s` / `Connection failed: %1$s`）拼出，`ApiPage` 取该模板 `%1$s` 之前的固定前缀，判断 `testResult.startsWith(prefix)` 即用 `colors.danger`；成功消息用 `colors.placeholder`（与现有服务页反馈一致）。这只是配色推断：消息本身及 `PageBody` 的组装逻辑未动，判不出时回落中性色，不会误改文案。

能力摘要取值与“模型能力”对话框同源：`ModelCatalog.find(provider, modelId, stored.modelContextWindows, stored.modelMetadata, stored.modelOverrides)`（内置能力表 + 端点元数据 + 手动覆盖）。摘要包含：

- 上下文窗口：有效值（手动覆盖优先 → 端点值 → 内置基线 → 未知模型默认 128k），用 `TokenEstimate.format` 压成 `128k` / `1M`；
- 最大输出：仅当有效 `maxOutputTokens > 0` 时显示；数据取不到就省略；
- 视觉 / 思考：仅当有效能力为支持时显示对应短词。

摘要只读；要改能力仍进“模型能力与参数”对话框（上下文/视觉/思考/请求格式的原有覆盖逻辑不变）。摘要不可用时（理论上仍会有上下文默认值）退化为只显示标题入口，标题始终可见。

### 3.3 高级设置（默认折叠）

一张独立 `SettingsCard`，首行是 `SettingsValueRow` 可点 header：文案“高级设置”，右侧箭头随展开/收起在 `ChevronDown` / `ChevronUp` 间切换；下方 `AnimatedVisibility` 展开（`rememberSaveable(profile.id)` 记住状态，默认 `false`，切换配置会重置为折叠）。展开后：

| 行 | 显示条件 | 内容 / 回调 |
| --- | --- | --- |
| 智能搜索 | `stored.supportsWebSearch` 为真（扩展通道 / 已配置独立搜索 API / 官方 Flash / OpenAI 搜索条件，沿用原判断） | `SettingsSwitchRow`，选中值 `stored.webSearch`，`onCheckedChange = onWebSearch`（原回调） |
| Pro 短提示 | 不满足上一行，且 `isOfficialDeepSeekEndpoint(stored.baseUrl)` 且 `stored.modelId == DEEPSEEK_PRO` | 一行小字：**“Pro 需启用独立搜索 API；内置搜索请改用 Flash。”**（原两句提示的压缩版，保留限制条件） |
| 地区 | 始终显示 | “地区”，值为 `stored.locationRegion`，空白时沿用“用于时间地点提醒”；`onPick(Location)` → 原输入框 |

其余情况（非扩展通道且非官方 Pro）展开后只有“地区”一行。折叠时不占首屏，也不影响这些设置原来的保存行为。

### 3.4 页面底部 / 收尾

不加保存或完成按钮。`SettingsPageHost` 仍为每个页面统一追加 32dp 底部留白，并有 `navigationBarsPadding`；顶部返回键回到 `API_PROFILES`。所有字段仍是“改完即存”（下次进入/切页仍生效）。

## 4. 渐进披露与文案克制

具体做法：

1. **主路径一步只问一类事**：基础信息（连什么）→ 认证（凭证）→ 连接与模型（测通、取列表、选模型）→ 高级（按需）。分组标题用短标题（与设置首页的“连接与数据 / 对话 / 外观与显示”同一形式），不编号、不写步骤说明。
2. **状态即引导**：
   - API Key 行值 = “Key 已加密保存 / 未配置”；
   - 测试动作行在 `testing` 时禁用 + 进行中文案；成功/失败反馈直接作为该行副标题（失败用危险色），不再在卡片内嵌大按钮；
   - 模型行值 = 当前模型 / “未选择”；
   - 地址为空时显示实际会用的默认地址或“未设置”；
   - 能力摘要只在选中模型后才出现，避免空入口；
   - 高级设置默认折叠；Pro 限制只在相关条件下出现在展开区。
3. **空出口才提示**：只有“模型选择器里真的没有可选项”时，才在模型行下给一句最短出口提示；正常可选时不再解释“点此选择”。
4. **删除/压缩的冗余文案**：

| 位置 | 改动前 | 改动后 |
| --- | --- | --- |
| 协议行与协议弹窗标题 | “协议通道” | “API 协议” |
| 测试动作 | “测试连接” / “正在测试…”（主色胶囊按钮） | “测试连接并获取模型列表” / “正在测试并获取模型列表…”（卡片内动作行，结果作副标题） |
| 模型行 | “模型” | “选择模型” |
| 能力入口 / 能力弹窗标题 | “模型能力” | “模型能力与参数” |
| 模型弹窗空态 | “还没有模型列表。先点「测试连接」拉取这个端点的模型，也可以手动填写。” | “先测试连接，或手动填写模型” |
| Pro 提示 | 两句（启用独立搜索 API / 切到 Flash 使用内置搜索和读链接） | 一句：“Pro 需启用独立搜索 API；内置搜索请改用 Flash。” |
| 配置列表顶部提示 | 两句（逐项枚举 + 自动保存 + 点按切换 + 本地/备份说明） | 移除；新建/复制副标题也移除 |

没有新增任何步骤说明、教学句或“为什么”段落；最终保留的必要提示只有：Pro 搜索限制、模型列表为空时的出口、Base URL 缺失时的“未设置”状态。

## 5. 参考图对照与现有数据模型限制

参考图是别的产品的配置弹窗，字段不能直接映射到本 App。逐项对照如下（**不支持的不新增字段、不伪造 UI**）：

| 参考图里的东西 | 本 App 现有数据/能力 | 本次处理 |
| --- | --- | --- |
| “第三方模型提供商 / 自定义模型 API”双 Tab、Provider ID、显示名称 | 一个配置档 = `name` + `providerId`（`DEEPSEEK / OPENCODE_GO / CUSTOM` 三档预设）+ `baseUrl` + `apiStyleId`；没有独立 Provider ID / 显示名称字段 | 不引入双 Tab 或 Provider ID；用“配置名称 + 服务商 + Base URL”表达同一件事 |
| Provider 下拉（内置目录） | `ProviderKind` 三选一 | 保留原 Provider 对话框，顺序前移 |
| API 协议（OpenAI Chat Completions 等） | `ApiStylePreference`：自动 / OpenAI 兼容 / OpenAI Responses / Anthropic 兼容 | 保留全部可选值，行名改“API 协议”，放在基础信息 |
| API 地址 | `baseUrl`（空白回落到服务商默认值） | 保留 Base URL 行与输入框 |
| API 密钥 | `apiKeyEncrypted`（加密保存；`TextInputDialog(secret = true)` 密文输入） | 保留，仅显示已保存/未配置；不回显 Key |
| “获取可用模型” / “添加模型” | `onTest` 调 `fetchModelCatalog` 落库 `modelIds / contextWindows / metadata`；模型是单一 `modelId`，另有“手动填写模型” | 改成主按钮并前置到选模型之前；不新增多模型集合、不做“添加模型”卡片；手动填写保留 |
| 模型 ID / 显示名称（可编辑） | 模型 ID 由选择器/手动填写；显示名来自远端 `metadata.name` 或内置基线（只读） | 不新增显示名编辑字段；选择器标签沿用 `ModelInfo.displayName` |
| 上下文窗口（输入框） | 有：`ModelCapabilityOverride.contextWindow`，在“模型能力”对话框的“上下文上限（token）”里手动覆盖 | 保留；摘要显示生效值，实际修改仍走原对话框 |
| 最大输出 tokens（输入框） | 远端 `RemoteModelMetadata.maxOutputTokens` 或内置基线推导值为只读；`ModelCapabilityOverride` **没有**该字段 | 只在摘要里只读展示；不新增可编辑字段（否则要改存储/请求预算，超出本次范围） |
| 输入类型 文本 / 图片（复选） | 只有 `supportsVision` 布尔（覆盖字段 `vision`）；没有“文本/图片输入类型集合” | 摘要里以“视觉”表示支持图像输入；不新增输入类型字段。文本输入是固定能力，无需开关 |
| 推理等级开关 + 档位 / API 参数值 / “添加档位” | `effortLevels` 由端点元数据或内置基线只读推导，没有“每模型可编辑档位表”的存储/界面；`ReasoningWire` 仅在 OpenAI 风格下可手动覆盖请求格式，与档位表无关 | **不改**：不显示无效的推理等级开关或档位编辑；不发明档位/参数值数据。若未来要支持，需先扩展 `ModelCapabilityOverride`/存储与请求映射，属于独立需求 |
| 取消 / 保存按钮 | 无草稿态；所有行即时保存（切 provider / 协议 / 地址 / Key 会清空已拉取模型列表，这是既有规则） | 不加保存/取消；返回键即收尾。清空规则原样保留并写进 §3 |
| “高级设置”折叠 | 原高级项 = 协议通道 + 智能搜索（或 Pro 提示）+ 地区 | 协议移到基础信息（唯一可编辑入口）；折叠区只留智能搜索（按原条件）+ Pro 短提示 + 地区 |

补充：参考图里的“模型参数”卡片（gemini-4-hydrogen…）属于“添加多个模型并逐个调参”的形态；本 App 当前每个配置只维护一个 `modelId`，因此能力入口只对当前选中的这一个模型出现。

## 6. 改动文件与边界

| 文件 | 改动 |
| --- | --- |
| `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts8.kt` | （task-6）重写 `ApiPage` 的内容与顺序；新增私有 `ApiModelCapabilityRow`；`ApiProfilesPage` 移除顶部提示与新建/复制副标题。函数签名、回调集合、逻辑不变。task-9 未改本文件 |
| `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenDialogs.kt` | （task-6）仅四处 API 对话框文案；回调、校验、落库逻辑全未动。task-9 仅补一行注释说明新建不再经过 `ApiProfileName`（该对话框仍服务重命名与复制），逻辑未改 |
| `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenParts1.kt` | （task-9）新增 `createProfileAndOpen()`：本地化默认名 + `uniqueProfileName` 去重 + `Mutex` 串行；`stored = fresh` 后调用 `openProfile`；向 `SettingsPageHost` 传 `onNewProfile` |
| `app/src/main/java/com/simplechat/app/ui/settings/SettingsScreenPageBody.kt` | （task-9）新增 `onNewProfile` 参数；`API_PROFILES` 的 `onNew = onNewProfile`（不再设置 `SettingsDialog.ApiProfileName()`）；其余未动 |
| `app/src/main/java/com/simplechat/app/ui/settings/SettingsProfileNames.kt` | （task-9，新增）`uniqueProfileName(base, existing)` 纯函数：`base` → `base 2` → `base 3`… |
| `app/src/test/java/com/simplechat/app/ui/settings/SettingsProfileNamesTest.kt` | （task-9，新增）6 个用例锁定去重规则（空位复用、空白、英文、连续新建） |
| `app/src/main/res/values/strings_api_config.xml` | （task-6）新建，`api_flow_*` 新 key；（task-9）新增 `api_profile_default_name` = 新配置 |
| `app/src/main/res/values-en/strings_api_config.xml` | 同上；`api_profile_default_name` = New profile |
| `docs/API-CONFIG-FLOW.md` | 本文件 |
| `app/src/androidTest/java/com/simplechat/app/ServiceConfigUiRegression.kt` | （task-9）根页「语音与朗读」选择器改为 `settings_voice_and_read_aloud`、关闭态摘要改为 `settings_state_off`；移除已删除的 `service_shared_settings` 断言；新增「新建配置直达编辑页」检查（含默认名/默认字段/激活项/返回后恢复选中） |
| `app/src/androidTest/java/com/simplechat/app/HistoryShellRegression.kt` | （task-9）根页「数据」改用 `settings_data_entry`，点入后断言二级页标题 `settings_data` |

未改动（有意）：

- `SettingsScreen.kt`、`SettingsScreenParts2/3/6/7.kt`、`SettingsNav*`、`SettingsPage` 枚举 —— 本轮未改；页面标题、parent 表不变。测试结果、`profileError` 沿用原有生成方式。
- `SettingsDialog.ApiProfileName` 的“新建”分支保留但不再有入口（`onNew` 已改为直达）；重命名与复制分支照旧。`SettingsDialogsStateMachine` 及其单测未动。
- `SettingsStore.createApiProfile` 与 Rust `settings_profiles.rs` 的 `create` 逻辑未改（`new_profile(..., "CUSTOM", "", "", now)`）；没有在存储层强制配置名唯一，去重只在新配置直达路径上做。
- `values/strings.xml`、`values-en/strings.xml` —— 旧 key 保留（`api_test_ok`、`api_test_failed`、`api_profile_key_saved`、`api_key_unset`、`api_model_unset`、`settings_web_search`、`settings_location`、`settings_location_hint_short` 等仍被复用）；`api_testing` 仍被服务 API 页复用所以不改；仅新增文件。
- `ToolApisPage`（搜索/文件/生图 API 分区）结构与逻辑未改；lead 收尾移除了其下重复的“工具设置共享”说明行（`ServiceApiDialog.kt`）；settings-ui 负责的 ROOT/对话/语音/外观/数据页本轮只按 task-9 调整了 ROOT 分组与外观主题色。
- 持久化、加密存储、协议解析、API 路由、`ModelCapabilityOverride` 字段含义均未改。

## 7. 验证

### 7.1 自动化（本代理执行）

```powershell
$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :android-app:compileDebugKotlin
.\gradlew.bat :android-app:testDebugUnitTest --tests "com.simplechat.app.ui.settings.*"
```

- `compileDebugKotlin`：通过。期间其他代理并行构建，本代理命令常显示 `UP-TO-DATE`；核对 class 输出时间可知新代码确已由并发构建编译成功（末次源码写入 03:05:58 → `SettingsScreenParts8Kt.class` 03:06:40；首次 03:02:05 → 03:02:14）。单测运行也成功合并资源、编译主代码，确认新字符串与新 composable 可编译。
- 单测首次运行遇到并行构建导致的 `bundleDebugClassesToRuntimeJar` / `bundleDebugClassesToCompileJar` 偶发失败（“Could not read path …/ui/chat/…class”，其他代理正在重写 chat 文件）；等待 20 秒重试后 **BUILD SUCCESSFUL**。
- 结果：settings 包 14 个测试类、151 个用例全部通过（末次编译后的结果：`SettingsNavControllerTest` 39、`SettingsDialogsControllerTest` 12、`SettingsApiStateControllerTest` 11、`ServiceFormStateControllerTest` 11、`SettingsBackupStateControllerTest` 11、`SettingsFeedbackStateControllerTest` 9、`ThemeEditorStateControllerTest` 9、`SyncSettingsControllerTest` 11、`LoadingWordsSheetControllerTest` 11、`SettingsOverlaysControllerTest` 8、`WallpaperEditStateControllerTest` 8、`PlainNotesTest` 5、`UpdateFlowStateTest` 4、`TypographyEditorTest` 2；failures=0、errors=0、skipped=0）。
- 本代理**没有**操作真机 `e98f2e5e` 或模拟器 `emulator-5554`（由 lead 统一截图验收）。

task-9 轮次（新建配置直达，settings-ui 在 2026-12-31 04:00 后复跑）：

```powershell
.\gradlew.bat :android-app:compileDebugKotlin --no-build-cache
.\gradlew.bat :android-app:compileDebugAndroidTestKotlin --no-build-cache
.\gradlew.bat :android-app:testDebugUnitTest --tests "com.simplechat.app.ui.settings.*" --no-build-cache
```

- `compileDebugKotlin`：**BUILD SUCCESSFUL**；`compileDebugAndroidTestKotlin`：**BUILD SUCCESSFUL**（选择器同步 + 新增断言仅编译）。
- settings 单测：**15 个测试类 157 项全过**（新增 `SettingsProfileNamesTest` 6 项；`SettingsNavControllerTest` 39 项；`SettingsDialogsControllerTest` 12 项）。未 clean、未改他人文件；期间先后被 `WallpaperFiles.kt`、`ChatboxV3.kt`（其他代理正在编辑）与一次 `kspDebugUnitTestKotlin` 的 `classes.jar` 并发失败挡住，等待重试后均通过。
- 未在设备/模拟器运行 androidTest；新增的「新建配置直达」设备断言由 lead 在验收时跑。

### 7.2 手工截图验收清单（lead）

中/英、浅/深色，至少 360dp 宽一档：

1. 新建配置：配置列表 → 点「新建配置 / New profile」→ **不出现名称对话框**，直接进入编辑页；默认名 =「新配置 / New profile」（已有同名时为「新配置 2」「新配置 3」…，可在列表里核对）；顶部标题 = 该默认名；首行「配置名称」右侧显示同名、点按可改名并即时保存；首屏顺序为“基础信息 → 认证 → 连接与模型 → 高级设置（折叠）”。返回后列表新增一行且为选中态；再点一次新建应得到「新配置 2」。复制当前配置仍先弹名称确认（默认名带「副本 / (copy)」后缀）。
2. 基础信息：配置名称 / 服务商 / API 协议 / Base URL 四行均可打开原对话框；协议弹窗标题“API 协议”且四档仍在；切换协议后已拉取模型列表被清空（既有行为）；`CUSTOM` 且地址为空时 Base URL 行显示“未设置”。
3. 认证：Key 未配置显示“未配置”，保存后显示“Key 已加密保存”；弹窗为密文输入；页面任何位置不回显 Key。
4. 连接：“测试连接并获取模型列表”是卡片里的普通动作行（无主色胶囊、无独立按钮块）；点击后行标题变“正在测试并获取模型列表…”且不可重复点；成功/失败结果作为该行副标题（失败红字“连接失败：…”）；`CUSTOM`/未知端点成功后“选择模型”弹窗能列出拉取结果并可手动填写。
5. 模型：未选时行为“选择模型 / 未选择”；`CUSTOM` 无列表时下方有“先测试连接，或手动填写模型”；选中后出现“模型能力与参数”两行入口 + 摘要（上下文、最大输出、视觉、思考按有效信息出现），点开为原能力对话框；在能力对话框把上下文/视觉/思考改掉后，返回页面摘要同步变化。
6. 高级：默认折叠；点 header 展开/收起有高度动画且箭头翻转；`supportsWebSearch` 为真时有“智能搜索”开关且切换回调生效；官方端点 + Pro 模型且非搜索通道时显示一行短 Pro 提示；始终有“地区”（未填时“用于时间地点提醒”，填写后显示值）；其余情况展开区只有地区；滚动/切页不异常，切到别的配置重新折叠。
7. 无“保存/完成”按钮；返回键回到配置列表；所有修改即时生效。
8. 英文界面：动作行“Test connection & fetch models”完整可读（必要时换行）；能力摘要（如“Context 1M · Vision · Thinking”，有最大输出时如“Max output 16k”）两行内可读。

### 7.3 已知风险 / 限制

- **测试失败反馈可能换行**：成功固定一行；失败保留“连接失败：<原因>”完整原因，原因较长时（如服务商鉴权失败的长提示）会折成两三行，未截断以保证可诊断性。若验收要求严格单行，可改为 `maxLines = 1 + Ellipsis` 或在 `PageBody` 里提供短原因（后者需另协调）。
- **失败配色靠前缀推断**：依赖 `api_test_failed` 模板在 `%1$s` 之前有固定前缀（当前中英文均满足）；若未来改该句式，失败会回落中性色，消息仍正常显示，不影响功能。
- **能力摘要的“上下文”**：对未知模型取的是 App 实际会使用的默认 128k（内置基线/默认值），与“模型能力”对话框显示的自动值一致，并非全部来自远端 metadata；最大输出无值时会缺省该段。
- **新建直达的设备回归未在本机执行**：task-9 只做编译（`compileDebugKotlin` / `compileDebugAndroidTestKotlin`）与 settings 定向 JVM 单测；`ServiceConfigUiRegression` 新增的「新建配置直达」断言未在设备/模拟器上跑过。它锁定的默认字段（CUSTOM / 空地址 / 空模型 / 协议 AUTO / 自动激活）与 Rust `new_profile` 的现有实现一致；若以后调整创建默认值，请同步该断言与本文。
- **点新建即创建并激活**：与旧创建路径一致，新配置创建后立刻成为当前配置（空白 `CUSTOM`，地址/模型待填）。若用户进入编辑页后直接返回、不配置也不切回原配置，聊天会使用这份空配置。这是「不再先填名称」直达动线的固有代价，激活语义未改；列表里原配置仍可一键切回。
- **重名规则只在界面层**：`uniqueProfileName` 仅用于新配置直达路径（精确比较 trim 后的名称，大小写不同视为不同名；取第一个空位）；复制/重命名仍可产生同名，存储层不强制唯一，既有语义未改。
- **并行构建噪声**：其他代理仍在同一工作树构建/改 chat、data 与 settings 其他文件；本轮多次遇到别家文件编译错误（如 `WallpaperFiles.kt`、`ChatboxV3.kt`）与 `kspDebugUnitTestKotlin`/`bundleDebugClassesToCompileJar` 的并发失败，等待后重跑即通过，均与本改动无关。
- **未做设备截图**：按分工由 lead 统一验收；若截图发现字号/宽度问题（如大字体下主按钮文案被省略）可优先调 `CapsuleButton` 文案或字号，不必改数据结构。
