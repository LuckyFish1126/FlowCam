package com.flowcam.core.datastore

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.flowcam.core.common.AspectRatio
import com.flowcam.core.common.DevelopingDuration
import com.flowcam.core.common.PreviewRenderMode
import com.flowcam.core.common.RenderQualityTier
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private const val DATASTORE_TAG = "FlowCamPrefs"

private val Context.flowCamDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "flowcam_user_preferences",
    produceMigrations = { listOf(Fix2Defaults) },
    corruptionHandler = ReplaceFileCorruptionHandler { ex ->
        Log.w(DATASTORE_TAG, "Preferences file corrupted; resetting cleanly to defaults", ex)
        emptyPreferences()
    }
)

interface UserPreferencesRepository {
    val preferences: Flow<FlowCamPreferences>
    suspend fun updateAspectRatio(aspectRatio: AspectRatio)
    suspend fun updateDefaultFilter(filterId: String)
    suspend fun updateFilmStyle(filmStyleId: String)
    suspend fun updateDevelopingDuration(duration: DevelopingDuration)
    suspend fun updateAnimationsEnabled(enabled: Boolean)
    suspend fun updateAnimationSpeed(speed: Float)
    suspend fun updateHapticsEnabled(enabled: Boolean)
    suspend fun updateShutterSoundEnabled(enabled: Boolean)
    suspend fun updateBackgroundBlurIntensity(intensity: Float)
    suspend fun updateRenderQualityTier(tier: RenderQualityTier)
    suspend fun updatePreviewRenderMode(mode: PreviewRenderMode)
    /** 三个保存选项各自独立原子写入，防止连续快速拨动开关互相覆盖 */
    suspend fun updateSaveOriginal(enabled: Boolean)
    suspend fun updateSaveFiltered(enabled: Boolean)
    suspend fun updateSaveFramed(enabled: Boolean)
    suspend fun updateSaveOptions(
        saveOriginal: Boolean,
        saveFiltered: Boolean,
        saveFramed: Boolean
    )
    suspend fun updateJpegQuality(quality: Int)
    suspend fun setGuideSeen(seen: Boolean)
    suspend fun setFluidCloudPromptSeen(seen: Boolean)
    suspend fun watermark(enabled: Boolean? = null, text: String? = null, mono: Boolean? = null)
    suspend fun updateDateWatermark(enabled: Boolean)
    suspend fun updateSavedFilterGradesJson(json: String)
    suspend fun markWallSeeded(wallKey: String)
    suspend fun resetToDefaults()
}

class DataStoreUserPreferencesRepository(
    context: Context
) : UserPreferencesRepository {

    private val dataStore = context.applicationContext.flowCamDataStore

    internal object Keys {
        val DEFAULT_ASPECT_RATIO = stringPreferencesKey("default_aspect_ratio")
        val DEFAULT_FILTER_ID = stringPreferencesKey("default_filter_id")
        val FILM_STYLE_ID = stringPreferencesKey("film_style_id")
        val DEVELOPING_SECONDS = intPreferencesKey("developing_seconds")
        val ANIMATION_SPEED = floatPreferencesKey("animation_speed")
        val ANIMATIONS_ENABLED = booleanPreferencesKey("animations_enabled")
        val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val SHUTTER_SOUND_ENABLED = booleanPreferencesKey("shutter_sound_enabled")
        val BACKGROUND_BLUR = floatPreferencesKey("background_blur")
        val RENDER_QUALITY = stringPreferencesKey("render_quality")
        val PREVIEW_RENDER_MODE = stringPreferencesKey("preview_render_mode")
        val SAVE_ORIGINAL = booleanPreferencesKey("save_original")
        val SAVE_FILTERED = booleanPreferencesKey("save_filtered")
        val SAVE_FRAMED = booleanPreferencesKey("save_framed")
        val JPEG_QUALITY = intPreferencesKey("jpeg_quality")
        val GUIDE = booleanPreferencesKey("guide_seen")
        val FLUID_CLOUD_PROMPT_SEEN = booleanPreferencesKey("fluid_cloud_prompt_seen")
        val SIGN = booleanPreferencesKey("signature_enabled")
        val SIGN_TEXT = stringPreferencesKey("signature_text")
        val MONO = booleanPreferencesKey("watermark_mono")
        val DATE_WATERMARK = booleanPreferencesKey("date_watermark")
        val SAVED_FILTER_GRADES_JSON = stringPreferencesKey("saved_filter_grades_json")
        val SEEDED_WALL_KEYS = stringSetPreferencesKey("seeded_wall_keys")
        // 一次性默认值迁移标记（2026-12-28 性能修复）：旧默认值双存/16MP/8秒显影，迁移后用户在设置页改回不会再被覆盖
        val SAVE_FILTERED_MIGRATED_V2 = booleanPreferencesKey("save_filtered_migrated_v2")
        val RENDER_QUALITY_MIGRATED_V2 = booleanPreferencesKey("render_quality_migrated_v2")
        val DEVELOPING_MIGRATED_V2 = booleanPreferencesKey("developing_migrated_v2")
    }

    override val preferences: Flow<FlowCamPreferences> = dataStore.data
        .catch { cause ->
            if (cause is IOException) {
                Log.w(DATASTORE_TAG, "Failed to read DataStore preferences; emitting defaults", cause)
                emit(emptyPreferences())
            } else {
                throw cause
            }
        }
        .map { prefs -> mapPreferences(prefs) }

    private suspend fun editSafely(transform: (MutablePreferences) -> Unit) {
        try {
            dataStore.edit(transform)
        } catch (e: IOException) {
            Log.w(DATASTORE_TAG, "Failed to persist preference change", e)
        }
    }

    override suspend fun updateAspectRatio(aspectRatio: AspectRatio) {
        editSafely { it[Keys.DEFAULT_ASPECT_RATIO] = aspectRatio.name }
    }

    override suspend fun updateDefaultFilter(filterId: String) {
        editSafely { it[Keys.DEFAULT_FILTER_ID] = filterId }
    }

    override suspend fun updateFilmStyle(filmStyleId: String) {
        editSafely { it[Keys.FILM_STYLE_ID] = filmStyleId }
    }

    override suspend fun updateDevelopingDuration(duration: DevelopingDuration) {
        editSafely {
            it[Keys.DEVELOPING_SECONDS] = duration.seconds
            it[Keys.DEVELOPING_MIGRATED_V2] = true
        }
    }

    override suspend fun updateAnimationsEnabled(enabled: Boolean) {
        editSafely { it[Keys.ANIMATIONS_ENABLED] = enabled }
    }

    override suspend fun updateAnimationSpeed(speed: Float) {
        editSafely { it[Keys.ANIMATION_SPEED] = speed.coerceIn(0.5f, 2.0f) }
    }

    override suspend fun updateHapticsEnabled(enabled: Boolean) {
        editSafely { it[Keys.HAPTICS_ENABLED] = enabled }
    }

    override suspend fun updateShutterSoundEnabled(enabled: Boolean) {
        editSafely { it[Keys.SHUTTER_SOUND_ENABLED] = enabled }
    }

    override suspend fun updateBackgroundBlurIntensity(intensity: Float) {
        editSafely { it[Keys.BACKGROUND_BLUR] = intensity.coerceIn(0f, 1f) }
    }

    override suspend fun updateRenderQualityTier(tier: RenderQualityTier) {
        editSafely {
            it[Keys.RENDER_QUALITY] = tier.name
            it[Keys.RENDER_QUALITY_MIGRATED_V2] = true
        }
    }

    override suspend fun updatePreviewRenderMode(mode: PreviewRenderMode) {
        editSafely { it[Keys.PREVIEW_RENDER_MODE] = mode.name }
    }

    override suspend fun updateSaveOriginal(enabled: Boolean) {
        editSafely { it[Keys.SAVE_ORIGINAL] = enabled }
    }

    override suspend fun updateSaveFiltered(enabled: Boolean) {
        editSafely {
            it[Keys.SAVE_FILTERED] = enabled
            it[Keys.SAVE_FILTERED_MIGRATED_V2] = true
        }
    }

    override suspend fun updateSaveFramed(enabled: Boolean) {
        editSafely { it[Keys.SAVE_FRAMED] = enabled }
    }

    override suspend fun updateSaveOptions(
        saveOriginal: Boolean,
        saveFiltered: Boolean,
        saveFramed: Boolean
    ) {
        editSafely {
            it[Keys.SAVE_ORIGINAL] = saveOriginal
            it[Keys.SAVE_FILTERED] = saveFiltered
            it[Keys.SAVE_FRAMED] = saveFramed
            it[Keys.SAVE_FILTERED_MIGRATED_V2] = true
        }
    }

    override suspend fun updateJpegQuality(quality: Int) {
        editSafely { it[Keys.JPEG_QUALITY] = quality.coerceIn(70, 100) }
    }

    override suspend fun setGuideSeen(seen: Boolean) = editSafely { it[Keys.GUIDE] = seen }

    override suspend fun setFluidCloudPromptSeen(seen: Boolean) = editSafely { it[Keys.FLUID_CLOUD_PROMPT_SEEN] = seen }

    override suspend fun watermark(enabled: Boolean?, text: String?, mono: Boolean?) = editSafely { prefs ->
        enabled?.let { prefs[Keys.SIGN] = it }
        text?.let { prefs[Keys.SIGN_TEXT] = it.trim().take(14) }
        mono?.let { prefs[Keys.MONO] = it }
    }

    override suspend fun updateDateWatermark(enabled: Boolean) {
        editSafely { it[Keys.DATE_WATERMARK] = enabled }
    }

    override suspend fun updateSavedFilterGradesJson(json: String) {
        editSafely { it[Keys.SAVED_FILTER_GRADES_JSON] = json }
    }

    override suspend fun markWallSeeded(wallKey: String) {
        editSafely { prefs ->
            val current = prefs[Keys.SEEDED_WALL_KEYS] ?: emptySet()
            prefs[Keys.SEEDED_WALL_KEYS] = current + wallKey
        }
    }

    override suspend fun resetToDefaults() {
        editSafely { prefs ->
            val preservedSeeded = prefs[Keys.SEEDED_WALL_KEYS]
            val seen = prefs[Keys.GUIDE] ?: false
            val fluidSeen = prefs[Keys.FLUID_CLOUD_PROMPT_SEEN] ?: false
            prefs.clear()
            prefs[Keys.GUIDE] = seen
            prefs[Keys.FLUID_CLOUD_PROMPT_SEEN] = fluidSeen
            if (preservedSeeded != null) {
                prefs[Keys.SEEDED_WALL_KEYS] = preservedSeeded
            }
        }
    }

    companion object {
        /** 纯函数映射（含一次性 v2 默认值迁移逻辑），供单元测试直接验证 */
        fun mapPreferences(prefs: Preferences): FlowCamPreferences {
            val default = FlowCamPreferences()
            return FlowCamPreferences(
                defaultAspectRatio = prefs[Keys.DEFAULT_ASPECT_RATIO]?.let { name ->
                    AspectRatio.entries.firstOrNull { it.name == name }
                } ?: default.defaultAspectRatio,
                defaultFilterId = prefs[Keys.DEFAULT_FILTER_ID] ?: default.defaultFilterId,
                instantFilmStyleId = prefs[Keys.FILM_STYLE_ID] ?: default.instantFilmStyleId,
                developingDuration = prefs[Keys.DEVELOPING_SECONDS]?.let { sec ->
                    DevelopingDuration.entries.firstOrNull { it.seconds == sec }
                }?.let { stored ->
                    // 迁移：未迁移且仍为旧默认 8 秒时按新默认 3 秒生效
                    if (prefs[Keys.DEVELOPING_MIGRATED_V2] != true && stored == DevelopingDuration.STANDARD_8S) {
                        DevelopingDuration.FAST_3S
                    } else stored
                } ?: default.developingDuration,
                animationSpeed = prefs[Keys.ANIMATION_SPEED] ?: default.animationSpeed,
                animationsEnabled = prefs[Keys.ANIMATIONS_ENABLED] ?: default.animationsEnabled,
                hapticsEnabled = prefs[Keys.HAPTICS_ENABLED] ?: default.hapticsEnabled,
                shutterSoundEnabled = prefs[Keys.SHUTTER_SOUND_ENABLED] ?: default.shutterSoundEnabled,
                backgroundBlurIntensity = prefs[Keys.BACKGROUND_BLUR] ?: default.backgroundBlurIntensity,
                renderQualityTier = prefs[Keys.RENDER_QUALITY]?.let { name ->
                    RenderQualityTier.entries.firstOrNull { it.name == name }
                }?.let { stored ->
                    // 迁移：未迁移且仍为旧默认 HIGH(16MP) 时按新默认 MEDIUM(12MP) 生效
                    if (prefs[Keys.RENDER_QUALITY_MIGRATED_V2] != true && stored == RenderQualityTier.HIGH) {
                        RenderQualityTier.MEDIUM
                    } else stored
                } ?: default.renderQualityTier,
                previewRenderMode = prefs[Keys.PREVIEW_RENDER_MODE]?.let { name ->
                    PreviewRenderMode.entries.firstOrNull { it.name == name }
                } ?: default.previewRenderMode,
                saveOriginalPhoto = prefs[Keys.SAVE_ORIGINAL] ?: default.saveOriginalPhoto,
                // 迁移：未迁移时强制只存相框图（旧默认双存导致系统相册两张），设置页重新开启后不再覆盖
                saveFilteredPhoto = if (prefs[Keys.SAVE_FILTERED_MIGRATED_V2] == true) {
                    prefs[Keys.SAVE_FILTERED] ?: default.saveFilteredPhoto
                } else prefs[Keys.SAVE_FILTERED] == true && prefs[Keys.SAVE_FRAMED] == false &&
                    prefs[Keys.SAVE_ORIGINAL] != true,
                saveFramedInstantPhoto = prefs[Keys.SAVE_FRAMED] ?: default.saveFramedInstantPhoto,
                jpegQuality = prefs[Keys.JPEG_QUALITY] ?: default.jpegQuality,
                guideSeen = prefs[Keys.GUIDE] ?: false,
                fluidCloudPromptSeen = prefs[Keys.FLUID_CLOUD_PROMPT_SEEN] ?: false,
                signatureEnabled = prefs[Keys.SIGN] ?: false,
                signatureText = prefs[Keys.SIGN_TEXT].orEmpty(),
                monoWatermark = prefs[Keys.MONO] ?: false,
                dateWatermarkEnabled = prefs[Keys.DATE_WATERMARK] ?: default.dateWatermarkEnabled,
                savedFilterGradesJson = prefs[Keys.SAVED_FILTER_GRADES_JSON] ?: default.savedFilterGradesJson,
                seededWallKeys = prefs[Keys.SEEDED_WALL_KEYS] ?: default.seededWallKeys
            )
        }
    }
}

/** 迁移与标志位一起原子写入，后续手动恢复旧值也不会再被默认值覆盖。 */
private object Fix2Defaults : androidx.datastore.core.DataMigration<Preferences> {
    private val keys = DataStoreUserPreferencesRepository.Keys

    override suspend fun shouldMigrate(currentData: Preferences) =
        currentData[keys.SAVE_FILTERED_MIGRATED_V2] != true ||
            currentData[keys.RENDER_QUALITY_MIGRATED_V2] != true ||
            currentData[keys.DEVELOPING_MIGRATED_V2] != true

    override suspend fun migrate(currentData: Preferences): Preferences {
        val mapped = DataStoreUserPreferencesRepository.mapPreferences(currentData)
        return currentData.toMutablePreferences().apply {
            this[keys.SAVE_FILTERED] = mapped.saveFilteredPhoto
            this[keys.RENDER_QUALITY] = mapped.renderQualityTier.name
            this[keys.DEVELOPING_SECONDS] = mapped.developingDuration.seconds
            this[keys.SAVE_FILTERED_MIGRATED_V2] = true
            this[keys.RENDER_QUALITY_MIGRATED_V2] = true
            this[keys.DEVELOPING_MIGRATED_V2] = true
        }
    }

    override suspend fun cleanUp() = Unit // 原地迁移，没有外部文件需要清理
}
