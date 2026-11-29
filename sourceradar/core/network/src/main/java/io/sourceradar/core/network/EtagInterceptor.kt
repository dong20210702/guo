package io.sourceradar.core.network

import android.util.Log
import okhttp3.Interceptor
import okhttp3.Response

/**
 * ETag / 304 记账拦截器（REST GET 路径）。
 *
 * 机制：OkHttp 的 Cache(10MB) 负责真正的 If-None-Match 条件请求与本地缓存命中；
 * 这个拦截器只做两件事：
 *  1) 保证 GET 请求带上 Accept（GitHub 需要对等 header 才稳定返回 ETag）；
 *  2) 观测 304 与 cache hit，打 debug log —— 304 不计入 GitHub rate limit，
 *     "没变化 = 零成本" 在 REST 路径上是真的，日志用于验证这一点。
 *
 * 注意：GraphQL 是 POST，OkHttp Cache 不接管，这个拦截器对 GraphQL client 不适用。
 */
class EtagInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        // 只补默认值，**绝不能覆盖调用方显式设置的 Accept**。
        // 情报快照要的是 application/vnd.github.raw（让 contents API 直接吐文件内容）；
        // 这里若无条件 header("Accept", "application/vnd.github+json")，就会把它改回去，
        // 于是拿到的是「文件元数据 JSON」（name/path/sha/content…）而不是文件本身。
        // 更糟的是那份 JSON 能被 FeedDto 成功反序列化成 repos 全空的空快照 ——
        // 快照路径从此静默失效、退回逐仓库 REST，表现就是「一直网络不可用」。
        val tagged = if (request.method == "GET" && request.header("Accept") == null) {
            request.newBuilder().header("Accept", "application/vnd.github+json").build()
        } else request

        val response = chain.proceed(tagged)

        when {
            // OkHttp 在 application interceptor 层会把条件请求的 304 合成本地缓存 200，
            // 因此这里必须同时看 networkResponse.code，不能只看 response.code。
            response.code == 304 || response.networkResponse?.code == 304 ->
                Log.d(TAG, "304 未变更 · 零额度消耗: ${tagged.url.encodedPath}")
            response.cacheResponse != null -> Log.d(TAG, "Cache 命中 · 零请求: ${tagged.url.encodedPath}")
        }
        return response
    }

    private companion object { const val TAG = "SR_ETag" }
}
