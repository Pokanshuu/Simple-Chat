package com.simplechat.app.data

import com.simplechat.core.favoriteDecodeNames
import com.simplechat.core.favoriteEncodeNames
import com.simplechat.core.favoriteNormalizeName
import com.simplechat.core.favoritePreview
import kotlinx.serialization.json.Json

/** 收藏页的分组方式：按原会话，或按收藏夹。 */
enum class FavoriteGroupMode(val id: String) {
    CONVERSATION("CONVERSATION"),
    FOLDER("FOLDER"),
    ;

    companion object {
        fun fromId(raw: String?): FavoriteGroupMode =
            entries.firstOrNull { it.id == raw } ?: CONVERSATION
    }
}

/**
 * 收藏页排序方式（docs/47）。
 *
 * 分两组：按**收藏时间**（favorites.createdAt）或按**原消息时间**
 * （favorite.messageCreatedAt，行首显示的日期就是它）。
 *
 * 排序本身（主键 + 另一时间 + id 三级兜底）由纯 Kotlin
 * `ui/favorites/FavoritesViewMachine` 完成；这里只保留设置项/UI 用的枚举与
 * wire id（`ui/favorites/FavoriteSortTest` 在纯 JVM 上锁定顺序）。
 */
enum class FavoriteSort(val id: String) {
    /** 最新收藏的在前（旧的默认行为）。 */
    NEWEST("NEWEST"),

    /** 最早收藏的在前。 */
    OLDEST("OLDEST"),

    /** 按原消息发送时间，新在前。 */
    MESSAGE_NEWEST("MESSAGE_NEWEST"),

    /** 按原消息发送时间，旧在前。 */
    MESSAGE_OLDEST("MESSAGE_OLDEST"),
    ;

    companion object {
        fun fromId(raw: String?): FavoriteSort = entries.firstOrNull { it.id == raw } ?: NEWEST
    }
}

object FavoriteFolders {
    const val DefaultId = "default"
    const val MaxFolders = 50
    const val MaxNameChars = 20

    /** 去空白后非空、不超过 20 字；返回 null 表示不合法。 */
    fun normalizeName(raw: String): String? = favoriteNormalizeName(raw)
}

object FavoriteContent {
    const val PreviewChars = 280
    private val namesJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun preview(text: String): String = favoritePreview(text)

    /** 只保留图片附件，并清空 base64；path 由 Repository 先落盘。 */
    fun images(attachments: List<Attachment>): List<Attachment> =
        attachments.filter { it.isImage }.map { it.copy(data = "") }

    /** 非图片附件的文件名，用于告知用户「原本还带了个文件」。 */
    fun names(attachments: List<Attachment>): List<String> =
        attachments.filterNot { it.isImage }.map { it.name }

    fun encodeNames(names: List<String>): String? =
        if (names.isEmpty()) null else favoriteEncodeNames(namesJson.encodeToString(names))

    fun decodeNames(raw: String?): List<String> =
        if (raw.isNullOrBlank()) emptyList()
        else runCatching { namesJson.decodeFromString<List<String>>(favoriteDecodeNames(raw)) }
            .getOrDefault(emptyList())

    fun coverJson(images: List<Attachment>): String? =
        images.firstOrNull()?.let { Attachments.encode(listOf(it)) }
}
