package io.sourceradar.core.data

import io.sourceradar.core.data.db.RateLimitSampleEntity
import io.sourceradar.core.data.db.SrDao
import io.sourceradar.core.network.RateLimitSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 把网络层的额度观测落成样本。同一窗口里完全相同的读数只记一次，
 * 避免详情页连发 3 个 core 请求就把趋势图塞满重复点。
 */
class RateLimitRecorder(
    private val dao: SrDao,
    private val scope: CoroutineScope,
) {
    private val mutex = Mutex()
    private var lastSignature: String? = null
    private var lastAt: Long = 0L

    fun record(snapshot: RateLimitSnapshot) {
        val signature = listOf(
            snapshot.source,
            snapshot.core?.remaining,
            snapshot.search?.remaining,
            snapshot.graphql?.remaining,
        ).joinToString("|")
        scope.launch {
            mutex.withLock {
                val now = System.currentTimeMillis()
                if (signature == lastSignature && now - lastAt < DEDUPE_WINDOW) return@withLock
                lastSignature = signature
                lastAt = now
                dao.insertRateSample(snapshot.toEntity(capturedAt = now))
                dao.pruneRateSamples(before = now - RETENTION)
            }
        }
    }

    private fun RateLimitSnapshot.toEntity(capturedAt: Long) = RateLimitSampleEntity(
        capturedAt = capturedAt,
        authenticated = authenticated,
        coreLimit = core?.limit,
        coreRemaining = core?.remaining,
        coreReset = core?.resetEpochSec,
        searchLimit = search?.limit,
        searchRemaining = search?.remaining,
        searchReset = search?.resetEpochSec,
        graphqlLimit = graphql?.limit,
        graphqlRemaining = graphql?.remaining,
        graphqlReset = graphql?.resetEpochSec,
        graphqlCost = graphql?.cost,
        source = source,
    )

    private companion object {
        const val DEDUPE_WINDOW = 3_000L
        const val RETENTION = 7L * 24 * 60 * 60 * 1000
    }
}
