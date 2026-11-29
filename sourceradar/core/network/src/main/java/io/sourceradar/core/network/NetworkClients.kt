package io.sourceradar.core.network

import android.content.Context
import android.util.Log
import com.apollographql.apollo.ApolloClient
import com.apollographql.apollo.api.http.HttpRequest
import com.apollographql.apollo.network.http.HttpInterceptor
import com.apollographql.apollo.network.http.HttpInterceptorChain
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Token 注入器（Apollo 侧）。Apollo 4.x 的默认 HttpEngine 不直接吃 OkHttpClient，
 * 因此用 HttpInterceptor 动态读 token —— token 失效/更换时无需重建 client。
 */
private class ApolloAuthInterceptor(private val credentials: CredentialStore) : HttpInterceptor {
    override suspend fun intercept(request: HttpRequest, chain: HttpInterceptorChain): com.apollographql.apollo.api.http.HttpResponse {
        val token = credentials.currentToken()
        val tagged = if (token.isNullOrBlank()) {
            request
        } else {
            Log.d("SR_Auth", "GraphQL 注入 Bearer ${maskToken(token)}")
            request.newBuilder().addHeader("Authorization", "Bearer $token").build()
        }
        return chain.proceed(tagged)
    }
}

/**
 * 两个 client 分工明确：
 *  - restClient：GET，走 OkHttp Cache(10MB) + ETag，304 零成本；带 AuthInterceptor。
 *  - apolloClient：GraphQL POST，默认引擎无 Cache（OkHttp Cache 不接管 POST），靠本地时间窗 + rateLimit 记账。
 */
object NetworkClients {

    fun restClient(
        context: Context,
        credentials: CredentialStore,
        rateMonitor: RateLimitMonitor,
    ): OkHttpClient {
        val cacheDir = File(context.applicationContext.cacheDir, "sr_http_cache")
        return OkHttpClient.Builder()
            .cache(Cache(cacheDir, 10L * 1024 * 1024))
            .addInterceptor(AuthInterceptor(credentials))
            .addInterceptor(EtagInterceptor())
            .addInterceptor(RateLimitInterceptor(rateMonitor))
            // connect 12 秒：给信号边缘的 DNS + TLS 留够时间，但也不至于让用户干等半分钟
            .connectTimeout(12, TimeUnit.SECONDS)
            // read 30 秒是「两次数据包之间」的间隔，不是总时长 ——
            // 慢网只要还在吐字节就一直等，详情页的资源 JSON 才两三百 KB，够用
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 第三方 CDN / 反代专用 client：**故意不挂 AuthInterceptor**。
     * 情报快照的备用链路在 jsDelivr，若复用 restClient 会把用户 token 发给 CDN。
     * 也不挂 RateLimitInterceptor —— 这里不计 GitHub 配额。
     *
     * 超时口径同 [restClient]：首包 8 秒由调用方控制，body 传输靠 readTimeout。
     */
    fun cdnClient(): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

    fun apolloClient(credentials: CredentialStore): ApolloClient =
        ApolloClient.Builder()
            .serverUrl("https://api.github.com/graphql")
            .addHttpInterceptor(ApolloAuthInterceptor(credentials))
            .build()
}
