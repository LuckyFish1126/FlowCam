package com.flowcam.feature.photowall

import com.flowcam.core.database.entity.PhotoWallItemEntity
import kotlin.math.abs
import kotlin.random.Random

enum class PhotoWallDecoration(val label: String) {
    NONE("无装饰"),
    MASKING_TAPE("和纸胶带"),
    PUSH_PIN("复古图钉"),
    STICKY_NOTE("便签文字");

    companion object {
        fun fromName(raw: String): PhotoWallDecoration =
            entries.firstOrNull { it.name == raw } ?: NONE
    }
}

enum class PhotoWallTheme(val label: String, val wallKey: String) {
    DESK_SCATTER("拍立得照片墙", "DESK_SCATTER"),
    CORKBOARD("软木板", "CORKBOARD")
}

data class PhotoWallCanvasState(
    val theme: PhotoWallTheme = PhotoWallTheme.DESK_SCATTER,
    val canvasScale: Float = 1.0f,
    val selectedItemId: String? = null
)

/**
 * 照片墙动态导出包围盒与画布尺寸结果（避免硬编码画布裁掉偏远卡片，并明确上报超量截断状态）。
 */
data class PhotoWallExportBounds(
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float,
    val canvasWidthPx: Int,
    val canvasHeightPx: Int,
    val scalePxPerDp: Float,
    val exportedCount: Int,
    val totalCount: Int,
    val truncated: Boolean
)

/**
 * 照片墙自动布局与可见区域裁剪引擎。
 * 支撑 1000+ 张相纸画布，仅将落入当前屏幕视口内的卡片提交 Compose 渲染，避免内存溢出与掉帧。
 */
object PhotoWallViewportEngine {
    const val BASE_CARD_WIDTH_DP = 136f
    const val BASE_CARD_HEIGHT_DP = 158f
    const val MAX_EXPORT_ITEMS = 48

    fun generateDefaultItem(
        photoRecordId: String,
        index: Int,
        theme: PhotoWallTheme
    ): PhotoWallItemEntity {
        val rng = Random(photoRecordId.hashCode() xor (index * 31) xor theme.ordinal)
        val col = index % 3
        val row = index / 3
        val jitterX = (rng.nextFloat() - 0.5f) * if (theme == PhotoWallTheme.DESK_SCATTER) 38f else 18f
        val jitterY = (rng.nextFloat() - 0.5f) * if (theme == PhotoWallTheme.DESK_SCATTER) 34f else 16f
        val rotation = (rng.nextFloat() - 0.5f) * if (theme == PhotoWallTheme.DESK_SCATTER) 22f else 10f
        val defaultDeco = when {
            theme == PhotoWallTheme.CORKBOARD -> PhotoWallDecoration.PUSH_PIN.name
            index % 3 == 0 -> PhotoWallDecoration.MASKING_TAPE.name
            else -> PhotoWallDecoration.NONE.name
        }
        return PhotoWallItemEntity(
            itemId = "${theme.wallKey}_$photoRecordId",
            photoRecordId = photoRecordId,
            wallType = theme.wallKey,
            offsetX = 24f + col * 156f + jitterX,
            offsetY = 28f + row * 184f + jitterY,
            rotationDegrees = rotation,
            scale = 1.0f,
            zIndex = index,
            decorationType = defaultDeco
        )
    }

    /**
     * 按当前已排版卡片的实际包围盒动态计算导出画布尺寸与缩放比：
     * - 支持任意负坐标或远端坐标，不裁切旋转后的边角；
     * - 限制最大像素边长防止 OOM，并明确标记超过 maxItems 时的截断信息。
     */
    fun computeExportBounds(
        items: List<PhotoWallItemEntity>,
        maxItems: Int = MAX_EXPORT_ITEMS,
        maxCanvasWidthPx: Int = 2400,
        maxCanvasHeightPx: Int = 3200,
        paddingDp: Float = 44f
    ): PhotoWallExportBounds {
        val total = items.size
        val targetItems = items.take(maxItems)
        if (targetItems.isEmpty()) {
            return PhotoWallExportBounds(0f, 0f, 500f, 700f, 1200, 1680, 2.4f, 0, total, false)
        }
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (item in targetItems) {
            val w = BASE_CARD_WIDTH_DP * item.scale.coerceIn(0.4f, 3.0f)
            val h = BASE_CARD_HEIGHT_DP * item.scale.coerceIn(0.4f, 3.0f)
            val cx = item.offsetX + BASE_CARD_WIDTH_DP * 0.5f
            val cy = item.offsetY + BASE_CARD_HEIGHT_DP * 0.5f
            // 旋转矩形在两轴上的投影给出准确外接框，避免大倍率斜放时裁掉纸角。
            val angle = Math.toRadians(item.rotationDegrees.toDouble())
            val c = abs(kotlin.math.cos(angle)).toFloat()
            val sin = abs(kotlin.math.sin(angle)).toFloat()
            val halfSpanX = (w * c + h * sin) / 2
            val halfSpanY = (w * sin + h * c) / 2
            minX = minOf(minX, cx - halfSpanX)
            minY = minOf(minY, cy - halfSpanY)
            maxX = maxOf(maxX, cx + halfSpanX)
            maxY = maxOf(maxY, cy + halfSpanY)
        }
        val paddedMinX = minX - paddingDp
        val paddedMinY = minY - paddingDp
        val paddedMaxX = maxX + paddingDp
        val paddedMaxY = maxY + paddingDp
        val spanW = (paddedMaxX - paddedMinX).coerceAtLeast(320f)
        val spanH = (paddedMaxY - paddedMinY).coerceAtLeast(320f)

        val desiredScale = 3.0f
        val fitScale = minOf(
            desiredScale,
            maxCanvasWidthPx.toFloat() / spanW,
            maxCanvasHeightPx.toFloat() / spanH
        )
        val outW = kotlin.math.ceil(spanW * fitScale).toInt().coerceIn(800, maxCanvasWidthPx)
        val outH = kotlin.math.ceil(spanH * fitScale).toInt().coerceIn(800, maxCanvasHeightPx)

        return PhotoWallExportBounds(
            minX = paddedMinX,
            minY = paddedMinY,
            maxX = paddedMaxX,
            maxY = paddedMaxY,
            canvasWidthPx = outW,
            canvasHeightPx = outH,
            scalePxPerDp = fitScale,
            exportedCount = targetItems.size,
            totalCount = total,
            truncated = total > maxItems
        )
    }

    /**
     * 按当前画布缩放与平移计算与可见视口相交的照片墙元素（含 64dp 预渲染缓冲边）。
     */
    fun cullVisibleItems(
        items: List<PhotoWallItemEntity>,
        viewportWidthDp: Float,
        viewportHeightDp: Float,
        canvasOffsetXDp: Float,
        canvasOffsetYDp: Float,
        canvasScale: Float,
        marginDp: Float = 64f,
        draggingId: String? = null
    ): List<PhotoWallItemEntity> {
        val safeScale = canvasScale.coerceAtLeast(0.25f)
        val minVisibleX = (-canvasOffsetXDp - marginDp) / safeScale
        val maxVisibleX = (viewportWidthDp - canvasOffsetXDp + marginDp) / safeScale
        val minVisibleY = (-canvasOffsetYDp - marginDp) / safeScale
        val maxVisibleY = (viewportHeightDp - canvasOffsetYDp + marginDp) / safeScale

        return items.filter { item ->
            if (item.itemId == draggingId) return@filter true
            val halfW = BASE_CARD_WIDTH_DP * item.scale * 0.65f
            val halfH = BASE_CARD_HEIGHT_DP * item.scale * 0.65f
            val cx = item.offsetX + BASE_CARD_WIDTH_DP * 0.5f
            val cy = item.offsetY + BASE_CARD_HEIGHT_DP * 0.5f
            (cx + halfW) >= minVisibleX &&
                (cx - halfW) <= maxVisibleX &&
                (cy + halfH) >= minVisibleY &&
                (cy - halfH) <= maxVisibleY &&
                abs(item.scale) > 0.1f
        }
    }
}
