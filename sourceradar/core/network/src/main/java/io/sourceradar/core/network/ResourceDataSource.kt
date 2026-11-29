package io.sourceradar.core.network

import android.util.Log
import io.sourceradar.core.model.CommitDetail
import io.sourceradar.core.model.CommitFile
import io.sourceradar.core.model.ConfigFile
import io.sourceradar.core.model.ConfigKind
import io.sourceradar.core.model.ReleaseAsset
import io.sourceradar.core.model.ReleaseInfo
import io.sourceradar.core.model.RepoResources
import io.sourceradar.core.model.classifyAsset
import io.sourceradar.core.model.detectAbi
import io.sourceradar.core.model.filterCommitTitles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

// ---- REST DTO：可空性按 GitHub 实际返回 ----

@Serializable
data class ReleaseAssetDto(
    val name: String,
    val size: Long = 0L,
    val content_type: String? = null,
    val browser_download_url: String,
)

@Serializable
data class ReleaseDto(
    val tag_name: String,
    val published_at: String? = null,
    val body: String? = null,
    val html_url: String = "",
    val assets: List<ReleaseAssetDto> = emptyList(),
)

@Serializable
data class TreeEntryDto(val path: String, val type: String = "blob")

@Serializable
data class TreeDto(
    val tree: List<TreeEntryDto> = emptyList(),
    val truncated: Boolean = false,
)

@Serializable
data class CommitDto(val message: String = "")

@Serializable
data class CommitItemDto(val commit: CommitDto = CommitDto())

// ---- 「发布详情」「提交详情」用：快照里只有摘要，点开时按需拉全文 ----

@Serializable
data class ReleaseFullDto(
    val tag_name: String = "",
    val name: String? = null,
    val published_at: String? = null,
    val body: String? = null,
    val html_url: String = "",
    val assets: List<ReleaseAssetDto> = emptyList(),
)

@Serializable
data class GitPersonDto(val name: String? = null, val date: String? = null)

@Serializable
data class GitCommitDto(val message: String = "", val author: GitPersonDto? = null)

@Serializable
data class CommitUserDto(val login: String? = null)

@Serializable
data class CommitStatsDto(val additions: Int = 0, val deletions: Int = 0)

@Serializable
data class CommitFileDto(
    val filename: String = "",
    val additions: Int = 0,
    val deletions: Int = 0,
    val status: String = "",
)

@Serializable
data class CommitFullDto(
    val sha: String = "",
    val commit: GitCommitDto = GitCommitDto(),
    val author: CommitUserDto? = null,
    val stats: CommitStatsDto? = null,
    val files: List<CommitFileDto> = emptyList(),
)

private sealed interface LoadResult<out T> {
    data class Ok<T>(val value: T) : LoadResult<T>
    data class Err(val error: ApiError) : LoadResult<Nothing>
}

/**
 * 详情页资源数据源。
 *
 * 花配额说明（都是 REST core，匿名 60/h、token 5000/h，304 不计）：
 *  - 最近 3 个 Release：1 次 GET /releases?per_page=3
 *  - 仓库文件树：1 次 GET /git/trees/HEAD?recursive=1（可能有几十 KB，但只算 1 次请求）
 *  - 最近 8 条 commit：1 次 GET /commits?per_page=8
 * 合计一次详情加载 ≤3 次 core 请求。详情页按用户主动打开才加载，不做后台轮询。
 */
class ResourceDataSource(
    private val client: OkHttpClient,
    private val coreGate: RateGate,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {

    suspend fun load(owner: String, name: String): RepoResources = withContext(Dispatchers.IO) {
        loadBlocking(owner, name)
    }

    /**
     * 真正干活的部分。**必须跑在 IO 线程**。
     *
     * v1.0.7 之前这里是直接在调用方线程上 `execute()` 的，而调用链是
     * `viewModelScope.launch`（Main）→ loadResources → 这里，于是三次请求全部
     * 抛 `NetworkOnMainThreadException`，被 `fromException` 统一包成
     * `ApiError.Network` → 详情页永远显示「当前网络不可用，下载链接未加载」。
     * 跟网络一点关系都没有 —— 和 Accept 那个 bug 一样，是「看起来像网络问题」的代码问题。
     */
    private suspend fun loadBlocking(owner: String, name: String): RepoResources {
        var firstError: ApiError? = null

        // 花配额：GET /releases?per_page=3（core）
        val releases = fetch<List<ReleaseDto>>("https://api.github.com/repos/$owner/$name/releases?per_page=3")
        val releasesOk = when (releases) {
            is LoadResult.Ok -> releases.value.map(::mapRelease)
            is LoadResult.Err -> { firstError = releases.error; emptyList() }
        }

        // 花配额：GET /git/trees/HEAD?recursive=1（core）。HEAD 免 URL 编码，避开分支含 / 的问题。
        val tree = fetch<TreeDto>("https://api.github.com/repos/$owner/$name/git/trees/HEAD?recursive=1")
        val (configFiles, truncated) = when (tree) {
            is LoadResult.Ok -> mapConfigs(tree.value)
            is LoadResult.Err -> { if (firstError == null) firstError = tree.error; emptyList<ConfigFile>() to false }
        }

        // 花配额：GET /commits?per_page=8（core）
        val commits = fetch<List<CommitItemDto>>("https://api.github.com/repos/$owner/$name/commits?per_page=8")
        val titles = when (commits) {
            is LoadResult.Ok -> filterCommitTitles(commits.value.map { it.commit.message })
            is LoadResult.Err -> { if (firstError == null) firstError = commits.error; emptyList() }
        }

        return RepoResources(
            releases = releasesOk,
            configFiles = configFiles,
            treeTruncated = truncated,
            commitTitles = titles,
            loadedAt = System.currentTimeMillis(),
            error = firstError?.let(::describeError),
        )
    }

    /**
     * 单个 Release 的完整信息（notes 全文 + 下载产物）。1 次 core 请求。
     *
     * 快照里的 notes 被扫描器截断到 320 字，而且完全没有 assets ——
     * 「查看发布详情」要能看全、要能下载，只能按需再拉一次。
     * tag 为空时退化成 `/releases/latest`。
     */
    suspend fun loadRelease(owner: String, name: String, tag: String): ReleaseInfo =
        withContext(Dispatchers.IO) {
            val url = HttpUrl.Builder()
                .scheme("https").host("api.github.com")
                .addPathSegment("repos").addPathSegment(owner).addPathSegment(name)
                .addPathSegment("releases")
                .apply {
                    if (tag.isBlank()) {
                        addPathSegment("latest")
                    } else {
                        addPathSegment("tags")
                        addPathSegment(tag)
                    }
                }
                .build()
                .toString()
            when (val result = fetch<ReleaseFullDto>(url)) {
                is LoadResult.Ok -> mapRelease(
                    ReleaseDto(
                        tag_name = result.value.tag_name.ifBlank { tag },
                        published_at = result.value.published_at,
                        body = result.value.body,
                        html_url = result.value.html_url,
                        assets = result.value.assets,
                    ),
                )
                is LoadResult.Err -> throw result.error
            }
        }

    /** 单条提交的完整信息（message 全文 + 改动文件）。1 次 core 请求。 */
    suspend fun loadCommit(owner: String, name: String, sha: String): CommitDetail =
        withContext(Dispatchers.IO) {
            val url = HttpUrl.Builder()
                .scheme("https").host("api.github.com")
                .addPathSegment("repos").addPathSegment(owner).addPathSegment(name)
                .addPathSegment("commits").addPathSegment(sha)
                .build()
                .toString()
            when (val result = fetch<CommitFullDto>(url)) {
                is LoadResult.Ok -> {
                    val dto = result.value
                    val message = dto.commit.message.trim()
                    val lines = message.lines()
                    CommitDetail(
                        sha = dto.sha.ifBlank { sha },
                        title = lines.firstOrNull()?.trim().orEmpty(),
                        body = lines.drop(1).joinToString("\n").trim().ifBlank { null },
                        message = message,
                        author = dto.commit.author?.name ?: dto.author?.login,
                        date = dto.commit.author?.date,
                        additions = dto.stats?.additions ?: 0,
                        deletions = dto.stats?.deletions ?: 0,
                        files = dto.files.take(MAX_COMMIT_FILES).map { f ->
                            CommitFile(
                                path = f.filename,
                                additions = f.additions,
                                deletions = f.deletions,
                                status = f.status,
                            )
                        },
                    )
                }
                is LoadResult.Err -> throw result.error
            }
        }

    private fun describeError(error: ApiError): String = when (error) {
        is ApiError.RateLimited -> "额度用尽，稍后恢复"
        ApiError.SecondaryLimit -> "请求过于频繁，请稍候"
        ApiError.Unauthorized -> "Token 已失效，资源加载受限"
        ApiError.NotFound -> "仓库已失联"
        // 带上具体异常名：以前这里一律写「网络不可用」，结果把一个
        // NetworkOnMainThreadException 伪装成网络故障，白查了好几轮。
        is ApiError.Network -> "请求失败（${error.throwable.javaClass.simpleName}）"
        is ApiError.Http -> "服务异常（${error.code}）"
    }

    private fun mapRelease(dto: ReleaseDto): ReleaseInfo = ReleaseInfo(
        tagName = dto.tag_name,
        publishedAt = dto.published_at,
        body = dto.body,
        htmlUrl = dto.html_url,
        assets = dto.assets.map { asset ->
            ReleaseAsset(
                name = asset.name,
                size = asset.size,
                contentType = asset.content_type,
                downloadUrl = asset.browser_download_url,
                kind = classifyAsset(asset.name),
                abi = detectAbi(asset.name),
            )
        },
    )

    private fun mapConfigs(tree: TreeDto): Pair<List<ConfigFile>, Boolean> {
        val configs = tree.tree
            .filter { it.type == "blob" && it.path.lowercase().endsWith(".json") }
            .map { entry ->
                val lower = entry.path.lowercase()
                val kind = when {
                    lower.contains("config") || lower.contains("subscribe") ||
                        lower.contains("sub") || !lower.contains('/') -> ConfigKind.SUBSCRIPTION
                    lower.endsWith(".json") -> ConfigKind.DATA
                    else -> ConfigKind.UNKNOWN
                }
                ConfigFile(entry.path, kind)
            }
            .sortedByDescending { it.kind == ConfigKind.SUBSCRIPTION }
            .take(10)
        return configs to tree.truncated
    }

    /** 带 coreGate + secondary limit 退避的 GET + JSON 解析。 */
    private suspend inline fun <reified T> fetch(url: String): LoadResult<T> {
        val request = Request.Builder().url(url).build()
        var attempt = 0
        while (true) {
            // 花配额：每次真实 GET 都是一次 core 请求；304 由 OkHttp Cache 处理不计额度。
            coreGate.acquire()
            val result: LoadResult<T> = try {
                val response: Response = client.newCall(request).execute()
                response.use { resp ->
                    ApiErrorMapper.fromResponse(resp)?.let { LoadResult.Err(it) }
                        ?: try {
                            LoadResult.Ok(json.decodeFromString<T>(resp.body?.string().orEmpty()))
                        } catch (t: Throwable) {
                            LoadResult.Err(ApiError.Network(t))
                        }
                }
            } catch (t: Throwable) {
                LoadResult.Err(ApiErrorMapper.fromException(t))
            }

            val err = (result as? LoadResult.Err)?.error
            if (err is ApiError.SecondaryLimit && attempt < MAX_BACKOFF) {
                val backoff = 1000L * (1L shl attempt)
                Log.w(TAG, "secondary rate limit，退避 ${backoff}ms")
                attempt++
                delay(backoff)
            } else {
                return result
            }
        }
    }

    private companion object {
        const val TAG = "SR_Resources"
        const val MAX_BACKOFF = 2
        /** 提交详情里最多列这么多个改动文件，再多对「看内容」没有帮助。 */
        const val MAX_COMMIT_FILES = 20
    }
}
