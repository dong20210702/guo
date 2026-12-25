package io.sourceradar.feature.list

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import io.sourceradar.core.network.ApiError
import io.sourceradar.core.network.DownloadStatus
import io.sourceradar.core.model.LinkedState
import io.sourceradar.core.model.ReleaseEvent
import io.sourceradar.core.model.Repo
import io.sourceradar.core.model.RepoGroup
import io.sourceradar.core.model.RepoStatus
import io.sourceradar.core.model.TechTier
import io.sourceradar.core.model.relativePushedAt
import io.sourceradar.core.model.status
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 首页：搜索框 + 筛选 chip 行 + LazyColumn 单列卡片。按 pushedAt 倒序（不让 star 决定排序）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenDetail: (Long) -> Unit,
    onOpenDiscover: () -> Unit,
    onOpenManage: () -> Unit,
    /** 顶栏右上角下载图标：进入下载中心（实时进度 + 历史）。 */
    onOpenDownloads: () -> Unit = {},
    /** 点「查看发布详情 ›」：进 App 内发布详情页，不再弹外部打开方式 chooser。 */
    onOpenRelease: (ReleaseEvent) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val activeDownloadCount = downloads.values.count { it.status == DownloadStatus.RUNNING }
    val pullState = rememberPullToRefreshState()
    val releaseListState = rememberLazyListState()
    val repoListState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // 程序性跳转（点「回到上次位置」）不能反过来覆盖刚记住的进度
    var programmaticScroll by remember { mutableStateOf(false) }

    // 滚动停止 ~0.7s 后记下当时可见的第一条。用「延迟后重读 index」做天然防抖：
    // 连续滚动时每次 index 变化都会取消上一个协程，只有停下来那次会真正写盘。
    LaunchedEffect(releaseListState.firstVisibleItemIndex, state.filter) {
        // 从详情页返回时列表会重建、index 归零；那不是用户滚动，不能覆盖真进度。
        if (programmaticScroll || !releaseListState.isScrollInProgress ||
            state.filter != HomeFilter.NEW_VERSION) return@LaunchedEffect
        delay(700)
        val idx = releaseListState.firstVisibleItemIndex
        state.releaseEvents.getOrNull(idx)?.let { ev ->
            viewModel.markSeenRelease("${ev.fullName}#${ev.tag}", ev.publishedAt)
        }
    }
    LaunchedEffect(repoListState.firstVisibleItemIndex, state.filter) {
        if (programmaticScroll || !repoListState.isScrollInProgress ||
            state.filter == HomeFilter.NEW_VERSION) return@LaunchedEffect
        delay(700)
        val idx = repoListState.firstVisibleItemIndex
        state.repos.getOrNull(idx)?.let { repo ->
            viewModel.markSeenRepo(repo.databaseId, repo.fullName, repo.pushedAt)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("SourceRadar", fontWeight = FontWeight.Bold) },
                actions = {
                    // 顶栏也要能看出滞后：列表区的警告需要滚到顶部才见，
                    // 而用户可能在任意 tab 停留，顶栏是唯一全程可见的位置。
                    val topStaleHours = dataStaleHours(state.dataAsOf)
                    Text(
                        text = if (topStaleHours >= STALE_DATA_HOURS)
                            "⚠ 数据滞后 ${topStaleHours}h"
                        else "数据截至 ${formatTime(state.dataAsOf)}",
                        fontSize = 11.sp,
                        color = if (topStaleHours >= STALE_DATA_HOURS)
                            MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    IconButton(onClick = onOpenDownloads) {
                        Box {
                            Icon(Icons.Filled.Download, contentDescription = "下载与历史")
                            if (activeDownloadCount > 0) {
                                // 有任务在跑时给个红点，首页不用进下载页也知道进度在走
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.error),
                                )
                            }
                        }
                    }
                    IconButton(onClick = onOpenDiscover) {
                        Icon(Icons.Filled.Public, contentDescription = "增量发现")
                    }
                    IconButton(onClick = onOpenManage) {
                        Icon(Icons.Filled.Add, contentDescription = "订阅管理")
                    }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(
                value = state.query,
                onValueChange = viewModel::onQueryChange,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                placeholder = { Text("搜项目 / 作者 / 关键词") },
            )

            Row(
                modifier = Modifier.padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HomeFilter.entries.forEach { filter ->
                    AssistChip(
                        onClick = { viewModel.onFilterChange(filter) },
                        label = { Text(filter.label) },
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = if (state.filter == filter)
                                MaterialTheme.colorScheme.primaryContainer
                            else Color.Transparent,
                        ),
                    )
                }
            }

            // 分组筛选：只在用户建过分组时出现。静音组照常在这里显示，
            // 静音只影响系统通知，不影响列表可见性。
            if (state.groups.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("分组", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    AssistChip(
                        onClick = { viewModel.onGroupFilterChange(0L) },
                        label = { Text("全部", fontSize = 11.sp) },
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = if (state.groupFilter == 0L)
                                MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                        ),
                    )
                    state.groups.forEach { group ->
                        val selected = state.groupFilter == group.id
                        AssistChip(
                            onClick = { viewModel.onGroupFilterChange(group.id) },
                            label = { Text(group.name, fontSize = 11.sp) },
                            leadingIcon = {
                                Box(
                                    Modifier.size(8.dp).clip(CircleShape).background(Color(group.color)),
                                )
                            },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = if (selected) Color(group.color) else Color.Transparent,
                                labelColor = if (selected) Color.White
                                else MaterialTheme.colorScheme.onSurface,
                                leadingIconContentColor = if (selected) Color.White
                                else MaterialTheme.colorScheme.onSurface,
                            ),
                        )
                    }
                }
            }

            // 预发布三态开关，只在「有新版」时出现：测试版和正式版混排时，
            // 用户需要一眼切到稳定版。默认 STABLE，所以装上就看不到 beta 噪音。
            if (state.filter == HomeFilter.NEW_VERSION) {
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("版本类型", fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ReleaseFilter.entries.forEach { rf ->
                        AssistChip(
                            onClick = { viewModel.onReleaseFilterChange(rf) },
                            label = {
                                Text(
                                    if (rf == ReleaseFilter.PRERELEASE && state.hiddenPrereleaseCount > 0)
                                        "${rf.label} ${state.hiddenPrereleaseCount}"
                                    else rf.label,
                                    fontSize = 11.sp,
                                )
                            },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = if (state.releaseFilter == rf)
                                    MaterialTheme.colorScheme.primaryContainer
                                else Color.Transparent,
                            ),
                        )
                    }
                }
            }

            // ---- 首页第一条提示：数据新鲜度 + 本轮新发现 ----
            // 用户要的是「现在显示的是几点钟的抓包数据」，放在筛选 chip 正下方，
            // 不塞进顶栏小字里——顶栏那行太容易被当成装饰。
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "现在显示的是 ${formatTime(state.dataAsOf)} 的抓包数据",
                    fontSize = 12.sp,
                    color = if (dataStaleHours(state.dataAsOf) >= STALE_DATA_HOURS)
                        MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (state.newRepoCount > 0)
                        "· 本次发现 ${state.newRepoCount} 个新仓库"
                    else "· 本次没有发现新仓库",
                    fontSize = 12.sp,
                    color = if (state.newRepoCount > 0) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 扫库是每 2 小时一轮（cron 08:17/10:17/…），快照却迟迟不更新时
            // 必须让用户一眼看出来，否则「数据截至 14:01」会被当成 App 没联网。
            // 阈值 3 小时 = 比一个扫描周期多 1 小时：2026-12-16 实测上游整段静默
            // 3 小时，旧阈值 6 小时完全没提示，用户只能自己从时间差里发现。
            // 触发后先尝试拉新（下拉），仍不更新则是上游定时任务未运行。
            if (dataStaleHours(state.dataAsOf) >= STALE_DATA_HOURS) {
                Text(
                    text = "⚠ 抓库数据已 ${dataStaleHours(state.dataAsOf)} 小时未更新（正常约 2 小时一轮）。" +
                        "下拉刷新后若时间不变，说明上游定时任务未运行，" +
                        "App 取数本身正常；可到「网络诊断」看取数轨迹确认。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                )
            }

            // ---- 上次看到哪里 ----
            // 按内容标识（fullName#tag / databaseId）定位，不存下标：一有新版本，
            // 列表整体前移，存下标会指到别的内容上。
            val seenLabel = if (state.filter == HomeFilter.NEW_VERSION) {
                val key = state.lastSeen.releaseKey
                if (key.isNotBlank()) {
                    val hit = state.releaseEvents.firstOrNull { "${it.fullName}#${it.tag}" == key }
                    val seenAt = formatDate(state.lastSeen.releaseAt)
                    buildString {
                        append("上次看到 $seenAt")
                        if (hit != null) append(" · ${hit.repoName} ${hit.tag}")
                        if (state.lastSeen.releaseAt > 0L) {
                            val newer = state.releaseEvents.count {
                                it.publishedAt?.let { t -> isoMillis(t) > state.lastSeen.releaseAt } == true
                            }
                            if (newer > 0) append(" · 此后新增 $newer 条")
                        }
                    }
                } else null
            } else {
                if (state.lastSeen.repoId > 0L) {
                    val seenAt = formatDate(state.lastSeen.repoAt)
                    buildString {
                        append("上次看到 $seenAt")
                        if (state.lastSeen.repoName.isNotBlank()) {
                            append(" · ${state.lastSeen.repoName.substringAfter('/')}")
                        }
                    }
                } else null
            }
            if (seenLabel != null) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        seenLabel,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            val target = if (state.filter == HomeFilter.NEW_VERSION) {
                                state.releaseEvents.indexOfFirst {
                                    "${it.fullName}#${it.tag}" == state.lastSeen.releaseKey
                                }
                            } else {
                                state.repos.indexOfFirst { it.databaseId == state.lastSeen.repoId }
                            }
                            if (target >= 0) {
                                programmaticScroll = true
                                scope.launch {
                                    if (state.filter == HomeFilter.NEW_VERSION) {
                                        releaseListState.animateScrollToItem(target)
                                    } else {
                                        repoListState.animateScrollToItem(target)
                                    }
                                    programmaticScroll = false
                                }
                            }
                        },
                    ) { Text("回到上次位置", fontSize = 11.sp) }
                }
            }

            // 错误细提示条：额度用尽/二级限流/Token 失效只提示，不弹窗打断
            state.refresh.error?.let { err ->
                ErrorStrip(error = err, onDismiss = viewModel::acknowledgeError)
            }
            // 匿名配额保护提示：本轮只刷了 20/N，下轮自动继续
            state.refresh.notice?.let { note ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(note, fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer)
                }
            }

            PullToRefreshBox(
                isRefreshing = state.refresh.isRefreshing,
                onRefresh = { viewModel.refresh() },
                state = pullState,
                modifier = Modifier.fillMaxSize(),
            ) {
                when {
                    !state.ready -> RepoListSkeleton()

                    // 「有新版」不铺仓库卡片，改成版本发布事件流（GitHub 探索页的形状）：
                    // 用户点这个 tab 想知道的是「最近谁发了什么版本」，不是「哪些仓库
                    // 的 pushed_at 落后于 release 时间」——后者的答案是一张张看不到内容的卡片。
                    state.filter == HomeFilter.NEW_VERSION -> {
                        if (state.releaseEvents.isEmpty()) {
                            val filtering = state.query.isNotBlank()
                            val hiddenByType = state.releaseFilter != ReleaseFilter.ALL &&
                                state.hiddenPrereleaseCount > 0
                            EmptyState(
                                title = if (filtering) "没有匹配的版本"
                                else if (hiddenByType) "该类型暂无发布" else "暂无版本发布",
                                message = if (filtering) {
                                    "换个关键词，或清空搜索框再试"
                                } else if (hiddenByType) {
                                    "另有 ${state.hiddenPrereleaseCount} 条测试版发布，切到「全部」或「预发布」可看"
                                } else {
                                    "下拉刷新可重新同步各仓库的发布记录"
                                },
                                actionLabel = if (filtering) "清空搜索"
                                else if (hiddenByType) "看全部版本" else null,
                                onAction = if (filtering) viewModel::clearQuery
                                else if (hiddenByType) {
                                    { viewModel.onReleaseFilterChange(ReleaseFilter.ALL) }
                                } else null,
                            )
                        } else {
                            ReleaseFeedList(
                                events = state.releaseEvents,
                                listState = releaseListState,
                                groups = state.groups,
                                groupMembers = state.groupMembers,
                                onOpenRepo = { id -> if (id > 0) onOpenDetail(id) },
                                onOpenRelease = onOpenRelease,
                            )
                        }
                    }

                    state.repos.isEmpty() -> {
                        val filtering = state.query.isNotBlank() || state.filter != HomeFilter.ALL
                        EmptyState(
                            title = if (filtering) "没有匹配的仓库" else "目录为空",
                            message = if (state.query.isNotBlank()) {
                                "换个关键词，或清空搜索框再试"
                            } else if (state.filter == HomeFilter.STARRED) {
                                "在仓库卡片右侧点星标，就能加入后台检查"
                            } else if (state.filter == HomeFilter.NO_SIGNAL) {
                                "当前没有未命中技术信号的仓库；有 CENC/解密/取流或接口痕迹的仓库不在此列"
                            } else {
                                "下拉刷新可重新获取元数据"
                            },
                            actionLabel = if (state.query.isNotBlank()) "清空搜索" else null,
                            onAction = if (state.query.isNotBlank()) viewModel::clearQuery else null,
                        )
                    }

                    else -> {
                        LazyColumn(
                            state = repoListState,
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                horizontal = 12.dp, vertical = 8.dp,
                            ),
                        ) {
                            items(items = state.repos, key = { it.databaseId }) { repo ->
                                RepoCard(
                                    repo = repo,
                                    groupTags = groupTagsFor(repo.databaseId, state.groups, state.groupMembers),
                                    onClick = { onOpenDetail(repo.databaseId) },
                                    onStarClick = { viewModel.toggleStar(repo.databaseId) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 「有新版」的活动流。
 *
 * 形状参照 GitHub 官方客户端的探索页：一条记录 = 一次版本发布，
 * 上面一行是「谁 发布了一个版本」+ 相对时间，下面卡片是版本号大字、notes 摘要、查看入口。
 *
 * 用单列而不是左右错落的真瀑布流：这些卡片内容长度差异很大（notes 从空到六行），
 * 双列错落会在短卡片旁边留出大片空洞，单列反而更紧凑也更易读。
 */
@Composable
private fun ReleaseFeedList(
    events: List<ReleaseEvent>,
    listState: LazyListState,
    groups: List<RepoGroup>,
    groupMembers: Map<Long, List<Long>>,
    onOpenRepo: (Long) -> Unit,
    onOpenRelease: (ReleaseEvent) -> Unit,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = 12.dp, vertical = 8.dp,
        ),
    ) {
        items(items = events, key = { "${it.fullName}#${it.tag}" }) { event ->
            ReleaseFeedCard(
                event = event,
                groupTags = groupTagsFor(event.databaseId, groups, groupMembers),
                onOpenRepo = { onOpenRepo(event.databaseId) },
                onOpenRelease = { onOpenRelease(event) },
            )
        }
    }
}

@Composable
private fun ReleaseFeedCard(
    event: ReleaseEvent,
    groupTags: List<RepoGroup>,
    onOpenRepo: () -> Unit,
    onOpenRelease: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        // 活动头：头像 + 发布者 + 相对时间
        Row(
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(event.avatar)
                    .crossfade(true)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "${event.owner} 发布了一个版本",
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            event.relativePublishedAt().takeIf { it.isNotBlank() }?.let { time ->
                Text(time, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = event.databaseId > 0) { onOpenRepo() },
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(12.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${event.owner} / ${event.repoName}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (event.isPrerelease) {
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(MaterialTheme.colorScheme.tertiaryContainer)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                "预发布",
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                        }
                    }
                    if (event.isNew) {
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(MaterialTheme.colorScheme.primary)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                "新版本",
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
                Text(
                    event.tag,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                event.body?.let { body ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        body.trim(),
                        fontSize = 12.sp,
                        lineHeight = 19.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 6,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GroupTags(groupTags)
                    Spacer(Modifier.weight(1f))
                    Text(
                        "查看发布详情 ›",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (event.htmlUrl.isNullOrBlank()) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable { onOpenRelease() }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun RepoCard(
    repo: Repo,
    groupTags: List<RepoGroup>,
    onClick: () -> Unit,
    onStarClick: () -> Unit,
) {
    val status = repo.status()
    val lost = repo.linkedState == LinkedState.LOST

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (lost) Modifier.dashedBorder(Color.Gray, 12.dp)
                else Modifier
            )
            .clickable(enabled = !lost) { onClick() },
        colors = CardDefaults.cardColors(
            containerColor = if (lost)
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            else MaterialTheme.colorScheme.surface,
        ),
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(modifier = Modifier.padding(12.dp)) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(repo.avatarUrl)
                    .crossfade(true)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(repo.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    repo.fullName,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                repo.description?.let { desc ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        desc,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusBadge(status, lost)
                    Spacer(Modifier.width(6.dp))
                    TierBadge(repo.tier)
                    Spacer(Modifier.width(8.dp))
                    repo.language?.let { lang ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(8.dp).clip(RoundedCornerShape(50))
                                    .background(languageColor(lang)),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(lang, fontSize = 11.sp)
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("★ ${repo.stargazerCount}", fontSize = 11.sp)
                    Spacer(Modifier.width(8.dp))
                    Text(repo.relativePushedAt(), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (repo.isOffline) {
                        Spacer(Modifier.width(6.dp))
                        Text("离线", fontSize = 10.sp, color = Color.Gray)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!repo.latestReleaseTag.isNullOrBlank()) {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(MaterialTheme.colorScheme.primaryContainer)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text("有产物 ${repo.latestReleaseTag}", fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                    // 情报源命中：P0 是「和解析/取流直接相关」的提交，优先单独标出来
                    if (repo.hitCount > 0) {
                        Spacer(Modifier.width(6.dp))
                        HitBadge(p0 = repo.p0Count, total = repo.hitCount)
                    }
                    Spacer(Modifier.width(6.dp))
                    GroupTags(groupTags)
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onStarClick, modifier = Modifier.size(28.dp)) {
                        Icon(
                            Icons.Filled.Star,
                            contentDescription = "收藏",
                            tint = if (repo.isStarred) Color(0xFFFFC107) else Color.Gray,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 一张卡片最多显示两个组标签，再多就挤掉状态信息了。 */
private fun groupTagsFor(
    databaseId: Long,
    groups: List<RepoGroup>,
    members: Map<Long, List<Long>>,
): List<RepoGroup> {
    val ids = members[databaseId].orEmpty().toSet()
    return groups.filter { it.id in ids }.take(2)
}

@Composable
private fun GroupTags(tags: List<RepoGroup>) {
    if (tags.isEmpty()) return
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tags.forEach { group ->
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(group.color).copy(alpha = 0.14f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(Color(group.color)))
                Spacer(Modifier.width(4.dp))
                Text(
                    group.name,
                    fontSize = 10.sp,
                    color = Color(group.color),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun StatusBadge(status: RepoStatus, lost: Boolean) {
    val (label, color) = if (lost) {
        "已失联" to Color.Gray
    } else when (status) {
        RepoStatus.ACTIVE -> "活跃" to Color(0xFF2E7D32)
        RepoStatus.MAINTAINED -> "维护中" to Color(0xFF1565C0)
        RepoStatus.STALE -> "疑似停更" to Color.Gray
        RepoStatus.NEW_VERSION -> "新版" to Color(0xFFC62828)
        RepoStatus.LOST -> "已失联" to Color.Gray
    }
    Text(
        label,
        fontSize = 10.sp,
        color = color,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/**
 * 技术分档徽章：A=解密实现（核心参考对象，红），B=接口痕迹（紫），C=无技术信号（灰）。
 * 项目目的是找 CENC/aes-ctr 逐帧解密 + moov 补丁的相同实现，A 档优先看。
 */
@Composable
private fun TierBadge(tier: TechTier) {
    val (label, color) = when (tier) {
        TechTier.A -> "解密实现" to Color(0xFFC62828)
        TechTier.B -> "接口痕迹" to Color(0xFF6A1B9A)
        TechTier.C -> "无技术信号" to Color.Gray
    }
    Text(
        label,
        fontSize = 10.sp,
        color = color,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun HitBadge(p0: Int, total: Int) {
    val isP0 = p0 > 0
    val color = if (isP0) Color(0xFFC62828) else Color(0xFF6A1B9A)
    Text(
        if (isP0) "P0 ×$p0" else "命中 $total",
        fontSize = 10.sp,
        color = color,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun ErrorStrip(error: ApiError, onDismiss: () -> Unit) {
    val message = when (error) {
        is ApiError.RateLimited -> "额度用尽，${io.sourceradar.core.network.ApiErrorMapper.formatReset(error.resetAt)} 恢复"
        ApiError.SecondaryLimit -> "请求过于频繁，已自动退避，请稍候"
        ApiError.Unauthorized -> "Token 已失效，已回退匿名模式"
        ApiError.NotFound -> "部分仓库已失联"
        is ApiError.Network -> "联网失败，显示上次同步的数据"
        is ApiError.Http -> "服务异常（${error.code}），显示上次同步的数据"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(message, fontSize = 11.sp, color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.weight(1f))
        Text("关闭", fontSize = 11.sp, color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.clickable { onDismiss() })
    }
}

/** 失联卡片用灰虚线边框，和正常仓库明确区分。 */
private fun Modifier.dashedBorder(color: Color, radius: Dp): Modifier = drawBehind {
    val strokeWidth = 1.dp.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f),
        size = Size(size.width - strokeWidth, size.height - strokeWidth),
        cornerRadius = CornerRadius(radius.toPx()),
        style = Stroke(
            width = strokeWidth,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx()), 0f),
        ),
    )
}

private fun languageColor(lang: String): Color = when (lang.lowercase(Locale.ROOT)) {
    "kotlin" -> Color(0xFFA97BFF)
    "java" -> Color(0xFFB07219)
    "python" -> Color(0xFF3572A5)
    "javascript" -> Color(0xFFF1E05A)
    "typescript" -> Color(0xFF3178C6)
    "shell" -> Color(0xFF89E051)
    "c" -> Color(0xFF555555)
    else -> Color(0xFF9E9E9E)
}

/** 快照时间距今多少小时；0 或未来时间返回 0（不误报）。 */
private fun dataStaleHours(epochMillis: Long): Long {
    if (epochMillis <= 0L) return 0L
    val diff = System.currentTimeMillis() - epochMillis
    return if (diff <= 0L) 0L else diff / 3_600_000L
}

/**
 * 扫库 cron 每 2 小时一轮；阈值 3 小时 = 一个周期 + 1 小时余量。
 * 从 6 小时下调：2026-12-16 上游 GitHub Actions 整段静默 3 小时（19:45→22:51），
 * 旧阈值下 App 全程无提示，用户只能自己从「数据截至」时间差里发现。
 * 3 小时不会误报——单轮 cron 最多延迟约 1 小时，正常刷新都在 2~3 小时内产出。
 */
private const val STALE_DATA_HOURS = 3L

private fun formatTime(epochMillis: Long): String {
    if (epochMillis <= 0L) return "--:--"
    val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    return fmt.format(Date(epochMillis))
}

/** 「上次看到」要带日期，只写 HH:mm 会分不清是今天还是昨天。 */
private fun formatDate(epochMillis: Long): String {
    if (epochMillis <= 0L) return "此前"
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(epochMillis))
}

/** ISO-8601 → epoch millis；解析不了返回 0，由调用方当成「无时间」。 */
private fun isoMillis(text: String): Long = try {
    java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli()
} catch (_: Throwable) {
    0L
}
