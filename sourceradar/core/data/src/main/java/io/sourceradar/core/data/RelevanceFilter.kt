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

    /**
     * 负向词：命中任意一个直接判为无关，优先级高于 KEYWORDS / CURATED。
     *
     * 为什么需要：guo 管道的 name_keywords 是宽白名单（hongguo/短剧/drama），
     * 2026-11-29 实测放进来了 Xposed 改包助手、AI 短剧生成流水线、AI 视频资源索引
     * 三个和取流解密毫无关系的项目。扫描侧已加 exclude_keywords 阻断新增，
     * 这里再兜一层，让历史快照里已经带上来的也立刻从列表消失。
     * 同样只作用于内置/快照来源；用户自己加的仍由 RepoCatalogRepository 放行。
     */
    private val EXCLUDED = listOf(
        "xposed", "awesome", "aigc", "comfyui", "ollama",
        "ai-video", "ai 视频", "ai视频", "ai 短剧", "ai短剧",
        "文生视频", "视频生成", "短剧生成", "短剧生产",
        "资源索引", "资源汇总",
        // 2026-11-29 第二批：付费下载器（果核）/ LSPosed 横屏 UI 模块。
        // 名字是正规 hongguo 客户端，泛词拦不住，只能用描述里的特征词。
        "免费试用", "无水印", "批量下载", "果核", "三源", "轻量模块", "横屏",
        // 2026-11-30：去广告规则 / 越狱净化插件（cdm-host 与 hongguo-web 保留，不动）。
        "shadowrocket", "去广告", "越狱", "净化",
    )

    /**
     * 精确黑名单：名字正规但经人工判定无关、且无法靠特征词安全区分的仓库。
     * full_name 全匹配，优先级最高，与扫描侧 admission.blacklist 保持一致。
     */
    private val BLOCKED = setOf(
        "lingxiaoyiyu-hub/hongguo-duanju-download",
        "yz418748196/hongguo-landscape-lite",
        "alanbulan/hongguo-shadowrocket",
        "5hux1n/hongguofn",
    )

    fun matches(repo: Repo): Boolean = matches(repo.fullName, repo.description)

    fun matches(fullName: String, description: String?): Boolean {
        val lower = fullName.lowercase(Locale.ROOT)
        if (lower in BLOCKED) return false
        val text = "$lower ${description.orEmpty()}".lowercase(Locale.ROOT)
        if (EXCLUDED.any { text.contains(it) }) return false
        if (lower in CURATED) return true
        return KEYWORDS.any { text.contains(it) }
    }

    /** 批量过滤，供内置种子和情报快照使用。 */
    fun filter(repos: List<Repo>): List<Repo> = repos.filter { matches(it) }
}
