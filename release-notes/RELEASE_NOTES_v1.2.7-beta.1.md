# SimpleChat v1.2.7-beta.1

预发布 · Android 构建号 75 · 2026 年 12 月 5 日

## 自动压缩

- 「对话行为」新增自动压缩阈值页：25% 经济、50% 平衡，右端默认档按保留 32k 反推阈值。
- 百分比是触发阈值；阈值越低，保留区越大，上下文圆环越早变色，自动压缩也会更早触发。

## 消息删除与恢复

- 单条消息删除改为三个明确选项：删除当前版本并保留分支、删除所有版本、删除当前版本和后续分支。
- 三种方式都只打回收站标记，不重写父链；回收站按一次删除操作整体恢复或彻底删除。
- 删除后续分支后不再残留尾部的空白“消息已删除”节点。

## 收藏与缓存

- 对话搜索结果和对话大纲新增收藏星标；大纲中的 AI 收藏会标到对应提问上。
- 复核并保留跨零点缓存修复：日期与提醒只在请求尾部，头部在跨天和关闭时间感知后逐字节稳定。

## 中文思维链预设

根据 DeepSeek 官方 Thinking Mode 文档新增三个内置预设：

- 第一人称内心活动
- 用户意图分析
- 结构化思维链

思考开关与强度继续使用现有档位；预设用于约束中文思考阶段的结构，不伪造或替代服务端
返回的 `reasoning_content`。

## 下载

- [SimpleChat-1.2.7-beta.1-release.apk](https://github.com/Pokanshuu/Simple-Chat/releases/download/v1.2.7-beta.1/SimpleChat-1.2.7-beta.1-release.apk)（5,283,265 字节）
- SHA-256 `bae37431c855936fc9c8b408e292d41744bd01388fd5a6f7a71eab28c6036c72`。
  [下载校验文件](https://github.com/Pokanshuu/Simple-Chat/releases/download/v1.2.7-beta.1/SimpleChat-1.2.7-beta.1-release.apk.sha256)。

构建验收结果见 [交付记录](../docs/52-v1.2.7-beta.1自动压缩删除与思维链-2026-12-05.md)。

[查看自 v1.2.6 以来的完整提交](https://github.com/Pokanshuu/Simple-Chat/compare/v1.2.6...v1.2.7-beta.1)

