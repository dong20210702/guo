package io.sourceradar.core.network

import okhttp3.Interceptor
import okhttp3.Response

/**
 * REST 响应额度头观测。只读取 header，不消费 body，也不改变缓存行为；
 * 真正决定 304 / Cache 零成本的是 EtagInterceptor + OkHttp Cache。
 */
class RateLimitInterceptor(private val monitor: RateLimitMonitor) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        monitor.observeRest(response)
        return response
    }
}
