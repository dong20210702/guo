package io.sourceradar.feature.list

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.sourceradar.core.data.RepoCatalogRepository
import io.sourceradar.core.model.Repo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ManageSourcesUiState(
    val customRepos: List<Repo> = emptyList(),
    val keywords: List<String> = emptyList(),
    val repoInput: String = "",
    val keywordInput: String = "",
    val busy: Boolean = false,
    val message: String? = null,
    val isError: Boolean = false,
)

/** 自定义仓库 / 关键词管理。所有按钮都直接落库，没有占位操作。 */
class ManageSourcesViewModel(app: Application) : AndroidViewModel(app) {
    private val catalog = RepoCatalogRepository.get(app)
    private val _repoInput = MutableStateFlow("")
    private val _keywordInput = MutableStateFlow("")
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    private val _busy = MutableStateFlow(false)

    private data class SourceState(val repos: List<Repo>, val keywords: List<String>)
    private data class FormState(
        val repoInput: String,
        val keywordInput: String,
        val busy: Boolean,
        val message: Pair<String, Boolean>?,
    )

    private val sourceState = combine(catalog.customRepos, catalog.keywords) { repos, keywords ->
        SourceState(repos, keywords)
    }
    private val formState = combine(_repoInput, _keywordInput, _busy, _message) { a, b, c, d ->
        FormState(a, b, c, d)
    }

    val uiState: StateFlow<ManageSourcesUiState> = combine(sourceState, formState) { source, form ->
        ManageSourcesUiState(
            customRepos = source.repos,
            keywords = source.keywords,
            repoInput = form.repoInput,
            keywordInput = form.keywordInput,
            busy = form.busy,
            message = form.message?.first,
            isError = form.message?.second == true,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ManageSourcesUiState())

    fun onRepoInputChange(value: String) { _repoInput.value = value }

    fun onKeywordInputChange(value: String) { _keywordInput.value = value }

    fun clearMessage() { _message.value = null }

    fun addRepo() {
        val input = _repoInput.value.trim()
        if (input.isBlank()) {
            _message.value = "请输入 owner/name" to true
            return
        }
        viewModelScope.launch {
            _busy.value = true
            runCatching { catalog.addCustomRepo(input) }
                .onSuccess { repo ->
                    _repoInput.value = ""
                    _message.value = "已加入监控：${repo.fullName}" to false
                }
                .onFailure { t ->
                    _message.value = (t.message ?: "添加失败，请稍后重试") to true
                }
            _busy.value = false
        }
    }

    fun removeRepo(repo: Repo) {
        viewModelScope.launch {
            catalog.removeCustomRepo(repo.databaseId)
            _message.value = "已移除：${repo.fullName}" to false
        }
    }

    fun addKeyword() {
        val input = _keywordInput.value.trim()
        if (input.isBlank()) {
            _message.value = "请输入关键词" to true
            return
        }
        viewModelScope.launch {
            _busy.value = true
            runCatching { catalog.addKeyword(input) }
                .onSuccess {
                    _keywordInput.value = ""
                    _message.value = "已保存关键词，可在增量发现里一键复用" to false
                }
                .onFailure { t ->
                    _message.value = (t.message ?: "保存失败") to true
                }
            _busy.value = false
        }
    }

    fun removeKeyword(keyword: String) {
        viewModelScope.launch { catalog.removeKeyword(keyword) }
    }

    // ---- 订阅列表备份 ----

    /** 导出到用户选中的 SAF 文件；文件 IO 在 IO 线程，不阻塞 UI。 */
    fun exportTo(uri: Uri) {
        viewModelScope.launch {
            _busy.value = true
            runCatching {
                val json = catalog.exportSubscriptions()
                val out = getApplication<Application>().contentResolver.openOutputStream(uri)
                    ?: error("无法写入所选文件")
                out.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            }.onSuccess {
                _message.value = "已导出订阅列表（含分组、颜色、静音设置、关键词）" to false
            }.onFailure { t ->
                _message.value = "导出失败：${t.message ?: "未知错误"}" to true
            }
            _busy.value = false
        }
    }

    /** 导入为合并：同名分组沿用本机设置，仓库按 databaseId 去重。 */
    fun importFrom(uri: Uri) {
        viewModelScope.launch {
            _busy.value = true
            runCatching {
                val text = getApplication<Application>().contentResolver.openInputStream(uri)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: error("读不到所选文件")
                val summary = catalog.importSubscriptions(text)
                _message.value =
                    (summary.describe() + "。下拉刷新可补全仓库元数据。") to false
            }.onFailure { t ->
                _message.value = "导入失败：${t.message ?: "文件格式不正确"}" to true
            }
            _busy.value = false
        }
    }
}
