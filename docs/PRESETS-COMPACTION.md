# 内置预设目录（P2-8）与压缩目标预算（P2-9）

> 本轮把两类仍留在 Kotlin 的共享规则迁入 Rust：
> 1. **P2-8** `ChatRepositoryShared.kt` 的 4 个内置预设 id / 6 个退役 id / 旧默认指纹与目录选择；
> 2. **P2-9** `CompactionDetailLevel` 三档 `targetDivisor`/`targetMaxChars`、输出目标公式，以及
>    压缩候选每条 `+8` 的请求开销。
>
> 规则单一来源：`chat_runtime::p13_content::{preset_reconcile, compaction_plan}`。Kotlin 只保留
> Android 本地化资源映射、Room/网络编排与 FFI 调用；未改 iOS 文件（Swift 绑定由 lead 统一重生成）。

## 1. 文件与归属

| 层 | 文件 | 职责 |
| --- | --- | --- |
| Rust 规则 | `crates/chat-runtime/src/p13_content/preset_reconcile.rs` | `PRESET_CATALOG`（4）、`RETIRED_PRESET_IDS`（6）、`RETIRED_PRESET_DEFAULT_FINGERPRINTS`（3 个 id × 2 语言 = 6 条）、默认退役清单语义 |
| Rust 规则 | `crates/chat-runtime/src/p13_content/compaction_plan.rs` | `CompactionDetailLevel`（3 档数值）、`compaction_output_target`、候选 `content + 8 + attachment` 成本；新增 `compactionPlan` ops |
| Rust 测试 | `preset_reconcile.rs` 内联 9 项、`compaction_plan_tests.rs` 13 项 | 目录/退役/旧文案反算指纹/默认覆盖；三档公式全边界、旧 op 兼容、`+8` 成本与切分对拍 |
| FFI（新） | `crates/chat-core-ffi/src/preset_catalog.rs` | `preset_catalog_defaults` → `PresetCatalogDefaults`；`lib.rs` 仅加 `pub mod preset_catalog;` |
| Kotlin 适配 | `data/ChatRepositoryParts/ChatRepositoryShared.kt` | `builtInPresets()` 从 FFI 目录 + 资源 key 取本地化文案；`planBuiltInPresetReconcile` 薄包装；无 id/退役表/指纹字面量 |
| Kotlin 适配 | `data/PresetReconcileBridge.kt` | DTO 的 `retiredIds` / `retiredDefaultFingerprints` 可空（`null` = Rust 默认；显式 `[]`/`{}` = 覆盖为无） |
| Kotlin 调用点 | `data/ChatRepositoryParts/ChatRepositoryEditing.kt` | reconcile 只传 `builtIns`/`existing`/`removedIds`/`now` |
| Kotlin 适配 | `ui/chat/ContextCompaction.kt` | `CompactionDetailLevel` 只留 `labelRes`/`instructionRes`；`compactionOutputTarget`、`compactionCandidateTokenTotal` 走既有 `compactionPlan` |
| Kotlin 适配 | `ui/chat/ChatViewModelPartsCompaction.kt` | 目标长度改 `compactionOutputTarget(maxTokens, detail)`；候选合计改 `compactionCandidateTokenTotal(candidates)` |
| Kotlin 测试 | `data/PresetReconcileTest.kt`、`ui/chat/ContextCompactionTest.kt` | 改为 FFI 契约并保留旧语义/新增矩阵 |

## 2. P2-8 内置预设目录

### 2.1 数据（Rust 常量）

内置目录（顺序即 `builtInPresets()` / `sortOrder` 来源）：

| 顺序 | id | name key | content key |
| --- | --- | --- | --- |
| 0 | `novel` | `preset_novel_name` | `preset_novel_body` |
| 1 | `essay` | `preset_prose_name` | `preset_prose_body` |
| 2 | `poem` | `preset_poem_name` | `preset_poem_body` |
| 3 | `deepseek-client-prompt` | `preset_deepseek_client_name` | `preset_deepseek_client_body` |

退役 id（6）：`third-person`、`slow-pace`、`role-a`、`cot-first-person`、`cot-user-intent`、`cot-structured`。

旧默认指纹（**实际为 6 条** = 3 个 `cot-*` id × 中/英各 1 条；`docs/SHARED-RULES.md` 审计文字里的
“9 个”与迁移前 Kotlin 源码不符，迁移以真实旧行为为准，lead 同步改审计文档）：

| id | 指纹数 | 说明 |
| --- | --- | --- |
| `cot-first-person` | 2 | 旧 beta1/beta2 中英文默认正文 + 名称的 `sha256(name + "\n" + content)` |
| `cot-user-intent` | 2 | 同上 |
| `cot-structured` | 2 | 同上 |

前 3 个退役 id（`third-person`/`slow-pace`/`role-a`）没有指纹条目，只按 `updatedAt == createdAt`
判断“没被改过”；`cot-*` 因旧版每次启动刷新 `updatedAt`，额外允许“精确匹配旧默认指纹”时删除。

### 2.2 FFI 签名

```rust
#[derive(uniffi::Record)]
pub struct PresetCatalogEntry { pub id: String, pub name_key: String, pub content_key: String }

#[derive(uniffi::Record)]
pub struct PresetRetiredFingerprints { pub id: String, pub fingerprints: Vec<String> }

#[derive(uniffi::Record)]
pub struct PresetCatalogDefaults {
    pub built_ins: Vec<PresetCatalogEntry>,
    pub retired_ids: Vec<String>,
    pub retired_default_fingerprints: Vec<PresetRetiredFingerprints>,
}

#[uniffi::export]
pub fn preset_catalog_defaults() -> PresetCatalogDefaults;
```

Kotlin 生成名：`presetCatalogDefaults(): PresetCatalogDefaults`；字段 `builtIns` / `retiredIds` /
`retiredDefaultFingerprints`，嵌套 `PresetCatalogEntry(id, nameKey, contentKey)`、
`PresetRetiredFingerprints(id, fingerprints)`。Swift 同名（snake→camel 由 UniFFI 生成）。

### 2.3 对账默认语义（兼容扩展）

既有 `presetReconcilePlan(requestJson)` 的 JSON 形状不变，只把两个字段改为可缺省/可空：

- `retiredIds` 缺失或 `null` → 用 Rust `RETIRED_PRESET_IDS`；
- `retiredDefaultFingerprints` 缺失或 `null` → 用 Rust `RETIRED_PRESET_DEFAULT_FINGERPRINTS`；
- 显式 `retiredIds: []` / `retiredDefaultFingerprints: {}` → 仍按旧覆盖语义禁用对应清理。

旧 Kotlin bridge 总是显式传两个字段，因此旧客户端/旧请求语义完全不变；新 Kotlin bridge 传 `null`
让 Rust 用默认表。`{"now":1}` 仍输出 `{"upserts":[],"deletes":[]}`。

对账规则本身不变（仍在 Rust `plan_built_in_preset_reconcile`）：`removedIds` 跳过插入；
存在且 `updatedAt > createdAt`（用户改过）不覆盖；未改过的内置按目录顺序 upsert（保留 createdAt、
更新 updatedAt）；退役 id 未改过或命中旧默认指纹则删除；用户自建预设不受影响。

### 2.4 Kotlin 剩余职责

- `builtInPresets()`：调用 `presetCatalogDefaults()`，按 `entry.nameKey` / `entry.contentKey` 用
  `when` 映射到 `R.string.preset_*` 并 `Res.get`（**这是唯一的本地化映射**；release 开
  `shrinkResources`，所以不用按名字动态 `getIdentifier`）。id、顺序、key 均不在 Kotlin 硬编码。
- `presetReconcileFingerprint`：仍为 Rust FFI 的薄包装（测试/旧调用）。
- `planBuiltInPresetReconcile`：保留 `retiredIds` / `retiredDefaultFingerprints` 可选参数（默认 `null`）
  仅用于测试/显式覆盖；生产 `reconcileBuiltInPresetsImpl` 不传。
- Room 读写、`Res`/strings、reconcile 调用时机（启动/删除墓碑）仍 Kotlin。

## 3. P2-9 压缩目标预算

### 3.1 表与公式（Rust）

| 档位（`detail` 名） | `targetDivisor` | `targetMaxChars` |
| --- | --- | --- |
| `CONCISE` | 5 | 600 |
| `BALANCED` | 3 | 1200 |
| `DETAILED` | 2 | 2000 |

`target = (maxTokens / targetDivisor).coerceIn(32, targetMaxChars)`：整数除法向零截断（Rust `i64 / i64`
与 Kotlin `Int / Int` 相同），下界 32，上界按档位封顶；`maxTokens = 0/负数` → 32；超大
（如 65,536 / 1,000,000）→ 600 / 1200 / 2000。负数除法与 `coerceIn` 边界由 Rust 测试逐项锁定。

### 3.2 FFI：复用既有 `compactionPlan`，不新增顶层导出

`compactionPlan` 绑定签名不变（`compactionPlan(requestJson: String): String?`）；新增三个
`op`（旧 op 语义/返回形状不变，未知 op 仍 `null`）：

| op | 请求额外字段 | 返回 | 用途 |
| --- | --- | --- | --- |
| `outputTarget` | `detail`: `"CONCISE"|"BALANCED"|"DETAILED"`, `maxTokens`: int | `{ "target": int }` | 摘要输出目标长度 |
| `detailLevels` | — | `{ "levels": [{name,targetDivisor,targetMaxChars}×3] }` | 查询三档数值（iOS/测试） |
| `candidateTokenTotal` | `rows`: `[{contentTokens, attachmentTokens}]` | `{ "total": int }` | 候选输入合计，每条 `contentTokens + 8 + attachmentTokens` |
| `cutIndexWithTokenCosts` | `rows`: `[{isUser, contentTokens, attachmentTokens}]`, `recentTokenBudget`, `keepRecentMessages?`, `forceLatestIntoSummary?` | `{ "cut": int }` | 与 `cutIndex` 同一算法，但成本由 Rust 按 `content + 8 + attachment` 计算 |

- `cutIndex` 原 op 保留原语义：行里给 `cost`，Rust 不做 `+8`；旧测试/旧调用不变。
- 未知 `detail`、缺失 `detail`/`maxTokens`、类型错误 → `None`。
- `detailLevels` 仅暴露数值；UI 的档位名/文案/instruction 仍由平台映射（`labelRes`/`instructionRes`）。

### 3.3 Kotlin 剩余职责

- `enum class CompactionDetailLevel(labelRes, instructionRes)`：只保留本地化资源 id 与档位名；
  **不再有** `targetDivisor`/`targetMaxChars` 字段或数值。
- `compactionOutputTarget(maxTokens, detail)`：构造 `{op:"outputTarget", detail: detail.name, maxTokens}`，
  读 `target`；`ChatViewModelPartsCompaction` 的唯一目标长度来源。
- `compactionCandidateTokenTotal(messages)`：收集每条的 `TokenEstimate.of(content)` 与
  `attachmentTokenSummary(...).tokens`，总和/`+8` 在 Rust；`ChatViewModelPartsCompaction` 的
  `estimatedUncompressedTokens` 使用它（原 `sumOf { ... + 8 }` 已删）。
- `compactionCutIndex(...)`：行改传 `contentTokens`/`attachmentTokens`，调用
  `cutIndexWithTokenCosts`（原 `+ 8L` 已删）；`hasCompactableHistory`/上下文统计仍共用同一函数。
- 摘要请求编排、`compactInBatches`、checkpoint、提示词/资源文案、`harnessBudget` host 判断、
  溢出恢复保留区策略仍在 Kotlin（见 §5）。

## 4. 验证

- `cargo test --offline -p chat-runtime --lib preset_reconcile` → **9 passed**（原 5 + 新增 4：
  目录 4/6、旧文案反算 6 指纹、缺省/显式空覆盖、JSON 缺省/null）。
- `cargo test --offline -p chat-runtime --lib compaction_plan` → **13 passed**（原 8 + 新增 5：
  三档表、三档全边界公式、非法输入/旧 op、`cutIndexWithTokenCosts` 对拍、`candidateTokenTotal`）。
- `cargo test --offline -p chat-core-ffi --lib -- --skip message_index` → **84 passed**（1 filtered）
  （含 `preset_catalog::tests::catalog_defaults_contract_matches_the_old_kotlin_tables`）；
  `cargo test --offline -p chat-core-ffi --tests` → **8 passed**。
- `cargo test --offline -p chat-runtime --lib` → **603 passed**（含其他并行代理本轮新增测试；
  `message_index` 属 context-stats-rust 在研模块，未纳入上述 FFI 跳过项之外的门禁）。
- `cargo test --offline --workspace -- --skip message_index` → **core 133 / FFI lib 84（1 filtered）/
  FFI 集成 8 / runtime 567（36 filtered，即 `message_index`）全 0 failed**。
- Kotlin：`PresetReconcileTest` 8→10 项、`ContextCompactionTest` +2 项（output target 全边界、
  candidate token total 旧公式对拍 + 切分回归）；lead 已重生成绑定并完成 Gradle/JVM/设备回归。
- P2-8 Kotlin 三个文件（Bridge/Shared/Test）用本地 stub + 真实 Kotlin 2.4.10 编译器做过独立
  `COMPILE_EXIT=0` 检查（仅语法/签名，不含 Android 资源与真实 FFI 运行）；P2-9 两文件未单独 stub 编译，
  由 lead 的 `compileDebugKotlin` 覆盖。

## 5. 待 lead / 残余

**待 lead**

1. 重新生成绑定：相对当前基线新增 `presetCatalogDefaults` + `PresetCatalogDefaults` /
   `PresetCatalogEntry` / `PresetRetiredFingerprints`；`compactionPlan` 导出签名不变（新 op 只是 JSON）。
2. `compileDebugKotlin` / `testDebugUnitTest`：定向 `PresetReconcileTest`、`ContextCompactionTest`、
   `CompactionCostTest`、`ChatViewModelPartsCompaction` 相关；全量 JVM。
3. TSV 重分类（建议）：
   - `ChatRepositoryShared.kt`：`RUST_WRAPPER`，模块 `chat_runtime::p13_content::preset_reconcile,
     chat_runtime::p13_content::repository_text_rules`，FFI `presetCatalogDefaults,
     presetReconcilePlan, presetReconcileFingerprint, repositoryDraftForStorage, repositoryTitleForStorage`；
   - `ContextCompaction.kt`：`RUST_WRAPPER`（P2-9 目标数值/公式已无 Kotlin 副本），模块/FFI 保留
     `compactionPlan` + `contextCompact*`；
   - `ChatViewModelPartsCompaction.kt`：目标公式已清，但仍有编排/下述残留，建议按 lead 判断标
     `RUST_WRAPPER`（附残留说明）或 `UI_STATE`，不要继续挂 P2-9 目标公式原因。
4. 审计文档 `docs/SHARED-RULES.md` / `docs/IOS-PORT-PLAN.md` / `docs/SHARED-RULE-OWNERSHIP.md`
   的“9 个默认指纹”改为 **6 个**；lead 已同步 `SHARED-RULES.md`/`ARCHITECTURE.md`/`IOS-PORT-PLAN.md`/归属清单。

**明确留待（不在本轮 P2-8/P2-9 证据范围）**

- `ChatViewModelPartsCompaction.kt` 的 `harnessBudget` 判断
  （`URI(baseUrl).host == api.deepseek.com` + 5 个模型 id 集合）与溢出恢复保留区
  `minOf(regularRecentBudget, (contextWindow / 4).coerceAtLeast(2_048))`、`keepRecentMessages = 2/6`
  仍属编排层共享判定，未迁；`+8` 与目标公式已迁完。
- `CompactionDetailLevel` 的提示词 instruction 文案（`prompt_compact_detail_*`）与 UI 档位名仍是资源/平台文案。
- 压缩批次/重试/超时、checkpoint、请求 DTO 等既有平台职责不变。
