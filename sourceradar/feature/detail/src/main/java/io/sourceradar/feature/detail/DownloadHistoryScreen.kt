package io.sourceradar.feature.detail

import android.app.Application
import android.widget.Toast
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.sourceradar.core.data.DownloadHistoryStore
import io.sourceradar.core.data.db.DownloadHistoryEntity
import io.sourceradar.core.network.DownloadStatus
import io.sourceradar.core.network.DownloadTask
import io.sourceradar.core.network.Downloader
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DownloadHistoryViewModel(app: Application) : AndroidViewModel(app) {
    private val store = DownloadHistoryStore.get(app)
    private val downloader = Downloader.get(app)

    val history: StateFlow<List<DownloadHistoryEntity>> = store.history
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 内置下载器实时任务：进入本页即可看到正在下载的任务进度。 */
    val downloads: StateFlow<Map<String, DownloadTask>> = downloader.tasks

    fun cancel(url: String) = downloader.cancel(url)

    fun delete(url: String) = viewModelScope.launch { store.delete(url) }

    fun clear() = viewModelScope.launch { store.clear() }

    /** 历史里的 APK 若文件仍在，可直接拉起系统安装器；否则提示重新下载。 */
    fun install(item: DownloadHistoryEntity) {
        val file = item.filePath?.let(::File)
        if (file == null || !file.exists()) {
            toast("文件已不存在，请回到仓库重新下载")
            return
        }
        installApk(
            getApplication(),
            DownloadTask(
                url = item.url,
                name = item.name,
                status = DownloadStatus.DONE,
                downloaded = item.sizeBytes,
                total = item.sizeBytes,
                progress = 100,
                file = file,
                isApk = item.isApk,
            ),
        )
    }

    private fun toast(message: String) {
        Toast.makeText(getApplication<Application>(), message, Toast.LENGTH_SHORT).show()
    }
}

/**
 * 下载中心：顶部展示进行中任务的实时进度，下方是持久化下载历史。
 * 点任意进行中任务或历史记录，都直达来源仓库详情页。
 *
 * [onOpenRepo] 第一个参数是仓库 databaseId，第二个是 owner/name；
 * MainActivity 优先在 App 内打开仓库详情，若仓库已从索引移除则回退到 GitHub 网页。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadHistoryScreen(
    viewModel: DownloadHistoryViewModel,
    onBack: () -> Unit,
    onOpenRepo: (Long?, String?) -> Unit,
) {
    val items by viewModel.history.collectAsStateWithLifecycle()
    val tasks by viewModel.downloads.collectAsStateWithLifecycle()
    val running = tasks.values.filter { it.status == DownloadStatus.RUNNING }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("下载") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (items.isNotEmpty()) {
                        TextButton(onClick = viewModel::clear) {
                            Text("清空历史", fontSize = 12.sp)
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
                .padding(horizontal = 12.dp),
        ) {
            Text(
                "进行中的任务实时显示进度；完成后进入历史，点任意记录直达对应仓库。",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
            )
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (running.isNotEmpty()) {
                    item {
                        Text(
                            "进行中（${running.size}）",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    items(running, key = { "run:${it.url}" }) { task ->
                        RunningTaskRow(
                            task = task,
                            onCancel = { viewModel.cancel(task.url) },
                            onOpenRepo = { onOpenRepo(task.repoId, task.repoFullName) },
                        )
                    }
                    item { Spacer(Modifier.height(8.dp)) }
                }
                if (items.isEmpty() && running.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(top = 72.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(
                                Icons.Filled.History,
                                contentDescription = null,
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(12.dp))
                            Text("还没有下载记录", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "在仓库详情页下载 Release 附件后，进度与记录都会显示在这里。",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else if (items.isNotEmpty()) {
                    item {
                        Text(
                            "下载历史（${items.size}）",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    items(items, key = { "hist:${it.url}" }) { item ->
                        HistoryRow(
                            item = item,
                            onOpenRepo = { onOpenRepo(item.repoId, item.repoFullName) },
                            onInstall = { viewModel.install(item) },
                            onDelete = { viewModel.delete(item.url) },
                        )
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun RunningTaskRow(
    task: DownloadTask,
    onCancel: () -> Unit,
    onOpenRepo: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onOpenRepo),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    task.name,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text("${task.progress}%", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                IconButton(onClick = onCancel, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "取消下载",
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { task.progress / 100f },
                modifier = Modifier.fillMaxWidth().height(5.dp),
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "已下 ${formatHistorySize(task.downloaded)} / ${formatHistorySize(task.total)}（4 线程）",
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.weight(1f),
                )
                val repoName = task.repoFullName
                if (repoName != null) {
                    Text(
                        repoName,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(
    item: DownloadHistoryEntity,
    onOpenRepo: () -> Unit,
    onInstall: () -> Unit,
    onDelete: () -> Unit,
) {
    val status = runCatching { DownloadStatus.valueOf(item.status) }.getOrDefault(DownloadStatus.DONE)
    val statusColor = when (status) {
        DownloadStatus.DONE -> MaterialTheme.colorScheme.primary
        DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
        DownloadStatus.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
        DownloadStatus.RUNNING -> MaterialTheme.colorScheme.secondary
    }
    val statusText = when (status) {
        DownloadStatus.DONE -> "已完成"
        DownloadStatus.FAILED -> "失败"
        DownloadStatus.CANCELLED -> "已取消"
        DownloadStatus.RUNNING -> "下载中"
    }
    val canInstall = status == DownloadStatus.DONE && item.isApk &&
        item.filePath?.let { File(it).exists() } == true

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onOpenRepo),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.name,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(statusText, fontSize = 10.sp, color = statusColor)
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    item.repoFullName ?: "来源仓库未知",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "${formatHistoryTime(item.downloadedAt)}  ·  ${formatHistorySize(item.sizeBytes)}" +
                        (if (item.isApk) "  ·  APK" else ""),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (canInstall) {
                    Button(
                        onClick = onInstall,
                        modifier = Modifier.height(30.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp),
                    ) {
                        Text("安装", fontSize = 11.sp)
                    }
                    Spacer(Modifier.width(4.dp))
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = "删除这条历史",
                        modifier = Modifier.size(16.dp),
                        tint = Color.Unspecified,
                    )
                }
            }
        }
    }
}

private fun formatHistoryTime(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

private fun formatHistorySize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024)
    bytes >= 1024 -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
    bytes > 0 -> "$bytes B"
    else -> "未知大小"
}
