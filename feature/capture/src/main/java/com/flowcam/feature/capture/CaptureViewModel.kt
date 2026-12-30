package com.flowcam.feature.capture

import android.net.Uri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.flowcam.core.camera.CameraXController
import com.flowcam.core.camera.FlashMode
import com.flowcam.core.common.AdjustmentPanel
import com.flowcam.core.common.AspectRatio
import com.flowcam.core.common.FlowCamErrorCode
import com.flowcam.core.common.FlowCamEvent
import com.flowcam.core.common.FlowCamState
import com.flowcam.core.common.FlowCamStateStore
import com.flowcam.core.database.PhotoLibraryRepository
import com.flowcam.core.database.entity.PhotoRecordEntity
import com.flowcam.core.datastore.FlowCamPreferences
import com.flowcam.core.datastore.UserPreferencesRepository
import com.flowcam.core.graphics.FilmGradingSerializer
import com.flowcam.core.graphics.model.ColorGradingParams
import com.flowcam.core.graphics.model.FilterPreset
import com.flowcam.feature.filter.FilterCatalogRepository
import com.flowcam.feature.instantfilm.InstantFilmMetadata
import com.flowcam.feature.instantfilm.InstantFilmSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class CaptureUiModel(
    val aspectRatio: AspectRatio = AspectRatio.RATIO_1_1,
    val flashMode: FlashMode = FlashMode.AUTO,
    val timerSeconds: Int = 0,
    val countdown: Int = 0,
    val selectedFilter: FilterPreset = FilterCatalogRepository.findById("instant"),
    val gradingParams: ColorGradingParams = FilterCatalogRepository.findById("instant").defaultParams,
    val guides: Int = 0,
    val activeFilmSession: InstantFilmSession? = null,
    val statusBanner: String? = null
)

class CaptureViewModel(
    private val preferencesRepository: UserPreferencesRepository,
    private val library: PhotoLibraryRepository,
    private val exporter: PhotoExporter
) : ViewModel() {

    val recent = library.observePhotos().map { photos -> photos.take(8).map { it.mediaStoreUri } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 跨会话持久化的单滤镜调色配置表 */
    private val grades = linkedMapOf<String, ColorGradingParams>()
    private var gradesHydrated = false
    private var persistGradesJob: Job? = null
    private var pendingMetadataJob: Job? = null

    /** 暂存后台导出完成前用户在展示页编辑的配文/备注，即使提前点击“继续拍”也不丢编辑 */
    private val pendingSessionEdits = ConcurrentHashMap<String, InstantFilmSession>()

    private val stateStore = FlowCamStateStore(initialState = FlowCamState.Collapsed)
    val camState: StateFlow<FlowCamState> = stateStore.state

    val preferences: StateFlow<FlowCamPreferences> = preferencesRepository.preferences
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = FlowCamPreferences(guideSeen = true)
        )

    private val _uiModel = MutableStateFlow(CaptureUiModel())
    val uiModel: StateFlow<CaptureUiModel> = _uiModel.asStateFlow()

    val filterPresets: List<FilterPreset> = FilterCatalogRepository.presets

    /** 应用级导出结果监听器（onCleared 时主动注销，杜绝 PhotoExporter 长期持有已销毁的 ViewModel） */
    private val exportListener = object : PhotoExporter.ExportListener {
        override fun onExportSuccess(id: String, result: ExportCaptureResult) {
            _uiModel.update { current ->
                val active = current.activeFilmSession
                current.copy(
                    activeFilmSession = if (active?.captureId == id) {
                        active.copy(
                            isExportingHighRes = false,
                            framedMediaUri = result.framedUri?.toString(),
                            unframedHighResUri = result.unframedHighResUri?.toString()
                        )
                    } else active,
                    statusBanner = "照片已安全保存至 Pictures/FlowCam"
                )
            }
            viewModelScope.launch {
                exporter.getPendingEdit(id)?.let(::persistFilmSessionMetadata)
            }
        }

        override fun onExportFailure(id: String, error: Throwable) {
            android.util.Log.e("FlowCam", "Background export failed id=$id", error)
            _uiModel.update { current ->
                val active = current.activeFilmSession
                current.copy(
                    activeFilmSession = if (active?.captureId == id) {
                        active.copy(
                            isExportingHighRes = false,
                            unframedHighResUri = null
                        )
                    } else active,
                    statusBanner = "高清保存失败，原片已保留待重试，请检查存储空间"
                )
            }
        }
    }

    init {
        exporter.registerListener(exportListener)
        viewModelScope.launch {
            preferencesRepository.preferences.collect { prefs ->
                val preset = FilterCatalogRepository.findById(prefs.defaultFilterId)
                // 首次加载或用户在设置页执行了“恢复默认设置”时同步 DataStore 中的滤镜配置
                if (!gradesHydrated || prefs.savedFilterGradesJson.isEmpty()) {
                    grades.clear()
                    if (prefs.savedFilterGradesJson.isNotEmpty()) {
                        val decoded = FilmGradingSerializer.decodeGradeMap(prefs.savedFilterGradesJson) { id ->
                            FilterCatalogRepository.findById(id).defaultParams
                        }
                        grades.putAll(decoded)
                    }
                    gradesHydrated = true
                    _uiModel.update { current ->
                        current.copy(
                            aspectRatio = prefs.defaultAspectRatio,
                            selectedFilter = preset,
                            gradingParams = grades[preset.id] ?: preset.defaultParams
                        )
                    }
                } else {
                    _uiModel.update { current ->
                        current.copy(
                            aspectRatio = prefs.defaultAspectRatio,
                            selectedFilter = preset,
                            gradingParams = if (current.selectedFilter.id == preset.id) current.gradingParams
                            else grades[preset.id] ?: preset.defaultParams
                        )
                    }
                }
            }
        }
    }

    fun dispatch(event: FlowCamEvent) {
        stateStore.dispatch(event)
    }

    fun cycleAspectRatio() = stepAspectRatio(1)

    fun stepAspectRatio(direction: Int) {
        val entries = AspectRatio.entries
        val nextIndex = (entries.indexOf(_uiModel.value.aspectRatio) + entries.size + direction.coerceIn(-1, 1)) % entries.size
        val nextRatio = entries[nextIndex]
        _uiModel.update { it.copy(aspectRatio = nextRatio) }
        viewModelScope.launch {
            preferencesRepository.updateAspectRatio(nextRatio)
        }
    }

    fun cycleFlashMode() {
        val entries = FlashMode.entries
        val next = entries[(entries.indexOf(_uiModel.value.flashMode) + 1) % entries.size]
        _uiModel.update { it.copy(flashMode = next) }
    }

    fun cycleTimerSeconds() {
        val next = when (_uiModel.value.timerSeconds) {
            0 -> 3
            3 -> 10
            else -> 0
        }
        _uiModel.update { it.copy(timerSeconds = next) }
    }

    fun selectFilter(preset: FilterPreset) {
        val previous = uiModel.value
        grades[previous.selectedFilter.id] = previous.gradingParams
        openPanel(AdjustmentPanel.FILTER_PRESETS)
        _uiModel.update {
            it.copy(
                selectedFilter = preset,
                gradingParams = grades[preset.id] ?: preset.defaultParams
            )
        }
        schedulePersistGrades(immediate = true)
        viewModelScope.launch {
            preferencesRepository.updateDefaultFilter(preset.id)
        }
    }

    private fun openPanel(panel: AdjustmentPanel) {
        if ((camState.value as? FlowCamState.Adjusting)?.activePanel != panel) {
            stateStore.dispatch(FlowCamEvent.OpenAdjustment(panel))
        }
    }

    fun beginGrading() = openPanel(AdjustmentPanel.COLOR_MATRIX_2D)

    fun updateGradingXY(temperature: Float, saturation: Float) {
        beginGrading()
        _uiModel.update { current ->
            val updated = current.gradingParams.copy(
                temperature = temperature.coerceIn(-1f, 1f),
                saturation = saturation.coerceIn(-1f, 1f)
            )
            grades[current.selectedFilter.id] = updated
            current.copy(gradingParams = updated)
        }
        schedulePersistGrades(immediate = false)
    }

    fun updateFilterIntensity(intensity: Float) {
        beginGrading()
        _uiModel.update { current ->
            val updated = current.gradingParams.copy(
                intensity = intensity.coerceIn(0f, 1f)
            )
            grades[current.selectedFilter.id] = updated
            current.copy(gradingParams = updated)
        }
        schedulePersistGrades(immediate = false)
    }

    fun resetGradingToPreset() {
        _uiModel.update { current ->
            grades.remove(current.selectedFilter.id)
            current.copy(gradingParams = current.selectedFilter.defaultParams)
        }
        schedulePersistGrades(immediate = true)
        stateStore.dispatch(FlowCamEvent.CloseAdjustment)
    }

    private fun schedulePersistGrades(immediate: Boolean) {
        persistGradesJob?.cancel()
        val snapshot = HashMap(grades)
        persistGradesJob = viewModelScope.launch {
            if (!immediate) delay(280L)
            val encoded = FilmGradingSerializer.encodeGradeMap(snapshot)
            preferencesRepository.updateSavedFilterGradesJson(encoded)
        }
    }

    fun cycleGuides() {
        _uiModel.update { it.copy(guides = (it.guides + 1) % 4) }
    }

    fun shoot(camera: CameraXController, lifecycle: Lifecycle) {
        // 拍摄前冻结完整调色参数与质量档位快照，后续切换滤镜不会污染正在保存的照片
        val uiSnapshot = uiModel.value.copy(gradingParams = uiModel.value.gradingParams.clamped())
        val prefsSnapshot = preferences.value
        if (!prefsSnapshot.saveOriginalPhoto && !prefsSnapshot.saveFilteredPhoto && !prefsSnapshot.saveFramedInstantPhoto) {
            _uiModel.update { it.copy(statusBanner = "请先在设置中选择一种保存格式") }
            return
        }
        val id = UUID.randomUUID().toString()
        if (stateStore.dispatch(FlowCamEvent.TriggerShutter(id)) != FlowCamState.Capturing(id)) return
        viewModelScope.launch {
            try {
                for (remaining in uiSnapshot.timerSeconds downTo 1) {
                    _uiModel.update { it.copy(countdown = remaining) }
                    delay(1000)
                    if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                }
                _uiModel.update { it.copy(countdown = 0) }
                // 倒计时结束瞬间再采集一次最新调色参数快照，然后锁定供导出管线使用
                val finalUiSnapshot = uiModel.value.copy(gradingParams = uiModel.value.gradingParams.clamped())
                val finalPrefsSnapshot = preferences.value
                camera.setFlashMode(finalUiSnapshot.flashMode)
                camera.onShutter(finalPrefsSnapshot.shutterSoundEnabled)
                // 阶段一：仅拍照落盘 + 无框低清调色预览，立即吐片，不等高清导出（修复照完长时间卡住）
                val sourceFile = exporter.captureSource(id, finalUiSnapshot, finalPrefsSnapshot) { file, onLateSaved ->
                    camera.take(file, onLateSaved)
                }
                val previewFile = exporter.makePreview(sourceFile, id, finalUiSnapshot)
                exporter.retainReviewSession(id)
                val today = Instant.ofEpochMilli(sourceFile.lastModified()).atZone(ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                val filmSession = InstantFilmSession(
                    captureId = id,
                    // 展示层固定显示无框调色预览，杜绝“相框套相框”；后台高清导出期间禁用分享与 PNG 导出
                    savedMediaUri = Uri.fromFile(previewFile).toString(),
                    aspectRatioLabel = finalUiSnapshot.aspectRatio.displayLabel,
                    aspectRatioFloat = finalUiSnapshot.aspectRatio.ratioFloat,
                    filterName = finalUiSnapshot.selectedFilter.displayNameZh,
                    styleId = finalPrefsSnapshot.instantFilmStyleId,
                    metadata = InstantFilmMetadata(
                        dateText = if (finalPrefsSnapshot.dateWatermarkEnabled) today else "",
                        caption = if (finalPrefsSnapshot.signatureEnabled) finalPrefsSnapshot.signatureText else "",
                        useMonospaceFont = finalPrefsSnapshot.monoWatermark,
                        exifSummary = "${finalUiSnapshot.selectedFilter.displayNameZh} · ${finalUiSnapshot.aspectRatio.displayLabel}"
                    ),
                    isExportingHighRes = true
                )
                _uiModel.update {
                    it.copy(
                        activeFilmSession = filmSession,
                        statusBanner = "正在后台保存高清照片…"
                    )
                }
                // 阶段二：交由应用级有界队列执行高清导出（内存上限 4，超限留驻 spool 串行恢复），不绑定 ViewModel 生命周期
                exporter.enqueueExport(
                    file = sourceFile,
                    id = id,
                    ui = finalUiSnapshot,
                    prefs = finalPrefsSnapshot
                )
                // 进入第六阶段机械吐片 -> 显影 -> 互动展示分支
                dispatch(FlowCamEvent.CaptureFrameReady)
            } catch (failure: Throwable) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                if (failure !is Exception && failure !is OutOfMemoryError) throw failure
                android.util.Log.e("FlowCam", "Photo capture", failure)
                dispatch(FlowCamEvent.ReportError(FlowCamErrorCode.STORAGE_WRITE_FAILED, "拍摄未完成，请检查相机和存储空间"))
            } finally {
                _uiModel.update { it.copy(countdown = 0) }
                if (camState.value is FlowCamState.Capturing) dispatch(FlowCamEvent.ReturnToPreview)
            }
        }
    }

    fun finishGuide() {
        viewModelScope.launch { preferencesRepository.setGuideSeen(true) }
    }

    fun markFluidCloudPromptSeen() {
        viewModelScope.launch { preferencesRepository.setFluidCloudPromptSeen(true) }
    }

    fun updateActiveFilmSession(session: InstantFilmSession) {
        if (_uiModel.value.activeFilmSession?.captureId != session.captureId) return
        val styleChanged = _uiModel.value.activeFilmSession?.styleId != session.styleId
        pendingSessionEdits[session.captureId] = session
        exporter.recordPendingEdit(session)
        pendingMetadataJob?.cancel()
        pendingMetadataJob = viewModelScope.launch {
            delay(400L)
            persistFilmSessionMetadata(session)
        }
        _uiModel.update { current ->
            val active = current.activeFilmSession
            if (active?.captureId != session.captureId) current
            else current.copy(activeFilmSession = active.copy(
                styleId = session.styleId, metadata = session.metadata,
                hasUserEdits = true
            ))
        }
        if (styleChanged) viewModelScope.launch {
            preferencesRepository.updateFilmStyle(session.styleId)
        }
    }

    fun persistFilmSessionMetadata(session: InstantFilmSession) {
        pendingSessionEdits[session.captureId] = session
        exporter.recordPendingEdit(session)
        viewModelScope.launch {
            try {
                saveLatestEdit(session.captureId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("FlowCam", "相纸编辑保存失败", e)
                showStatusBanner("相纸编辑未保存，请检查存储空间")
            }
        }
    }

    private suspend fun saveLatestEdit(id: String) {
        editLock.withLock {
            val existing = library.getPhotoById(id) ?: return@withLock
            val latest = pendingSessionEdits[id] ?: exporter.getPendingEdit(id) ?: return@withLock
            // 禁止 upsert：查询之后可能已经执行了删除，更新不能复活记录。
            library.updateExisting(existing.copy(
                filmStyleId = latest.styleId,
                captionText = latest.metadata.caption,
                locationLabel = latest.metadata.locationText,
                weatherLabel = latest.metadata.weatherText,
                backNote = latest.metadata.backNote
            ))
            pendingSessionEdits.remove(id, latest)
            exporter.clearPendingEditIfMatches(id, latest)
        }
    }

    private val editLock = kotlinx.coroutines.sync.Mutex()

    fun recordExportedInstantPrint(session: InstantFilmSession, savedUri: Uri) {
        viewModelScope.launch {
            try {
                val metadata = JSONObject().apply {
                    put("kind", "instant_print_export")
                    put("sourceCaptureId", session.captureId)
                    put("outputs", JSONObject(mapOf("paper" to savedUri.toString())))
                }
                library.savePhotoRecord(
                    PhotoRecordEntity(
                        id = UUID.randomUUID().toString(),
                        mediaStoreUri = savedUri.toString(),
                        framedAspectRatio = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            exporter.displayRatio(savedUri)
                        },
                        createdAtEpochMs = System.currentTimeMillis(),
                        aspectRatio = session.aspectRatioLabel,
                        filterId = uiModel.value.selectedFilter.id,
                        filmStyleId = session.styleId,
                        captionText = session.metadata.caption,
                        locationLabel = session.metadata.locationText,
                        weatherLabel = session.metadata.weatherText,
                        backNote = session.metadata.backNote,
                        gradingParamsJson = metadata.toString()
                    )
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("FlowCam", "导出记录写入失败", e)
                showStatusBanner("相纸已保存到系统，应用相册登记失败")
            }
        }
    }

    fun finishInstantFilmReview() {
        pendingMetadataJob?.cancel()
        val closing = _uiModel.value.activeFilmSession
        if (closing != null) {
            if (closing.hasUserEdits) {
                persistFilmSessionMetadata(closing)
            }
            exporter.releaseReviewSession(closing.captureId)
        }
        _uiModel.update { it.copy(activeFilmSession = null) }
        dispatch(FlowCamEvent.ReturnToPreview)
    }

    override fun onCleared() {
        exporter.unregisterListener(exportListener)
        pendingMetadataJob?.cancel()
        persistGradesJob?.cancel()
        // ViewModel 销毁时将尚未落盘的防抖编辑与滤镜参数交由独立非取消作用域落库，避免静默丢编辑
        val pendingEdits = HashMap(pendingSessionEdits)
        val gradesSnapshot = if (grades.isNotEmpty()) HashMap(grades) else null
        if (pendingEdits.isNotEmpty() || gradesSnapshot != null) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
                for (id in pendingEdits.keys) {
                    runCatching { saveLatestEdit(id) }
                        .onFailure { android.util.Log.w("FlowCam", "VM 销毁兜底保存相纸编辑失败 id=$id", it) }
                }
                if (gradesSnapshot != null) {
                    runCatching {
                        val encoded = FilmGradingSerializer.encodeGradeMap(gradesSnapshot)
                        preferencesRepository.updateSavedFilterGradesJson(encoded)
                    }.onFailure { android.util.Log.w("FlowCam", "VM 销毁兜底保存滤镜配置失败", it) }
                }
            }
        }
        super.onCleared()
    }

    fun showStatusBanner(message: String) {
        _uiModel.update { it.copy(statusBanner = message) }
    }

    fun exportCurrentFilterPresetJson(): String {
        return FilmGradingSerializer.encodeParams(uiModel.value.gradingParams)
    }

    fun importFilterPresetJson(json: String): Boolean {
        if (json.isBlank() || !json.contains("{")) return false
        val decoded = FilmGradingSerializer.decodeParams(json, uiModel.value.selectedFilter.defaultParams)
        _uiModel.update { current ->
            grades[current.selectedFilter.id] = decoded
            current.copy(
                gradingParams = decoded,
                statusBanner = "已导入并应用滤镜配置"
            )
        }
        schedulePersistGrades(immediate = true)
        return true
    }

    fun dismissStatusBanner() {
        _uiModel.update { it.copy(statusBanner = null) }
    }

    companion object {
        fun factory(repository: UserPreferencesRepository, library: PhotoLibraryRepository, exporter: PhotoExporter): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return CaptureViewModel(repository, library, exporter) as T
                }
            }
    }
}
