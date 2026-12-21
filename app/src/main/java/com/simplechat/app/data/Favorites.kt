package com.simplechat.app.data

import com.simplechat.app.db.FavoriteEntity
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

/**
 * 排序收藏列表。
 *
 * 主键之后补了两级兜底（另一时间 + id）：批量导入 / 同一秒收藏时主时间会大量相等，
 * 没有兜底的话列表顺序取决于数据库返回顺序，重进页面可能就变了。
 *
 * 纯函数，有单测（`FavoriteSortTest`）。
 */
internal fun sortFavorites(items: List<FavoriteEntity>, sort: FavoriteSort): List<FavoriteEntity> {
    val comparator: Comparator<FavoriteEntity> = when (sort) {
        FavoriteSort.NEWEST -> compareByDescending<FavoriteEntity> { it.createdAt }
            .thenByDescending { it.messageCreatedAt }
            .thenByDescending { it.id }

        FavoriteSort.OLDEST -> compareBy<FavoriteEntity> { it.createdAt }
            .thenBy { it.messageCreatedAt }
            .thenBy { it.id }

        FavoriteSort.MESSAGE_NEWEST -> compareByDescending<FavoriteEntity> { it.messageCreatedAt }
            .thenByDescending { it.createdAt }
            .thenByDescending { it.id }

        FavoriteSort.MESSAGE_OLDEST -> compareBy<FavoriteEntity> { it.messageCreatedAt }
            .thenBy { it.createdAt }
            .thenBy { it.id }
    }
    return items.sortedWith(comparator)
}

object FavoriteFolders {
    const val DefaultId = "default"
    const val MaxFolders = 50
    const val MaxNameChars = 20

    /** 去空白后非空、不超过 20 字；返回 null 表示不合法。 */
    fun normalizeName(raw: String): String? =
        raw.trim().takeIf { it.isNotEmpty() && it.length <= MaxNameChars }
}

object FavoriteContent {
    const val PreviewChars = 280
    private val namesJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun preview(text: String): String = text
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(PreviewChars)

    /** 只保留图片附件，并清空 base64；path 由 Repository 先落盘。 */
    fun images(attachments: List<Attachment>): List<Attachment> =
        attachments.filter { it.isImage }.map { it.copy(data = "") }

    /** 非图片附件的文件名，用于告知用户「原本还带了个文件」。 */
    fun names(attachments: List<Attachment>): List<String> =
        attachments.filterNot { it.isImage }.map { it.name }

    fun encodeNames(names: List<String>): String? =
        if (names.isEmpty()) null else namesJson.encodeToString(names)

    fun decodeNames(raw: String?): List<String> =
        if (raw.isNullOrBlank()) emptyList()
        else runCatching { namesJson.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())

    fun coverJson(images: List<Attachment>): String? =
        images.firstOrNull()?.let { Attachments.encode(listOf(it)) }
}
