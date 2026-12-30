package com.flowcam.core.graphics

import com.flowcam.core.common.RenderQualityTier
import com.flowcam.core.graphics.model.ColorGradingParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FilmPipelinePhase3Test {

    @Test
    fun zeroIntensityRestoresExactOriginalPixel() {
        val aggressive = ColorGradingParams(
            temperature = 0.8f,
            saturation = -0.9f,
            intensity = 0f,
            contrast = 0.7f,
            grain = 0.8f,
            vignette = 0.9f,
            fade = 0.5f,
            splitShadowB = 0.2f
        )
        val out = CpuFilmProcessor.gradePixel(0.42f, 0.67f, 0.29f, aggressive, 0.1f, 0.9f)
        assertEquals(0.42f, out[0], 1e-5f)
        assertEquals(0.67f, out[1], 1e-5f)
        assertEquals(0.29f, out[2], 1e-5f)
    }

    @Test
    fun neutralParamsPreserveOriginalColorsAcrossTones() {
        val neutral = ColorGradingParams(intensity = 1f)
        assertTrue(neutral.isIdentity())
        for (sample in listOf(floatArrayOf(0.1f, 0.2f, 0.3f), floatArrayOf(0.8f, 0.5f, 0.2f), floatArrayOf(0.95f, 0.95f, 0.95f))) {
            val out = CpuFilmProcessor.gradePixel(sample[0], sample[1], sample[2], neutral)
            assertEquals(sample[0], out[0], 1e-5f)
            assertEquals(sample[1], out[1], 1e-5f)
            assertEquals(sample[2], out[2], 1e-5f)
        }
    }

    @Test
    fun highlightCompressionProtectsBrightHighlightsAndShadowLiftRaisesDarks() {
        val params = ColorGradingParams(
            intensity = 1f,
            highlightCompression = 0.4f,
            shadowLift = 0.3f
        )
        val bright = CpuFilmProcessor.gradePixel(0.95f, 0.95f, 0.95f, params)
        assertTrue("Expected bright highlight rolled off gently", bright[0] < 0.95f && bright[0] > 0.72f)

        val dark = CpuFilmProcessor.gradePixel(0.08f, 0.08f, 0.08f, params)
        assertTrue("Expected shadow lifted cleanly", dark[0] > 0.11f && dark[0] < 0.35f)
    }

    @Test
    fun vignetteIsSymmetricAroundCenterAndDarkensCornersOnly() {
        val vig = ColorGradingParams(intensity = 1f, vignette = 0.6f)
        val center = CpuFilmProcessor.gradePixel(0.6f, 0.6f, 0.6f, vig, 0.5f, 0.5f, 1f)
        val tl = CpuFilmProcessor.gradePixel(0.6f, 0.6f, 0.6f, vig, 0.02f, 0.02f, 1f)
        val br = CpuFilmProcessor.gradePixel(0.6f, 0.6f, 0.6f, vig, 0.98f, 0.98f, 1f)
        assertEquals(0.6f, center[0], 1e-4f)
        assertTrue("Corner should be darker than center", tl[0] < center[0] - 0.06f)
        assertEquals("Opposite corners must have identical vignette", tl[0], br[0], 1e-4f)
    }

    @Test
    fun gradingSerializerRoundTripsAllFieldsAndMap() {
        val instantCustom = ColorGradingParams(
            temperature = 0.25f,
            saturation = -0.12f,
            intensity = 0.92f,
            tint = 0.04f,
            contrast = 0.18f,
            highlightCompression = 0.28f,
            shadowLift = 0.22f,
            grain = 0.22f,
            vignette = 0.20f,
            fade = 0.19f,
            exposure = 0.08f,
            blacks = 0.04f,
            bloom = 0.16f,
            softFocus = 0.08f,
            splitShadowG = 0.02f,
            splitShadowB = 0.03f,
            splitHighlightR = 0.03f,
            lutStrength = 0.4f,
            lutId = "warm_polaroid.cube"
        )
        val encoded = FilmGradingSerializer.encodeGradeMap(mapOf("instant" to instantCustom))
        assertTrue(encoded.contains("\"schemaVersion\":1"))
        val decoded = FilmGradingSerializer.decodeGradeMap(encoded)
        val restored = decoded.getValue("instant")
        assertEquals(instantCustom.temperature, restored.temperature, 1e-3f)
        assertEquals(instantCustom.saturation, restored.saturation, 1e-3f)
        assertEquals(instantCustom.intensity, restored.intensity, 1e-3f)
        assertEquals(instantCustom.bloom, restored.bloom, 1e-3f)
        assertEquals(instantCustom.splitShadowB, restored.splitShadowB, 1e-3f)
        assertEquals("warm_polaroid.cube", restored.lutId)
    }

    @Test
    fun cubeLutParserParsesValid3dCubeAndSamplesTrilinearly() {
        val cubeText = """
            # Test 2x2x2 warm shift LUT
            TITLE "Warm Shift"
            LUT_3D_SIZE 2
            DOMAIN_MIN 0.0 0.0 0.0
            DOMAIN_MAX 1.0 1.0 1.0
            0.05 0.00 0.00
            1.00 0.00 0.00
            0.05 1.00 0.00
            1.00 1.00 0.00
            0.05 0.00 0.95
            1.00 0.00 0.95
            0.05 1.00 0.95
            1.00 1.00 0.95
        """.trimIndent()

        val parsed = CubeLutParser.parse(cubeText).getOrThrow()
        assertEquals("Warm Shift", parsed.title)
        assertEquals(2, parsed.size)
        val out = FloatArray(3)
        parsed.sampleTrilinear(0.5f, 0.5f, 0.5f, out)
        assertEquals(0.525f, out[0], 1e-3f)
        assertEquals(0.500f, out[1], 1e-3f)
        assertEquals(0.475f, out[2], 1e-3f)
    }

    @Test
    fun exportBudgetRespectsTierHeapAndMaxTextureLimits() {
        val low = EglOffscreenFilmRenderer.computeSafeExportSize(
            srcWidth = 6000, srcHeight = 4500, tier = RenderQualityTier.LOW,
            maxHeapBytes = 512L * 1024 * 1024, maxTextureSize = 8192
        )
        val high = EglOffscreenFilmRenderer.computeSafeExportSize(
            srcWidth = 6000, srcHeight = 4500, tier = RenderQualityTier.HIGH,
            maxHeapBytes = 512L * 1024 * 1024, maxTextureSize = 8192
        )
        assertTrue(low.targetWidth.toLong() * low.targetHeight <= 8_050_000L)
        assertTrue(high.targetWidth.toLong() * high.targetHeight <= 16_050_000L)
        assertTrue(high.targetWidth >= low.targetWidth)

        val cappedTex = EglOffscreenFilmRenderer.computeSafeExportSize(
            srcWidth = 6000, srcHeight = 4000, tier = RenderQualityTier.HIGH,
            maxHeapBytes = 1024L * 1024 * 1024, maxTextureSize = 4096
        )
        assertTrue(cappedTex.targetWidth <= 4096 && cappedTex.targetHeight <= 4096)
    }

    @Test
    fun highBudgetScalesWithSmallAndLargeHeaps() {
        for (heap in listOf(32L, 96L, 256L, 1024L).map { it * 1024 * 1024 }) {
            val b = EglOffscreenFilmRenderer.computeSafeExportSize(8000, 6000, RenderQualityTier.HIGH, heap, 8192)
            val pixels = b.targetWidth.toLong() * b.targetHeight
            val cap = minOf(heap / 60, 3_500_000L)
            assertTrue(pixels in (cap * 99 / 100)..cap)
            assertTrue(pixels * 20 <= 70_000_000)
        }
    }

    @Test
    fun glslShaderSourcesContainRequiredEssl300HeadersAndFunctions() {
        assertTrue(FilmShaderSource.FULLSCREEN_VERTEX_SHADER.startsWith("#version 300 es"))
        assertTrue(FilmShaderSource.LIVE_OES_FRAGMENT_SHADER.contains("samplerExternalOES"))
        assertTrue(FilmShaderSource.OFFLINE_2D_FRAGMENT_SHADER.contains("sampler2D uTexture"))
        assertTrue(FilmShaderSource.OFFLINE_2D_FRAGMENT_SHADER.contains("sampler3D uLutTexture"))
        assertFalse(FilmShaderSource.OFFLINE_2D_FRAGMENT_SHADER.contains("samplerExternalOES"))
        assertTrue(FilmShaderSource.SEPARABLE_BLUR_FRAGMENT_SHADER.contains("uDirection"))
    }
}
