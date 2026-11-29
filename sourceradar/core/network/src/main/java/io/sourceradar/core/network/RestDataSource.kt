package io.sourceradar.core.network

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** REST 响应 DTO。可空性按 GitHub 实际返回：description / language 可为 null。 */
@Serializable
data class RepoRestDto(
    val id: Long,
    val node_id: String,
    val name: String,
    val full_name: String,
    val description: String? = null,
    val html_url: String,
    val stargazers_count: Int = 0,
    val forks_count: Int = 0,
    val language: String? = null,
    val pushed_at: String? = null,
    val default_branch: String = "main",
    val owner: OwnerDto? = null,
)

@Serializable
data class OwnerDto(val avatar_url: String? = null)

/** 最新 Release 的轻量摘要：只取 tag 与发布时间，供匿名 REST 降级判定「新版」。 */
@Serializable
data class LatestReleaseDto(
    val tag_name: String = "",
    val published_at: String? = null,
)

/** 单次结果：要么拿到 DTO，要么拿到 sealed error（供退避判断）。 */
private sealed interface FetchResult<out T> {
    data class Ok<T>(val value: T) : FetchResult<T>
    data class Err(val error: ApiError) : FetchResult<Nothing>
}

/**
 * REST 数据源：逐个 GET /repos/{owner}/{repo}。
 * 每次调用前必须过 coreGate —— 这里在花 core 配额（匿名 60/h，token 5000/h；304 不计）。
 */
class RestDataSource(
    private val client: OkHttpClient,
    private val coreGate: RateGate,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    /**
     * 取单个仓库元数据。404 → ApiError.NotFound；失败不抛原始异常，统一成 sealed error。
     *
     * 全部 REST 调用都在 [Dispatchers.IO] 上跑：调用链是 viewModelScope（Main）→
     * 这里 `execute()` 同步阻塞 → `NetworkOnMainThreadException`，会被统一映射成
     * 「网络不可用」，把真实原因彻底盖住。v1.0.8 修。
     */
    suspend fun getRepo(owner: String, name: String): RepoRestDto =
        withContext(Dispatchers.IO) { getRepoBlocking(owner, name) }

    private suspend fun getRepoBlocking(owner: String, name: String): RepoRestDto {
        val request = Request.Builder()
            .url("https://api.github.com/repos/$owner/$name")
            .build()

        var attempt = 0
        while (true) {
            // 花配额：REST core GET /repos/{o}/{r}，304 不计入。退避重试时才重新扣。
            coreGate.acquire()
            val result = fetchOnce<RepoRestDto>(request)
            when (result) {
                is FetchResult.Ok -> return result.value
                is FetchResult.Err -> {
                    val err = result.error
                    if (err is ApiError.SecondaryLimit && attempt < MAX_BACKOFF) {
                        val backoff = 1000L * (1L shl attempt) // 1s, 2s, 4s
                        Log.w(TAG, "secondary rate limit，指数退避 ${backoff}ms（第 ${attempt + 1} 次）")
                        attempt++
                        delay(backoff) // 在 suspend 上下文里，不在 use lambda 内
                    } else {
                        throw err
                    }
                }
            }
        }
    }

    /**
     * 取最新 Release 的 tag 与发布时间。匿名 REST 降级时用它补上 GraphQL 才有的
     * `latestReleasePublishedAt`，否则「新版」 badge 与筛选在匿名态永远不成立。
     * 仓库没有 Release（404）返回 null，不视为失联；限流/网络错误抛 sealed error。
     */
    suspend fun getLatestRelease(owner: String, name: String): LatestReleaseDto? =
        withContext(Dispatchers.IO) { getLatestReleaseBlocking(owner, name) }

    private suspend fun getLatestReleaseBlocking(owner: String, name: String): LatestReleaseDto? {
        val request = Request.Builder()
            .url("https://api.github.com/repos/$owner/$name/releases/latest")
            .build()
        var attempt = 0
        while (true) {
            coreGate.acquire()
            when (val result = fetchOnce<LatestReleaseDto>(request)) {
                is FetchResult.Ok -> return result.value
                is FetchResult.Err -> {
                    val err = result.error
                    if (err is ApiError.NotFound) return null // 没有 Release ≠ 仓库失联
                    if (err is ApiError.SecondaryLimit && attempt < MAX_BACKOFF) {
                        val backoff = 1000L * (1L shl attempt)
                        Log.w(TAG, "secondary rate limit，指数退避 ${backoff}ms")
                        attempt++
                        delay(backoff)
                    } else {
                        throw err
                    }
                }
            }
        }
    }

    /** 纯同步执行 + 解析，delay 留给调用方在 suspend 上下文里处理。 */
    private inline fun <reified T> fetchOnce(request: Request): FetchResult<T> {
        val response: Response = try {
            client.newCall(request).execute()
        } catch (t: Throwable) {
            return FetchResult.Err(ApiErrorMapper.fromException(t))
        }
        return response.use { resp ->
            ApiErrorMapper.fromResponse(resp)?.let { return@use FetchResult.Err(it) }
            val body = resp.body?.string().orEmpty()
            try {
                FetchResult.Ok(json.decodeFromString<T>(body))
            } catch (t: Throwable) {
                FetchResult.Err(ApiError.Network(t))
            }
        }
    }

    private companion object {
        const val TAG = "SR_REST"
        const val MAX_BACKOFF = 2 // 最多 2 次指数退避
    }
}
