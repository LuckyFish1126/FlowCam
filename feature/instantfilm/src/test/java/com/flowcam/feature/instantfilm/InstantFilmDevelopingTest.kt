package com.flowcam.feature.instantfilm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InstantFilmDevelopingTest {

    @Test
    fun thirtySecondsOfFramesEmitOnlyTenFsmProgressEvents() {
        val progress = mutableListOf<Float>()
        val reporter = FilmProgressReporter(0f) { progress += it }
        for (frame in 0..1800) reporter.update(frame / 1800f)
        assertEquals((1..10).map { it / 10f }, progress)
    }

    @Test
    fun resumedStageAndSpringOvershootDoNotReplayProgress() {
        val progress = mutableListOf<Float>()
        val reporter = FilmProgressReporter(.8f) { progress += it }
        listOf(.79f, .85f, .92f, .91f, 1.04f, .98f, 1f).forEach(reporter::update)
        assertEquals(listOf(.9f, 1f), progress)
    }

    @Test
    fun eightOriginalPaperStylesAreUnique() {
        assertEquals(8, InstantFilmCatalog.styles.size)
        assertEquals(8, InstantFilmCatalog.styles.map { it.id }.distinct().size)
    }

    @Test
    fun chemicalDevelopingTransitionsFromMilkyToIdentity() {
        val m0 = ChemicalDevelopingCurve.computeColorMatrix(0f)
        val m50 = ChemicalDevelopingCurve.computeColorMatrix(0.5f)
        val m100 = ChemicalDevelopingCurve.computeColorMatrix(1f)

        // 0% 时存在显著乳白抬升偏移
        assertTrue(m0[4] > 150f)
        assertTrue(m50[4] < m0[4] && m50[4] > m100[4])

        // 100% 时回到严格单位矩阵
        assertEquals(1f, m100[0], 1e-4f)
        assertEquals(0f, m100[1], 1e-4f)
        assertEquals(0f, m100[4], 1e-3f)
        assertEquals(1f, m100[6], 1e-4f)
        assertEquals(1f, m100[12], 1e-4f)
        assertEquals(1f, m100[18], 1e-4f)

        // 乳白药膜从高遮罩平滑消散至 0
        assertTrue(ChemicalDevelopingCurve.computeEmulsionVeilAlpha(0f) > 0.7f)
        assertEquals(0f, ChemicalDevelopingCurve.computeEmulsionVeilAlpha(1f), 1e-5f)
    }
}
