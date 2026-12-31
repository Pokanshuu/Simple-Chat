package com.simplechat.app.ui.settings

import com.simplechat.core.settingsUniqueProfileName

/**
 * 新建 API 配置的默认名去重：`base` → `base 2` → `base 3` → …（只补第一个空位）。
 *
 * 配置名在持久化层（Rust `settings_profiles`）并不强制唯一；重名只在“点新建配置直达
 * 编辑页”这条路径上自动规避，让列表里一眼分得清哪份是刚建的。比较忽略首尾空白，
 * 数字后缀用半角空格分隔，中英文共用同一规则（如 `新配置 2` / `New profile 2`）。
 *
 * 纯函数，单测见 `SettingsProfileNamesTest`。
 */
internal fun resolveUniqueProfileName(base: String, existing: Collection<String>): String =
    settingsUniqueProfileName(base, existing.toList())
