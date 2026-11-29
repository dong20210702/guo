package io.sourceradar.core.data

import io.sourceradar.core.model.Repo
import java.util.Locale

/**
 * 相关性过滤：只保留「和修复 cenc 解密 / 取流签名 / DRM 有关」的仓库。
 *
 * 为什么需要它：内置种子曾混进一批 TVBox 播放源、IPTV 频道源、通用聚合客户端，
 * 它们和「红果 cenc 解析」没有关系，把真正要看的仓库挤到列表深处。
 * 过滤只作用于**内置来源和情报快照**；用户自己添加或收藏的仓库永远保留 ——
 * 用户主动加的东西，轮不到 App 替他判断相关性。
 */
object RelevanceFilter {

    /**
     * 命中任意一个就算相关。分两类：
     *  - 品牌/平台：认出「这是红果/番茄/短剧这条线的项目」
     *  - 技术：认出「这个项目在啃 cenc 解密、Widevine/DRM、取流签名」
     * 英文关键词一律小写后做子串匹配；中文关键词本身足够长，不需要分词。
     */
    private val KEYWORDS = listOf(
        // 品牌 / 平台
        "hongguo", "红果", "fqnovel", "番茄", "fanqie", "短剧",
        // 解密 / DRM / 取流
        "cenc", "metasec", "argus", "medusa", "klink",
        "widevine", "drm", "cdm", "pssh", "mp4decrypt", "shaka",
        "解密", "取流",
    )

    /**
     * 人工确认过相关性、但名字和描述都不含关键词的仓库。
     * 例：`Xanerix/guoapp` 的描述只写「Flutter 多端独立影视应用」，靠字符串永远判不出来，
     * 但它是情报源里长期活跃的红果系客户端，不能因为描述含糊就被滤掉。
     */
    private val CURATED = setOf("xanerix/guoapp")

    fun matches(repo: Repo): Boolean = matches(repo.fullName, repo.description)

    fun matches(fullName: String, description: String?): Boolean {
        val lower = fullName.lowercase(Locale.ROOT)
        if (lower in CURATED) return true
        val text = "$lower ${description.orEmpty()}".lowercase(Locale.ROOT)
        return KEYWORDS.any { text.contains(it) }
    }

    /** 批量过滤，供内置种子和情报快照使用。 */
    fun filter(repos: List<Repo>): List<Repo> = repos.filter { matches(it) }
}
