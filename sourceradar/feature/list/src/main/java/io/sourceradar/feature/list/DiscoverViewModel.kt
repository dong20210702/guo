package io.sourceradar.feature.list

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.sourceradar.core.data.DiscoverMode
import io.sourceradar.core.data.RepoCatalogRepository
import io.sourceradar.core.model.Repo
import io.sourceradar.core.network.ApiError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DiscoverUiState(
    val query: String = "",
    val mode: DiscoverMode = DiscoverMode.TOPIC,
    val keywords: List<String> = emptyList(),
    val loading: Boolean = false,
    val results: List<Repo> = emptyList(),
    val addedIds: Set<Long> = emptySet(),
    val error: String? = null,
    val hasSearched: Boolean = false,
    val lastDiscoverAt: Long = 0L,
)

/** topic / 关键词增量发现。search 走独立配额，结果只展示真正的新仓库。 */
class DiscoverViewModel(app: Application) : AndroidViewModel(app) {
    private val catalog = RepoCatalogRepository.get(app)

    private val _query = MutableStateFlow("")
    private val _mode = MutableStateFlow(DiscoverMode.TOPIC)
    private val _loading = MutableStateFlow(false)
    private val _results = MutableStateFlow<List<Repo>>(emptyList())
    private val _addedIds = MutableStateFlow<Set<Long>>(emptySet())
    private val _error = MutableStateFlow<String?>(null)
    private val _hasSearched = MutableStateFlow(false)

    private val lastDiscoverAt = catalog.settings.settingsFlow.map { it.lastDiscoverAt }

    private data class InputState(
        val lastDiscoverAt: Long,
        val keywords: List<String>,
        val query: String,
        val mode: DiscoverMode,
        val loading: Boolean,
    )

    private data class ResultState(
        val results: List<Repo>,
        val addedIds: Set<Long>,
        val error: String?,
        val hasSearched: Boolean,
    )

    private val inputs = combine(lastDiscoverAt, catalog.keywords, _query, _mode, _loading) {
        a, b, c, d, e -> InputState(a, b, c, d, e)
    }

    private val outputs = combine(_results, _addedIds, _error, _hasSearched) {
        a, b, c, d -> ResultState(a, b, c, d)
    }

    val uiState: StateFlow<DiscoverUiState> = combine(inputs, outputs) { input, output ->
        DiscoverUiState(
            lastDiscoverAt = input.lastDiscoverAt,
            keywords = input.keywords,
            query = input.query,
            mode = input.mode,
            loading = input.loading,
            results = output.results,
            addedIds = output.addedIds,
            error = output.error,
            hasSearched = output.hasSearched,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DiscoverUiState())

    fun onQueryChange(value: String) { _query.value = value }

    fun onModeChange(value: DiscoverMode) { _mode.value = value }

    fun pickKeyword(keyword: String) { _query.value = keyword }

    fun clearError() { _error.value = null }

    fun search() {
        val query = _query.value.trim()
        if (query.isBlank()) {
            _error.value = "请输入 topic 或关键词"
            return
        }
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            _results.value = emptyList()
            _addedIds.value = emptySet()
            try {
                _results.value = catalog.discover(query, _mode.value)
                _hasSearched.value = true
            } catch (t: Throwable) {
                _error.value = describeError(t)
                _hasSearched.value = false
            } finally {
                _loading.value = false
            }
        }
    }

    fun add(repo: Repo) {
        if (repo.databaseId in _addedIds.value) return
        viewModelScope.launch {
            runCatching { catalog.addDiscoveredRepo(repo) }
                .onSuccess { _addedIds.value = _addedIds.value + repo.databaseId }
                .onFailure { _error.value = it.message ?: "加入监控失败" }
        }
    }

    private fun describeError(t: Throwable): String = when (t) {
        is ApiError.RateLimited -> "搜索额度用尽，请稍后再试"
        is ApiError.SecondaryLimit -> "请求过于频繁，已自动退避，请稍候再搜"
        is ApiError.Network -> "网络不可用，请检查连接后重试"
        is ApiError.Unauthorized -> "Token 已失效，请在设置里清除"
        is ApiError.NotFound -> "没有找到匹配仓库"
        is ApiError.Http -> "服务异常（${t.code}），请稍后重试"
        else -> t.message ?: "搜索失败"
    }
}
