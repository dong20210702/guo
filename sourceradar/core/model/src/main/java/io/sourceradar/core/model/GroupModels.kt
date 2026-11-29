package io.sourceradar.core.model

import kotlinx.serialization.Serializable

/**
 * 用户自建的仓库分组标签。
 *
 * - 主键 id 是 Room 的自增 id，只在本机有效；跨设备导入时**按名称匹配**（见 [SubscriptionBackup]）。
 * - color 是 ARGB Long（0xFFRRGGBB），Compose 侧直接 `Color(color)`；用 Long 而不是 Int，
 *   是为了 JSON 里不出现负数，手写备份时也看得懂。
 * - muted = true 的分组：组内仓库有更新**仍然记事件**（更新列表可见），只是不弹系统通知。
 */
@Serializable
data class RepoGroup(
    val id: Long = 0L,
    val name: String,
    val color: Long = DEFAULT_COLOR,
    val muted: Boolean = false,
    val createdAt: Long = 0L,
) {
    companion object {
        const val DEFAULT_COLOR: Long = 0xFF2196F3L

        /** 新建分组的默认调色板，够区分又不刺眼；用户只能从这几色里选，避免配色失控。 */
        val PALETTE: List<Long> = listOf(
            0xFF2196F3L, // 蓝
            0xFF2E7D32L, // 绿
            0xFFC62828L, // 红
            0xFFEF6C00L, // 橙
            0xFF6A1B9AL, // 紫
            0xFF00838FL, // 青
            0xFFAD1457L, // 玫红
            0xFF616161L, // 灰
        )

        fun paletteIndex(color: Long): Int =
            PALETTE.indexOf(color).takeIf { it >= 0 } ?: 0
    }
}

/**
 * 一份可移植的订阅备份。
 *
 * 设计取舍：
 * - **分组用名称而不是本机自增 id** 写进仓库条目。换机后 id 一定不一样，名称是用户认得的
 *   稳定标识；导入时同名分组沿用本机现有颜色/静音设置，不覆盖本机。
 * - 仓库以 databaseId 为主键（跨改名稳定），fullName 只做展示与兜底。
 * - 导入是**合并**不是覆盖：本机已有的分组、仓库、关键词一律保留，只补缺的。
 */
@Serializable
data class SubscriptionBackup(
    val format: String = FORMAT,
    val version: Int = 1,
    val exportedAt: Long = 0L,
    val groups: List<BackupGroup> = emptyList(),
    val repos: List<BackupRepo> = emptyList(),
    val keywords: List<String> = emptyList(),
) {
    companion object {
        const val FORMAT = "sourceradar-subscriptions"
    }
}

@Serializable
data class BackupGroup(
    val name: String,
    val color: Long = RepoGroup.DEFAULT_COLOR,
    val muted: Boolean = false,
)

@Serializable
data class BackupRepo(
    val databaseId: Long,
    val fullName: String,
    val owner: String = "",
    val name: String = "",
    val nodeId: String? = null,
    val avatarUrl: String? = null,
    val defaultBranch: String = "main",
    /** 该仓库所属分组的名称列表（导入时按名称匹配本机分组）。 */
    val groups: List<String> = emptyList(),
)

/** 导入结果，UI 用它给出具体数字而不是笼统的「导入成功」。 */
data class ImportSummary(
    val groupsAdded: Int = 0,
    val reposAdded: Int = 0,
    val keywordsAdded: Int = 0,
    val skipped: Int = 0,
) {
    val total: Int get() = groupsAdded + reposAdded + keywordsAdded

    fun describe(): String = buildString {
        append("导入完成：新增 $groupsAdded 个分组、$reposAdded 个订阅、$keywordsAdded 个关键词")
        if (skipped > 0) append("，跳过 $skipped 条无效数据")
    }
}
