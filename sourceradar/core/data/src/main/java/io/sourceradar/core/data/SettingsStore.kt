package io.sourceradar.core.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.srSettings by preferencesDataStore(name = "sr_settings")

/** 后台检查频率：0=关闭，1=每天1次(24h)，2=每天2次(12h)。 */
enum class CheckFrequency(val hours: Long) {
    OFF(0L), DAILY(24L), TWICE_DAILY(12L);

    companion object {
        fun fromCode(code: Int): CheckFrequency = entries.getOrNull(code) ?: DAILY
    }
}

data class AppSettings(
    val frequency: CheckFrequency = CheckFrequency.DAILY,
    val wifiOnly: Boolean = true,
    /** 用户是否主动开启了提醒（还须系统通知权限）。 */
    val remindersEnabled: Boolean = false,
    val lastBackgroundCheckAt: Long = 0L,
    /** 前台兜底用的上次检查时间（与后台共用，避免重复检查）。 */
    val lastAnyCheckAt: Long = 0L,
    /** topic 增量发现的水位线；首次运行时按最近 7 天兜底。 */
    val lastDiscoverAt: Long = 0L,
    /** 首屏目录上次成功刷新时间；用于冷启动自动刷新节流，避免匿名 60/h 被反复打空。 */
    val lastCatalogRefreshAt: Long = 0L,
    /** 匿名 REST 轮转游标：单次只刷 20 个，下次从游标继续，避免固定尾部仓库永远刷不到。 */
    val restRefreshCursor: Int = 0,
    /**
     * 上次运行时的 versionCode。
     *
     * 用途：装上新版本后**强制刷一次**。否则 30 分钟节流会让「装完打开」看到的是
     * 上一版留下的旧数据，用户没法判断新版本到底修没修 —— 这种「看起来没生效」
     * 的困惑比 bug 本身更耽误定位。
     */
    val seededVersionCode: Int = 0,
    /**
     * 「上次看到哪里」——发布流的最后一条已读事件（key = fullName#tag）。
     * 用事件标识而不是列表下标：新版本一到，列表整体前移，下标会指到别的内容上。
     */
    val lastSeenReleaseKey: String = "",
    /** 那条发布事件的发布时间，用来算「此后又新增了几条」。 */
    val lastSeenReleaseAt: Long = 0L,
    /** 「上次看到哪里」——仓库列表最后一条已读仓库的 databaseId / 名称 / pushedAt。 */
    val lastSeenRepoId: Long = 0L,
    val lastSeenRepoName: String = "",
    val lastSeenRepoAt: Long = 0L,
)

/** 设置持久化。所有写操作都是 suspend；读用 Flow，供设置页与调度器观察。 */
class SettingsStore(private val context: Context) {
    private val ds = context.applicationContext.srSettings

    val settingsFlow: Flow<AppSettings> = ds.data.map { prefs ->
        AppSettings(
            frequency = CheckFrequency.fromCode(prefs[KEY_FREQUENCY] ?: 1),
            wifiOnly = prefs[KEY_WIFI] ?: true,
            remindersEnabled = prefs[KEY_REMINDERS] ?: false,
            lastBackgroundCheckAt = prefs[KEY_LAST_BG] ?: 0L,
            lastAnyCheckAt = prefs[KEY_LAST_ANY] ?: 0L,
            lastDiscoverAt = prefs[KEY_LAST_DISCOVER] ?: 0L,
            lastCatalogRefreshAt = prefs[KEY_LAST_CATALOG_REFRESH] ?: 0L,
            restRefreshCursor = prefs[KEY_REST_CURSOR] ?: 0,
            seededVersionCode = prefs[KEY_SEEDED_VERSION] ?: 0,
            lastSeenReleaseKey = prefs[KEY_LAST_SEEN_RELEASE_KEY].orEmpty(),
            lastSeenReleaseAt = prefs[KEY_LAST_SEEN_RELEASE_AT] ?: 0L,
            lastSeenRepoId = prefs[KEY_LAST_SEEN_REPO_ID] ?: 0L,
            lastSeenRepoName = prefs[KEY_LAST_SEEN_REPO_NAME].orEmpty(),
            lastSeenRepoAt = prefs[KEY_LAST_SEEN_REPO_AT] ?: 0L,
        )
    }

    suspend fun setFrequency(value: CheckFrequency) {
        ds.edit { it[KEY_FREQUENCY] = value.ordinal }
    }
    suspend fun setWifiOnly(value: Boolean) {
        ds.edit { it[KEY_WIFI] = value }
    }
    suspend fun setReminders(value: Boolean) {
        ds.edit { it[KEY_REMINDERS] = value }
    }
    suspend fun markChecked(now: Long = System.currentTimeMillis(), isBackground: Boolean) {
        ds.edit { prefs ->
            prefs[KEY_LAST_ANY] = now
            if (isBackground) prefs[KEY_LAST_BG] = now
        }
    }
    suspend fun markDiscovered(now: Long = System.currentTimeMillis()) {
        ds.edit { it[KEY_LAST_DISCOVER] = now }
    }
    suspend fun markCatalogRefreshed(now: Long = System.currentTimeMillis()) {
        ds.edit { it[KEY_LAST_CATALOG_REFRESH] = now }
    }
    suspend fun setRestCursor(value: Int) {
        ds.edit { it[KEY_REST_CURSOR] = value }
    }

    /** 记录「这个 versionCode 已经跑过一次首屏刷新」，用于换版本后强制刷新。 */
    suspend fun setSeededVersion(code: Int) {
        ds.edit { it[KEY_SEEDED_VERSION] = code }
    }

    /** 发布流：记住用户滚动到的那条事件。写入节流由调用方负责，避免每帧写盘。 */
    suspend fun setLastSeenRelease(key: String, at: Long) {
        ds.edit { prefs ->
            prefs[KEY_LAST_SEEN_RELEASE_KEY] = key
            prefs[KEY_LAST_SEEN_RELEASE_AT] = at
        }
    }

    /** 仓库列表：记住用户滚动到的那个仓库。 */
    suspend fun setLastSeenRepo(id: Long, name: String, at: Long) {
        ds.edit { prefs ->
            prefs[KEY_LAST_SEEN_REPO_ID] = id
            prefs[KEY_LAST_SEEN_REPO_NAME] = name
            prefs[KEY_LAST_SEEN_REPO_AT] = at
        }
    }

    private companion object {
        val KEY_FREQUENCY = intPreferencesKey("frequency")
        val KEY_WIFI = booleanPreferencesKey("wifi_only")
        val KEY_REMINDERS = booleanPreferencesKey("reminders")
        val KEY_LAST_BG = longPreferencesKey("last_bg_check")
        val KEY_LAST_ANY = longPreferencesKey("last_any_check")
        val KEY_LAST_DISCOVER = longPreferencesKey("last_discover")
        val KEY_LAST_CATALOG_REFRESH = longPreferencesKey("last_catalog_refresh")
        val KEY_REST_CURSOR = intPreferencesKey("rest_refresh_cursor")
        val KEY_SEEDED_VERSION = intPreferencesKey("seeded_version_code")
        val KEY_LAST_SEEN_RELEASE_KEY = stringPreferencesKey("last_seen_release_key")
        val KEY_LAST_SEEN_RELEASE_AT = longPreferencesKey("last_seen_release_at")
        val KEY_LAST_SEEN_REPO_ID = longPreferencesKey("last_seen_repo_id")
        val KEY_LAST_SEEN_REPO_NAME = stringPreferencesKey("last_seen_repo_name")
        val KEY_LAST_SEEN_REPO_AT = longPreferencesKey("last_seen_repo_at")
    }
}
