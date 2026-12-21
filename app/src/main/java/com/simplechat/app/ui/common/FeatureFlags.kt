package com.simplechat.app.ui.common

/** 朗读（系统 TTS 或 DeepSeek 官方音色）。 */
const val ReadAloudEnabled = true

/**
 * 云同步（WebDAV，docs/40）。
 *
 * MVP 还没达到可发布标准：没有后台自动同步、不同步收藏 / 设置 / 壁纸、
 * 没有「删除云端数据」，也还没做真实双机联调（见 docs/45 §4）。
 * beta 系列先把入口藏起来，代码与协议层全部保留 ——
 * 下一个大版本打磨完成后把这里翻回 `true`，入口即恢复。
 */
const val CloudSyncEnabled = false
