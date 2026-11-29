package io.sourceradar.feature.list

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuotaScreen(
    viewModel: QuotaViewModel,
    onBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val latest = state.samples.firstOrNull()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("额度用量") },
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
            Button(
                onClick = viewModel::refresh,
                enabled = !state.checking,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (state.checking) "读取中…" else "立即读取额度（免费）") }

            state.message?.let {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = viewModel::clearMessage) { Text("关闭") }
                }
            }

            Spacer(Modifier.height(16.dp))
            if (latest == null) {
                EmptyState(
                    title = "还没有额度样本",
                    message = "点上面的按钮读取一次；之后每次刷新、详情加载、搜索都会自动记录。",
                )
            } else {
                Text(
                    if (latest.authenticated) "已认证 · 采样于 ${formatTime(latest.capturedAt)}"
                    else "匿名模式 · 采样于 ${formatTime(latest.capturedAt)}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                BucketCard("REST core", latest.coreLimit, latest.coreRemaining, latest.coreReset, null)
                Spacer(Modifier.height(8.dp))
                BucketCard("REST search", latest.searchLimit, latest.searchRemaining, latest.searchReset, null)
                Spacer(Modifier.height(8.dp))
                BucketCard("GraphQL points", latest.graphqlLimit, latest.graphqlRemaining,
                    latest.graphqlReset, latest.graphqlCost)

                Spacer(Modifier.height(20.dp))
                Text("额度余量趋势", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text("最近 ${state.samples.size} 次采样的 REST core 剩余量", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                TrendBars(state.samples)
            }
        }
    }
}

@Composable
private fun BucketCard(
    title: String,
    limit: Int?,
    remaining: Int?,
    resetEpochSec: Long?,
    cost: Int?,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.weight(1f))
                val value = if (limit != null && remaining != null) "$remaining / $limit"
                else if (remaining != null) "剩余 $remaining"
                else "未采集"
                Text(value, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(8.dp))
            if (limit != null && remaining != null && limit > 0) {
                LinearProgressIndicator(
                    progress = { (remaining.toFloat() / limit.toFloat()).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)))
            }
            Spacer(Modifier.height(6.dp))
            val detail = buildString {
                append("重置：${formatReset(resetEpochSec)}")
                if (cost != null) append(" · 上次消耗 $cost points")
            }
            Text(detail, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TrendBars(samples: List<io.sourceradar.core.data.db.RateLimitSampleEntity>) {
    val points = samples.take(24).reversed().mapNotNull { it.coreRemaining?.toFloat() }
    if (points.isEmpty()) {
        Text("暂无 core 曲线数据", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val max = points.max().coerceAtLeast(1f)
    Row(
        modifier = Modifier.fillMaxWidth().height(80.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        points.forEach { value ->
            val ratio = (value / max).coerceIn(0.04f, 1f)
            Box(modifier = Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.BottomCenter) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height((80 * ratio).dp)
                        .clip(RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp))
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
    }
}

private fun formatReset(epochSec: Long?): String {
    if (epochSec == null || epochSec <= 0L) return "--:--"
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochSec * 1000))
}

private fun formatTime(epochMillis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(epochMillis))
