package io.sourceradar.core.data

import android.content.Context
import android.util.Log
import io.sourceradar.core.data.db.CustomRepoEntity
import io.sourceradar.core.data.db.RateLimitSampleEntity
import io.sourceradar.core.data.db.RepoGroupEntity
import io.sourceradar.core.data.db.RepoGroupMemberEntity
import io.sourceradar.core.data.db.StarredRepoEntity
import io.sourceradar.core.data.db.SrDao
import io.sourceradar.core.data.db.SrDatabase
import io.sourceradar.core.data.db.WatchKeywordEntity
import io.sourceradar.core.model.BackupGroup
import io.sourceradar.core.model.BackupRepo
import io.sourceradar.core.model.CommitDetail
import io.sourceradar.core.model.ImportSummary
import io.sourceradar.core.model.LinkedState
import io.sourceradar.core.model.ReleaseEvent
import io.sourceradar.core.model.Repo
import io.sourceradar.core.model.ReleaseInfo
import io.sourceradar.core.model.RepoGroup
import io.sourceradar.core.model.RepoResources
import io.sourceradar.core.model.SubscriptionBackup
import io.sourceradar.core.model.RepoStatus
import io.sourceradar.core.model.status
import io.sourceradar.core.network.ApiError
import io.sourceradar.core.network.CredentialStore
import io.sourceradar.core.network.NetworkBootstrap
import io.sourceradar.core.network.RateLimitMonitor
import io.sourceradar.core.network.RepoRestDto
import io.sourceradar.core.network.TokenCheck
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale

/** 刷新状态：UI 用它显示转圈、错误细提示条、以及「数据截至」时间。 */
data class RefreshState(
    val isRefreshing: Boolean = false,
    val error: ApiError? = null,
    val via: String = "",
    val gqlCost: Int? = null,
    val gqlRemaining: Int? = null,
    /** 匿名配额保护提示，如「匿名模式本轮刷新 20/35，下次继续」。 */
    val notice: String? = null,
)

/** 增量发现模式。topic 走 `topic:` 限定符；关键词走普通搜索词。 */
enum class DiscoverMode { TOPIC, KEYWORD }

/**
 * 首页「上次看到哪里」。存的是**内容标识**而不是列表下标：
 * 有新版本/新仓库进来时列表整体前移，用下标会指到别的内容上。
 */
data class LastSeen(
    val releaseKey: String = "",
    val releaseAt: Long = 0L,
    val repoId: Long = 0L,
    val repoName: String = "",
    val repoAt: Long = 0L,
)

/**
 * 仓库目录的单一数据源。
 *
 * 关键约束：
 * - 主键是 databaseId（跨改名稳定）。
 * - 刷新时按 databaseId 合并：远端 404 → LinkedState.LOST，不删卡片。
 * - 收藏态与快照落 Room，进程重启后恢复。
 * - Step 6：自定义仓库、关键词、额度采样、topic 增量发现也统一从这里进出。
 */
class RepoCatalogRepository private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val dao: SrDao = SrDatabase.get(appContext).dao()
    val settings: SettingsStore = SettingsStore(appContext)
    val notifier: UpdateNotifier = UpdateNotifier(appContext)

    private val rateRecorder = RateLimitRecorder(dao, scope)
    private val rateMonitor = RateLimitMonitor().apply { setListener(rateRecorder::record) }
    private val network = NetworkBootstrap.build(appContext, rateMonitor)
    private val credentials: CredentialStore get() = network.credentials
    /** 情报快照缓存：进程重启后先用它铺列表，避免情报字段「回退」成空白。 */
    private val feedSnapshot = FeedSnapshot.create(appContext.filesDir)
    private val coordinator = RefreshCoordinator(
        credentials = network.credentials,
        rest = network.rest,
        graphql = network.graphql,
        settings = settings,
        feedSource = network.feed,
        feedSnapshot = feedSnapshot,
    )

    private val seed: List<Repo> = run {
        val now = System.currentTimeMillis()
        SeedCatalog.load(appContext).map { it.copy(lastCheckedAt = now) }
    }

    val backgroundChecker: BackgroundChecker by lazy {
        BackgroundChecker(dao, this, settings, notifier)
    }

    private val _ready = MutableStateFlow(false)
    /** 首屏等 Room 恢复完成再显示列表；此前显示骨架屏。 */
    val readyFlow: StateFlow<Boolean> = _ready.asStateFlow()

    private val _repos = MutableStateFlow(seed.sortedByDescending { it.pushedAt.orEmpty() })
    val repos: StateFlow<List<Repo>> = _repos.asStateFlow()

    val customRepos: StateFlow<List<Repo>> = dao.observeCustomRepos()
        .map { list -> list.map { it.toRepo() } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val keywords: StateFlow<List<String>> = dao.observeKeywords()
        .map { list -> list.map { it.keyword } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** 分组标签（含静音开关），按创建顺序。 */
    val groups: StateFlow<List<RepoGroup>> = dao.observeGroups()
        .map { list -> list.map { it.toDomain() } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** databaseId → 所属分组 id 列表。首页分组筛选与卡片标签都用它。 */
    val groupMembers: StateFlow<Map<Long, List<Long>>> = dao.observeGroupMembers()
        .map { list -> list.groupBy({ it.databaseId }, { it.groupId }) }
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** 当前订阅（收藏 + 自定义）仓库，分组管理页给它们打标签用。 */
    val subscriptionRepos: StateFlow<List<Repo>> = _repos
        .map { list -> list.filter { it.isStarred || it.isCustom } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val rateSamples: StateFlow<List<RateLimitSampleEntity>> = dao.observeRateSamples(60)
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _refreshState = MutableStateFlow(RefreshState())
    val refreshState: StateFlow<RefreshState> = _refreshState.asStateFlow()

    private val _dataAsOf = MutableStateFlow(seed.firstOrNull()?.lastCheckedAt ?: 0L)
    val dataAsOfFlow: StateFlow<Long> = _dataAsOf.asStateFlow()

    /** 本轮刷新相比上一轮快照新增的仓库数（guo 管道增量发现的结果）。 */
    private val _newRepoCount = MutableStateFlow(0)
    val newRepoCountFlow: StateFlow<Int> = _newRepoCount.asStateFlow()

    /** 阅读进度：进入首页时用来提示「上次看到哪」，并支持一键回到那个位置。 */
    val lastSeenFlow: StateFlow<LastSeen> = settings.settingsFlow
        .map { s ->
            LastSeen(
                releaseKey = s.lastSeenReleaseKey,
                releaseAt = s.lastSeenReleaseAt,
                repoId = s.lastSeenRepoId,
                repoName = s.lastSeenRepoName,
                repoAt = s.lastSeenRepoAt,
            )
        }
        .stateIn(scope, SharingStarted.Eagerly, LastSeen())

    /**
     * 发布事件流，首页「有新版」按 GitHub 探索页的形状渲染。
     *
     * 和 [repos] 分开是因为两者回答的问题不同：repos 是「仓库现在什么样」，
     * 这里是「谁在什么时候发了哪个版本」。同一个仓库只贡献最新的那个版本。
     */
    private val _releaseEvents = MutableStateFlow<List<ReleaseEvent>>(emptyList())
    val releaseEvents: StateFlow<List<ReleaseEvent>> = _releaseEvents.asStateFlow()

    val credentialsStore: CredentialStore get() = credentials

    init {
        // 进程启动：从 Room 恢复收藏态与自定义仓库（异步，不阻塞首屏）。
        scope.launch {
            val starredIds = dao.allStarredIds().toSet()
            val custom = dao.allCustomRepos().map { it.toRepo() }
            val customById = custom.associateBy { it.databaseId }
            // 情报快照优先于内置种子：种子是静态占位，快照至少是上一轮真实扫描结果。
            val cached = feedSnapshot.read()
            val cachedRepos = cached?.feed?.repos?.mapNotNull { it.toRepo() }.orEmpty()
            _repos.value = (cachedRepos + seed + custom)
                .distinctBy { it.databaseId }
                .map { repo ->
                    val customRepo = customById[repo.databaseId]
                    repo.copy(
                        isStarred = repo.databaseId in starredIds || customRepo != null,
                        isCustom = customRepo != null,
                    )
                }
                .filter { keepInList(it) }
                .sortedByDescending { it.pushedAt.orEmpty() }
            if (cached != null && cachedRepos.isNotEmpty()) {
                // 没有网络也能显示「情报截至」时间，用的是上次成功抓取的时刻
                _dataAsOf.value = cached.fetchedAt
                _releaseEvents.value = cached.feed.releases.mapNotNull { it.toReleaseEvent() }
                    .ifEmpty { synthesizeEvents(_repos.value) }
            }
            _ready.value = true
        }
    }

    fun findById(databaseId: Long): Repo? = _repos.value.firstOrNull { it.databaseId == databaseId }

    /** 详情页加载资源：只花 core 配额，且只在用户主动打开详情时调用。 */
    suspend fun loadResources(databaseId: Long): RepoResources {
        val repo = findById(databaseId)
            ?: return RepoResources(error = "仓库不存在")
        if (repo.linkedState == LinkedState.LOST) {
            return RepoResources(error = "仓库已失联")
        }
        return network.resources.load(repo.owner, repo.name)
    }

    /**
     * 发布详情：notes 全文 + 下载产物。快照里只有 320 字摘要、没有 assets，
     * 所以点开时按需拉一次。
     */
    suspend fun loadReleaseDetail(databaseId: Long, tag: String): ReleaseInfo? {
        val repo = findById(databaseId) ?: return null
        return network.resources.loadRelease(repo.owner, repo.name, tag)
    }

    /** 提交详情：message 全文 + 改动文件。快照里只有首行。 */
    suspend fun loadCommitDetail(databaseId: Long, sha: String): CommitDetail? {
        val repo = findById(databaseId) ?: return null
        return network.resources.loadCommit(repo.owner, repo.name, sha)
    }

    /** 收藏：内存即时生效 + Room 持久化（重建 App 后仍保留）。 */    fun toggleStar(databaseId: Long) {
        val repo = findById(databaseId) ?: return
        setStarred(databaseId, !repo.isStarred)
    }

    private fun setStarred(databaseId: Long, starred: Boolean) {
        val repo = findById(databaseId) ?: return
        _repos.value = _repos.value.map { r ->
            if (r.databaseId == databaseId) r.copy(isStarred = starred) else r
        }
        scope.launch {
            if (starred) {
                dao.upsertStarred(
                    StarredRepoEntity(
                        databaseId = repo.databaseId,
                        nodeId = repo.nodeId,
                        owner = repo.owner,
                        name = repo.name,
                        fullName = repo.fullName,
                        avatarUrl = repo.avatarUrl,
                        defaultBranch = repo.defaultBranch,
                    ),
                )
            } else {
                dao.deleteStarred(databaseId)
            }
        }
    }

    /** 前台下拉刷新：种子 + 自定义 + 已收藏，有 token 走 GraphQL，无 token 降级 REST。 */
    suspend fun refresh() {
        if (_refreshState.value.isRefreshing) return
        _refreshState.value = RefreshState(isRefreshing = true)
        try {
            val targets = refreshTargets()
            val outcome = coordinator.refresh(targets, _repos.value)
            mergeRemote(outcome.repos, outcome.lostIds)
            _releaseEvents.value = outcome.releaseEvents.ifEmpty { synthesizeEvents(_repos.value) }
            // 「数据截至」要显示数据的真实生成时间：情报快照的 generated_at 比刷新时刻早，
            // 混用 now 会把 15:01 扫出来的数据标成 15:14，等于谎报新鲜度。
            _dataAsOf.value = parseIsoMillis(outcome.feedGeneratedAt) ?: outcome.updatedAt
            _newRepoCount.value = outcome.newRepoCount
            _refreshState.value = RefreshState(
                isRefreshing = false,
                error = outcome.error,
                via = outcome.via,
                gqlCost = outcome.gqlCost,
                gqlRemaining = outcome.gqlRemaining,
                notice = when {
                    outcome.skippedIds.isNotEmpty() ->
                        "匿名模式每轮最多刷 ${outcome.requestedCount} 个（共 ${outcome.targetCount} 个），下次自动继续"

                    outcome.partialFailure != null -> outcome.partialFailure
                    else -> null
                },
            )
        } catch (t: Throwable) {
            _refreshState.value = RefreshState(
                isRefreshing = false,
                error = ApiError.Network(t),
            )
        }
        scope.launch {
            settings.markChecked(isBackground = false)
            settings.markCatalogRefreshed()
        }
    }

    /**
     * 冷启动首屏自动刷新。无 token 时由 RefreshCoordinator 自动降级 REST 逐仓库查，
     * 因此匿名状态也能拿到真实 pushedAt / star / 默认分支，而不是只显示内置种子快照。
     *
     * 30 分钟内只自动刷一次：匿名 core 只有 60/h，一轮种子约 18 次请求，
     * 频繁冷启动会把额度打空。手动下拉刷新不受此窗口限制。
     *
     * 例外：**换版本后强制刷一次**。否则刚装上修好的包、打开还是上一版留下的旧数据，
     * 用户没法判断到底修没修 —— 上一轮就是这么被误判成「还是不通」的。
     */
    suspend fun refreshIfCold(force: Boolean = false) {
        val s = settings.settingsFlow.first()
        val currentVersion = appVersionCode()
        val versionChanged = currentVersion > 0 && s.seededVersionCode != currentVersion
        if (!force && !versionChanged) {
            val last = s.lastCatalogRefreshAt
            if (last > 0L && System.currentTimeMillis() - last < AUTO_REFRESH_WINDOW_MS) {
                network.feed.markSkipped(
                    "30 分钟内已刷新过，本次跳过自动刷新（首页下拉可强制刷新）",
                )
                return
            }
        }
        refresh()
        if (currentVersion > 0) settings.setSeededVersion(currentVersion)
    }

    @Suppress("DEPRECATION")
    private fun appVersionCode(): Int = runCatching {
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionCode
    }.getOrDefault(0)

    /** 后台检查专用：只刷给定集合，不动前台刷新状态、不弹 UI。 */
    suspend fun refreshSubset(subset: List<Repo>) = coordinator.refresh(subset, _repos.value)

    fun clearRefreshError() {
        _refreshState.value = _refreshState.value.copy(error = null)
    }

    suspend fun saveToken(token: String) = credentials.save(token)
    suspend fun clearToken() = credentials.clear()

    /** 测试 token：在 IO 线程打 /rate_limit（不花配额），同时刷新额度页样本。 */
    suspend fun checkToken(): TokenCheck = withContext(Dispatchers.IO) {
        network.tokenVerifier.check()
    }

    /**
     * 网络诊断：逐条线路探一遍并给出结论。
     *
     * 存在的唯一理由是「不要靠猜」。用户环境里 GitHub 官方客户端能开、本应用却
     * 报网络不可用，这种矛盾只能靠 App 自己把 DNS / TLS / 超时 / 状态码摊开来讲。
     */
    /** 记住发布流里最后看到的那一条（写入节流由 UI 负责）。 */
    fun markSeenRelease(key: String, at: Long) {
        scope.launch { settings.setLastSeenRelease(key, at) }
    }

    /** 记住仓库列表里最后看到的那一条。 */
    fun markSeenRepo(id: Long, name: String, at: Long) {
        scope.launch { settings.setLastSeenRepo(id, name, at) }
    }

    suspend fun diagnose() = network.diagnostics.run()

    /**
     * 上一轮取数的轨迹（哪条线路、拿到多少字节、解析出几个仓库、generated_at 多少）。
     * 诊断页展示它，比「网络不可用」四个字有用一百倍。
     */
    suspend fun feedTrace(): String = withContext(Dispatchers.IO) { network.feed.readTrace() }

    /**
     * 一行刷新现状：成功/失败、多少仓库、走哪条路径、数据截至几点。
     *
     * 诊断页最上面放它，是为了回答「我到底刷成功过没有」——
     * 只贴线路探测结果时，用户和我们都只能靠猜。
     */
    suspend fun refreshSummary(): String {
        val st = _refreshState.value
        val count = _repos.value.size
        val asOf = _dataAsOf.value
        val status = when {
            st.isRefreshing -> "进行中"
            st.error != null -> "失败（${st.error!!::class.simpleName}）"
            st.via.isBlank() -> "尚未刷新"
            else -> "成功"
        }
        return buildString {
            append("上次刷新：$status · 列表 $count 个 · via=${st.via.ifBlank { "—" }}")
            if (asOf > 0L) append(" · 数据截至 ${formatClock(asOf)}")
            st.notice?.let { append("\n提示：$it") }
        }
    }

    private fun formatClock(ms: Long): String =
        java.time.Instant.ofEpochMilli(ms)
            .atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm"))

    // ---- Step 6：自定义仓库 / 关键词 ----

    /** 添加自定义监控仓库；会先打一次 REST 验证真实存在并取 databaseId。 */
    suspend fun addCustomRepo(input: String): Repo {
        val (owner, name) = parseFullName(input)
            ?: throw IllegalArgumentException("请输入 owner/name 格式，例如 owner/repo")
        val existing = _repos.value.firstOrNull {
            it.fullName.equals("$owner/$name", ignoreCase = true)
        }
        if (existing != null) {
            if (!existing.isStarred) setStarred(existing.databaseId, true)
            val custom = existing.copy(isCustom = true)
            dao.upsertCustomRepo(custom.toCustomEntity())
            _repos.value = _repos.value.map { if (it.databaseId == custom.databaseId) custom else it }
            return custom
        }

        val dto = network.rest.getRepo(owner, name)
        val custom = dto.toRepo(isStarred = true, isCustom = true)
        dao.upsertCustomRepo(custom.toCustomEntity())
        dao.upsertStarred(custom.toStarredEntity())
        _repos.value = (_repos.value + custom)
            .distinctBy { it.databaseId }
            .sortedByDescending { it.pushedAt.orEmpty() }
        return custom
    }

    /** 发现页「加入监控」：搜索结果已是真实仓库，不必再花一次 REST 验证。 */
    suspend fun addDiscoveredRepo(repo: Repo) {
        if (_repos.value.any { it.databaseId == repo.databaseId }) return
        val custom = repo.copy(isStarred = true, isCustom = true, lastCheckedAt = System.currentTimeMillis())
        dao.upsertCustomRepo(custom.toCustomEntity())
        dao.upsertStarred(custom.toStarredEntity())
        _repos.value = (_repos.value + custom)
            .distinctBy { it.databaseId }
            .sortedByDescending { it.pushedAt.orEmpty() }
    }

    suspend fun removeCustomRepo(databaseId: Long) {
        dao.deleteCustomRepo(databaseId)
        dao.deleteStarred(databaseId)
        val staysInSeed = seed.any { it.databaseId == databaseId }
        _repos.value = _repos.value.mapNotNull { repo ->
            when (repo.databaseId) {
                databaseId -> if (staysInSeed) repo.copy(isCustom = false, isStarred = false) else null
                else -> repo
            }
        }
    }

    suspend fun addKeyword(input: String) {
        val keyword = normalizeKeyword(input)
        require(keyword.isNotBlank()) { "关键词不能为空" }
        dao.upsertKeyword(WatchKeywordEntity(keyword = keyword))
    }

    suspend fun removeKeyword(keyword: String) = dao.deleteKeyword(keyword)

    // ---- 分组标签 ----

    /** 新建分组；同名直接复用，避免手点两次或重复导入产生两个同名组。 */
    suspend fun addGroup(name: String, color: Long, muted: Boolean = false): RepoGroup {
        val clean = name.trim().take(24)
        require(clean.isNotBlank()) { "分组名不能为空" }
        dao.groupByName(clean)?.let { return it.toDomain() }
        val entity = RepoGroupEntity(name = clean, color = color, muted = muted)
        return dao.upsertGroup(entity).let { entity.copy(id = it).toDomain() }
    }

    suspend fun setGroupMuted(id: Long, muted: Boolean) = dao.setGroupMuted(id, muted)

    /** 删组先清成员关系，避免留下指向不存在分组的孤儿记录。 */
    suspend fun deleteGroup(id: Long) {
        dao.clearMembersOfGroup(id)
        dao.deleteGroup(id)
    }

    /** 整组替换某仓库的标签（导入/批量编辑用）。 */
    suspend fun setRepoGroups(databaseId: Long, groupIds: Set<Long>) {
        dao.clearMembersOfRepo(databaseId)
        groupIds.forEach { dao.addGroupMember(RepoGroupMemberEntity(databaseId, it)) }
    }

    /** 单个标签开关；UI 里点彩色 chip 调它。 */
    suspend fun toggleRepoGroup(databaseId: Long, groupId: Long) {
        if (dao.groupIdsOf(databaseId).contains(groupId)) {
            dao.removeGroupMember(databaseId, groupId)
        } else {
            dao.addGroupMember(RepoGroupMemberEntity(databaseId, groupId))
        }
    }

    /**
     * 导出订阅列表：收藏 + 自定义仓库、分组（含颜色/静音）、仓库的分组归属、关键词。
     * 内置种子不导出——它们是应用自带的，换机后会有新版种子，不该把旧清单固化进去。
     */
    suspend fun exportSubscriptions(): String = withContext(Dispatchers.IO) {
        val groupEntities = dao.allGroups()
        val groupNames = groupEntities.associateBy({ it.id }, { it.name })
        val members = dao.observeGroupMembers().first()
        val ids = dao.allStarredIds().toSet() + dao.allCustomRepos().map { it.databaseId }
        val byId = _repos.value.associateBy { it.databaseId }
        val repos = ids.mapNotNull { id ->
            byId[id]?.let { repo ->
                BackupRepo(
                    databaseId = id,
                    fullName = repo.fullName,
                    owner = repo.owner,
                    name = repo.name,
                    nodeId = repo.nodeId,
                    avatarUrl = repo.avatarUrl,
                    defaultBranch = repo.defaultBranch,
                    groups = members.filter { it.databaseId == id }
                        .mapNotNull { groupNames[it.groupId] },
                )
            }
        }
        val backup = SubscriptionBackup(
            exportedAt = System.currentTimeMillis(),
            groups = groupEntities.map { BackupGroup(it.name, it.color, it.muted) },
            repos = repos,
            keywords = dao.observeKeywords().first().map { it.keyword },
        )
        BACKUP_JSON.encodeToString(backup)
    }

    /**
     * 导入订阅列表：**合并**而非覆盖，本机已有数据不动。
     *
     * - 分组按名称匹配（大小写不敏感），同名组沿用本机现有颜色和静音设置。
     *   理由：换机后自增 id 一定不同，而用户认得的是名字；本机设置优先，避免
     *   导入一份旧备份把刚调好的静音状态改回去。
     * - 仓库按 databaseId 匹配，已存在的只补分组关系，不重复插入。
     * - 缺 databaseId / fullName 的条目跳过并计数，不让一条坏数据毁掉整次导入。
     */
    suspend fun importSubscriptions(json: String): ImportSummary = withContext(Dispatchers.IO) {
        val backup = runCatching { BACKUP_JSON.decodeFromString<SubscriptionBackup>(json) }
            .getOrElse { throw IllegalArgumentException("备份文件无法解析，确认是本应用导出的 JSON", it) }
        require(backup.format == SubscriptionBackup.FORMAT) {
            "不是 SourceRadar 订阅备份（格式标记：${backup.format}）"
        }

        var groupsAdded = 0
        var reposAdded = 0
        var keywordsAdded = 0
        var skipped = 0

        val groupIdsByName = dao.allGroups().associateBy({ it.name.lowercase(Locale.ROOT) }, { it.id }).toMutableMap()
        for (g in backup.groups) {
            val key = g.name.trim().lowercase(Locale.ROOT)
            if (key.isBlank()) { skipped++; continue }
            if (groupIdsByName.containsKey(key)) continue
            val entity = RepoGroupEntity(
                name = g.name.trim().take(24),
                color = g.color.takeIf { it != 0L } ?: RepoGroup.DEFAULT_COLOR,
                muted = g.muted,
            )
            val id = dao.upsertGroup(entity)
            groupIdsByName[key] = id
            groupsAdded++
        }

        val knownKeywords = dao.observeKeywords().first().map { it.keyword }.toMutableSet()
        for (k in backup.keywords) {
            val normalized = normalizeKeyword(k)
            if (normalized.isBlank() || normalized in knownKeywords) { skipped++; continue }
            dao.upsertKeyword(WatchKeywordEntity(keyword = normalized))
            knownKeywords += normalized
            keywordsAdded++
        }

        for (r in backup.repos) {
            val fullName = r.fullName.trim().ifBlank {
                listOf(r.owner.trim(), r.name.trim()).filter { it.isNotBlank() }.joinToString("/")
            }
            val owner = r.owner.trim().ifBlank { fullName.substringBefore('/', fullName) }
            val name = r.name.trim().ifBlank { fullName.substringAfter('/', fullName) }
            if (r.databaseId <= 0L || !fullName.contains('/') || owner.isBlank() || name.isBlank()) {
                skipped++
                continue
            }
            val existing = _repos.value.firstOrNull { it.databaseId == r.databaseId }
            val repo = existing?.copy(isStarred = true, isCustom = true) ?: Repo(
                databaseId = r.databaseId,
                nodeId = r.nodeId?.ifBlank { null },
                owner = owner,
                name = name,
                fullName = fullName,
                htmlUrl = "https://github.com/$fullName",
                avatarUrl = r.avatarUrl?.ifBlank { null },
                defaultBranch = r.defaultBranch.ifBlank { "main" },
                isStarred = true,
                isCustom = true,
                lastCheckedAt = System.currentTimeMillis(),
            )
            if (existing == null) reposAdded++
            dao.upsertCustomRepo(repo.toCustomEntity())
            dao.upsertStarred(repo.toStarredEntity())
            for (gn in r.groups) {
                val gid = groupIdsByName[gn.trim().lowercase(Locale.ROOT)] ?: continue
                dao.addGroupMember(RepoGroupMemberEntity(repo.databaseId, gid))
            }
            _repos.value = (_repos.value.filterNot { it.databaseId == repo.databaseId } + repo)
                .distinctBy { it.databaseId }
                .sortedByDescending { it.pushedAt.orEmpty() }
        }

        ImportSummary(groupsAdded, reposAdded, keywordsAdded, skipped)
    }

    private fun RepoGroupEntity.toDomain() = RepoGroup(
        id = id,
        name = name,
        color = color,
        muted = muted,
        createdAt = createdAt,
    )

    // ---- Step 6：topic 增量发现 ----

    /** 通过独立的 search 配额找新增仓库；结果去重内置种子、自定义和已收藏项。 */
    suspend fun discover(input: String, mode: DiscoverMode): List<Repo> {
        val term = normalizeSearchTerm(input, mode)
        require(term.isNotBlank()) { "请输入 topic 或关键词" }

        val settingsSnapshot = settings.settingsFlow.first()
        val sinceMillis = settingsSnapshot.lastDiscoverAt.takeIf { it > 0L }
            ?: System.currentTimeMillis() - SEVEN_DAYS
        val since = LocalDate.ofInstant(Instant.ofEpochMilli(sinceMillis), ZoneOffset.UTC).toString()
        val query = when (mode) {
            DiscoverMode.TOPIC -> "topic:$term pushed:>$since"
            DiscoverMode.KEYWORD -> "$term pushed:>$since"
        }

        val result = network.search.search(query)
        // 只有请求成功才推进水位线；限流/断网时保留旧水位，下次不漏仓库。
        settings.markDiscovered()

        val knownIds = _repos.value.map { it.databaseId }.toSet()
        val knownNames = _repos.value.map { it.fullName.lowercase(Locale.ROOT) }.toSet()
        return result.items
            .map { it.toRepo(isStarred = false, isCustom = false) }
            .filter { it.databaseId !in knownIds }
            .filter { it.fullName.lowercase(Locale.ROOT) !in knownNames }
            .distinctBy { it.databaseId }
    }

    private fun refreshTargets(): List<Repo> {
        val extra = _repos.value.filter { it.isCustom || it.isStarred }
        return (seed + extra).distinctBy { it.databaseId }
    }

    /** 按 databaseId 合并远端结果；404 落 LOST 灰卡，不删卡片。 */
    private fun mergeRemote(remote: List<Repo>, lostIds: Set<Long>) {
        val byId = remote.associateBy { it.databaseId }.toMutableMap()
        // 一条都没拿到 = 整轮失败。此时「没出现在 remote 里」只说明这次没查到，
        // 不说明仓库失联；批量标 isOffline 会把整屏卡片刷成灰色角标，
        // 用户会以为数据坏了，而实际只是这一轮网络没通。
        val nothingFetched = remote.isEmpty() && lostIds.isEmpty()
        val merged = _repos.value.map { local ->
            val fresh = byId.remove(local.databaseId)
            when {
                fresh != null -> fresh.copy(
                    isStarred = local.isStarred,
                    isCustom = local.isCustom || fresh.isCustom,
                )
                local.databaseId in lostIds -> local.copy(linkedState = LinkedState.LOST, isOffline = false)
                nothingFetched -> local // 整轮没通：保持上次状态，别乱标
                else -> local.copy(isOffline = true) // 部分失败：保留 stale + 角标
            }
        } + byId.values
        val kept = merged.filter { keepInList(it) }
        val hidden = merged.size - kept.size
        if (hidden > 0) {
            Log.d(TAG, "相关性过滤隐藏了 $hidden 个与 cenc 取流无关的仓库")
        }
        _repos.value = kept.sortedByDescending { it.pushedAt.orEmpty() }
    }

    /**
     * 用仓库列表就地合成发布事件。
     *
     * 什么时候需要：快照里没有 `releases` 段（老版本扫描器产出的缓存），或者本轮
     * 刷新只走到 REST/GraphQL。这时候 `Repo.latestReleaseTag` 是有的，够拼出一张
     * 「有版本号、没有 notes」的卡片 —— 总比「有新版」页面一片空白强。
     */
    private fun synthesizeEvents(repos: List<Repo>): List<ReleaseEvent> = repos
        .filter { !it.latestReleaseTag.isNullOrBlank() && !it.latestReleasePublishedAt.isNullOrBlank() }
        .map { repo ->
            val tag = repo.latestReleaseTag.orEmpty()
            ReleaseEvent(
                databaseId = repo.databaseId,
                fullName = repo.fullName,
                owner = repo.owner,
                avatar = repo.avatarUrl,
                tag = tag,
                publishedAt = repo.latestReleasePublishedAt,
                body = null,
                htmlUrl = "https://github.com/${repo.fullName}/releases/tag/$tag",
                isNew = repo.latestReleaseTag != null && repo.status() == RepoStatus.NEW_VERSION,
            )
        }
        .sortedByDescending { it.publishedAt.orEmpty() }

    /**
     * 列表准入：用户主动加的（收藏 / 自定义）一律保留，其余必须过相关性规则。
     * 只靠 RelevanceFilter 会让「用户自己加了个 TVBox 源」也被吞掉，那是不对的。
     */
    private fun keepInList(repo: Repo): Boolean =
        repo.isStarred || repo.isCustom || RelevanceFilter.matches(repo)

    private fun CustomRepoEntity.toRepo() = Repo(
        databaseId = databaseId,
        nodeId = nodeId,
        owner = owner,
        name = name,
        fullName = fullName,
        htmlUrl = "https://github.com/$fullName",
        avatarUrl = avatarUrl,
        defaultBranch = defaultBranch,
        isStarred = true,
        isCustom = true,
        lastCheckedAt = addedAt,
    )

    private fun Repo.toCustomEntity() = CustomRepoEntity(
        databaseId = databaseId,
        nodeId = nodeId,
        owner = owner,
        name = name,
        fullName = fullName,
        avatarUrl = avatarUrl,
        defaultBranch = defaultBranch,
    )

    private fun Repo.toStarredEntity() = StarredRepoEntity(
        databaseId = databaseId,
        nodeId = nodeId,
        owner = owner,
        name = name,
        fullName = fullName,
        avatarUrl = avatarUrl,
        defaultBranch = defaultBranch,
    )

    private fun RepoRestDto.toRepo(isStarred: Boolean, isCustom: Boolean) = Repo(
        databaseId = id,
        nodeId = node_id.ifBlank { null },
        owner = full_name.substringBefore('/'),
        name = name,
        fullName = full_name,
        description = description,
        htmlUrl = html_url,
        avatarUrl = owner?.avatar_url,
        stargazerCount = stargazers_count,
        forkCount = forks_count,
        language = language,
        defaultBranch = default_branch.ifBlank { "main" },
        pushedAt = pushed_at,
        linkedState = LinkedState.LINKED,
        isStarred = isStarred,
        isCustom = isCustom,
        isOffline = false,
        lastCheckedAt = System.currentTimeMillis(),
    )

    private fun parseFullName(input: String): Pair<String, String>? {
        val value = input.trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .trim('/')
            .removeSuffix(".git")
        val parts = value.split('/')
        if (parts.size != 2) return null
        val owner = parts[0]
        val name = parts[1]
        if (!owner.matches(REPO_PART) || !name.matches(REPO_PART)) return null
        return owner to name
    }

    /** 解析情报快照的 generated_at（形如 2026-11-28T15:01:00+08:00）；失败返回 null。 */
    private fun parseIsoMillis(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        return try {
            OffsetDateTime.parse(text).toInstant().toEpochMilli()
        } catch (t: Throwable) {
            null
        }
    }

    private fun normalizeKeyword(input: String): String = input.trim()
        .lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9 ._-]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(40)

    private fun normalizeSearchTerm(input: String, mode: DiscoverMode): String {
        val pattern = if (mode == DiscoverMode.TOPIC) "[^a-z0-9_.-]" else "[^a-z0-9 ._-]"
        return input.trim()
            .lowercase(Locale.ROOT)
            .replace(Regex(pattern), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(60)
    }

    companion object {
        private const val TAG = "SR_Catalog"
        private const val SEVEN_DAYS = 7L * 24 * 60 * 60 * 1000
        /** 冷启动自动刷新的最小间隔；手动下拉不受限。 */
        private const val AUTO_REFRESH_WINDOW_MS = 30L * 60 * 1000
        private val REPO_PART = Regex("^[A-Za-z0-9_.-]{1,100}$")
        /**
         * 备份 JSON 要给人看的（可能被手工编辑），所以 prettyPrint + 写全默认值；
         * ignoreUnknownElements 让以后加字段时新备份仍能被旧版 App 读入。
         */
        private val BACKUP_JSON = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
            prettyPrint = true
        }

        @Volatile
        private var instance: RepoCatalogRepository? = null

        fun get(context: Context): RepoCatalogRepository =
            instance ?: synchronized(this) {
                instance ?: RepoCatalogRepository(context).also { instance = it }
            }
    }
}
