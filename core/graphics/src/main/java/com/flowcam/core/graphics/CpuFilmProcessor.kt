package com.flowcam.core.graphics

import android.graphics.Bitmap
import com.flowcam.core.common.RenderQualityTier
import com.flowcam.core.graphics.model.ColorGradingParams
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 与 FilmShaderSource.kt 数学公式严格同源的 CPU 非线性胶片处理器。
 * 承担两项职责：
 * 1. 当设备离屏 EGL 上下文不可用时作为无感降级导出路径；
 * 2. 供 JVM 单元测试与离线滤镜色板对比校验使用。
 */
object CpuFilmProcessor {

    private fun clamp01(v: Float): Float = v.coerceIn(0f, 1f)

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun fract(v: Float): Float = v - floor(v)

    private fun filmHash(px: Float, py: Float): Float {
        var x = fract(px * 0.1031f)
        var y = fract(py * 0.1030f)
        var z = fract(px * 0.0973f)
        val d = x * (y + 33.33f) + y * (z + 33.33f) + z * (x + 33.33f)
        x += d
        y += d
        z += d
        return fract((x + y) * z)
    }

    private fun filmGrainNoise(normX: Float, normY: Float, aspect: Float): Float {
        val gx = floor(normX * 720f * max(aspect, 0.4f))
        val gy = floor(normY * 720f)
        val n1 = filmHash(gx, gy)
        val n2 = filmHash(gx + 17.13f, gy + 31.71f)
        return (n1 + n2) - 1f
    }

    /**
     * 对单个归一化 RGB 像素执行完整非线性胶片调色（与 GLSL `applyToneAndColor` 公式一致）。
     */
    fun gradePixel(
        origR: Float,
        origG: Float,
        origB: Float,
        params: ColorGradingParams,
        normX: Float = 0.5f,
        normY: Float = 0.5f,
        aspectRatio: Float = 1f,
        tier: RenderQualityTier = RenderQualityTier.HIGH,
        lut: Lut3DData? = null,
        outRgb: FloatArray = FloatArray(3)
    ): FloatArray {
        val p = params.clamped()
        if (p.intensity <= 0.0001f) {
            outRgb[0] = clamp01(origR)
            outRgb[1] = clamp01(origG)
            outRgb[2] = clamp01(origB)
            return outRgb
        }

        var r = clamp01(origR)
        var g = clamp01(origG)
        var b = clamp01(origB)

        // 1. 曝光
        if (abs(p.exposure) > 0.0001f) {
            val gain = 2.0.pow((p.exposure * 0.85f).toDouble()).toFloat()
            r = clamp01(r * gain)
            g = clamp01(g * gain)
            b = clamp01(b * gain)
        }

        // 2. 感知白平衡（色温 + 色调）
        val lum0 = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val hiProtect = 1f - smoothstep(0.72f, 1f, lum0) * 0.35f
        r = clamp01(r + (p.temperature * 0.165f + p.tint * 0.055f) * hiProtect)
        g = clamp01(g + (-p.tint * 0.105f + p.temperature * 0.018f) * hiProtect)
        b = clamp01(b + (-p.temperature * 0.185f + p.tint * 0.055f) * hiProtect)

        // 3. 高光肩部压缩
        val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
        if (p.highlightCompression > 0.001f) {
            val k = p.highlightCompression * 1.35f
            val hiW = smoothstep(0.45f, 0.96f, lum) * 0.88f
            val sr = r / (1f + k * max(r - 0.55f, 0f))
            val sg = g / (1f + k * max(g - 0.55f, 0f))
            val sb = b / (1f + k * max(b - 0.55f, 0f))
            r += (sr - r) * hiW
            g += (sg - g) * hiW
            b += (sb - b) * hiW
        }

        // 4. 阴影提升 & 黑位
        if (p.shadowLift > 0.001f) {
            val shW = (1f - clamp01(lum)).pow(2.15f)
            val lift = p.shadowLift * 0.19f * shW
            r = clamp01(r + lift)
            g = clamp01(g + lift)
            b = clamp01(b + lift)
        }
        if (abs(p.blacks) > 0.001f) {
            val blkW = (1f - clamp01(lum)).pow(3.0f)
            val delta = p.blacks * 0.12f * blkW
            r = clamp01(r + delta)
            g = clamp01(g + delta)
            b = clamp01(b + delta)
        }

        // 5. S 曲线对比度
        if (abs(p.contrast) > 0.001f) {
            if (tier == RenderQualityTier.LOW) {
                val factor = 1f + p.contrast * 0.55f
                r = clamp01((r - 0.5f) * factor + 0.5f)
                g = clamp01((g - 0.5f) * factor + 0.5f)
                b = clamp01((b - 0.5f) * factor + 0.5f)
            } else if (p.contrast >= 0f) {
                val m = (p.contrast * 0.85f).coerceIn(0f, 0.95f)
                val sr = r * r * (3f - 2f * r)
                val sg = g * g * (3f - 2f * g)
                val sb = b * b * (3f - 2f * b)
                r += (sr - r) * m
                g += (sg - g) * m
                b += (sb - b) * m
            } else {
                val m = (-p.contrast * 0.85f).coerceIn(0f, 0.9f)
                r += (((r - 0.5f) * 0.65f + 0.5f) - r) * m
                g += (((g - 0.5f) * 0.65f + 0.5f) - g) * m
                b += (((b - 0.5f) * 0.65f + 0.5f) - b) * m
            }
        }

        // 6. 分离色调
        val lumAfter = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val shMask = 1f - smoothstep(0.08f, 0.58f, lumAfter)
        val hiMask = smoothstep(0.42f, 0.92f, lumAfter)
        r = clamp01(r + p.splitShadowR * shMask + p.splitHighlightR * hiMask)
        g = clamp01(g + p.splitShadowG * shMask + p.splitHighlightG * hiMask)
        b = clamp01(b + p.splitShadowB * shMask + p.splitHighlightB * hiMask)

        // 7. 饱和度（带肤色保护）
        val gray = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val satFactor = (1f + p.saturation).coerceIn(0f, 2.2f)
        val effectiveSat = if (satFactor > 1f) {
            val maxCh = max(r, max(g, b))
            val minCh = min(r, min(g, b))
            val curSat = maxCh - minCh
            val skinMask = smoothstep(0.05f, 0.25f, r - b) *
                smoothstep(0f, 0.18f, r - g) *
                (1f - smoothstep(0.45f, 0.85f, curSat))
            satFactor + ((1f + (satFactor - 1f) * 0.58f) - satFactor) * skinMask
        } else {
            satFactor
        }
        r = clamp01(gray + (r - gray) * effectiveSat)
        g = clamp01(gray + (g - gray) * effectiveSat)
        b = clamp01(gray + (b - gray) * effectiveSat)

        // 8. 褪色哑光黑位
        if (p.fade > 0.001f) {
            val fl = p.fade * 0.115f
            r = r * (1f - fl * 0.65f) + fl
            g = g * (1f - fl * 0.65f) + fl
            b = b * (1f - fl * 0.65f) + fl
        }

        // 9. 可选 3D LUT（复用调用方传入的 outRgb 三通道缓冲，杜绝逐像素堆分配）
        if (lut != null && p.lutStrength > 0.001f) {
            lut.sampleTrilinear(r, g, b, outRgb)
            r += (outRgb[0] - r) * p.lutStrength
            g += (outRgb[1] - g) * p.lutStrength
            b += (outRgb[2] - b) * p.lutStrength
        }

        // 10. 归一化胶片颗粒
        if (p.grain > 0.001f) {
            val tierGrain = when (tier) {
                RenderQualityTier.LOW -> 0.45f
                RenderQualityTier.MEDIUM -> 0.85f
                RenderQualityTier.HIGH -> 1.0f
            }
            val noise = filmGrainNoise(normX, normY, aspectRatio)
            val midMask = 1f - abs((0.2126f * r + 0.7152f * g + 0.0722f * b) * 2f - 1f)
            val amp = p.grain * tierGrain * 0.068f * (0.45f + 0.55f * midMask)
            r = clamp01(r + noise * amp)
            g = clamp01(g + noise * amp)
            b = clamp01(b + noise * amp)
        }

        // 11. 光学暗角
        if (p.vignette > 0.001f) {
            val cx = (normX - 0.5f) * max(aspectRatio, 1f)
            val cy = (normY - 0.5f) * max(1f / max(aspectRatio, 0.2f), 1f)
            val dist = hypot(cx, cy)
            val vig = smoothstep(0.32f, 0.88f, dist)
            val scale = 1f - vig * p.vignette * 0.42f
            r *= scale
            g *= scale
            b *= scale
        }

        // 12. 最终强度混合
        val mixAmt = p.intensity
        outRgb[0] = clamp01(origR + (r - origR) * mixAmt)
        outRgb[1] = clamp01(origG + (g - origG) * mixAmt)
        outRgb[2] = clamp01(origB + (b - origB) * mixAmt)
        return outRgb
    }

    /** 对整张 ARGB_8888 Bitmap 执行 CPU 非线性胶片渲染（EGL 失败时自动回退） */
    fun renderBitmap(
        source: Bitmap,
        params: ColorGradingParams,
        tier: RenderQualityTier,
        lut: Lut3DData? = null
    ): Bitmap {
        val w = source.width
        val h = source.height
        val output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val rowIn = IntArray(w)
        val rowOut = IntArray(w)
        val rgb = FloatArray(3)
        val aspect = w.toFloat() / max(h, 1).toFloat()
        val inv255 = 1f / 255f
        val invW = 1f / max(w - 1, 1).toFloat()
        val invH = 1f / max(h - 1, 1).toFloat()

        for (y in 0 until h) {
            source.getPixels(rowIn, 0, w, 0, y, w, 1)
            val ny = y * invH
            for (x in 0 until w) {
                val px = rowIn[x]
                val a = px and 0xFF000000.toInt()
                val r = ((px ushr 16) and 0xFF) * inv255
                val g = ((px ushr 8) and 0xFF) * inv255
                val b = (px and 0xFF) * inv255
                gradePixel(r, g, b, params, x * invW, ny, aspect, tier, lut, rgb)
                val or = (rgb[0] * 255f).roundToInt().coerceIn(0, 255)
                val og = (rgb[1] * 255f).roundToInt().coerceIn(0, 255)
                val ob = (rgb[2] * 255f).roundToInt().coerceIn(0, 255)
                rowOut[x] = a or (or shl 16) or (og shl 8) or ob
            }
            output.setPixels(rowOut, 0, w, 0, y, w, 1)
        }
        return output
    }
}
