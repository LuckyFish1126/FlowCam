package com.flowcam.feature.gallery

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import com.flowcam.core.database.MediaStoreReconciler
import com.flowcam.core.database.PhotoLibraryRepository
import com.flowcam.core.database.PhotoOutputs
import com.flowcam.core.database.PrivatePrints
import com.flowcam.core.database.RedrawRecovery
import com.flowcam.core.database.entity.PhotoRecordEntity
import com.flowcam.core.designsystem.components.ThumbnailMemoryCache
import com.flowcam.feature.instantfilm.InstantFilmExporter
import com.flowcam.feature.instantfilm.InstantFilmSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/** 单张重绘执行结果（供详情单张编辑与批量任务共用） */
sealed interface RedrawOneResult {
    data object Success : RedrawOneResult
    data class Skipped(val reason: String) : RedrawOneResult
    data class Failed(val reason: String, val cause: Throwable? = null) : RedrawOneResult
}

/** 批量元数据补丁：仅启用开关的字段覆盖原值，未启用字段保留每张照片原有内容 */
data class BatchMetadataPatch(
    val applyCaption: Boolean = false,
    val caption: String = "",
    val applyLocation: Boolean = false,
    val location: String = "",
    val applyWeather: Boolean = false,
    val weather: String = "",
    val applyBackNote: Boolean = false,
    val backNote: String = ""
) {
    val hasAnyField: Boolean get() = applyCaption || applyLocation || applyWeather || applyBackNote

    fun applyTo(session: InstantFilmSession): InstantFilmSession = session.copy(
        metadata = session.metadata.copy(
            caption = if (applyCaption) caption.trim() else session.metadata.caption,
            locationText = if (applyLocation) location.trim() else session.metadata.locationText,
            weatherText = if (applyWeather) weather.trim() else session.metadata.weatherText,
            backNote = if (applyBackNote) backNote.trim() else session.metadata.backNote
        )
    )
}

/**
 * 单张高清相纸重绘核心引擎（单张详情与批量编辑唯一入口）：
 * - 逐张持有 PrivatePrints.lock（绝不整批持锁，不阻塞拍照/取消/单张操作）；
 * - 按共享堆预算与 4096px 边长上限安全解码私有底片；
 * - 先编码临时 JPEG 校验非空，再通过 RedrawRecovery 原子备份原成品并覆写 MediaStore + 更新 Room；
 * - 失败时自动回滚，若回滚失败则保留恢复日志交由下次启动自愈。
 */
object PhotoRedrawEngine {

    /** 判断记录主图是否本身已带拍立得相框，避免对“仅存原图/滤镜图”误判为已装裱 */
    fun isAlreadyFramedRecord(record: PhotoRecordEntity): Boolean {
        val root = runCatching { JSONObject(record.gradingParamsJson) }.getOrNull() ?: return true
        val kind = root.optString("kind")
        if (kind == "png" || kind == "instant_print_export" || kind == "photo_wall_export" || kind == "back_png") {
            return true
        }
        val outputs = root.optJSONObject("outputs") ?: return true
        return outputs.has("paper") && outputs.optString("paper").isNotBlank()
    }

    private fun decodeBoundedSource(source: File): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        source.inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        check(bounds.outWidth > 0 && bounds.outHeight > 0) { "底片图像尺寸无效" }
        val maxPixels = com.flowcam.core.graphics.EglOffscreenFilmRenderer.exportPixelBudget(Runtime.getRuntime().maxMemory())
        var sample = 1
        while (
            ((bounds.outWidth / sample).toLong() * (bounds.outHeight / sample).toLong() > maxPixels) ||
            maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 4096
        ) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return source.inputStream().use { checkNotNull(BitmapFactory.decodeStream(it, null, opts)) }
    }

    /**
     * 逐张重绘并覆写原 MediaStore 成品与 Room 记录。
     * 无私有底片或记录不存在时返回 [RedrawOneResult.Skipped] 并明示原因，不静默失败。
     */
    suspend fun redrawOne(
        context: Context,
        library: PhotoLibraryRepository,
        photoId: String,
        buildEdit: (PhotoRecordEntity) -> InstantFilmSession
    ): RedrawOneResult = withContext(Dispatchers.IO + NonCancellable) {
        val appContext = context.applicationContext
        try {
            PrivatePrints.lock.withLock {
                val current = library.getPhotoById(photoId)
                    ?: return@withLock RedrawOneResult.Skipped("照片记录已不存在")
                val uri = Uri.parse(current.mediaStoreUri)
                if (PhotoOutputs.isMissing(appContext, uri)) return@withLock null
                val source = PrivatePrints.file(appContext, current.privateSourcePath)
                    ?: return@withLock RedrawOneResult.Skipped("无私有底片，无法重绘")
                val edit = buildEdit(current)
                val original = decodeBoundedSource(source)
                val frame = try {
                    InstantFilmExporter.renderFramedBitmap(original, edit)
                } finally {
                    original.recycle()
                }
                val resolver = appContext.contentResolver
                val recovery = RedrawRecovery(appContext)
                val output = File(appContext.cacheDir, "edit-${current.id}.jpg")
                fun replace(file: File) {
                    file.inputStream().use { input ->
                        checkNotNull(resolver.openOutputStream(uri, "wt")).use { out ->
                            check(input.copyTo(out) > 0L)
                            out.flush()
                        }
                    }
                    if (uri.scheme == "content") {
                        runCatching {
                            val values = ContentValues().apply {
                                put(MediaStore.Images.Media.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                            }
                            resolver.update(uri, values, null, null)
                        }
                    }
                }
                var rollbackNeeded = false
                try {
                    output.outputStream().use {
                        check(frame.compress(Bitmap.CompressFormat.JPEG, 96, it))
                    }
                    check(output.length() > 0L) { "新相纸编码结果为空" }

                    val token = UUID.randomUUID().toString()
                    val params = RedrawRecovery.committedParams(current.gradingParamsJson, token)
                    recovery.createBackup(current.id, uri.toString(), token)
                    rollbackNeeded = true

                    val ratio = frame.width.toFloat() / frame.height
                    replace(output)
                    val m = edit.metadata
                    check(
                        library.updateExisting(
                            current.copy(
                                captionText = m.caption,
                                locationLabel = m.locationText,
                                weatherLabel = m.weatherText,
                                backNote = m.backNote,
                                filmStyleId = edit.styleId,
                                gradingParamsJson = params,
                                framedAspectRatio = ratio
                            )
                        ) == 1
                    )
                    // Room 已提交后，即使日志清理或缩略图刷新失败也不能再覆写新图。
                    rollbackNeeded = false
                    if (recovery.markCommitted(current.id)) recovery.complete(current.id)
                    ThumbnailMemoryCache.clear()
                    RedrawOneResult.Success
                } catch (e: Throwable) {
                    if (rollbackNeeded) {
                        if (recovery.restoreToTarget(current.id, uri)) {
                            recovery.complete(current.id)
                            ThumbnailMemoryCache.clear()
                        }
                    }
                    if (e is FileNotFoundException && PhotoOutputs.isMissing(appContext, uri)) return@withLock null
                    throw e
                } finally {
                    frame.recycle()
                    runCatching { output.delete() }
                }
            } ?: run {
                // 对账器会重新持锁复核，不能在上方逐张临界区内调用。
                MediaStoreReconciler.reconcileGhostRecords(appContext, library)
                RedrawOneResult.Skipped("系统相册成品已不存在")
            }
        } catch (e: OutOfMemoryError) {
            RedrawOneResult.Failed("内存不足，无法重绘高清相纸", e)
        } catch (e: SecurityException) {
            RedrawOneResult.Failed("缺少写入权限", e)
        } catch (e: Exception) {
            android.util.Log.e("FlowCam", "单张重绘失败 id=$photoId", e)
            RedrawOneResult.Failed(e.message?.takeIf { it.isNotBlank() } ?: "写入失败，请检查空间与权限", e)
        }
    }
}
