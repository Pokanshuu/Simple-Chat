package com.simplechat.app.ui.favorites

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.simplechat.app.data.ChatRepository
import com.simplechat.app.data.FavoriteGroupMode
import com.simplechat.app.data.FavoriteSort
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.db.FavoriteEntity
import com.simplechat.app.db.FavoriteFolderEntity
import com.simplechat.app.db.FavoriteMembershipEntity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class FavoritesViewModel(
    private val repository: ChatRepository,
    private val settingsStore: SettingsStore,
) : ViewModel() {
    val favorites: StateFlow<List<FavoriteEntity>> = repository.observeFavorites()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val folders: StateFlow<List<FavoriteFolderEntity>> = repository.observeFavoriteFolders()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val memberships: StateFlow<List<FavoriteMembershipEntity>> = repository.observeFavoriteMemberships()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val groupMode: StateFlow<FavoriteGroupMode> = settingsStore.flow
        .map { FavoriteGroupMode.fromId(it.favoritesGroupModeId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FavoriteGroupMode.CONVERSATION)

    val sortMode: StateFlow<FavoriteSort> = settingsStore.flow
        .map { FavoriteSort.fromId(it.favoritesSortId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FavoriteSort.NEWEST)

    /**
     * 收藏页的搜索/筛选界面状态（query / folderFilter / searchGeneration）由
     * Rust `chat-ui::favorites_ui::FavoritesUiState` 持有；Kotlin 只保留结果
     * 数据负载 [results] 与数据库副作用。`query` / `folderFilter` 是读取 Rust
     * 快照的兼容 getter，`FavoritesScreen` 无需改动。
     */
    private val ui = FavoritesUiController()

    /** 搜索框的原始文本（不裁剪）；兼容 `FavoritesScreen` 的 `vm.query`。 */
    val query: String get() = ui.query

    /** 当前收藏夹筛选；`null` = 全部。兼容 `FavoritesScreen` 的 `vm.folderFilter`。 */
    val folderFilter: String? get() = ui.folderFilter

    /**
     * 搜索结果快照（Kotlin 数据负载）：`null` 表示搜索框为空/未搜索。它是
     * `mutableStateOf`，`FavoritesScreen` 的 `remember(..., vm.results, ...)` 与
     * `vm.results ?: favorites` 读取方式保持不变。它是否还能被写入由 Rust 的
     * `searchGeneration` 判定：过期的晚到结果不会覆盖当前内容。
     */
    private val searchResults = mutableStateOf<List<FavoriteEntity>?>(null)
    var results: List<FavoriteEntity>?
        get() = searchResults.value
        private set(value) {
            searchResults.value = value
        }
    private var searchJob: Job? = null

    fun ensureDefault(name: String) {
        viewModelScope.launch { repository.ensureDefaultFavoriteFolder(name) }
    }

    /**
     * 旧实现是 `updateQuery(value) { query = value; refreshSearch() }`：同值也
     * 会取消上一次搜索并重新查库。Rust `updateQuery` 因此每次都会 bump 一次
     * generation；这里直接为它返回的快照启动唯一一次搜索（不能再调
     * `refreshSearch`，否则一次输入会消耗两个 generation）。
     */
    fun updateQuery(value: String) {
        val snapshot = ui.updateQuery(value) ?: return
        launchSearch(snapshot)
    }

    /** 搜索结果只是快照：收藏被增删改之后必须重查，否则删掉的行还留在结果里。 */
    private fun refreshSearch() {
        val snapshot = ui.refresh() ?: return
        launchSearch(snapshot)
    }

    /**
     * 按 Rust 已经推进好的快照启动一次数据库搜索。UI 状态转移已经在
     * dispatch 时完成，这里只做副作用：取消旧 Job、空白 query 同步清空
     * results、查库，并只在 generation / query 仍是当前值（且控制器未关闭）
     * 时提交结果。
     */
    private fun launchSearch(snapshot: FavoritesUiStateDto) {
        searchJob?.cancel()
        searchJob = null
        // 旧 refreshSearch：空白 query 立即 results = null 且不查库；非空 query
        // 有意保留旧 results 直到新结果返回，不引入可见回归。
        val request = beginFavoritesSearch(snapshot, searchResults) ?: return
        searchJob = viewModelScope.launch {
            val rows = repository.searchFavorites(request.query)
            ui.commitFavoritesResults(searchResults, request, rows)
        }
    }

    fun selectFolder(id: String?) { ui.selectFolder(id) }

    fun setGroupMode(mode: FavoriteGroupMode) {
        viewModelScope.launch { settingsStore.setFavoritesGroupMode(mode.id) }
    }

    fun setSortMode(sort: FavoriteSort) {
        viewModelScope.launch { settingsStore.setFavoritesSort(sort.id) }
    }

    fun createFolder(name: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch { onResult(repository.createFavoriteFolder(name) != null) }
    }

    fun renameFolder(id: String, name: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch { onResult(repository.renameFavoriteFolder(id, name)) }
    }

    fun deleteFolder(id: String) {
        viewModelScope.launch {
            repository.deleteFavoriteFolder(id)
            // 正在按这个夹筛选时，夹没了就把筛选落回「全部」，别留一个高亮不了的悬空状态。
            // Rust `folderDeleted` 只清匹配的 filter 并 bump generation（删除前的
            // 在途请求立刻过期，随后 refreshSearch 再 bump 一次并启动唯一的新搜索）。
            ui.folderDeleted(id)
            refreshSearch()
        }
    }

    fun deleteFavorite(id: String) {
        viewModelScope.launch {
            repository.removeFavorite(id)
            refreshSearch()
        }
    }

    fun deleteFavorites(ids: Collection<String>) {
        viewModelScope.launch {
            ids.forEach { repository.removeFavorite(it) }
            refreshSearch()
        }
    }

    /** 批量把几个收藏加入所选夹，保留已有归属（批量操作只加不减）。 */
    fun addFoldersToFavorites(favoriteIds: Collection<String>, folderIds: Collection<String>) {
        viewModelScope.launch {
            favoriteIds.forEach { favoriteId ->
                // 归属由仓库在事务内合并，不用调用方手里的旧快照（并发/首帧会丢归属）。
                repository.addFavoriteFolders(favoriteId, folderIds.toList())
            }
        }
    }

    /** 面板保存归属；空集合 = 取消收藏（仓库内处理）。 */
    fun setFolders(favoriteId: String, folderIds: List<String>) {
        viewModelScope.launch {
            repository.setFavoriteFolders(favoriteId, folderIds)
            refreshSearch()
        }
    }

    fun updateNote(favoriteId: String, note: String?) {
        viewModelScope.launch {
            repository.updateFavorite(favoriteId, note?.trim()?.takeIf { it.isNotEmpty() })
            refreshSearch()
        }
    }

    fun folderIdsOf(favoriteId: String): List<String> =
        memberships.value.filter { it.favoriteId == favoriteId }.map { it.folderId }

    override fun onCleared() {
        // 释放 Rust 句柄。viewModelScope 已经取消；即便有忽略取消的晚到数据库
        // 回调，commitFavoritesResults 也会因 controller.closed 而丢弃它。
        ui.close()
        super.onCleared()
    }

    companion object {
        fun factory(repository: ChatRepository, settingsStore: SettingsStore): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { FavoritesViewModel(repository, settingsStore) }
            }
    }
}

/**
 * 一次已经启动的收藏搜索：数据库要查的原始 query 和它所属的 Rust
 * generation。只有 token 仍然有效时，结果才允许替换 `results`。
 */
internal data class FavoritesSearchRequest(
    val query: String,
    val generation: Long,
)

/**
 * 「启动搜索」这一半的旧 `refreshSearch` 契约，与 [FavoritesViewModel] 共用
 * （不是测试专用副本），因此 `FavoritesUiControllerTest` 可以用真实 JNI
 * 控制器直接覆盖提交协议，而不需要 Android/ViewModel 运行环境。
 *
 * UI 状态（query / generation）已经由 Rust dispatch 推进，这里只决定 Kotlin
 * 结果负载：
 * - 空白 query（`isBlank()`）：同步清空 `results`，不发起数据库请求；
 * - 非空 query：**保留**已有的 `results` 快照，直到新结果返回——旧实现并
 *   不在输入新词时清空结果，`FavoritesScreen` 也以 `vm.results ?: favorites`
 *   渲染，保留旧行为避免可见回归。
 *
 * @return 需要查库的请求 token，或空白 query 时的 `null`。
 */
internal fun beginFavoritesSearch(
    snapshot: FavoritesUiStateDto,
    results: MutableState<List<FavoriteEntity>?>,
): FavoritesSearchRequest? {
    if (snapshot.query.isBlank()) {
        results.value = null
        return null
    }
    return FavoritesSearchRequest(snapshot.query, snapshot.searchGeneration)
}

/**
 * 提交一次数据库搜索的结果：仅当控制器仍打开，且 Rust 当前快照的
 * `searchGeneration` 与 `query` 都和发起请求时捕获的一致，才替换 `results`。
 *
 * 新 query、`refreshSearch`（含同 query 重查）和 `folderDeleted` 都会 bump
 * generation，因此旧搜索的晚到结果、刷新前的结果、删除收藏夹之前的结果都不
 * 会覆盖当前列表；`selectFolder` 不 bump generation，所以切换夹筛选时同一
 * query 的在途结果仍可提交（旧行为：切夹不重新查库）。
 */
internal fun FavoritesUiController.commitFavoritesResults(
    results: MutableState<List<FavoriteEntity>?>,
    request: FavoritesSearchRequest,
    rows: List<FavoriteEntity>,
) {
    val snapshot = state
    if (closed) return
    if (snapshot.searchGeneration != request.generation) return
    if (snapshot.query != request.query) return
    results.value = rows
}
