package io.sourceradar.feature.detail

import android.app.Application
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.core.content.getSystemService
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.sourceradar.core.data.RepoCatalogRepository
import io.sourceradar.core.model.CommitDetail
import io.sourceradar.core.model.Repo
import io.sourceradar.core.model.RepoResources
import io.sourceradar.core.model.SubscriptionLink
import io.sourceradar.core.model.SubscriptionLinks
import io.sourceradar.core.network.ApiError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class DetailUiState(
    val resources: RepoResources = RepoResources(),
    val loading: Boolean = false,
    /** 长按展开全部三个订阅变体；短按只复制第一个。 */
    val expandSubscriptions: Boolean = false,
    /** 点开的那条命中提交（本地快照里的摘要），用于立刻把弹窗撑起来。 */
    val openCommit: io.sourceradar.core.model.HitCommit? = null,
    /** 拉到的提交全文；null 表示还在加载。 */
    val commitDetail: CommitDetail? = null,
    val commitLoading: Boolean = false,
    val commitError: String? = null,
)

class DetailViewModel(app: Application) : AndroidViewModel(app) {
    private val catalog = RepoCatalogRepository.get(app)
    private val _uiState = MutableStateFlow(DetailUiState())
    val uiState: StateFlow<DetailUiState> = _uiState.asStateFlow()

    private var loadedId: Long = -1L

    /** 进入详情时调用一次；重复进入同一仓库不重复花配额。 */
    fun loadIfNeeded(databaseId: Long) {
        if (loadedId == databaseId && _uiState.value.resources.loadedAt > 0L) return
        loadedId = databaseId
        _uiState.value = DetailUiState(loading = true)
        viewModelScope.launch {
            val res = catalog.loadResources(databaseId)
            _uiState.value = DetailUiState(resources = res, loading = false)
        }
    }

    /** 资源加载失败后由用户主动重试；重新进入同一仓库不重复花配额。 */
    fun retry(databaseId: Long) {
        loadedId = -1L
        loadIfNeeded(databaseId)
    }

    fun toggleExpand() {
        _uiState.value = _uiState.value.copy(expandSubscriptions = !_uiState.value.expandSubscriptions)
    }

    /**
     * 点开一条命中提交：先把本地摘要撑起弹窗，再去拉 message 全文与改动文件。
     *
     * 以前这里是「点一下复制链接、弹个 toast」，用户想看内容却只拿到一条直链 ——
     * 快照里本来就只存了首行，不给全文等于点了没反应。
     */
    fun openCommit(databaseId: Long, commit: io.sourceradar.core.model.HitCommit) {
        _uiState.value = _uiState.value.copy(
            openCommit = commit,
            commitDetail = null,
            commitLoading = true,
            commitError = null,
        )
        viewModelScope.launch {
            val result = runCatching { catalog.loadCommitDetail(databaseId, commit.sha) }
            val detail = result.getOrNull()
            _uiState.value = _uiState.value.copy(
                commitDetail = detail,
                commitLoading = false,
                commitError = result.exceptionOrNull()?.let { describe(it) },
            )
        }
    }

    fun closeCommit() {
        _uiState.value = _uiState.value.copy(openCommit = null, commitDetail = null, commitError = null)
    }

    private fun describe(t: Throwable): String = when (t) {
        is ApiError.RateLimited -> "额度用尽，稍后再试"
        ApiError.SecondaryLimit -> "请求过于频繁，请稍候"
        ApiError.Unauthorized -> "Token 已失效，无法拉取提交详情"
        ApiError.NotFound -> "这条提交已不存在（可能被 force push）"
        is ApiError.Network -> "拉取失败（${t.throwable.javaClass.simpleName}）"
        is ApiError.Http -> "服务异常（${t.code}）"
        else -> "拉取失败（${t.javaClass.simpleName}）"
    }

    fun repo(databaseId: Long): Repo? = catalog.findById(databaseId)

    fun toggleStar(databaseId: Long) = catalog.toggleStar(databaseId)

    /** 复制：toast 说明复制的是哪一种，绝不自动打开外链。 */
    fun copy(label: String, url: String) {
        if (!SubscriptionLinks.isSafeHttpUrl(url)) {
            toast("已拦截不安全链接")
            return
        }
        val app = getApplication<Application>()
        val clipboard = app.getSystemService<ClipboardManager>()
        if (clipboard == null) {
            toast("剪贴板不可用")
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText(label, url))
        toast("已复制$label 直链")
    }

    /** 下载：交给系统 DownloadManager，App 内不做下载管理。 */
    fun download(url: String, name: String) {
        if (!SubscriptionLinks.isSafeHttpUrl(url)) {
            toast("已拦截不安全链接")
            return
        }
        val app = getApplication<Application>()
        val manager = app.getSystemService<DownloadManager>()
        if (manager == null) {
            toast("下载服务不可用")
            return
        }
        try {
            val request = DownloadManager.Request(Uri.parse(url))
                .setTitle(name)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, sanitizeFileName(name))
                .setAllowedOverMetered(true)
            manager.enqueue(request)
            toast("已加入下载队列")
        } catch (t: Throwable) {
            toast("下载失败：${t.message ?: "未知错误"}")
        }
    }

    private fun sanitizeFileName(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120).ifBlank { "download.bin" }

    private fun toast(message: String) {
        Toast.makeText(getApplication<Application>(), message, Toast.LENGTH_SHORT).show()
    }
}
