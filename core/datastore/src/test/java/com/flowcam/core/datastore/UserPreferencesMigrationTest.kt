package com.flowcam.core.datastore

import androidx.datastore.preferences.core.preferencesOf
import com.flowcam.core.common.DevelopingDuration
import com.flowcam.core.common.RenderQualityTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserPreferencesMigrationTest {

    @Test
    fun legacyV1DefaultsMigrateOnceToFix2Defaults() {
        val legacyPrefs = preferencesOf(
            DataStoreUserPreferencesRepository.Keys.SAVE_FILTERED to true,
            DataStoreUserPreferencesRepository.Keys.RENDER_QUALITY to RenderQualityTier.HIGH.name,
            DataStoreUserPreferencesRepository.Keys.DEVELOPING_SECONDS to DevelopingDuration.STANDARD_8S.seconds
        )
        val mapped = DataStoreUserPreferencesRepository.mapPreferences(legacyPrefs)
        assertFalse(mapped.saveFilteredPhoto)
        assertEquals(RenderQualityTier.MEDIUM, mapped.renderQualityTier)
        assertEquals(DevelopingDuration.FAST_3S, mapped.developingDuration)
    }

    @Test
    fun explicitUserSelectionsAfterMigrationAreNeverOverwritten() {
        val migratedPrefs = preferencesOf(
            DataStoreUserPreferencesRepository.Keys.SAVE_FILTERED to true,
            DataStoreUserPreferencesRepository.Keys.SAVE_FILTERED_MIGRATED_V2 to true,
            DataStoreUserPreferencesRepository.Keys.RENDER_QUALITY to RenderQualityTier.HIGH.name,
            DataStoreUserPreferencesRepository.Keys.RENDER_QUALITY_MIGRATED_V2 to true,
            DataStoreUserPreferencesRepository.Keys.DEVELOPING_SECONDS to DevelopingDuration.STANDARD_8S.seconds,
            DataStoreUserPreferencesRepository.Keys.DEVELOPING_MIGRATED_V2 to true,
            DataStoreUserPreferencesRepository.Keys.SEEDED_WALL_KEYS to setOf("DESK_SCATTER")
        )
        val mapped = DataStoreUserPreferencesRepository.mapPreferences(migratedPrefs)
        assertTrue(mapped.saveFilteredPhoto)
        assertEquals(RenderQualityTier.HIGH, mapped.renderQualityTier)
        assertEquals(DevelopingDuration.STANDARD_8S, mapped.developingDuration)
        assertTrue(mapped.seededWallKeys.contains("DESK_SCATTER"))
    }

    @Test fun guideAndSignatureSurviveMapping() {
        val mapped = DataStoreUserPreferencesRepository.mapPreferences(preferencesOf(
            DataStoreUserPreferencesRepository.Keys.GUIDE to true,
            DataStoreUserPreferencesRepository.Keys.SIGN to true,
            DataStoreUserPreferencesRepository.Keys.SIGN_TEXT to "流影",
            DataStoreUserPreferencesRepository.Keys.MONO to true
        ))
        assertTrue(mapped.guideSeen && mapped.signatureEnabled && mapped.monoWatermark)
        assertEquals("流影", mapped.signatureText)
    }

    @Test fun upgradeKeepsOnlyEnabledOutput() {
        val mapped = DataStoreUserPreferencesRepository.mapPreferences(preferencesOf(
            DataStoreUserPreferencesRepository.Keys.SAVE_FILTERED to true,
            DataStoreUserPreferencesRepository.Keys.SAVE_FRAMED to false
        ))
        assertTrue(mapped.saveFilteredPhoto)
        assertFalse(mapped.saveFramedInstantPhoto)
    }

    @Test fun fluidCloudPromptSeenDefaultsFalseAndMapsTrue() {
        val defaultMapped = DataStoreUserPreferencesRepository.mapPreferences(preferencesOf())
        assertFalse(defaultMapped.fluidCloudPromptSeen)

        val seenMapped = DataStoreUserPreferencesRepository.mapPreferences(preferencesOf(
            DataStoreUserPreferencesRepository.Keys.FLUID_CLOUD_PROMPT_SEEN to true
        ))
        assertTrue(seenMapped.fluidCloudPromptSeen)
    }
}
