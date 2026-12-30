package com.flowcam.core.graphics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 标准 Adobe .cube 3D LUT 数据模型与解析器。
 * 供 OpenGL ES 3.0 GL_TEXTURE_3D 绑定与 CPU 三线性插值降级共用。
 */
class Lut3DData(
    val title: String,
    val size: Int,
    val domainMin: FloatArray = floatArrayOf(0f, 0f, 0f),
    val domainMax: FloatArray = floatArrayOf(1f, 1f, 1f),
    /** R-major (r changes fastest, then g, then b) 顺序存储，长度 = size^3 * 3 */
    val tableRgb: FloatArray
) {
    init {
        require(size in 2..65) { "Unsupported 3D LUT size: $size" }
        require(tableRgb.size == size * size * size * 3) {
            "Expected ${size * size * size * 3} floats, got ${tableRgb.size}"
        }
    }

    /** 转换为 OpenGL ES 3.0 GL_RGB8 / GL_RGBA8 3D 纹理上传缓冲区 */
    fun toRgba8Buffer(): ByteBuffer {
        val total = size * size * size
        val buffer = ByteBuffer.allocateDirect(total * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until total) {
            val base = i * 3
            buffer.put((tableRgb[base].coerceIn(0f, 1f) * 255f).roundToInt().toByte())
            buffer.put((tableRgb[base + 1].coerceIn(0f, 1f) * 255f).roundToInt().toByte())
            buffer.put((tableRgb[base + 2].coerceIn(0f, 1f) * 255f).roundToInt().toByte())
            buffer.put(255.toByte())
        }
        buffer.position(0)
        return buffer
    }

    /** CPU 三线性插值查询（用于降级导出与单元测试） */
    fun sampleTrilinear(r: Float, g: Float, b: Float, outRgb: FloatArray) {
        val nr = normalize(r, domainMin[0], domainMax[0]) * (size - 1)
        val ng = normalize(g, domainMin[1], domainMax[1]) * (size - 1)
        val nb = normalize(b, domainMin[2], domainMax[2]) * (size - 1)

        val r0 = floor(nr).toInt().coerceIn(0, size - 1)
        val g0 = floor(ng).toInt().coerceIn(0, size - 1)
        val b0 = floor(nb).toInt().coerceIn(0, size - 1)
        val r1 = (r0 + 1).coerceAtMost(size - 1)
        val g1 = (g0 + 1).coerceAtMost(size - 1)
        val b1 = (b0 + 1).coerceAtMost(size - 1)

        val dr = (nr - r0).coerceIn(0f, 1f)
        val dg = (ng - g0).coerceIn(0f, 1f)
        val db = (nb - b0).coerceIn(0f, 1f)

        fun idx(ri: Int, gi: Int, bi: Int) = ((bi * size + gi) * size + ri) * 3

        val i000 = idx(r0, g0, b0)
        val i100 = idx(r1, g0, b0)
        val i010 = idx(r0, g1, b0)
        val i110 = idx(r1, g1, b0)
        val i001 = idx(r0, g0, b1)
        val i101 = idx(r1, g0, b1)
        val i011 = idx(r0, g1, b1)
        val i111 = idx(r1, g1, b1)

        for (c in 0..2) {
            val c00 = tableRgb[i000 + c] + (tableRgb[i100 + c] - tableRgb[i000 + c]) * dr
            val c10 = tableRgb[i010 + c] + (tableRgb[i110 + c] - tableRgb[i010 + c]) * dr
            val c01 = tableRgb[i001 + c] + (tableRgb[i101 + c] - tableRgb[i001 + c]) * dr
            val c11 = tableRgb[i011 + c] + (tableRgb[i111 + c] - tableRgb[i011 + c]) * dr
            val c0 = c00 + (c10 - c00) * dg
            val c1 = c01 + (c11 - c01) * dg
            outRgb[c] = (c0 + (c1 - c0) * db).coerceIn(0f, 1f)
        }
    }

    private fun normalize(v: Float, minV: Float, maxV: Float): Float {
        val span = (maxV - minV).takeIf { it > 1e-6f } ?: 1f
        return ((v - minV) / span).coerceIn(0f, 1f)
    }

    companion object {
        fun identity(size: Int = 2): Lut3DData {
            val table = FloatArray(size * size * size * 3)
            val denom = (size - 1).toFloat()
            var ptr = 0
            for (b in 0 until size) {
                for (g in 0 until size) {
                    for (r in 0 until size) {
                        table[ptr++] = r / denom
                        table[ptr++] = g / denom
                        table[ptr++] = b / denom
                    }
                }
            }
            return Lut3DData("Identity", size, tableRgb = table)
        }
    }
}

object CubeLutParser {
    fun parse(content: String): Result<Lut3DData> = runCatching {
        var title = "Custom LUT"
        var size = 0
        val domainMin = floatArrayOf(0f, 0f, 0f)
        val domainMax = floatArrayOf(1f, 1f, 1f)
        val rgbValues = ArrayList<Float>(33 * 33 * 33 * 3)

        content.lineSequence().forEach { rawLine ->
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) return@forEach
            when {
                line.startsWith("TITLE", ignoreCase = true) -> {
                    title = line.substringAfter(' ', "").trim().trim('"').ifEmpty { title }
                }
                line.startsWith("LUT_3D_SIZE", ignoreCase = true) -> {
                    size = line.split(Regex("\\s+")).getOrNull(1)?.toIntOrNull()
                        ?: error("Invalid LUT_3D_SIZE header")
                }
                line.startsWith("DOMAIN_MIN", ignoreCase = true) -> {
                    val parts = line.split(Regex("\\s+"))
                    require(parts.size >= 4) { "Invalid DOMAIN_MIN" }
                    for (i in 0..2) domainMin[i] = parts[i + 1].toFloat()
                }
                line.startsWith("DOMAIN_MAX", ignoreCase = true) -> {
                    val parts = line.split(Regex("\\s+"))
                    require(parts.size >= 4) { "Invalid DOMAIN_MAX" }
                    for (i in 0..2) domainMax[i] = parts[i + 1].toFloat()
                }
                line.startsWith("LUT_1D_SIZE", ignoreCase = true) -> {
                    error("1D LUT is not supported; please provide a 3D .cube LUT")
                }
                else -> {
                    val parts = line.split(Regex("\\s+"))
                    if (parts.size >= 3) {
                        val r = parts[0].toFloatOrNull()
                        val g = parts[1].toFloatOrNull()
                        val b = parts[2].toFloatOrNull()
                        if (r != null && g != null && b != null) {
                            rgbValues.add(r.coerceIn(0f, 1f))
                            rgbValues.add(g.coerceIn(0f, 1f))
                            rgbValues.add(b.coerceIn(0f, 1f))
                        }
                    }
                }
            }
        }
        require(size in 2..65) { "Missing or invalid LUT_3D_SIZE: $size" }
        val expected = size * size * size * 3
        require(rgbValues.size == expected) {
            "LUT entry count mismatch: expected $expected floats, found ${rgbValues.size}"
        }
        val array = FloatArray(expected) { rgbValues[it] }
        Lut3DData(title, size, domainMin, domainMax, array)
    }
}
