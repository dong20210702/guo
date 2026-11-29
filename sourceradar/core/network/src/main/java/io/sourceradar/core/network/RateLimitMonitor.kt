package io.sourceradar.core.network

import okhttp3.Response

/**
 * 额度观测总线。core:network 不依赖 core:data，因此只暴露一个简单的 listener。
 * core:data 在装配仓库时注册落库回调，把每次 REST / search / GraphQL 响应里的
 * X-RateLimit-* 头或 GraphQL rateLimit 字段记成本地样本。
 */
class RateLimitMonitor {
    @Volatile
    private var listener: ((RateLimitSnapshot) -> Unit)? = null

    fun setListener(value: ((RateLimitSnapshot) -> Unit)?) {
        listener = value
    }

    fun emit(snapshot: RateLimitSnapshot) {
        listener?.invoke(snapshot)
    }

    /** 从任意 REST 响应头里取 X-RateLimit-*；无所需 header 时静默跳过。 */
    fun observeRest(response: Response) {
        val limit = response.header("X-RateLimit-Limit")?.toIntOrNull()
        val remaining = response.header("X-RateLimit-Remaining")?.toIntOrNull()
        val reset = response.header("X-RateLimit-Reset")?.toLongOrNull()
        if (limit == null && remaining == null && reset == null) return

        val resource = response.header("X-RateLimit-Resource")
            ?.lowercase()
            ?.takeIf { it == "core" || it == "search" || it == "graphql" }
            ?: if (response.request.url.encodedPath.contains("/search/")) "search" else "core"

        val bucket = RateLimitBucket(limit = limit, remaining = remaining, resetEpochSec = reset)
        val authenticated = (limit ?: 0) > ANONYMOUS_CORE_LIMIT
        emit(
            RateLimitSnapshot(
                authenticated = authenticated,
                core = bucket.takeIf { resource == "core" },
                search = bucket.takeIf { resource == "search" },
                graphql = bucket.takeIf { resource == "graphql" },
                source = "REST/$resource",
            ),
        )
    }

    companion object {
        private const val ANONYMOUS_CORE_LIMIT = 60
    }
}
