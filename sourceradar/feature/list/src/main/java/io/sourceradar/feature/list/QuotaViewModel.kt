package io.sourceradar.feature.list

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.sourceradar.core.data.RepoCatalogRepository
import io.sourceradar.core.data.db.RateLimitSampleEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class QuotaUiState(
    val samples: List<RateLimitSampleEntity> = emptyList(),
    val checking: Boolean = false,
    val message: String? = null,
)

/** 额度用量页的数据源：只读本地样本 + 主动打一次不计费的 /rate_limit。 */
class QuotaViewModel(app: Application) : AndroidViewModel(app) {
    private val catalog = RepoCatalogRepository.get(app)
    private val _checking = MutableStateFlow(false)
    private val _message = MutableStateFlow<String?>(null)

    val uiState: StateFlow<QuotaUiState> = combine(
        catalog.rateSamples,
        _checking,
        _message,
    ) { samples, checking, message -> QuotaUiState(samples, checking, message) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), QuotaUiState())

    fun refresh() {
        viewModelScope.launch {
            _checking.value = true
            _message.value = null
            try {
                val result = catalog.checkToken()
                _message.value = if (result.valid) {
                    "已读取当前额度（/rate_limit 不计费）"
                } else {
                    "当前为匿名额度或读取失败：core ${result.coreRemaining}/${result.coreLimit}"
                }
            } finally {
                _checking.value = false
            }
        }
    }

    fun clearMessage() { _message.value = null }
}
