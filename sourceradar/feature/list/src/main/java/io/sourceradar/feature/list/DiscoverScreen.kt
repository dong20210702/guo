package io.sourceradar.feature.list

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sourceradar.core.data.DiscoverMode
import io.sourceradar.core.model.Repo
import io.sourceradar.core.model.relativePushedAt
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoverScreen(
    viewModel: DiscoverViewModel,
    onBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("增量发现") },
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
            Text(
                "增量起点：${formatDate(state.lastDiscoverAt)}" +
                    if (state.lastDiscoverAt == 0L) "（首次运行按最近 7 天）" else "（上次成功发现）",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))

            OutlinedTextField(
                value = state.query,
                onValueChange = viewModel::onQueryChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = {
                    Text(if (state.mode == DiscoverMode.TOPIC) "topic 名称，例如 android-player" else "关键词")
                },
            )
            Spacer(Modifier.height(8.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.mode == DiscoverMode.TOPIC,
                    onClick = { viewModel.onModeChange(DiscoverMode.TOPIC) },
                    label = { Text("Topic") },
                )
                FilterChip(
                    selected = state.mode == DiscoverMode.KEYWORD,
                    onClick = { viewModel.onModeChange(DiscoverMode.KEYWORD) },
                    label = { Text("关键词") },
                )
            }

            if (state.keywords.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text("已保存关键词", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    state.keywords.forEach { keyword ->
                        AssistChip(onClick = { viewModel.pickKeyword(keyword) }, label = { Text(keyword) })
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Button(
                onClick = viewModel::search,
                enabled = !state.loading && state.query.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (state.loading) "搜索中…" else "搜索新增仓库") }

            state.error?.let { error ->
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(error, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                    TextButton(onClick = viewModel::clearError) { Text("关闭") }
                }
            }

            Spacer(Modifier.height(12.dp))
            when {
                state.loading -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(3) { RepoCardSkeleton() }
                }

                !state.hasSearched -> Text(
                    "搜索使用独立的 search 配额；结果会排除已在监控中的仓库。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                state.results.isEmpty() -> EmptyState(
                    title = "暂无新增仓库",
                    message = "本轮没有匹配项，或结果都已在监控中",
                )

                else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("找到 ${state.results.size} 个候选仓库", fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    state.results.forEach { repo ->
                        DiscoveredRepoCard(
                            repo = repo,
                            added = repo.databaseId in state.addedIds,
                            onAdd = { viewModel.add(repo) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoveredRepoCard(
    repo: Repo,
    added: Boolean,
    onAdd: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(repo.fullName, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            repo.description?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("★ ${repo.stargazerCount}", fontSize = 11.sp)
                Spacer(Modifier.width(8.dp))
                repo.language?.let {
                    Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(8.dp))
                }
                Text(repo.relativePushedAt(), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Button(onClick = onAdd, enabled = !added) {
                    Text(if (added) "已加入" else "加入监控")
                }
            }
        }
    }
}

private fun formatDate(epochMillis: Long): String {
    if (epochMillis <= 0L) return "最近 7 天"
    return SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(epochMillis))
}
