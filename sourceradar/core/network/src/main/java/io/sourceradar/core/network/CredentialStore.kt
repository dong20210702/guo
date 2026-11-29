package io.sourceradar.core.network

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val Context.tokenDataStore by preferencesDataStore(name = "sourceradar_token")

/**
 * Token 持久化。只存 token，不存任何仓库数据。
 * 拦截器运行在 OkHttp 线程，不能 suspend，因此额外维护一个 @Volatile 镜像供同步读取。
 */
class CredentialStore(context: Context) {
    private val appContext = context.applicationContext
    private val key = stringPreferencesKey("github_token")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var cachedToken: String? = null

    val tokenFlow: Flow<String?> = appContext.tokenDataStore.data.map { it[key]?.takeIf { t -> t.isNotBlank() } }

    init {
        scope.launch { tokenFlow.collect { cachedToken = it } }
    }

    /** 供 OkHttp 拦截器同步读取。 */
    fun currentToken(): String? = cachedToken

    suspend fun save(token: String) {
        val trimmed = token.trim()
        appContext.tokenDataStore.edit { it[key] = trimmed }
        cachedToken = trimmed.ifBlank { null }
    }

    suspend fun clear() {
        appContext.tokenDataStore.edit { it.remove(key) }
        cachedToken = null
    }
}
