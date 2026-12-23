package io.sourceradar.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.sourceradar.core.data.BackgroundScheduler
import io.sourceradar.core.data.CheckFrequency
import io.sourceradar.core.data.RepoCatalogRepository
import io.sourceradar.core.data.UpdateNotifier
import io.sourceradar.core.model.SubscriptionLinks
import io.sourceradar.feature.detail.DetailScreen
import io.sourceradar.feature.detail.DetailViewModel
import io.sourceradar.feature.detail.DownloadHistoryScreen
import io.sourceradar.feature.detail.DownloadHistoryViewModel
import io.sourceradar.feature.detail.ReleaseDetailScreen
import io.sourceradar.feature.list.DiscoverScreen
import io.sourceradar.feature.list.DiscoverViewModel
import io.sourceradar.feature.list.GroupsScreen
import io.sourceradar.feature.list.GroupsViewModel
import io.sourceradar.feature.list.HomeScreen
import io.sourceradar.feature.list.HomeViewModel
import io.sourceradar.feature.list.ManageSourcesScreen
import io.sourceradar.feature.list.ManageSourcesViewModel
import io.sourceradar.feature.list.QuotaScreen
import io.sourceradar.feature.list.QuotaViewModel
import io.sourceradar.feature.list.UpdatesScreen
import io.sourceradar.feature.list.UpdatesViewModel
import io.sourceradar.feature.settings.DiagnosticsScreen
import io.sourceradar.feature.settings.SettingsScreen
import io.sourceradar.feature.settings.SettingsViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 通知点击要能找到 Activity：core:data 不直接依赖 app 模块。
        UpdateNotifier.UPDATE_ACTIVITY_CLASS = MainActivity::class.java

        val openUpdates = intent?.action == UpdateNotifier.ACTION_OPEN_UPDATES
        val repo = RepoCatalogRepository.get(applicationContext)
        repo.notifier.ensureChannel()

        // 首次装配 WorkManager：按持久化设置调度周期任务。
        lifecycleScope.launch {
            val settings = repo.settings.settingsFlow.first()
            BackgroundScheduler.configure(this@MainActivity, settings.frequency, settings.wifiOnly)
        }

        // 前台兜底在 onResume 里做（冷启动也会触发一次），避免 onCreate+onResume 双重入队浪费配额。

        setContent {
            SourceRadarApp(
                initialUpdates = openUpdates,
                onOpenNotificationSettings = { openNotificationSettings() },
                onExit = { finish() },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        foregroundFallbackCheck()
    }

    private fun foregroundFallbackCheck() {
        if (!foregroundCheckGuard.compareAndSet(false, true)) return
        val repo = RepoCatalogRepository.get(applicationContext)
        lifecycleScope.launch {
            try {
                val settings = repo.settings.settingsFlow.first()
                if (settings.frequency == CheckFrequency.OFF) return@launch
                val now = System.currentTimeMillis()
                if (settings.lastAnyCheckAt > 0L && now - settings.lastAnyCheckAt < TWO_HOURS) return@launch
                BackgroundScheduler.enqueueNow(this@MainActivity, settings.wifiOnly)
            } finally {
                foregroundCheckGuard.set(false)
            }
        }
    }

    private fun openNotificationSettings() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:$packageName"))
        }
        startActivity(intent)
    }

    companion object {
        private const val TWO_HOURS = 2L * 60 * 60 * 1000
        private val foregroundCheckGuard = java.util.concurrent.atomic.AtomicBoolean(false)
    }
}

private sealed interface Screen {
    data object Home : Screen
    data class Detail(val databaseId: Long) : Screen
    data object Updates : Screen
    data object Settings : Screen
    data object Discover : Screen
    data object Manage : Screen
    data object Groups : Screen
    data object Quota : Screen
    data object Diagnostics : Screen
    data object DownloadHistory : Screen
    /** App 内发布详情：带快照里的 notes 摘要先铺屏，再拉全文与附件。 */
    data class Release(
        val repoId: Long,
        val fullName: String,
        val tag: String,
        val body: String?,
        val htmlUrl: String?,
    ) : Screen
}

@Composable
private fun SourceRadarApp(
    initialUpdates: Boolean,
    onOpenNotificationSettings: () -> Unit,
    onExit: () -> Unit,
) {
    val activityContext = LocalContext.current
    val context = activityContext.applicationContext
    val catalog = remember { RepoCatalogRepository.get(context) }

    // ---- 返回栈 ----
    // 以前只有一个 `var screen`，系统返回键没人接管：哪怕人还在「详情 / 设置 / 诊断」里，
    // 按一下也直接把 App 关了。现在换成真正的栈，返回=出栈，只有在首页时才问要不要退出。
    val stack = remember {
        mutableStateListOf<Screen>(if (initialUpdates) Screen.Updates else Screen.Home)
    }
    val screen = stack.last()

    fun go(next: Screen) {
        if (stack.last() != next) stack.add(next)
    }

    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack.removeAt(stack.lastIndex)
        return true
    }

    // 退出确认：逻辑同 Media Vault —— 弹框而不是双击返回，
    // 避免「一下退出去还以为崩了」。
    var confirmExit by remember { mutableStateOf(false) }
    BackHandler {
        if (!back()) confirmExit = true
    }

    when (screen) {
        Screen.Home -> {
            val vm: HomeViewModel = viewModel()
            Box(modifier = Modifier.fillMaxSize()) {
                HomeScreen(
                    viewModel = vm,
                    onOpenDetail = { id -> go(Screen.Detail(id)) },
                    onOpenDiscover = { go(Screen.Discover) },
                    onOpenManage = { go(Screen.Manage) },
                    onOpenRelease = { event ->
                        go(
                            Screen.Release(
                                repoId = event.databaseId,
                                fullName = event.fullName,
                                tag = event.tag,
                                body = event.body,
                                htmlUrl = event.htmlUrl,
                            ),
                        )
                    },
                )
                androidx.compose.foundation.layout.Column(
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                ) {
                    FloatingActionButton(
                        onClick = { go(Screen.DownloadHistory) },
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Icon(Icons.Filled.History, contentDescription = "下载历史")
                    }
                    FloatingActionButton(
                        onClick = { go(Screen.Settings) },
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Icon(Icons.Filled.Settings, contentDescription = "设置")
                    }
                    FloatingActionButton(
                        onClick = { go(Screen.Updates) },
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Icon(Icons.Filled.Notifications, contentDescription = "更新列表")
                    }
                }
            }
        }

        is Screen.Detail -> {
            val repo = catalog.findById(screen.databaseId)
            if (repo != null) {
                val detailVm: DetailViewModel = viewModel()
                DetailScreen(repo = repo, viewModel = detailVm, onBack = { back() })
            } else {
                // 仓库已经不在了（被过滤掉/删掉）：安静退回上一级
                LaunchedEffect(screen.databaseId) { back() }
            }
        }

        is Screen.Release -> {
            val detailVm: DetailViewModel = viewModel()
            ReleaseDetailScreen(
                repoId = screen.repoId,
                fullName = screen.fullName,
                tag = screen.tag,
                initialBody = screen.body,
                htmlUrl = screen.htmlUrl,
                load = { id, tag -> catalog.loadReleaseDetail(id, tag) },
                downloads = detailVm.downloads,
                onBack = { back() },
                onCopy = { label, url -> detailVm.copy(label, url) },
                onDownload = { url, name -> detailVm.download(url, name, screen.repoId, screen.fullName) },
                onCancel = { url -> detailVm.cancelDownload(url) },
                onInstall = { task -> detailVm.install(task) },
            )
        }

        Screen.Updates -> {
            val vm: UpdatesViewModel = viewModel()
            UpdatesScreen(
                viewModel = vm,
                onOpenDetail = { id -> go(Screen.Detail(id)) },
                onBack = { back() },
            )
        }

        Screen.Settings -> {
            val settingsVm: SettingsViewModel = viewModel()
            SettingsScreen(
                viewModel = settingsVm,
                onBack = { back() },
                onOpenNotificationSettings = onOpenNotificationSettings,
                onOpenQuota = { go(Screen.Quota) },
                onOpenManage = { go(Screen.Manage) },
                onOpenGroups = { go(Screen.Groups) },
                onOpenDiscover = { go(Screen.Discover) },
                onOpenDiagnostics = { go(Screen.Diagnostics) },
                onOpenDownloadHistory = { go(Screen.DownloadHistory) },
            )
        }

        Screen.DownloadHistory -> {
            val vm: DownloadHistoryViewModel = viewModel()
            DownloadHistoryScreen(
                viewModel = vm,
                onBack = { back() },
                onOpenRepo = { repoId, fullName ->
                    if (repoId != null && catalog.findById(repoId) != null) {
                        go(Screen.Detail(repoId))
                    } else {
                        // 仓库已从索引移除时用 owner/name 兜底打开 GitHub 页面，不让点击落空。
                        val url = fullName
                            ?.takeIf { it.count { c -> c == '/' } == 1 && !it.startsWith("/") && !it.endsWith("/") }
                            ?.let { "https://github.com/$it" }
                        if (url != null && SubscriptionLinks.isSafeHttpUrl(url)) {
                            runCatching {
                                activityContext.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            }
                        } else {
                            android.widget.Toast.makeText(
                                activityContext,
                                "该仓库已不在当前索引中",
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                },
            )
        }

        Screen.Diagnostics -> {
            DiagnosticsScreen(
                onBack = { back() },
                onRun = { catalog.diagnose() },
                onTrace = { catalog.feedTrace() },
                onSummary = { catalog.refreshSummary() },
            )
        }

        Screen.Discover -> {
            val vm: DiscoverViewModel = viewModel()
            DiscoverScreen(viewModel = vm, onBack = { back() })
        }

        Screen.Manage -> {
            val vm: ManageSourcesViewModel = viewModel()
            ManageSourcesScreen(viewModel = vm, onBack = { back() })
        }

        Screen.Groups -> {
            val vm: GroupsViewModel = viewModel()
            GroupsScreen(viewModel = vm, onBack = { back() })
        }

        Screen.Quota -> {
            val vm: QuotaViewModel = viewModel()
            QuotaScreen(viewModel = vm, onBack = { back() })
        }
    }

    if (confirmExit) {
        AlertDialog(
            onDismissRequest = { confirmExit = false },
            title = { Text("要退出 SourceRadar 吗？") },
            text = {
                Text(
                    "退出后正在进行的刷新会中断。已缓存的仓库快照、收藏和取数轨迹都会保留，" +
                        "下次打开直接可用。",
                    fontSize = 13.sp,
                )
            },
            dismissButton = {
                TextButton(onClick = { confirmExit = false }) { Text("手误点错") }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmExit = false
                    onExit()
                }) { Text("确认退出") }
            },
        )
    }
}
