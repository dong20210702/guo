package io.sourceradar.core.network

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 内置多线程下载器。
 *
 * 背景：系统 DownloadManager 单连接、进度不可控、完成后还要去通知栏找文件；
 * 对 GitHub Release 这类 302 到大文件的直链体验很差。这里用 Range 分段并发，
 * 实测 `release-assets.githubusercontent.com` 返回 206 + Accept-Ranges: bytes，
 * 因此 4 段并发能把大 APK 的下载时间压到接近单连接的 1/4（受带宽上限约束）。
 *
 * 存储：一律下载到 App 私有目录 `filesDir/downloads/`，不申请任何存储权限。
 * 安装：DONE 后由 UI 通过 FileProvider 生成 content:// URI 交给系统安装器。
 *
 * 降级：若服务端忽略 Range（返回 200 而非 206），自动改成单连接整文件下载，
 * 不因为不支持分段就整个失败。
 */
class Downloader private constructor(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // 独立 client：绝不复用 restClient —— 它带 AuthInterceptor（会把用户 token 发给
    // 302 之后的第三方 CDN）、EtagInterceptor（会补 Accept 头）、RateLimitInterceptor。
    // 下载走 GitHub 的 release 域名，不计 API core 配额，不需要任何 token。
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val dir = File(app.filesDir, "downloads").apply { mkdirs() }
    private val jobs = mutableMapOf<String, Job>()
    /** cancel() 先登记，协程据此停止 publish，避免 CANCELLED 被后续进度覆盖回去。 */
    private val cancelled = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    )

    private val _tasks = MutableStateFlow<Map<String, DownloadTask>>(emptyMap())
    val tasks: StateFlow<Map<String, DownloadTask>> = _tasks.asStateFlow()

    /** 同一 url 正在下载时不重复启动；DONE/FAILED/CANCELLED 后再点会重新开始。 */
    fun enqueue(
        url: String,
        name: String,
        isApk: Boolean,
        repoId: Long? = null,
        repoFullName: String? = null,
    ) {
        val key = url
        if (jobs[key]?.isActive == true) return
        cancelled.remove(key)
        val safeName = sanitize(name)
        val job = scope.launch {
            run(url, safeName, isApk, repoId, repoFullName)
        }
        jobs[key] = job
    }

    fun cancel(url: String) {
        cancelled.add(url)
        jobs[url]?.cancel()
        // 立即把状态改成 CANCELLED，不等协程收尾（用户点了就要看到反馈）
        _tasks.update { current ->
            val t = current[url] ?: return@update current
            current + (url to t.copy(status = DownloadStatus.CANCELLED, error = "已取消"))
        }
    }

    private suspend fun run(
        url: String,
        name: String,
        isApk: Boolean,
        repoId: Long?,
        repoFullName: String?,
    ) = withContext(Dispatchers.IO) {
        val ref = RepoRef(repoId, repoFullName)
        publish(url, name, DownloadStatus.RUNNING, isApk = isApk, ref = ref)
        val target = File(dir, name)

        try {
            // 第一步：探测总大小。用 Range: bytes=0-0 拿 Content-Range 里的 total，
            // 不用 HEAD —— GitHub 对 release 直链的 HEAD 有时不给 Content-Length。
            val probe = client.newCall(
                Request.Builder().url(url).header("Range", "bytes=0-0").build()
            ).execute().use { resp ->
                val code = resp.code
                val len = resp.header("Content-Length")?.toLongOrNull() ?: 0L
                val range = resp.header("Content-Range")
                val total = if (code == 206 && range != null) {
                    range.substringAfterLast('/').trim().toLongOrNull() ?: len
                } else if (code == 200) {
                    len // 服务端忽略 Range，total 就是整个文件
                } else {
                    throw IllegalStateException("探测失败（HTTP $code）")
                }
                val supportsRange = code == 206 && total > 0L
                total to supportsRange
            }
            val total = probe.first
            val supportsRange = probe.second
            if (total <= 0L) throw IllegalStateException("无法获取文件大小")

            publish(url, name, DownloadStatus.RUNNING, total = total, isApk = isApk, ref = ref)

            // 目标文件先按总大小占好位；RandomAccessFile.setLength 不会真的写完磁盘。
            val raf = RandomAccessFile(target, "rw")
            try {
                raf.setLength(total)
            } finally {
                raf.close()
            }

            val done = AtomicLong(0L)
            if (supportsRange && total >= MIN_MULTI_SIZE) {
                multiPart(url, total, name, done, isApk, ref)
            } else {
                singlePart(url, total, name, done, isApk, ref)
            }

            // 校验：实际字节数必须与探测值一致，否则宁可判失败也不给「安装」按钮
            val actual = target.length()
            if (actual != total) {
                target.delete()
                throw IllegalStateException("文件不完整（${actual}/${total} 字节）")
            }
            publish(
                url, name, DownloadStatus.DONE, done.get(), total, 100,
                file = target, isApk = isApk, ref = ref,
            )
        } catch (t: Throwable) {
            if (isCancelled(url, name)) {
                publish(url, name, DownloadStatus.CANCELLED, error = "已取消", isApk = isApk, ref = ref)
            } else {
                // 失败不删文件：下次重下会 setLength 覆盖，避免半截文件被误安装
                val msg = when (t) {
                    is java.io.IOException -> "网络中断（${t.javaClass.simpleName}）"
                    is IllegalStateException -> t.message ?: "下载失败"
                    else -> t.message ?: "下载失败"
                }
                publish(url, name, DownloadStatus.FAILED, error = msg, isApk = isApk, ref = ref)
            }
        } finally {
            jobs.remove(url)
        }
    }

    /** 4 段并发，每段写自己的区间；用 async + awaitAll 让任一段失败能整体抛错。 */
    private suspend fun multiPart(
        url: String,
        total: Long,
        name: String,
        done: AtomicLong,
        isApk: Boolean,
        ref: RepoRef,
    ) = coroutineScope {
        val partSize = total / PARTS
        val ranges = (0 until PARTS).map { i ->
            val start = i * partSize
            val end = if (i == PARTS - 1) total - 1 else (i + 1) * partSize - 1
            start to end
        }
        ranges.map { (start, end) ->
            async(Dispatchers.IO) {
                val request = Request.Builder()
                    .url(url)
                    .header("Range", "bytes=$start-$end")
                    .build()
                client.newCall(request).execute().use { resp ->
                    if (resp.code != 206) throw IllegalStateException("分段请求被拒（HTTP ${resp.code}）")
                    val body = resp.body ?: throw IllegalStateException("分段响应无内容")
                    val file = File(dir, name)
                    RandomAccessFile(file, "rw").use { raf ->
                        raf.seek(start)
                        body.byteStream().use { input ->
                            val buf = ByteArray(BUFFER_SIZE)
                            var read: Int
                            var written = 0L
                            while (input.read(buf).also { read = it } != -1) {
                                if (!coroutineContext.isActive) return@use
                                raf.write(buf, 0, read)
                                written += read
                                val now = done.addAndGet(read.toLong())
                                publishProgress(url, name, now, total, isApk, ref)
                            }
                            if (written != end - start + 1) {
                                throw IllegalStateException("分段长度不符（$start-$end）")
                            }
                        }
                    }
                }
            }
        }.awaitAll()
    }

    /** 单连接降级路径：整文件顺序写。 */
    private suspend fun singlePart(
        url: String,
        total: Long,
        name: String,
        done: AtomicLong,
        isApk: Boolean,
        ref: RepoRef,
    ) = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { resp ->
            if (resp.code != 200) throw IllegalStateException("下载失败（HTTP ${resp.code}）")
            val body = resp.body ?: throw IllegalStateException("响应无内容")
            val file = File(dir, name)
            RandomAccessFile(file, "rw").use { raf ->
                raf.setLength(0)
                body.byteStream().use { input ->
                    val buf = ByteArray(BUFFER_SIZE)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        if (!coroutineContext.isActive) return@withContext
                        raf.write(buf, 0, read)
                        val now = done.addAndGet(read.toLong())
                        publishProgress(url, name, now, total, isApk, ref)
                    }
                }
            }
        }
    }

    private fun publish(
        url: String,
        name: String,
        status: DownloadStatus,
        downloaded: Long = 0L,
        total: Long = 0L,
        progress: Int = 0,
        error: String? = null,
        file: File? = null,
        isApk: Boolean = false,
        ref: RepoRef = RepoRef(null, null),
    ) {
        _tasks.update { current ->
            current + (
                url to DownloadTask(
                    url, name, status, downloaded, total, progress, error, file, isApk,
                    ref.repoId, ref.repoFullName,
                )
            )
        }
    }

    private fun publishProgress(
        url: String,
        name: String,
        downloaded: Long,
        total: Long,
        isApk: Boolean,
        ref: RepoRef,
    ) {
        if (cancelled.contains(url)) return
        val pct = if (total > 0) ((downloaded * 100) / total).toInt().coerceIn(0, 100) else 0
        // 每段每次 write 都会调一次，节流到 1% 粒度，避免刷新过于频繁
        val prev = _tasks.value[url]?.progress ?: -1
        if (pct == prev && pct != 100) return
        _tasks.update { current ->
            val t = current[url] ?: DownloadTask(
                url, name, DownloadStatus.RUNNING, isApk = isApk,
                repoId = ref.repoId, repoFullName = ref.repoFullName,
            )
            if (t.status != DownloadStatus.RUNNING) current
            else current + (url to t.copy(downloaded = downloaded, total = total, progress = pct))
        }
    }

    /** 下载任务的来源仓库，随任务流透传给历史记录模块。 */
    private data class RepoRef(val repoId: Long?, val repoFullName: String?)

    private fun isCancelled(url: String, name: String): Boolean = cancelled.contains(url)

    private fun sanitize(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)
            .ifBlank { "download.bin" }
            .lowercase(Locale.ROOT)

    companion object {
        private const val PARTS = 4
        private const val BUFFER_SIZE = 64 * 1024
        /** 小于 2MB 的文件分段没有收益，反而多 3 次连接开销。 */
        private const val MIN_MULTI_SIZE = 2L * 1024 * 1024

        @Volatile
        private var instance: Downloader? = null

        fun get(context: Context): Downloader =
            instance ?: synchronized(this) {
                instance ?: Downloader(context.applicationContext).also { instance = it }
            }
    }
}
