package com.flowcam.feature.capture

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import com.flowcam.feature.instantfilm.InstantFilmExporter
import com.flowcam.feature.instantfilm.InstantFilmMetadata
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import com.flowcam.core.common.RenderQualityTier
import com.flowcam.core.database.PhotoLibraryRepository
import com.flowcam.core.database.PhotoOutputs
import com.flowcam.core.database.entity.PhotoRecordEntity
import com.flowcam.core.datastore.FlowCamPreferences
import com.flowcam.core.graphics.EglOffscreenFilmRenderer
import com.flowcam.core.graphics.FilmGradingSerializer
import com.flowcam.feature.instantfilm.InstantFilmSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.flowcam.core.database.PrivatePrints
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * 后台高清导出结果：明确区分主入库 URI、已加框相纸 URI 与未加框高清源图 URI，
 * 既支持默认单存相框图（系统相册只出一张），又保证展示页重绘 PNG / 相框分享绝不“相框套相框”。
 */
data class ExportCaptureResult(
    val primaryUri: Uri,
    val framedUri: Uri?,
    val unframedHighResUri: Uri?
)

/**
 * 高分辨率照片异步导出器（应用级单例，由 DefaultAppContainer 持有）：
 * - 拍摄瞬间冻结调色参数快照，导出过程切换滤镜互不干扰；
 * - 独立应用级 SupervisorJob 串行队列（exportMutex）防止连拍内存峰值，并避免 ViewModel 销毁中断写盘；
 * - 临时文件生命周期由 activeSessions 与 exportDone 双向协同：展示页仍在预览或重绘时绝不提前删除预览/旧版临时缓存，
 *   导出失败时保留 shot-$id.jpg 源文件绝不丢片；
 * - 记录 tag=FlowCamExportTiming 分段耗时日志便于真机定位性能瓶颈。
 */
class PhotoExporter(context: Context, private val library: PhotoLibraryRepository) {
    private val resolver = context.applicationContext.contentResolver
    private val app = context.applicationContext
    private val dir = context.applicationContext.cacheDir

    /** 应用级后台串行导出作用域与互斥锁：连拍逐张写盘，退出页面也不中途丢片 */
    private val exportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val exportMutex = PrivatePrints.lock

    /** 仍在展示页打开的 captureId（用于保护 preview/graded 缓存不被后台导出完成后立即删掉） */
    private val openReviewSessions = ConcurrentHashMap.newKeySet<String>()

    /** 已完成后台高清导出的 captureId（与 openReviewSessions 共同决定何时安全清理缓存） */
    private val finishedExports = ConcurrentHashMap.newKeySet<String>()

    private companion object {
        const val TIMING_TAG = "FlowCamExportTiming"
        const val PREVIEW_LONG_SIDE = 768
        const val STALE_CACHE_MAX_AGE_MS = 24L * 60L * 60L * 1000L
    }

    /** 跨页面与跨队列共享的待落盘背面编辑表：即使溢出至 spool 或 ViewModel 已销毁也不丢编辑 */
    private val pendingEdits = ConcurrentHashMap<String, InstantFilmSession>()

    private data class QueuedExport(
        val file: File,
        val id: String,
        val ui: CaptureUiModel,
        val prefs: FlowCamPreferences
    )

    interface ExportListener {
        fun onExportSuccess(id: String, result: ExportCaptureResult)
        fun onExportFailure(id: String, error: Throwable)
    }

    private val listenerAdapters = ConcurrentHashMap<ExportListener, ExportQueueCoordinator.Listener<ExportCaptureResult>>()

    fun registerListener(listener: ExportListener) {
        val adapter = object : ExportQueueCoordinator.Listener<ExportCaptureResult> {
            override fun onExportSuccess(id: String, result: ExportCaptureResult) = listener.onExportSuccess(id, result)
            override fun onExportFailure(id: String, error: Throwable) = listener.onExportFailure(id, error)
        }
        if (listenerAdapters.putIfAbsent(listener, adapter) == null) {
            coordinator.addListener(adapter)
        }
    }

    fun unregisterListener(listener: ExportListener) {
        listenerAdapters.remove(listener)?.let(coordinator::removeListener)
    }

    fun recordPendingEdit(session: InstantFilmSession) {
        pendingEdits[session.captureId] = session
    }

    fun getPendingEdit(id: String): InstantFilmSession? = pendingEdits[id]

    fun clearPendingEditIfMatches(id: String, session: InstantFilmSession) {
        pendingEdits.remove(id, session)
    }

    private val spool = CaptureSpool(context.applicationContext)
    private val scanned = kotlinx.coroutines.CompletableDeferred<Unit>()
    private val coordinator = ExportQueueCoordinator<QueuedExport, ExportCaptureResult>(
        maxInMemory = ExportQueueCoordinator.MAX_IN_MEMORY_QUEUE,
        dispatcher = Dispatchers.IO,
        executeInMemory = { item -> executeQueuedItem(item) },
        idOf = { it.id },
        listPendingSpoolIds = {
            scanned.await()
            spool.pending()
        },
        executeSpoolRecovery = { id -> recoverSinglePending(id) }
    )

    private val recovery = exportScope.launch {
        try {
            // 先标记扫描完成，再由单消费者有界协调器统一串行恢复磁盘遗留任务
            val hasPending = spool.pending().isNotEmpty()
            scanned.complete(Unit)
            if (hasPending) {
                coordinator.scheduleSpoolRecovery()
            }
        } catch (t: Throwable) {
            if (!scanned.isCompleted) scanned.complete(Unit)
            Log.e(TIMING_TAG, "启动扫描 spool 失败", t)
        }
    }

    private suspend fun executeQueuedItem(item: QueuedExport): ExportCaptureResult {
        return exportMutex.withLock {
            val editBefore = pendingEdits[item.id]
            val result = withContext(Dispatchers.IO + NonCancellable) {
                publish(item.file, item.id, item.ui, item.prefs, editBefore)
            }
            if (editBefore != null) {
                pendingEdits.remove(item.id, editBefore)
            }
            // 若导出临界窗口内又收到更新的编辑，在释放锁前立刻同步写回 Room，绝不丢编辑
            val editAfter = pendingEdits[item.id]
            if (editAfter != null) {
                applyEditToExistingRecord(item.id, editAfter)
            }
            runCatching { spool.complete(item.id) }
            markFinished(item.id)
            result
        }
    }

    private suspend fun applyEditToExistingRecord(id: String, edit: InstantFilmSession) {
        runCatching {
            val existing = library.getPhotoById(id) ?: return
            library.updateExisting(
                existing.copy(
                    filmStyleId = edit.styleId,
                    captionText = edit.metadata.caption,
                    locationLabel = edit.metadata.locationText,
                    weatherLabel = edit.metadata.weatherText,
                    backNote = edit.metadata.backNote
                )
            )
            pendingEdits.remove(id, edit)
        }.onFailure { err ->
            Log.w(TIMING_TAG, "id=$id stage=post_publish_edit_sync_failed", err)
        }
    }

    private suspend fun recoverSinglePending(id: String): ExportCaptureResult? {
        return exportMutex.withLock {
            val file = spool.file(id)
            if (library.getPhotoById(id) != null) {
                // Room 已有记录说明上次在最后一步清理前被杀，直接完成收尾（绝不删除已发布 MediaStore URI）
                pendingEdits[id]?.let { applyEditToExistingRecord(id, it) }
                spool.complete(id)
                return@withLock null
            }
            // 等 Room 排除已提交任务后才允许删除。暂时无法清账不消耗照片本身的恢复次数。
            val failed = spool.clearLedgerUris(id)
            if (failed != 0) {
                Log.w(TIMING_TAG, "id=$id stage=recover_deferred ledger_cleanup_failed=$failed")
                return@withLock null
            }
            if (!file.exists() || file.length() <= 0L) {
                Log.w(TIMING_TAG, "id=$id stage=recover_quarantine reason=empty_or_missing_source")
                spool.quarantine(id, "原片缺失或 0 字节，已隔离以避免重复恢复")
                cleanupOrphanPrivateSource(id)
                return@withLock null
            }
            val attempt = spool.incrementAttempts(id)
            if (attempt > CaptureSpool.MAX_RECOVERY_ATTEMPTS) {
                Log.w(TIMING_TAG, "id=$id stage=recover_quarantine reason=max_attempts_exceeded attempts=$attempt")
                spool.quarantine(id, "恢复重试超过 ${CaptureSpool.MAX_RECOVERY_ATTEMPTS} 次，已隔离原片")
                cleanupOrphanPrivateSource(id)
                return@withLock null
            }
            val parsed = runCatching { spool.restore(id) }
            if (parsed.isFailure) {
                val err = parsed.exceptionOrNull()
                Log.e(TIMING_TAG, "id=$id stage=recover_quarantine reason=corrupt_job_json", err)
                spool.quarantine(id, "任务参数损坏: ${err?.message}")
                cleanupOrphanPrivateSource(id)
                return@withLock null
            }
            val (ui, prefs) = parsed.getOrThrow()
            val editBefore = pendingEdits[id]
            val outcome = runCatching {
                withContext(Dispatchers.IO + NonCancellable) {
                    publish(file, id, ui, prefs, editBefore)
                }
            }
            outcome.fold(
                onSuccess = { result ->
                    if (editBefore != null) pendingEdits.remove(id, editBefore)
                    pendingEdits[id]?.let { applyEditToExistingRecord(id, it) }
                    spool.complete(id)
                    markFinished(id)
                    Log.i(TIMING_TAG, "id=$id stage=recover_success attempt=$attempt")
                    result
                },
                onFailure = { err ->
                    val isCorruptImage = err is ImageDecoder.DecodeException || err is IllegalArgumentException
                    if (isCorruptImage || attempt >= CaptureSpool.MAX_RECOVERY_ATTEMPTS) {
                        Log.e(TIMING_TAG, "id=$id stage=recover_quarantine attempt=$attempt", err)
                        spool.quarantine(id, "导出恢复失败(attempt=$attempt): ${err.message}")
                        cleanupOrphanPrivateSource(id)
                    } else {
                        Log.e(TIMING_TAG, "id=$id stage=recover_deferred attempt=$attempt source_preserved=true", err)
                    }
                    throw err
                }
            )
        }
    }

    /** 任务被隔离且 Room 无记录时清理对应私有底片与临时文件，杜绝孤儿底片堆积 */
    private suspend fun cleanupOrphanPrivateSource(id: String) {
        if (library.getPhotoById(id) != null) return
        val folder = PrivatePrints.directory(app)
        val tmp = File(folder, "$id.jpg.tmp")
        var failed = if (PrivatePrints.delete(app, File(folder, "$id.jpg").path)) 0 else 1
        if (tmp.exists() && !tmp.delete()) failed++
        if (failed > 0) Log.w(TIMING_TAG, "id=$id stage=orphan_cleanup failed=$failed")
    }

    /** CameraX 拍照超时后若迟到落盘成功，立即交由有界单消费者队列恢复而不必等待下次重启 */
    fun scheduleLateRecovery(id: String) {
        coordinator.scheduleSpoolRecovery(id)
    }

    init {
        // 启动时异步清理超过 24 小时的孤儿预览/中间缓存（保留失败的 shot-*.jpg 源文件防丢片）
        exportScope.launch {
            sweepStaleTempFiles()
        }
    }

    fun displayRatio(uri: Uri) = runCatching { PrivatePrints.ratio(app, uri) }.getOrDefault(0f)

    fun retainReviewSession(id: String) {
        openReviewSessions.add(id)
    }

    /** 展示页关闭时释放持有标记；若后台导出已完成则立即清理临时预览/中间图 */
    fun releaseReviewSession(id: String) {
        openReviewSessions.remove(id)
        if (finishedExports.remove(id)) {
            cleanupSessionTempFiles(id)
        }
    }

    private fun markFinished(id: String) {
        finishedExports.add(id)
        if (!openReviewSessions.contains(id) && finishedExports.remove(id)) cleanupSessionTempFiles(id)
    }

    private fun cleanupSessionTempFiles(id: String) {
        runCatching { File(dir, "preview-$id.jpg").delete() }
        runCatching { File(dir, "graded-$id.jpg").delete() }
    }

    fun sweepStaleTempFiles(nowMs: Long = System.currentTimeMillis()) {
        runCatching {
            val cutoff = nowMs - STALE_CACHE_MAX_AGE_MS
            dir.listFiles()?.forEach { f ->
                if ((f.name.startsWith("preview-") || f.name.startsWith("graded-")) &&
                    f.name.endsWith(".jpg") &&
                    f.lastModified() in 1..cutoff
                ) {
                    f.delete()
                }
            }
        }
    }

    /**
     * 阶段一：仅拍照落盘到缓存源文件，立即返回供吐片/显影使用，不等待高清导出。
     * 源文件在后台导出成功前保留，导出失败也不删除，避免丢片；
     * 若相机明确返回 ImageCaptureException（肯定无迟到落盘），立即清理空任务文件防止滞留。
     */
    suspend fun captureSource(
        id: String,
        ui: CaptureUiModel,
        prefs: FlowCamPreferences,
        shoot: suspend (File, () -> Unit) -> Unit
    ): File {
        scanned.await()
        val file = withContext(Dispatchers.IO) { spool.prepare(id, ui, prefs) }
        val start = System.currentTimeMillis()
        try {
            shoot(file) { scheduleLateRecovery(id) }
        } catch (captureErr: androidx.camera.core.ImageCaptureException) {
            withContext(Dispatchers.IO + NonCancellable) { spool.complete(id) }
            throw captureErr
        }
        Log.i(TIMING_TAG, "id=$id stage=take ms=${System.currentTimeMillis() - start} bytes=${file.length()}")
        return file
    }

    /**
     * 生成低分辨率无框调色预览图（长边 ≤768px）供吐片/显影立即展示，色彩与成片同源；
     * 失败时回退源文件，绝不阻断吐片。
     */
    suspend fun makePreview(sourceFile: File, id: String, ui: CaptureUiModel): File =
        withContext(Dispatchers.IO) {
            val start = System.currentTimeMillis()
            runCatching {
                val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(sourceFile)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val longSide = maxOf(info.size.width, info.size.height)
                    if (longSide > PREVIEW_LONG_SIDE) {
                        val scale = PREVIEW_LONG_SIDE.toFloat() / longSide.toFloat()
                        decoder.setTargetSize(
                            (info.size.width * scale).roundToInt().coerceAtLeast(1),
                            (info.size.height * scale).roundToInt().coerceAtLeast(1)
                        )
                    }
                }
                val graded = try {
                    EglOffscreenFilmRenderer.render(decoded, ui.gradingParams, RenderQualityTier.LOW)
                } finally {
                    decoded.recycle()
                }
                val preview = File(dir, "preview-$id.jpg")
                try {
                    preview.outputStream().use { stream ->
                        check(graded.compress(Bitmap.CompressFormat.JPEG, 88, stream))
                    }
                } finally {
                    graded.recycle()
                }
                Log.i(TIMING_TAG, "id=$id stage=preview ms=${System.currentTimeMillis() - start}")
                preview
            }.getOrElse { error ->
                Log.w(TIMING_TAG, "id=$id stage=preview_failed fallback=source", error)
                // 优先保留独立预览副本，避免后台提交后删除正在解码的原片。
                runCatching { sourceFile.copyTo(File(dir, "preview-$id.jpg"), overwrite = true) }
                    .getOrDefault(sourceFile)
            }
        }

    /**
     * 阶段二：入队到应用级有界串行队列（内存上限 4，超限任务留驻持久化 spool 顺序恢复），
     * 不再为每张连拍创建无限等待的大对象协程，也不长期持有已销毁的 ViewModel 回调。
     */
    fun enqueueExport(
        file: File,
        id: String,
        ui: CaptureUiModel,
        prefs: FlowCamPreferences
    ) {
        val accepted = coordinator.enqueue(QueuedExport(file, id, ui, prefs))
        if (!accepted) {
            Log.i(TIMING_TAG, "id=$id stage=enqueue_overflow_to_spool max_mem=${ExportQueueCoordinator.MAX_IN_MEMORY_QUEUE}")
        }
    }

    suspend fun exportCaptured(file: File, id: String, ui: CaptureUiModel, prefs: FlowCamPreferences): Uri {
        val result = exportMutex.withLock {
            withContext(Dispatchers.IO + NonCancellable) {
                publish(file, id, ui, prefs, pendingEdit = null)
            }
        }
        runCatching { spool.complete(id) }
        markFinished(id)
        return result.primaryUri
    }

    suspend fun save(
        id: String,
        ui: CaptureUiModel,
        prefs: FlowCamPreferences,
        shoot: suspend (File) -> Unit
    ): Uri {
        val file = captureSource(id, ui, prefs) { f, _ -> shoot(f) }
        return exportCaptured(file, id, ui, prefs)
    }

    private suspend fun publish(
        file: File,
        id: String,
        ui: CaptureUiModel,
        prefs: FlowCamPreferences,
        pendingEdit: InstantFilmSession?
    ): ExportCaptureResult {
        check(prefs.saveOriginalPhoto || prefs.saveFilteredPhoto || prefs.saveFramedInstantPhoto) {
            "未开启任何照片保存格式"
        }
        val publishStart = System.currentTimeMillis()
        val time = Instant.ofEpochMilli(file.lastModified()).atZone(ZoneId.systemDefault())
        val prefix = time.format(DateTimeFormatter.ofPattern("'FLOWCAM_'yyyyMMdd_HHmmss_SSS")) + "_" + id.take(6)
        val outputs = linkedMapOf<String, Uri>()
        var privateSourceUri: Uri? = null
        var displayRatio = 0f

        suspend fun write(kind: String, image: Bitmap?) {
            val writeStart = System.currentTimeMillis()
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "${prefix}_$kind.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FlowCam")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            try {
                spool.track(id, uri.toString())
            } catch (failure: Exception) {
                // 入账失败时该项尚未写入图片且仍为 pending，不得继续发布。
                if (!PhotoOutputs.deleteUri(app, uri)) {
                    Log.e(TIMING_TAG, "id=$id stage=untracked_pending_cleanup failed=1")
                }
                throw failure
            }
            outputs[kind] = uri
            checkNotNull(resolver.openOutputStream(uri)).use { stream ->
                if (image == null) {
                    file.inputStream().use { it.copyTo(stream) }
                } else {
                    check(image.compress(Bitmap.CompressFormat.JPEG, prefs.jpegQuality, stream))
                }
            }
            Log.i(TIMING_TAG, "id=$id stage=encode_$kind ms=${System.currentTimeMillis() - writeStart}")
        }

        try {
            if (prefs.saveOriginalPhoto) write("original", null)
            if (prefs.saveFilteredPhoto || prefs.saveFramedInstantPhoto) {
                val decodeStart = System.currentTimeMillis()
                // ImageDecoder 严格遵循 JPEG EXIF 旋转与前置镜像标记，按档位与内存预算一次解码到位
                val source = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val size = info.size
                    val budget = EglOffscreenFilmRenderer.computeSafeExportSize(
                        srcWidth = size.width,
                        srcHeight = size.height,
                        tier = prefs.renderQualityTier
                    )
                    if (budget.targetWidth < size.width || budget.targetHeight < size.height) {
                        decoder.setTargetSize(budget.targetWidth, budget.targetHeight)
                    }
                }

                Log.i(
                    TIMING_TAG,
                    "id=$id stage=decode ms=${System.currentTimeMillis() - decodeStart} " +
                        "size=${source.width}x${source.height} tier=${prefs.renderQualityTier}"
                )
                val renderStart = System.currentTimeMillis()
                val graded = try {
                    EglOffscreenFilmRenderer.render(
                        source = source,
                        params = ui.gradingParams,
                        tier = prefs.renderQualityTier
                    )
                } finally {
                    source.recycle()
                }
                Log.i(TIMING_TAG, "id=$id stage=render ms=${System.currentTimeMillis() - renderStart}")

                try {
                    if (prefs.saveFilteredPhoto) {
                        write("film", graded)
                    }
                    if (prefs.saveFramedInstantPhoto) {
                        val folder = PrivatePrints.directory(app)
                        val tmpSource = File(folder, "$id.jpg.tmp")
                        val sourceFile = File(folder, "$id.jpg")
                        // 经临时文件原子写入私有底片，空间不足或中断时绝不残留半截 JPEG，且优先发布成品。
                        runCatching {
                            folder.mkdirs()
                            tmpSource.outputStream().use { check(graded.compress(Bitmap.CompressFormat.JPEG, 96, it)) }
                            check(tmpSource.length() > 0L)
                            // 同目录原子替换；失败时不得直接覆盖或删除已有底片。
                            check(tmpSource.renameTo(sourceFile)) { "底片原子替换失败" }
                            privateSourceUri = Uri.fromFile(sourceFile)
                        }.onFailure {
                            if (tmpSource.exists() && !tmpSource.delete()) {
                                Log.w(TIMING_TAG, "id=$id stage=tmp_cleanup failed=1")
                            }
                            Log.w(TIMING_TAG, "未能保留无框源图", it)
                        }
                        val frameSession = pendingEdit ?: InstantFilmSession(
                            id, Uri.fromFile(file).toString(), ui.aspectRatio.displayLabel, ui.aspectRatio.ratioFloat,
                            ui.selectedFilter.displayNameZh, prefs.instantFilmStyleId,
                            InstantFilmMetadata(
                                dateText = if (prefs.dateWatermarkEnabled) time.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) else "",
                                caption = if (prefs.signatureEnabled) prefs.signatureText else "",
                                useMonospaceFont = prefs.monoWatermark
                            )
                        )
                        val framed = InstantFilmExporter.renderFramedBitmap(graded, frameSession)
                        try {
                            displayRatio = framed.width.toFloat() / framed.height
                            write("paper", framed)
                        } finally {
                            framed.recycle()
                        }
                    }
                } finally {
                    graded.recycle()
                }
            }

            for (uri in outputs.values) {
                check(
                    resolver.update(
                        uri,
                        ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                        null,
                        null
                    ) == 1
                )
            }

            val primary = outputs["paper"] ?: outputs["film"] ?: outputs.getValue("original")
            val metadata = JSONObject().apply {
                put("schemaVersion", FilmGradingSerializer.SCHEMA_VERSION)
                put("grading", JSONObject(FilmGradingSerializer.encodeParams(ui.gradingParams)))
                put("dateText", pendingEdit?.metadata?.dateText ?: if (prefs.dateWatermarkEnabled) time.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) else "")
                put("mono", prefs.monoWatermark)
                put("qualityTier", prefs.renderQualityTier.name)
                put("outputs", JSONObject(outputs.mapValues { it.value.toString() }))
            }
            library.savePhotoRecord(
                PhotoRecordEntity(
                    id = id,
                    mediaStoreUri = primary.toString(),
                    privateSourcePath = privateSourceUri?.path,
                    framedAspectRatio = displayRatio,
                    createdAtEpochMs = time.toInstant().toEpochMilli(),
                    aspectRatio = ui.aspectRatio.displayLabel,
                    filterId = ui.selectedFilter.id,
                    filmStyleId = pendingEdit?.styleId ?: prefs.instantFilmStyleId,
                    captionText = pendingEdit?.metadata?.caption ?: if (prefs.signatureEnabled) prefs.signatureText else "",
                    locationLabel = pendingEdit?.metadata?.locationText.orEmpty(),
                    weatherLabel = pendingEdit?.metadata?.weatherText.orEmpty(),
                    backNote = pendingEdit?.metadata?.backNote.orEmpty(),
                    gradingParamsJson = metadata.toString()
                )
            )
            Log.i(
                TIMING_TAG,
                "id=$id stage=publish_total ms=${System.currentTimeMillis() - publishStart} outputs=${outputs.keys}"
            )
            return ExportCaptureResult(
                primaryUri = primary,
                framedUri = outputs["paper"],
                unframedHighResUri = outputs["film"] ?: privateSourceUri ?: outputs["original"]
            )
        } catch (failure: Throwable) {
            // 只回收本次发布的文件。失败时保留账本与原片，下次先清账再恢复。
            var failed = spool.clearLedgerUris(id)
            if (!PrivatePrints.delete(app, privateSourceUri?.path)) failed++
            if (failed > 0) Log.e(TIMING_TAG, "id=$id stage=rollback failed=$failed")
            throw failure
        }
    }

}
