package io.sourceradar.core.model

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.temporal.ChronoUnit

/** 仓库链路状态。删库/私有化 → LOST；改名 301 → RENAMED（由 Step 2 静默改 fullName）。 */
@Serializable
enum class LinkedState { LINKED, RENAMED, LOST }

/**
 * 情报快照里命中关键词的一条提交。只做展示用途，不落 Room：
 * 它是「某时刻扫描到的线索」，不是仓库的固有属性。
 */
@Serializable
data class HitCommit(
    /** 7 位短 SHA，GitHub 可直接定位 /commit/{sha}。 */
    val sha: String = "",
    /** 提交标题（已截到首行）。 */
    val message: String = "",
    /** ISO-8601，如 2026-11-28T06:51:34Z */
    val date: String? = null,
)

/**
 * 一条版本发布事件，首页「有新版」按 GitHub 探索页的形状渲染成活动流。
 *
 * 和 [Repo] 的区别：Repo 回答「这个仓库现在什么样」，ReleaseEvent 回答
 * 「谁在什么时候发了哪个版本、说了什么」。同一仓库只会贡献当前最新的一个版本。
 */
@Serializable
data class ReleaseEvent(
    /** 仓库 databaseId；点击卡片跳详情页用，0 表示扫描器没给。 */
    val databaseId: Long = 0,
    val fullName: String = "",
    val owner: String = "",
    val avatar: String? = null,
    val tag: String = "",
    /** ISO-8601；排序和「N 小时前」都靠它。 */
    val publishedAt: String? = null,
    /** Release 正文（扫描器已截断到 600 字），卡片上只显示前几行。 */
    val body: String? = null,
    val htmlUrl: String? = null,
    /** 本轮扫描新出现的版本，卡片上打「新」标。 */
    val isNew: Boolean = false,
    /** 预发布：GitHub 原生 prerelease 标记或 tag 名含 beta/alpha/rc/local 等。 */
    val isPrerelease: Boolean = false,
) {
    /** 仓库短名，卡片第一行「owner / repo」用。 */
    val repoName: String get() = fullName.substringAfter('/', fullName)

    /**
     * 相对时间，按 GitHub 的口径：分钟 / 小时 / 天。
     * 解析不了就返回空串，卡片上那一格直接不显示，不硬编一个「未知」。
     */
    fun relativePublishedAt(now: Instant = Instant.now()): String {
        val instant = parseIso(publishedAt) ?: return ""
        val minutes = ChronoUnit.MINUTES.between(instant, now)
        return when {
            minutes < 1 -> "刚刚"
            minutes < 60 -> "${minutes} 分钟前"
            minutes < 60 * 24 -> "${minutes / 60} 小时前"
            minutes < 60 * 24 * 30 -> "${minutes / (60 * 24)} 天前"
            else -> "${minutes / (60 * 24 * 30)} 个月前"
        }
    }
}

internal fun parseIso(text: String?): Instant? {
    if (text.isNullOrBlank()) return null
    return try {
        java.time.OffsetDateTime.parse(text).toInstant()
    } catch (_: Throwable) {
        null
    }
}

/**
 * 仓库领域模型。主键是 databaseId（跨改名稳定），不是 owner/name。
 * 可空性按 GitHub REST 实际返回：description / language 都可能为 null。
 */
@Serializable
data class Repo(
    val databaseId: Long,
    /** GitHub 全局 relay node id（R_kgDO...），GraphQL nodes(ids:) 用；REST 也返回。 */
    val nodeId: String? = null,
    val owner: String,
    val name: String,
    val fullName: String,
    val description: String? = null,
    val htmlUrl: String = "",
    val avatarUrl: String? = null,
    val stargazerCount: Int = 0,
    val forkCount: Int = 0,
    val language: String? = null,
    /** 默认分支名（REST default_branch 免费附带），订阅地址拼 ref 用；种子缺省 main。 */
    val defaultBranch: String = "main",
    /** ISO-8601，如 2026-11-26T22:50:18Z */
    val pushedAt: String? = null,
    val latestReleaseTag: String? = null,
    val latestReleasePublishedAt: String? = null,
    val linkedState: LinkedState = LinkedState.LINKED,
    val isStarred: Boolean = false,
    /** 用户自定义监控项（Step 6）；与内置种子区分，便于删除与去重。 */
    val isCustom: Boolean = false,
    /** 用缓存/静态字段渲染，UI 显示「离线」角标 */
    val isOffline: Boolean = false,
    /** epoch millis，用于「数据截至 HH:mm」 */
    val lastCheckedAt: Long = 0L,
    /** 情报源命中的关键词总数；0 表示该仓库不来自情报源，或本轮未命中。 */
    val hitCount: Int = 0,
    /** 其中 P0（最相关）命中条数，卡片上优先展示这个。 */
    val p0Count: Int = 0,
    /** 扫描器给的「距上次推送多少天」，比本地用 ChronoUnit 算的略准（按扫描时刻）。 */
    val gapDays: Double? = null,
    /** 命中提交里最新一条的标题，卡片副标题用；null 表示无。 */
    val latestCommitMessage: String? = null,
    /** 命中的提交列表（最多 5 条），详情页「最近命中提交」用。 */
    val hitCommits: List<HitCommit> = emptyList(),
    /** 技术分档：A=解密实现 B=接口痕迹 C=无技术信号（兜底档）。扫描器下发，本地兜底。 */
    val tier: TechTier = TechTier.C,
)

/** 状态徽章。判定顺序：失联 > 新版(Release 晚于 push) > 活跃(30d&有Release) > 维护中(90d) > 疑似停更。 */
enum class RepoStatus { ACTIVE, MAINTAINED, STALE, LOST, NEW_VERSION }

fun Repo.status(now: Instant = Instant.now()): RepoStatus {
    if (linkedState == LinkedState.LOST) return RepoStatus.LOST
    val pushed = parseInstant(pushedAt)
    val released = parseInstant(latestReleasePublishedAt)
    // Release 发布时间晚于最后一次代码推送，才是真正的「新版」；不能把「有 Release」直接当新版。
    if (!latestReleaseTag.isNullOrBlank() && released != null &&
        (pushed == null || released.isAfter(pushed))
    ) {
        return RepoStatus.NEW_VERSION
    }
    val pushedTime = pushed ?: return RepoStatus.STALE
    val days = ChronoUnit.DAYS.between(pushedTime, now)
    return when {
        days < 30 && !latestReleaseTag.isNullOrBlank() -> RepoStatus.ACTIVE
        days < 90 -> RepoStatus.MAINTAINED
        else -> RepoStatus.STALE
    }
}

/** 「3 天前」相对时间。 */
fun Repo.relativePushedAt(now: Instant = Instant.now()): String {
    val t = parseInstant(pushedAt) ?: return "时间未知"
    val minutes = ChronoUnit.MINUTES.between(t, now).coerceAtLeast(0)
    return when {
        minutes < 1 -> "刚刚"
        minutes < 60 -> "$minutes 分钟前"
        minutes < 60 * 24 -> "${minutes / 60} 小时前"
        minutes < 60 * 24 * 30 -> "${minutes / (60 * 24)} 天前"
        minutes < 60 * 24 * 365 -> "${minutes / (60 * 24 * 30)} 个月前"
        else -> "${minutes / (60 * 24 * 365)} 年前"
    }
}

private fun parseInstant(iso: String?): Instant? =
    iso?.let { runCatching { Instant.parse(it) }.getOrNull() }
