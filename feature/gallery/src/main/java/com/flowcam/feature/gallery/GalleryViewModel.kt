package com.flowcam.feature.gallery

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.flowcam.core.common.BatchState
import com.flowcam.core.database.MediaStoreReconciler
import com.flowcam.core.database.PhotoLibraryRepository
import com.flowcam.core.database.PrivatePrints
import com.flowcam.core.database.RedrawRecovery
import com.flowcam.core.database.entity.PhotoRecordEntity
import com.flowcam.core.database.entity.PhotoWallItemEntity
import com.flowcam.core.datastore.UserPreferencesRepository
import com.flowcam.feature.instantfilm.InstantFilmSession
import com.flowcam.feature.photowall.PhotoWallTheme
import com.flowcam.feature.photowall.PhotoWallViewportEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

enum class GalleryViewMode(val label: String) {
    GRID("网格相册"),
    FAVORITES("收藏"),
    TIMELINE("时间轴"),
    COVER_FLOW("3D Cover Flow"),
    SCATTER_WALL("拍立得照片墙"),
    CORKBOARD("软木板"),
    CALENDAR("摄影日历")
}

private data class RemovedPhotoSnapshot(
    val records: List<PhotoRecordEntity>,
    val wallItems: List<PhotoWallItemEntity>
)

class GalleryViewModel(
    private val photoLibraryRepository: PhotoLibraryRepository,
    private val preferencesRepository: UserPreferencesRepository,
    private var batchManager: BatchPhotoManager? = null
) : ViewModel() {

    private val photosNullable: StateFlow<List<PhotoRecordEntity>?> = photoLibraryRepository.observePhotos()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = null
        )

    private val favoritesNullable: StateFlow<List<PhotoRecordEntity>?> = photoLibraryRepository.observeFavoritePhotos()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = null
        )

    val photosLoaded: StateFlow<Boolean> = photosNullable
        .map { it != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

    val favoritesLoaded: StateFlow<Boolean> = favoritesNullable
        .map { it != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

    val photos: StateFlow<List<PhotoRecordEntity>> = photosNullable
        .map { it.orEmpty() }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    val favoritePhotos: StateFlow<List<PhotoRecordEntity>> = favoritesNullable
        .map { it.orEmpty() }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    val deskWallItems: StateFlow<List<PhotoWallItemEntity>> =
        photoLibraryRepository.observeWallItems(PhotoWallTheme.DESK_SCATTER.wallKey)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val corkboardItems: StateFlow<List<PhotoWallItemEntity>> =
        photoLibraryRepository.observeWallItems(PhotoWallTheme.CORKBOARD.wallKey)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val seededWallKeys: StateFlow<Set<String>> = preferencesRepository.preferences
        .map { it.seededWallKeys }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptySet())

    private val _selectedMode = MutableStateFlow(GalleryViewMode.GRID)
    val selectedMode: StateFlow<GalleryViewMode> = _selectedMode.asStateFlow()

    // 多选 UI 状态（仅用于网格 / 收藏 / 时间轴，不用于详情页和 Cover Flow）
    private val _selectionMode = MutableStateFlow(false)
    val selectionMode: StateFlow<Boolean> = _selectionMode.asStateFlow()

    private val _selectedIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedIds: StateFlow<Set<String>> = _selectedIds.asStateFlow()

    private val fallbackBatchState = MutableStateFlow(BatchState())
    val batchState: StateFlow<BatchState> = batchManager?.state ?: fallbackBatchState.asStateFlow()

    private val fallbackPendingRecovery = MutableStateFlow<PersistedBatchJob?>(null)
    val pendingBatchRecovery: StateFlow<PersistedBatchJob?> =
        batchManager?.pendingRecovery ?: fallbackPendingRecovery.asStateFlow()

    private val _lastRemoved = MutableStateFlow<RemovedPhotoSnapshot?>(null)
    val lastRemovedRecord: StateFlow<PhotoRecordEntity?> = _lastRemoved
        .map { it?.records?.firstOrNull() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    val lastRemovedCount: StateFlow<Int> = _lastRemoved
        .map { it?.records?.size ?: 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    fun selectMode(mode: GalleryViewMode) {
        if (mode != GalleryViewMode.GRID && mode != GalleryViewMode.FAVORITES && mode != GalleryViewMode.TIMELINE) {
            exitSelection()
        }
        _selectedMode.value = mode
    }

    fun enterSelection(initialPhotoId: String? = null) {
        _selectionMode.value = true
        if (initialPhotoId != null) {
            _selectedIds.value = _selectedIds.value + initialPhotoId
        }
    }

    fun toggleSelection(photoId: String) {
        val current = _selectedIds.value
        val next = if (photoId in current) current - photoId else current + photoId
        _selectedIds.value = next
    }

    fun selectAll(visibleIds: Collection<String>) {
        val target = visibleIds.toSet()
        _selectedIds.value = if (_selectedIds.value.containsAll(target) && target.isNotEmpty()) {
            emptySet()
        } else {
            target
        }
    }

    fun toggleDateSelection(datePhotoIds: Collection<String>) {
        val target = datePhotoIds.toSet()
        if (target.isEmpty()) return
        val current = _selectedIds.value
        _selectionMode.value = true
        _selectedIds.value = if (current.containsAll(target)) current - target else current + target
    }

    fun exitSelection() {
        _selectionMode.value = false
        _selectedIds.value = emptySet()
    }

    /** 进相册时先完成中断重绘自愈，再与 MediaStore 对账，清理系统相册已被外删的幽灵记录及照片墙关联行 */
    fun reconcileWithMediaStore(context: Context) {
        viewModelScope.launch {
            val recovered = RedrawRecovery.recoverOnStartup(context, photoLibraryRepository)
            if (recovered > 0) {
                com.flowcam.core.designsystem.components.ThumbnailMemoryCache.clear()
            }
            val purged = MediaStoreReconciler.reconcileGhostRecords(context, photoLibraryRepository)
            withContext(Dispatchers.IO) {
                photoLibraryRepository.getAllPhotosOnce().filter { it.framedAspectRatio <= 0 }.forEach { record ->
                    val ratio = runCatching { PrivatePrints.ratio(context, Uri.parse(record.mediaStoreUri)) }.getOrDefault(0f)
                    if (ratio > 0) photoLibraryRepository.fillRatio(record.id, ratio)
                }
                requireBatchManager(context).checkPendingRecovery()
            }
            if (purged > 0) {
                _notice.value = "已自动清理 $purged 条失效的相册记录"
            }
        }
    }

    private val seedLock = Mutex()

    fun seedWall(theme: PhotoWallTheme, items: List<PhotoWallItemEntity>, manual: Boolean = false) {
        viewModelScope.launch {
            seedLock.withLock {
                val key = theme.wallKey
                if (!manual && key in preferencesRepository.preferences.first().seededWallKeys) return@withLock
                if (photoLibraryRepository.observeWallItems(key).first().isEmpty()) {
                    photoLibraryRepository.saveWallItems(items)
                }
                preferencesRepository.markWallSeeded(key)
            }
        }
    }

    fun saveWallItem(item: PhotoWallItemEntity) {
        viewModelScope.launch { photoLibraryRepository.saveWallItem(item) }
    }

    fun removeWallItem(itemId: String) {
        viewModelScope.launch { photoLibraryRepository.removeWallItem(itemId) }
    }

    /** 将导出的照片墙高清图写入 Room 入册，立即在相册可见 */
    fun recordExportedWall(context: Context, uri: Uri, theme: PhotoWallTheme) {
        viewModelScope.launch {
            try {
                val meta = JSONObject().apply {
                    put("kind", "photo_wall_export")
                    put("wallTheme", theme.wallKey)
                    put("outputs", JSONObject(mapOf("paper" to uri.toString())))
                }
                photoLibraryRepository.savePhotoRecord(
                    PhotoRecordEntity(
                        id = UUID.randomUUID().toString(),
                        mediaStoreUri = uri.toString(),
                        framedAspectRatio = withContext(Dispatchers.IO) { runCatching { PrivatePrints.ratio(context, uri) }.getOrDefault(0f) },
                        createdAtEpochMs = System.currentTimeMillis(),
                        aspectRatio = "WALL",
                        filterId = "wall",
                        filmStyleId = theme.wallKey.lowercase(),
                        captionText = theme.label,
                        gradingParamsJson = meta.toString()
                    )
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("FlowCam", "导出记录写入失败", e)
                _notice.value = "墙面图已保存到系统，应用相册登记失败"
            }
        }
    }

    /** 在撤销窗口关闭后才移除私有底片（全程持 PrivatePrints.lock 并逐条复核 Room，防止与撤销/重绘/对账竞态）。 */
    private var app: Context? = null
    private fun finishUndo() {
        val snapshot = _lastRemoved.value ?: return
        _lastRemoved.value = null
        val context = app ?: return
        viewModelScope.launch(NonCancellable + Dispatchers.IO) {
            var anyDeleteFailed = false
            PrivatePrints.lock.withLock {
                for (rec in snapshot.records) {
                    if (photoLibraryRepository.getPhotoById(rec.id) != null) continue
                    val source = PrivatePrints.file(context, rec.privateSourcePath)
                    if (source != null && !source.delete()) {
                        anyDeleteFailed = true
                    }
                }
            }
            if (anyDeleteFailed) postNotice("部分底片清理失败，可在设置中重试")
        }
    }

    override fun onCleared() { finishUndo() }

    fun removeFromAppOnly(context: Context, record: PhotoRecordEntity) {
        removeBatchFromAppOnly(context, listOf(record))
    }

    /** 批量仅移出应用相册（系统原图保留，支持多张原子撤销恢复记录及照片墙关联） */
    fun removeBatchFromAppOnly(context: Context, records: List<PhotoRecordEntity>) {
        if (records.isEmpty()) return
        viewModelScope.launch {
            finishUndo()
            val ids = records.map { it.id }.distinct()
            val wallItems = withContext(Dispatchers.IO + NonCancellable) {
                PrivatePrints.lock.withLock {
                    val items = photoLibraryRepository.getWallItemsForPhotos(ids)
                    photoLibraryRepository.removePhotoRecords(ids)
                    items
                }
            }
            app = context.applicationContext
            _lastRemoved.value = RemovedPhotoSnapshot(records, wallItems)
            exitSelection()
            _notice.value = if (records.size == 1) {
                "已从 FlowCam 相册移除（系统原图保留）"
            } else {
                "已移出 ${records.size} 张照片（系统原图保留）"
            }
        }
    }

    fun undoRemoveFromApp() {
        val snapshot = _lastRemoved.value ?: return
        _lastRemoved.value = null
        val context = app
        viewModelScope.launch(NonCancellable + Dispatchers.IO) {
            PrivatePrints.lock.withLock {
                val sanitized = snapshot.records.map { rec ->
                    val intactPath = if (context != null &&
                        PrivatePrints.file(context, rec.privateSourcePath) != null
                    ) rec.privateSourcePath else null
                    rec.copy(privateSourcePath = intactPath)
                }
                photoLibraryRepository.restorePhotoRecordsWithWallItems(sanitized, snapshot.wallItems)
            }
            _notice.value = if (snapshot.records.size == 1) "已撤销移除" else "已撤销移出 ${snapshot.records.size} 张照片"
        }
    }

    fun deleteWithSystemOriginal(context: Context, record: PhotoRecordEntity) = runSingleOperation {
        finishUndo()
        when (val result = deleteGalleryPhoto(context.applicationContext, photoLibraryRepository, record.id)) {
            RedrawOneResult.Success -> postNotice("已删除相册记录、系统输出和私有底片")
            is RedrawOneResult.Skipped -> postNotice(result.reason)
            is RedrawOneResult.Failed -> postNotice(result.reason)
        }
    }

    /** 单张原子切换收藏（通过 DAO 事务内 1 - isFavorite 避免界面捕获旧值误覆盖） */
    fun toggleFavorite(record: PhotoRecordEntity) {
        viewModelScope.launch {
            val updated = photoLibraryRepository.toggleFavorite(record.id)
            if (updated != null) {
                _notice.value = if (updated) "已加入收藏" else "已取消收藏"
            }
        }
    }

    /** 批量设置收藏状态（IN 条件单次更新 DAO） */
    fun setBatchFavorite(records: List<PhotoRecordEntity>, favorite: Boolean) {
        if (records.isEmpty()) return
        val ids = records.map { it.id }
        viewModelScope.launch {
            val updated = photoLibraryRepository.setFavorite(ids, favorite)
            exitSelection()
            _notice.value = if (favorite) "已收藏 $updated 张照片" else "已取消收藏 $updated 张照片"
        }
    }

    /** 解析应优先分享的相框成品 URI（若 gradingParamsJson 中记录了 paper 输出则优先分享相框图） */
    fun resolveShareUri(record: PhotoRecordEntity): Uri {
        val framedUriStr = runCatching {
            val root = JSONObject(record.gradingParamsJson)
            root.optJSONObject("outputs")?.optString("paper")?.takeIf { it.isNotBlank() }
        }.getOrNull()
        return Uri.parse(framedUriStr ?: record.mediaStoreUri)
    }

    fun resolveShareUris(records: List<PhotoRecordEntity>): List<Uri> = records.map(::resolveShareUri)

    fun putOnWall(record: PhotoRecordEntity) {
        putBatchOnWall(listOf(record))
    }

    fun putBatchOnWall(records: List<PhotoRecordEntity>) {
        if (records.isEmpty()) return
        viewModelScope.launch {
            val theme = PhotoWallTheme.DESK_SCATTER
            val existingItems = photoLibraryRepository.observeWallItems(theme.wallKey).first()
            val capped = records.take(MAX_BATCH_WALL_ITEMS)
            val truncated = records.size > MAX_BATCH_WALL_ITEMS
            var nextZ = (existingItems.maxOfOrNull { it.zIndex } ?: 0) + 1
            val toSave = ArrayList<PhotoWallItemEntity>()
            capped.forEachIndexed { idx, rec ->
                if (photoLibraryRepository.getPhotoById(rec.id) != null) {
                    val existing = existingItems.find { it.photoRecordId == rec.id }
                    if (existing != null) {
                        // 保留用户已有墙面坐标与旋转，仅提升显示层级
                        toSave.add(existing.copy(zIndex = nextZ++))
                    } else {
                        // 按紧凑螺旋网格错峰排布，避免大批量照片重叠在同一点
                        val base = PhotoWallViewportEngine.generateDefaultItem(rec.id, existingItems.size + idx, theme)
                        val col = idx % 3
                        val row = idx / 3
                        toSave.add(
                            base.copy(
                                offsetX = 28f + col * 108f + (row % 2) * 14f,
                                offsetY = 56f + row * 124f + (col % 2) * 10f,
                                zIndex = nextZ++
                            )
                        )
                    }
                }
            }
            if (toSave.isNotEmpty()) {
                photoLibraryRepository.saveWallItems(toSave)
                preferencesRepository.markWallSeeded(theme.wallKey)
                exitSelection()
                selectMode(GalleryViewMode.SCATTER_WALL)
                if (truncated) {
                    _notice.value = "已将前 ${toSave.size} 张放到桌面照片墙（单次上限 ${MAX_BATCH_WALL_ITEMS} 张，已保留原有布局）"
                } else if (toSave.size > 1) {
                    _notice.value = "已将 ${toSave.size} 张照片放到桌面照片墙"
                }
            }
        }
    }

    // 批量执行时仍允许浏览和退出详情。只有真正读写成品时才尝试取得共享操作权。
    private val operationInProgress = batchManager?.operationInProgress ?: AtomicBoolean(false)
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private fun runSingleOperation(action: suspend () -> Unit) {
        viewModelScope.launch {
            if (!operationInProgress.compareAndSet(false, true)) {
                postNotice("相册任务正在运行，请稍后再试")
                return@launch
            }
            _busy.value = true
            try {
                action()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                postNotice("相册操作失败，请检查存储空间和权限")
            } catch (e: OutOfMemoryError) {
                postNotice("内存不足，无法处理照片")
            } finally {
                _busy.value = false
                operationInProgress.set(false)
            }
        }
    }

    fun exportPng(context: Context, record: PhotoRecordEntity) =
        exportPng(context, record, back = false)

    fun exportBackPng(context: Context, record: PhotoRecordEntity) =
        exportPng(context, record, back = true)

    private fun exportPng(context: Context, record: PhotoRecordEntity, back: Boolean) = runSingleOperation {
        when (val result = exportGalleryPng(context.applicationContext, photoLibraryRepository, record.id, back)) {
            RedrawOneResult.Success -> postNotice(if (back) "已导出相纸背面 PNG 并加入相册" else "已导出 PNG 并加入相册")
            is RedrawOneResult.Skipped -> postNotice(result.reason)
            is RedrawOneResult.Failed -> postNotice(result.reason)
        }
    }

    /** 单张详情重绘：与批量编辑共用 PhotoRedrawEngine.redrawOne() */
    fun redraw(context: Context, record: PhotoRecordEntity, edit: InstantFilmSession, done: () -> Unit) =
        runSingleOperation {
            when (val outcome = PhotoRedrawEngine.redrawOne(context, photoLibraryRepository, record.id) { edit }) {
                RedrawOneResult.Success -> {
                    done()
                    postNotice("已更新系统相册和拍立得相纸")
                }
                is RedrawOneResult.Skipped -> postNotice(outcome.reason)
                is RedrawOneResult.Failed -> postNotice("更新失败：${outcome.reason}")
            }
        }

    // ---- 批量后台任务入口（委托应用级 BatchPhotoManager，退出相册继续运行） ----

    private fun requireBatchManager(context: Context): BatchPhotoManager =
        batchManager ?: BatchPhotoManager(
            context.applicationContext, photoLibraryRepository, operationInProgress = operationInProgress
        ).also { manager ->
            batchManager = manager
            viewModelScope.launch { manager.state.collect { fallbackBatchState.value = it } }
            viewModelScope.launch { manager.pendingRecovery.collect { fallbackPendingRecovery.value = it } }
        }

    fun resumePendingBatch(context: Context) {
        val mgr = requireBatchManager(context)
        if (operationInProgress.get()) {
            postNotice("相册任务正在运行，请稍后再试")
            return
        }
        if (!mgr.resumePendingBatch()) {
            postNotice("无法继续上次中断的批量任务")
        }
    }

    fun abandonPendingBatch(context: Context) {
        requireBatchManager(context).abandonPendingBatch()
    }

    fun startBatchRestyle(context: Context, photoIds: List<String>, targetStyleId: String) {
        val mgr = requireBatchManager(context)
        if (operationInProgress.get()) {
            postNotice("相册任务正在运行，请稍后再试")
            return
        }
        if (mgr.startBatchRestyle(photoIds, targetStyleId)) {
            exitSelection()
        }
    }

    fun startBatchMetadataEdit(context: Context, photoIds: List<String>, patch: BatchMetadataPatch) {
        if (!patch.hasAnyField) {
            postNotice("请至少开启一个要批量修改的字段")
            return
        }
        val mgr = requireBatchManager(context)
        if (operationInProgress.get()) {
            postNotice("相册任务正在运行，请稍后再试")
            return
        }
        if (mgr.startBatchMetadataEdit(photoIds, patch)) {
            exitSelection()
        }
    }

    fun startBatchExportPng(context: Context, photoIds: List<String>) {
        val mgr = requireBatchManager(context)
        if (operationInProgress.get()) {
            postNotice("相册任务正在运行，请稍后再试")
            return
        }
        if (mgr.startBatchExportPng(photoIds)) {
            exitSelection()
        }
    }

    fun startBatchDeleteSystem(context: Context, photoIds: List<String>) {
        val mgr = requireBatchManager(context)
        if (operationInProgress.get()) {
            postNotice("相册任务正在运行，请稍后再试")
            return
        }
        finishUndo()
        if (mgr.startBatchDeleteSystem(photoIds)) {
            exitSelection()
        }
    }

    fun cancelBatch() {
        batchManager?.cancelActiveBatch()
    }

    fun retryBatchFailed() {
        if (batchManager?.retryFailed() != true) {
            postNotice("没有可重试的失败项")
        }
    }

    fun dismissBatchReport() {
        batchManager?.dismissReport()
    }

    fun postNotice(message: String) {
        _notice.value = message
    }

    fun clearNotice() {
        _notice.value = null
        finishUndo()
    }

    companion object {
        internal const val MAX_BATCH_WALL_ITEMS = 18

        fun factory(
            repository: PhotoLibraryRepository,
            preferencesRepository: UserPreferencesRepository,
            batchManager: BatchPhotoManager? = null
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return GalleryViewModel(repository, preferencesRepository, batchManager) as T
                }
            }
    }
}
