package com.flowcam.feature.filter

import com.flowcam.core.graphics.model.ColorGradingParams
import com.flowcam.core.graphics.model.FilterPreset

/**
 * FlowCam 第三阶段 12 套原创非线性胶片风格预设目录（对应 AGENTS.md §10 与交接任务二/三）。
 * 所有参数均直接驱动共享 GLSL 300 es 着色器与 CPU 降级管线：
 * - 01 原片保持 100% 中性恒等；
 * - 12 拍立得针对肤色、天空层次、高光肩部柔化、哑光暗部与细腻颗粒进行专项标定。
 */
object FilterCatalogRepository {

    val presets: List<FilterPreset> = listOf(
        FilterPreset(
            id = "original",
            code = "01",
            displayNameZh = "原片",
            displayNameEn = "Original",
            defaultParams = ColorGradingParams(intensity = 1.0f),
            accentHex = 0xFFE6E8EE
        ),
        FilterPreset(
            id = "vivid",
            code = "02",
            displayNameZh = "鲜明",
            displayNameEn = "Vivid",
            defaultParams = ColorGradingParams(
                temperature = 0.06f,
                saturation = 0.32f,
                contrast = 0.22f,
                highlightCompression = 0.14f,
                exposure = 0.06f,
                blacks = -0.08f
            ),
            accentHex = 0xFFFF9F43
        ),
        FilterPreset(
            id = "film",
            code = "03",
            displayNameZh = "胶片",
            displayNameEn = "Film",
            defaultParams = ColorGradingParams(
                temperature = 0.14f,
                tint = -0.04f,
                saturation = -0.06f,
                contrast = 0.16f,
                highlightCompression = 0.18f,
                shadowLift = 0.16f,
                grain = 0.28f,
                vignette = 0.22f,
                fade = 0.14f,
                bloom = 0.10f,
                splitShadowB = 0.03f,
                splitHighlightR = 0.03f,
                splitHighlightG = 0.02f
            ),
            accentHex = 0xFFD8B074
        ),
        FilterPreset(
            id = "mono",
            code = "04",
            displayNameZh = "黑白",
            displayNameEn = "Mono",
            defaultParams = ColorGradingParams(
                saturation = -1.0f,
                intensity = 1.0f,
                contrast = 0.34f,
                highlightCompression = 0.15f,
                shadowLift = 0.10f,
                blacks = -0.12f,
                grain = 0.34f,
                vignette = 0.26f
            ),
            accentHex = 0xFFB8BDC7
        ),
        FilterPreset(
            id = "warm",
            code = "05",
            displayNameZh = "暖调",
            displayNameEn = "Warm",
            defaultParams = ColorGradingParams(
                temperature = 0.34f,
                tint = 0.04f,
                saturation = 0.10f,
                highlightCompression = 0.18f,
                shadowLift = 0.10f,
                bloom = 0.14f,
                splitHighlightR = 0.04f,
                splitHighlightG = 0.02f
            ),
            accentHex = 0xFFF5A623
        ),
        FilterPreset(
            id = "cool",
            code = "06",
            displayNameZh = "冷调",
            displayNameEn = "Cool",
            defaultParams = ColorGradingParams(
                temperature = -0.34f,
                tint = -0.06f,
                saturation = -0.05f,
                contrast = 0.14f,
                highlightCompression = 0.12f,
                splitShadowG = 0.01f,
                splitShadowB = 0.05f
            ),
            accentHex = 0xFF6BB9F0
        ),
        FilterPreset(
            id = "japanese",
            code = "07",
            displayNameZh = "日系清透",
            displayNameEn = "Japanese",
            defaultParams = ColorGradingParams(
                temperature = -0.16f,
                tint = -0.08f,
                saturation = -0.18f,
                contrast = -0.12f,
                highlightCompression = 0.26f,
                shadowLift = 0.28f,
                fade = 0.14f,
                exposure = 0.12f,
                bloom = 0.16f,
                softFocus = 0.14f,
                splitShadowG = 0.02f,
                splitShadowB = 0.04f
            ),
            accentHex = 0xFF9CD8D0
        ),
        FilterPreset(
            id = "negative",
            code = "08",
            displayNameZh = "复古负片",
            displayNameEn = "Negative",
            defaultParams = ColorGradingParams(
                temperature = 0.16f,
                tint = -0.14f,
                saturation = -0.12f,
                contrast = 0.12f,
                highlightCompression = 0.20f,
                shadowLift = 0.16f,
                grain = 0.36f,
                vignette = 0.28f,
                fade = 0.24f,
                splitShadowG = 0.045f,
                splitShadowB = 0.015f,
                splitHighlightR = 0.035f,
                splitHighlightG = 0.02f
            ),
            accentHex = 0xFF7CB88E
        ),
        FilterPreset(
            id = "cream",
            code = "09",
            displayNameZh = "奶油柔光",
            displayNameEn = "Cream",
            defaultParams = ColorGradingParams(
                temperature = 0.20f,
                tint = 0.07f,
                saturation = -0.10f,
                contrast = -0.16f,
                highlightCompression = 0.32f,
                shadowLift = 0.22f,
                fade = 0.18f,
                exposure = 0.08f,
                grain = 0.10f,
                bloom = 0.26f,
                softFocus = 0.28f,
                splitHighlightR = 0.03f,
                splitHighlightG = 0.025f
            ),
            accentHex = 0xFFF3DEC0
        ),
        FilterPreset(
            id = "cinema",
            code = "10",
            displayNameZh = "青橙电影",
            displayNameEn = "Cinema",
            defaultParams = ColorGradingParams(
                temperature = 0.12f,
                tint = -0.16f,
                saturation = 0.14f,
                contrast = 0.30f,
                highlightCompression = 0.20f,
                blacks = -0.10f,
                grain = 0.18f,
                vignette = 0.32f,
                bloom = 0.14f,
                splitShadowR = -0.03f,
                splitShadowG = 0.025f,
                splitShadowB = 0.06f,
                splitHighlightR = 0.055f,
                splitHighlightG = 0.02f,
                splitHighlightB = -0.03f
            ),
            accentHex = 0xFF47B5B8
        ),
        FilterPreset(
            id = "sunset",
            code = "11",
            displayNameZh = "黄昏",
            displayNameEn = "Sunset",
            defaultParams = ColorGradingParams(
                temperature = 0.44f,
                tint = 0.16f,
                saturation = 0.20f,
                contrast = 0.16f,
                highlightCompression = 0.22f,
                vignette = 0.22f,
                bloom = 0.24f,
                splitShadowR = 0.03f,
                splitShadowB = 0.035f,
                splitHighlightR = 0.055f,
                splitHighlightG = 0.015f
            ),
            accentHex = 0xFFE87A5D
        ),
        FilterPreset(
            id = "instant",
            code = "12",
            displayNameZh = "拍立得",
            displayNameEn = "Instant",
            defaultParams = ColorGradingParams(
                temperature = 0.11f,
                tint = 0.03f,
                saturation = -0.04f,
                contrast = 0.12f,
                highlightCompression = 0.28f,
                shadowLift = 0.22f,
                blacks = 0.04f,
                grain = 0.22f,
                vignette = 0.20f,
                fade = 0.19f,
                bloom = 0.16f,
                softFocus = 0.08f,
                splitShadowG = 0.018f,
                splitShadowB = 0.024f,
                splitHighlightR = 0.028f,
                splitHighlightG = 0.020f,
                splitHighlightB = -0.008f
            ),
            accentHex = 0xFFF2D29B
        )
    )

    fun findById(id: String): FilterPreset {
        return presets.firstOrNull { it.id == id } ?: presets.first()
    }
}
