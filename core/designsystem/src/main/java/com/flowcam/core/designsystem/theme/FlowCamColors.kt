package com.flowcam.core.designsystem.theme

import androidx.compose.ui.graphics.Color

/**
 * FlowCam 视觉色板：融合暗场光学仪器质感、液态玻璃高光与机械琥珀快门主色。
 */
object FlowCamColors {
    // 暗场机身与背景基底
    val ObsidianCanvas = Color(0xFF0A0B0E)
    val DeepSlateBackdrop = Color(0xFF12141A)
    val ViewfinderChassis = Color(0xFF07080A)
    val CapsuleSurface = Color(0xFF050608)
    val SurfaceElevated = Color(0xFF1A1D25)

    // 机械快门与光学强调色（AGENTS.md 规范主色 #F5A623）
    val ShutterAmber = Color(0xFFF5A623)
    val ShutterAmberDeep = Color(0x99C4780C)
    val ShutterAmberGlow = Color(0x55F5A623)
    val FocusGold = Color(0xFFFFC95C)

    // 液态玻璃层级与高光描边
    val GlassFillLight = Color(0x24FFFFFF)
    val GlassFillDark = Color(0x6612151C)
    val GlassBorderHighlight = Color(0x4DFFFFFF)
    val GlassBorderSubtle = Color(0x22FFFFFF)
    val GlassPressedFill = Color(0x38FFFFFF)

    // 文字与图标层次（确保深色环境 4.5:1+ 对比度）
    val TextPrimary = Color(0xFFF7F8FA)
    val TextSecondary = Color(0xFFB5BAC6)
    val TextMuted = Color(0xFF7D8391)

    // 相纸与状态语义色
    val FilmPaperClassic = Color(0xFFF8F6F1)
    val FilmPaperVintage = Color(0xFFEDE6D6)
    val StatusActive = Color(0xFF4CE0A8)
    val StatusWarning = Color(0xFFFFB547)
    val StatusError = Color(0xFFFF6B6B)
}
