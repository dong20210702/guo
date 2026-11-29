package io.sourceradar.core.network

import okhttp3.Response
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max

/**
 * 把 HTTP 响应归类到 sealed ApiError。禁止在 UI 用字符串 contains 判断。
 * 只依据 status code + X-RateLimit-Reset，不靠 body 文案（除 secondary limit 外）。
 */
object ApiErrorMapper {

    fun fromResponse(response: Response): ApiError? {
        if (response.isSuccessful) return null
        // peekBody 不消费响应体，避免同一 response 被多处读取时抛 IllegalStateException
        val peeked = runCatching { response.peekBody(2048).string() }.getOrDefault("")
        return when (response.code) {
            401, 403 -> when {
                peeked.contains("secondary rate limit", ignoreCase = true) -> ApiError.SecondaryLimit
                // GitHub 的主配额耗尽也可能返回 403（不是只有 429），必须按 header 判定。
                response.header("X-RateLimit-Remaining") == "0" -> ApiError.RateLimited(resetInstant(response))
                else -> ApiError.Unauthorized
            }
            404 -> ApiError.NotFound
            429 -> ApiError.RateLimited(resetInstant(response))
            else -> ApiError.Http(response.code, peeked.take(500))
        }
    }

    fun fromException(t: Throwable): ApiError = ApiError.Network(t)

    private fun resetInstant(response: Response): Instant {
        val reset = response.header("X-RateLimit-Reset")?.toLongOrNull()
            ?: response.header("Retry-After")?.toLongOrNull()
        return reset?.let { epochSec ->
            Instant.ofEpochSecond(max(epochSec, System.currentTimeMillis() / 1000L + 1))
        } ?: Instant.now().plusSeconds(60)
    }

    /** 把 resetAt 格式化为 HH:mm，供顶部细提示条显示「额度用尽，xx:xx 恢复」。 */
    fun formatReset(resetAt: Instant): String =
        DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
            .withZone(java.time.ZoneId.systemDefault())
            .format(resetAt)
}
