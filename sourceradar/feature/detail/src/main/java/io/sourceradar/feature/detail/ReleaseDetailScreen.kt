package io.sourceradar.feature.detail

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import io.sourceradar.core.model.ReleaseInfo
import io.sourceradar.core.network.ApiError
import io.sourceradar.core.network.DownloadTask

/**
 * 发布详情页（App 内）。
 *
 * 为什么不再跳外部：以前「查看发布详情 ›」调 `openUri(htmlUrl)`，手机上会弹
 * 「打开方式」让用户选 GitHub / 浏览器，等于把「看 notes」这件事丢给别的 App。
 * 用户要看的是「这版改了什么、附件在哪下载」，这个页面就地给全。
 *
 * 数据：先从情报快照带进来的 `initialBody`（已截断 320 字）铺一屏，
 * 同时拉 `/releases/tags/{tag}` 补 notes 全文与 assets；拉失败也还能读摘要、能打开 GitHub。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReleaseDetailScreen(
    repoId: Long,
    fullName: String,
    tag: String,
    initialBody: String?,
    htmlUrl: String?,
    load: suspend (Long, String) -> ReleaseInfo?,
    downloads: StateFlow<Map<String, DownloadTask>>,
    onBack: () -> Unit,
    onCopy: (String, String) -> Unit,
    onDownload: (String, String) -> Unit,
    onCancel: (String) -> Unit,
    onInstall: (DownloadTask) -> Unit,
) {
    val context = LocalContext.current
    val downloadTasks by downloads.collectAsStateWithLifecycle()
    var info by remember { mutableStateOf<ReleaseInfo?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(repoId, tag, attempt) {
        loading = true
        error = null
        val result = runCatching { load(repoId, tag) }
        info = result.getOrNull()
        error = result.exceptionOrNull()?.let(::describeReleaseError)
        loading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("发布详情", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    val url = info?.htmlUrl?.takeIf { it.startsWith("https://github.com/") }
                        ?: htmlUrl?.takeIf { it.startsWith("https://github.com/") }
                    if (url != null) {
                        IconButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                }
                            },
                        ) {
                            Icon(Icons.Filled.OpenInBrowser, contentDescription = "在 GitHub 打开")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            Text(
                fullName,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(tag.ifBlank { "最新版本" }, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            info?.publishedAt?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(4.dp))
                Text(formatPublished(it), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (loading) {
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("正在加载完整更新说明…", fontSize = 12.sp)
                }
            }

            error?.let { message ->
                Spacer(Modifier.height(12.dp))
                Text(
                    "完整内容没拉到：$message",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { attempt++ }) { Text("重新加载") }
            }

            // ---- 更新说明 ----
            Spacer(Modifier.height(18.dp))
            SectionTitle("更新说明")
            val body = info?.body?.takeIf { it.isNotBlank() }
                ?: initialBody?.takeIf { it.isNotBlank() }
            when {
                body != null -> {
                    Spacer(Modifier.height(8.dp))
                    SafeMarkdownText(body)
                    if (info?.body.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "（以上是情报快照里的摘要，完整说明未加载）",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                !loading -> {
                    Spacer(Modifier.height(6.dp))
                    Text("这个版本没有写更新说明", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // ---- 下载 ----
            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("下载")
                info?.assets?.size?.takeIf { it > 0 }?.let {
                    Spacer(Modifier.width(6.dp))
                    Text("$it 个", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val assets = info?.assets.orEmpty()
            if (assets.isEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    if (loading) "正在加载附件…" else "该版本没有可下载的附件",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    assets.forEach { asset ->
                        AssetRow(
                            asset = asset,
                            task = downloadTasks[asset.downloadUrl],
                            onCopy = onCopy,
                            onDownload = onDownload,
                            onCancel = onCancel,
                            onInstall = onInstall,
                        )
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun describeReleaseError(t: Throwable): String = when (t) {
    is ApiError.RateLimited -> "额度用尽，稍后再试"
    ApiError.SecondaryLimit -> "请求过于频繁，请稍候"
    ApiError.Unauthorized -> "Token 已失效"
    ApiError.NotFound -> "该版本不存在（可能已被删除）"
    is ApiError.Network -> "网络请求失败（${t.throwable.javaClass.simpleName}）"
    is ApiError.Http -> "服务异常（${t.code}）"
    else -> t.javaClass.simpleName
}
