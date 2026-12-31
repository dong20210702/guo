package io.sourceradar.feature.list

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.sourceradar.core.data.LastSeen
import io.sourceradar.core.data.RefreshState
import io.sourceradar.core.data.RepoCatalogRepository
import io.sourceradar.core.model.ReleaseEvent
import io.sourceradar.core.model.Repo
import io.sourceradar.core.model.RepoGroup
import io.sourceradar.core.model.RepoStatus
import io.sourceradar.core.model.TechTier
import io.sourceradar.core.model.status
import io.sourceradar.core.network.DownloadTask
import io.sourceradar.core.network.Downloader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class HomeFilter(val label: String) {
    ALL("全部"),
    /** 不筛选，只把全部项目按 star 数从多到少重排（热度榜）。 */
    HOT("最热"),
    NEW_VERSION("有新版"),
    ACTIVE("活跃"),
    STARRED("已收藏"),
    NO_SIGNAL("无技术信号"),  // C 档：未命中 CENC/解密/取流等信号，含数据源/工具/壳子，不保证是客户端
}

/**
 * 发布流的预发布过滤。默认 STABLE：用户截图里 beta / local 版和正式版混排，
 * 分不清哪个能用在生产环境。三态而不是布尔，是因为追 beta 本身也是合理需求。
 */
enum class ReleaseFilter(val label: String) {
    STABLE("稳定版"), ALL("全部"), PRERELEASE("预发布"),
}

data class HomeUiState(
    val repos: List<Repo> = emptyList(),
    val query: String = "",
    val filter: HomeFilter = HomeFilter.ALL,
    val dataAsOf: Long = 0L,
    val refresh: RefreshState = RefreshState(),
    val ready: Boolean = false,
    /**
     * 「有新版」专用：版本发布事件流。
     *
     * 这个筛选下不再显示仓库卡片，而是像 GitHub 探索页那样按发布事件铺一列：
     * 谁在什么时候发了哪个版本、notes 说了什么。理由是用户点这个 tab 想知道的
     * 是「最近有什么新版本」，而不是「哪些仓库的 pushed_at 落后于 release 时间」。
     */
    val releaseEvents: List<ReleaseEvent> = emptyList(),
    /** 本轮刷新相比上轮快照新增的仓库数（guo 管道增量发现）。 */
    val newRepoCount: Int = 0,
    /** 上次看到哪里；首次安装为空。 */
    val lastSeen: LastSeen = LastSeen(),
    val releaseFilter: ReleaseFilter = ReleaseFilter.STABLE,
    /** 被预发布过滤隐藏的条数，空态里说明「切到全部可看 N 条」。 */
    val hiddenPrereleaseCount: Int = 0,
    /** 用户建的分组标签；为空时首页不显示分组 chip 行。 */
    val groups: List<RepoGroup> = emptyList(),
    /** databaseId → 分组 id 列表。 */
    val groupMembers: Map<Long, List<Long>> = emptyMap(),
    /** 当前选中的分组 id；0 = 全部分组。 */
    val groupFilter: Long = 0L,
)

class HomeViewModel(app: Application) : AndroidViewModel(app) {

    private val catalog = RepoCatalogRepository.get(app)

    /** 内置下载器实时任务：供首页右上角下载图标显示进行中角标。 */
    val downloads: StateFlow<Map<String, DownloadTask>> = Downloader.get(app).tasks

    private val _query = MutableStateFlow("")
    private val _filter = MutableStateFlow(HomeFilter.ALL)
    private val _releaseFilter = MutableStateFlow(ReleaseFilter.STABLE)
    private val _groupFilter = MutableStateFlow(0L)

    init {
        // 首屏自动拉一次真实数据：无 token 时 RefreshCoordinator 自动降级 REST 逐仓库查，
        // 不再只显示内置种子快照。30 分钟节流在 Repository 里，手动下拉不受限。
        viewModelScope.launch { catalog.refreshIfCold() }
    }

    private data class CatalogState(
        val repos: List<Repo>,
        val dataAsOf: Long,
        val refresh: RefreshState,
        val ready: Boolean,
        val releaseEvents: List<ReleaseEvent>,
    )

    private data class FilterState(
        val query: String,
        val filter: HomeFilter,
        val releaseFilter: ReleaseFilter,
    )

    /** 单独一组：combine 超过 5 个 Flow 会退化，分成三组再合并。 */
    private data class ExtraState(
        val newRepoCount: Int,
        val lastSeen: LastSeen,
        val groups: List<RepoGroup>,
        val groupMembers: Map<Long, List<Long>>,
        val groupFilter: Long,
    )

    private val extraState = combine(
        catalog.newRepoCountFlow,
        catalog.lastSeenFlow,
        catalog.groups,
        catalog.groupMembers,
        _groupFilter,
    ) { count, seen, groups, members, groupFilter ->
        ExtraState(count, seen, groups, members, groupFilter)
    }

    private val catalogState = combine(
        catalog.repos,
        catalog.dataAsOfFlow,
        catalog.refreshState,
        catalog.readyFlow,
        catalog.releaseEvents,
    ) { repos, dataAsOf, refresh, ready, events ->
        CatalogState(repos, dataAsOf, refresh, ready, events)
    }
    private val filterState = combine(_query, _filter, _releaseFilter) { query, filter, release ->
        FilterState(query, filter, release)
    }

    val uiState: StateFlow<HomeUiState> = combine(
        catalogState, filterState, extraState,
    ) { catalogState, filterState, extra ->
        // 分组筛选：0 表示全部分组。按 databaseId 匹配，发布事件也走同一套（靠仓库 id 关联）。
        fun inGroup(databaseId: Long): Boolean =
            extra.groupFilter == 0L || extra.groupMembers[databaseId].orEmpty().contains(extra.groupFilter)

        val visible = catalogState.repos
            .filter { matchesFilter(it, filterState.filter) }
            .filter { matchesQuery(it, filterState.query) }
            .filter { inGroup(it.databaseId) }
            // 「最热」：全部项目按 star 数从高到低；star 相同时保持原顺序（稳定排序）。
            .let { list ->
                if (filterState.filter == HomeFilter.HOT) {
                    list.sortedByDescending { it.stargazerCount }
                } else list
            }
        val queryMatched = if (filterState.filter == HomeFilter.NEW_VERSION) {
            catalogState.releaseEvents
                .filter { matchesEventQuery(it, filterState.query) }
                .filter { inGroup(it.databaseId) }
        } else emptyList()
        val releaseVisible = queryMatched.filter {
            when (filterState.releaseFilter) {
                ReleaseFilter.ALL -> true
                ReleaseFilter.STABLE -> !it.isPrerelease
                ReleaseFilter.PRERELEASE -> it.isPrerelease
            }
        }
        HomeUiState(
            repos = visible,
            query = filterState.query,
            filter = filterState.filter,
            dataAsOf = catalogState.dataAsOf,
            refresh = catalogState.refresh,
            ready = catalogState.ready,
            newRepoCount = extra.newRepoCount,
            lastSeen = extra.lastSeen,
            releaseFilter = filterState.releaseFilter,
            hiddenPrereleaseCount = queryMatched.count { it.isPrerelease },
            releaseEvents = releaseVisible,
            groups = extra.groups,
            groupMembers = extra.groupMembers,
            groupFilter = extra.groupFilter,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HomeUiState(),
    )

    fun onQueryChange(value: String) { _query.value = value }
    fun clearQuery() { _query.value = "" }
    fun onFilterChange(value: HomeFilter) { _filter.value = value }
    fun onReleaseFilterChange(value: ReleaseFilter) { _releaseFilter.value = value }
    fun onGroupFilterChange(value: Long) {
        _groupFilter.value = if (_groupFilter.value == value) 0L else value
    }
    fun toggleStar(databaseId: Long) { catalog.toggleStar(databaseId) }

    /** 下拉刷新：调用 Repository，由它决定 GraphQL 还是 REST。 */
    fun refresh() {
        viewModelScope.launch { catalog.refresh() }
    }

    fun acknowledgeError() { catalog.clearRefreshError() }

    /** 发布流滚动到某条时记录进度（UI 侧做节流，避免每帧写 DataStore）。 */
    fun markSeenRelease(key: String, publishedAt: String?) {
        catalog.markSeenRelease(key, parseIsoMillis(publishedAt))
    }

    /** 仓库列表滚动到某条时记录进度。 */
    fun markSeenRepo(id: Long, name: String, pushedAt: String?) {
        catalog.markSeenRepo(id, name, parseIsoMillis(pushedAt))
    }

    private fun parseIsoMillis(text: String?): Long = try {
        if (text.isNullOrBlank()) 0L
        else java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli()
    } catch (_: Throwable) {
        0L
    }

    private fun matchesFilter(repo: Repo, filter: HomeFilter): Boolean = when (filter) {
        HomeFilter.ALL, HomeFilter.HOT -> true
        HomeFilter.NEW_VERSION -> repo.status() == RepoStatus.NEW_VERSION
        HomeFilter.ACTIVE -> repo.status() == RepoStatus.ACTIVE
        HomeFilter.STARRED -> repo.isStarred
        HomeFilter.NO_SIGNAL -> repo.tier == TechTier.C
    }

    private fun matchesQuery(repo: Repo, query: String): Boolean {
        val q = query.trim()
        if (q.isBlank()) return true
        return repo.fullName.contains(q, ignoreCase = true) ||
            repo.description?.contains(q, ignoreCase = true) == true ||
            repo.language?.contains(q, ignoreCase = true) == true
    }

    /** 活动流里的搜索：仓库名、版本号、notes 正文都算。 */
    private fun matchesEventQuery(event: ReleaseEvent, query: String): Boolean {
        val q = query.trim()
        if (q.isBlank()) return true
        return event.fullName.contains(q, ignoreCase = true) ||
            event.tag.contains(q, ignoreCase = true) ||
            event.body?.contains(q, ignoreCase = true) == true
    }
}
