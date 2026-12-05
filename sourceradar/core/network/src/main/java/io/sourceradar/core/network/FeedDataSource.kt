package io.sourceradar.core.network

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 情报快照（由外部定时任务扫出来的 data.json）。
 *
 * 为什么要有这条通道：GitHub REST 要逐仓库查（每仓库 2 次 core 请求），
 * 匿名 60/h 撑不住几十个仓库；而这份快照一次 GET 就能拿到全部仓库的
 * pushed_at / latest_release / 命中关键词的提交，且自带「距上次推送几天」这种
 * App 自己算不出来的增量。因此优先走它，失败再退回逐仓库 REST。
 */
@Serializable
data class FeedDto(
    @SerialName("schema_version") val schemaVersion: Int = 0,
    @SerialName("generated_at") val generatedAt: String? = null,
    val stats: FeedStatsDto? = null,
    val repos: List<FeedRepoDto> = emptyList(),
    /** 近期版本发布事件流，按 published_at 倒序；首页「有新版」用它渲染活动流。 */
    val releases: List<FeedReleaseEventDto> = emptyList(),
)

@Serializable
data class FeedStatsDto(
    val total: Int = 0,
    val active: Int = 0,
    val revived: Int = 0,
    val lost: Int = 0,
    @SerialName("new_release") val newRelease: Int = 0,
)

/** 一条发布事件：谁在什么时候发了哪个版本，带 notes 正文摘要。 */
@Serializable
data class FeedReleaseEventDto(
    /** 仓库 databaseId，点击卡片跳详情页要用。 */
    val id: Long = 0,
    @SerialName("full_name") val fullName: String,
    val owner: String = "",
    val avatar: String? = null,
    val tag: String = "",
    @SerialName("published_at") val publishedAt: String? = null,
    /** Release 正文（已由扫描器截断），卡片上展示前几行。 */
    val body: String? = null,
    @SerialName("html_url") val htmlUrl: String? = null,
    /** 本轮扫描新出现的版本，用来加「新」标。 */
    @SerialName("is_new") val isNew: Boolean = false,
    /**
     * GitHub 原生预发布标记。旧快照没有这个字段（默认 false），
     * 所以 App 侧必须再从 tag 名推断，两者取或，见 FeedMapper。
     */
    val prerelease: Boolean = false,
)

@Serializable
data class FeedRepoDto(
    val id: Long,
    @SerialName("full_name") val fullName: String,
    val description: String? = null,
    val stars: Int = 0,
    val forks: Int = 0,
    val language: String? = null,
    @SerialName("pushed_at") val pushedAt: String? = null,
    @SerialName("gap_days") val gapDays: Double? = null,
    /** ACTIVE / STALE / REVIVED / LOST，由扫描器状态机给出。 */
    val state: String = "ACTIVE",
    @SerialName("latest_release") val latestRelease: FeedReleaseDto? = null,
    val commits: List<FeedCommitDto> = emptyList(),
    /** 命中的关键词，按 P0/P1/P2 分组。 */
    val hits: Map<String, List<String>> = emptyMap(),
    /** 扫描该仓库时的失败原因；非空说明这条记录可能是上一轮的旧值。 */
    val error: String? = null,
    @SerialName("renamed_from") val renamedFrom: String? = null,
    /** 技术分档 A/B/C，由 guo 扫描器下发；旧快照缺字段时为 null，App 本地兜底。 */
    val tier: String? = null,
)

@Serializable
data class FeedReleaseDto(
    val tag: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
    @SerialName("is_new") val isNew: Boolean = false,
    val body: String? = null,
    @SerialName("html_url") val htmlUrl: String? = null,
)

@Serializable
data class FeedCommitDto(
    val sha: String = "",
    val message: String = "",
    val date: String? = null,
)

/**
 * 情报快照数据源。一次请求拿全部仓库，不吃 GitHub core 配额的逐仓库开销。
 *
 * ### 一、先精简版、再全量
 *
 * 全量 `data.json` 现在 171KB，**而且这些线路都不返回 gzip**（实测 raw / jsDelivr
 * 都没有 `content-encoding`），也就是要原样传 171KB。用户实测链路在 0.8~1.7 K/s，
 * 那是三分多钟 —— 无论超时怎么调都不可能成功。
 *
 * 所以扫描器额外产出一份 `data-lite.json`：只带列表需要的字段（描述、star、
 * 语言、pushed_at、gap_days、state、最新版本号、命中关键词、最近 2 条命中提交），
 * 体积约 25KB，弱网三十秒内能下完。全量留作后续详情页按需加载。
 *
 * ### 二、整波连不上就止损
 *
 * 五条线路打的是五个不同域名，但如果**一条都连不上**（DNS 失败 / 连接超时），
 * 那基本是「本应用的流量没走代理」，继续等剩下的线路、再换文件重试都是白等。
 * 所以一波全灭即判定 [WaveOutcome.unreachable]，直接结束，不给用户干等一分钟。
 *
 * ### 三、只有 2xx 才算赢家
 *
 * v1.0.4 只要拿到响应头就算赢，于是 api.github.com 的 403（匿名配额耗尽）会赢下
 * 竞速、随后解析失败，而同波其它线路已经被取消 —— 等于白白浪费一轮。
 * 现在非 2xx 一律不当赢家，继续等别的线路。
 *
 * 安全红线：**带 Authorization 的 client 只能用于 api.github.com**。
 * 备用链路走第三方 CDN / 反代，必须用无 auth 的 client，
 * 否则会把用户 token 明文发给第三方。
 */
class FeedDataSource(
    /** 带 AuthInterceptor 的 client，仅用于 api.github.com。 */
    private val apiClient: OkHttpClient,
    /** 无任何拦截器的 client，仅用于 CDN 与反代。 */
    private val cdnClient: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
    /**
     * 本轮取数的轨迹落盘位置。null 表示只打 log。
     *
     * 为什么要落盘：之前四版都在调超时，而故障其实在「请求发出去拿到的东西不对」，
     * log 用户看不到、也贴不回来，只能靠猜。轨迹把「哪条线路、拿到几百字节、
     * 解析成几个仓库、generated_at 是多少」摊开写进文件，诊断页直接展示。
     */
    private val traceFile: File? = null,
) {

    private data class Source(
        val url: String,
        val accept: String?,
        /** true 才允许带 token。 */
        val useApiClient: Boolean,
        val label: String,
    )

    /** 已经拿到响应头（且 2xx）、还没读 body 的结果。 */
    private class Opened(val response: Response, val label: String)

    /** 本轮取数轨迹，够定位问题又不至于写成小说。 */
    private val trace = mutableListOf<String>()
    /** 前台刷新和后台检查可能同时取数，轨迹是共享的，加锁防止 ArrayList 并发写坏。 */
    private val traceLock = Any()

    /** 一波竞速的结果。 */
    private class WaveOutcome(
        val opened: Opened? = null,
        val lastError: ApiError? = null,
        /** 整波都是「连不上」：DNS / 超时 / TLS 失败。换线路换文件都不会好。 */
        val unreachable: Boolean = false,
    )

    /**
     * 第一波：四条最可能通的线路，**错峰启动**。
     *
     * 为什么不错峰全并发：用户链路上只有 api.github.com 走了代理，其余都是直连。
     * 四条同时发起时，那条唯一能通的线路要和三条注定超时的握手抢带宽，
     * 首包时间被拖到十几秒。改成 0 / 2.5 / 5 / 7.5 秒错峰，好线路先跑，
     * 后面几条仍在前赴后继，只是不再抢开局那几秒。
     */
    private fun fastWave(file: String) = listOf(
        Source(
            url = "https://api.github.com/repos/$OWNER/$REPO/contents/$file",
            accept = "application/vnd.github.raw",
            useApiClient = true,
            label = "api",
        ),
        Source(jsDelivr(file, "fastly.jsdelivr.net"), null, false, "jsdelivr-fastly"),
        Source(rawUrl(file), null, false, "raw"),
        Source(proxyUrl(file, "https://ghfast.top/"), null, false, "ghfast"),
    )

    /**
     * 第二波：反代与较慢的 jsDelivr 节点。第一波全灭才轮到它们。
     *
     * 2026-11-28 实测（同一份 data.json）：
     *
     * | 线路 | 结果 |
     * |---|---|
     * | `fastly` | 200，1.07s，内容最新 |
     * | `cdn` | 200，3.19s（但常回旧缓存） |
     * | `gcore` | 200，1.60s，**内容是 34 分钟前的旧版** |
     * | `raw` | 时通时不通，本人实测 25s 超时 |
     * | `ghfast.top` | 200，2.26s，最新 |
     * | `gh-proxy.com` | 200，1.60s，最新 |
     * | `ghproxy.net` | 20s 超时，返回**截断的 97KB** |
     * | `gh.llkk.cc` | 连不上（HTTP 000） |
     *
     * `ghproxy.net` / `gh.llkk.cc` 不再进池子 —— 只会白占并发和带宽。
     * `gcore` / `cdn` 保留但排后，它们的旧内容由新鲜度校验拦下。
     */
    private fun slowWave(file: String) = listOf(
        Source(jsDelivr(file, "cdn.jsdelivr.net"), null, false, "jsdelivr-cdn"),
        Source(jsDelivr(file, "gcore.jsdelivr.net"), null, false, "jsdelivr-gcore"),
        Source(proxyUrl(file, "https://gh-proxy.com/"), null, false, "gh-proxy"),
    )

    /**
     * @param notOlderThan 本地已缓存快照的 `generated_at`。比它旧的结果视为
     *   「CDN 在回旧货」，不直接采用 —— 否则一次竞速失败会把刚拉到的 15:35 数据
     *   换成 15:01 的。传 null 表示本地没有缓存，第一条成功的就用。
     */
    suspend fun fetch(notOlderThan: String? = null): FeedDto = withContext(Dispatchers.IO) {
        synchronized(traceLock) { trace.clear() }
        note("本地快照 generated_at=${notOlderThan ?: "无"}")
        try {
            val dto = fetchInner(notOlderThan)
            note("采用 generated_at=${dto.generatedAt}，仓库 ${dto.repos.size} 个，发布事件 ${dto.releases.size} 条")
            flushTrace("成功")
            dto
        } catch (t: Throwable) {
            note("全部线路失败：${t.javaClass.simpleName} ${t.message.orEmpty().take(90)}")
            flushTrace("失败")
            throw t
        }
    }

    private suspend fun fetchInner(notOlderThan: String?): FeedDto {
        val floor = parseGenerated(notOlderThan)
        var lastError: ApiError? = null
        var staleFallback: FeedDto? = null
        var staleAt = Long.MIN_VALUE

        for (file in listOf(LITE_FILE, FULL_FILE)) {
            var tierDone = false
            for (wave in listOf(fastWave(file), slowWave(file))) {
                if (tierDone) break

                val outcome = withTimeoutOrNull(WAVE_BUDGET_MS) { raceOpen(wave) }
                    ?: WaveOutcome(unreachable = true)
                outcome.lastError?.let { lastError = it }
                if (outcome.unreachable) {
                    note("$file 整波线路都连不上，判定网络层不通，结束本轮")
                    tierDone = true
                    break
                }
                val opened = outcome.opened
                if (opened == null) {
                    note("$file 一波全败：${outcome.lastError?.let { describe(it) } ?: "未知"}")
                    continue
                }
                note("$file 首包 OK via ${opened.label}")

                val dto = try {
                    readFeed(opened, file)
                } catch (e: ApiError) {
                    note("$file/${opened.label} 读取失败（${e::class.simpleName} ${e.message.orEmpty().take(60)}）")
                    lastError = e
                    // 404 = 仓库里确实没这个文件（精简版还没生成过），
                    // 换更多线路重试毫无意义，直接跳到下一档。
                    if (e is ApiError.NotFound) tierDone = true
                    continue
                }

                val gen = parseGenerated(dto.generatedAt)
                if (floor == null || gen == null || gen >= floor) {
                    return dto
                }
                note("${opened.label}/$file 内容偏旧（${dto.generatedAt}），继续试")
                if (gen > staleAt) {
                    staleAt = gen
                    staleFallback = dto
                }
            }
        }

        staleFallback?.let {
            note("所有线路都只回了旧快照，采用最新的 ${it.generatedAt}")
            return it
        }
        throw lastError ?: ApiError.Network(IOException("情报快照所有线路均不可达"))
    }

    /**
     * 一波内并发抢首包：多条线路错峰发起，第一个**拿到 2xx 响应头**的获胜。
     *
     * 这里只等到 `onResponse`，body 一个字都还没读 —— 这正是分两段超时的关键：
     * 首包阶段受 [HEAD_TIMEOUT_MS] 约束，传输阶段只受 readTimeout（两次数据包间隔）约束。
     * 竞速一旦分出胜负，其余连接立刻 cancel，把有限带宽全部让给赢家。
     */
    private suspend fun raceOpen(sources: List<Source>): WaveOutcome = coroutineScope {
        val channel = Channel<Result<Opened>>(Channel.UNLIMITED)
        val failures = mutableListOf<Throwable>()

        val jobs = sources.mapIndexed { index, source ->
            launch {
                if (index > 0) delay(index * STAGGER_MS)
                var opened: Opened? = null
                try {
                    val o = open(source)
                    opened = o
                    if (o.response.isSuccessful) {
                        channel.send(Result.success(o))
                        opened = null // 所有权移交给接收方，finally 不再关它
                    } else {
                        // 首包通了但状态码不对（403 配额、404 文件没生成）。
                        // 不当作赢家：继续等别的线路，否则 403 会赢下竞速再解析失败，
                        // 同波其它线路已经被取消，白浪费一轮。
                        channel.send(
                            Result.failure(
                                ApiErrorMapper.fromResponse(o.response)
                                    ?: ApiError.Http(o.response.code, ""),
                            ),
                        )
                    }
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    channel.send(Result.failure(t))
                } finally {
                    opened?.response?.close()
                }
            }
        }

        var winner: Opened? = null
        for (i in sources.indices) {
            val result = channel.receive()
            val ok = result.getOrNull()
            if (ok != null) {
                winner = ok
                break
            }
            result.exceptionOrNull()?.let { failures.add(it) }
        }

        jobs.forEach { it.cancel() }
        jobs.forEach { runCatching { it.join() } }
        // 竞速失败者可能也 open 成功了，把没人认领的关掉
        while (true) {
            val extra = channel.tryReceive().getOrNull() ?: break
            val o = extra.getOrNull()
            if (o != null && o !== winner) runCatching { o.response.close() }
            extra.exceptionOrNull()?.let { failures.add(it) }
        }

        when {
            winner != null -> WaveOutcome(opened = winner)
            // 全是「连不上」才算网络层不通；只要有一条是被服务端拒绝的（403/404），
            // 说明链路是通的，换线路换文件还有意义。
            failures.isNotEmpty() && failures.all { it.isUnreachable() } ->
                WaveOutcome(lastError = failures.first().toApiError(), unreachable = true)
            else -> WaveOutcome(lastError = failures.lastOrNull()?.toApiError())
        }
    }

    /**
     * 首包阶段：只等响应头。
     *
     * 用 `enqueue` 而不是 `execute()`：阻塞调用不响应协程取消，
     * [withTimeoutOrNull] 就形同虚设，竞速时只能干等 OkHttp 自己的超时。
     */
    private suspend fun open(source: Source): Opened {
        val builder = Request.Builder().url(source.url)
        source.accept?.let { builder.addHeader("Accept", it) }
        val client = if (source.useApiClient) apiClient else cdnClient
        val call = client.newCall(builder.build())

        val resp = withTimeoutOrNull(HEAD_TIMEOUT_MS) { call.await() }
            ?: run {
                call.cancel()
                throw ApiError.Network(SocketTimeoutException("${source.label} 首包超时"))
            }
        return Opened(resp, source.label)
    }

    /**
     * 传输阶段：不设总时长，受 OkHttp 的 readTimeout 保护（30 秒无新数据才断）。
     *
     * 慢网下 25KB 可能也要二三十秒，但只要还在吐字节就继续等 —— 这是唯一
     * 能让 0.8 K/s 的网络也刷出数据的做法。
     *
     * **必须校验「拿到的确实是快照」**：之前出现过 contents API 因为 Accept 被覆盖
     * 而返回文件元数据 JSON 的情况，那份 JSON 能被 [FeedDto] 反序列化成
     * `repos = []` 的空快照，于是 fetch「成功」但一个仓库都没有，刷新静默退回
     * 逐仓库 REST。空仓库列表一律当失败处理，让竞速去试下一条线路。
     */
    private fun readFeed(opened: Opened, file: String): FeedDto {
        opened.response.use { resp ->
            ApiErrorMapper.fromResponse(resp)?.let { throw it }
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) throw ApiError.Network(IOException("${opened.label} 空响应"))
            val dto = try {
                json.decodeFromString<FeedDto>(body)
            } catch (t: Throwable) {
                // 解析失败当作网络错误：多半是反代返回了 HTML 错误页或截断内容
                note("$file/${opened.label} 不是 JSON（${body.length}B，开头：${body.snippet()}）")
                throw ApiError.Network(t)
            }
            if (dto.repos.isEmpty()) {
                note("$file/${opened.label} 不是快照（${body.length}B，仓库 0 个，开头：${body.snippet()}）")
                throw ApiError.Network(IOException("${opened.label} 返回内容不是情报快照"))
            }
            note("$file/${opened.label} 解析成功（${body.length}B，仓库 ${dto.repos.size} 个）")
            return dto
        }
    }

    /** 最近一轮取数轨迹的纯文本，诊断页直接展示。 */
    fun readTrace(): String = traceFile?.let { f ->
        runCatching { if (f.exists()) f.readText() else "" }.getOrDefault("")
    }.orEmpty()

    /**
     * 本轮压根没取数（被节流 / 被跳过）时写一条说明。
     *
     * 不写的话轨迹文件是空的，诊断页只能显示「还没有取数记录」——
     * 用户会以为 App 连请求都没发，反而更难判断。
     */
    fun markSkipped(reason: String) {
        val f = traceFile ?: return
        runCatching {
            f.writeText(
                buildString {
                    appendLine("# 刷新轨迹 ${LocalDateTime.now().format(STAMP)}")
                    appendLine("结果：跳过（本轮没有发请求）")
                    appendLine("原因：$reason")
                },
            )
        }
    }

    private fun note(line: String) {
        Log.i(TAG, line)
        synchronized(traceLock) {
            if (trace.size < MAX_TRACE_LINES) trace.add("${LocalTime.now().format(CLOCK)} $line")
        }
    }

    private fun flushTrace(outcome: String) {
        val f = traceFile ?: return
        val lines = synchronized(traceLock) { trace.toList() }
        runCatching {
            val text = buildString {
                appendLine("# 刷新轨迹 ${LocalDateTime.now().format(STAMP)}")
                appendLine("结果：$outcome")
                lines.forEach { appendLine(it) }
            }
            val dir = f.parentFile
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeText(text)
            if (f.exists()) f.delete()
            tmp.renameTo(f)
        }.onFailure { Log.w(TAG, "轨迹写入失败：${it.javaClass.simpleName}") }
    }

    /** body 开头一段，用来在轨迹里一眼看出「拿到的是 HTML / 元数据 JSON / 截断」 */
    private fun String.snippet(n: Int = 70): String =
        replace('\n', ' ').replace('\r', ' ').trim().take(n)

    private fun describe(e: ApiError): String =
        "${e::class.simpleName}${e.message?.let { ": " + it.take(50) } ?: ""}"

    /**
     * OkHttp 的异步调用挂起化。可被协程取消 —— 取消时真的 cancel 掉底层连接，
     * 否则竞速失败者的 socket 会一直占着 radio，弱网下尤其亏。
     */
    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            try {
                cancel()
            } catch (_: Throwable) {
            }
        }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!cont.isCancelled) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                cont.resume(response)
            }
        })
    }

    private companion object {
        const val TAG = "SR_FEED"
        const val OWNER = "dong20210702"
        const val REPO = "guo"
        const val BRANCH = "main"

        const val MAX_TRACE_LINES = 32
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

        /** 全量快照，约 170KB，详情页才需要的字段都在里面。 */
        const val FULL_FILE = "data.json"

        /** 精简快照，约 25KB，列表 / 徽章 / 发布事件够用。优先拉它。 */
        const val LITE_FILE = "data-lite.json"

        /**
         * 首包超时。只覆盖 DNS / TLS / 等响应头，不含 body 传输。
         *
         * 20 秒而不是 8 秒：通过代理访问时 DNS 要走远端解析，TLS 握手的数据包
         * 还要绕一圈，弱网下 10 秒以上很常见。竞速是「谁先到用谁」，
         * 慢线路本来也没人等它，放宽不拖累正常情况。
         */
        const val HEAD_TIMEOUT_MS = 20_000L

        /** 一波的总预算。超了就放弃这一波，不让用户盯着转圈一分钟。 */
        const val WAVE_BUDGET_MS = 26_000L

        /** 错峰间隔：第 n 条线路延迟 n × 这个值再发起。 */
        const val STAGGER_MS = 2_500L

        fun jsDelivr(file: String, host: String) = "https://$host/gh/$OWNER/$REPO@$BRANCH/$file"

        fun rawUrl(file: String) = "https://raw.githubusercontent.com/$OWNER/$REPO/$BRANCH/$file"

        /** 反代只认完整 raw 地址：`https://ghfast.top/https://raw.githubusercontent.com/...` */
        fun proxyUrl(file: String, base: String) = "$base${rawUrl(file)}"

        /**
         * 解析 `generated_at`（形如 `2026-11-28T15:35:47+08:00`）。
         * 返回 null 表示「判断不了」，调用方按「可以直接用」处理 —— 宁可展示，
         * 也比因为格式没解析出来把唯一可用的线路丢掉强。
         */
        fun parseGenerated(text: String?): Long? {
            if (text.isNullOrBlank()) return null
            return try {
                java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli()
            } catch (_: Throwable) {
                null
            }
        }

        /** 这个异常是否说明「网络层面根本没通」，而不是「通了但被拒绝」。 */
        fun Throwable.isUnreachable(): Boolean = when (this) {
            is UnknownHostException,
            is ConnectException,
            is NoRouteToHostException,
            is SocketTimeoutException,
            is SSLException,
            -> true
            is ApiError.Network -> throwable.isUnreachable()
            else -> false
        }

        fun Throwable.toApiError(): ApiError =
            this as? ApiError ?: ApiError.Network(this as? Throwable ?: IOException("未知错误"))
    }
}
