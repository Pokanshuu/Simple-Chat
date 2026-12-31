package com.simplechat.app.ui.history

import androidx.annotation.MainThread
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.simplechat.app.R
import com.simplechat.app.data.ChatRepository
import com.simplechat.app.data.Res
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.db.ConversationSearchHit
import com.simplechat.app.ui.selection.SelectionController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 会话列表（侧拉抽屉）的状态与管理操作。
 *
 * 列表数据直接来自 Room 的 `Flow`，因此重命名 / 置顶 / 删除会自动反映到 UI，
 * 不需要手动刷新。
 */
data class SearchPage(
    val query: String = "",
    val hits: List<ConversationSearchHit> = emptyList(),
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    val failed: Boolean = false,
)

class HistoryViewModel(
    private val repository: ChatRepository,
    private val settingsStore: SettingsStore? = null,
) : ViewModel() {

    private var searchJob: Job? = null
    private var searchOptions: Pair<Boolean, Boolean>? = null

    /**
     * 搜索页生命周期（query / 分页 limit / isLoading / hasMore / failed /
     * generation）由纯 Kotlin 状态机 `HistorySearchState.kt`（[search]）持有。
     * Kotlin 只保留命中数据 [hitsFlow] 与数据库/设置副作用。
     */
    private val search = HistorySearchController()

    /**
     * 搜索命中数据（Room 负载）：仍然留在 Kotlin，通过 [searchPage] 与搜索
     * 状态快照组合发布。它不是 UI 状态机的一部分。
     */
    private val hitsFlow = MutableStateFlow<List<ConversationSearchHit>>(emptyList())

    /** 搜索框内容与结果一起发布，避免用新关键词渲染旧结果。 */
    val query: String get() = search.state.query

    /**
     * 抽屉列表：**全量**，不受搜索框影响。
     *
     * 搜索框只是个入口按钮（点了进搜索页），抽屉本身没有过滤态。
     */
    val conversations: StateFlow<List<ConversationEntity>> = repository.observeConversations()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * 搜索页结果：**标题或消息正文**命中，附命中的那条消息原文。
     *
     * 关键词为空时直接给空列表、不查库 —— 搜索页在空关键词下本来就只显示一句提示。
     *
     * 这是只读派生投影，不是第二份状态：`query` 与 `hasMore` / `isLoading` /
     * `failed` 来自搜索状态快照，`hits` 来自 Kotlin 数据流。`value` 同步由两者
     * 计算（`updateQuery` 返回后立即读 `.value` 就能看到新 query/loading 与清空
     * 后的 hits），`collect` 则是两者的 `combine`，Compose 与 `first { ... }`
     * 因此都能观察到变化。`SearchPage` 的公开字段与旧实现完全兼容。
     */
    val searchPage: StateFlow<SearchPage> = HistorySearchPageFlow(search.stateFlow, hitsFlow)

    init {
        viewModelScope.launch {
            (settingsStore?.flow?.map { it.searchInactiveBranches to it.searchReasoning } ?: flowOf(false to false))
                .distinctUntilChanged()
                .collect { options ->
                    searchOptions = options
                    // 选项变化（以及选项首次到达时已输入的非空 query）重新搜索当前
                    // query：旧代码调用 startSearch(query)，保留已展开的 limit、
                    // 清空当前页并重新 debounce。
                    if (search.state.query.isNotBlank()) restartSearch(keepHits = false)
                }
        }
    }

    @MainThread
    fun loadMoreSearchResults() {
        // 旧语义：正在加载或没有更多时忽略；否则 limit += 100 并保留当前 hits。
        val before = search.state
        if (before.isLoading || !before.hasMore) return
        val next = search.loadMore() ?: return
        if (next.generation == before.generation) return
        launchSearch(next, debounce = false, keepHits = true)
    }

    /**
     * 按状态机已经准备好的快照启动一次数据库搜索。状态转移（isLoading /
     * generation / limit）已经在 dispatch 时完成，这里只做副作用：取消旧
     * Job、debounce、读取选项、调用 repository、按 generation 提交结果。
     */
    private fun launchSearch(page: HistorySearchStateDto, debounce: Boolean, keepHits: Boolean) {
        searchJob?.cancel()
        searchJob = null
        val keyword = page.query.trim()
        if (keyword.isEmpty()) return
        val (includeInactive, includeReasoning) = searchOptions ?: return
        val limit = page.limit
        val generation = page.generation
        searchJob = viewModelScope.launch {
            if (debounce) delay(SearchDebounceMs)
            try {
                repository.searchConversations(keyword, limit + 1, includeInactive, includeReasoning).collect { rows ->
                    // A cancelled query may still finish its database read.
                    currentCoroutineContext().ensureActive()
                    search.commitResults(hitsFlow, generation, limit, rows)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                // 查询失败不能把页面永远留在「加载中」。
                android.util.Log.w("SimpleChat/Search", "conversation search failed", error)
                search.commitFailure(hitsFlow, generation, keepHits)
            }
        }
    }

    /**
     * 同一 query 重搜（选项变化 / 失败重试）：`restart` 保留 query 与
     * 已展开的 limit 并 bump generation；keepHits=false 时清空 hits 并重新
     * debounce，keepHits=true 时保留页面且不等待 debounce。
     */
    @MainThread
    private fun restartSearch(keepHits: Boolean) {
        val before = search.state
        if (before.query.isBlank()) return
        val next = search.restart(keepHits = keepHits) ?: return
        if (next.generation == before.generation) return
        searchJob?.cancel()
        searchJob = null
        if (!keepHits) hitsFlow.value = emptyList()
        launchSearch(next, debounce = !keepHits, keepHits = keepHits)
    }

    /**
     * 多选状态由纯 Kotlin 状态机 `SelectionState.kt`（见 [selection]）持有。
     * 两个 getter 读取 controller 的 Compose 快照：`RootScreen` 原先的
     * `selectionMode` / `selectedIds.toList()` / `.size` / `in` 用法保持不变，
     * 但状态只来自该状态机，Kotlin 侧不再有第二份 shadow state。
     */
    private val selection = SelectionController()

    /** 多选模式（兼容 RootScreen 读取；随状态快照变化重组）。 */
    val selectionMode: Boolean get() = selection.active

    /** 已选会话 id，保持选中顺序；类型为 `List<String>`，只读快照。 */
    val selectedIds: List<String> get() = selection.selectedIds

    @MainThread
    fun updateQuery(value: String) {
        val before = search.state
        // 旧语义：同一个 value 直接返回（不取消请求、不重置分页、不重试）。
        if (value == before.query) return
        val next = search.updateQuery(value) ?: return
        if (next.generation == before.generation) return
        searchJob?.cancel()
        searchJob = null
        // 新 query 绝不能再展示旧 query 的 hits（空白 query 也一样清空，
        // 且不查库）。状态快照已把 isLoading 设为 keyword 非空、limit 重置为
        // 100、hasMore/failed 清零并 bump generation。
        hitsFlow.value = emptyList()
        if (next.query.isBlank()) return
        launchSearch(next, debounce = true, keepHits = false)
    }

    // ── 多选 ──────────────────────────────────────────────

    fun enterSelection(initialId: String? = null) {
        selection.enter(SelectionController.OWNER_HISTORY, initialId)
    }

    fun toggleSelection(id: String) {
        selection.toggle(id)
    }

    fun exitSelection() {
        selection.exit()
    }

    // ── 单条操作 ──────────────────────────────────────────

    fun rename(id: String, title: String) {
        viewModelScope.launch { repository.renameConversation(id, title) }
    }

    fun togglePin(conversation: ConversationEntity) {
        viewModelScope.launch { repository.setPinned(conversation.id, !conversation.pinned) }
    }

    fun delete(id: String) {
        // 删除 = 移入回收站（15 天内可恢复）
        viewModelScope.launch { repository.trashConversations(listOf(id)) }
    }

    /**
     * 复制对话：把源会话连同全部未删除的消息/分支、压缩摘要与附件引用复制成
     * 一条独立的新会话（标题追加本地化「（副本）」）。新会话由 Room Flow 自动
     * 顶到 Today 首位，不需要手动刷新列表。
     *
     * 失败（源会话已不存在 / 已进回收站 / 写库异常）只留诊断日志，不崩溃，也不
     * 弹出会打断长按菜单的半成品会话。
     */
    fun duplicate(id: String) {
        viewModelScope.launch {
            repository.duplicateConversation(id)
                .onFailure { error ->
                    android.util.Log.w(
                        "SimpleChat/Duplicate",
                        "duplicate conversation failed (${error.javaClass.simpleName}): ${error.message}",
                    )
                }
        }
    }

    // ── 批量操作 ──────────────────────────────────────────

    fun pinSelected(pinned: Boolean) {
        val ids = selectedIds
        viewModelScope.launch {
            ids.forEach { repository.setPinned(it, pinned) }
            exitSelection()
        }
    }

    fun deleteSelected() {
        val ids = selectedIds
        viewModelScope.launch {
            repository.trashConversations(ids)
            exitSelection()
        }
    }

    /** 首次启动播种内置预设；用户删过的不再插回来（docs/47）。 */
    fun seedPresets() {
        viewModelScope.launch {
            val removed = settingsStore?.flow?.first()?.removedPresetIds.orEmpty()
            repository.reconcileBuiltInPresets(removedIds = removed)
        }
    }

    override fun onCleared() {
        // Release both state holders with the ViewModel. Coroutines that finish
        // after this still call into the closed controllers; a closed
        // controller rejects the event and keeps its last snapshot, so nothing
        // crashes and no late database answer can resurrect the search page.
        search.close()
        selection.close()
        super.onCleared()
    }

    companion object {
        // The page size (100, +100 per load-more) lives in Kotlin
        // (`HISTORY_SEARCH_PAGE_SIZE` in `HistorySearchState.kt`); only the UI
        // debounce stays here.
        private const val SearchDebounceMs = 180L

        fun factory(repository: ChatRepository, settingsStore: SettingsStore): ViewModelProvider.Factory = viewModelFactory {
            initializer { HistoryViewModel(repository, settingsStore) }
        }
    }
}

/**
 * 把当前 generation 的数据结果提交回搜索状态机，再发布 Kotlin 的 hits 负载。
 *
 * 与 [HistoryViewModel] 的数据库回调共用（不是测试专用副本），因此
 * `HistorySearchControllerTest` 可以直接覆盖「过期
 * generation 的结果不得触碰当前 hits」的提交协议，而不需要 Android/ViewModel
 * 运行环境。
 */
internal fun HistorySearchController.commitResults(
    hits: MutableStateFlow<List<ConversationSearchHit>>,
    generation: Long,
    limit: Int,
    rows: List<ConversationSearchHit>,
) {
    val next = results(generation, received = rows.size) ?: return
    // 过期 generation：状态机忽略后返回的是当前快照（generation 不同），
    // 旧请求的 hits 也不能碰当前页面。
    if (next.generation != generation) return
    // repository 查的是 limit + 1 行，多出的一行只用来决定 hasMore；
    // 页面只展示前 limit 行。loadMore 以更大的 limit 重新查询并整体替换，
    // 旧实现同样不追加，因此已加载的命中不会重复出现。
    hits.value = rows.take(limit)
}

/**
 * 把当前 generation 的失败提交回搜索状态机；keepHits 时保留已有命中。
 *
 * 只有「加载更多」失败且屏幕上有旧命中时才保留它们（hasMore 也保留，用户可
 * 再次点加载更多重试）；其余失败是普通 failed 页。与 [HistoryViewModel] 共用，
 * 测试可直接调用。
 */
internal fun HistorySearchController.commitFailure(
    hits: MutableStateFlow<List<ConversationSearchHit>>,
    generation: Long,
    keepHits: Boolean,
) {
    val retainsHits = keepHits && hits.value.isNotEmpty()
    val next = failed(generation, keepHits = retainsHits) ?: return
    if (next.generation != generation) return
    if (!retainsHits) hits.value = emptyList()
}

/**
 * 搜索页的只读 `StateFlow` 投影：搜索状态机拥有 query / limit / isLoading /
 * hasMore / failed，Kotlin 拥有 hits 负载。它自身不存储任何状态，所有读取与
 * 发射都由这两个来源派生。
 *
 * `value` 同步计算：在 `updateQuery` / `loadMoreSearchResults` 返回后立即读
 * `searchPage.value`（设备回归就是这样断言 `isLoading` 与 `hits.isEmpty()` 的）
 * 能直接看到最新状态快照和最新 hits，不依赖收集协程何时被调度。`collect`
 * 就是两个 `StateFlow` 的 `combine`，所以 `first { ... }`、
 * `collectAsStateWithLifecycle` 等收集者能观察到每一次变化。
 */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
internal class HistorySearchPageFlow(
    private val search: StateFlow<HistorySearchStateDto>,
    private val hits: StateFlow<List<ConversationSearchHit>>,
) : StateFlow<SearchPage> {
    override val value: SearchPage
        get() {
            val state = search.value
            return SearchPage(
                query = state.query,
                hits = hits.value,
                hasMore = state.hasMore,
                isLoading = state.isLoading,
                failed = state.failed,
            )
        }

    override val replayCache: List<SearchPage> get() = listOf(value)

    override suspend fun collect(collector: FlowCollector<SearchPage>): Nothing {
        combine(search, hits) { state, pageHits ->
            SearchPage(
                query = state.query,
                hits = pageHits,
                hasMore = state.hasMore,
                isLoading = state.isLoading,
                failed = state.failed,
            )
        }.distinctUntilChanged().collect(collector)
        // Both sources are StateFlows and never complete; this only satisfies
        // SharedFlow.collect's `Nothing` return type.
        awaitCancellation()
    }
}

/** 列表分组：置顶 / 今天 / 昨天 / 7 天内 / 更早。文案随界面语言取（`group_*`）。 */
enum class HistoryGroup(@StringRes private val labelRes: Int) {
    PINNED(R.string.group_pinned),
    TODAY(R.string.group_today),
    YESTERDAY(R.string.group_yesterday),
    LAST_7_DAYS(R.string.group_week),
    EARLIER(R.string.group_older),
    ;

    val label: String get() = Res.get(labelRes)
}
