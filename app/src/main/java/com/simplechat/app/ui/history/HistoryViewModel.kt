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
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    private var searchLimit = SearchPageSize
    private var searchJob: Job? = null
    private var searchOptions: Pair<Boolean, Boolean>? = null

    /** 搜索框内容与结果一起发布，避免用新关键词渲染旧结果。 */
    val query: String get() = searchPage.value.query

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
     */
    private val _searchPage = MutableStateFlow(SearchPage())
    val searchPage: StateFlow<SearchPage> = _searchPage.asStateFlow()

    init {
        viewModelScope.launch {
            (settingsStore?.flow?.map { it.searchInactiveBranches to it.searchReasoning } ?: flowOf(false to false))
                .distinctUntilChanged()
                .collect { options ->
                    searchOptions = options
                    if (query.isNotBlank()) startSearch(query)
                }
        }
    }

    @MainThread
    fun loadMoreSearchResults() {
        val page = _searchPage.value
        if (page.isLoading || !page.hasMore) return
        searchLimit += SearchPageSize
        startSearch(page.query, keepHits = true)
    }

    private fun startSearch(value: String, keepHits: Boolean = false) {
        searchJob?.cancel()
        searchJob = null
        val keyword = value.trim()
        _searchPage.value = when {
            keyword.isEmpty() -> SearchPage(query = value)
            keepHits -> _searchPage.value.copy(isLoading = true)
            else -> SearchPage(query = value, isLoading = true)
        }
        if (keyword.isEmpty()) return
        val (includeInactive, includeReasoning) = searchOptions ?: return
        val limit = searchLimit
        searchJob = viewModelScope.launch {
            if (!keepHits) delay(SearchDebounceMs)
            try {
                repository.searchConversations(keyword, limit + 1, includeInactive, includeReasoning).collect { hits ->
                    // A cancelled query may still finish its database read.
                    currentCoroutineContext().ensureActive()
                    _searchPage.value = SearchPage(
                        query = value,
                        hits = hits.take(limit),
                        hasMore = hits.size > limit,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                // 查询失败不能把页面永远留在「加载中」。
                android.util.Log.w("SimpleChat/Search", "conversation search failed", error)
                val current = _searchPage.value
                _searchPage.value = if (keepHits && current.hits.isNotEmpty()) {
                    current.copy(isLoading = false, failed = true)
                } else {
                    SearchPage(query = value, failed = true)
                }
            }
        }
    }

    /**
     * 多选状态由 Rust `chat_ui::selection::SelectionState` 持有（见 [selection]）。
     * 两个 getter 读取 controller 的 Compose 快照：`RootScreen` 原先的
     * `selectionMode` / `selectedIds.toList()` / `.size` / `in` 用法保持不变，
     * 但状态只来自 Rust，Kotlin 侧不再有第二份 shadow state。
     */
    private val selection = SelectionController()

    /** 多选模式（兼容 RootScreen 读取；随 Rust 快照变化重组）。 */
    val selectionMode: Boolean get() = selection.active

    /** 已选会话 id，保持选中顺序；类型为 `List<String>`，只读快照。 */
    val selectedIds: List<String> get() = selection.selectedIds

    @MainThread
    fun updateQuery(value: String) {
        if (value == query) return
        searchLimit = SearchPageSize
        startSearch(value)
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
        // Release the Rust selection handle with the ViewModel. Coroutines that
        // finish after this still call exitSelection(); a closed controller
        // rejects the event and keeps its last snapshot, so nothing crashes.
        selection.close()
        super.onCleared()
    }

    companion object {
        private const val SearchPageSize = 100
        private const val SearchDebounceMs = 180L

        fun factory(repository: ChatRepository, settingsStore: SettingsStore): ViewModelProvider.Factory = viewModelFactory {
            initializer { HistoryViewModel(repository, settingsStore) }
        }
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

fun groupOf(conversation: ConversationEntity, now: Long): HistoryGroup {
    if (conversation.pinned) return HistoryGroup.PINNED
    val day = 24 * 60 * 60 * 1000L
    val delta = now - conversation.updatedAt
    return when {
        delta < day -> HistoryGroup.TODAY
        delta < 2 * day -> HistoryGroup.YESTERDAY
        delta < 7 * day -> HistoryGroup.LAST_7_DAYS
        else -> HistoryGroup.EARLIER
    }
}
