package com.simplechat.app.ui.common

/**
 * 是否值得在系统 Photo Picker 之外尝试厂商相册。
 *
 * 判定依据是 AndroidX 原契约实际生成的 intent：只有它会退回文件管理器
 * （`ACTION_OPEN_DOCUMENT`）且本次只选图片时才介入。系统框架 Photo Picker、GMS Photo Picker、
 * AndroidX 的 OEM fallback Photo Picker 都有各自的 action，不会被误替换；视频/混合类型也原样保留。
 *
 * 字符串与 [android.content.Intent.ACTION_OPEN_DOCUMENT] 相同；单独放这里便于纯 JVM 回归测试。
 */
internal fun shouldTryVendorGallery(originalAction: String?, imageOnly: Boolean): Boolean =
    imageOnly && originalAction == "android.intent.action.OPEN_DOCUMENT"

/**
 * 厂商相册可能忽略多选上限；调用方显式给了上限时，只在解析后取前 [maxItems] 个。
 * [maxItems] 为 null 表示沿用 AndroidX 的默认策略（旧系统 SAF 回退不设上限），不在这里截断。
 */
internal fun <T> limitPickedMedia(picked: List<T>, maxItems: Int?): List<T> =
    if (maxItems == null) picked else picked.take(maxItems)
