package com.flowcam.core.common

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * 标准公开 Android 实时更新（Live Updates / ColorOS 流体云）适配层：
 * - 仅调用公开通知与 Live Updates API，最终是否提升展示由系统决定；
 * - 附带 setContentIntent 确保点按通知/胶囊可直达应用前台，并满足 Android 16 promoted 基本要求；
 * - 支持显影进行中进度态与后台完成 100% 终态。
 */
object ColorOSFluidCloudAdapter {
    internal const val CHANNEL_ID = "flowcam_developing_live_status"
    internal const val NOTIFICATION_ID = 4109
    private const val BATCH_NOTIFICATION_ID = 4110
    internal const val DEVELOPING_TIMEOUT_MS = 65_000L
    private const val COMPLETED_TIMEOUT_MS = 30_000L

    fun hasNotificationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun allowed(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun promoted(context: Context): Boolean = Build.VERSION.SDK_INT >= 36 &&
        runCatching { NotificationManagerCompat.from(context).canPostPromotedNotifications() }.getOrDefault(false)

    /** 判断是否需要在首次显影时弹出非阻塞授权引导 */
    fun needsAuthorizationPrompt(context: Context): Boolean {
        if (!hasNotificationPermission(context) || !allowed(context)) return true
        return Build.VERSION.SDK_INT >= 36 && !promoted(context)
    }

    fun status(context: Context): String = when {
        Build.VERSION.SDK_INT < 36 -> "系统不支持实时更新"
        !allowed(context) || !promoted(context) -> "实时更新未授权"
        else -> "实时更新已授权"
    } + if (allowed(context)) " · 通知已开启" else " · 通知未开启"

    /** 打开系统实时更新设置页（Android 16+）或应用通知设置页 */
    fun openNotificationOrPromotionSettings(context: Context): Boolean {
        fun tryOpen(action: String): Boolean = runCatching {
            val intent = Intent(action).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.isSuccess
        if (Build.VERSION.SDK_INT >= 36 && allowed(context) &&
            tryOpen(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
        ) {
            return true
        }
        return tryOpen(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
    }

    internal fun ensureChannel(context: Context): NotificationManager? {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return null
        runCatching {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "拍立得显影进度",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setShowBadge(false)
                }
            )
        }
        return manager
    }

    private fun buildContentIntent(context: Context): PendingIntent? {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        } ?: return null
        return PendingIntent.getActivity(
            context.applicationContext,
            NOTIFICATION_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    internal fun buildDevelopingNotification(
        context: Context,
        progressPercent: Int,
        filterName: String,
        usePromotedLive: Boolean
    ): Notification {
        val pct = progressPercent.coerceIn(0, 100)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("流影相机 · 正在显影 ($filterName)")
            .setContentText("显影 $pct% · 点击返回查看")
            .setOngoing(true)
            .setTimeoutAfter(DEVELOPING_TIMEOUT_MS)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        buildContentIntent(context)?.let(builder::setContentIntent)
        if (usePromotedLive) {
            builder.setStyle(NotificationCompat.ProgressStyle().setProgress(pct))
                .setRequestPromotedOngoing(true)
                .setShortCriticalText("显影 $pct%")
        } else {
            builder.setProgress(100, pct, false)
        }
        return builder.build()
    }

    private fun buildCompletedNotification(
        context: Context,
        filterName: String,
        usePromotedLive: Boolean
    ): Notification {
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("流影相机 · 显影完成 ($filterName)")
            .setContentText("拍立得相纸已显影 100%，点击查看")
            .setOngoing(false)
            .setAutoCancel(true)
            .setTimeoutAfter(COMPLETED_TIMEOUT_MS)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        buildContentIntent(context)?.let(builder::setContentIntent)
        if (usePromotedLive) {
            builder.setStyle(NotificationCompat.ProgressStyle().setProgress(100))
                .setShortCriticalText("显影 100%")
        } else {
            builder.setProgress(100, 100, false)
        }
        return builder.build()
    }

    fun postDevelopingProgress(context: Context, progressPercent: Int, filterName: String) {
        if (!hasNotificationPermission(context)) return
        val manager = ensureChannel(context) ?: return
        if (!allowed(context)) return
        runCatching {
            val notif = if (promoted(context)) {
                runCatching { buildDevelopingNotification(context, progressPercent, filterName, true) }
                    .getOrElse { buildDevelopingNotification(context, progressPercent, filterName, false) }
            } else {
                buildDevelopingNotification(context, progressPercent, filterName, false)
            }
            manager.notify(NOTIFICATION_ID, notif)
        }.onFailure { android.util.Log.w("FlowCam", "无法发送显影通知", it) }
    }

    /** 显影在后台达到 100% 时发送可自动消失的终态通知，提醒用户点按回前台查看相纸 */
    fun postDevelopingCompleted(context: Context, filterName: String) {
        if (!hasNotificationPermission(context)) return
        val manager = ensureChannel(context) ?: return
        if (!allowed(context)) return
        runCatching {
            val notif = if (promoted(context)) {
                runCatching { buildCompletedNotification(context, filterName, true) }
                    .getOrElse { buildCompletedNotification(context, filterName, false) }
            } else {
                buildCompletedNotification(context, filterName, false)
            }
            manager.notify(NOTIFICATION_ID, notif)
        }.onFailure { android.util.Log.w("FlowCam", "无法发送显影完成通知", it) }
    }

    fun clearDevelopingProgress(context: Context) {
        val nm = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.cancel(NOTIFICATION_ID) }
    }

    /** 批量后台任务进度通知（独立通知 ID，不与显影通知冲突，支持点按直达流影相机前台） */
    fun postBatchProgress(
        context: Context,
        title: String,
        text: String,
        processed: Int,
        total: Int,
        ongoing: Boolean
    ) {
        if (!hasNotificationPermission(context)) return
        val manager = ensureChannel(context) ?: return
        if (!allowed(context)) return
        runCatching {
            val safeTotal = total.coerceAtLeast(1)
            val safeDone = processed.coerceIn(0, safeTotal)
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_gallery)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(ongoing)
                .setAutoCancel(!ongoing)
                .setOnlyAlertOnce(true)
                .setCategory(if (ongoing) NotificationCompat.CATEGORY_PROGRESS else NotificationCompat.CATEGORY_STATUS)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setProgress(safeTotal, safeDone, false)
            builder.setTimeoutAfter(if (ongoing) 10 * 60_000L else COMPLETED_TIMEOUT_MS)
            buildContentIntent(context)?.let(builder::setContentIntent)
            manager.notify(BATCH_NOTIFICATION_ID, builder.build())
        }.onFailure { android.util.Log.w("FlowCam", "无法发送批量任务通知", it) }
    }

    fun clearBatchProgress(context: Context) {
        val nm = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.cancel(BATCH_NOTIFICATION_ID) }
    }
}
