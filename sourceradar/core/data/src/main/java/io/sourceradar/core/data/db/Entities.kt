package io.sourceradar.core.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** 收藏表：主键 databaseId，跨改名稳定。 */
@Entity(tableName = "starred_repos")
data class StarredRepoEntity(
    @PrimaryKey val databaseId: Long,
    val nodeId: String?,
    val owner: String,
    val name: String,
    val fullName: String,
    val avatarUrl: String?,
    val defaultBranch: String = "main",
    val starredAt: Long = System.currentTimeMillis(),
)

/** 快照表：后台检查时与远端对比，判定「有变化才通知」。 */
@Entity(tableName = "repo_snapshots")
data class RepoSnapshotEntity(
    @PrimaryKey val databaseId: Long,
    val pushedAt: String?,
    val releaseTag: String?,
    val stargazerCount: Int,
    val isArchived: Boolean = false,
    val checkedAt: Long = System.currentTimeMillis(),
)

/** 更新事件：供「更新列表」页展示，通知点击后进这里。 */
@Entity(tableName = "update_events")
data class UpdateEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val databaseId: Long,
    val fullName: String,
    /** RELEASE / PUSH / ARCHIVED / LOST */
    val kind: String,
    val detail: String,
    val detectedAt: Long = System.currentTimeMillis(),
    val read: Boolean = false,
)

/** 用户自定义监控仓库：与种子目录分开存，但同样按 databaseId 合并。 */
@Entity(tableName = "custom_repos")
data class CustomRepoEntity(
    @PrimaryKey val databaseId: Long,
    val nodeId: String?,
    val owner: String,
    val name: String,
    val fullName: String,
    val avatarUrl: String?,
    val defaultBranch: String = "main",
    val addedAt: Long = System.currentTimeMillis(),
)

/** 关键词：给 topic 增量发现一键复用，不额外花配额。 */
@Entity(tableName = "watch_keywords")
data class WatchKeywordEntity(
    @PrimaryKey val keyword: String,
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * 用户自建分组。muted=1 的分组只静音系统通知，事件照常写 update_events。
 * name 大小写不敏感地唯一（导入时按名称匹配），由仓储层负责去重。
 */
@Entity(tableName = "repo_groups")
data class RepoGroupEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** ARGB Long（0xFFRRGGBB）。 */
    val color: Long = 0xFF2196F3L,
    val muted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * 仓库与分组的多对多关系。一个仓库可以同时属于多个组；
 * 只要命中的组里有一个 muted，就静音这个仓库的通知（静音优先）。
 */
@Entity(
    tableName = "repo_group_members",
    primaryKeys = ["databaseId", "groupId"],
    indices = [Index("groupId")],
)
data class RepoGroupMemberEntity(
    val databaseId: Long,
    val groupId: Long,
)

/** 额度采样：用量页的趋势来源，只保留最近若干条。 */
@Entity(tableName = "rate_limit_samples")
data class RateLimitSampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val capturedAt: Long,
    val authenticated: Boolean,
    val coreLimit: Int? = null,
    val coreRemaining: Int? = null,
    val coreReset: Long? = null,
    val searchLimit: Int? = null,
    val searchRemaining: Int? = null,
    val searchReset: Long? = null,
    val graphqlLimit: Int? = null,
    val graphqlRemaining: Int? = null,
    val graphqlReset: Long? = null,
    val graphqlCost: Int? = null,
    val source: String = "",
)

/**
 * 内置下载历史：按 url 去重，记录最后一次下载结果及其来源仓库。
 * [repoId] 是仓库的 databaseId，点击历史项直接跳 App 内详情页；
 * [filePath] 指向私有 filesDir/downloads/ 下的文件，若被系统清理则安装按钮自动隐藏。
 */
@Entity(tableName = "download_history")
data class DownloadHistoryEntity(
    @PrimaryKey val url: String,
    val name: String,
    val repoId: Long? = null,
    val repoFullName: String? = null,
    /** DONE / FAILED / CANCELLED，与 DownloadStatus 对应。 */
    val status: String = "DONE",
    val isApk: Boolean = false,
    val sizeBytes: Long = 0L,
    val filePath: String? = null,
    val downloadedAt: Long = System.currentTimeMillis(),
)
