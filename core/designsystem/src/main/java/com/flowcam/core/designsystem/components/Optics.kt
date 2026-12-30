package com.flowcam.core.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection

/** 用与直边相切的三次曲线形成略方的光学窗，收起时平滑回到圆端。 */
data class OpticalShape(val fraction: Float, val smoothing: Float = 1f) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val w = size.width
        val h = size.height
        val r = size.minDimension * fraction.coerceIn(0f, .5f)
        val t = r * (.448f - .15f * smoothing)
        return Outline.Generic(Path().apply {
            moveTo(r, 0f)
            lineTo(w-r, 0f)
            cubicTo(w-t, 0f, w, t, w, r)
            lineTo(w, h-r)
            cubicTo(w, h-t, w-t, h, w-r, h)
            lineTo(r, h)
            cubicTo(t, h, 0f, h-t, 0f, h-r)
            lineTo(0f, r)
            cubicTo(0f, t, t, 0f, r, 0f)
            close()
        })
    }
}

fun Modifier.ambientField() = background(Brush.verticalGradient(listOf(
    Color(0xFF365784), Color(0xFF547A9C), Color(0xFF273E57), Color(0xFF0A0F18)
))).drawWithCache {
    val sky = Brush.radialGradient(listOf(Color(0x476EABF0), Color.Transparent),
        center = Offset(size.width*.23f, size.height*.25f), radius = size.width*.95f)
    val shade = Brush.radialGradient(listOf(Color(0xCE05141B), Color.Transparent),
        center = Offset(-size.width*.18f, size.height*.94f), radius = size.width*.76f)
    val dusk = Brush.radialGradient(listOf(Color(0x383B5798), Color.Transparent),
        center = Offset(size.width*.90f, size.height*.76f), radius = size.width*.47f)
    onDrawBehind { drawRect(sky); drawRect(dusk); drawRect(shade) }
}

val filmTones = listOf(
    0x4487B2DA, 0xCCDCAD97, 0xCCD4C8AE, 0xCCB0AFAB, 0xCCD9A58B, 0xCC87AECE,
    0xCCA2C9BB, 0xCC8F9E83, 0xCCE9D2B0, 0xCC619D9D, 0xCCDD8C71, 0xCCCFB68B
).map { Color(it) }
