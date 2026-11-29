package io.sourceradar.core.network

/**
 * 一次额度观测。三个资源独立记录：GitHub 的 core / search / GraphQL 不共享同一个桶。
 *
 * limit 为 null 表示本次响应没有给出上限（例如 GraphQL 查询只返回 remaining / resetAt）；
 * cost 只对 GraphQL 有意义，表示刚刚这次查询花掉的 points。
 */
data class RateLimitBucket(
    val limit: Int? = null,
    val remaining: Int? = null,
    val resetEpochSec: Long? = null,
    val cost: Int? = null,
)

data class RateLimitSnapshot(
    val capturedAt: Long = System.currentTimeMillis(),
    val authenticated: Boolean = false,
    val core: RateLimitBucket? = null,
    val search: RateLimitBucket? = null,
    val graphql: RateLimitBucket? = null,
    /** 采样来源：REST / search / GraphQL / rate_limit。 */
    val source: String = "",
)
