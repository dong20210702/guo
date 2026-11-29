package io.sourceradar.core.data

import android.util.Log
import io.sourceradar.core.network.FeedDto
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** 落盘的情报快照 + 抓取时间。 */
data class CachedFeed(val feed: FeedDto, val fetchedAt: Long)

/**
 * 情报快照的磁盘缓存。
 *
 * 为什么必须落盘：进程重启后 [_repos] 会从内置种子重建，情报字段（hits / gapDays）
 * 不落盘就会在每次冷启动时消失，列表看起来「回退」了。写文件而不是 Room，
 * 是因为这是一整块只读快照，没有查询需求，加表加迁移不划算。
 */
class FeedSnapshot(private val file: File) {

    @Serializable
    private data class Envelope(val fetchedAt: Long, val payload: FeedDto)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun read(): CachedFeed? {
        if (!file.exists()) return null
        return try {
            val env = json.decodeFromString<Envelope>(file.readText())
            if (env.payload.repos.isEmpty()) null else CachedFeed(env.payload, env.fetchedAt)
        } catch (t: Throwable) {
            Log.w(TAG, "情报快照读取失败，忽略缓存", t)
            null
        }
    }

    /** 原子写：先写 tmp 再 rename，避免写到一半被杀留下半个 JSON。 */
    fun write(feed: FeedDto, at: Long = System.currentTimeMillis()) {
        // 旧快照不覆盖新快照。jsDelivr 的 @main 有十几小时缓存，全部线路都只回
        // 旧货时（fetch 的 staleFallback 分支）会走到这里，不拦就会把磁盘上
        // 更新的那份换掉，下次冷启动直接回退。
        val incoming = parseMillis(feed.generatedAt)
        val existing = parseMillis(read()?.feed?.generatedAt)
        if (incoming != null && existing != null && incoming < existing) {
            Log.w(TAG, "跳过写入更旧的快照（incoming=${feed.generatedAt}）")
            return
        }
        try {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(Envelope.serializer(), Envelope(at, feed)))
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) {
                    tmp.delete()
                    Log.w(TAG, "情报快照落盘失败（rename）")
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "情报快照落盘失败", t)
        }
    }

    companion object {
        private const val TAG = "SR_FEED_SNAP"
        const val FILE_NAME = "feed_snapshot.json"

        fun create(dir: File): FeedSnapshot = FeedSnapshot(File(dir, FILE_NAME))

        private fun parseMillis(text: String?): Long? {
            if (text.isNullOrBlank()) return null
            return try {
                java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli()
            } catch (_: Throwable) {
                null
            }
        }
    }
}
