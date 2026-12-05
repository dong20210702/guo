package io.sourceradar.core.data

import io.sourceradar.core.model.HitCommit
import io.sourceradar.core.model.LinkedState
import io.sourceradar.core.model.ReleaseEvent
import io.sourceradar.core.model.Repo
import io.sourceradar.core.model.TechTier
import io.sourceradar.core.network.FeedReleaseEventDto
import io.sourceradar.core.network.FeedRepoDto

/**
 * 情报快照 DTO → 领域模型。
 *
 * 快照里没有的字段（nodeId / defaultBranch / 收藏态）从本地快照继承，
 * 保证合并后不会把用户已有的 GraphQL/REST 结果冲掉。
 */
internal fun FeedRepoDto.toRepo(local: Repo? = null): Repo? {
    val full = fullName.trim()
    if (id <= 0L || full.split('/').size != 2) return null
    val owner = full.substringBefore('/')
    val name = full.substringAfter('/')
    val totalHits = hitCount()
    // tier 优先用扫描器下发的；旧快照/种子缺字段时本地兜底
    val tier = TechTier.from(tier)
        ?: TierClassifier.classify(description, hits["P0"].orEmpty())
    return Repo(
        databaseId = id,
        nodeId = local?.nodeId,
        owner = owner,
        name = name,
        fullName = full,
        description = description,
        htmlUrl = "https://github.com/$full",
        // 快照不含头像地址，GitHub 头像 URL 可直接由 owner 推出，免一次请求
        avatarUrl = local?.avatarUrl ?: "https://github.com/$owner.png?size=96",
        stargazerCount = stars,
        forkCount = forks,
        language = language,
        defaultBranch = local?.defaultBranch ?: "main",
        pushedAt = pushedAt,
        latestReleaseTag = latestRelease?.tag?.takeIf { it.isNotBlank() } ?: local?.latestReleaseTag,
        latestReleasePublishedAt = latestRelease?.publishedAt ?: local?.latestReleasePublishedAt,
        linkedState = if (state.equals("LOST", ignoreCase = true)) LinkedState.LOST else LinkedState.LINKED,
        isStarred = local?.isStarred ?: false,
        isCustom = local?.isCustom ?: false,
        // 扫描该仓库时出错 → 这条记录可能停留在上一轮，按离线处理，不谎称是最新
        isOffline = !error.isNullOrBlank(),
        lastCheckedAt = System.currentTimeMillis(),
        hitCount = totalHits,
        p0Count = p0Hits(),
        gapDays = gapDays,
        latestCommitMessage = commits.firstOrNull()?.message
            ?.lineSequence()?.firstOrNull()?.trim()?.take(80)?.ifBlank { null },
        hitCommits = commits.asSequence()
            .map { c ->
                HitCommit(
                    sha = c.sha.take(10),
                    message = c.message.lineSequence().firstOrNull()?.trim().orEmpty(),
                    date = c.date,
                )
            }
            .filter { it.message.isNotBlank() }
            .take(MAX_HIT_COMMITS)
            .toList(),
        tier = tier,
    )
}

/** 详情页「最近命中提交」最多展示这么多条，再多列表会压过资源区。 */
private const val MAX_HIT_COMMITS = 5

/**
 * 快照里的发布事件 → 领域模型。
 *
 * 没有 tag 的直接丢掉：卡片的大标题就是版本号，没版本号的卡片是空壳。
 * 头像优先用扫描器给的，缺了才按 owner 拼 —— GitHub 头像地址是纯规则推导，
 * 不需要额外请求。
 */
internal fun FeedReleaseEventDto.toReleaseEvent(): ReleaseEvent? {
    val full = fullName.trim()
    if (full.isEmpty() || tag.isBlank()) return null
    val ownerName = owner.ifBlank { full.substringBefore('/') }
    return ReleaseEvent(
        databaseId = id,
        fullName = full,
        owner = ownerName,
        avatar = avatar?.takeIf { it.isNotBlank() }
            ?: "https://github.com/$ownerName.png?size=96",
        tag = tag,
        publishedAt = publishedAt,
        body = body?.takeIf { it.isNotBlank() },
        htmlUrl = htmlUrl,
        isNew = isNew,
        // 权威值（GitHub 勾选了 prerelease）与 tag 名推断取或：
        // 大量 DIY 客户端不勾这个框，直接把 beta / bate（拼错）/ local 写进 tag。
        // 旧快照根本没有 prerelease 字段，更依赖这层兜底。
        isPrerelease = prerelease || tag.isPrereleaseTag(),
    )
}

/**
 * tag 名判断预发布。刻意做成"宁可多判也不要漏"：
 * 用户要的是"只看稳定版"，把测试版漏进来会让这个开关失去意义。
 *
 * 覆盖真实快照里见过的写法：`v0.7.12-local.33`、`hongguotv-bate-v0.0.118`
 * （beta 拼错成 bate）、`v2-app-v4.6.126-305-beta`，以及常规的 alpha/rc/pre 等。
 * 注意不能匹配 `release`/`stable` 这类正向词里的子串。
 */
internal fun String.isPrereleaseTag(): Boolean {
    val lower = lowercase()
    return listOf(
        "beta", "bate", "alpha", "rc", "pre", "dev", "nightly", "snapshot",
        "canary", "local", "test", "debug", "preview", "exp", "draft",
    ).any { token ->
        // 用词边界近似：tag 里这些词前后通常是 - _ . 或数字/字母切换，
        // 用 contains 会把 "beta" 命中 "rebated" 之类，但版本 tag 里几乎不会出现，
        // 且这里宁可多判——代价只是多隐藏一条，用户随时能切回「全部」。
        lower.contains(token)
    }
}

/**
 * 关键词命中总数。`hits` 是 {"P0":[...], "P1":[...], "P2":[...]}，
 * P0 是「和解析/取流直接相关」，权重最高，卡片上单独展示。
 */
internal fun FeedRepoDto.hitCount(): Int = hits.let { map ->
    map["P0"].orEmpty().size + map["P1"].orEmpty().size + map["P2"].orEmpty().size
}

internal fun FeedRepoDto.p0Hits(): Int = hits["P0"].orEmpty().size
