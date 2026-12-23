package io.sourceradar.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SrDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStarred(entity: StarredRepoEntity)

    @Query("DELETE FROM starred_repos WHERE databaseId = :id")
    suspend fun deleteStarred(id: Long)

    @Query("SELECT databaseId FROM starred_repos")
    suspend fun allStarredIds(): List<Long>

    @Query("SELECT * FROM starred_repos")
    fun observeStarred(): Flow<List<StarredRepoEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSnapshot(entity: RepoSnapshotEntity)

    @Query("SELECT * FROM repo_snapshots WHERE databaseId = :id")
    suspend fun snapshot(id: Long): RepoSnapshotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvent(entity: UpdateEventEntity)

    @Query("SELECT * FROM update_events ORDER BY detectedAt DESC LIMIT 100")
    fun observeEvents(): Flow<List<UpdateEventEntity>>

    @Query("UPDATE update_events SET read = 1")
    suspend fun markAllEventsRead()

    @Query("DELETE FROM update_events")
    suspend fun clearEvents()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCustomRepo(entity: CustomRepoEntity)

    @Query("DELETE FROM custom_repos WHERE databaseId = :id")
    suspend fun deleteCustomRepo(id: Long)

    @Query("SELECT * FROM custom_repos ORDER BY addedAt DESC")
    suspend fun allCustomRepos(): List<CustomRepoEntity>

    @Query("SELECT * FROM custom_repos ORDER BY addedAt DESC")
    fun observeCustomRepos(): Flow<List<CustomRepoEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertKeyword(entity: WatchKeywordEntity)

    @Query("DELETE FROM watch_keywords WHERE keyword = :keyword")
    suspend fun deleteKeyword(keyword: String)

    @Query("SELECT * FROM watch_keywords ORDER BY createdAt DESC")
    fun observeKeywords(): Flow<List<WatchKeywordEntity>>

    // ---- 分组标签 ----

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGroup(entity: RepoGroupEntity): Long

    @Query("DELETE FROM repo_groups WHERE id = :id")
    suspend fun deleteGroup(id: Long)

    @Query("SELECT * FROM repo_groups ORDER BY createdAt ASC, id ASC")
    fun observeGroups(): Flow<List<RepoGroupEntity>>

    @Query("SELECT * FROM repo_groups ORDER BY createdAt ASC, id ASC")
    suspend fun allGroups(): List<RepoGroupEntity>

    @Query("SELECT * FROM repo_groups WHERE lower(name) = lower(:name) LIMIT 1")
    suspend fun groupByName(name: String): RepoGroupEntity?

    @Query("UPDATE repo_groups SET muted = :muted WHERE id = :id")
    suspend fun setGroupMuted(id: Long, muted: Boolean)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addGroupMember(entity: RepoGroupMemberEntity)

    @Query("DELETE FROM repo_group_members WHERE databaseId = :databaseId AND groupId = :groupId")
    suspend fun removeGroupMember(databaseId: Long, groupId: Long)

    @Query("DELETE FROM repo_group_members WHERE databaseId = :databaseId")
    suspend fun clearMembersOfRepo(databaseId: Long)

    @Query("DELETE FROM repo_group_members WHERE groupId = :groupId")
    suspend fun clearMembersOfGroup(groupId: Long)

    @Query("SELECT * FROM repo_group_members")
    fun observeGroupMembers(): Flow<List<RepoGroupMemberEntity>>

    @Query("SELECT groupId FROM repo_group_members WHERE databaseId = :databaseId")
    suspend fun groupIdsOf(databaseId: Long): List<Long>

    /**
     * 命中任一静音分组的仓库 id。通知层用它做过滤，事件写入不受影响。
     */
    @Query(
        """
        SELECT DISTINCT m.databaseId FROM repo_group_members m
        INNER JOIN repo_groups g ON g.id = m.groupId
        WHERE g.muted = 1
        """,
    )
    suspend fun mutedRepoIds(): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRateSample(entity: RateLimitSampleEntity)

    @Query("SELECT * FROM rate_limit_samples ORDER BY capturedAt DESC LIMIT :limit")
    fun observeRateSamples(limit: Int): Flow<List<RateLimitSampleEntity>>

    @Query("DELETE FROM rate_limit_samples WHERE capturedAt < :before")
    suspend fun pruneRateSamples(before: Long)

    // ---- 下载历史 ----

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDownloadHistory(entity: DownloadHistoryEntity)

    @Query("SELECT * FROM download_history ORDER BY downloadedAt DESC LIMIT 200")
    fun observeDownloadHistory(): Flow<List<DownloadHistoryEntity>>

    @Query("DELETE FROM download_history WHERE url = :url")
    suspend fun deleteDownloadHistory(url: String)

    @Query("DELETE FROM download_history")
    suspend fun clearDownloadHistory()
}
