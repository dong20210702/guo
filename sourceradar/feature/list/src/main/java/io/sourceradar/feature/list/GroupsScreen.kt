package io.sourceradar.feature.list
import androidx.compose.ui.state.ToggleableState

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sourceradar.core.model.RepoGroup

@Composable
fun GroupsScreen(
    viewModel: GroupsViewModel,
    onBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = "仓库分组与静音",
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
            Text("新建分组", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surfaceVariant),
            ) {
                Column(Modifier.padding(12.dp)) {
                    TextField(
                        value = state.nameInput,
                        onValueChange = viewModel::onNameChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = "例如：核心修复 / 备用观察",
                        useLabelAsPlaceholder = true,
                    )
                    Text("同名分组不会重复创建", fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Spacer(Modifier.height(10.dp))
                    Text("标签颜色", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        RepoGroup.PALETTE.forEach { color ->
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(Color(color))
                                    .clickable { viewModel.onColorChange(color) }
                                    .padding(3.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (state.colorInput == color) {
                                    Box(
                                        Modifier.size(12.dp).clip(CircleShape)
                                            .background(Color.White.copy(alpha = 0.9f)),
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = viewModel::addGroup, modifier = Modifier.fillMaxWidth()) {
                        Text("创建分组")
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Text("已有分组", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            if (state.groups.isEmpty()) {
                Text(
                    "还没有分组。建一个「核心修复」并把真正在跟的仓库打上标签，首页就能按组筛选。",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            } else {
                state.groups.forEach { group ->
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surfaceVariant),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(14.dp).clip(CircleShape).background(Color(group.color)),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(group.name, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    if (group.muted) "已静音：更新只进更新列表，不弹通知"
                                    else "有更新会弹通知",
                                    fontSize = 11.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                            Checkbox(
                                state = if (group.muted) ToggleableState.On else ToggleableState.Off,
                                onClick = { viewModel.setGroupMuted(group.id, !group.muted) },
                            )
                            IconButton(onClick = { viewModel.deleteGroup(group) }) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = "删除分组",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Text("给订阅仓库打标签", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                "点标签加入或移出该组。一个仓库可以属于多个组；只要有一个组静音，就不再弹它的通知。",
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(8.dp))
            if (state.groups.isEmpty()) {
                Text("先建一个分组，再回来打标签。", fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            } else if (state.repos.isEmpty()) {
                Text("还没有订阅仓库。去「订阅管理」添加，或在卡片上点星标收藏。", fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            } else {
                state.repos.forEach { repo ->
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surfaceVariant),
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text(
                                repo.fullName,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                state.groups.forEach { group ->
                                    val selected = group.id in state.members[repo.databaseId].orEmpty()
                                    SrChip(
                                        text = group.name,
                                        selected = selected,
                                        onClick = { viewModel.toggleRepoGroup(repo.databaseId, group.id) },
                                        dotColor = Color(group.color),
                                        selectedBackground = Color(group.color),
                                        selectedContentColor = Color.White,
                                    )
                                }
                            }
                        }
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

            Spacer(Modifier.height(20.dp))
            Text(
                "分组只在本机保存。想换机带走，到「订阅管理 → 导出」生成 JSON，在新机上导入即可。",
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}
