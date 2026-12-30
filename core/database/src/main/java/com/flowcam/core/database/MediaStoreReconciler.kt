package com.flowcam.core.database

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * MediaStore 与 Room 双向对账器：
 * 清理已被系统相册或外部文件管理器删除的“幽灵记录”及其照片墙关联行。
 * 全程持有 PrivatePrints.lock，防止与相册重绘、撤销删除、底片清理或启动恢复并发竞争；
 * 遇到权限异常时保守保留记录，避免误删有效数据。
 */
object MediaStoreReconciler {
    private const val TAG = "FlowCamReconciler"

    private var swept = false // 仅在 PrivatePrints.lock 内访问

    suspend fun reconcileGhostRecords(
        context: Context,
        library: PhotoLibraryRepository,
        startup: Boolean = false
    ): Int = withContext(Dispatchers.IO) {
        PrivatePrints.lock.withLock {
            val records = runCatching { library.getAllPhotosOnce() }.getOrElse { return@withLock 0 }
            var failures = 0
            if (startup && !swept) {
                if (!PhotoOutputs.recoverPending(context, library)) failures++
                failures += PrivatePrints.sweep(
                    PrivatePrints.directory(context), records.mapNotNullTo(hashSetOf()) { it.privateSourcePath }
                )
                swept = true
            }
            // 正在等待回滚的目标可能被中断写为 0 字节，不能当作用户删除。
            val protected = RedrawRecovery(context).protectedIds().toSet()
            val ghostIds = ArrayList<String>()
            for (record in records) {
                if (!PhotoOutputs.isMissing(context, Uri.parse(record.mediaStoreUri), record.id in protected)) continue
                val failed = PhotoOutputs.deleteAll(context, record)
                if (failed.isNotEmpty()) {
                    failures += failed.size
                    continue
                }
                if (!PrivatePrints.delete(context, record.privateSourcePath)) {
                    failures++
                    continue
                }
                ghostIds.add(record.id)
            }
            if (ghostIds.isNotEmpty()) library.removePhotoRecords(ghostIds)
            if (failures > 0) Log.w(TAG, "清理失败 $failures 项，保留关联供重试")
            ghostIds.size
        }
    }
}
