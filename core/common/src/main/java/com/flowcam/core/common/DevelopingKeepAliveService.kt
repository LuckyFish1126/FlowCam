package com.flowcam.core.common

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log

/**
 * 拍立得后台显影轻量保活前台服务（shortService）：
 * - 仅在显影（3s/8s/15s/30s）期间切至后台且用户已授权通知时按需启动，防止系统冻结协程计时；
 * - 强约束 65s 硬超时兜底并正确响应 Android 14+ shortService onTimeout() 回调，绝不常驻或泄露；
 * - 若系统限制后台启动前台服务（ForegroundServiceStartNotAllowedException），自动无感降级为普通通知。
 */
class DevelopingKeepAliveService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val hardTimeoutRunnable = Runnable {
        Log.w(TAG, "Developing keep-alive hit 65s hard timeout; stopping self safely")
        stopGracefully(clearNotification = true)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                val clear = intent.getBooleanExtra(EXTRA_CLEAR_NOTIFICATION, true)
                stopGracefully(clearNotification = clear)
                return START_NOT_STICKY
            }
            ACTION_UPDATE, ACTION_START -> {
                val progress = intent.getIntExtra(EXTRA_PROGRESS, 0).coerceIn(0, 100)
                val filterName = intent.getStringExtra(EXTRA_FILTER_NAME).orEmpty().ifBlank { "拍立得" }
                promoteOrUpdate(progress, filterName)
                resetHardTimeout()
                return START_NOT_STICKY
            }
            else -> {
                stopGracefully(clearNotification = false)
                return START_NOT_STICKY
            }
        }
    }

    override fun onTimeout(startId: Int) {
        Log.w(TAG, "shortService onTimeout(startId=$startId); stopping immediately")
        stopGracefully(clearNotification = true)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "shortService onTimeout(startId=$startId, type=$fgsType); stopping immediately")
        stopGracefully(clearNotification = true)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(hardTimeoutRunnable)
        super.onDestroy()
    }

    private fun promoteOrUpdate(progress: Int, filterName: String) {
        if (!ColorOSFluidCloudAdapter.hasNotificationPermission(this) ||
            !ColorOSFluidCloudAdapter.allowed(this)
        ) {
            stopGracefully(clearNotification = false)
            return
        }
        ColorOSFluidCloudAdapter.ensureChannel(this)
        val notification = if (ColorOSFluidCloudAdapter.promoted(this)) {
            runCatching {
                ColorOSFluidCloudAdapter.buildDevelopingNotification(this, progress, filterName, true)
            }.getOrElse {
                ColorOSFluidCloudAdapter.buildDevelopingNotification(this, progress, filterName, false)
            }
        } else {
            ColorOSFluidCloudAdapter.buildDevelopingNotification(this, progress, filterName, false)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    ColorOSFluidCloudAdapter.NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
                )
            } else {
                startForeground(ColorOSFluidCloudAdapter.NOTIFICATION_ID, notification)
            }
        }.onFailure { err ->
            Log.w(TAG, "startForeground failed; falling back to plain notification", err)
            ColorOSFluidCloudAdapter.postDevelopingProgress(this, progress, filterName)
            stopSelf()
        }
    }

    private fun resetHardTimeout() {
        mainHandler.removeCallbacks(hardTimeoutRunnable)
        mainHandler.postDelayed(hardTimeoutRunnable, ColorOSFluidCloudAdapter.DEVELOPING_TIMEOUT_MS)
    }

    private fun stopGracefully(clearNotification: Boolean) {
        mainHandler.removeCallbacks(hardTimeoutRunnable)
        runCatching {
            stopForeground(if (clearNotification) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH)
        }
        if (clearNotification) {
            ColorOSFluidCloudAdapter.clearDevelopingProgress(this)
        }
        stopSelf()
    }

    companion object {
        private const val TAG = "FlowCamDevKeepAlive"
        private const val ACTION_START = "com.flowcam.action.DEV_KEEPALIVE_START"
        private const val ACTION_UPDATE = "com.flowcam.action.DEV_KEEPALIVE_UPDATE"
        private const val ACTION_STOP = "com.flowcam.action.DEV_KEEPALIVE_STOP"
        private const val EXTRA_PROGRESS = "extra_progress"
        private const val EXTRA_FILTER_NAME = "extra_filter_name"
        private const val EXTRA_CLEAR_NOTIFICATION = "extra_clear_notification"

        /** 显影切后台时按需拉起或刷新 shortService；若系统拒绝后台启动则自动回退到标准通知 */
        fun startOrUpdate(context: Context, progressPercent: Int, filterName: String) {
            if (!ColorOSFluidCloudAdapter.hasNotificationPermission(context) ||
                !ColorOSFluidCloudAdapter.allowed(context)
            ) return
            val app = context.applicationContext
            val intent = Intent(app, DevelopingKeepAliveService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_PROGRESS, progressPercent.coerceIn(0, 100))
                putExtra(EXTRA_FILTER_NAME, filterName)
            }
            val started = runCatching {
                app.startForegroundService(intent)
                true
            }.onFailure { err ->
                Log.w(TAG, "Cannot start shortService from background; falling back to direct notify", err)
            }.getOrDefault(false)
            if (!started) {
                ColorOSFluidCloudAdapter.postDevelopingProgress(app, progressPercent, filterName)
            }
        }

        /** 结束保活服务；若 [postCompleted] 为 true 则保留并切换为 100% 完成终态通知 */
        fun stop(context: Context, postCompleted: Boolean = false, filterName: String = "") {
            val app = context.applicationContext
            runCatching {
                app.stopService(Intent(app, DevelopingKeepAliveService::class.java))
            }
            if (postCompleted) {
                ColorOSFluidCloudAdapter.postDevelopingCompleted(app, filterName.ifBlank { "拍立得" })
            } else {
                ColorOSFluidCloudAdapter.clearDevelopingProgress(app)
            }
        }
    }
}
