package com.flowcam.feature.coverflow

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.FlipCameraAndroid
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.flowcam.core.designsystem.components.LiquidGlassCircleButton
import com.flowcam.core.designsystem.components.LiquidGlassSurface
import com.flowcam.core.designsystem.components.FramedPhotoImage
import com.flowcam.core.designsystem.components.PolaroidBackContent
import com.flowcam.core.designsystem.components.PolaroidBackSurface
import com.flowcam.core.designsystem.components.ZoomablePrint
import com.flowcam.core.designsystem.components.PrintBackdrop
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.flowcam.core.designsystem.theme.FlowCamColors
import kotlin.math.abs

/**
 * 第七阶段：横屏全屏沉浸式 3D Cover Flow 拍立得相纸浏览器。
 * - 自动切至横屏全屏（支持一键切换横竖屏，离开时自动恢复竖屏）；
 * - 支持经典封面流 / 纵深排列 / 扇形排列三种 3D 透视布局；
 * - 惯性滑动 + 自动吸附 + 切页轻微触觉反馈；
 * - 点击缩放查看 + 3D 翻转相纸背面备注 + 依当前相纸生成模糊背景和主色渐变。
 */
@Composable
fun CoverFlowScreen(
    photos: List<CoverFlowPhotoItem>,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    initialIndex: Int = 0
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    var preferLandscape by rememberSaveable { mutableStateOf(true) }
    var layoutModeName by rememberSaveable { mutableStateOf(CoverFlowLayoutMode.CLASSIC.name) }
    val layoutMode = CoverFlowLayoutMode.entries.find { it.name == layoutModeName } ?: CoverFlowLayoutMode.CLASSIC
    var flippedId by remember { mutableStateOf<String?>(null) }
    var zoomedItem by remember { mutableStateOf<CoverFlowPhotoItem?>(null) }

    // 拆分方向切换与离开恢复副作用：切换 preferLandscape 不触发 onDispose 回弹竖屏，仅真正退出 Cover Flow 时恢复竖屏
    LaunchedEffect(activity, preferLandscape) {
        val target = if (preferLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        if (activity != null && activity.requestedOrientation != target) {
            activity.requestedOrientation = target
        }
    }
    DisposableEffect(activity) {
        onDispose {
            if (activity != null && !activity.isChangingConfigurations &&
                activity.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            ) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }
    }

    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, (photos.size - 1).coerceAtLeast(0)),
        pageCount = { photos.size }
    )

    val currentItem = photos.getOrNull(pagerState.currentPage)

    // 切页时轻微触觉反馈 + 重置翻面状态
    LaunchedEffect(pagerState.currentPage) {
        if (photos.isNotEmpty()) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        flippedId = null
    }

    val scope = rememberCoroutineScope()
    val few = photos.size <= 3
    val bars by animateFloatAsState(if (pagerState.isScrollInProgress || zoomedItem != null) 0f else 1f, label = "控制栏")
    BoxWithConstraints(modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        currentItem?.let { PrintBackdrop(it.mediaStoreUri) }
        val side = few && maxWidth > 560.dp && maxWidth > maxHeight
        val availableHeight = (maxHeight - 64.dp - 60.dp - 16.dp).coerceAtLeast(1.dp)
        val maxCard = maxWidth * (if (side) .57f else if (few) .88f else .68f)
        val widest = remember(photos) { photos.maxOfOrNull { it.ratio } ?: 1f }
        val cardWidth = minOf(maxCard, availableHeight * widest)
        // 固定预留两栏，淡出时不改变分页尺寸。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter).height(64.dp).graphicsLayer { alpha = bars }
                .padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LiquidGlassCircleButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "退出 3D Cover Flow",
                    size = 42.dp,
                    onClick = onExit
                )
                Column {
                    Text(
                        text = if (photos.isEmpty()) "暂无照片" else "${pagerState.currentPage + 1} / ${photos.size}",
                        color = Color.White.copy(0.72f),
                        fontSize = 11.sp
                    )
                }
            }

            // 三种 3D 排列模式切换胶囊
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(layoutMode.label, color = Color.White.copy(if (few) .68f else 1f), fontSize = 12.sp,
                    modifier = Modifier.clickable {
                        val modes = CoverFlowLayoutMode.entries
                        layoutModeName = modes[(layoutMode.ordinal + 1) % modes.size].name
                    }.padding(10.dp))
                LiquidGlassCircleButton(
                    icon = Icons.Rounded.ScreenRotation,
                    contentDescription = "切换横竖屏",
                    size = 38.dp,
                    onClick = { preferLandscape = !preferLandscape }
                )
            }
        }

        if (photos.isEmpty()) {
            Text(
                text = "还没有拍立得相纸，返回相机拍下第一张吧",
                color = Color.White.copy(0.8f),
                fontSize = 14.sp,
                modifier = Modifier.align(Alignment.Center)
            )
        } else {
            HorizontalPager(
                state = pagerState,
                pageSize = PageSize.Fixed(cardWidth),
                contentPadding = PaddingValues(horizontal = (maxWidth - cardWidth) / 2),
                pageSpacing = if (side) maxWidth - cardWidth else -(cardWidth * .09f),
                key = { photos[it].id },
                beyondViewportPageCount = 2,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(availableHeight)
                    .align(Alignment.Center)
            ) { page ->
                val item = photos[page]
                val pageDistance = pagerState.currentPage - page
                val isCenter = pageDistance == 0
                val isFlipped = flippedId == item.id
                val flipAngle by animateFloatAsState(
                    targetValue = if (isFlipped) 180f else 0f,
                    animationSpec = spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow),
                    label = "coverFlip"
                )

                val showFront by remember { derivedStateOf { flipAngle <= 90f } }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        // 层级只在整页切换时变化，帧间的偏移仅重绘图层。
                        .zIndex(10f - abs(pageDistance))
                        .graphicsLayer {
                            val rawOffset = (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction
                            val absOffset = abs(rawOffset).coerceIn(0f, 3f)
                            val cardScale: Float
                            val rotY: Float
                            val rotZ: Float
                            val shiftY: Float
                            val shiftX: Float
                            val cardAlpha: Float

                            when (layoutMode) {
                                CoverFlowLayoutMode.CLASSIC -> {
                                    cardScale = (1f - absOffset * 0.16f).coerceIn(0.66f, 1f)
                                    rotY = (rawOffset * 42f).coerceIn(-58f, 58f)
                                    rotZ = 0f
                                    shiftY = absOffset * 10f
                                    shiftX = rawOffset * 14f
                                    cardAlpha = (1f - absOffset * 0.24f).coerceIn(0.32f, 1f)
                                }
                                CoverFlowLayoutMode.DEPTH -> {
                                    cardScale = (1f - absOffset * 0.22f).coerceIn(0.54f, 1f)
                                    rotY = (rawOffset * 14f).coerceIn(-24f, 24f)
                                    rotZ = 0f
                                    shiftY = absOffset * 18f
                                    shiftX = -rawOffset * 38f
                                    cardAlpha = (1f - absOffset * 0.30f).coerceIn(0.22f, 1f)
                                }
                                CoverFlowLayoutMode.FAN -> {
                                    cardScale = (1f - absOffset * 0.12f).coerceIn(0.74f, 1f)
                                    rotY = (rawOffset * 16f).coerceIn(-28f, 28f)
                                    rotZ = (-rawOffset * 13f).coerceIn(-30f, 30f)
                                    shiftY = absOffset * absOffset * 28f
                                    shiftX = 0f
                                    cardAlpha = (1f - absOffset * 0.18f).coerceIn(0.40f, 1f)
                                }
                            }
                            scaleX = cardScale
                            scaleY = cardScale
                            rotationY = rotY + flipAngle
                            rotationZ = rotZ
                            translationY = shiftY * density.density
                            translationX = shiftX * density.density
                            alpha = cardAlpha
                            cameraDistance = 14f * density.density
                        },
                    contentAlignment = Alignment.Center
                ) {
                    val width = minOf(cardWidth, availableHeight * item.ratio)
                    // 到中心前后共用同一解码档，屏幕尺寸变化时才重新选择。
                    val large = with(density) { maxOf(width, width / item.ratio).roundToPx() > 480 }
                    Box(Modifier.size(width, width / item.ratio).clickable {
                        if (isCenter) zoomedItem = item
                        else scope.launch { pagerState.animateScrollToPage(page) }
                    }) {
                        if (showFront) {
                            FramedPhotoImage(
                                uri = item.mediaStoreUri,
                                modifier = Modifier.fillMaxSize(),
                                large = large
                            )
                        } else {
                            // 统一纯净相纸背面查看态（反向旋转 180° 保证正向可读；全空仅展示相纸质感零文字）
                            PolaroidBackSurface(
                                content = PolaroidBackContent(
                                    caption = item.captionText,
                                    location = item.locationLabel,
                                    weather = item.weatherLabel,
                                    backNote = item.backNote
                                ),
                                paperColorHex = item.paperColorHex,
                                inkColorHex = item.inkColorHex,
                                cornerRadiusDp = item.cornerRadiusDp,
                                textureAlpha = item.textureAlpha,
                                isDarkPaper = item.isDarkPaper,
                                styleSeed = item.filmStyleId.hashCode(),
                                useMonospaceFont = item.useMonospaceFont,
                                elevationDp = 4.dp,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { rotationY = 180f }
                            )
                        }
                    }
                }
            }

            // 底部当前相纸操作条（翻转查看背面 / 放大浏览）
            currentItem?.let { item ->
                val info = listOf(item.captionText, item.dateLabel, item.filterId).filter { it.isNotBlank() }
                Text(info.joinToString(if (side) "\n" else " · "), color = Color.White,
                    maxLines = if (side) 5 else 1, fontSize = 12.sp, modifier = if (side)
                        Modifier.align(Alignment.CenterEnd).fillMaxWidth(.2f).graphicsLayer { alpha = bars }
                    else Modifier.align(Alignment.TopCenter).padding(top = 44.dp).graphicsLayer { alpha = bars })
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter).graphicsLayer { alpha = bars }
                        .padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LiquidGlassSurface(
                        modifier = Modifier.clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            flippedId = if (flippedId == item.id) null else item.id
                        },
                        shape = CircleShape,
                        darkStyle = false
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Rounded.FlipCameraAndroid, "翻转背面", Modifier.size(16.dp), tint = Color.White)
                            Text(
                                if (flippedId == item.id) "查看正面" else "翻转背面",
                                color = Color.White,
                                fontSize = 12.sp
                            )
                        }
                    }

                    LiquidGlassSurface(
                        modifier = Modifier.clickable { zoomedItem = item },
                        shape = CircleShape,
                        darkStyle = false
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Rounded.ZoomIn, "放大浏览", Modifier.size(16.dp), tint = FlowCamColors.ShutterAmber)
                            Text("放大查看", color = FlowCamColors.ShutterAmber, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // 双指缩放放大弹层
        zoomedItem?.let { item ->
            androidx.activity.compose.BackHandler { zoomedItem = null }
            Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
                detectTapGestures { /* 消费空白区域点击，关闭仅走明确入口 */ }
            }) {
                ZoomablePrint(item.mediaStoreUri, item.ratio, Modifier.fillMaxSize())
                LiquidGlassCircleButton(Icons.AutoMirrored.Rounded.ArrowBack, "关闭放大",
                    { zoomedItem = null }, modifier = Modifier.padding(12.dp))
            }
        }
    }
}
