package io.sourceradar.core.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
data class RateLimitDto(val resources: ResourcesDto)

@Serializable
data class ResourcesDto(
    val core: LimitDto,
    val search: LimitDto,
    val graphql: LimitDto? = null,
)

@Serializable
data class LimitDto(val limit: Int, val remaining: Int, val reset: Long)

/** Token 测试结果。 */
data class TokenCheck(
    val valid: Boolean,
    val coreRemaining: Int = 0,
    val coreLimit: Int = 0,
    val graphqlRemaining: Int? = null,
    val error: ApiError? = null,
)

/**
 * 测试 token：GET /rate_limit。
 * 这里在花配额：/rate_limit 本身不计费（GitHub 明确说明），但能读到真实剩余额度。
 */
class TokenVerifier(
    private val client: OkHttpClient,
    private val rateMonitor: RateLimitMonitor? = null,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    fun check(): TokenCheck = try {
        val request = Request.Builder().url("https://api.github.com/rate_limit").build()
        client.newCall(request).execute().use { resp ->
            ApiErrorMapper.fromResponse(resp)?.let {
                return TokenCheck(valid = false, error = it)
            }
            val body = resp.body?.string().orEmpty()
            val dto = json.decodeFromString<RateLimitDto>(body)
            // 没带 token 时 limit=60；带了 token 通常 5000，用 limit 判断是否生效
            val valid = dto.resources.core.limit > 60
            rateMonitor?.emit(
                RateLimitSnapshot(
                    authenticated = valid,
                    core = dto.resources.core.toBucket(),
                    search = dto.resources.search.toBucket(),
                    graphql = dto.resources.graphql?.toBucket(),
                    source = "rate_limit",
                ),
            )
            TokenCheck(
                valid = valid,
                coreRemaining = dto.resources.core.remaining,
                coreLimit = dto.resources.core.limit,
                graphqlRemaining = dto.resources.graphql?.remaining,
            )
        }
    } catch (t: Throwable) {
        TokenCheck(valid = false, error = ApiErrorMapper.fromException(t))
    }

    private fun LimitDto.toBucket() = RateLimitBucket(
        limit = limit,
        remaining = remaining,
        resetEpochSec = reset,
    )
}
