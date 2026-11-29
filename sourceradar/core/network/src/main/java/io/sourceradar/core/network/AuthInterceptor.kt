package io.sourceradar.core.network

import android.util.Log
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Token 拦截器：有 token 就注入 Authorization: Bearer，没有就匿名跑。
 * 日志里 token 只打前 4 后 4，绝不整串。
 */
class AuthInterceptor(private val credentials: CredentialStore) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val token = credentials.currentToken()
        val request = if (token.isNullOrBlank()) {
            chain.request()
        } else {
            Log.d(TAG, "注入 Authorization: Bearer ${maskToken(token)}")
            chain.request().newBuilder()
                .header("Authorization", "Bearer $token")
                .build()
        }
        return chain.proceed(request)
    }

    private companion object { const val TAG = "SR_Auth" }
}
