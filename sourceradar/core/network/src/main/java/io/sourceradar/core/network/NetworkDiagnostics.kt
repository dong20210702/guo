package io.sourceradar.core.network

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * 线路诊断。存在的理由很直接：用户在弱网 / 代理环境下反复遇到「网络不可用」，
 * 而从 App 外部无法判断到底是 DNS 解析不了、TLS 握手被拦、连不上，还是服务端报错。
 * 四种原因的处理方式完全不同，猜是没用的，必须让 App 自己把事实列出来。
 *
 * 每条探测只读前 [SAMPLE_BYTES] 字节就断开 —— 目的是拿到「能不能连、多快出首包」，
 * 不是为了下完。这样即便 0.8 K/s 的链路也能在十几秒内跑完全部探测项。
 */
class NetworkDiagnostics(
    private val apiClient: OkHttpClient,
    private val cdnClient: OkHttpClient,
) {

    data class Target(
        val label: String,
        val url: String,
        /** true 才带 token。第三方线路必须 false。 */
        val useToken: Boolean,
        /**
         * true = 一直读到 EOF（不设 8KB 上限）。
         *
         * 只读 8KB 只能证明「首包通了」，证明不了「整包能下完」。用户这份报告里
         * 六条线路全是 206 + 8192B，可刷新照样失败 —— 缺的正是这一项。
         */
        val full: Boolean = false,
    )

    /** 单条探测结果。字段都是 UI 直接展示的，不做二次解释。 */
    data class ProbeResult(
        val label: String,
        val url: String,
        val ok: Boolean,
        /** HTTP 状态码；没拿到响应时为 null。 */
        val code: Int? = null,
        /** 从发起到拿到响应头的毫秒数，这个值最能反映「线路通不通」。 */
        val headMs: Long = 0,
        /** 读到最后一个字节的总耗时（整包探测才有意义）。 */
        val totalMs: Long = 0,
        /** 实际读到的字节数。 */
        val bytes: Long = 0,
        /** 失败时的异常类型 + 简短原因。 */
        val error: String? = null,
        /** 人话解释，给「看不懂异常名」的用户。 */
        val hint: String? = null,
    )

    data class DnsResult(
        val host: String,
        val ms: Long,
        val addresses: List<String> = emptyList(),
        val error: String? = null,
    )

    data class Report(
        val at: Long,
        val probes: List<ProbeResult>,
        val dns: List<DnsResult>,
    ) {
        /** 一句结论。UI 放在最上面，避免用户自己去比对七八行异常。 */
        val verdict: String
            get() {
                val domestic = probes.firstOrNull { it.label.contains("国内") }
                val anyForeign = probes.any { it.ok && !it.label.contains("国内") }
                val full = probes.firstOrNull { it.label.contains("整包") }
                val allDnsFail = dns.isNotEmpty() && dns.all { it.error != null }
                val allTimeout = probes.none { it.ok } && probes.any {
                    it.error?.contains("SocketTimeoutException") == true
                }
                return when {
                    // 整包能下完 = 刷新失败只可能是别的环节，别再往「网络」上归因
                    full?.ok == true ->
                        "网络没问题：整包 ${full.bytes}B 已完整下完（${full.totalMs}ms），刷新失败要查取数逻辑本身"
                    full != null && !full.ok && anyForeign ->
                        "首包通但整包下不完（${full.bytes}B 后中断：${full.error}）：链路吞吐太低或中途被掐"
                    anyForeign -> "至少有一条线路可用，刷新失败属于偶发或超时偏紧"
                    domestic?.ok == true && !anyForeign && allTimeout ->
                        "能连国内、所有境外线路连接超时：本应用的流量很可能没有走代理（分流规则未覆盖，或未加入应用代理）"
                    domestic?.ok == true && !anyForeign ->
                        "能连国内、境外线路全部失败：节点未生效或分流把 GitHub 走了直连"
                    domestic != null && !domestic.ok && allDnsFail ->
                        "连国内基线都不可达，且域名解析全部失败：设备当前没有可用网络"
                    domestic?.ok == false -> "国内基线也不可达：先检查设备网络本身"
                    else -> "请把这份结果发回，我按失败的那几条线路处理"
                }
            }

        /** 一键复制的纯文本，方便用户直接贴回来。 */
        fun asText(): String = buildString {
            appendLine("[SourceRadar 网络诊断]")
            appendLine("结论：$verdict")
            appendLine()
            appendLine("-- 线路 --")
            probes.forEach { p ->
                val status = when {
                    p.ok -> "OK ${p.code}"
                    p.code != null -> "HTTP ${p.code}"
                    else -> "FAIL"
                }
                append("${p.label.padEnd(16)} $status")
                if (p.ok) {
                    append(" | 首包 ${p.headMs}ms")
                    if (p.totalMs > 0) {
                        append(" | 整包 ${p.bytes}B / ${p.totalMs}ms")
                        append(" (${speed(p.bytes, p.totalMs)})")
                    } else {
                        append(" | 读到 ${p.bytes}B")
                    }
                }
                p.error?.let { append(" | $it") }
                appendLine()
            }
            appendLine()
            appendLine("-- DNS --")
            dns.forEach { d ->
                val body = if (d.error != null) d.error else "${d.addresses.joinToString(", ")} (${d.ms}ms)"
                appendLine("${d.host.padEnd(28)} $body")
            }
        }
    }

    /**
     * 跑一轮完整诊断。顺序执行，不并发 —— 弱网下并发只会互相抢带宽，
     * 反而测不出每条线路单独的真实表现。
     */
    suspend fun run(): Report = withContext(Dispatchers.IO) {
        val probes = TARGETS.map { probe(it) }
        val dns = TARGETS.map { it.url }
            .map { hostOf(it) }
            .distinct()
            .map { lookup(it) }
        Report(System.currentTimeMillis(), probes, dns)
    }

    private fun probe(target: Target): ProbeResult {
        val client = if (target.useToken) apiClient else cdnClient
        val builder = Request.Builder()
            .url(target.url)
            .header("Accept", "*/*")
        // 整包探测不能用 Range：要的就是「完整的 25KB 能不能一个字节不少地下完」。
        // 其它探测用 Range 让支持它的服务端只回前几 KB，不支持也无所谓，读够就断。
        if (!target.full) builder.header("Range", "bytes=0-${SAMPLE_BYTES - 1}")
        val call = client.newCall(builder.build())

        val start = SystemClock.elapsedRealtime()
        val response = try {
            call.execute()
        } catch (t: Throwable) {
            return ProbeResult(
                label = target.label,
                url = target.url,
                ok = false,
                headMs = SystemClock.elapsedRealtime() - start,
                error = "${t.javaClass.simpleName}: ${t.message.orEmpty().take(60)}",
                hint = hintFor(t),
            )
        }

        return response.use { resp ->
            val headMs = SystemClock.elapsedRealtime() - start
            val limit = if (target.full) Long.MAX_VALUE else SAMPLE_BYTES
            val budget = if (target.full) FULL_BUDGET_MS else BODY_BUDGET_MS
            var read = 0L
            var completed = false
            val deadline = SystemClock.elapsedRealtime() + budget
            val bodyError = try {
                resp.body?.byteStream()?.use { input ->
                    val buffer = ByteArray(4096)
                    while (read < limit && SystemClock.elapsedRealtime() < deadline) {
                        val n = input.read(buffer)
                        if (n < 0) {
                            completed = true
                            break
                        }
                        read += n
                    }
                }
                null
            } catch (t: Throwable) {
                "${t.javaClass.simpleName}: ${t.message.orEmpty().take(40)}"
            }
            val elapsed = SystemClock.elapsedRealtime() - start

            ProbeResult(
                label = target.label,
                url = target.url,
                // 整包探测必须真的读到 EOF 才算通；读了一半就断＝失败
                ok = resp.isSuccessful && (!target.full || (completed && bodyError == null)),
                code = resp.code,
                headMs = headMs,
                totalMs = if (target.full) elapsed else 0,
                bytes = read,
                error = when {
                    !resp.isSuccessful -> "HTTP ${resp.code} ${resp.message}".trim()
                    bodyError != null -> "传输中断 $bodyError"
                    read == 0L -> "响应体为空"
                    target.full && !completed -> "读到 ${read}B 后超时（${budget / 1000}s 内没下完）"
                    else -> null
                },
            )
        }
    }

    private fun lookup(host: String): DnsResult {
        val start = SystemClock.elapsedRealtime()
        return try {
            val list = InetAddress.getAllByName(host).map { it.hostAddress.orEmpty() }
            DnsResult(host, SystemClock.elapsedRealtime() - start, list)
        } catch (t: Throwable) {
            DnsResult(host, SystemClock.elapsedRealtime() - start, error = "${t.javaClass.simpleName}")
        }
    }

    private fun hintFor(t: Throwable): String? = when (t) {
        is UnknownHostException -> "域名解析失败（DNS 污染或代理未接管 DNS）"
        is SocketTimeoutException -> "连接超时（没连上，通常是被墙或未走代理）"
        is SSLPeerUnverifiedException -> "证书校验失败（可能被中间人代理拦截）"
        is SSLHandshakeException -> "TLS 握手失败（线路被干扰）"
        is IOException -> "连接被中断"
        else -> null
    }

    private fun hostOf(url: String): String =
        url.substringAfter("://").substringBefore('/').substringBefore(':')

    private companion object {
        const val TAG = "SR_DIAG"
        const val SAMPLE_BYTES = 8L * 1024
        const val BODY_BUDGET_MS = 6_000L
        /** 整包探测（25KB）的预算。弱网下要给它足够时间，否则又把「慢」误判成「不通」。 */
        const val FULL_BUDGET_MS = 45_000L

        /**
         * 探测项顺序有讲究：第一项是国内基线。它能通而境外全不通，
         * 就说明问题不在 GitHub、而在「本应用的流量没走代理」——
         * 这正是「GitHub 官方 App 能开、我们不行」最常见的原因。
         */
        val TARGETS = listOf(
            Target("国内基线", "https://www.baidu.com/", false),
            Target("api.github.com", "https://api.github.com/zen", true),
            Target("github.com", "https://github.com/dong20210702/guo", true),
            Target("jsdelivr-fastly", "https://fastly.jsdelivr.net/gh/dong20210702/guo@main/data.json", false),
            Target("jsdelivr-cdn", "https://cdn.jsdelivr.net/gh/dong20210702/guo@main/data.json", false),
            Target("ghfast.top", "https://ghfast.top/https://raw.githubusercontent.com/dong20210702/guo/main/data.json", false),
            // 最后一项：完整下完一份精简快照。放最后是因为它最耗时，
            // 而且它才是真正对应「刷新时会发生什么」的那一项 —— 前面几条只读 8KB。
            Target(
                label = "整包·fastly",
                url = "https://fastly.jsdelivr.net/gh/dong20210702/guo@main/data-lite.json",
                useToken = false,
                full = true,
            ),
        )
    }
}

/** 有效吞吐，写进报告比单看字节数直观得多。放在文件级是因为 [NetworkDiagnostics.Report] 也要用。 */
private fun speed(bytes: Long, ms: Long): String {
    if (ms <= 0L) return "—"
    val kbPerSec = bytes.toDouble() / 1024.0 / (ms / 1000.0)
    return if (kbPerSec >= 1024) {
        String.format(Locale.US, "%.1f MB/s", kbPerSec / 1024.0)
    } else {
        String.format(Locale.US, "%.1f KB/s", kbPerSec)
    }
}
