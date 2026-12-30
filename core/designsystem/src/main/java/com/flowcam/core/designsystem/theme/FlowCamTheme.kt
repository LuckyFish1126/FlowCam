package com.flowcam.core.designsystem.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val FlowCamDarkColorScheme = darkColorScheme(
    primary = FlowCamColors.ShutterAmber,
    onPrimary = FlowCamColors.ViewfinderChassis,
    primaryContainer = FlowCamColors.ShutterAmberDeep,
    onPrimaryContainer = FlowCamColors.TextPrimary,
    secondary = FlowCamColors.FocusGold,
    onSecondary = FlowCamColors.ViewfinderChassis,
    background = FlowCamColors.ObsidianCanvas,
    onBackground = FlowCamColors.TextPrimary,
    surface = FlowCamColors.DeepSlateBackdrop,
    onSurface = FlowCamColors.TextPrimary,
    surfaceVariant = FlowCamColors.SurfaceElevated,
    onSurfaceVariant = FlowCamColors.TextSecondary,
    outline = FlowCamColors.GlassBorderHighlight,
    outlineVariant = FlowCamColors.GlassBorderSubtle,
    error = FlowCamColors.StatusError,
    onError = FlowCamColors.ViewfinderChassis
)

@Composable
fun FlowCamTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = FlowCamDarkColorScheme,
        typography = FlowCamTypography,
        shapes = FlowCamShapes,
        content = content
    )
}
