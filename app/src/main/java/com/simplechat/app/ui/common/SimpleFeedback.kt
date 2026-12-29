package com.simplechat.app.ui.common

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/*
 * B5 收口：原过渡桥（旧 RippleSampler / nativeRippleSampler 与指向旧库的
 * typealias）已删除；按压反馈统一走 AppFeedback.kt 的本地 RippleSampler /
 * LocalRippleSampler / nativeAppRippleSampler。这里只保留本地调色板数据类。
 */

/**
 * 本地按钮/控件轮子共用的宿主调色板（字段与迁移前 Simple_UI 同值）。
 *
 * - [primary]：选中态 / 聚焦控件的品牌墨色。
 * - [onSurface]：默认内容墨色。
 * - [placeholder]：禁用墨色与未激活拇指填充。
 * - [outline]：默认空闲描边。
 * - [selectedContainer]：选中胶囊的静息容器底色。
 * - [divider]：禁用描边色；默认与 [outline] 同值。
 */
@Immutable
data class SimpleControlPalette(
    val primary: Color,
    val onSurface: Color,
    val placeholder: Color,
    val outline: Color,
    val selectedContainer: Color,
    val divider: Color = outline,
)
