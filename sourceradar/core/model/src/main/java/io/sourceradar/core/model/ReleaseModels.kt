package io.sourceradar.core.model

import kotlinx.serialization.Serializable

/** Release 里的一个下载产物。可空性按 GitHub assets 实际返回。 */
@Serializable
data class ReleaseAsset(
    val name: String,
    val size: Long = 0L,
    val contentType: String? = null,
    val downloadUrl: String,
    val kind: AssetKind = AssetKind.OTHER,
    /** 从文件名解析出的 ABI；arm64-v8a 优先高亮。 */
    val abi: String? = null,
)

enum class AssetKind { APK, DATA_PACKAGE, ARCHIVE, OTHER }

/**
 * 单条提交的完整信息。
 *
 * 情报快照里只留了首行（列表里那一行），用户点开要看全文和改了哪些文件，
 * 所以在点开时才拉一次 `/repos/{o}/{r}/commits/{sha}`（1 次 core 请求）。
 */
@Serializable
data class CommitDetail(
    val sha: String,
    /** 首行，列表和标题用。 */
    val title: String,
    /** 首行之后的正文（可能为空）。 */
    val body: String? = null,
    /** 完整 message（标题 + 正文），详情里原样显示。 */
    val message: String,
    val author: String? = null,
    val date: String? = null,
    val additions: Int = 0,
    val deletions: Int = 0,
    val files: List<CommitFile> = emptyList(),
)

/** 一次提交里改动的文件。 */
@Serializable
data class CommitFile(
    val path: String,
    val additions: Int = 0,
    val deletions: Int = 0,
    /** added / modified / removed / renamed */
    val status: String = "",
)

@Serializable
data class ReleaseInfo(
    val tagName: String,
    val publishedAt: String? = null,
    val body: String? = null,
    val assets: List<ReleaseAsset> = emptyList(),
    val htmlUrl: String = "",
)

/** 从 git tree 里识别出的配置文件路径（config.json / *.json）。 */
@Serializable
data class ConfigFile(
    val path: String,
    val kind: ConfigKind,
)

enum class ConfigKind { SUBSCRIPTION, DATA, UNKNOWN }

/** 一次详情页要展示的全部资源，聚合后交给 compose。 */
@Serializable
data class RepoResources(
    val releases: List<ReleaseInfo> = emptyList(),
    val configFiles: List<ConfigFile> = emptyList(),
    /** tree API 是否截断（>100k 条目时 GitHub 会截断，config 探测可能不完整）。 */
    val treeTruncated: Boolean = false,
    /** commit 标题（已过滤 Merge/chore/dependabot/README）。 */
    val commitTitles: List<String> = emptyList(),
    val loadedAt: Long = 0L,
    val error: String? = null,
)

/**
 * 订阅地址三变体：raw → jsdelivr → ghproxy 前缀。
 * 只构造/展示 URL，绝不自动打开（外链可能指向任意站点）。
 */
@Serializable
data class SubscriptionLink(
    val label: String,
    val url: String,
)

object SubscriptionLinks {
    /** 只有可信的 http(s) 链接才能在 UI 里作为可复制项展示。 */
    fun isSafeHttpUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.startsWith("https://") || lower.startsWith("http://")
    }

    /**
     * 按顺序给出三个变体：
     *  1. raw.githubusercontent.com/{owner}/{repo}/{ref}/{path}
     *  2. cdn.jsdelivr.net/gh/{owner}/{repo}@{ref}/{path}
     *  3. ghproxy 前缀 + raw
     * 镜像前缀域名是固定常量，不接受仓库元数据注入。
     */
    fun build(owner: String, repo: String, ref: String, path: String): List<SubscriptionLink> {
        val cleanRef = ref.ifBlank { "main" }
        val cleanPath = path.trimStart('/')
        val raw = "https://raw.githubusercontent.com/$owner/$repo/$cleanRef/$cleanPath"
        return listOf(
            SubscriptionLink("raw", raw),
            SubscriptionLink("jsDelivr", "https://cdn.jsdelivr.net/gh/$owner/$repo@$cleanRef/$cleanPath"),
            SubscriptionLink("镜像", "https://ghproxy.net/$raw"),
        ).filter { isSafeHttpUrl(it.url) }
    }
}

/** ABI 识别：arm64-v8a 优先，转换为「文件名含的 ABI」标签。 */
fun detectAbi(name: String): String? {
    val lower = name.lowercase()
    return when {
        lower.contains("arm64-v8a") || lower.contains("arm64") -> "arm64-v8a"
        lower.contains("armeabi-v7a") || lower.contains("armv7") -> "armeabi-v7a"
        lower.contains("x86_64") -> "x86_64"
        lower.contains("x86") -> "x86"
        else -> null
    }
}

/** 产物分类：.apk / .json|.zip 数据包 / 其它压缩包 / 其它。 */
fun classifyAsset(name: String): AssetKind {
    val lower = name.lowercase()
    return when {
        lower.endsWith(".apk") -> AssetKind.APK
        lower.endsWith(".json") || lower.endsWith(".zip") -> AssetKind.DATA_PACKAGE
        lower.endsWith(".tar.gz") || lower.endsWith(".7z") || lower.endsWith(".rar") -> AssetKind.ARCHIVE
        else -> AssetKind.OTHER
    }
}

/** commit 标题过滤：^Merge / ^chore / dependabot / ^Update README 全部丢弃。 */
fun filterCommitTitles(messages: List<String>, limit: Int = 5): List<String> =
    messages.map { it.lineSequence().firstOrNull().orEmpty().trim() }
        .filter { title ->
            title.isNotBlank() &&
                !title.startsWith("Merge", ignoreCase = true) &&
                !title.startsWith("chore", ignoreCase = true) &&
                !title.contains("dependabot", ignoreCase = true) &&
                !title.startsWith("Update README", ignoreCase = true)
        }
        .take(limit)
