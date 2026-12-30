package com.flowcam.feature.gallery

import android.content.Context
import com.flowcam.core.common.BatchItemIssue
import com.flowcam.core.common.BatchProgressBus
import com.flowcam.core.common.BatchState
import com.flowcam.core.common.BatchTaskKind
import com.flowcam.core.database.PhotoLibraryRepository
import com.flowcam.core.database.PhotoOutputs
import com.flowcam.core.database.PrivatePrints
import com.flowcam.feature.instantfilm.InstantFilmExporter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** 为同一批量导出任务中的每张照片生成确定性记录 ID，确保进程强杀续跑时严格幂等不重复生成 PNG */
internal fun deterministicBatchPngRecordId(taskId: String, photoId: String): String =
    UUID.nameUUIDFromBytes("flowcam-batch-png:$taskId:$photoId".toByteArray(Charsets.UTF_8)).toString()

/**
 * 批量相册操作应用级托管管理器（由 DefaultAppContainer 持有）：
 * - 独立 SupervisorJob 作用域：离开相册页后继续后台执行；
 * - 逐张持锁（绝不整批持锁）、张间检查取消标志，取消或失败后保留已完成成果；
 * - 启动前先经 BatchJobStore 持久化任务，每处理一张原子更新进度；强杀重启后通过 pendingRecovery 供用户显式选择「继续」或「放弃」（绝不自动重跑永久删除）；
 * - EXPORT_PNG 续跑前先执行 PhotoOutputs.recoverPending，并按确定性 recordId 防重复发布；
 * - 经 BatchNotifier 统一管理通知开始/进度/完成/取消/异常/启动清理。
 */
class BatchPhotoManager internal constructor(
    private val appContext: Context?,
    private val library: PhotoLibraryRepository?,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    internal val operationInProgress: AtomicBoolean = AtomicBoolean(false),
    private val jobStore: BatchJobStore? = appContext?.let(::BatchJobStore),
    private val notifier: BatchNotifier = if (appContext != null) BatchNotifier(appContext)
    else BatchNotifier(post = { _, _, _, _, _ -> }, clearAll = {}),
    private val recoverPendingPrints: suspend () -> Boolean = {
        val ctx = appContext
        val lib = library
        if (ctx != null && lib != null) {
            PrivatePrints.lock.withLock { PhotoOutputs.recoverPending(ctx, lib) }
        } else {
            true
        }
    }
) {
    constructor(context: Context, library: PhotoLibraryRepository) : this(
        appContext = context.applicationContext,
        library = library,
        dispatcher = Dispatchers.IO
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val _state = MutableStateFlow(BatchState())
    val state: StateFlow<BatchState> = _state.asStateFlow()

    private val _pendingRecovery = MutableStateFlow<PersistedBatchJob?>(null)
    val pendingRecovery: StateFlow<PersistedBatchJob?> = _pendingRecovery.asStateFlow()

    private var activeJob: Job? = null
    private val cancelRequested = AtomicBoolean(false)
    private var lastRetryRunner: ((List<String>) -> Unit)? = null

    private fun publishState(newState: BatchState) {
        _state.value = newState
        BatchProgressBus.update(newState)
    }

    fun isRunning(): Boolean = _state.value.running

    /** 启动或进入相册时检查是否存在强杀中断的未完成批量任务（绝不自动执行，交由用户选择继续或放弃） */
    fun checkPendingRecovery() {
        notifier.clearOnStartupIfIdle(isRunning())
        if (isRunning()) return
        val loaded = jobStore?.loadPending()
        if (loaded != null && loaded.remainingIds.isNotEmpty()) {
            _pendingRecovery.value = loaded
        } else if (loaded != null) {
            jobStore?.clear()
            _pendingRecovery.value = null
        } else {
            _pendingRecovery.value = null
        }
    }

    fun cancelActiveBatch() {
        if (!_state.value.running) return
        cancelRequested.set(true)
    }

    fun dismissReport() {
        if (_state.value.running) return
        publishState(BatchState())
        notifier.clear()
    }

    fun retryFailed(): Boolean {
        val current = _state.value
        if (operationInProgress.get() || current.running || current.failedItems.isEmpty()) return false
        val runner = lastRetryRunner ?: return false
        val failedIds = current.failedItems.map { it.photoId }.distinct()
        if (failedIds.isEmpty()) return false
        runner(failedIds)
        return true
    }

    /** 用户确认「放弃」上次强杀中断的批量任务：回收未提交 PNG 账本并清理持久化状态 */
    fun abandonPendingBatch() {
        val pending = _pendingRecovery.value ?: return
        _pendingRecovery.value = null
        activeJob = scope.launch {
            if (pending.kind == BatchTaskKind.EXPORT_PNG) {
                runCatching { recoverPendingPrints() }
            }
            jobStore?.clear()
            notifier.clear()
            publishState(
                BatchState(
                    taskId = pending.taskId,
                    kind = pending.kind,
                    running = false,
                    cancelled = true,
                    total = pending.photoIds.size,
                    done = pending.doneIds.size,
                    failed = pending.failedItems.size,
                    skipped = pending.skippedItems.size,
                    failedItems = pending.failedItems,
                    skippedItems = pending.skippedItems,
                    summaryText = "已放弃上次中断的${pending.kind.label}（已完成 ${pending.doneIds.size}/${pending.photoIds.size}）",
                    canRetryFailed = false
                )
            )
        }
    }

    /** 用户确认「继续」上次强杀中断的批量任务（支持全部 4 种任务类型） */
    fun resumePendingBatch(): Boolean {
        val pending = _pendingRecovery.value ?: return false
        val ctx = appContext ?: return false
        val lib = library ?: return false
        _pendingRecovery.value = null
        return when (pending.kind) {
            BatchTaskKind.RESTYLE -> {
                val styleId = pending.targetStyleId ?: return false
                launchPersistedBatch(
                    job = pending,
                    retryFactory = { ids -> startBatchRestyle(ids, styleId) },
                    beforeResume = null
                ) { id ->
                    PhotoRedrawEngine.redrawOne(ctx, lib, id) { record ->
                        record.session().copy(styleId = styleId)
                    }
                }
            }
            BatchTaskKind.EDIT_METADATA -> {
                val patch = pending.metadataPatch ?: return false
                launchPersistedBatch(
                    job = pending,
                    retryFactory = { ids -> startBatchMetadataEdit(ids, patch) },
                    beforeResume = null
                ) { id ->
                    PhotoRedrawEngine.redrawOne(ctx, lib, id) { record ->
                        patch.applyTo(record.session())
                    }
                }
            }
            BatchTaskKind.EXPORT_PNG -> {
                launchPersistedBatch(
                    job = pending,
                    retryFactory = { ids -> startBatchExportPng(ids, existingTaskId = pending.taskId) },
                    beforeResume = recoverPendingPrints
                ) { id ->
                    exportGalleryPng(
                        ctx,
                        lib,
                        id,
                        recordId = deterministicBatchPngRecordId(pending.taskId, id)
                    )
                }
            }
            BatchTaskKind.DELETE_SYSTEM -> {
                launchPersistedBatch(
                    job = pending,
                    retryFactory = { ids -> startBatchDeleteSystem(ids) },
                    beforeResume = null
                ) { id -> deleteGalleryPhoto(ctx, lib, id) }
            }
        }
    }

    /** 1. 批量换相纸（调用统一 redrawOne，无底片计 skipped，可重试失败清单） */
    fun startBatchRestyle(photoIds: List<String>, targetStyleId: String): Boolean {
        val ctx = appContext ?: return false
        val lib = library ?: return false
        val uniqueIds = photoIds.distinct()
        if (uniqueIds.isEmpty()) return false
        val job = PersistedBatchJob(
            taskId = UUID.randomUUID().toString(),
            kind = BatchTaskKind.RESTYLE,
            photoIds = uniqueIds,
            targetStyleId = targetStyleId
        )
        return launchPersistedBatch(
            job = job,
            retryFactory = { ids -> startBatchRestyle(ids, targetStyleId) },
            beforeResume = null
        ) { id ->
            PhotoRedrawEngine.redrawOne(ctx, lib, id) { record ->
                record.session().copy(styleId = targetStyleId)
            }
        }
    }

    /** 2. 批量改配文/地点/天气/备注（仅覆写已勾选字段，逐张重绘，无底片计 skipped） */
    fun startBatchMetadataEdit(photoIds: List<String>, patch: BatchMetadataPatch): Boolean {
        if (!patch.hasAnyField) return false
        val ctx = appContext ?: return false
        val lib = library ?: return false
        val uniqueIds = photoIds.distinct()
        if (uniqueIds.isEmpty()) return false
        val job = PersistedBatchJob(
            taskId = UUID.randomUUID().toString(),
            kind = BatchTaskKind.EDIT_METADATA,
            photoIds = uniqueIds,
            metadataPatch = patch
        )
        return launchPersistedBatch(
            job = job,
            retryFactory = { ids -> startBatchMetadataEdit(ids, patch) },
            beforeResume = null
        ) { id ->
            PhotoRedrawEngine.redrawOne(ctx, lib, id) { record ->
                patch.applyTo(record.session())
            }
        }
    }

    /** 3. 逐张导 PNG，和详情页共用同一持锁入册路径，使用 taskId+photoId 确定性 recordId 保证续跑幂等。 */
    fun startBatchExportPng(photoIds: List<String>, existingTaskId: String? = null): Boolean {
        val ctx = appContext ?: return false
        val lib = library ?: return false
        val uniqueIds = photoIds.distinct()
        if (uniqueIds.isEmpty()) return false
        val taskId = existingTaskId ?: UUID.randomUUID().toString()
        val job = PersistedBatchJob(
            taskId = taskId,
            kind = BatchTaskKind.EXPORT_PNG,
            photoIds = uniqueIds
        )
        return launchPersistedBatch(
            job = job,
            retryFactory = { ids -> startBatchExportPng(ids, existingTaskId = taskId) },
            beforeResume = null
        ) { id ->
            exportGalleryPng(
                ctx,
                lib,
                id,
                recordId = deterministicBatchPngRecordId(taskId, id)
            )
        }
    }

    /** 4. 永久删除本次拍摄的所有系统输出和私有底片。 */
    fun startBatchDeleteSystem(photoIds: List<String>): Boolean {
        val ctx = appContext ?: return false
        val lib = library ?: return false
        val uniqueIds = photoIds.distinct()
        if (uniqueIds.isEmpty()) return false
        val job = PersistedBatchJob(
            taskId = UUID.randomUUID().toString(),
            kind = BatchTaskKind.DELETE_SYSTEM,
            photoIds = uniqueIds
        )
        return launchPersistedBatch(
            job = job,
            retryFactory = { ids -> startBatchDeleteSystem(ids) },
            beforeResume = null
        ) { id -> deleteGalleryPhoto(ctx, lib, id) }
    }

    /** 兼容现有测试入口 */
    internal fun launchBatch(
        kind: BatchTaskKind,
        photoIds: List<String>,
        retryFactory: ((List<String>) -> Unit)? = null,
        executeOne: suspend (String) -> RedrawOneResult
    ): Boolean {
        val uniqueIds = photoIds.distinct()
        if (uniqueIds.isEmpty()) return false
        val job = PersistedBatchJob(
            taskId = UUID.randomUUID().toString(),
            kind = kind,
            photoIds = uniqueIds
        )
        return launchPersistedBatch(job, retryFactory, beforeResume = null, executeOne = executeOne)
    }

    /** 持久化批量执行核心：启动先落盘、逐张更新进度、支持张间取消、续跑幂等与统一终态清理 */
    internal fun launchPersistedBatch(
        job: PersistedBatchJob,
        retryFactory: ((List<String>) -> Unit)? = null,
        beforeResume: (suspend () -> Boolean)? = null,
        executeOne: suspend (String) -> RedrawOneResult
    ): Boolean {
        val remaining = job.remainingIds
        if (job.photoIds.isEmpty() || remaining.isEmpty()) {
            jobStore?.clear()
            return false
        }
        if (!operationInProgress.compareAndSet(false, true)) return false

        _pendingRecovery.value = null
        cancelRequested.set(false)
        lastRetryRunner = retryFactory

        val doneIds = ArrayList(job.doneIds)
        val failed = ArrayList(job.failedItems)
        val skipped = ArrayList(job.skippedItems)
        val total = job.photoIds.size

        fun buildSnapshot(running: Boolean, cancelled: Boolean, summary: String, canRetry: Boolean) = BatchState(
            taskId = job.taskId,
            kind = job.kind,
            running = running,
            cancelled = cancelled,
            total = total,
            done = doneIds.size,
            failed = failed.size,
            skipped = skipped.size,
            failedItems = failed.toList(),
            skippedItems = skipped.toList(),
            summaryText = summary,
            canRetryFailed = canRetry
        )

        fun persistCurrent(stage: String) {
            runCatching {
                jobStore?.save(
                    job.copy(
                        doneIds = doneIds.toList(),
                        failedItems = failed.toList(),
                        skippedItems = skipped.toList(),
                        stage = stage,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
            }
        }

        val initialProcessed = doneIds.size + failed.size + skipped.size
        val initialText = "${job.kind.label}中 $initialProcessed/$total"
        persistCurrent(PersistedBatchJob.STAGE_RUNNING)
        publishState(buildSnapshot(running = true, cancelled = false, summary = initialText, canRetry = false))

        activeJob = scope.launch {
            var fatalError = false
            var beforeResumeBlocked = false
            try {
                notifier.notifyStarted(job.kind, initialProcessed, total)
                if (beforeResume != null) {
                    val recoveredOk = runCatching { beforeResume() }.getOrDefault(false)
                    if (!recoveredOk) {
                        // 上次未提交 PNG 账本未能核实回收时，中止续跑并保留持久化任务供稍后重试或放弃
                        fatalError = true
                        beforeResumeBlocked = true
                        failed.add(BatchItemIssue(remaining.first(), "上次未提交导出待清理，暂不重复导出"))
                        return@launch
                    }
                }
                for (id in remaining) {
                    if (cancelRequested.get() || !isActive) break
                    val result = try {
                        executeOne(id)
                    } catch (e: OutOfMemoryError) {
                        RedrawOneResult.Failed("内存不足", e)
                    } catch (e: Exception) {
                        RedrawOneResult.Failed(e.message ?: "处理失败", e)
                    } catch (e: Error) {
                        fatalError = true
                        failed.add(BatchItemIssue(id, "处理异常，批量任务中断"))
                        persistCurrent(PersistedBatchJob.STAGE_FAILED)
                        break
                    }
                    when (result) {
                        RedrawOneResult.Success -> doneIds.add(id)
                        is RedrawOneResult.Skipped -> skipped.add(BatchItemIssue(id, result.reason))
                        is RedrawOneResult.Failed -> failed.add(BatchItemIssue(id, result.reason))
                    }
                    persistCurrent(PersistedBatchJob.STAGE_RUNNING)
                    val processed = doneIds.size + failed.size + skipped.size
                    val text = "${job.kind.label}中 $processed/$total"
                    publishState(buildSnapshot(running = true, cancelled = false, summary = text, canRetry = false))
                    notifier.notifyProgress(job.kind, processed, total)
                }
            } finally {
                try {
                    val processed = doneIds.size + failed.size + skipped.size
                    val userCancelled = !fatalError && (cancelRequested.get() || processed < total)
                    val prefix = when {
                        fatalError -> "${job.kind.label}异常中断"
                        userCancelled -> "${job.kind.label}已取消"
                        else -> "${job.kind.label}完成"
                    }
                    val parts = buildList {
                        add("成功 ${doneIds.size}")
                        if (skipped.isNotEmpty()) add("跳过 ${skipped.size}")
                        if (failed.isNotEmpty()) add("失败 ${failed.size}")
                    }.joinToString(" · ")
                    val summary = "$prefix：$parts"
                    if (beforeResumeBlocked) {
                        // 账本未清完时保留待恢复任务，避免重复生成或静默丢失
                        _pendingRecovery.value = job
                    } else {
                        // 正常结束、用户主动取消或单项异常终态清理活动任务（进程强杀时文件仍保留供下次恢复）
                        jobStore?.clear()
                    }
                    publishState(
                        buildSnapshot(
                            running = false,
                            cancelled = userCancelled,
                            summary = summary,
                            canRetry = !beforeResumeBlocked && failed.isNotEmpty() && retryFactory != null
                        )
                    )
                    when {
                        fatalError -> notifier.notifyError(job.kind, summary, processed, total)
                        userCancelled -> notifier.notifyCancelled(job.kind, summary, processed, total)
                        else -> notifier.notifyCompleted(job.kind, summary, processed, total)
                    }
                } finally {
                    operationInProgress.set(false)
                }
            }
        }
        return true
    }

    internal suspend fun awaitIdleForTest() {
        activeJob?.join()
    }
}

/** 先逐个删系统输出，再删除底片，全部成功才移除记录和墙面关联，失败保留记录支持重试。 */
internal suspend fun deleteGalleryPhoto(
    context: Context,
    library: PhotoLibraryRepository,
    photoId: String
): RedrawOneResult = withContext(Dispatchers.IO + NonCancellable) {
    PrivatePrints.lock.withLock {
        val record = library.getPhotoById(photoId)
            ?: return@withLock RedrawOneResult.Skipped("照片记录已不存在")
        val failed = PhotoOutputs.deleteAll(context, record)
        if (failed.isNotEmpty()) {
            return@withLock RedrawOneResult.Failed("有 ${failed.size} 个系统文件未能删除，保留应用记录")
        }
        if (!PrivatePrints.delete(context, record.privateSourcePath)) {
            return@withLock RedrawOneResult.Failed("系统文件已删除，私有底片清理失败")
        }
        library.removePhotoRecord(photoId)
        RedrawOneResult.Success
    }
}

/**
 * 导出和入册共用一把锁，避免相册移除、对账、重绘在中间改变源记录。
 * 若传入确定性 [recordId] 且 Room 中已存在该导出记录（强杀发生在入册后、doneIds 落盘前），直接幂等返回成功绝不重复导出。
 */
internal suspend fun exportGalleryPng(
    context: Context,
    library: PhotoLibraryRepository,
    photoId: String,
    back: Boolean = false,
    recordId: String = UUID.randomUUID().toString()
): RedrawOneResult = withContext(Dispatchers.IO + NonCancellable) {
    PrivatePrints.lock.withLock {
        if (library.getPhotoById(recordId) != null) {
            InstantFilmExporter.finishPending(context, recordId)
            return@withLock RedrawOneResult.Success
        }
        val source = library.getPhotoById(photoId)
            ?: return@withLock RedrawOneResult.Skipped("照片记录已不存在")
        val exported = if (back) {
            InstantFilmExporter.exportBackPrint(context, source.session(), recordId = recordId)
        } else {
            InstantFilmExporter.exportFramedPrint(
                context, source.session().copy(unframedHighResUri = source.mediaStoreUri),
                alreadyFramed = PhotoRedrawEngine.isAlreadyFramedRecord(source), recordId = recordId
            )
        }
        val uri = exported.getOrElse { return@withLock RedrawOneResult.Failed("PNG 导出失败", it) }
        try {
            val current = library.getPhotoById(photoId)
            if (current == null) {
                return@withLock if (InstantFilmExporter.rollbackPending(context, recordId)) {
                    RedrawOneResult.Skipped("照片记录已不存在")
                } else {
                    RedrawOneResult.Failed("源照片已移除，PNG 待清理")
                }
            }
            library.savePhotoRecord(
                current.copy(
                    id = recordId,
                    mediaStoreUri = uri.toString(),
                    privateSourcePath = null,
                    isFavorite = false,
                    createdAtEpochMs = System.currentTimeMillis(),
                    framedAspectRatio = PrivatePrints.ratio(context, uri),
                    gradingParamsJson = JSONObject().put("kind", if (back) "back_png" else "png").toString()
                )
            )
        } catch (e: Exception) {
            val removed = InstantFilmExporter.rollbackPending(context, recordId)
            return@withLock RedrawOneResult.Failed(if (removed) "PNG 入册失败" else "PNG 入册失败，副本待清理", e)
        }
        // Room 已提交，账本清理失败交由启动恢复，切勿回滚已入册的成品。
        InstantFilmExporter.finishPending(context, recordId)
        RedrawOneResult.Success
    }
}
