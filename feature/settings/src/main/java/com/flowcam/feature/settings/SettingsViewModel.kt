package com.flowcam.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.flowcam.core.common.AspectRatio
import com.flowcam.core.common.DevelopingDuration
import com.flowcam.core.common.PreviewRenderMode
import com.flowcam.core.common.RenderQualityTier
import com.flowcam.core.datastore.FlowCamPreferences
import com.flowcam.core.datastore.UserPreferencesRepository
import com.flowcam.core.graphics.FilmGradingSerializer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val preferencesRepository: UserPreferencesRepository
) : ViewModel() {

    val preferences: StateFlow<FlowCamPreferences> = preferencesRepository.preferences
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = FlowCamPreferences()
        )

    private val _presetActionMessage = MutableStateFlow<String?>(null)
    val presetActionMessage: StateFlow<String?> = _presetActionMessage.asStateFlow()

    fun setAspectRatio(ratio: AspectRatio) {
        viewModelScope.launch { preferencesRepository.updateAspectRatio(ratio) }
    }

    fun setDevelopingDuration(duration: DevelopingDuration) {
        viewModelScope.launch { preferencesRepository.updateDevelopingDuration(duration) }
    }

    fun setRenderQualityTier(tier: RenderQualityTier) {
        viewModelScope.launch { preferencesRepository.updateRenderQualityTier(tier) }
    }

    fun setPreviewRenderMode(mode: PreviewRenderMode) {
        viewModelScope.launch { preferencesRepository.updatePreviewRenderMode(mode) }
    }

    fun setBackgroundBlurIntensity(intensity: Float) {
        viewModelScope.launch { preferencesRepository.updateBackgroundBlurIntensity(intensity) }
    }

    fun setAnimationsEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateAnimationsEnabled(enabled) }
    }

    fun setAnimationSpeed(speed: Float) {
        viewModelScope.launch { preferencesRepository.updateAnimationSpeed(speed) }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateHapticsEnabled(enabled) }
    }

    fun setShutterSoundEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateShutterSoundEnabled(enabled) }
    }

    fun watermark(enabled: Boolean? = null, text: String? = null, mono: Boolean? = null) {
        viewModelScope.launch { preferencesRepository.watermark(enabled, text, mono) }
    }

    fun setDateWatermarkEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateDateWatermark(enabled) }
    }

    /** 三个保存开关分别原子落盘，避免连续拨动读取旧快照互相覆盖 */
    fun setSaveOriginal(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateSaveOriginal(enabled) }
    }

    fun setSaveFiltered(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateSaveFiltered(enabled) }
    }

    fun setSaveFramed(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.updateSaveFramed(enabled) }
    }

    fun setJpegQuality(quality: Int) {
        viewModelScope.launch { preferencesRepository.updateJpegQuality(quality) }
    }

    /**
     * 从剪贴板 JSON 导入已导出的滤镜调色预设包（支持 FilmGradingSerializer v1 schema）并合并持久化。
     */
    fun importFilterPresetsJson(rawText: String?) {
        val trimmed = rawText?.trim().orEmpty()
        if (trimmed.isEmpty() || !trimmed.startsWith("{")) {
            _presetActionMessage.value = "剪贴板为空或不是有效的 JSON 预设"
            return
        }
        val decoded = FilmGradingSerializer.decodeGradeMap(trimmed)
        if (decoded.isEmpty()) {
            _presetActionMessage.value = "未解析到有效的 FlowCam 滤镜预设条目"
            return
        }
        viewModelScope.launch {
            val existing = FilmGradingSerializer.decodeGradeMap(preferences.value.savedFilterGradesJson)
            val merged = LinkedHashMap(existing).apply { putAll(decoded) }
            val encoded = FilmGradingSerializer.encodeGradeMap(merged)
            preferencesRepository.updateSavedFilterGradesJson(encoded)
            _presetActionMessage.value = "已成功导入 ${decoded.size} 套滤镜调色预设"
        }
    }

    fun notifyPresetExported() {
        _presetActionMessage.value = "已复制当前滤镜预设 JSON 到剪贴板"
    }

    fun clearPresetActionMessage() {
        _presetActionMessage.value = null
    }

    fun resetDefaults() {
        viewModelScope.launch {
            preferencesRepository.resetToDefaults()
            _presetActionMessage.value = "已恢复默认设置"
        }
    }

    companion object {
        fun factory(repository: UserPreferencesRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return SettingsViewModel(repository) as T
                }
            }
    }
}
