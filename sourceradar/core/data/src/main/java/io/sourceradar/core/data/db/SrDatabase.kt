package io.sourceradar.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        StarredRepoEntity::class,
        RepoSnapshotEntity::class,
        UpdateEventEntity::class,
        CustomRepoEntity::class,
        WatchKeywordEntity::class,
        RepoGroupEntity::class,
        RepoGroupMemberEntity::class,
        RateLimitSampleEntity::class,
        DownloadHistoryEntity::class,
    ],
    version = 4,
    exportSchema = false,
)
abstract class SrDatabase : RoomDatabase() {
    abstract fun dao(): SrDao

    companion object {
        @Volatile
        private var instance: SrDatabase? = null

        /** v1 → v2：Step 6 新增自定义仓库、关键词、额度采样三张表。 */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `custom_repos` (
                        `databaseId` INTEGER NOT NULL,
                        `nodeId` TEXT,
                        `owner` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `fullName` TEXT NOT NULL,
                        `avatarUrl` TEXT,
                        `defaultBranch` TEXT NOT NULL,
                        `addedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`databaseId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `watch_keywords` (
                        `keyword` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`keyword`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `rate_limit_samples` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `capturedAt` INTEGER NOT NULL,
                        `authenticated` INTEGER NOT NULL,
                        `coreLimit` INTEGER,
                        `coreRemaining` INTEGER,
                        `coreReset` INTEGER,
                        `searchLimit` INTEGER,
                        `searchRemaining` INTEGER,
                        `searchReset` INTEGER,
                        `graphqlLimit` INTEGER,
                        `graphqlRemaining` INTEGER,
                        `graphqlReset` INTEGER,
                        `graphqlCost` INTEGER,
                        `source` TEXT NOT NULL
                    )
                    """.trimIndent(),
                )
            }
        }

        /** v2 → v3：分组标签与仓库-分组多对多关系。 */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `repo_groups` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `color` INTEGER NOT NULL,
                        `muted` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `repo_group_members` (
                        `databaseId` INTEGER NOT NULL,
                        `groupId` INTEGER NOT NULL,
                        PRIMARY KEY(`databaseId`, `groupId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_repo_group_members_groupId` ON `repo_group_members` (`groupId`)",
                )
            }
        }

        /** v3 → v4：内置多线程下载器的下载历史表。 */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `download_history` (
                        `url` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `repoId` INTEGER,
                        `repoFullName` TEXT,
                        `status` TEXT NOT NULL,
                        `isApk` INTEGER NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `filePath` TEXT,
                        `downloadedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`url`)
                    )
                    """.trimIndent(),
                )
            }
        }

        fun get(context: Context): SrDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                SrDatabase::class.java,
                "sourceradar.db",
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build().also { instance = it }
        }
    }
}
