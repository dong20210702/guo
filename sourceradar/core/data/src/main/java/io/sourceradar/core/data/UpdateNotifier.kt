package io.sourceradar.core.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** 合并通知：一次检查多个项目有变化 → 一条通知，点开进「更新列表」，不是某一个详情页。 */
class UpdateNotifier(private val context: Context) {
    private val app = context.applicationContext

    fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        val existing = manager.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "收藏更新",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply { description = "你收藏的仓库有新版本或有新的提交" }
        manager.createNotificationChannel(channel)
    }

    fun canPost(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /** count 个仓库有变化，合成一条通知。 */
    fun show(count: Int, preview: String) {
        if (!canPost() || count <= 0) return
        ensureChannel()

        val intent = Intent(app, UPDATE_ACTIVITY_CLASS)
            .setAction(ACTION_OPEN_UPDATES)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        else PendingIntent.FLAG_UPDATE_CURRENT
        val pending = PendingIntent.getActivity(app, REQUEST_OPEN_UPDATES, intent, flags)

        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("你收藏的 $count 个项目有更新")
            .setContentText(preview)
            .setStyle(NotificationCompat.BigTextStyle().bigText(preview))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()

        runCatching { NotificationManagerCompat.from(app).notify(NOTIFICATION_ID, notification) }
    }

    companion object {
        const val CHANNEL_ID = "sr_updates"
        const val ACTION_OPEN_UPDATES = "io.sourceradar.action.OPEN_UPDATES"
        private const val NOTIFICATION_ID = 1001
        private const val REQUEST_OPEN_UPDATES = 7
        /**
         * 由 app 模块在 Application 启动时赋值，避免 core:data 直接依赖 app 的 MainActivity 类。
         */
        @Volatile
        var UPDATE_ACTIVITY_CLASS: Class<*> = android.app.Activity::class.java
    }
}
