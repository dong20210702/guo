package io.sourceradar.core.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/** WorkManager 入口：真正逻辑在 BackgroundChecker，Worker 只负责调度与重试语义。 */
class UpdateWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        return try {
            val repo = RepoCatalogRepository.get(applicationContext)
            repo.notifier.ensureChannel()
            repo.backgroundChecker.checkAndNotify()
            Result.success()
        } catch (t: Throwable) {
            // 网络类错误重试，其它不重试，避免无意义唤醒
            Result.failure()
        }
    }
}
