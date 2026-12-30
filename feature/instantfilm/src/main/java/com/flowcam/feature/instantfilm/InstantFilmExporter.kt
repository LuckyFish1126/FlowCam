package com.flowcam.feature.instantfilm

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.provider.MediaStore
import com.flowcam.core.database.PhotoOutputs
import com.flowcam.core.database.PrivatePrints
import kotlinx.coroutines.sync.withLock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.flowcam.core.designsystem.components.PolaroidBackBlockStyle
import com.flowcam.core.designsystem.components.PolaroidBackContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 高分辨率拍立得相框 PNG / JPEG 导出器。
 * 保证纸张纹理、边框比例、日期/地点/天气/配文与屏幕预览一致。
 */
object InstantFilmExporter {

    suspend fun exportFramedPrint(
        context: Context,
        session: InstantFilmSession,
        asPng: Boolean = true,
        jpegQuality: Int = 95,
        alreadyFramed: Boolean = false,
        recordId: String? = null
    ): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.applicationContext.contentResolver
            // 优先使用未加框的高清源图（杜绝在已加框成片上二次套框），缺失时禁止低清导出
            val sourceUri = Uri.parse(requireNotNull(session.unframedHighResUri) { "高清源图尚未就绪" })
            val imageSource = if (sourceUri.scheme == "file" && !sourceUri.path.isNullOrBlank()) {
                ImageDecoder.createSource(File(requireNotNull(sourceUri.path)))
            } else {
                ImageDecoder.createSource(resolver, sourceUri)
            }
            val source = ImageDecoder.decodeBitmap(imageSource) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val maxSide = 2400
                val w = info.size.width
                val h = info.size.height
                val largest = maxOf(w, h)
                if (largest > maxSide) {
                    val scale = maxSide.toFloat() / largest.toFloat()
                    decoder.setTargetSize((w * scale).roundToInt(), (h * scale).roundToInt())
                }
            }

            val framed = if (alreadyFramed) source else try {
                renderFramedBitmap(source, session)
            } finally {
                source.recycle()
            }

            writePrint(context, framed, "PRINT", session.styleId, asPng, jpegQuality, recordId)
        }
    }

    fun renderFramedBitmap(source: Bitmap, session: InstantFilmSession): Bitmap {
        val style = InstantFilmCatalog.findById(session.styleId)
        val w = source.width
        val h = source.height
        val border = (w * style.borderWidthRatio).roundToInt().coerceAtLeast(18)
        val bottom = (w * style.bottomChinRatio).roundToInt().coerceAtLeast(64)
        val outW = w + border * 2
        val outH = h + border + bottom

        val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(output)
            val paperPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            val cornerPx = style.cornerRadiusDp * (w / 320f)
            val cardRect = RectF(0f, 0f, outW.toFloat(), outH.toFloat())
            paperPaint.color = style.paperColorHex.toInt()
            canvas.drawRoundRect(cardRect, cornerPx, cornerPx, paperPaint)

            // 程序化纸张纤维微纹理
            val grainPaint = Paint().apply {
                color = if (style.isDarkPaper) Color.argb((style.textureAlpha * 255).toInt(), 255, 255, 255)
                else Color.argb((style.textureAlpha * 255).toInt(), 60, 48, 36)
            }
            val rng = Random(style.id.hashCode())
            val fiberCount = ((outW * outH) / 420).coerceIn(400, 4500)
            for (i in 0 until fiberCount) {
                val fx = rng.nextFloat() * outW
                val fy = rng.nextFloat() * outH
                val len = 2f + rng.nextFloat() * 5f
                canvas.drawLine(fx, fy, fx + len, fy + (rng.nextFloat() - 0.5f) * 2f, grainPaint)
            }

            // 细微相纸内凹阴影线 + 照片本体
            val photoRect = RectF(border.toFloat(), border.toFloat(), (border + w).toFloat(), (border + h).toFloat())
            val insetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.style = Paint.Style.STROKE
                strokeWidth = (w * 0.003f).coerceAtLeast(1.5f)
                color = Color.argb(38, 0, 0, 0)
            }
            canvas.drawBitmap(source, border.toFloat(), border.toFloat(), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            canvas.drawRect(photoRect, insetPaint)

            // 底边文字信息区（配文、地点/天气、日期）
            drawFooter(canvas, session, w, bottom, border, (border + h).toFloat())
            return output
        } catch (t: Throwable) {
            output.recycle()
            throw t
        }
    }

    /** 同一组归一化排版用于 Compose 预览、自动 JPEG 与手动 PNG。 */
    internal fun drawFooter(canvas: Canvas, session: InstantFilmSession, w: Int, bottom: Int,
                            border: Int = 0, chinTop: Float = 0f) {
        val style = InstantFilmCatalog.findById(session.styleId)
        val inkColor = style.inkColorHex.toInt()
        val typeface = if (session.metadata.useMonospaceFont) Typeface.MONOSPACE else Typeface.SERIF

        val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkColor
            textSize = w * 0.042f
            this.typeface = Typeface.create(typeface, Typeface.NORMAL)
            textAlign = Paint.Align.LEFT
        }
        val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(175, Color.red(inkColor), Color.green(inkColor), Color.blue(inkColor))
            textSize = w * 0.026f
            this.typeface = typeface
            textAlign = Paint.Align.RIGHT
        }

        val leftX = border.toFloat()
        val rightX = (border + w).toFloat()
        if (session.metadata.caption.isNotBlank()) {
            val space = w.toFloat()
            val text = session.metadata.caption.take(36)
            captionPaint.textSize *= minOf(1f, space / captionPaint.measureText(text).coerceAtLeast(1f))
            canvas.drawText(text, leftX, chinTop + bottom * 0.42f, captionPaint)
        }
        val subLine = listOf(session.metadata.locationText, session.metadata.weatherText)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        if (subLine.isNotBlank()) {
            val subPaint = Paint(metaPaint).apply { textAlign = Paint.Align.LEFT }
            val available = (w - metaPaint.measureText(session.metadata.dateText) - w * .035f).coerceAtLeast(0f)
            val count = subPaint.breakText(subLine, true, available, null)
            canvas.drawText(subLine.take(count), leftX, chinTop + bottom * 0.72f, subPaint)
        }
        if (session.metadata.dateText.isNotBlank()) {
            canvas.drawText(session.metadata.dateText, rightX, chinTop + bottom * 0.72f, metaPaint)
        }
    }

    /**
     * 渲染拍立得相纸背面高分辨率位图（与 PolaroidBackSurface 查看态严格一致）：
     * - 四项全空时仅绘制纯净相纸底色与纤维质感，不画任何文字或占位提示；
     * - 部分有内容时仅绘制非空字段并自然垂直水平居中，不留空行。
     */
    fun renderBackBitmap(session: InstantFilmSession, widthPx: Int = 1200): Bitmap {
        val style = InstantFilmCatalog.findById(session.styleId)
        val imageRatio = session.aspectRatioFloat.coerceIn(0.45f, 2.0f)
        val cardRatio = (1f + 2f * style.borderWidthRatio) /
            (1f / imageRatio + style.borderWidthRatio + style.bottomChinRatio)
        val outW = widthPx.coerceIn(600, 2400)
        val outH = (outW / cardRatio).roundToInt().coerceIn(600, 3200)

        val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(output)
            val cornerPx = style.cornerRadiusDp * (outW / 320f)
            val cardRect = RectF(0f, 0f, outW.toFloat(), outH.toFloat())
            val paperPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = style.paperColorHex.toInt()
            }
            canvas.drawRoundRect(cardRect, cornerPx, cornerPx, paperPaint)

            // 纯净相纸纤维微纹理
            val grainPaint = Paint().apply {
                color = if (style.isDarkPaper) Color.argb((style.textureAlpha * 255).toInt(), 255, 255, 255)
                else Color.argb((style.textureAlpha * 255).toInt(), 60, 48, 36)
            }
            val rng = Random(style.id.hashCode())
            val fiberCount = ((outW * outH) / 420).coerceIn(400, 4500)
            for (i in 0 until fiberCount) {
                val fx = rng.nextFloat() * outW
                val fy = rng.nextFloat() * outH
                val len = 2f + rng.nextFloat() * 5f
                canvas.drawLine(fx, fy, fx + len, fy + (rng.nextFloat() - 0.5f) * 2f, grainPaint)
            }

            val content = PolaroidBackContent(
                caption = session.metadata.caption,
                location = session.metadata.locationText,
                weather = session.metadata.weatherText,
                backNote = session.metadata.backNote
            )
            val blocks = content.visibleBlocks
            if (blocks.isEmpty()) return output

            val inkColor = style.inkColorHex.toInt()
            val baseTypeface = if (session.metadata.useMonospaceFont) Typeface.MONOSPACE else Typeface.SERIF
            val horizontalPad = (outW * 0.12f).roundToInt()
            val maxTextWidth = (outW - horizontalPad * 2).coerceAtLeast(120)
            val blockSpacing = (outW * 0.032f)

            val layouts = blocks.map { block ->
                val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    when (block.style) {
                        PolaroidBackBlockStyle.CAPTION -> {
                            color = inkColor
                            textSize = outW * 0.044f
                            typeface = Typeface.create(baseTypeface, Typeface.BOLD)
                        }
                        PolaroidBackBlockStyle.NOTE -> {
                            color = Color.argb(220, Color.red(inkColor), Color.green(inkColor), Color.blue(inkColor))
                            textSize = outW * 0.034f
                            typeface = baseTypeface
                        }
                        PolaroidBackBlockStyle.PLACE_WEATHER -> {
                            color = Color.argb(175, Color.red(inkColor), Color.green(inkColor), Color.blue(inkColor))
                            textSize = outW * 0.030f
                            typeface = baseTypeface
                        }
                    }
                }
                StaticLayout.Builder.obtain(block.text, 0, block.text.length, tp, maxTextWidth)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setLineSpacing(0f, 1.25f)
                    .setIncludePad(false)
                    .build()
            }

            val totalHeight = layouts.sumOf { it.height } + blockSpacing * (layouts.size - 1).coerceAtLeast(0)
            var cursorY = ((outH - totalHeight) * 0.5f).coerceAtLeast(outW * 0.08f)
            for (layout in layouts) {
                canvas.save()
                canvas.translate(horizontalPad.toFloat(), cursorY)
                layout.draw(canvas)
                canvas.restore()
                cursorY += layout.height + blockSpacing
            }
            return output
        } catch (t: Throwable) {
            output.recycle()
            throw t
        }
    }

    /** 导出相纸背面高清 PNG 至 Pictures/FlowCam */
    suspend fun exportBackPrint(
        context: Context,
        session: InstantFilmSession,
        recordId: String? = null
    ): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching { writePrint(context, renderBackBitmap(session), "BACK", session.styleId, true, 100, recordId) }
    }

    fun finishPending(context: Context, recordId: String) {
        if (!PhotoOutputs.finish(context, recordId)) android.util.Log.w("FlowCam", "相纸账本留待启动清理")
    }

    fun rollbackPending(context: Context, recordId: String) = PhotoOutputs.rollback(context, recordId)

    private suspend fun writePrint(
        context: Context, bitmap: Bitmap, kind: String, style: String, png: Boolean, quality: Int, recordId: String?
    ): Uri = try {
        val resolver = context.contentResolver
        val nonce = java.util.UUID.randomUUID()
        val id = recordId ?: "share-$nonce"
        val ts = Instant.now().atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS"))
        val ext = if (png) "png" else "jpg"
        val name = "FLOWCAM_${kind}_${ts}_${style}_$nonce.$ext"
        fun publish(): Uri {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, if (png) "image/png" else "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FlowCam")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            PhotoOutputs.track(context, id, name)
            try {
                val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
                PhotoOutputs.track(context, id, uri.toString())
                checkNotNull(resolver.openOutputStream(uri)).use { stream ->
                    val format = if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                    check(bitmap.compress(format, quality.coerceIn(75, 100), stream))
                }
                check(resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null) == 1)
                if (recordId == null) finishPending(context, id)
                return uri
            } catch (error: Throwable) {
                rollbackPending(context, id)
                throw error
            }
        }
        // 相册入册路径由调用方持锁至 Room 提交，Reviewing 单独导出自行加锁。
        if (recordId == null) PrivatePrints.lock.withLock { publish() } else publish()
    } finally {
        bitmap.recycle()
    }
}
