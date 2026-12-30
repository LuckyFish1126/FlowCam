package com.flowcam.core.animation

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween

/**
 * FlowCam 物理弹簧与机械动效规格。
 * 参数严格对齐设计目标：展开约 450~650ms、收起约 300~450ms、极轻微过冲、自然跟手中断。
 */
object FlowCamMotion {
    val CapsuleExpandSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.80f,
        stiffness = 350f
    )

    val CapsuleCollapseSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.88f,
        stiffness = 420f
    )

    val ShutterPressSpring: SpringSpec<Float> = spring(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessHigh
    )

    val GlassControlSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.86f,
        stiffness = 420f
    )

    /** 模拟机械滚轴由慢启动、中段匀速、末段微阻尼脱离的出片速度曲线 */
    val FilmEjectEasing: Easing = CubicBezierEasing(0.22f, 0.08f, 0.28f, 1.0f)

    fun capsuleExpandSpec(reduceMotion: Boolean, speedMultiplier: Float = 1f): SpringSpec<Float> {
        if (reduceMotion) {
            return spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessHigh)
        }
        val clamped = speedMultiplier.coerceIn(0.5f, 2.0f)
        return spring(
            dampingRatio = 0.80f,
            stiffness = 350f * clamped
        )
    }

    fun capsuleCollapseSpec(reduceMotion: Boolean, speedMultiplier: Float = 1f): SpringSpec<Float> {
        if (reduceMotion) {
            return spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessHigh)
        }
        val clamped = speedMultiplier.coerceIn(0.5f, 2.0f)
        return spring(
            dampingRatio = 0.88f,
            stiffness = 420f * clamped
        )
    }

    fun filmEjectTween(reduceMotion: Boolean, speedMultiplier: Float = 1f): TweenSpec<Float> {
        if (reduceMotion) {
            return tween(durationMillis = 280)
        }
        val duration = (2000f / speedMultiplier.coerceIn(0.5f, 2.0f)).toInt()
        return tween(durationMillis = duration, easing = FilmEjectEasing)
    }
}
