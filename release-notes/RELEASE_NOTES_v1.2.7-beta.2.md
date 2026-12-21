# SimpleChat v1.2.7-beta.2

预发布 · Android 构建号 76 · 2026 年 12 月 20 日

本版汇总 v1.2.7-beta.1 之后合入的功能、修复与界面改动。

## 新功能与体验改进

- 新增「禁止英文内部思考」设置；只约束思考过程，不锁定最终回复语言。（PR #23）
- 毛玻璃效果迁移到 Haze 2.2 实时模糊引擎，并更新 Compose 依赖。（PR #25）

## 修复

- 修复历史对话搜索长时间停在加载状态；优化高命中量查询，并正确处理 `%`、`_`、`!` 等搜索字符。（PR #22）
- 修复“删除当前版本和后续分支”的边界：删除选中节点下的整棵后代树，包含后续回复及其生成分支；选中节点的同级版本及其子树保留。
- 上下文接近模型窗口时显示提醒；估算超限后，压缩优先处理较早历史并缩短保留尾部。
- 已有摘要可以独立再次压缩；若新摘要没有变小，则保留旧摘要并提示无进展。

## 贡献者

- [@hongkai233](https://github.com/hongkai233)：历史搜索修复、禁止英文思考设置、Haze 2.2 迁移（PR #22、#23、#25）。
- [@Pokanshuu](https://github.com/Pokanshuu)：删除作用域与上下文压缩修复、回归验证及 beta2 发布打包。

## 下载

- [SimpleChat-1.2.7-beta.2-release.apk](https://github.com/Pokanshuu/Simple-Chat/releases/download/v1.2.7-beta.2/SimpleChat-1.2.7-beta.2-release.apk)（5,365,931 字节）
- SHA-256：`244a7ec73c6caf0752a253ace45653e2ef6ab10f2551d53228509b23eb36fd36`。
- [APK 校验文件](https://github.com/Pokanshuu/Simple-Chat/releases/download/v1.2.7-beta.2/SimpleChat-1.2.7-beta.2-release.apk.sha256)

全量 JVM 单测与 `assembleRelease` 通过；APK versionCode 为 76，签名验证通过。

[查看自 v1.2.7-beta.1 以来的提交](https://github.com/Pokanshuu/Simple-Chat/compare/v1.2.7-beta.1...v1.2.7-beta.2)
