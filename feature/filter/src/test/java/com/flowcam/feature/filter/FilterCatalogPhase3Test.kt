package com.flowcam.feature.filter

import com.flowcam.core.graphics.CpuFilmProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FilterCatalogPhase3Test {

    @Test
    fun catalogHasTwelveUniquePresetsAndNeutralOriginal() {
        val presets = FilterCatalogRepository.presets
        assertEquals(12, presets.size)
        assertEquals(12, presets.map { it.id }.distinct().size)

        val original = FilterCatalogRepository.findById("original")
        assertTrue(original.defaultParams.isIdentity())
    }

    @Test
    fun monoPresetOutputsNeutralGrayscaleChannels() {
        val mono = FilterCatalogRepository.findById("mono")
        val out = CpuFilmProcessor.gradePixel(0.82f, 0.41f, 0.19f, mono.defaultParams, 0.5f, 0.5f)
        assertEquals(out[0], out[1], 1e-3f)
        assertEquals(out[1], out[2], 1e-3f)
    }

    @Test
    fun instantPresetPreservesGentleWarmthHighlightRollOffAndLiftedShadows() {
        val instant = FilterCatalogRepository.findById("instant").defaultParams
        val midGray = CpuFilmProcessor.gradePixel(0.5f, 0.5f, 0.5f, instant, 0.5f, 0.5f)
        assertTrue("Instant mid-gray should be gently warm, not overly yellow", midGray[0] > midGray[2] && (midGray[0] - midGray[2]) < 0.14f)

        val darkShadow = CpuFilmProcessor.gradePixel(0.05f, 0.05f, 0.05f, instant, 0.5f, 0.5f)
        assertTrue("Instant shadows should have subtle matte lift", darkShadow[0] > 0.08f && darkShadow[0] < 0.25f)

        val brightSky = CpuFilmProcessor.gradePixel(0.75f, 0.85f, 0.96f, instant, 0.5f, 0.5f)
        assertTrue("Instant sky should retain blue separation without banding/yellow cast", brightSky[2] > brightSky[0])
    }

    @Test
    fun allTwelvePresetsProduceDistinctColorSignatures() {
        val signatures = FilterCatalogRepository.presets.map { preset ->
            val a = CpuFilmProcessor.gradePixel(0.78f, 0.52f, 0.36f, preset.defaultParams, 0.5f, 0.5f)
            val b = CpuFilmProcessor.gradePixel(0.24f, 0.58f, 0.72f, preset.defaultParams, 0.5f, 0.5f)
            preset.id to floatArrayOf(a[0], a[1], a[2], b[0], b[1], b[2])
        }
        for (i in signatures.indices) {
            for (j in i + 1 until signatures.size) {
                val (idA, sigA) = signatures[i]
                val (idB, sigB) = signatures[j]
                val diff = sigA.indices.sumOf { k -> abs(sigA[k] - sigB[k]).toDouble() }
                assertTrue("Presets $idA and $idB are too similar (diff=$diff)", diff > 0.03)
            }
        }
    }
}
