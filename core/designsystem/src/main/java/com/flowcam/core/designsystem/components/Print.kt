package com.flowcam.core.designsystem.components

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * 进程级有界缩略图内存缓存（按可用堆内存 1/14 限额，最高 28MB）。
 * 支撑 1000+ 张相册快速滑览、Cover Flow 与照片墙，防止反复解码和 OOM。
 */
object ThumbnailMemoryCache {
    private val maxBytes: Int = (Runtime.getRuntime().maxMemory() / 14L)
        .coerceIn(6L * 1024 * 1024, 28L * 1024 * 1024)
        .toInt()

    private val cache = object : LruCache<String, Bitmap>(maxBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    internal var generation by mutableIntStateOf(0)
        private set

    private val colorCache = LruCache<String, Int>(1200)

    fun get(uri: String, targetSize: Int): Bitmap? {
        val bmp = cache.get("$uri#$targetSize") ?: return null
        return if (!bmp.isRecycled) bmp else null
    }

    fun put(uri: String, targetSize: Int, bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            cache.put("$uri#$targetSize", bitmap)
        }
    }

    fun getDominantColor(uri: String): Color? = colorCache.get(uri)?.let { Color(it) }

    fun loadSync(resolver: ContentResolver, uriString: String, targetSize: Int): Bitmap? {
        get(uriString, targetSize)?.let { return it }
        val uri = Uri.parse(uriString)
        val bmp = runCatching {
            val source = if (uri.scheme == "file") ImageDecoder.createSource(java.io.File(requireNotNull(uri.path)))
                else ImageDecoder.createSource(resolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val largest = maxOf(info.size.width, info.size.height)
                if (largest > targetSize) {
                    val scale = targetSize.toFloat() / largest.toFloat()
                    decoder.setTargetSize(
                        (info.size.width * scale).roundToInt().coerceAtLeast(1),
                        (info.size.height * scale).roundToInt().coerceAtLeast(1)
                    )
                }
            }
        }.recoverCatching {
            // 部分内容提供方无法提供 ImageDecoder 需要的文件描述符，按采样倍率读取流。
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            opts.inJustDecodeBounds = false
            opts.inSampleSize = 1
            while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > targetSize * 2) {
                opts.inSampleSize *= 2
            }
            checkNotNull(resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) })
        }.getOrNull()

        if (bmp != null) {
            put(uriString, targetSize, bmp)
            if (colorCache.get(uriString) == null) {
                colorCache.put(uriString, sampleAmbientRgb(bmp))
            }
        }
        return bmp
    }

    /** 稀疏采样 6×6 点计算低饱和沉浸式环境背景主色 */
    fun sampleAmbientRgb(bitmap: Bitmap): Int {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return 0xFF141B29.toInt()
        val steps = 6
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var count = 0
        for (yi in 0 until steps) {
            val y = ((yi + 0.5f) / steps * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
            for (xi in 0 until steps) {
                val x = ((xi + 0.5f) / steps * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
                val px = bitmap.getPixel(x, y)
                rSum += (px ushr 16) and 0xFF
                gSum += (px ushr 8) and 0xFF
                bSum += px and 0xFF
                count++
            }
        }
        if (count == 0) return 0xFF141B29.toInt()
        // 柔和压暗至深邃环境背景亮度，确保文字与玻璃控件高可读性
        val r = ((rSum / count) * .72f).toInt().coerceIn(22, 180)
        val g = ((gSum / count) * .72f).toInt().coerceIn(24, 180)
        val b = ((bSum / count) * .76f).toInt().coerceIn(28, 190)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private val mainHandler: Handler? by lazy {
        runCatching { Looper.getMainLooper() }.getOrNull()?.let { Handler(it) }
    }

    fun clear() {
        cache.evictAll()
        colorCache.evictAll()
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        if (mainLooper == null || Looper.myLooper() == mainLooper) {
            generation++
        } else {
            mainHandler?.post { generation++ }
        }
    }
}

@Composable
private fun printBitmap(uri: String, size: Int): Bitmap? {
    val resolver = LocalContext.current.contentResolver
    return key(uri, size, ThumbnailMemoryCache.generation) {
        produceState(ThumbnailMemoryCache.get(uri, size)) {
            if (value == null) value = withContext(Dispatchers.IO) {
                ThumbnailMemoryCache.loadSync(resolver, uri, size)
            }
        }.value
    }
}

@Composable
fun FramedPhotoImage(uri: String, modifier: Modifier, large: Boolean = false) {
    val bitmap = printBitmap(uri, if (large) 1600 else 480)
    val shape = RoundedCornerShape(3.dp)
    Box(modifier, contentAlignment = Alignment.Center) {
        bitmap?.let {
            Image(it.asImageBitmap(), "照片成品",
                Modifier.aspectRatio(it.width.toFloat() / it.height)
                    .shadow(5.dp, shape).clip(shape).border(.5.dp, Color.White.copy(.24f), shape),
                contentScale = ContentScale.Fit)
        }
    }
}

@Composable
fun PrintBackdrop(uri: String) {
    val bitmap = printBitmap(uri, 240)
    Box(Modifier.fillMaxSize().background(Color(0xff1c222c))) {
        bitmap?.let {
            Image(it.asImageBitmap(), null, Modifier.fillMaxSize().scale(1.15f).blur(32.dp),
                contentScale = ContentScale.Crop)
            val tint = ThumbnailMemoryCache.getDominantColor(uri) ?: Color.DarkGray
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                listOf(Color.Black.copy(.59f), tint.copy(.32f), Color.Black.copy(.69f)))))
        }
    }
}

@Composable
fun ZoomablePrint(uri: String, ratio: Float, modifier: Modifier, onZoom: (Boolean) -> Unit = {},
                  onMenu: (() -> Unit)? = null) {
    var zoom by remember(uri) { mutableFloatStateOf(1f) }
    var pan by remember(uri) { mutableStateOf(Offset.Zero) }
    val menu by rememberUpdatedState(onMenu)
    val zoomChanged by rememberUpdatedState(onZoom)
    BoxWithConstraints(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        val w = minOf(maxWidth, maxHeight * ratio)
        val h = w / ratio
        Box(Modifier.fillMaxSize()
            .pointerInput(uri) {
                detectTapGestures(onLongPress = { menu?.invoke() }, onDoubleTap = {
                    zoom = if (zoom > 1f) 1f else 2.5f
                    pan = Offset.Zero
                    zoomChanged(zoom > 1f)
                })
            }.pointerInput(uri, w, h) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        if (e.changes.count { it.pressed } >= 2 || zoom > 1f && e.changes.any { it.positionChanged() }) {
                            zoom = (zoom * e.calculateZoom()).coerceIn(1f, 5f)
                            val next = pan + e.calculatePan()
                            val dx = panLimit(w.toPx(), size.width, zoom)
                            val dy = panLimit(h.toPx(), size.height, zoom)
                            pan = Offset(next.x.coerceIn(-dx, dx), next.y.coerceIn(-dy, dy))
                            zoomChanged(zoom > 1f)
                            e.changes.forEach { it.consume() }
                        }
                    } while (e.changes.any { it.pressed })
                }
            }, contentAlignment = Alignment.Center) {
            FramedPhotoImage(uri, Modifier.size(w, h).graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                translationX = pan.x
                translationY = pan.y
            }, large = true)
        }
    }
}

internal fun panLimit(image: Float, viewport: Int, zoom: Float) =
    ((image * zoom - viewport) / 2).coerceAtLeast(0f)
