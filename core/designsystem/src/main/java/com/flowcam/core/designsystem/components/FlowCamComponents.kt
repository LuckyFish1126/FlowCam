package com.flowcam.core.designsystem.components

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flowcam.core.animation.FlowCamMotion
import com.flowcam.core.common.RenderQualityTier
import com.flowcam.core.designsystem.theme.FlowCamColors

/** 控制液态玻璃渲染质量档位（高性能档在 Android 13+ 启用 AGSL 边缘微折射光泽） */
val LocalGlassQuality = compositionLocalOf { RenderQualityTier.HIGH }

/** 场景估算亮度（0..1），用于微调液态玻璃底层对比度与环境光反射 */
val LocalSceneLuminance = compositionLocalOf { 0.35f }

@Composable
fun ProvideGlassEnvironment(
    qualityTier: RenderQualityTier,
    sceneLuminance: Float,
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(
        LocalGlassQuality provides qualityTier,
        LocalSceneLuminance provides sceneLuminance.coerceIn(0f, 1f),
        content = content
    )
}

/**
 * Android 13+ (API 33+) AGSL 液态玻璃边缘微折射与菲涅尔环境光光泽着色器。
 * 在不支持或低/中性能档位时自动回退为多层原生渐变，不影响布局与渲染。
 */
private const val LIQUID_GLASS_REFRACTION_AGSL = """
uniform float2 uSize;
uniform float uLuminance;
half4 main(float2 coord) {
    float2 uv = coord / max(uSize, float2(1.0, 1.0));
    float2 p = uv * 2.0 - 1.0;
    float edgeDist = length(max(abs(p) - float2(0.58, 0.52), 0.0));
    float fresnel = smoothstep(0.05, 0.55, edgeDist);
    float topSheen = smoothstep(0.55, 0.0, uv.y) * 0.14;
    float caustic = sin(uv.x * 6.28318 + uv.y * 2.2) * 0.5 + 0.5;
    float refraction = fresnel * (0.09 + 0.05 * caustic);
    float darkBoost = mix(0.04, 0.12, uLuminance);
    half3 tint = half3(0.92, 0.96, 1.0) * half(topSheen + refraction) - half3(darkBoost * 0.35);
    half alpha = half(clamp(topSheen + refraction, 0.0, 0.24));
    return half4(max(tint, half3(0.0)), alpha);
}
"""

private fun Modifier.liquidGlassRefractionOverlay(
    tier: RenderQualityTier,
    luminance: Float
): Modifier = drawWithCache {
    val agslBrush: ShaderBrush? = if (
        tier == RenderQualityTier.HIGH && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    ) {
        runCatching {
            val shader = RuntimeShader(LIQUID_GLASS_REFRACTION_AGSL)
            shader.setFloatUniform("uSize", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
            shader.setFloatUniform("uLuminance", luminance)
            ShaderBrush(shader)
        }.getOrNull()
    } else {
        null
    }

    val topRim = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.26f - luminance * 0.06f),
            Color.Transparent
        ),
        start = Offset(0f, 0f),
        end = Offset(0f, size.height * 0.42f)
    )
    val bottomInnerShade = Brush.verticalGradient(
        colors = listOf(
            Color.Transparent,
            Color.Black.copy(alpha = 0.16f + luminance * 0.10f)
        ),
        startY = size.height * 0.58f,
        endY = size.height
    )

    onDrawWithContent {
        drawContent()
        if (agslBrush != null && drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
            drawRect(brush = agslBrush)
        } else if (tier != RenderQualityTier.LOW) {
            drawRect(brush = topRim)
        }
        if (tier != RenderQualityTier.LOW) {
            drawRect(brush = bottomInnerShade)
        }
    }
}

/**
 * 液态玻璃质感容器：结合多层半透明渐变底、环境亮度自适应对比、内阴影、菲涅尔高光描边与 API 33+ AGSL 微折射。
 */
@Composable
fun LiquidGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    darkStyle: Boolean = true,
    content: @Composable BoxScope.() -> Unit
) {
    val tier = LocalGlassQuality.current
    val sceneLuma = LocalSceneLuminance.current

    val fillBrush = remember(darkStyle, sceneLuma) {
        val adaptiveScrim = (sceneLuma * 0.14f).coerceIn(0f, 0.14f)
        if (darkStyle) {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0x50FFF2DC),
                    Color(0x33212A39).copy(alpha = (0.28f + adaptiveScrim).coerceAtMost(0.48f)),
                    Color(0x600D121B).copy(alpha = (0.42f + adaptiveScrim).coerceAtMost(0.62f))
                )
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0x52FFFFFF),
                    Color(0x39EAF2FF),
                    Color(0x38DCE8FA).copy(alpha = (0.26f - adaptiveScrim * 0.4f).coerceAtLeast(0.16f))
                )
            )
        }
    }

    val borderBrush = remember(tier) {
        Brush.verticalGradient(
            colors = listOf(
                if (tier == RenderQualityTier.HIGH) Color(0x68FFFFFF) else FlowCamColors.GlassBorderHighlight,
                FlowCamColors.GlassBorderSubtle,
                Color(0x1EFFFFFF)
            )
        )
    }

    Box(
        modifier = modifier
            .shadow(
                elevation = if (tier == RenderQualityTier.LOW) 2.dp else 4.dp,
                shape = shape,
                ambientColor = Color(0x66000000),
                spotColor = Color(0x88000000)
            )
            .clip(shape)
            .background(fillBrush)
            .liquidGlassRefractionOverlay(tier, sceneLuma)
            .border(width = 1.dp, brush = borderBrush, shape = shape),
        content = content
    )
}

/**
 * 圆形液态玻璃辅助控制按钮（48dp 最小触控尺寸 + 按压物理弹性形变）。
 */
@Composable
fun LiquidGlassCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    enabled: Boolean = true,
    active: Boolean = false,
    hapticEnabled: Boolean = true
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.91f else 1f,
        animationSpec = FlowCamMotion.GlassControlSpring,
        label = "glassButtonScale"
    )
    val haptic = LocalHapticFeedback.current

    LiquidGlassSurface(
        modifier = modifier
            .defaultMinSize(minWidth = 40.dp, minHeight = 40.dp)
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else .42f
            }
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = {
                    if (hapticEnabled) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    onClick()
                }
            ),
        shape = CircleShape,
        darkStyle = false
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(10.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (active) FlowCamColors.ShutterAmber else FlowCamColors.TextPrimary,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

/**
 * 机械琥珀快门按钮（外圈 84dp / 内圈 70dp / 主色 #F5A623 / 按压缩放至 0.92 并回弹）。
 */
@Composable
fun AmberShutterButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    hapticEnabled: Boolean = true
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.92f else 1f,
        animationSpec = FlowCamMotion.ShutterPressSpring,
        label = "shutterScale"
    )
    val haptic = LocalHapticFeedback.current

    Box(
        modifier = modifier
            .size(84.dp)
            .semantics { contentDescription = "拍照" }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.76f
            }
            .shadow(7.dp, CircleShape, ambientColor = FlowCamColors.ShutterAmberGlow, spotColor = FlowCamColors.ShutterAmberGlow)
            .clip(CircleShape)
            .background(FlowCamColors.ShutterAmberDeep)
            .border(
                width = 2.dp,
                brush = Brush.verticalGradient(
                    listOf(Color(0x99FFD58A), Color(0x44A05C05))
                ),
                shape = CircleShape
            )
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = {
                    if (hapticEnabled) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                    onClick()
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize(.795f)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            Color(0xFFFFAC2E),
                            FlowCamColors.ShutterAmber,
                            Color(0xFFF09719)
                        )
                    )
                )
                .border(0.7.dp, Color(0x40FFF4DC), CircleShape)
        )
    }
}
