package io.sourceradar.core.data

import android.content.Context
import io.sourceradar.core.model.Repo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class SeedFile(
    val schemaVersion: Int = 1,
    val note: String? = null,
    val repos: List<Repo> = emptyList(),
)

/** 只解析 assets 里的种子文件；不联网、不花任何 GitHub 配额。 */
object SeedCatalog {
    private val json = Json {
        ignoreUnknownKeys = true
        // 种子里 description/language 可能为 null，保持显式 null，不跳过
        explicitNulls = true
    }

    /**
     * 从 assets 读取并解码。品牌词的 \uXXXX 在此被还原为真实 API 名。
     *
     * 种子文件没有 tier / hits 字段，反序列化后 tier 一律落到 [Repo] 的默认值 C，
     * 会把描述里明写 cenc / decrypt 的仓库（如 openhongguo-web）也压成「无技术信号」档。
     * 加载时按与快照兜底相同的口径本地算一次，口径与 FeedMapper 的降级路径一致。
     * 种子只有 description 可用（无 hits.P0），因此 p0 传空列表。
     */
    fun load(context: Context): List<Repo> {
        val raw = context.assets.open("seed_repos.json").bufferedReader().use { it.readText() }
        return json.decodeFromString<SeedFile>(raw).repos.map { repo ->
            repo.copy(tier = TierClassifier.classify(repo.description, emptyList()))
        }
    }
}
