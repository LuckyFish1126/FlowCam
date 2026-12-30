package com.flowcam.core.graphics.model

import com.flowcam.core.common.RenderQualityTier

/**
 * 实时图像处理与二维调色参数模型。
 * 预览 GLSL 300 es、离屏 EGL 导出与 CPU 非线性降级共用同一套字段定义。
 */
data class ColorGradingParams(
    /** 色温 (-1.0 冷色 .. 1.0 暖色) */
    val temperature: Float = 0f,
    /** 饱和度 (-1.0 黑白 .. 1.0 高饱和) */
    val saturation: Float = 0f,
    /** 滤镜强度 (0.0 .. 1.0) */
    val intensity: Float = 0.85f,
    /** 色调偏移 (-1.0 绿 .. 1.0 品红) */
    val tint: Float = 0f,
    /** S 曲线对比度 (-1.0 .. 1.0) */
    val contrast: Float = 0f,
    /** 高光柔化压缩 (0.0 .. 1.0) */
    val highlightCompression: Float = 0f,
    /** 阴影层次提升 (0.0 .. 1.0) */
    val shadowLift: Float = 0f,
    /** 胶片颗粒强度 (0.0 .. 1.0) */
    val grain: Float = 0f,
    /** 光学暗角强度 (0.0 .. 1.0) */
    val vignette: Float = 0f,
    /** 褪色黑位抬升 (0.0 .. 1.0) */
    val fade: Float = 0f,
    /** 曝光微调 (-1.0 .. 1.0 EV) */
    val exposure: Float = 0f,
    /** 黑位压暗/抬升 (-1.0 .. 1.0) */
    val blacks: Float = 0f,
    /** 高光泛光/光晕扩散 (0.0 .. 1.0) */
    val bloom: Float = 0f,
    /** 光学柔光扩散 (0.0 .. 1.0) */
    val softFocus: Float = 0f,
    /** 暗部分离色调 RGB 偏移 (-0.35 .. 0.35) */
    val splitShadowR: Float = 0f,
    val splitShadowG: Float = 0f,
    val splitShadowB: Float = 0f,
    /** 亮部分离色调 RGB 偏移 (-0.35 .. 0.35) */
    val splitHighlightR: Float = 0f,
    val splitHighlightG: Float = 0f,
    val splitHighlightB: Float = 0f,
    /** 可选 3D LUT 混合强度 (0.0 .. 1.0) */
    val lutStrength: Float = 0f,
    /** 可选自定义 .cube LUT 资源标识 */
    val lutId: String? = null
) {
    fun clamped(): ColorGradingParams = copy(
        temperature = temperature.coerceIn(-1f, 1f),
        saturation = saturation.coerceIn(-1f, 1f),
        intensity = intensity.coerceIn(0f, 1f),
        tint = tint.coerceIn(-1f, 1f),
        contrast = contrast.coerceIn(-1f, 1f),
        highlightCompression = highlightCompression.coerceIn(0f, 1f),
        shadowLift = shadowLift.coerceIn(0f, 1f),
        grain = grain.coerceIn(0f, 1f),
        vignette = vignette.coerceIn(0f, 1f),
        fade = fade.coerceIn(0f, 1f),
        exposure = exposure.coerceIn(-1f, 1f),
        blacks = blacks.coerceIn(-1f, 1f),
        bloom = bloom.coerceIn(0f, 1f),
        softFocus = softFocus.coerceIn(0f, 1f),
        splitShadowR = splitShadowR.coerceIn(-0.35f, 0.35f),
        splitShadowG = splitShadowG.coerceIn(-0.35f, 0.35f),
        splitShadowB = splitShadowB.coerceIn(-0.35f, 0.35f),
        splitHighlightR = splitHighlightR.coerceIn(-0.35f, 0.35f),
        splitHighlightG = splitHighlightG.coerceIn(-0.35f, 0.35f),
        splitHighlightB = splitHighlightB.coerceIn(-0.35f, 0.35f),
        lutStrength = lutStrength.coerceIn(0f, 1f)
    )

    fun isIdentity(): Boolean {
        if (intensity <= 0.0001f) return true
        return temperature == 0f &&
            saturation == 0f &&
            tint == 0f &&
            contrast == 0f &&
            highlightCompression == 0f &&
            shadowLift == 0f &&
            grain == 0f &&
            vignette == 0f &&
            fade == 0f &&
            exposure == 0f &&
            blacks == 0f &&
            bloom == 0f &&
            softFocus == 0f &&
            splitShadowR == 0f &&
            splitShadowG == 0f &&
            splitShadowB == 0f &&
            splitHighlightR == 0f &&
            splitHighlightG == 0f &&
            splitHighlightB == 0f &&
            (lutId == null || lutStrength <= 0.0001f)
    }
}

data class FilterPreset(
    val id: String,
    val code: String,
    val displayNameZh: String,
    val displayNameEn: String,
    val defaultParams: ColorGradingParams,
    val accentHex: Long
)

/**
 * 三级渲染质量档位对应的 GPU/导出预算规格。
 */
data class RenderQualitySpec(
    val tier: RenderQualityTier,
    val maxExportPixels: Long,
    val backgroundFboSide: Int,
    val bloomTapCount: Int,
    val grainMultiplier: Float,
    val fullNonlinearCurves: Boolean,
    val enableGlassRefraction: Boolean
) {
    companion object {
        fun forTier(tier: RenderQualityTier): RenderQualitySpec = when (tier) {
            RenderQualityTier.LOW -> RenderQualitySpec(
                tier = tier,
                maxExportPixels = 8_000_000L,
                backgroundFboSide = 48,
                bloomTapCount = 0,
                grainMultiplier = 0.45f,
                fullNonlinearCurves = false,
                enableGlassRefraction = false
            )
            RenderQualityTier.MEDIUM -> RenderQualitySpec(
                tier = tier,
                maxExportPixels = 12_000_000L,
                backgroundFboSide = 80,
                bloomTapCount = 4,
                grainMultiplier = 0.85f,
                fullNonlinearCurves = true,
                enableGlassRefraction = false
            )
            RenderQualityTier.HIGH -> RenderQualitySpec(
                tier = tier,
                maxExportPixels = 16_000_000L,
                backgroundFboSide = 128,
                bloomTapCount = 8,
                grainMultiplier = 1.0f,
                fullNonlinearCurves = true,
                enableGlassRefraction = true
            )
        }
    }
}

/**
 * 图像处理管线接口契约（由 GPU SurfaceProcessor 与兼容降级管线实现）。
 */
interface ImageProcessingPipeline {
    val activePresetId: String
    fun updatePreset(preset: FilterPreset)
    fun updateGradingParams(params: ColorGradingParams)
    fun updateQualityTier(tier: RenderQualityTier) {}
    fun updateBackgroundBlur(intensity: Float) {}
}
