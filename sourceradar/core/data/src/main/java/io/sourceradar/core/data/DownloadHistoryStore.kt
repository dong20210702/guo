package io.sourceradar.core.data

import android.content.Context
import io.sourceradar.core.data.db.DownloadHistoryEntity
import io.sourceradar.core.data.db.SrDatabase
import io.sourceradar.core.network.DownloadStatus
import io.sourceradar.core.network.Downloader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * 内置下载历史的持久化桥接。
 *
 * 依赖方向是 core:data → core:network，Downloader 无法直接写 Room，因此由本类
 * 订阅下载器任务流，在任务进入终态（DONE / FAILED / CANCELLED）时落库一次。
 * 按 url 主键去重：同一链接重下只更新时间、状态与文件，不产生重复条目。
 *
 * 不记录 RUNNING：进程被杀后内存任务会消失，落一条永远卡在「下载中」的记录没有意义。
 */
class DownloadHistoryStore private constructor(context: Context) {
    private val dao = SrDatabase.get(context).dao()
    private val downloader = Downloader.get(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** url → 已落库签名，避免同一终态在 StateFlow 重放时反复写库。 */
    private val persisted = ConcurrentHashMap<String, String>()

    private val _count = MutableStateFlow(0)
    /** 历史条数：首页入口可据此显示角标。 */
    val count: Flow<Int> = _count.asStateFlow()

    val history: Flow<List<DownloadHistoryEntity>> = dao.observeDownloadHistory()

    init {
        scope.launch {
            downloader.tasks.collect { tasks ->
                tasks.forEach { (url, task) ->
                    when (task.status) {
                        DownloadStatus.RUNNING -> persisted.remove(url)
                        DownloadStatus.DONE, DownloadStatus.FAILED, DownloadStatus.CANCELLED -> {
                            val sig = "${task.status}|${task.downloaded}|${task.progress}"
                            if (persisted[url] == sig) return@forEach
                            persisted[url] = sig
                            val entity = DownloadHistoryEntity(
                                url = url,
                                name = task.name,
                                repoId = task.repoId,
                                repoFullName = task.repoFullName,
                                status = task.status.name,
                                isApk = task.isApk,
                                sizeBytes = if (task.status == DownloadStatus.DONE) task.downloaded else task.total,
                                filePath = task.file?.absolutePath,
                                downloadedAt = System.currentTimeMillis(),
                            )
                            runCatching { dao.upsertDownloadHistory(entity) }
                        }
                    }
                }
            }
        }
        scope.launch {
            dao.observeDownloadHistory().collect { _count.value = it.size }
        }
    }

    suspend fun delete(url: String) {
        persisted.remove(url)
        dao.deleteDownloadHistory(url)
    }

    suspend fun clear() {
        persisted.clear()
        dao.clearDownloadHistory()
    }

    companion object {
        @Volatile
        private var instance: DownloadHistoryStore? = null

        fun get(context: Context): DownloadHistoryStore =
            instance ?: synchronized(this) {
                instance ?: DownloadHistoryStore(context.applicationContext).also { instance = it }
            }
    }
}
