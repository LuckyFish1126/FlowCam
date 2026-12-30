package com.flowcam.core.camera

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

data class AmbientFrame(val image: Bitmap, val brightness: Float, val rotation: Int, val mirrored: Boolean)

/**
 * 稀疏 YUV 背景采样器（兼容降级路径）：
 * 在分析线程完成低分辨率采样后发布独立不可变 Bitmap，避免复用可变缓冲被 Compose 渲染线程并发读取产生撕裂，
 * 且不在主线程执行 setPixels 或回收正在绘制的图像。
 */
internal class AmbientSampler(
    private val side: Int,
    private val mirrored: Boolean,
    private val main: Executor,
    private val emit: (AmbientFrame) -> Unit
) : ImageAnalysis.Analyzer {
    private val posted = AtomicBoolean()
    private val pixels = IntArray(side * side)
    private var last = 0L

    override fun analyze(image: ImageProxy) {
        try {
            val now = SystemClock.elapsedRealtime()
            if (now - last < 5400 / side || posted.get()) return
            last = now
            val planes = image.planes
            val buffersYuv = planes.map { it.buffer }
            fun sample(i: Int, x: Int, y: Int): Int {
                val p = planes[i]
                val buf = buffersYuv[i]
                return buf.get(buf.position() + y * p.rowStride + x * p.pixelStride).toInt() and 255
            }
            var sum = 0L
            for (j in 0 until side) for (i in 0 until side) {
                val x = i * image.width / side
                val y = j * image.height / side
                val l = sample(0, x, y)
                val u = sample(1, x / 2, y / 2) - 128
                val v = sample(2, x / 2, y / 2) - 128
                val c = 298 * (l - 16)
                pixels[j * side + i] = Color.rgb(
                    ((c + 409 * v) shr 8).coerceIn(0, 255),
                    ((c - 100 * u - 208 * v) shr 8).coerceIn(0, 255),
                    ((c + 516 * u) shr 8).coerceIn(0, 255)
                )
                sum += l
            }
            val angle = image.imageInfo.rotationDegrees
            val brightness = sum.toFloat() / (side * side * 255)
            // 低分辨率（36/54/80px）在分析线程创建独立不可变副本，杜绝主线程像素拷贝与跨线程渲染撕裂
            val snapshot = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
            val frame = AmbientFrame(snapshot, brightness, angle, mirrored)
            posted.set(true)
            main.execute {
                posted.set(false)
                emit(frame)
            }
        } catch (_: IndexOutOfBoundsException) {
            // 厂商异常 stride 时只丢弃当前背景帧。
        } finally {
            image.close()
        }
    }
}
