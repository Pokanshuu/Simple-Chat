package com.simplechat.app.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver

/** 顶层页面路由；depth 用于转场方向。 */
internal enum class Route(val depth: Int) {
    CHAT(0), FAVORITES(1), SETTINGS(1), IMAGE_SETTINGS(1), API_SETTINGS(1),
}

/** 抽屉内搜索是 Closed / Browsing / Selected 的显式阶段，不存在“打开结果中又是普通搜索”的并列 flag。 */
@Immutable
internal sealed interface RootSearchState {
    val docked: Boolean get() = false
    data object Closed : RootSearchState
    data class Browsing(override val docked: Boolean) : RootSearchState
    data class Selected(
        val resultKey: String,
        override val docked: Boolean,
        val opening: Boolean,
    ) : RootSearchState
}

@Immutable
internal data class RootNavState(
    val route: Route = Route.CHAT,
    val search: RootSearchState = RootSearchState.Closed,
    val wideSidebarVisible: Boolean = true,
) {
    val searchActive: Boolean get() = search !is RootSearchState.Closed
    val searchDocked: Boolean get() = search.docked
    val selectedSearchResultKey: String? get() = (search as? RootSearchState.Selected)?.resultKey
    val openingSearchResult: Boolean get() = (search as? RootSearchState.Selected)?.opening == true
    val readingSearchResult: Boolean get() = search is RootSearchState.Selected

    fun withRoute(newRoute: Route): RootNavState = copy(route = newRoute)

    fun withSidebarVisible(visible: Boolean): RootNavState = copy(wideSidebarVisible = visible)

    fun toggleWideSidebar(): RootNavState = copy(wideSidebarVisible = !wideSidebarVisible)

    fun enterSearch(docked: Boolean): RootNavState = copy(search = RootSearchState.Browsing(docked))

    /** 改搜索词即清掉旧结果选中；reading 自动退化为普通 Browsing。 */
    fun onSearchQueryChanged(): RootNavState =
        if (search is RootSearchState.Selected) copy(search = RootSearchState.Browsing(search.docked)) else this

    /** 返回 null 表示已有“打开结果”在途，重复点击被忽略。 */
    fun beginOpenSearchResult(key: String): RootNavState? = when (val current = search) {
        RootSearchState.Closed -> null
        is RootSearchState.Browsing -> copy(search = RootSearchState.Selected(key, current.docked, opening = true))
        is RootSearchState.Selected -> if (current.opening) null else {
            copy(search = current.copy(resultKey = key, opening = true))
        }
    }

    /** 只有同一个选中结果还在打开中才能结束 opening；旧的迟到 finally 不会清掉新的打开。 */
    fun finishOpenSearchResult(key: String): RootNavState {
        val current = search as? RootSearchState.Selected ?: return this
        if (current.resultKey != key || !current.opening) return this
        return copy(search = current.copy(opening = false))
    }

    /** 退出搜索；若搜索是从常驻侧栏进入的，恢复侧栏可见。 */
    fun exitSearch(): RootNavState {
        val current = search
        if (current is RootSearchState.Closed) return this
        return copy(
            search = RootSearchState.Closed,
            wideSidebarVisible = wideSidebarVisible || current.docked,
        )
    }
}

/** 进程/配置重建后也恢复成一个自洽快照，而不是各 flag 各存各的。 */
internal val RootNavStateSaver: Saver<RootNavState, Any> = listSaver(
    save = { state ->
        val search = state.search
        listOf(
            state.route.name,
            when (search) {
                RootSearchState.Closed -> 0
                is RootSearchState.Browsing -> 1
                is RootSearchState.Selected -> 2
            },
            search.docked,
            (search as? RootSearchState.Selected)?.resultKey.orEmpty(),
            state.wideSidebarVisible,
        )
    },
    restore = { values ->
        val route = runCatching { Route.valueOf(values[0] as String) }.getOrDefault(Route.CHAT)
        val docked = values[2] as Boolean
        val search = when (values[1] as Int) {
            1 -> RootSearchState.Browsing(docked)
            // 进程重建后不可能有旧的打开协程在跑：恢复为已选中的阅读态，而不是卡在 opening。
            2 -> RootSearchState.Selected(values[3] as String, docked, opening = false)
            else -> RootSearchState.Closed
        }
        RootNavState(route, search, values[4] as Boolean)
    },
)
