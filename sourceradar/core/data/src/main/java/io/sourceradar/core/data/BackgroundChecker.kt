package io.sourceradar.core.data

import android.util.Log
import io.sourceradar.core.data.db.RepoSnapshotEntity
import io.sourceradar.core.data.db.SrDao
import io.sourceradar.core.data.db.UpdateEventEntity
import io.sourceradar.core.model.LinkedState
import io.sourceradar.core.model.Repo
import io.sourceradar.core.network.ApiError
import kotlinx.coroutines.flow.first

/** 一次后台检查的结果。 */
data class CheckResult(
    val checked: Int = 0,
    val changed: Int = 0,
    val errors: Int = 0,
)

/**
 * 后台检查核心：刷新收藏仓库 → 与 Room 快照对比 → 有变化才写事件 + 发合并通知。
 *
 * 变化判定优先级（一条仓库只记一个最高优先级事件）：
 *   1. releaseTag 变了 → RELEASE（最重要）
 *   2. pushedAt 变了   → PUSH
 *   3. star 数变了     → 不通知（spec 明确 star 变化不发通知）
 * 首次检查只落快照基线，不通知；404 落 LOST 事件。
 */
class BackgroundChecker(
    private val dao: SrDao,
    private val catalog: RepoCatalogRepository,
    private val settings: SettingsStore,
    private val notifier: UpdateNotifier,
) {
    suspend fun checkAndNotify(): CheckResult {
        val starredIds = dao.allStarredIds()
        if (starredIds.isEmpty()) {
            settings.markChecked(isBackground = true)
            return CheckResult()
        }

        // 只刷收藏项（≤收藏数），不刷全种子，省额度。
        val starredRepos = starredIds.mapNotNull { catalog.findById(it) }
        if (starredRepos.isEmpty()) {
            settings.markChecked(isBackground = true)
            return CheckResult()
        }

        val outcome = catalog.refreshSubset(starredRepos)
        val currentById = outcome.repos.associateBy { it.databaseId }
        // 静音分组：事件照常写（更新列表可见），只从系统通知里剔除。
        // 一个仓库属于多个组时，只要有一个组静音就静音——静音优先，避免「以为关了还在响」。
        val mutedIds = dao.mutedRepoIds().toSet()
        var changed = 0
        var notifiable = 0
        val notifyPreviews = mutableListOf<String>()

        for (seed in starredRepos) {
            val fresh = currentById[seed.databaseId]
            val id = seed.databaseId

            if (fresh == null || seed.databaseId in outcome.lostIds || fresh.linkedState == LinkedState.LOST) {
                val prev = dao.snapshot(id)
                if (prev != null) { // 只在「曾经在」变「失联」时通知，避免重复
                    dao.insertEvent(
                        UpdateEventEntity(
                            databaseId = id, fullName = seed.fullName,
                            kind = "LOST", detail = "仓库已失联（删除或转为私有）",
                        ),
                    )
                    changed++
                    if (id !in mutedIds) {
                        notifiable++
                        notifyPreviews.add("${seed.fullName} 已失联")
                    }
                }
                continue
            }

            val prev = dao.snapshot(id)
            if (prev == null) {
                // 首次：落基线，不通知
                dao.upsertSnapshot(fresh.toSnapshot())
                continue
            }

            val event = detectChange(prev, fresh)
            if (event != null) {
                dao.insertEvent(event)
                changed++
                if (id !in mutedIds) {
                    notifiable++
                    notifyPreviews.add("${fresh.fullName} ${event.detail}")
                }
            }
            // star 变化只更新快照、不产生事件
            dao.upsertSnapshot(fresh.toSnapshot())
        }

        settings.markChecked(isBackground = true)
        // 事件始终写入（更新列表可见）；是否弹通知取决于用户「更新提醒」开关 + 系统权限。
        val remindersOn = settings.settingsFlow.first().remindersEnabled
        if (notifiable > 0 && remindersOn) {
            val preview = notifyPreviews.take(3).joinToString("；") +
                if (notifyPreviews.size > 3) " 等 ${notifyPreviews.size} 项" else ""
            notifier.show(notifiable, preview)
        }
        Log.d(
            TAG,
            "checked=${starredRepos.size} changed=$changed notifiable=$notifiable " +
                "mutedRepos=${mutedIds.size} errors=${outcome.error != null}",
        )
        return CheckResult(checked = starredRepos.size, changed = changed, errors = if (outcome.error != null) 1 else 0)
    }

    private fun detectChange(prev: RepoSnapshotEntity, fresh: Repo): UpdateEventEntity? {
        val releaseChanged = fresh.latestReleaseTag?.let { it != prev.releaseTag } == true
        val pushChanged = fresh.pushedAt?.let { it != prev.pushedAt } == true
        val kind = when {
            releaseChanged -> "RELEASE"
            pushChanged -> "PUSH"
            else -> return null // star / archived 变化不通知
        }
        val detail = when (kind) {
            "RELEASE" -> "发布新版本 ${fresh.latestReleaseTag}"
            else -> "有新的提交更新"
        }
        return UpdateEventEntity(
            databaseId = fresh.databaseId,
            fullName = fresh.fullName,
            kind = kind,
            detail = detail,
        )
    }

    private fun Repo.toSnapshot() = RepoSnapshotEntity(
        databaseId = databaseId,
        pushedAt = pushedAt,
        releaseTag = latestReleaseTag,
        stargazerCount = stargazerCount,
    )

    private companion object {
        const val TAG = "SR_Background"
    }
}
