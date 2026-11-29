package io.sourceradar.core.network

import android.util.Log
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 本地令牌桶限流哨兵。
 *
 * 两个独立桶：
 *  - search：25/min（GitHub 匿名 10/min、token 30/min，留余量并统一按 25 保守控制）
 *  - core：4000/h（匿名 60/h，有 token 5000/h；这里保守，且 304 不计费所以实际更宽松）
 *
 * search 额外用 Mutex 串行化：burst 会触发 secondary rate limit（锁 1~5 分钟），
 * 串行比并发更划算。
 */
class RateGate(
    private val capacity: Int,
    private val windowMillis: Long,
    private val label: String,
) {
    private val mutex = Mutex()
    private var tokens = capacity
    private var windowStart = System.currentTimeMillis()

    /** 花一个配额前调用。若桶空则等待到下一窗口。 */
    suspend fun acquire() {
        // 串行化整个窗口 refill + 扣减，避免并发下计数错乱
        mutex.withLock {
            val now = System.currentTimeMillis()
            if (now - windowStart >= windowMillis) {
                tokens = capacity
                windowStart = now
            }
            while (tokens <= 0) {
                val waited = System.currentTimeMillis() - windowStart
                val wait = (windowMillis - waited).coerceAtLeast(100L)
                Log.d(TAG, "[$label] 桶空，等待 ${wait}ms 后重置")
                delay(wait)
                tokens = capacity
                windowStart = System.currentTimeMillis()
            }
            tokens--
            Log.d(TAG, "[$label] 扣 1，剩余 $tokens/$capacity")
        }
    }

    companion object {
        const val SEARCH_PER_MIN = 25
        const val CORE_PER_HOUR = 4000
        private const val TAG = "SR_RateGate"

        fun searchGate() = RateGate(SEARCH_PER_MIN, 60_000L, "search")
        fun coreGate() = RateGate(CORE_PER_HOUR, 3_600_000L, "core")
    }
}
