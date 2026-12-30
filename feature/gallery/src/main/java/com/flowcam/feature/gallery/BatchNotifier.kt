package com.flowcam.feature.gallery

import android.content.Context
import com.flowcam.core.common.BatchTaskKind
import com.flowcam.core.common.ColorOSFluidCloudAdapter

/**
 * 批量任务通知生命周期统一控制器：
 * 集中管理开始、进度、完成、取消、异常终态与启动闲置清理，复用 ColorOSFluidCloudAdapter 独立通知通道及 10 分钟超时。
 */
class BatchNotifier internal constructor(
    private val post: (title: String, text: String, processed: Int, total: Int, ongoing: Boolean) -> Unit,
    private val clearAll: () -> Unit
) {
    constructor(context: Context) : this(
        post = { title, text, processed, total, ongoing ->
            ColorOSFluidCloudAdapter.postBatchProgress(context.applicationContext, title, text, processed, total, ongoing)
        },
        clearAll = { ColorOSFluidCloudAdapter.clearBatchProgress(context.applicationContext) }
    )

    fun notifyStarted(kind: BatchTaskKind, processed: Int, total: Int) {
        post("流影相机 · ${kind.label}", "${kind.label}中 $processed/$total", processed, total, true)
    }

    fun notifyProgress(kind: BatchTaskKind, processed: Int, total: Int) {
        post("流影相机 · ${kind.label}", "${kind.label}中 $processed/$total", processed, total, true)
    }

    fun notifyCompleted(kind: BatchTaskKind, summary: String, processed: Int, total: Int) {
        post("流影相机 · ${kind.label}完成", summary, processed, total, false)
    }

    fun notifyCancelled(kind: BatchTaskKind, summary: String, processed: Int, total: Int) {
        post("流影相机 · ${kind.label}已取消", summary, processed, total, false)
    }

    fun notifyError(kind: BatchTaskKind, summary: String, processed: Int, total: Int) {
        post("流影相机 · ${kind.label}异常中断", summary, processed, total, false)
    }

    fun clearOnStartupIfIdle(isRunning: Boolean) {
        if (!isRunning) clearAll()
    }

    fun clear() {
        clearAll()
    }
}
