package io.sourceradar.feature.settings

import android.Manifest
import android.os.Build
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sourceradar.core.data.CheckFrequency

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenQuota: () -> Unit,
    onOpenManage: () -> Unit,
    onOpenGroups: () -> Unit,
    onOpenDiscover: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenDownloadHistory: () -> Unit,
) {
    val frequencies = listOf(
        CheckFrequency.OFF to "关闭",
        CheckFrequency.DAILY to "每天 1 次",
        CheckFrequency.TWICE_DAILY to "每天 2 次",
    )
    val tokenState by viewModel.tokenState.collectAsStateWithLifecycle()
    val settings by viewModel.appSettings.collectAsStateWithLifecycle()

    // 通知权限：只在用户点「开启提醒」时请求；被拒后在下方常驻提示，不反复弹。
    var permissionDenied by remember { mutableStateOf(false) }
    val requestPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) viewModel.setReminders(true)
        else permissionDenied = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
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
            Text("GitHub Token", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = tokenState.input,
                onValueChange = viewModel::onTokenChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("可选；留空则匿名模式（REST 60/h）") },
                visualTransformation = PasswordVisualTransformation(),
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = viewModel::saveAndTest, enabled = !tokenState.checking) {
                    Text(if (tokenState.checking) "测试中…" else "保存并测试")
                }
                TextButton(onClick = viewModel::clearToken) { Text("清除") }
            }
            tokenState.result?.let { result ->
                Spacer(Modifier.height(6.dp))
                val text = if (result.valid) {
                    "有效 · core ${result.coreRemaining}/${result.coreLimit}" +
                        (result.graphqlRemaining?.let { " · GraphQL 剩余 $it" } ?: "")
                } else {
                    "无效或匿名：core ${result.coreRemaining}/${result.coreLimit}（匿名上限 60）"
                }
                Text(text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "有 token 时刷新走 GraphQL 一次批量查询（更省请求）；无 token 自动降级 REST 逐仓库查。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(24.dp))
            Text("后台检查", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(Modifier.padding(12.dp)) {
                    frequencies.forEach { (freq, label) ->
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .selectable(selected = settings.frequency == freq, onClick = { viewModel.setFrequency(freq) })
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = settings.frequency == freq,
                                onClick = { viewModel.setFrequency(freq) },
                            )
                            Spacer(Modifier.padding(start = 8.dp))
                            Text(label)
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth().clickable { viewModel.setWifiOnly(!settings.wifiOnly) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = settings.wifiOnly, onCheckedChange = { viewModel.setWifiOnly(it) })
                Spacer(Modifier.padding(start = 8.dp))
                Column {
                    Text("只在 Wi-Fi 下检查")
                    Text("默认开启，避免消耗移动流量", fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().clickable {
                    if (settings.remindersEnabled) {
                        viewModel.setReminders(false)
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        requestPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        viewModel.setReminders(true)
                    }
                }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = settings.remindersEnabled, onCheckedChange = {
                    if (settings.remindersEnabled) viewModel.setReminders(false)
                    else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        requestPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else viewModel.setReminders(true)
                })
                Spacer(Modifier.padding(start = 8.dp))
                Column {
                    Text("更新提醒")
                    Text("收藏仓库有新版本时发合并通知", fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (permissionDenied && (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !viewModel.notificationsGranted())) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "通知未授权，点击去系统设置开启",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.clickable(onClick = onOpenNotificationSettings),
                )
            }

            Spacer(Modifier.height(8.dp))
            TextButton(onClick = viewModel::checkNow) { Text("立即检查一次") }

            Spacer(Modifier.height(24.dp))
            Text("订阅与用量", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Button(onClick = onOpenQuota, modifier = Modifier.fillMaxWidth()) {
                Text("查看额度用量")
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = onOpenManage, modifier = Modifier.fillMaxWidth()) {
                Text("管理自定义仓库 / 关键词 / 备份")
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = onOpenGroups, modifier = Modifier.fillMaxWidth()) {
                Text("仓库分组与静音通知")
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = onOpenDownloadHistory, modifier = Modifier.fillMaxWidth()) {
                Text("下载历史（点击记录直达仓库）")
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onOpenDiscover, modifier = Modifier.fillMaxWidth()) {
                Text("打开 topic 增量发现")
            }

            Spacer(Modifier.height(24.dp))
            Text("网络", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                "刷新一直失败时先跑一次诊断：它会逐条探测取数线路，区分是域名解析、连接超时还是线路被拒。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onOpenDiagnostics, modifier = Modifier.fillMaxWidth()) {
                Text("网络诊断")
            }

            Spacer(Modifier.height(24.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("免责声明", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "本应用仅索引 GitHub 公开仓库的元数据，不托管、不分发任何受版权保护的内容。",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }
    }
}
