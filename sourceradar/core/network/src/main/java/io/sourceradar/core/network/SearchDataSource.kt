package io.sourceradar.core.network

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

@Serializable
data class RepoSearchDto(
    val total_count: Int = 0,
    val items: List<RepoRestDto> = emptyList(),
)

private sealed interface SearchResult {
    data class Ok(val dto: RepoSearchDto) : SearchResult
    data class Err(val error: ApiError) : SearchResult
}

/**
 * topic / 关键词增量发现。search 是独立配额，绝不能走 coreGate：
 * 匿名 10/min、token 30/min，本地 RateGate 统一按 25/min 串行化，避免 secondary limit。
 */
class SearchDataSource(
    private val client: OkHttpClient,
    private val searchGate: RateGate,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    /** 搜索也在 IO 线程上跑：发现页的「网络不可用，请检查连接后重试」就是主线程阻塞导致的。 */
    suspend fun search(query: String, perPage: Int = 10): RepoSearchDto =
        withContext(Dispatchers.IO) { searchBlocking(query, perPage) }

    private suspend fun searchBlocking(query: String, perPage: Int): RepoSearchDto {
        require(query.isNotBlank()) { "搜索词不能为空" }
        val url = HttpUrl.Builder()
            .scheme("https")
            .host("api.github.com")
            .addPathSegment("search")
            .addPathSegment("repositories")
            .addQueryParameter("q", query)
            .addQueryParameter("sort", "updated")
            .addQueryParameter("order", "desc")
            .addQueryParameter("per_page", perPage.coerceIn(1, 20).toString())
            .build()
        val request = Request.Builder().url(url).build()

        var attempt = 0
        while (true) {
            searchGate.acquire()
            when (val result = fetchOnce(request)) {
                is SearchResult.Ok -> return result.dto
                is SearchResult.Err -> {
                    val err = result.error
                    if (err is ApiError.SecondaryLimit && attempt < MAX_BACKOFF) {
                        val backoff = 1000L * (1L shl attempt)
                        Log.w(TAG, "search 二级限流，退避 ${backoff}ms")
                        attempt++
                        delay(backoff)
                    } else {
                        throw err
                    }
                }
            }
        }
    }

    private fun fetchOnce(request: Request): SearchResult {
        val response: Response = try {
            client.newCall(request).execute()
        } catch (t: Throwable) {
            return SearchResult.Err(ApiErrorMapper.fromException(t))
        }
        return response.use { resp ->
            ApiErrorMapper.fromResponse(resp)?.let { return@use SearchResult.Err(it) }
            val body = resp.body?.string().orEmpty()
            try {
                SearchResult.Ok(json.decodeFromString<RepoSearchDto>(body))
            } catch (t: Throwable) {
                SearchResult.Err(ApiError.Network(t))
            }
        }
    }

    private companion object {
        const val TAG = "SR_Search"
        const val MAX_BACKOFF = 2
    }
}
