package com.simplechat.app.data

import com.simplechat.app.db.FavoriteEntity
import org.junit.Assert.assertEquals
import org.junit.Test

/** 收藏页排序（docs/47 §排序）。 */
class FavoriteSortTest {

    private fun favorite(
        id: String,
        favoritedAt: Long,
        messageAt: Long,
    ) = FavoriteEntity(
        id = id,
        messageId = "m-$id",
        conversationId = "c-$id",
        conversationTitle = "会话 $id",
        role = "user",
        content = "内容 $id",
        preview = "内容 $id",
        messageCreatedAt = messageAt,
        createdAt = favoritedAt,
    )

    // a：先收藏、消息旧；b：后收藏、消息新
    private val a = favorite("a", favoritedAt = 100, messageAt = 1_000)
    private val b = favorite("b", favoritedAt = 200, messageAt = 2_000)
    private val items = listOf(a, b)

    @Test
    fun `默认按收藏时间新在前`() {
        assertEquals(listOf(b, a), sortFavorites(items, FavoriteSort.NEWEST))
    }

    @Test
    fun `按收藏时间旧在前`() {
        assertEquals(listOf(a, b), sortFavorites(items, FavoriteSort.OLDEST))
    }

    @Test
    fun `按原消息时间新在前`() {
        assertEquals(listOf(b, a), sortFavorites(items, FavoriteSort.MESSAGE_NEWEST))
    }

    @Test
    fun `按原消息时间旧在前`() {
        assertEquals(listOf(a, b), sortFavorites(items, FavoriteSort.MESSAGE_OLDEST))
    }

    @Test
    fun `收藏时间相同用原消息时间兜底，顺序稳定可复现`() {
        val sameTime = listOf(
            favorite("x", favoritedAt = 500, messageAt = 900),
            favorite("y", favoritedAt = 500, messageAt = 300),
        )
        assertEquals(
            listOf("x", "y"),
            sortFavorites(sameTime, FavoriteSort.NEWEST).map { it.id },
        )
        assertEquals(
            listOf("y", "x"),
            sortFavorites(sameTime, FavoriteSort.OLDEST).map { it.id },
        )
    }

    @Test
    fun `两个时间都相同用 id 兜底，不会随数据库返回顺序抖动`() {
        val tied = listOf(
            favorite("b", favoritedAt = 1, messageAt = 1),
            favorite("a", favoritedAt = 1, messageAt = 1),
        )
        val first = sortFavorites(tied, FavoriteSort.NEWEST).map { it.id }
        val second = sortFavorites(tied.reversed(), FavoriteSort.NEWEST).map { it.id }
        assertEquals(first, second)
    }

    @Test
    fun `三个及以上的顺序完整`() {
        val c = favorite("c", favoritedAt = 300, messageAt = 500)
        assertEquals(
            listOf("c", "b", "a"),
            sortFavorites(items + c, FavoriteSort.NEWEST).map { it.id },
        )
        assertEquals(
            listOf("b", "a", "c"),
            sortFavorites(items + c, FavoriteSort.MESSAGE_NEWEST).map { it.id },
        )
    }

    @Test
    fun `设置项的 id 解析有兜底`() {
        assertEquals(FavoriteSort.NEWEST, FavoriteSort.fromId(null))
        assertEquals(FavoriteSort.NEWEST, FavoriteSort.fromId("garbage"))
        assertEquals(FavoriteSort.OLDEST, FavoriteSort.fromId("OLDEST"))
        assertEquals(FavoriteSort.MESSAGE_NEWEST, FavoriteSort.fromId("MESSAGE_NEWEST"))
    }
}
