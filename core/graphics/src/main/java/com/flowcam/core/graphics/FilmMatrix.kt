package com.flowcam.core.graphics

import com.flowcam.core.graphics.model.ColorGradingParams

/** 同一组线性色彩参数供预览的 RenderEffect 与 JPEG 导出的 Paint 使用。 */
fun filmMatrix(p: ColorGradingParams): FloatArray {
    val mix = p.intensity.coerceIn(0f, 1f)
    val saturation = 1f + p.saturation
    val contrast = (1f + p.contrast) * (1f - .25f*p.highlightCompression - .21f*p.fade)
    val bias = 128f*(1f-contrast) + 28f*p.shadowLift + 16f*p.fade - 12f*p.highlightCompression
    val weights = floatArrayOf(.2126f, .7152f, .0722f)
    val tint = floatArrayOf(34*p.temperature + 10*p.tint, -24*p.tint, -38*p.temperature + 10*p.tint)
    return FloatArray(20).also { matrix ->
        for (row in 0..2) {
            for (col in 0..2) {
                val base = if (row == col) 1f else 0f
                val value = contrast * (base*saturation + (1f-saturation)*weights[col])
                matrix[row*5 + col] = base + mix*(value-base)
            }
            matrix[row*5 + 4] = mix*(bias+tint[row])
        }
        matrix[18] = 1f
    }
}
