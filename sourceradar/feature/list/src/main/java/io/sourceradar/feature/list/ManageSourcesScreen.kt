package io.sourceradar.feature.list

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale

@Composable
fun ManageSourcesScreen(
    viewModel: ManageSourcesViewModel,
    onBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // SAF 文件选择器：导出用创建文档，导入用打开文档。都不需要存储权限。
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri -> if (uri != null) viewModel.exportTo(uri) }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) viewModel.importFrom(uri) }

    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = "订阅管理",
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
            Text("自定义仓库", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            TextField(
                value = state.repoInput,
                onValueChange = viewModel::onRepoInputChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = "owner/repo",
                useLabelAsPlaceholder = true,
            )
            Text("会先验证仓库存在，再按 databaseId 加入监控", fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = viewModel::addRepo,
                enabled = !state.busy && state.repoInput.isNotBlank(),
            ) { Text(if (state.busy) "处理中…" else "添加仓库") }

            Spacer(Modifier.height(12.dp))
            if (state.customRepos.isEmpty()) {
                Text("还没有自定义仓库", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            } else {
                state.customRepos.forEach { repo ->
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surfaceVariant),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(repo.fullName, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("★ ${repo.stargazerCount}", fontSize = 11.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                            IconButton(onClick = { viewModel.removeRepo(repo) }) {
                                Icon(Icons.Filled.Delete, contentDescription = "移除仓库", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            Text("发现关键词", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            TextField(
                value = state.keywordInput,
                onValueChange = viewModel::onKeywordInputChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = "例如 android-player",
                useLabelAsPlaceholder = true,
            )
            Text("保存到本地，可在「增量发现」里一键搜索", fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = viewModel::addKeyword,
                enabled = !state.busy && state.keywordInput.isNotBlank(),
            ) { Text("保存关键词") }

            Spacer(Modifier.height(12.dp))
            if (state.keywords.isEmpty()) {
                Text("还没有保存的关键词", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.keywords.forEach { keyword ->
                        SrChip(
                            text = "$keyword ×",
                            selected = false,
                            onClick = { viewModel.removeKeyword(keyword) },
                        )
                    }
                }
            }

            state.message?.let { message ->
                Spacer(Modifier.height(12.dp))
                Text(
                    message,
                    fontSize = 12.sp,
                    color = if (state.isError) MiuixTheme.colorScheme.error
                    else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.clickable { viewModel.clearMessage() },
                )
            }

            Spacer(Modifier.height(24.dp))
            Text("订阅列表备份", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                "导出包含收藏/自定义仓库、分组颜色与静音设置、关键词；导入按 databaseId 和分组名合并，不覆盖本机已有数据。",
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", Locale.getDefault())
                            .format(java.util.Date())
                        exportLauncher.launch("sourceradar-subscriptions-$stamp.json")
                    },
                    enabled = !state.busy,
                ) { Text("导出 JSON") }
                Button(
                    onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                    enabled = !state.busy,
                ) { Text("导入（合并）") }
            }

            Spacer(Modifier.height(24.dp))
            Text(
                "所有项目按 pushedAt 倒序展示；自定义仓库会一起进入后台检查，分组静音只影响通知、不影响事件记录。",
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}
