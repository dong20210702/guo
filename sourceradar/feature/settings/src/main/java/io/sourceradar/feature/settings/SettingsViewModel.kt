package io.sourceradar.feature.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.sourceradar.core.data.AppSettings
import io.sourceradar.core.data.BackgroundScheduler
import io.sourceradar.core.data.CheckFrequency
import io.sourceradar.core.data.RepoCatalogRepository
import io.sourceradar.core.network.TokenCheck
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TokenUiState(
    val input: String = "",
    val checking: Boolean = false,
    val result: TokenCheck? = null,
    val saved: Boolean = false,
)

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val catalog = RepoCatalogRepository.get(app)

    private val _tokenState = kotlinx.coroutines.flow.MutableStateFlow(TokenUiState())
    val tokenState: StateFlow<TokenUiState> = _tokenState.asStateFlow()

    /** 持久化设置，改动即落 DataStore 并重新调度 WorkManager。 */
    val appSettings: StateFlow<AppSettings> = catalog.settings.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    /** 通知权限是否被系统授予（Android 13+）。 */
    fun notificationsGranted(): Boolean = catalog.notifier.canPost()

    fun onTokenChange(value: String) {
        _tokenState.value = _tokenState.value.copy(input = value, result = null)
    }

    fun saveAndTest() {
        val token = _tokenState.value.input.trim()
        viewModelScope.launch {
            if (token.isBlank()) {
                catalog.clearToken()
                _tokenState.value = TokenUiState(saved = false)
                return@launch
            }
            catalog.saveToken(token)
            _tokenState.value = _tokenState.value.copy(checking = true, saved = true)
            val result = catalog.checkToken()
            _tokenState.value = _tokenState.value.copy(checking = false, result = result)
            // token 验证通过后立即强制刷新一次，让批量 GraphQL 路径马上生效，
            // 不必等 30 分钟自动刷新窗口过期（匿名刚刷过也会被打断）。
            if (result.valid) catalog.refreshIfCold(force = true)
        }
    }

    fun clearToken() {
        viewModelScope.launch {
            catalog.clearToken()
            _tokenState.value = TokenUiState()
        }
    }

    fun setFrequency(value: CheckFrequency) {
        viewModelScope.launch {
            catalog.settings.setFrequency(value)
            BackgroundScheduler.configure(getApplication(), value, appSettings.value.wifiOnly)
        }
    }

    fun setWifiOnly(value: Boolean) {
        viewModelScope.launch {
            catalog.settings.setWifiOnly(value)
            BackgroundScheduler.configure(getApplication(), appSettings.value.frequency, value)
        }
    }

    fun setReminders(value: Boolean) {
        viewModelScope.launch {
            catalog.settings.setReminders(value)
            catalog.notifier.ensureChannel()
        }
    }

    /** 手动触发一次后台检查（用于验收：立即看通知）。 */
    fun checkNow() {
        BackgroundScheduler.enqueueNow(getApplication(), appSettings.value.wifiOnly)
    }
}
