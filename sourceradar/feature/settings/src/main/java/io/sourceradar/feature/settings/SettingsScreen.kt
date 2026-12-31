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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sourceradar.core.data.CheckFrequency
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 设置页：按 Miuix（HyperOS）偏好列表风格重排。
 *
 * 分组：GitHub Token / 后台检查与提醒 / 订阅与监控 / 网络 / 关于。
 * 原来的 Material3 Button 入口全部改成 ArrowPreference 行，开关与单选用
 * SwitchPreference / RadioButtonPreference，整页放在 Miuix 的 Card 分组里。
 */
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
            SmallTopAppBar(
                title = "设置",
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
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            // ---- GitHub Token ----
            SectionLabel("GitHub Token")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    TextField(
                        value = tokenState.input,
                        onValueChange = viewModel::onTokenChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = "可选；留空则匿名模式（REST 60/h）",
                        useLabelAsPlaceholder = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = viewModel::saveAndTest, enabled = !tokenState.checking) {
                            Text(if (tokenState.checking) "测试中…" else "保存并测试")
                        }
                        TextButton(text = "清除", onClick = viewModel::clearToken)
                    }
                    tokenState.result?.let { result ->
                        Spacer(Modifier.height(8.dp))
                        val text = if (result.valid) {
                            "有效 · core ${result.coreRemaining}/${result.coreLimit}" +
                                (result.graphqlRemaining?.let { " · GraphQL 剩余 $it" } ?: "")
                        } else {
                            "无效或匿名：core ${result.coreRemaining}/${result.coreLimit}（匿名上限 60）"
                        }
                        Text(
                            text,
                            fontSize = 12.sp,
                            color = if (result.valid) MiuixTheme.colorScheme.primary
                            else MiuixTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "有 token 时刷新走 GraphQL 一次批量查询（更省请求）；无 token 自动降级 REST 逐仓库查。",
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            // ---- 后台检查与提醒 ----
            SectionLabel("后台检查与提醒")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column {
                    frequencies.forEach { (freq, label) ->
                        RadioButtonPreference(
                            title = label,
                            selected = settings.frequency == freq,
                            onClick = { viewModel.setFrequency(freq) },
                        )
                    }
                    SwitchPreference(
                        title = "只在 Wi-Fi 下检查",
                        summary = "默认开启，避免消耗移动流量",
                        checked = settings.wifiOnly,
                        onCheckedChange = { viewModel.setWifiOnly(it) },
                    )
                    SwitchPreference(
                        title = "更新提醒",
                        summary = "收藏仓库有新版本时发合并通知",
                        checked = settings.remindersEnabled,
                        onCheckedChange = { enable ->
                            if (!enable) {
                                viewModel.setReminders(false)
                            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                requestPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                viewModel.setReminders(true)
                            }
                        },
                    )
                    if (permissionDenied &&
                        (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !viewModel.notificationsGranted())
                    ) {
                        Text(
                            "通知未授权，点击去系统设置开启",
                            fontSize = 11.sp,
                            color = MiuixTheme.colorScheme.error,
                            modifier = Modifier
                                .clickable(onClick = onOpenNotificationSettings)
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                    }
                    ArrowPreference(
                        title = "立即检查一次",
                        summary = "手动触发一轮后台检查",
                        onClick = viewModel::checkNow,
                    )
                }
            }

            // ---- 订阅与监控 ----
            SectionLabel("订阅与监控")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column {
                    ArrowPreference(
                        title = "查看额度用量",
                        summary = "GitHub API 剩余配额与趋势",
                        onClick = onOpenQuota,
                    )
                    ArrowPreference(
                        title = "管理自定义仓库 / 关键词 / 备份",
                        summary = "手动添加仓库、保存发现关键词与导入导出",
                        onClick = onOpenManage,
                    )
                    ArrowPreference(
                        title = "仓库分组与静音通知",
                        summary = "按分组筛选，支持单组静音",
                        onClick = onOpenGroups,
                    )
                    ArrowPreference(
                        title = "打开 topic 增量发现",
                        summary = "用关键词或 topic 搜索新仓库",
                        onClick = onOpenDiscover,
                    )
                }
            }

            // ---- 网络 ----
            SectionLabel("网络")
            Card(modifier = Modifier.fillMaxWidth()) {
                ArrowPreference(
                    title = "网络诊断",
                    summary = "刷新一直失败时先跑一次诊断：逐条探测取数线路，区分域名解析、连接超时还是线路被拒",
                    onClick = onOpenDiagnostics,
                )
            }

            // ---- 关于 / 免责声明 ----
            SectionLabel("关于")
            Card(
                modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp),
                colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.errorContainer),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "免责声明",
                        fontWeight = FontWeight.Bold,
                        color = MiuixTheme.colorScheme.onErrorContainer,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "本应用仅索引 GitHub 公开仓库的元数据，不托管、不分发任何受版权保护的内容。",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Spacer(Modifier.height(16.dp))
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
    )
}
