package io.sourceradar.feature.detail

import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import io.sourceradar.core.model.AssetKind
import io.sourceradar.core.model.HitCommit
import io.sourceradar.core.model.LinkedState
import io.sourceradar.core.model.ReleaseAsset
import io.sourceradar.core.model.Repo
import io.sourceradar.core.model.SubscriptionLinks
import io.sourceradar.core.model.relativePushedAt
import io.sourceradar.core.network.DownloadStatus
import io.sourceradar.core.network.DownloadTask

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    repo: Repo,
    viewModel: DetailViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()

    LaunchedEffect(repo.databaseId) { viewModel.loadIfNeeded(repo.databaseId) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("详情", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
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
            // ---- 头部 ----
            Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = ImageRequest.Builder(context).data(repo.avatarUrl).crossfade(true).build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)),
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(repo.name, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(repo.fullName, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { viewModel.toggleStar(repo.databaseId) }) {
                    Icon(
                        Icons.Filled.Star,
                        contentDescription = "收藏",
                        tint = if (repo.isStarred) Color(0xFFFFC107) else Color.Gray,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            repo.description?.let { Text(it, fontSize = 13.sp) }

            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("★ ${repo.stargazerCount}", fontSize = 13.sp)
                Text("⑂ ${repo.forkCount}", fontSize = 13.sp)
                Text(repo.relativePushedAt(), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (repo.linkedState == LinkedState.LOST) {
                Spacer(Modifier.height(8.dp))
                Text("该仓库已失联（删除或转为私有）", color = Color.Gray, fontSize = 13.sp)
            }

            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { clipboard.setText(AnnotatedString(repo.htmlUrl)) },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("复制链接", maxLines = 1)
                }
                Button(
                    onClick = {
                        val url = repo.htmlUrl.ifBlank { "https://github.com/${repo.fullName}" }
                        // 只打开固定的 github.com 域名（market:// 无法定位到具体仓库，故用浏览器兜底）
                        if (url.startsWith("https://github.com/")) {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("打开 GitHub", maxLines = 1)
                }
            }

            // ---- 最近命中提交（来自情报快照）----
            // 放在资源区之前：这段回答的是「为什么要关注这个仓库」，比下载链接更靠前才有意义。
            if (repo.hitCommits.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("最近命中提交")
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "${repo.hitCommits.size} 条",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(8.dp))
                repo.hitCommits.forEach { commit ->
                    HitCommitRow(
                        commit = commit,
                        onClick = { viewModel.openCommit(repo.databaseId, commit) },
                    )
                }
            }

            // ---- 资源区（核心，放最前面）----
            Spacer(Modifier.height(20.dp))
            SectionTitle("资源与下载")
            val res = uiState.resources
            when {
                uiState.loading -> ResourceSkeletons()

                res.error != null -> {
                    Spacer(Modifier.height(8.dp))
                    // 不用红色报错字：这里失败的只是「下载链接」这一层，
                    // 仓库本身的信息（版本号、命中提交）是快照里已经有的，
                    // 铺一屏红字会让用户以为整个页面都废了。
                    Text(
                        "下载链接未加载：${res.error}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    repo.latestReleaseTag?.takeIf { it.isNotBlank() }?.let { tag ->
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "已知最新版本：$tag（来自上次同步的情报快照）",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    TextButton(onClick = { viewModel.retry(repo.databaseId) }) { Text("重新加载资源") }
                }

                res.loadedAt > 0L && res.releases.isEmpty() && res.configFiles.isEmpty() &&
                    res.commitTitles.isEmpty() -> {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "这个仓库暂时没有 Release 产物或可识别的订阅文件",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            res.releases.forEachIndexed { index, release ->
                Spacer(Modifier.height(10.dp))
                ReleaseCard(
                    tag = release.tagName,
                    published = release.publishedAt.orEmpty(),
                    isLatest = index == 0,
                    assets = release.assets,
                    downloads = downloads,
                    onCopy = { label, url -> viewModel.copy(label, url) },
                    onDownload = { url, name -> viewModel.download(url, name, repo.databaseId, repo.fullName) },
                    onCancel = { url -> viewModel.cancelDownload(url) },
                    onInstall = { task -> installApk(context, task) },
                )
            }

            if (res.configFiles.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                SubscriptionCard(
                    repo = repo,
                    paths = res.configFiles.map { it.path },
                    expanded = uiState.expandSubscriptions,
                    onToggleExpand = { viewModel.toggleExpand() },
                    onCopy = { label, url -> viewModel.copy(label, url) },
                )
            }
            if (res.treeTruncated) {
                Spacer(Modifier.height(6.dp))
                Text("文件树过大已截断，配置探测可能不完整", fontSize = 11.sp, color = Color.Gray)
            }

            // ---- 更新摘要（代替 diff）----
            Spacer(Modifier.height(20.dp))
            SectionTitle("更新摘要")
            val latestBody = res.releases.firstOrNull()?.body
            when {
                !latestBody.isNullOrBlank() -> {
                    Spacer(Modifier.height(8.dp))
                    SafeMarkdownText(latestBody)
                }
                res.commitTitles.isNotEmpty() -> {
                    Spacer(Modifier.height(8.dp))
                    res.commitTitles.forEach { title ->
                        Text("• $title", fontSize = 12.sp, modifier = Modifier.padding(vertical = 2.dp))
                    }
                }
                else -> {
                    Spacer(Modifier.height(6.dp))
                    Text("暂无更新说明", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // ---- README（默认折叠）----
            if (!latestBody.isNullOrBlank()) {
                Spacer(Modifier.height(20.dp))
                ReadmeFoldbackCard(repo = repo)
            }
        }
    }

    uiState.openCommit?.let { commit ->
        CommitDetailDialog(
            commit = commit,
            detail = uiState.commitDetail,
            loading = uiState.commitLoading,
            error = uiState.commitError,
            fullName = repo.fullName,
            onDismiss = { viewModel.closeCommit() },
            onCopy = { url -> viewModel.copy("提交链接", url) },
            onOpenBrowser = { url ->
                if (url.startsWith("https://github.com/")) {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                }
            },
        )
    }
}

/**
 * 命中提交详情弹窗。
 *
 * 设计要点：**弹窗一出现就能看内容**。本地快照只有首行，所以先用它撑住标题，
 * 同时后台拉 `/commits/{sha}` 补全文与改动文件；拉失败也照样能读首行、能复制链接，
 * 不会因为一次网络抖动把整个交互卡住。
 */
@Composable
private fun CommitDetailDialog(
    commit: HitCommit,
    detail: io.sourceradar.core.model.CommitDetail?,
    loading: Boolean,
    error: String?,
    fullName: String,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onOpenBrowser: (String) -> Unit,
) {
    val url = "https://github.com/$fullName/commit/${commit.sha}"
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(
                    detail?.title ?: commit.message,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    listOfNotNull(
                        commit.sha,
                        detail?.author?.takeIf { it.isNotBlank() },
                        (detail?.date ?: commit.date)?.take(10),
                    ).joinToString(" · "),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                when {
                    loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("正在拉取提交全文…", fontSize = 12.sp)
                    }

                    detail != null -> {
                        detail.body?.takeIf { it.isNotBlank() }?.let {
                            Text(it, fontSize = 12.sp, lineHeight = 18.sp)
                            Spacer(Modifier.height(10.dp))
                        }
                        if (detail.additions > 0 || detail.deletions > 0) {
                            Text(
                                "+${detail.additions}  −${detail.deletions}  ·  ${detail.files.size} 个文件",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(6.dp))
                        }
                        detail.files.take(8).forEach { f ->
                            Text(
                                "${f.path}  +${f.additions} −${f.deletions}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(vertical = 1.dp),
                            )
                        }
                        if (detail.files.size > 8) {
                            Text(
                                "等 ${detail.files.size} 个文件",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    else -> Text(
                        error ?: "没有拿到提交内容",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { onCopy(url) }) { Text("复制链接") }
        },
        confirmButton = {
            TextButton(onClick = { onOpenBrowser(url) }) { Text("在 GitHub 查看") }
        },
    )
}

@Composable
internal fun SectionTitle(title: String) {
    Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp)
}

/** 一条命中提交：短 SHA + 标题 + 日期。点击弹窗看全文与改动文件。 */
@Composable
private fun HitCommitRow(commit: HitCommit, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            commit.sha,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier
                .clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .padding(horizontal = 5.dp, vertical = 2.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                commit.message,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            commit.date?.take(10)?.let { day ->
                Spacer(Modifier.height(2.dp))
                Text(day, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** 资源区骨架：加载 UI 时保持与真实卡片一致的高度，避免内容跳动。 */
@Composable
private fun ResourceSkeletons() {
    val shimmer = MaterialTheme.colorScheme.surfaceVariant
    repeat(2) {
        Spacer(Modifier.height(10.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(12.dp),
        ) {
            Column(Modifier.padding(12.dp)) {
                Box(Modifier.fillMaxWidth(0.4f).height(14.dp).clip(RoundedCornerShape(4.dp)).background(shimmer))
                Spacer(Modifier.height(10.dp))
                Box(Modifier.fillMaxWidth(0.85f).height(10.dp).clip(RoundedCornerShape(4.dp)).background(shimmer))
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth(0.6f).height(10.dp).clip(RoundedCornerShape(4.dp)).background(shimmer))
            }
        }
    }
}

@Composable
internal fun ReleaseCard(
    tag: String,
    published: String,
    isLatest: Boolean,
    assets: List<ReleaseAsset>,
    downloads: Map<String, DownloadTask>,
    onCopy: (String, String) -> Unit,
    onDownload: (String, String) -> Unit,
    onCancel: (String) -> Unit,
    onInstall: (DownloadTask) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tag, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                if (isLatest) {
                    Spacer(Modifier.width(6.dp))
                    Text("最新", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.weight(1f))
                Text(formatPublished(published), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            assets.forEach { asset ->
                Spacer(Modifier.height(8.dp))
                AssetRow(
                    asset = asset,
                    task = downloads[asset.downloadUrl],
                    onCopy = onCopy,
                    onDownload = onDownload,
                    onCancel = onCancel,
                    onInstall = onInstall,
                )
            }
            if (assets.isEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text("该版本无附件", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun AssetRow(
    asset: ReleaseAsset,
    task: DownloadTask?,
    onCopy: (String, String) -> Unit,
    onDownload: (String, String) -> Unit,
    onCancel: (String) -> Unit,
    onInstall: (DownloadTask) -> Unit,
) {
    val label = when (asset.kind) {
        AssetKind.APK -> "APK" + (asset.abi?.let { " · $it" } ?: "")
        AssetKind.DATA_PACKAGE -> "数据包"
        AssetKind.ARCHIVE -> "压缩包"
        AssetKind.OTHER -> "文件"
    }
    // Release API 已经带回了每个附件的 size，不用额外请求。下载中若探测值先到，
    // 用它兜底；两者都没有就不显示，避免给一个误导性的 0 B。
    val sizeText = asset.size.takeIf { it > 0 }?.let(::formatBytes)
        ?: task?.total?.takeIf { it > 0 }?.let(::formatBytes)
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            if (sizeText != null) {
                Text(
                    sizeText,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
            Text(
                asset.name, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
                color = if (asset.abi == "arm64-v8a") MaterialTheme.colorScheme.primary else Color.Unspecified,
            )
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (asset.kind == AssetKind.APK) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant,
                    )
                    .clickable { onCopy(label, asset.downloadUrl) }
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(
                    label,
                    fontSize = 10.sp,
                    color = if (asset.kind == AssetKind.APK)
                        MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { onCopy(label, asset.downloadUrl) }, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Filled.ContentCopy, contentDescription = "复制直链", modifier = Modifier.size(16.dp))
            }
            when {
                task?.status == DownloadStatus.DONE && task.file != null && task.isApk ->
                    Button(onClick = { onInstall(task) }, modifier = Modifier.height(32.dp)) {
                        Text("安装", fontSize = 11.sp)
                    }

                task?.status == DownloadStatus.RUNNING ->
                    IconButton(onClick = { onCancel(asset.downloadUrl) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "取消下载", modifier = Modifier.size(16.dp))
                    }

                else ->
                    IconButton(onClick = { onDownload(asset.downloadUrl, asset.name) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Filled.Download, contentDescription = "下载", modifier = Modifier.size(16.dp))
                    }
            }
        }
        // 进度/结果行：仅在有下载记录时出现，不打扰未下载的产物
        if (task != null) {
            Spacer(Modifier.height(4.dp))
            when (task.status) {
                DownloadStatus.RUNNING -> {
                    LinearProgressIndicator(
                        progress = { task.progress / 100f },
                        modifier = Modifier.fillMaxWidth().height(4.dp),
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "下载中 ${task.progress}% · ${formatBytes(task.downloaded)}/${formatBytes(task.total)}（4 线程）",
                        fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DownloadStatus.DONE -> Text(
                    if (task.isApk) "已下载到应用目录，点「安装」完成" else "已下载 · ${formatBytes(task.downloaded)}",
                    fontSize = 10.sp, color = MaterialTheme.colorScheme.primary,
                )
                DownloadStatus.FAILED -> Text(
                    "下载失败：${task.error} · 点下载图标重试",
                    fontSize = 10.sp, color = MaterialTheme.colorScheme.error,
                )
                DownloadStatus.CANCELLED -> Text(
                    "已取消 · 点下载图标重新开始",
                    fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024)
    bytes >= 1024 -> String.format(java.util.Locale.ROOT, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

/** 通过 FileProvider 把私有目录里的 APK 交给系统安装器；targetSdk 35 必须走 content URI。 */
fun installApk(context: android.content.Context, task: DownloadTask) {
    val file = task.file ?: return
    if (!file.exists()) return
    try {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (t: Throwable) {
        android.widget.Toast.makeText(context, "无法打开安装器：${t.javaClass.simpleName}", android.widget.Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun SubscriptionCard(
    repo: Repo,
    paths: List<String>,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onCopy: (String, String) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text("订阅地址", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))
            Text("检测到 ${paths.size} 个配置/数据文件，点击复制 raw 地址", fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            paths.take(5).forEach { path ->
                Spacer(Modifier.height(6.dp))
                val links = SubscriptionLinks.build(repo.owner, repo.name, repo.defaultBranch, path)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(path, fontSize = 11.sp, modifier = Modifier.weight(1f), maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = {
                        links.firstOrNull()?.let { onCopy(it.label, it.url) }
                    }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = "复制 raw 地址", modifier = Modifier.size(16.dp))
                    }
                    IconButton(onClick = onToggleExpand, modifier = Modifier.size(32.dp)) {
                        Icon(
                            if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription = "展开全部变体", modifier = Modifier.size(16.dp),
                        )
                    }
                }
                if (expanded) {
                    links.forEach { link ->
                        TextButton(onClick = { onCopy(link.label, link.url) }, modifier = Modifier.fillMaxWidth()) {
                            Text("复制 ${link.label}", fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadmeFoldbackCard(repo: Repo) {
    val clipboard = LocalClipboardManager.current
    var expanded = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(12.dp)) {
            TextButton(onClick = { expanded.value = !expanded.value }, modifier = Modifier.fillMaxWidth()) {
                Text(if (expanded.value) "收起 README" else "展开 README")
            }
            if (expanded.value) {
                // README 正文不在元数据 API 里，也不为一个装饰区额外花配额；给出链接让用户自行查看。
                val readmeUrl = repo.htmlUrl.ifBlank { "https://github.com/${repo.fullName}" }
                Text("README 内容长且可能含远程图片，不在此加载。", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(readmeUrl, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                TextButton(onClick = { clipboard.setText(AnnotatedString(readmeUrl)) }) {
                    Text("复制 README 地址", fontSize = 11.sp)
                }
            }
        }
    }
}

internal fun formatPublished(iso: String): String {
    if (iso.isBlank()) return ""
    return iso.take(10)
}
