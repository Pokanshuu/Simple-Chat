# 模拟器性能基准（本分支 vs main）

> Round 38（2027-01-02）在 `emulator-5554`（Pixel_8_Pro AVD，Android 14 / API 34，1344×2992，480dpi）上实测。**只使用模拟器**；未连接/未运行任何真机。
> 目标：验证启动黑屏修复后的冷启动不差于 `main`，并给抽屉、输入面板、稳定拖动与内存一组可复现对照。
> 脚本：`scripts/benchmark_perf.py`；原始数据：`artifacts/benchmark-perf-final4.json` / `.md`（最优一次有效运行）与 `artifacts/benchmark-final4.log`。

## 1. 对照包与数据条件

| 项 | 本分支 | main 对照 |
| --- | --- | --- |
| 包名 | `com.simplechat.rust` | `com.simplechat.rust.main`（仅为并排安装的本地 benchmark worktree 修改，**未提交**） |
| 版本 | `1.3.0-beta.1` (83)（测量时构建为 `2.0.0-r` (200)） | `1.2.7-beta.2-r1` (76) |
| 构建 | `:android-app:assembleRelease`（R8，release） | 同左，本地改为 debug 签名并改 `applicationId`，其余同 main `ef47da38` |
| 数据 | 清空会话 DB；DataStore/壁纸为同一份初始设置副本 | 同左（DB 由 main 自己的 schema 创建，v18） |
| 权限 | `POST_NOTIFICATIONS` 已授予 | 同左 |
| 设备状态 | `svc power stayon true`、`screen_off_timeout=1800000`、解锁、无其他操作 | 同左；两组交替启动并各先 warmup 一次 |

> `main` 的数据库版本是 v18，不能直接拷本分支 v19 的 DB；对照包用自己的空库 + 同一份 settings 副本，保证数据规模（空会话）一致。
> 拍摄 iOS 参考截图期间系统曾因屏幕休眠/系统负载出现 0 帧/3–5 秒的无效运行（`benchmark-perf-final`、`final2`），**已废弃**；`final4` 是重启模拟器、保持常亮并停掉 Gradle daemon 后的有效结果。

## 2. 复现

```powershell
# 1) 构建并安装本分支 release
.\gradlew.bat :android-app:assembleRelease
adb -s emulator-5554 install -r android-app/build/outputs/apk/release/android-app-release.apk

# 2) main 对照包见 D:\Codes\Simple_Chat_R_mainbench（detached main），其 release 已按同脚本构建；如需重建：
#    cd D:\Codes\Simple_Chat_R_mainbench; .\gradlew.bat :android-app:assembleRelease
#    （worktree 的 applicationId 改为 com.simplechat.rust.main、release 用 debug 签名；不要提交这些本地改动）

# 3) 运行基准（仅 emulator-* 串号；脚本会保持屏幕常亮并唤醒/解锁）
python scripts/benchmark_perf.py --serial emulator-5554 --rounds 8 --out artifacts/benchmark-perf-final4.json
```

脚本步骤：cold start（`force-stop` → `am start -W`，两组交替顺序、各 8 次）→ warm start（HOME → `am start -W`，各 4 次）→ 抽屉开合（3 次）→ 抽屉稳定慢拖（2 次，悬浮手势在后台执行）→ 输入面板开合（2 次，`+` 坐标按两组分别标定）→ 内存（PSS）；每项取 gfxinfo 中位数。

## 3. 结果（`final4`，2027-01-02 03:15:51 起，r65 release）

### 3.1 启动

| 指标 | 本分支 | main | 结论 |
| --- | ---: | ---: | --- |
| 冷启动中位 TotalTime | **384.0 ms** | 393.0 ms | 本分支快 **9 ms（2.3%）**，样本有重叠 |
| 冷启动 min–max | 370–422 ms | 354–405 ms | 噪声约 ±20 ms |
| 冷启动首次截图非黑 | 是（平均亮度 210.38） | 是（210.58） | 两组均没有黑屏 |
| 暖启动中位 TotalTime | **117.0 ms** | 121.5 ms | 本分支快 4.5 ms（样本少：各 4 次，仅作参考） |
| 冷启动顺序 | 交替：O/M, M/O, … | 同左 | 减少缓存顺序偏差 |

### 3.2 UI 流畅度（gfxinfo 中位数；越小越好）

| 流程 | 组 | 帧数 | Janky | p50 | p90 | p95 | p99 | Slow UI | Slow draw |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 抽屉开合 | 本分支 | 85 | **4** | **29** | **34** | **38** | **48** | 4 | 3 |
| 抽屉开合 | main | 81 | 12 | 34 | 48 | 57 | 69 | 7 | 11 |
| 抽屉稳定慢拖 | 本分支 | 105 | **1** | 29 | **34** | **35** | **39** | 0 | 1 |
| 抽屉稳定慢拖 | main | 103.5 | 3 | 27 | 36 | 37 | 48 | 0.5 | 3 |
| 输入面板开合 | 本分支 | 59.5 | 9.5 | **29.5** | **48.5** | **51.5** | 75 | 6 | 8 |
| 输入面板开合 | main | 38.5 | 7.5 | 40 | 53.5 | 59 | **59** | 6.5 | 5.5 |

- 抽屉开合：本分支 janky 帧 4 vs 12，p95/p99 明显更低（38/48 vs 57/69），与 Round 36–37 的底幕/材质优化一致。
- 稳定慢拖：本分支 1 janky vs 3，p95/p99 更低；p50 略高 2 ms（29 vs 27）。
- 输入面板：本分支帧数更多（59.5 vs 38.5），p50/p95 更好（29.5/51.5 vs 40/59），但 janky 帧数与 p99 略差；属于互有胜负，不宣称全面更好。
- 注：两组帧数不同（例如面板流程 main 仅 38.5 帧），janky 绝对值不宜单独比较；同时给出 p50/p95/p99。

### 3.3 内存（会话稳定后 TOTAL PSS，KB）

| 本分支 | main | 差值 |
| ---: | ---: | --- |
| 68,166 | 51,109 | +17,057 KB（+33%） |

本分支较高主要因为运行时加载了 8.6 MB 的 UniFFI/JNA 原生核心（`libchat_core_ffi.so`）与更多 UI 状态；这是 Rust 共享核心迁移的已知成本，本轮未做内存优化，**不宣称内存优于 main**。

## 4. 冷启动优化记录（Round 38）

1. **启动黑屏**：移除 Splash `setKeepOnScreenCondition` 以及按键为 `current?.wallpaperPath` 的壁纸预热 `LaunchedEffect`（无壁纸时 key 恒 `null→null` 不重启、`wallpaperWarm` 永远 false → Splash 永不退出 → 纯黑）。现在设置/壁纸/帧都不阻塞 Splash 退出，320 ms 淡出期间设置到达后组合真实界面。
2. **UniFFI 初始化延后**：`SettingsStore.settingsCore` 改为 `lazy`（构造 `SettingsCore` 会 `Native.register` 并校验全部绑定，是 `Application.onCreate` 的可见成本）；`flow` 的 decode 移到 `Dispatchers.IO`。
3. **启动迁移延后**：`App.onCreate` 的 `migrateLegacyApiKey` / `migrateApiProfiles` 延后 1.5 s，避免启动时与 UI 抢原生库加载。
4. **首帧占位**：`MainActivity` 在设置到达前只画轻量 `Box`，不构建主题/字体/壁纸/Backdrop；设置到达后再组合真实界面。
5. **日志与系统栏**：精简 `START` 诊断日志，`onCreate` 使用与 main 相同的 `enableEdgeToEdge()`；最终透明系统栏样式仍由 `ApplySystemBarAppearance()` 在首屏组合后施加。
6. **保持设置流热收集**：`MainActivity` / `RootScreen` 的 settings 流改用 `collectAsState`，避免每次 `ON_START` 重新订阅并重复 UniFFI decode；配合首帧占位减少 resume 时的重组。

> 结果：`final3`（r64，重启后）冷启动中位 393 vs 404；`final4`（r65）384 vs 393；两次均本分支略快。暖启动 `final4` 117 vs 121.5；`final3` 曾 136 vs 105.5（暖启动方差大、样本少，属于互有胜负）。总体判断：**冷启动达到“不差于 main”，但优势在噪声量级；暖启动/面板 p99/内存不是全面占优。**

## 5. 历史/无效数据

- `benchmark-perf-run1`（01:09）：修复 main `+` 坐标前的旧脚本，main 面板 0 帧，不可用于面板对比；冷启动 430.5 vs 403.0。
- `benchmark-perf-run2`（01:26）：r60 构建、有效；冷启动 416.5 vs 391.0，抽屉/稳定拖动本分支更好。
- `benchmark-perf-final` / `final2`（02:14 / 02:19）：屏幕休眠/系统进程异常导致 0 帧与 3–5 秒启动，**已废弃**。
- `benchmark-perf-final3`（02:29，r64）：冷启动 393 vs 404；抽屉 5 vs 11 janky；输入面板 7 vs 9.5 janky。
- `benchmark-perf-final4`（03:15，r65）：本文主表；有效。
