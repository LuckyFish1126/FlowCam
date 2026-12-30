package com.flowcam.feature.photowall

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateLeft
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.flowcam.core.database.entity.PhotoRecordEntity
import com.flowcam.core.database.entity.PhotoWallItemEntity
import com.flowcam.core.designsystem.components.LiquidGlassSurface
import com.flowcam.core.designsystem.components.FramedPhotoImage
import com.flowcam.core.database.entity.displayRatio
import com.flowcam.core.designsystem.components.ThumbnailMemoryCache
import com.flowcam.core.designsystem.theme.FlowCamColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 第七阶段：拍立得桌面散落照片墙 & 软木板照片墙交互画布。
 * - 画布支持双指缩放和平移；
 * - 单张相纸支持点击置顶、自由拖动、旋转、缩放、胶带/图钉/便签装饰切换与布局移除；
 * - 所有排版实时持久化至 Room (PhotoWallDao)；
 * - 采用视口可见区域裁剪（PhotoWallViewportEngine.cullVisibleItems），千张相册流畅不 OOM；
 * - 支持一键导出高清照片墙图片至 Pictures/FlowCam。
 */
@Composable
fun PhotoWallScreen(
    theme: PhotoWallTheme,
    photos: List<PhotoRecordEntity>,
    savedItems: List<PhotoWallItemEntity>,
    isWallSeeded: Boolean = false,
    onSeedWall: (List<PhotoWallItemEntity>, Boolean) -> Unit,
    onSaveItem: (PhotoWallItemEntity) -> Unit,
    onRemoveItem: (String) -> Unit,
    onWallExported: (Uri, PhotoWallTheme) -> Unit = { _, _ -> },
    onExportNotice: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val photoMap = remember(photos) { photos.associateBy { it.id } }

    // 仅在“尚未初始化（!isWallSeeded）且画布为空”时自动铺图；用户主动清空后不再覆盖或重新铺满
    LaunchedEffect(theme, isWallSeeded, photos.size, savedItems.size) {
        if (!isWallSeeded && savedItems.isEmpty() && photos.isNotEmpty()) {
            val initialItems = photos.take(18).mapIndexed { idx, rec ->
                PhotoWallViewportEngine.generateDefaultItem(rec.id, idx, theme)
            }
            onSeedWall(initialItems, false)
        }
    }

    var canvasScale by remember(theme) { mutableFloatStateOf(1.0f) }
    var canvasOffset by remember(theme) { mutableStateOf(Offset.Zero) }
    var draggingId by remember(theme) { mutableStateOf<String?>(null) }
    var selectedItemId by remember(theme) { mutableStateOf<String?>(null) }
    var exporting by remember(theme) { mutableStateOf(false) }

    val validItems = remember(savedItems, photoMap) {
        savedItems.filter { photoMap.containsKey(it.photoRecordId) }.sortedBy { it.zIndex }
    }
    val selectedItem = validItems.firstOrNull { it.itemId == selectedItemId }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .then(
                if (theme == PhotoWallTheme.CORKBOARD) {
                    Modifier.background(
                        Brush.verticalGradient(
                            listOf(Color(0xFF8B623D), Color(0xFF7B5432), Color(0xFF674325))
                        )
                    )
                } else {
                    Modifier.background(
                        Brush.verticalGradient(
                            listOf(Color(0xFF1F232C), Color(0xFF171A22), Color(0xFF101218))
                        )
                    )
                }
            )
            .pointerInput(theme) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (canvasScale * zoom).coerceIn(0.45f, 2.2f)
                    val maxPanX = (size.width * nextScale).coerceAtLeast(size.width.toFloat()) * 1.4f
                    val maxPanY = (size.height * nextScale).coerceAtLeast(size.height.toFloat()) * 1.6f
                    canvasScale = nextScale
                    canvasOffset = Offset(
                        x = (canvasOffset.x + pan.x).coerceIn(-maxPanX, maxPanX),
                        y = (canvasOffset.y + pan.y).coerceIn(-maxPanY, maxPanY)
                    )
                }
            }
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null
            ) { selectedItemId = null }
    ) {
        // 材质底纹（软木板纤维点阵 / 摄影桌细网格暗角）
        Canvas(Modifier.fillMaxSize()) {
            val rng = Random(theme.ordinal * 4099 + 7)
            if (theme == PhotoWallTheme.CORKBOARD) {
                repeat(420) {
                    val x = rng.nextFloat() * size.width
                    val y = rng.nextFloat() * size.height
                    val r = 1.2f + rng.nextFloat() * 2.8f
                    drawCircle(
                        color = if (it % 2 == 0) Color(0x2836200D) else Color(0x24DFB684),
                        radius = r,
                        center = Offset(x, y)
                    )
                }
            } else {
                val step = 32.dp.toPx()
                var x = 0f
                while (x < size.width) {
                    drawLine(Color.White.copy(0.035f), Offset(x, 0f), Offset(x, size.height), 1f)
                    x += step
                }
                var y = 0f
                while (y < size.height) {
                    drawLine(Color.White.copy(0.035f), Offset(0f, y), Offset(size.width, y), 1f)
                    y += step
                }
            }
        }

        val viewportWDp = maxWidth.value
        val viewportHDp = maxHeight.value
        // 位移在布局/绘制阶段读取，只有可见集合改变时才重组卡片。
        val visibleItems by remember(validItems, viewportWDp, viewportHDp, density, theme) {
            androidx.compose.runtime.derivedStateOf {
                PhotoWallViewportEngine.cullVisibleItems(
                    validItems, viewportWDp, viewportHDp,
                    canvasOffset.x / density.density, canvasOffset.y / density.density,
                    canvasScale, draggingId = draggingId
                )
            }
        }
        val nextZ by androidx.compose.runtime.rememberUpdatedState((validItems.maxOfOrNull { it.zIndex } ?: 0) + 1)
        val saveItem by androidx.compose.runtime.rememberUpdatedState(onSaveItem)

        if (photos.isEmpty()) {
            Text(
                text = "拍摄照片后，即可在${theme.label}中自由排版装饰",
                color = Color.White.copy(0.82f),
                fontSize = 14.sp,
                modifier = Modifier.align(Alignment.Center)
            )
        } else if (validItems.isEmpty() && isWallSeeded) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "${theme.label}已清空",
                    color = Color.White.copy(0.85f),
                    fontSize = 14.sp
                )
                LiquidGlassSurface(
                    modifier = Modifier.clickable {
                        val initialItems = photos.take(18).mapIndexed { idx, rec ->
                            PhotoWallViewportEngine.generateDefaultItem(rec.id, idx, theme)
                        }
                        onSeedWall(initialItems, true)
                    },
                    shape = CircleShape,
                    darkStyle = false
                ) {
                    Text(
                        text = "自动铺入最近照片",
                        color = FlowCamColors.ShutterAmber,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
                    )
                }
            }
        } else {
            Box(Modifier.fillMaxSize()) {
                visibleItems.forEach { item ->
                    val record = photoMap[item.photoRecordId] ?: return@forEach
                    androidx.compose.runtime.key(item.itemId) {
                        val current by androidx.compose.runtime.rememberUpdatedState(item)
                        val isSelected = item.itemId == selectedItemId
                        var dragDelta by remember(item.itemId, item.offsetX, item.offsetY) { mutableStateOf(Offset.Zero) }
                        val deco = PhotoWallDecoration.fromName(item.decorationType)
                        val dateLabel = remember(record.createdAtEpochMs) {
                            Instant.ofEpochMilli(record.createdAtEpochMs)
                                .atZone(ZoneId.systemDefault())
                                .toLocalDate()
                                .toString()
                        }

                        Box(
                            modifier = Modifier
                                .offset {
                                    val delta = canvasOffset + dragDelta
                                    val factor = canvasScale * density.density
                                    IntOffset((item.offsetX * factor + delta.x).roundToInt(), (item.offsetY * factor + delta.y).roundToInt())
                                }
                                .zIndex(if (isSelected) 999f else item.zIndex.toFloat())
                                .graphicsLayer {
                                    scaleX = item.scale * canvasScale
                                    scaleY = item.scale * canvasScale
                                    rotationZ = item.rotationDegrees
                                }
                                .pointerInput(item.itemId) {
                                    var raisedZ = 0
                                    detectDragGestures(
                                        onDragStart = {
                                            draggingId = current.itemId
                                            selectedItemId = current.itemId
                                            raisedZ = nextZ
                                        },
                                        onDragEnd = {
                                            val delta = dragDelta / (density.density * canvasScale)
                                            saveItem(current.copy(offsetX = current.offsetX + delta.x,
                                                offsetY = current.offsetY + delta.y, zIndex = raisedZ))
                                            dragDelta = Offset.Zero
                                            draggingId = null
                                        },
                                        onDragCancel = {
                                            dragDelta = Offset.Zero
                                            draggingId = null
                                        }
                                    ) { change, amount ->
                                        change.consume()
                                        dragDelta += amount
                                    }
                                }
                                .clickable {
                                    selectedItemId = item.itemId
                                    val topZ = (validItems.maxOfOrNull { it.zIndex } ?: 0) + 1
                                    onSaveItem(item.copy(zIndex = topZ))
                                }
                        ) {
                            val w = minOf(PhotoWallViewportEngine.BASE_CARD_WIDTH_DP,
                                PhotoWallViewportEngine.BASE_CARD_HEIGHT_DP * record.displayRatio)
                            val insetY = (PhotoWallViewportEngine.BASE_CARD_HEIGHT_DP - w / record.displayRatio) / 2
                            val insetX = (PhotoWallViewportEngine.BASE_CARD_WIDTH_DP - w) / 2
                            Box(Modifier.width(PhotoWallViewportEngine.BASE_CARD_WIDTH_DP.dp)
                                .height(PhotoWallViewportEngine.BASE_CARD_HEIGHT_DP.dp), contentAlignment = Alignment.Center) {
                                androidx.compose.runtime.key(record) {
                                    FramedPhotoImage(record.mediaStoreUri, Modifier.width(w.dp).height((w / record.displayRatio).dp)
                                        .then(if (isSelected) Modifier.border(2.dp, FlowCamColors.ShutterAmber) else Modifier))
                                }
                            }

                            // 顶部物理装饰件（和纸胶带 / 复古图钉 / 便签条）
                            when (deco) {
                                PhotoWallDecoration.MASKING_TAPE -> {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopCenter)
                                            .offset(y = (insetY - 7).dp)
                                            .rotate(-6f)
                                            .size(width = 48.dp, height = 14.dp)
                                            .background(Color(0xB8EEDB9E), RoundedCornerShape(2.dp))
                                    )
                                }
                                PhotoWallDecoration.PUSH_PIN -> {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopCenter)
                                            .offset(y = (insetY - 6).dp)
                                            .size(14.dp)
                                            .shadow(4.dp, CircleShape)
                                            .background(Color(0xFFD94A38), CircleShape)
                                            .border(1.5.dp, Color(0xFFFFB2A6), CircleShape)
                                    )
                                }
                                PhotoWallDecoration.STICKY_NOTE -> {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .offset(x = (8 - insetX).dp, y = (8 - insetY).dp)
                                            .rotate(4f)
                                            .shadow(4.dp, RoundedCornerShape(2.dp))
                                            .background(Color(0xFFFFF0A8), RoundedCornerShape(2.dp))
                                            .padding(horizontal = 6.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            text = record.backNote.ifBlank { dateLabel }.take(10),
                                            color = Color(0xFF473A14),
                                            fontSize = 8.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                }
                                PhotoWallDecoration.NONE -> Unit
                            }
                        }
                    }
                }
            }
        }

        // 右上角画布操作（复位视角 / 添加未上墙照片 / 导出照片墙图片）
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (canvasScale != 1.0f || canvasOffset != Offset.Zero) {
                LiquidGlassSurface(
                    modifier = Modifier.clickable {
                        canvasScale = 1.0f
                        canvasOffset = Offset.Zero
                    },
                    shape = CircleShape,
                    darkStyle = false
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Rounded.CenterFocusStrong, "复位视角", Modifier.size(15.dp), tint = Color.White)
                        Text("复位", color = Color.White, fontSize = 11.sp)
                    }
                }
            }
            val unplaced = remember(photos, validItems) {
                val placed = validItems.mapTo(hashSetOf()) { it.photoRecordId }
                photos.firstOrNull { it.id !in placed }
            }
            if (unplaced != null) {
                LiquidGlassSurface(
                    modifier = Modifier.clickable {
                        val nextIdx = validItems.size
                        val created = PhotoWallViewportEngine.generateDefaultItem(unplaced.id, nextIdx, theme)
                        onSaveItem(created)
                        selectedItemId = created.itemId
                    },
                    shape = CircleShape,
                    darkStyle = false
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Rounded.Add, "贴上照片", Modifier.size(15.dp), tint = Color.White)
                        Text("贴入照片", color = Color.White, fontSize = 11.sp)
                    }
                }
            }

            if (validItems.isNotEmpty()) {
                LiquidGlassSurface(
                    modifier = Modifier.clickable(enabled = !exporting) {
                        exporting = true
                        scope.launch {
                            val result = exportPhotoWallBitmap(context, theme, validItems, photoMap)
                            exporting = false
                            val savedUri = result.savedUri
                            if (savedUri != null) {
                                onWallExported(savedUri, theme)
                                val msg = if (result.truncated) {
                                    "已导出前 ${result.exportedCount} 张（共 ${result.totalCount} 张，超出上限已截断）并入册"
                                } else {
                                    "照片墙（${result.exportedCount} 张）已导出至 Pictures/FlowCam 并入册"
                                }
                                onExportNotice(msg)
                            } else {
                                onExportNotice("照片墙导出失败，请检查存储空间后重试")
                            }
                        }
                    },
                    shape = CircleShape,
                    darkStyle = false
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Rounded.Download, "导出照片墙", Modifier.size(15.dp), tint = FlowCamColors.ShutterAmber)
                        Text(if (exporting) "导出中" else "导出墙面", color = FlowCamColors.ShutterAmber, fontSize = 11.sp)
                    }
                }
            }
        }

        // 底部选中卡片精修工具条（旋转 / 缩放 / 装饰 / 移出墙面）
        selectedItem?.let { item ->
            LiquidGlassSurface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp, start = 14.dp, end = 14.dp),
                shape = CircleShape
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    WallToolIcon(Icons.AutoMirrored.Rounded.RotateLeft, "左旋") {
                        onSaveItem(item.copy(rotationDegrees = item.rotationDegrees - 12f))
                    }
                    WallToolIcon(Icons.AutoMirrored.Rounded.RotateRight, "右旋") {
                        onSaveItem(item.copy(rotationDegrees = item.rotationDegrees + 12f))
                    }
                    WallToolIcon(Icons.Rounded.ZoomOut, "缩小") {
                        onSaveItem(item.copy(scale = (item.scale - 0.12f).coerceIn(0.6f, 1.8f)))
                    }
                    WallToolIcon(Icons.Rounded.ZoomIn, "放大") {
                        onSaveItem(item.copy(scale = (item.scale + 0.12f).coerceIn(0.6f, 1.8f)))
                    }
                    WallToolIcon(Icons.Rounded.PushPin, "切换胶带图钉") {
                        val all = PhotoWallDecoration.entries
                        val cur = PhotoWallDecoration.fromName(item.decorationType)
                        val next = all[(all.indexOf(cur) + 1) % all.size]
                        onSaveItem(item.copy(decorationType = next.name))
                    }
                    WallToolIcon(Icons.Rounded.DeleteOutline, "移出墙面") {
                        selectedItemId = null
                        onRemoveItem(item.itemId)
                    }
                }
            }
        }
    }
}

@Composable
private fun WallToolIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(Color.White.copy(0.12f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, label, Modifier.size(18.dp), tint = Color.White)
    }
}

private data class PhotoWallExportResult(
    val savedUri: Uri?,
    val exportedCount: Int,
    val totalCount: Int,
    val truncated: Boolean
)

/** 按当前排版包围盒动态计算画布尺寸，将照片墙渲染为高清 JPEG 保存到 MediaStore 并返回 URI */
private suspend fun exportPhotoWallBitmap(
    context: Context,
    theme: PhotoWallTheme,
    items: List<PhotoWallItemEntity>,
    photoMap: Map<String, PhotoRecordEntity>
): PhotoWallExportResult = withContext(Dispatchers.IO) {
    val bounds = PhotoWallViewportEngine.computeExportBounds(items)
    val uri = runCatching {
        val bmp = Bitmap.createBitmap(bounds.canvasWidthPx, bounds.canvasHeightPx, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bmp)
        canvas.drawColor(
            if (theme == PhotoWallTheme.CORKBOARD) AndroidColor.rgb(126, 86, 51)
            else AndroidColor.rgb(24, 27, 35)
        )

        val scaleFactor = bounds.scalePxPerDp
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.argb(80, 0, 0, 0) }
        val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.rgb(217, 74, 56) }
        val tapePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.argb(185, 238, 219, 158) }

        items.take(bounds.exportedCount).forEach { item ->
            val record = photoMap[item.photoRecordId] ?: error("照片墙源图不可用")
            val thumb = ThumbnailMemoryCache.loadSync(context.contentResolver, record.mediaStoreUri, 480)
                ?: error("照片墙源图不可用")
            val ratio = thumb.width.toFloat() / thumb.height
            val cardW = minOf(PhotoWallViewportEngine.BASE_CARD_WIDTH_DP, PhotoWallViewportEngine.BASE_CARD_HEIGHT_DP * ratio) * 3f
            val cardH = cardW / ratio
            val cx = (item.offsetX + PhotoWallViewportEngine.BASE_CARD_WIDTH_DP * 0.5f - bounds.minX) * scaleFactor
            val cy = (item.offsetY + PhotoWallViewportEngine.BASE_CARD_HEIGHT_DP * 0.5f - bounds.minY) * scaleFactor

            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(item.rotationDegrees)
            // 按设计基准统一缩放纸片、图钉、胶带和阴影，远距离布局也不会留下超大装饰。
            val factor = scaleFactor * item.scale.coerceIn(0.4f, 3f) / 3f
            canvas.scale(factor, factor)
            canvas.drawRoundRect(
                RectF(-cardW / 2 + 8f, -cardH / 2 + 12f, cardW / 2 + 8f, cardH / 2 + 12f),
                10f, 10f, shadowPaint
            )
            val imgRect = RectF(-cardW / 2, -cardH / 2, cardW / 2, cardH / 2)
            canvas.drawBitmap(thumb, null, imgRect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))

            when (PhotoWallDecoration.fromName(item.decorationType)) {
                PhotoWallDecoration.PUSH_PIN -> canvas.drawCircle(0f, -cardH / 2 + 10f, 16f, pinPaint)
                PhotoWallDecoration.MASKING_TAPE -> {
                    canvas.drawRect(-cardW * 0.2f, -cardH / 2 - 14f, cardW * 0.2f, -cardH / 2 + 16f, tapePaint)
                }
                else -> Unit
            }
            canvas.restore()
        }

        val ts = Instant.now().atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS"))
        val resolver = context.applicationContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "FLOWCAM_WALL_${theme.wallKey}_$ts.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FlowCam")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val outUri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(outUri)).use { out ->
                check(bmp.compress(Bitmap.CompressFormat.JPEG, 92, out))
            }
            check(resolver.update(outUri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1)
        } catch (t: Throwable) {
            runCatching { resolver.delete(outUri, null, null) }
            throw t
        } finally {
            bmp.recycle()
        }
        outUri
    }.getOrNull()

    PhotoWallExportResult(
        savedUri = uri,
        exportedCount = bounds.exportedCount,
        totalCount = bounds.totalCount,
        truncated = bounds.truncated
    )
}
