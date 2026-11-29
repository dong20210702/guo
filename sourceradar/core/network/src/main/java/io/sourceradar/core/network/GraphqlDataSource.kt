package io.sourceradar.core.network

import android.util.Log
import com.apollographql.apollo.ApolloClient
import com.apollographql.apollo.api.ApolloResponse
import io.sourceradar.core.network.generated.BatchRepoStatusQuery
import java.time.Instant

/**
 * GraphQL 数据源：批量查收藏仓库状态。
 *
 * 前提：必须带 token（GraphQL 不接受匿名）。调用方负责在无 token 时降级 REST。
 * GraphQL 是 POST，OkHttp Cache 不接管 —— 不在这一层设计缓存正确性。
 * 每次都把 rateLimit{cost remaining resetAt} 打进 debug log，实测预算。
 */
class GraphqlDataSource(
    private val apollo: ApolloClient,
    private val rateMonitor: RateLimitMonitor? = null,
) {

    data class BatchResult(
        val repos: List<RepoStatus>,
        val cost: Int?,
        val remaining: Int?,
        val resetAt: String?,
    )

    data class RepoStatus(
        val databaseId: Long,
        val name: String,
        val nameWithOwner: String,
        val description: String?,
        val stargazerCount: Int,
        val pushedAt: String?,
        val language: String?,
        val isArchived: Boolean,
        val latestReleaseTag: String?,
        val latestReleasePublishedAt: String?,
    )

    /**
     * 一次请求批量查最多 100 个仓库 —— 花的是 GraphQL points（按节点数，约 100+ points）。
     * 不是 search 配额，也不是 core 请求数。
     */
    suspend fun batchStatus(nodeIds: List<String>): BatchResult {
        require(nodeIds.isNotEmpty()) { "nodeIds 不能为空" }
        require(nodeIds.size <= MAX_IDS) { "单次最多 $MAX_IDS 个 id" }

        // 花配额：GraphQL points（按节点数计费），一次请求批量查
        val response: ApolloResponse<BatchRepoStatusQuery.Data> =
            apollo.query(BatchRepoStatusQuery(ids = nodeIds)).execute()

        val data = response.data
        if (data == null) {
            val err = response.errors?.firstOrNull()
            Log.w(TAG, "GraphQL 返回错误: ${err?.message ?: "未知错误"}")
            throw ApiError.Unauthorized // token 失效或权限问题，由上层降级匿名
        }

        val rl = data.rateLimit
        Log.d(TAG, "GraphQL rateLimit: cost=${rl?.cost} remaining=${rl?.remaining} resetAt=${rl?.resetAt}")
        if (rl != null) {
            rateMonitor?.emit(
                RateLimitSnapshot(
                    authenticated = true,
                    graphql = RateLimitBucket(
                        remaining = rl.remaining,
                        resetEpochSec = runCatching { Instant.parse(rl.resetAt).epochSecond }.getOrNull(),
                        cost = rl.cost,
                    ),
                    source = "GraphQL",
                ),
            )
        }

        val repos = data.nodes.mapNotNull { node ->
            val repo = node?.onRepository ?: return@mapNotNull null
            // 404/删库时 nodes 对应位置为 null 或 __typename != Repository，上层按缺失落 LOST
            RepoStatus(
                databaseId = repo.databaseId?.toLong() ?: return@mapNotNull null,
                name = repo.name,
                nameWithOwner = repo.nameWithOwner,
                description = repo.description,
                stargazerCount = repo.stargazerCount,
                pushedAt = repo.pushedAt?.toString(),
                language = repo.primaryLanguage?.name,
                isArchived = repo.isArchived,
                latestReleaseTag = repo.latestRelease?.tagName,
                latestReleasePublishedAt = repo.latestRelease?.publishedAt?.toString(),
            )
        }
        return BatchResult(
            repos = repos,
            cost = rl?.cost,
            remaining = rl?.remaining,
            resetAt = rl?.resetAt?.toString(),
        )
    }

    private companion object {
        const val TAG = "SR_GQL"
        const val MAX_IDS = 100
    }
}
