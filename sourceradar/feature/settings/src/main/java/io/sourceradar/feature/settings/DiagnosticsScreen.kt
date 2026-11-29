package io.sourceradar.feature.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.sourceradar.core.network.NetworkDiagnostics

/**
 * 网络诊断页。
 *
 * 触发背景：用户在代理环境下反复遇到「网络不可用」，而 GitHub 官方客户端在同一台
 * 手机上能正常打开 —— 这种矛盾没法靠改超时或加线路蒙对，必须让 App 自己把
 * 「DNS 通不通、TLS 通不通、哪条线路被拒」列出来。
 *
 * 一次只跑一轮、顺序探测：弱网并发只会互相抢带宽，测出来的反而不是单条线路的真实表现。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    onBack: () -> Unit,
    onRun: suspend () -> NetworkDiagnostics.Report,
    /** 上一轮取数轨迹：哪条线路、拿到多少字节、解析出几个仓库。 */
    onTrace: suspend () -> String = { "" },
    /** 一行刷新现状（成功/失败、多少个仓库、数据截至几点）。 */
    onSummary: suspend () -> String = { "" },
) {
    val context = LocalContext.current
    var report by remember { mutableStateOf<NetworkDiagnostics.Report?>(null) }
    var trace by remember { mutableStateOf("") }
    var summary by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(attempt) {
        running = true
        copied = false
        summary = onSummary()
        trace = onTrace()
        report = onRun()
        // 探测可能触发用户去刷新，回来再看一眼轨迹
        summary = onSummary()
        trace = onTrace()
        running = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("网络诊断") },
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "前面几条只读前 8KB，只能证明「能连上」；最后一条会把精简快照整包下完，"
                    + "那才是刷新时真正会发生的事。弱网下这一项可能要几十秒。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            when {
                running -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.padding(horizontal = 5.dp))
                    Text("正在探测，弱网下需要十几秒…", fontSize = 13.sp)
                }

                report != null -> {
                    val r = report!!
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (r.probes.any { it.ok }) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.errorContainer
                            },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text("结论", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Spacer(Modifier.height(4.dp))
                            Text(r.verdict, fontSize = 13.sp)
                        }
                    }

                    Text("线路", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    r.probes.forEach { p -> ProbeRow(p) }

                    Spacer(Modifier.height(4.dp))
                    Text("域名解析", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    r.dns.forEach { d ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text(d.host, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                            Text(
                                text = if (d.error != null) {
                                    "解析失败（${d.error}）"
                                } else {
                                    "${d.addresses.joinToString(", ")}    ${d.ms}ms"
                                },
                                fontSize = 11.sp,
                                color = if (d.error != null) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }

                    Spacer(Modifier.height(4.dp))
                    Text("刷新现状", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(
                        summary.ifBlank { "还没有刷新记录" },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Spacer(Modifier.height(4.dp))
                    Text("上一轮取数", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    if (trace.isBlank()) {
                        Text(
                            "还没有取数记录。回首页下拉刷新一次，再回来看这里就能知道远端实际给了什么。",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = trace,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 15.sp,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { attempt++ }, enabled = !running) { Text("重新检测") }
                OutlinedButton(
                    onClick = {
                        report?.let {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                as ClipboardManager
                            val extra = buildString {
                                if (summary.isNotBlank()) append("\n-- 刷新现状 --\n$summary")
                                if (trace.isNotBlank()) append("\n-- 上一轮取数 --\n$trace")
                            }
                            cm.setPrimaryClip(
                                ClipData.newPlainText("SourceRadar 诊断", it.asText() + extra),
                            )
                            copied = true
                        }
                    },
                    enabled = report != null && !running,
                ) { Text(if (copied) "已复制" else "复制结果") }
            }

            Text(
                "如果结论指向「流量没走代理」，请在代理软件里把本应用加入应用代理，或确认分流规则覆盖 "
                    + "api.github.com / raw.githubusercontent.com / jsdelivr.net。",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ProbeRow(p: NetworkDiagnostics.ProbeResult) {
    val ok = p.ok
    val status = when {
        ok -> "通  ${p.code}"
        p.code != null -> "HTTP ${p.code}"
        else -> "失败"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(p.label, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(
                status,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                color = if (ok) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
        }
        Text(
            text = buildString {
                append("首包 ${p.headMs}ms")
                if (p.totalMs > 0) append("  ·  整包 ${p.bytes}B / ${p.totalMs}ms")
                else if (ok) append("  ·  读到 ${p.bytes}B")
                p.error?.let { append("  ·  $it") }
            },
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        p.hint?.let {
            Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
        }
    }
}
