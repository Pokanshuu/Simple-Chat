package com.simplechat.app.data

import com.simplechat.app.db.FavoriteEntity
import com.simplechat.app.ui.favorites.FavoritesViewResult
import com.simplechat.app.ui.favorites.favoritesView
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 收藏页排序（docs/47 §排序）。
 *
 * `sortFavorites` 已迁入 Rust `chat_ui::favorites_view`，经无状态 JNI
 * `NativeCore.favoritesView` 调用。这里保留原测试的全部 fixture 与断言，
 * 并同时锁定两件事：
 * - `visibleIds`：排序后的可见集合顺序（原 `sortFavorites(...).map { it.id }`）；
 * - 实际渲染顺序：按会话分组后各组条目的顺序（每个 fixture 收藏各自独立会话，
 *   所以组顺序就是可见顺序，组内顺序就是排序结果）。
 */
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

    /** 通过真实 JNI 调用 Rust `favorites_view` 派生（排序 + 按会话分组）。 */
    private fun derived(items: List<FavoriteEntity>, sort: FavoriteSort): FavoritesViewResult {
        assumeTrue(
            "NativeCore.enabled=false in this module; favorites view sort tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
        return favoritesView(
            favorites = items,
            searchResults = null,
            folders = emptyList(),
            memberships = emptyList(),
            folderFilter = null,
            groupMode = FavoriteGroupMode.CONVERSATION,
            sortMode = sort,
            unfiledTitle = "未分类",
        )
    }

    /** 排序后的可见 id 顺序。 */
    private fun sortedIds(items: List<FavoriteEntity>, sort: FavoriteSort): List<String> =
        derived(items, sort).visibleIds

    /** 页面实际渲染的条目顺序：按会话分组后的组顺序与组内顺序。 */
    private fun displayedIds(items: List<FavoriteEntity>, sort: FavoriteSort): List<String> =
        derived(items, sort).groups.flatMap { group -> group.items.map { it.id } }

    private fun assertOrder(expected: List<String>, items: List<FavoriteEntity>, sort: FavoriteSort) {
        assertEquals("visibleIds for $sort", expected, sortedIds(items, sort))
        assertEquals("displayed group/item order for $sort", expected, displayedIds(items, sort))
    }

    @Test
    fun `默认按收藏时间新在前`() {
        assertOrder(listOf("b", "a"), items, FavoriteSort.NEWEST)
    }

    @Test
    fun `按收藏时间旧在前`() {
        assertOrder(listOf("a", "b"), items, FavoriteSort.OLDEST)
    }

    @Test
    fun `按原消息时间新在前`() {
        assertOrder(listOf("b", "a"), items, FavoriteSort.MESSAGE_NEWEST)
    }

    @Test
    fun `按原消息时间旧在前`() {
        assertOrder(listOf("a", "b"), items, FavoriteSort.MESSAGE_OLDEST)
    }

    @Test
    fun `收藏时间相同用原消息时间兜底，顺序稳定可复现`() {
        val sameTime = listOf(
            favorite("x", favoritedAt = 500, messageAt = 900),
            favorite("y", favoritedAt = 500, messageAt = 300),
        )
        assertOrder(listOf("x", "y"), sameTime, FavoriteSort.NEWEST)
        assertOrder(listOf("y", "x"), sameTime, FavoriteSort.OLDEST)
    }

    @Test
    fun `两个时间都相同用 id 兜底，不会随数据库返回顺序抖动`() {
        val tied = listOf(
            favorite("b", favoritedAt = 1, messageAt = 1),
            favorite("a", favoritedAt = 1, messageAt = 1),
        )
        val first = sortedIds(tied, FavoriteSort.NEWEST)
        val second = sortedIds(tied.reversed(), FavoriteSort.NEWEST)
        assertEquals(first, second)
        assertEquals(listOf("b", "a"), first)
        // The rendered order is stable across input orders too.
        assertEquals(listOf("b", "a"), displayedIds(tied, FavoriteSort.NEWEST))
        assertEquals(listOf("b", "a"), displayedIds(tied.reversed(), FavoriteSort.NEWEST))
        // OLDEST flips the id tie-break direction.
        assertOrder(listOf("a", "b"), tied, FavoriteSort.OLDEST)
        assertOrder(listOf("a", "b"), tied.reversed(), FavoriteSort.OLDEST)
    }

    @Test
    fun `三个及以上的顺序完整`() {
        val c = favorite("c", favoritedAt = 300, messageAt = 500)
        assertOrder(listOf("c", "b", "a"), items + c, FavoriteSort.NEWEST)
        assertOrder(listOf("b", "a", "c"), items + c, FavoriteSort.MESSAGE_NEWEST)
    }

    @Test
    fun `设置项的 id 解析有兜底`() {
        assertEquals(FavoriteSort.NEWEST, FavoriteSort.fromId(null))
        assertEquals(FavoriteSort.NEWEST, FavoriteSort.fromId("garbage"))
        assertEquals(FavoriteSort.OLDEST, FavoriteSort.fromId("OLDEST"))
        assertEquals(FavoriteSort.MESSAGE_NEWEST, FavoriteSort.fromId("MESSAGE_NEWEST"))
    }
}
