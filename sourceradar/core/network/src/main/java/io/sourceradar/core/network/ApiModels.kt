package io.sourceradar.core.network

import java.time.Instant

/**
 * 错误分类——用 sealed class，禁止在 UI 里用字符串 contains 判断。
 * Step 2 的拦截器会把 HTTP/异常码映射到这里；Step 1 先定义真实类型，供后续层引用。
 */
sealed class ApiError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** 主配额耗尽。resetAt 来自 X-RateLimit-Reset。UI 显示「额度用尽，xx:xx 恢复」。 */
    data class RateLimited(val resetAt: Instant) : ApiError("primary rate limit exceeded")

    /** 二级限流：body 含 "secondary rate limit"。指数退避，最多 2 次。 */
    data object SecondaryLimit : ApiError("secondary rate limit")

    /** 401/403 坏 token：清 token、回退匿名、提示「Token 已失效」。 */
    data object Unauthorized : ApiError("bad credentials")

    /** 404：仓库删除或私有化 → 落 LinkedState.LOST。 */
    data object NotFound : ApiError("not found")

    /** 网络不可达：用 Stale 数据 + 角标，不打断用户。 */
    data class Network(val throwable: Throwable) : ApiError("network unavailable", throwable)

    /** 其它 HTTP 错误，保留 code 便于排查。 */
    data class Http(val code: Int, val body: String) : ApiError("http $code")
}

/** Token 打码：只打前 4 后 4，绝不整串进日志。 */
fun maskToken(token: String): String = when {
    token.length <= 8 -> "****"
    else -> token.take(4) + "…" + token.takeLast(4)
}
