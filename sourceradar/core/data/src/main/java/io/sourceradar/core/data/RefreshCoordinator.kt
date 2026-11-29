package io.sourceradar.core.data

import android.util.Log
import io.sourceradar.core.model.LinkedState
import io.sourceradar.core.model.Repo
import io.sourceradar.core.network.ApiError
import io.sourceradar.core.network.CredentialStore
import io.sourceradar.core.network.FeedDataSource
import io.sourceradar.core.network.GraphqlDataSource
import io.sourceradar.core.network.RestDataSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import java.time.Instant

/** 一次刷新的结果。error 非空时顶部显示细提示条，不打断用户。 */
data class RefreshOutcome(
    val repos: List<Repo>,
    val lostIds: Set<Long>,
    val via: String, // "feed" / "feed+rest" / "graphql" / "rest"
    val updatedAt: Long = System.currentTimeMillis(),
    val error: ApiError? = null,
    val gqlCost: Int? = null,
    val gqlRemaining: Int? = null,
    /** 匿名配额保护：本轮因 20 个上限未请求、保持本地快照的仓库 id。 */
    val skippedIds: Set<Long> = emptySet(),
    /** 本轮实际请求的仓库数（用于 UI 透明提示「本次 20/N」）。 */
    val requestedCount: Int = 0,
    /** 目标总数，仅 skippedIds 非空时有意义。 */
    val targetCount: Int = 0,
    /** 本轮从情报快照拿到的仓库数；0 表示快照不可用、走了纯 GitHub 路径。 */
    val feedCount: Int = 0,
    /** 情报快照的生成时间（扫描器时区已换算为北京时间字符串），UI 显示「情报截至」。 */
    val feedGeneratedAt: String? = null,
    /**
     * 快照成功、但快照未覆盖的仓库刷新失败。
     *
     * **不能塞进 [error]**：快照成功说明网络是通的、列表里那几十个仓库都是刚从
     * 远端拿的最新情报，这时候顶部弹一条「网络不可用，显示缓存数据」是在说谎，
     * 用户的判断会变成「这 App 连不上网、全是假数据」。降级成温和提示。
     */
    val partialFailure: String? = null,
    /** 快照里的发布事件流（已按 published_at 倒序），首页「有新版」直接渲染它。 */
    val releaseEvents: List<io.sourceradar.core.model.ReleaseEvent> = emptyList(),
    /**
     * 本轮相比上一轮快照**新增**的仓库数（guo 管道的增量发现结果）。
     * 只在本地已有旧快照时统计；首次安装无法判断哪些是「本轮新发现」，记 0。
     */
    val newRepoCount: Int = 0,
)

/**
 * 刷新编排，三条路径按优先级：
 *
 *  1. **情报快照**（[FeedDataSource]）：一次 GET 拿全部被扫描仓库的元数据 + 命中关键词的提交。
 *     1 次请求替代 N×2 次核心请求，匿名配额压力基本消失。失败不影响后续。
 *  2. **GraphQL 批量**：有 token 时一次查剩余节点，花 points 不花 core。
 *  3. **REST 逐仓库**：无 token 且快照不可用时兜底，受 20 个窗口轮转保护。
 *
 * 快照未覆盖的仓库（内置种子里那些不在扫描范围的）仍走 2/3，所以是「并入」不是「替换」。
 * Token 失效（401/403）时清空 token 并降级 REST，符合「Token 失效回退匿名」。
 */
class RefreshCoordinator(
    private val credentials: CredentialStore,
    private val rest: RestDataSource,
    private val graphql: GraphqlDataSource,
    private val settings: SettingsStore,
    private val feedSource: FeedDataSource,
    private val feedSnapshot: FeedSnapshot,
) {
    suspend fun refresh(seeds: List<Repo>, current: List<Repo>): RefreshOutcome {
        // 第一条路径：情报快照。拿不到就静默让位，不把错误塞给 UI。
        tryRefreshFeed(seeds, current)?.let { return it }
        return refreshViaGithub(seeds, current)
    }

    /**
     * 情报快照路径。返回 null 表示「快照不可用」，调用方退回 GitHub 路径。
     *
     * 快照只覆盖被扫描的仓库，剩余目标（内置种子里的 TVBox 类仓库）交给
     * [refreshViaGithub] 处理，仍受匿名 20 个上限保护。
     */
    private suspend fun tryRefreshFeed(seeds: List<Repo>, current: List<Repo>): RefreshOutcome? {
        // 先读旧快照：既作新鲜度下限，又用来算「本轮新发现几个仓库」。
        // 必须在 feedSnapshot.write 之前拿，写完之后新旧就是同一份了。
        val previous = feedSnapshot.read()
        val feed = try {
            // 把本地缓存的时间点当新鲜度下限：jsDelivr 的 @main 有十几小时缓存，
            // 竞速时可能先回一条旧货。不设这个下限，一次网络抖动就会把
            // 刚拿到的 15:35 快照换成 15:01 的，列表看起来「退回去了」。
            feedSource.fetch(notOlderThan = previous?.feed?.generatedAt)
        } catch (e: ApiError) {
            Log.w(TAG, "情报快照不可用(${e::class.simpleName})，退回逐仓库刷新")
            return null
        }
        // guo 管道每轮用 search API 增量发现（单轮最多 3 个，总量闸门 60），
        // 结果 increments 写进 config.discovered_repos，但快照 stats 里没有这个数。
        // 用新旧快照的 id 差集算，App 侧零额外请求；首次安装（无旧快照）记 0，
        // 否则会把整份快照都当成「本轮新发现」，反而误导。
        val previousIds = previous?.feed?.repos?.map { it.id }?.toSet().orEmpty()
        val newRepoCount = if (previous == null) 0 else feed.repos.count { it.id !in previousIds }
        val currentById = current.associateBy { it.databaseId }
        val covered = feed.repos.mapNotNull { it.toRepo(currentById[it.id]) }
        if (covered.isEmpty()) {
            Log.w(TAG, "情报快照为空或字段不兼容，退回逐仓库刷新")
            return null
        }
        feedSnapshot.write(feed)

        val coveredIds = covered.map { it.databaseId }.toSet()
        val lostIds = covered
            .filter { it.linkedState == LinkedState.LOST }
            .map { it.databaseId }
            .toSet()

        // 快照没覆盖的目标才走 GitHub，避免重复请求已经在快照里的仓库
        val uncovered = seeds.filter { it.databaseId !in coveredIds }
        val restOutcome = if (uncovered.isEmpty()) null else refreshViaGithub(uncovered, current)

        return RefreshOutcome(
            repos = covered + restOutcome?.repos.orEmpty(),
            lostIds = lostIds + restOutcome?.lostIds.orEmpty(),
            via = if (restOutcome == null) "feed" else "feed+${restOutcome.via}",
            // 快照已经成功，error 恒为 null；剩余仓库的失败降级成 partialFailure
            error = null,
            gqlCost = restOutcome?.gqlCost,
            gqlRemaining = restOutcome?.gqlRemaining,
            skippedIds = restOutcome?.skippedIds.orEmpty(),
            requestedCount = restOutcome?.requestedCount ?: 0,
            targetCount = restOutcome?.targetCount ?: 0,
            feedCount = covered.size,
            feedGeneratedAt = feed.generatedAt,
            releaseEvents = feed.releases.mapNotNull { it.toReleaseEvent() },
            newRepoCount = newRepoCount,
            partialFailure = restOutcome?.error?.let {
                val n = restOutcome.targetCount
                if (n > 0) "另有 $n 个仓库本轮未更新，已保留上次结果" else "部分仓库本轮未更新"
            },
        )
    }

    /** 有 token 走 GraphQL 一次批量查；无 token 自动降级 REST 逐仓库查。 */
    private suspend fun refreshViaGithub(seeds: List<Repo>, current: List<Repo>): RefreshOutcome {
        val token = credentials.currentToken()
        return if (!token.isNullOrBlank()) {
            try {
                refreshViaGraphql(seeds, current)
            } catch (e: ApiError.Unauthorized) {
                // Token 失效：清 token、回退匿名 REST。UI 会显示「Token 已失效」。
                Log.w(TAG, "GraphQL 401/403，清空 token 并降级 REST")
                credentials.clear()
                refreshViaRest(seeds, current, forcedError = ApiError.Unauthorized)
            } catch (e: ApiError) {
                // GraphQL 限流等：也降级 REST，但把错误带给 UI
                Log.w(TAG, "GraphQL 刷新失败(${e::class.simpleName})，降级 REST")
                refreshViaRest(seeds, current, forcedError = e)
            }
        } else {
            refreshViaRest(seeds, current)
        }
    }

    /**
     * 批量：一次 GraphQL 请求查所有带 nodeId 的 seed 节点。
     *
     * 情报快照带来的仓库只有 databaseId、没有 nodeId，无法进 GraphQL。
     * 它们单独走 REST 补，并且**绝不参与** lostIds 判定 —— 否则「没查过」会被
     * 误判成「查不到 = 已失联」，把一堆正常仓库刷成灰卡。
     */
    private suspend fun refreshViaGraphql(seeds: List<Repo>, current: List<Repo>): RefreshOutcome {
        val withNode = seeds.filter { !it.nodeId.isNullOrBlank() }
        val withoutNode = seeds.filter { it.nodeId.isNullOrBlank() }
        val nodeIds = withNode.mapNotNull { it.nodeId }.take(MAX_IDS)
        if (nodeIds.isEmpty()) throw ApiError.Unauthorized // 没有 nodeId 无法走 GraphQL，降级

        val batch = graphql.batchStatus(nodeIds)
        val currentById = current.associateBy { it.databaseId }

        // 远端返回的仓库（按 databaseId 合并，保留本地收藏态与头像）
        val updated = batch.repos.map { s ->
            val local = currentById[s.databaseId]
            Repo(
                databaseId = s.databaseId,
                nodeId = local?.nodeId ?: seeds.firstOrNull { it.databaseId == s.databaseId }?.nodeId,
                owner = s.nameWithOwner.substringBefore('/'),
                name = s.name,
                fullName = s.nameWithOwner,
                description = s.description,
                htmlUrl = "https://github.com/${s.nameWithOwner}",
                avatarUrl = local?.avatarUrl,
                stargazerCount = s.stargazerCount,
                language = s.language,
                defaultBranch = local?.defaultBranch ?: "main",
                pushedAt = s.pushedAt,
                latestReleaseTag = s.latestReleaseTag ?: local?.latestReleaseTag,
                latestReleasePublishedAt = s.latestReleasePublishedAt ?: local?.latestReleasePublishedAt,
                linkedState = LinkedState.LINKED,
                isStarred = local?.isStarred ?: false,
                isCustom = local?.isCustom ?: false,
                isOffline = false,
                lastCheckedAt = System.currentTimeMillis(),
                // GraphQL 不返回情报字段，沿用本地快照，别在刷新时把 hits 清空
                hitCount = local?.hitCount ?: 0,
                p0Count = local?.p0Count ?: 0,
                gapDays = local?.gapDays,
                latestCommitMessage = local?.latestCommitMessage,
                hitCommits = local?.hitCommits.orEmpty(),
            )
        }

        // nodes 里缺失的 seed → 404/删库/私有化 → LOST（不删卡片）
        val returnedIds = batch.repos.map { it.databaseId }.toSet()
        // 只统计真正查过的 id，无 nodeId 的那些不在本路径里，不参与失联判定
        val queriedIds = withNode.map { it.databaseId }.toSet()
        val lostIds = queriedIds - returnedIds

        // 无 nodeId 的（来自情报快照）用 REST 补；失败只标离线，不标失联
        val restOutcome = if (withoutNode.isEmpty()) null else refreshViaRest(withoutNode, current)

        return RefreshOutcome(
            repos = updated + restOutcome?.repos.orEmpty(),
            lostIds = lostIds + restOutcome?.lostIds.orEmpty(),
            via = "graphql",
            gqlCost = batch.cost,
            gqlRemaining = batch.remaining,
            error = restOutcome?.error,
            skippedIds = restOutcome?.skippedIds.orEmpty(),
            requestedCount = restOutcome?.requestedCount ?: 0,
            targetCount = restOutcome?.targetCount ?: 0,
        )
    }

    /**
     * 降级：逐个 REST GET。
     *
     * 匿名配额保护：每仓库 2 次 core 请求（/repos + /releases/latest），
     * 匿名只有 60/h，因此单轮最多请求 [MAX_REST_PER_REFRESH] 个仓库（40 次，留 20 次余量）。
     * 用持久化游标轮转：本轮刷 [start, start+window)，下轮从末尾继续，保证所有仓库最终都能刷到。
     * 窗口外的仓库不请求、不标离线、不标失联，保持本地快照原样。
     */
    private suspend fun refreshViaRest(
        seeds: List<Repo>,
        current: List<Repo>,
        forcedError: ApiError? = null,
    ): RefreshOutcome = coroutineScope {
        val currentById = current.associateBy { it.databaseId }
        val lostIds = mutableSetOf<Long>()
        var firstError: ApiError? = forcedError

        // ---- 匿名配额保护：窗口切片 + 游标轮转 ----
        val total = seeds.size
        val cursor = settings.settingsFlow.first().restRefreshCursor
        val start = if (total == 0) 0 else (cursor.coerceAtLeast(0) % total)
        val window = if (total <= MAX_REST_PER_REFRESH) {
            seeds
        } else {
            // 环形取窗口：从 start 起取 N 个，越过尾部回到头部
            (0 until MAX_REST_PER_REFRESH).map { seeds[(start + it) % total] }
        }
        val windowIds = window.map { it.databaseId }.toSet()
        // 推进游标到本轮窗口末尾，下轮从新起点继续（即使本轮部分失败也推进，避免卡死）
        if (total > 0) {
            settings.setRestCursor((start + window.size) % total)
        }
        val skipped = if (total > MAX_REST_PER_REFRESH) {
            seeds.filter { it.databaseId !in windowIds }.map { it.databaseId }.toSet()
        } else emptySet()

        // 并发受 coreGate 的 Mutex 串行化约束，不会 burst；这里 async 只是等待 IO
        val updated = window.map { seed ->
            async {
                try {
                    // 花配额：REST core GET /repos/{o}/{r}
                    val dto = rest.getRepo(seed.owner, seed.name)
                    // 匿名态没有 GraphQL 的 latestRelease 字段，补一条轻量 Release 摘要。
                    // 否则 status() 拿不到 publishedAt，「新版」badge 与筛选永远不成立。
                    // 失败只影响这一个字段，不丢仓库元数据；404（无 Release）返回 null。
                    val release = try {
                        rest.getLatestRelease(seed.owner, seed.name)
                    } catch (e: ApiError) {
                        Log.w(TAG, "Release 摘要补全失败(${e::class.simpleName})，保留本地快照: ${seed.fullName}")
                        null
                    }
                    val local = currentById[seed.databaseId]
                    Repo(
                        databaseId = dto.id,
                        nodeId = dto.node_id.ifBlank { seed.nodeId },
                        owner = dto.full_name.substringBefore('/'),
                        name = dto.name,
                        fullName = dto.full_name,
                        description = dto.description,
                        htmlUrl = dto.html_url,
                        avatarUrl = dto.owner?.avatar_url ?: local?.avatarUrl,
                        stargazerCount = dto.stargazers_count,
                        language = dto.language,
                        defaultBranch = dto.default_branch.ifBlank { local?.defaultBranch ?: "main" },
                        pushedAt = dto.pushed_at,
                        // Release 摘要已在上面补拉；失败/无 Release 时退回本地快照
                        latestReleaseTag = release?.tag_name?.ifBlank { null }
                            ?: local?.latestReleaseTag ?: seed.latestReleaseTag,
                        latestReleasePublishedAt = release?.published_at ?: local?.latestReleasePublishedAt,
                        linkedState = LinkedState.LINKED,
                        isStarred = local?.isStarred ?: false,
                        isCustom = local?.isCustom ?: false,
                        isOffline = false,
                        lastCheckedAt = System.currentTimeMillis(),
                        // REST 不返回情报字段，沿用本地快照：刷新元数据不该把命中记录冲掉
                        hitCount = local?.hitCount ?: 0,
                        p0Count = local?.p0Count ?: 0,
                        gapDays = local?.gapDays,
                        latestCommitMessage = local?.latestCommitMessage,
                        hitCommits = local?.hitCommits.orEmpty(),
                    )
                } catch (e: ApiError.NotFound) {
                    lostIds.add(seed.databaseId)
                    currentById[seed.databaseId]?.copy(linkedState = LinkedState.LOST, isOffline = false)
                        ?: seed.copy(linkedState = LinkedState.LOST, isOffline = false)
                } catch (e: ApiError) {
                    synchronized(this) { if (firstError == null) firstError = e }
                    // 网络错误：用 Stale 数据 + 离线角标，不丢卡片
                    currentById[seed.databaseId]?.copy(isOffline = true)
                        ?: seed.copy(isOffline = true)
                }
            }
        }.awaitAll().filterNotNull().toMutableList()

        // 窗口外的仓库：用当前内存快照回填，保持列表完整且不误标离线/失联。
        // mergeRemote 会再按 isStarred/isCustom 修正本地状态，这里只保证不丢卡片。
        skipped.forEach { id ->
            if (windowIds.contains(id)) return@forEach
            val local = currentById[id]
            if (local != null && updated.none { it.databaseId == id }) updated.add(local)
        }

        RefreshOutcome(
            repos = updated,
            lostIds = lostIds.toSet(),
            via = "rest",
            error = firstError,
            skippedIds = skipped,
            requestedCount = window.size,
            targetCount = total,
        )
    }

    private companion object {
        const val TAG = "SR_Refresh"
        const val MAX_IDS = 100
        /** 匿名单次刷新最多请求的仓库数：每仓库 2 次 core 请求，20×2=40，给详情页/发现留 20 次余量。 */
        const val MAX_REST_PER_REFRESH = 20
    }
}
