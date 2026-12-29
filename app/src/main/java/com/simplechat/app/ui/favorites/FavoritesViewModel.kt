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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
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

    /**
     * 收藏页界面状态（query / folderFilter / searchGeneration / groupModeId /
     * sortModeId / collapsedGroupKeys）由纯 Kotlin [FavoritesUiController] /
     * [FavoritesUiMachine] 持有；这里只保留结果数据
     * 负载 [results]、数据库副作用与 `SettingsStore` 持久化。`query` /
     * `folderFilter` / `groupMode` / `sortMode` 是读取 controller 快照的兼容 getter
     * （controller.state 是 Compose 快照 state，读它即订阅重组），
     * `FavoritesScreen` 直接读取即可。折叠 key 与旧 `remember` map 一样不写入
     * settings（仅在 ViewModel 存活期内保留，离开收藏页再回来/旋转仍保持）。
     */
    private val ui = FavoritesUiController()

    /** 当前分组方式；读取 controller 快照，`FavoritesScreen` 的 `vm.groupMode` 兼容 getter。 */
    val groupMode: FavoriteGroupMode get() = ui.groupMode

    /** 当前排序方式；读取 controller 快照，`FavoritesScreen` 的 `vm.sortMode` 兼容 getter。 */
    val sortMode: FavoriteSort get() = ui.sortMode

    /** 搜索框的原始文本（不裁剪）；兼容 `FavoritesScreen` 的 `vm.query`。 */
    val query: String get() = ui.query

    /** 当前收藏夹筛选；`null` = 全部。兼容 `FavoritesScreen` 的 `vm.folderFilter`。 */
    val folderFilter: String? get() = ui.folderFilter

    /**
     * 搜索结果快照（Kotlin 数据负载）：`null` 表示搜索框为空/未搜索。它是
     * `mutableStateOf`，`FavoritesScreen` 的 `remember(..., vm.results, ...)` 与
     * `vm.results ?: favorites` 读取方式保持不变。它是否还能被写入由 controller 的
     * `searchGeneration` 判定：过期的晚到结果不会覆盖当前内容。
     */
    private val searchResults = mutableStateOf<List<FavoriteEntity>?>(null)
    var results: List<FavoriteEntity>?
        get() = searchResults.value
        private set(value) {
            searchResults.value = value
        }
    private var searchJob: Job? = null

    /**
     * 最近一次 settings flow 确认的分组/排序（持久化来源）。写入失败时用它回滚
     * 乐观值。它只是 settings 流的镜像，不是第二份 UI 状态：界面读的是 controller 快照。
     */
    private var confirmedGroupMode = FavoriteGroupMode.CONVERSATION
    private var confirmedSortMode = FavoriteSort.NEWEST

    /** 各字段在途的 settings 写入数。>0 时该字段的 flow 回声可能早于乐观值，先不覆盖。 */
    private var pendingGroupWrites = 0
    private var pendingSortWrites = 0

    /** 各字段最新一次写入序号；只有最新写入失败才回滚，避免旧失败覆盖新选择。 */
    private var groupWriteSeq = 0L
    private var sortWriteSeq = 0L

    init {
        // settings 是 group/sort 的持久化真源：初始读盘、自己写入后的回声、以及
        // 其它入口改设置都从这条流 hydrate 回 controller。收集器在 init 里启动，
        // 与旧 `stateIn(WhileSubscribed)` 不同，不依赖收藏页是否在前台；离开
        // 收藏页后设置变化也会同步，下次进入不会显示旧值。
        viewModelScope.launch {
            settingsStore.flow
                .map { FavoriteGroupMode.fromId(it.favoritesGroupModeId) to FavoriteSort.fromId(it.favoritesSortId) }
                .distinctUntilChanged()
                .collect { (group, sort) ->
                    confirmedGroupMode = group
                    confirmedSortMode = sort
                    favoritesPreferencesToHydrate(
                        emittedGroupMode = group,
                        emittedSortMode = sort,
                        currentGroupMode = ui.groupMode,
                        currentSortMode = ui.sortMode,
                        groupWritePending = pendingGroupWrites > 0,
                        sortWritePending = pendingSortWrites > 0,
                    )?.let { (targetGroup, targetSort) ->
                        ui.hydratePreferences(targetGroup, targetSort)
                    }
                }
        }
    }

    fun ensureDefault(name: String) {
        viewModelScope.launch { repository.ensureDefaultFavoriteFolder(name) }
    }

    /**
     * 旧实现是 `updateQuery(value) { query = value; refreshSearch() }`：同值也
     * 会取消上一次搜索并重新查库。`FavoritesUiMachine.updateQuery` 因此每次都会 bump 一次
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
     * 按 controller 已经推进好的快照启动一次数据库搜索。UI 状态转移已经在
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

    /**
     * 该分组当前是否折叠。key 与旧 `collapsed` map 相同：
     * `"${groupMode.id}:${group.key}"`；未记录 = 展开（默认）。读取 controller 快照
     * （controller.state 是 Compose 快照 state），在组合中读取即订阅重组。
     */
    fun isGroupCollapsed(key: String): Boolean = ui.isGroupCollapsed(key)

    /**
     * 点组头：切换该 key 的折叠状态。等价于旧的
     * `collapsed[key] = !expanded`（旧 map 的 `true` 与缺失都渲染为展开，所以
     * 现在只维护折叠 key 集合）。只派发状态机事件，不写 settings、不 bump
     * searchGeneration、不触发查库。
     */
    fun toggleGroupCollapsed(key: String) { ui.toggleGroupCollapsed(key) }

    /**
     * 乐观更新分组：先让 controller 快照立即切换（界面当帧按新分组重组，不闪回），
     * 再把 id 写入 `SettingsStore`。写入成功后 settings 流回声与快照相同，被
     * [favoritesPreferencesToHydrate] 判为无需 hydrate；写入失败则回滚到最近一次
     * settings 确认的值（仅当这次仍是最新一次分组写入）。每次调用都写入 settings，
     * 不合并、不丢写入（DataStore 自身按序落盘）。
     */
    fun setGroupMode(mode: FavoriteGroupMode) {
        ui.setGroupMode(mode)
        val sequence = ++groupWriteSeq
        pendingGroupWrites++
        viewModelScope.launch {
            val persisted = try {
                settingsStore.setFavoritesGroupMode(mode.id)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            } finally {
                pendingGroupWrites--
            }
            if (!persisted && sequence == groupWriteSeq && ui.groupMode != confirmedGroupMode) {
                ui.hydratePreferences(confirmedGroupMode, ui.sortMode)
            }
        }
    }

    /**
     * 乐观更新排序；与 [setGroupMode] 相同的「先改 controller 快照、再写 settings、
     * 失败回滚、flow 回声 no-op」策略，分组字段互不影响。
     */
    fun setSortMode(sort: FavoriteSort) {
        ui.setSortMode(sort)
        val sequence = ++sortWriteSeq
        pendingSortWrites++
        viewModelScope.launch {
            val persisted = try {
                settingsStore.setFavoritesSort(sort.id)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            } finally {
                pendingSortWrites--
            }
            if (!persisted && sequence == sortWriteSeq && ui.sortMode != confirmedSortMode) {
                ui.hydratePreferences(ui.groupMode, confirmedSortMode)
            }
        }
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
            // `folderDeleted` 事件只清匹配的 filter 并 bump generation（删除前的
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
        // 释放纯 Kotlin controller。viewModelScope 已经取消；即便有忽略取消的晚到数据库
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
 * 一次已经启动的收藏搜索：数据库要查的原始 query 和它所属的
 * generation。只有 token 仍然有效时，结果才允许替换 `results`。
 */
internal data class FavoritesSearchRequest(
    val query: String,
    val generation: Long,
)

/**
 * 收藏页 settings 流回声的合并规则（纯函数，`FavoritesUiControllerTest` 直接锁定，
 * 不需要 Android `Main` 调度器或 Room）：
 * - 没有在途写入时，settings 流是权威：adopt 它发出的分组/排序；
 * - 某字段自己的写入还在途时，flow 可能先送回旧值（初始读盘、快速连点），该字段
 *   保留当前乐观快照，避免界面闪回；另一字段照常 adopt；
 * - 目标值与当前 controller 快照一致时返回 `null`：不派发 hydrate 事件（回声 no-op，
 *   不可能形成写入循环）。
 *
 * 写入完成后 flow 的确认值会再次到达，此时没有在途写入，按 settings 收敛。
 * 持久化失败由 ViewModel 的 catch 分支显式回滚到最近确认值，不依赖这里。
 */
internal fun favoritesPreferencesToHydrate(
    emittedGroupMode: FavoriteGroupMode,
    emittedSortMode: FavoriteSort,
    currentGroupMode: FavoriteGroupMode,
    currentSortMode: FavoriteSort,
    groupWritePending: Boolean,
    sortWritePending: Boolean,
): Pair<FavoriteGroupMode, FavoriteSort>? {
    val targetGroup = if (groupWritePending) currentGroupMode else emittedGroupMode
    val targetSort = if (sortWritePending) currentSortMode else emittedSortMode
    return if (targetGroup == currentGroupMode && targetSort == currentSortMode) {
        null
    } else {
        targetGroup to targetSort
    }
}

/**
 * 「启动搜索」这一半的旧 `refreshSearch` 契约，与 [FavoritesViewModel] 共用
 * （不是测试专用副本），因此 `FavoritesUiControllerTest` 可以用纯 Kotlin
 * 控制器直接覆盖提交协议，而不需要 Android/ViewModel 运行环境。
 *
 * UI 状态（query / generation）已经由 controller dispatch 推进，这里只决定 Kotlin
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
 * 提交一次数据库搜索的结果：仅当控制器仍打开，且 controller 当前快照的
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
