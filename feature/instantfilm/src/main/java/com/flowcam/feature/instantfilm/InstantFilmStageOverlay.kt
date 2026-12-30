package com.flowcam.feature.instantfilm

import androidx.compose.ui.graphics.nativeCanvas
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FlipCameraAndroid
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asComposeColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flowcam.core.animation.FlowCamMotion
import com.flowcam.core.animation.MechanicalSoundEffect
import com.flowcam.core.animation.MechanicalSoundEngine
import com.flowcam.core.common.ColorOSFluidCloudAdapter
import com.flowcam.core.common.DevelopingKeepAliveService
import com.flowcam.core.common.FlowCamState
import com.flowcam.core.designsystem.components.LiquidGlassCircleButton
import com.flowcam.core.designsystem.components.LiquidGlassSurface
import com.flowcam.core.designsystem.components.PolaroidBackContent
import com.flowcam.core.designsystem.components.PolaroidBackSurface
import com.flowcam.core.designsystem.theme.FlowCamColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** FSM 只记单向推进的十分位，弹簧过冲回摆或前后台切换均不重复分发。 */
internal class FilmProgressReporter(initial: Float, private val emit: (Float) -> Unit) {
    private var bucket = (initial * 10).toInt()

    fun update(progress: Float) {
        val next = (progress.coerceIn(0f, 1f) * 10).toInt()
        if (next > bucket) {
            bucket = next
            emit(next / 10f)
        }
    }
}

private fun slideProgress(p: Float) = ((p - 0.16f) / 0.66f).coerceIn(0f, 1f)
private fun detachProgress(p: Float) = ((p - 0.82f) / 0.18f).coerceIn(0f, 1f)

/**
 * 第六阶段：完整拍立得机械吐片 → 真实化学显影 → 3D 翻面编辑/选纸/高清导出的全流程覆盖层。
 *
 * 严格实现物理层级与阶段：
 * - Ejecting(0.00..0.15)：黑色物理出片口展开 + 滚轴电机启动声 + 微震动
 * - Ejecting(0.15..0.80)：白色/风格相纸在出片口 clipToBounds 遮罩内逐段滑出（永不穿透机身）
 * - Ejecting(0.80..1.00)：相纸脱离出片口 + 阻尼惯性 3D 透视摆动平稳悬停于中央
 * - Developing：3s/8s/15s/30s 真实图像参数显影 + 乳白药膜径向消退（支持随时跳过）
 * - Reviewing：支持拖动缩放、3D 翻转查看背面、编辑配文/地点/天气/背面备注、切换 8 款相纸、导出高清 PNG 及分享
 */
@Composable
fun InstantFilmStageOverlay(
    pill: com.flowcam.core.designsystem.theme.PillGeometry,
    camState: FlowCamState,
    session: InstantFilmSession,
    animationsEnabled: Boolean,
    animationSpeed: Float,
    developingSeconds: Int,
    hapticsEnabled: Boolean,
    soundEnabled: Boolean,
    soundEngine: MechanicalSoundEngine,
    showFluidCloudPrompt: Boolean = false,
    onRequestFluidCloudAuth: () -> Unit = {},
    onDismissFluidCloudPrompt: () -> Unit = {},
    onEjectionProgress: (Float) -> Unit,
    onEjectionFinished: () -> Unit,
    onDevelopmentProgress: (Float) -> Unit,
    onDevelopmentFinished: () -> Unit,
    onUpdateSession: (InstantFilmSession) -> Unit,
    onPersistMetadata: (InstantFilmSession) -> Unit,
    onExportedPrintSaved: (InstantFilmSession, Uri) -> Unit = { _, _ -> },
    onExportedNotice: (String) -> Unit,
    onReturnToPreview: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val isEjecting = camState is FlowCamState.Ejecting
    val isDeveloping = camState is FlowCamState.Developing
    val isReviewing = camState is FlowCamState.Reviewing

    // 异步解码缩略/预览 Bitmap（不在主线程做像素循环）
    var previewBitmap by remember(session.savedMediaUri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(session.savedMediaUri) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val uri = Uri.parse(session.savedMediaUri)
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val maxEdge = 1080
                    val largest = maxOf(info.size.width, info.size.height)
                    if (largest > maxEdge) {
                        val s = maxEdge.toFloat() / largest.toFloat()
                        decoder.setTargetSize((info.size.width * s).roundToInt(), (info.size.height * s).roundToInt())
                    }
                }
            }.getOrNull()
        }
        previewBitmap = loaded
    }

    // 机械吐片动画进度（0..1）
    val ejectAnim = remember(session.captureId) { Animatable(0f) }
    // 显影动画进度（0..1）
    val devAnim = remember(session.captureId) { Animatable(0f) }

    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    // 阶段内由本地动画推进；FSM 进度和导出 URI 更新不能重新启动机械动画。
    LaunchedEffect(camState::class, session.captureId, animationsEnabled, animationSpeed) {
        when (camState) {
            is FlowCamState.Ejecting -> {
                val reporter = FilmProgressReporter(camState.progress, onEjectionProgress)
                if (!animationsEnabled) {
                    ejectAnim.snapTo(1f)
                    onEjectionProgress(1f)
                    onEjectionFinished()
                    return@LaunchedEffect
                }
                // 阶段二：机械启动与出片口打开 (0 -> 0.16)
                soundEngine.play(MechanicalSoundEffect.MECHANICAL_ROLLER, soundEnabled)
                if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                ejectAnim.animateTo(
                    targetValue = 0.16f,
                    animationSpec = tween((320f / animationSpeed.coerceIn(0.5f, 2f)).toInt())
                ) {
                    reporter.update(value)
                }

                // 阶段三：相纸非线性摩擦滑出 (0.16 -> 0.82)
                soundEngine.play(MechanicalSoundEffect.PAPER_FRICTION, soundEnabled)
                var lastTickBucket = 0
                ejectAnim.animateTo(
                    targetValue = 0.82f,
                    animationSpec = FlowCamMotion.filmEjectTween(false, animationSpeed)
                ) {
                    reporter.update(value)
                    val bucket = ((value - 0.16f) * 10f).toInt()
                    if (bucket > lastTickBucket && hapticsEnabled) {
                        lastTickBucket = bucket
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                }

                // 阶段四：脱离出片口与惯性微摆 (0.82 -> 1.0)
                soundEngine.play(MechanicalSoundEffect.PAPER_DETACH, soundEnabled)
                if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                ejectAnim.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(dampingRatio = 0.72f, stiffness = 220f)
                ) {
                    reporter.update(value)
                }
                onEjectionFinished()
            }

            is FlowCamState.Developing -> {
                val reporter = FilmProgressReporter(camState.progress, onDevelopmentProgress)
                if (!animationsEnabled) {
                    devAnim.snapTo(1f)
                    onDevelopmentProgress(1f)
                    DevelopingKeepAliveService.stop(context, postCompleted = false)
                    onDevelopmentFinished()
                    return@LaunchedEffect
                }
                val totalMs = ((developingSeconds.coerceIn(3, 30) * 1000f) / animationSpeed.coerceIn(0.5f, 2f)).toInt()
                // 锁屏/后台时 Compose 帧钟可能暂停，显影按单调时钟推进；切后台时按需拉起 shortService 保活并更新进度。
                val start = android.os.SystemClock.elapsedRealtime() - (totalMs * camState.progress).toLong()
                var bucket = -1
                var completedInBackground = false
                try {
                    while (true) {
                        val p = ((android.os.SystemClock.elapsedRealtime() - start) / totalMs.toFloat()).coerceIn(0f, 1f)
                        devAnim.snapTo(p)
                        reporter.update(p)
                        val background = !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
                        if (p >= 1f) {
                            completedInBackground = background
                            break
                        }
                        val next = if (background) (p * 10).toInt() else -1
                        if (next != bucket) {
                            if (background) {
                                DevelopingKeepAliveService.startOrUpdate(context, (100 * p).toInt(), session.filterName)
                            } else {
                                DevelopingKeepAliveService.stop(context, postCompleted = false)
                            }
                            bucket = next
                        }
                        kotlinx.coroutines.delay(if (background) 150L else 16L)
                    }
                } finally {
                    // 后台完成时发一条可自动消失的 100% 终态通知，前台完成或跳过则直接清理
                    DevelopingKeepAliveService.stop(
                        context = context,
                        postCompleted = completedInBackground,
                        filterName = session.filterName
                    )
                }
                onDevelopmentFinished()
            }

            is FlowCamState.Reviewing -> {
                ejectAnim.snapTo(1f)
                devAnim.snapTo(1f)
            }

            else -> Unit
        }
    }

    // 阶段六交互状态：拖动、缩放、3D 翻转（查/编分离）与导出/分享进行中
    var flipped by remember(session.captureId) { mutableStateOf(false) }
    var editingBack by remember(session.captureId) { mutableStateOf(false) }
    var cardScale by remember(session.captureId) { mutableFloatStateOf(1f) }
    var cardOffset by remember(session.captureId) { mutableStateOf(Offset.Zero) }
    var exporting by remember(session.captureId) { mutableStateOf(false) }
    var sharing by remember(session.captureId) { mutableStateOf(false) }

    val flipDegrees by animateFloatAsState(
        targetValue = if (flipped) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow),
        label = "polaroidFlip"
    )

    // 在图层、绘制和独立百分比组件中读取动画值，避免外层随显示帧重组。
    val ejectProgress = { if (isEjecting) ejectAnim.value.coerceIn(0f, 1f) else 1f }
    val devProgress = { if (isReviewing) 1f else if (isDeveloping) devAnim.value.coerceIn(0f, 1f) else 0f }
    val style = InstantFilmCatalog.findById(session.styleId)

    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier = modifier.fillMaxSize().background(Color(0xD6080B10))
    ) {
        val viewportHeight = maxHeight
        val viewportWidth = maxWidth
        val centerShift = pill.left + pill.width / 2 - maxWidth.value / 2
        Box(Modifier.graphicsLayer {
            translationX = pill.left.dp.toPx()
            translationY = pill.top.dp.toPx()
        }.width(pill.width.dp).height(pill.height.dp).background(Color.Black, CircleShape))
        // 顶部状态栏（阶段提示 + 跳过动画 / 关闭返回）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(start = 18.dp, end = 18.dp, top = (pill.bottom + 10f).dp).graphicsLayer { translationY = if (isEjecting) viewportHeight.toPx() - 130.dp.toPx() else 0f },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            LiquidGlassSurface(shape = CircleShape, darkStyle = false) {
                val label = when {
                    isEjecting -> "机械出片中"
                    isDeveloping -> "相纸显影中"
                    flipped && editingBack -> "相纸背面 · 编辑配文与备注"
                    flipped -> "相纸背面 · 纯净查看"
                    else -> "${style.displayName} · 拖动/缩放/翻转"
                }
                FilmStageLabel(label, when {
                    isEjecting -> ejectProgress
                    isDeveloping -> devProgress
                    else -> null
                })
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isEjecting || isDeveloping) {
                    LiquidGlassSurface(
                        modifier = Modifier.clickable {
                            DevelopingKeepAliveService.stop(context, postCompleted = false)
                            if (isEjecting) onEjectionFinished()
                            onDevelopmentFinished()
                        },
                        shape = CircleShape,
                        darkStyle = false
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.FastForward, "跳过动画", Modifier.size(15.dp), tint = FlowCamColors.ShutterAmber)
                            Text("跳过", color = FlowCamColors.ShutterAmber, fontSize = 12.sp)
                        }
                    }
                }
                LiquidGlassCircleButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "返回取景器",
                    size = 42.dp,
                    hapticEnabled = hapticsEnabled,
                    onClick = {
                        DevelopingKeepAliveService.stop(context, postCompleted = false)
                        onPersistMetadata(session)
                        onReturnToPreview()
                    }
                )
            }
        }

        // 相纸顶边先固定在胶囊下沿，完全滑出后再移向中央，切换显影时保持同一位置。
        Column(
            modifier = Modifier.fillMaxWidth().align(Alignment.Center).graphicsLayer {
                val detach = detachProgress(ejectProgress())
                translationY = (pill.bottom.dp.toPx() - (viewportHeight.toPx() - size.height) / 2) * (1 - detach)
                translationX = centerShift.dp.toPx() * (1 - detach)
            },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 短屏和竖幅相纸优先留出上下操作区，并且脱离与显影使用同一宽度。
            val imageRatio = session.aspectRatioFloat.coerceAtLeast(.25f)
            val cardRatio = (1f + 2f * style.borderWidthRatio) /
                (1f / imageRatio + style.borderWidthRatio + style.bottomChinRatio)
            val cardWidthFraction = minOf(.70f,
                (viewportHeight.value - 222f) * cardRatio / viewportWidth.value).coerceAtLeast(.36f)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { clip = isEjecting && ejectProgress() < 0.82f },
                contentAlignment = Alignment.TopCenter
            ) {
                val cardModifier = Modifier
                    .fillMaxWidth(cardWidthFraction)
                    .graphicsLayer {
                        val progress = ejectProgress()
                        val slideOffsetY = -size.height * (1f - slideProgress(progress))
                        val detach = detachProgress(progress)
                        translationY = slideOffsetY + if (isReviewing) cardOffset.y else 0f
                        translationX = if (isReviewing) cardOffset.x else 0f
                        scaleX = if (isReviewing) cardScale else 1f
                        scaleY = if (isReviewing) cardScale else 1f
                        rotationZ = sin(detach * PI * 2.5).toFloat() * (1f - detach) * 4.5f
                        rotationX = sin(detach * PI * 1.5).toFloat() * (1f - detach) * 12f
                        rotationY = flipDegrees
                        cameraDistance = 14f * density.density
                    }
                    .then(
                        if (isReviewing && !flipped) {
                            Modifier.pointerInput(session.captureId) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    cardScale = (cardScale * zoom).coerceIn(0.85f, 2.4f)
                                    cardOffset = Offset(
                                        (cardOffset.x + pan.x).coerceIn(-220f, 220f),
                                        (cardOffset.y + pan.y).coerceIn(-240f, 240f)
                                    )
                                }
                            }
                        } else {
                            Modifier
                        }
                    )

                if (flipDegrees <= 90f) {
                    UnframedPhotoPrint(
                        style = style,
                        session = session,
                        bitmap = previewBitmap,
                        developingProgress = devProgress,
                        ejectProgress = ejectProgress,
                        modifier = cardModifier
                    )
                } else if (editingBack) {
                    PolaroidBackEditorCard(
                        style = style,
                        session = session,
                        elevationDp = 24.dp,
                        onUpdateSession = onUpdateSession,
                        modifier = cardModifier.graphicsLayer { rotationY = 180f }
                    )
                } else {
                    PolaroidBackSurface(
                        content = PolaroidBackContent(
                            caption = session.metadata.caption,
                            location = session.metadata.locationText,
                            weather = session.metadata.weatherText,
                            backNote = session.metadata.backNote
                        ),
                        paperColorHex = style.paperColorHex,
                        inkColorHex = style.inkColorHex,
                        cornerRadiusDp = style.cornerRadiusDp,
                        textureAlpha = style.textureAlpha,
                        isDarkPaper = style.isDarkPaper,
                        styleSeed = style.id.hashCode(),
                        useMonospaceFont = session.metadata.useMonospaceFont,
                        elevationDp = 24.dp,
                        modifier = cardModifier
                            .aspectRatio(cardRatio.coerceIn(0.45f, 1.8f))
                            .graphicsLayer { rotationY = 180f }
                    )
                }
            }
        }

        // 首次显影非阻塞授权引导条：仅在未授权且首次显影时展示，绝不打断拍摄或显影动画
        if (isDeveloping && showFluidCloudPrompt) {
            LiquidGlassSurface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 18.dp, vertical = 22.dp),
                shape = RoundedCornerShape(22.dp),
                darkStyle = false
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "开启显影通知与实时更新，切后台也能看显影进度",
                        color = Color.White,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f).padding(end = 10.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "暂不",
                            color = Color.White.copy(0.68f),
                            fontSize = 12.sp,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable(onClick = onDismissFluidCloudPrompt)
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                        Text(
                            text = "去开启",
                            color = Color.Black,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(FlowCamColors.ShutterAmber)
                                .clickable(onClick = onRequestFluidCloudAuth)
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        // 底部交互栏（阶段六 Reviewing 专属：8 款相纸选择 + 翻转 / 导出高清 PNG / 分享 / 继续拍摄）
        if (isReviewing) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // 8 套原创相纸风格选择条
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(InstantFilmCatalog.styles, key = { it.id }) { item ->
                        val selected = item.id == session.styleId
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (selected) FlowCamColors.ShutterAmber else Color(0x66161B26))
                                .border(
                                    1.dp,
                                    if (selected) Color.White else Color.White.copy(0.24f),
                                    CircleShape
                                )
                                .clickable {
                                    if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onUpdateSession(session.copy(styleId = item.id, hasUserEdits = true))
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(Color(item.paperColorHex))
                                    .border(0.8.dp, Color.Black.copy(0.3f), CircleShape)
                            )
                            Text(
                                text = item.displayName,
                                color = if (selected) Color.Black else Color.White,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                }

                // 翻转、高清 PNG 导出、分享、完成按钮
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ReviewActionPill(
                        icon = Icons.Rounded.FlipCameraAndroid,
                        label = if (flipped) "看正面" else "翻面查看",
                        onClick = {
                            soundEngine.play(MechanicalSoundEffect.PAPER_FLIP, soundEnabled)
                            if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            flipped = !flipped
                            if (!flipped) editingBack = false
                        }
                    )
                    if (flipped) {
                        ReviewActionPill(
                            icon = Icons.Rounded.Edit,
                            label = if (editingBack) "完成编辑" else "编辑背面",
                            highlight = editingBack,
                            onClick = { editingBack = !editingBack }
                        )
                    }
                    val highResBusy = session.isExportingHighRes
                    val missingUnframedSource = session.unframedHighResUri.isNullOrBlank()
                    val canShareFramedDirect = !session.hasUserEdits &&
                        !session.framedMediaUri.isNullOrBlank() &&
                        session.framedMediaUri.startsWith("content://")
                    val shareUnavailable = !canShareFramedDirect && missingUnframedSource
                    ReviewActionPill(
                        icon = Icons.Rounded.Download,
                        label = when {
                            flipped -> if (exporting) "导出中..." else "导出背面"
                            highResBusy -> "保存中..."
                            missingUnframedSource -> "高清源不可用"
                            exporting -> "导出中..."
                            else -> "导出PNG"
                        },
                        enabled = if (flipped) !exporting && !sharing
                            else !highResBusy && !missingUnframedSource && !exporting && !sharing,
                        onClick = {
                            exporting = true
                            scope.launch {
                                onPersistMetadata(session)
                                val res = if (flipped) {
                                    InstantFilmExporter.exportBackPrint(context, session)
                                } else {
                                    InstantFilmExporter.exportFramedPrint(context, session, asPng = true)
                                }
                                exporting = false
                                res.onSuccess { uri ->
                                    onExportedPrintSaved(session, uri)
                                    onExportedNotice(
                                        if (flipped) "已导出纯净背面 PNG 至 Pictures/FlowCam 并入册"
                                        else "已导出高清相纸 PNG 至 Pictures/FlowCam 并入册"
                                    )
                                }.onFailure {
                                    onExportedNotice("相纸导出失败，请检查存储空间")
                                }
                            }
                        }
                    )
                    ReviewActionPill(
                        icon = Icons.Rounded.Share,
                        label = when {
                            highResBusy -> "保存中..."
                            shareUnavailable -> "高清源不可用"
                            sharing -> "准备中..."
                            else -> "分享"
                        },
                        enabled = !highResBusy && !shareUnavailable && !exporting && !sharing,
                        onClick = {
                            sharing = true
                            scope.launch {
                                onPersistMetadata(session)
                                val shareUri: Uri? = if (canShareFramedDirect) {
                                    Uri.parse(session.framedMediaUri)
                                } else {
                                    // 用户修改了相纸样式/配文，或默认未保存相框照：基于无框源图合成高清相框成品后分享
                                    InstantFilmExporter.exportFramedPrint(context, session, asPng = false)
                                        .onSuccess { uri -> onExportedPrintSaved(session, uri) }
                                        .getOrNull()
                                }
                                sharing = false
                                if (shareUri != null) {
                                    runCatching {
                                        val share = Intent(Intent.ACTION_SEND).apply {
                                            type = "image/*"
                                            putExtra(Intent.EXTRA_STREAM, shareUri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(Intent.createChooser(share, "分享流影拍立得相纸"))
                                    }.onFailure {
                                        onExportedNotice("未找到可分享相纸的目标应用")
                                    }
                                } else {
                                    onExportedNotice("生成待分享的相框成品失败，请稍后重试")
                                }
                            }
                        }
                    )
                    ReviewActionPill(
                        icon = Icons.Rounded.Check,
                        label = "继续拍",
                        highlight = true,
                        onClick = {
                            onPersistMetadata(session)
                            onReturnToPreview()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun FilmStageLabel(label: String, progress: (() -> Float)?) {
    val percent by remember(progress) { derivedStateOf { progress?.let { (it() * 100).roundToInt() } } }
    Text(
        text = if (percent == null) label else "$label $percent%",
        color = Color.White,
        fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
    )
}

@Composable
private fun UnframedPhotoPrint(
    style: InstantFilmStyle,
    session: InstantFilmSession,
    bitmap: Bitmap?,
    developingProgress: () -> Float,
    ejectProgress: () -> Float,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(style.cornerRadiusDp.dp)
    val paperColor = Color(style.paperColorHex)
    val fibers = remember(style.id) {
        val rng = Random(style.id.hashCode())
        FloatArray(360) { rng.nextFloat() }
    }

    // 实体纸张厚度边缘（底部 3dp 纸张侧面阴影 + 细腻纸纤维纹理）
    Box(
        modifier = modifier
            .graphicsLayer {
                shadowElevation = (6f + slideProgress(ejectProgress()) * 18f).dp.toPx()
                this.shape = shape
                clip = true
            }
            .background(paperColor)
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(Color.White.copy(0.45f), Color.Black.copy(0.22f))
                ),
                shape = shape
            )
    ) {
        // 纸张纤维微纹理
        Canvas(Modifier.matchParentSize()) {
            val strokeColor = if (style.isDarkPaper) Color.White.copy(style.textureAlpha)
            else Color(0xFF423426).copy(style.textureAlpha)
            repeat(180) {
                val x = fibers[it * 2] * size.width
                val y = fibers[it * 2 + 1] * size.height
                drawLine(strokeColor, Offset(x, y), Offset(x + 4f, y + 1f), 1f)
            }
        }

        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            val imageWidth = maxWidth / (1f + 2f * style.borderWidthRatio)
            val border = imageWidth * style.borderWidthRatio
            Column(Modifier.padding(start = border, end = border, top = border)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(session.aspectRatioFloat.coerceIn(0.56f, 1.8f))
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color(0xFF14181F))
                        .border(0.8.dp, Color.Black.copy(0.22f), RoundedCornerShape(2.dp))
                ) {
                    Box(Modifier.fillMaxSize().semantics { contentDescription = "拍立得照片" }
                        .drawWithCache {
                            val image = bitmap?.asImageBitmap()
                            // 保持原先的居中等比裁剪，药膜平滑消散，矩阵每 1% 更新一次。
                            val scale = if (image == null) 1f else maxOf(size.width / image.width, size.height / image.height)
                            val dst = IntSize(
                                ((image?.width ?: 0) * scale).roundToInt(),
                                ((image?.height ?: 0) * scale).roundToInt()
                            )
                            val offset = IntOffset((size.width.roundToInt() - dst.width) / 2, (size.height.roundToInt() - dst.height) / 2)
                            val veil = Brush.radialGradient(listOf(Color(0xFFE7E2D8).copy(alpha = .72f), Color(0xFFDCD8CE)))
                            var bucket = -1
                            var filter: ColorFilter? = null
                            onDrawBehind {
                                val p = developingProgress()
                                if (image != null) {
                                    val next = (p * 100).roundToInt()
                                    if (next != bucket) {
                                        bucket = next
                                        filter = if (bucket == 100) null else ColorMatrixColorFilter(
                                            ChemicalDevelopingCurve.computeColorMatrix(bucket / 100f)
                                        ).asComposeColorFilter()
                                    }
                                    drawImage(image, dstOffset = offset, dstSize = dst, colorFilter = filter)
                                }
                                val alpha = ChemicalDevelopingCurve.computeEmulsionVeilAlpha(p)
                                if (alpha > .005f) drawRect(veil, alpha = alpha)
                            }
                        })
                }

                Canvas(Modifier.fillMaxWidth().height(imageWidth * style.bottomChinRatio)) {
                    InstantFilmExporter.drawFooter(drawContext.canvas.nativeCanvas, session,
                        size.width.roundToInt(), size.height.roundToInt())
                }
            }
        }
    }
}

@Composable
fun PolaroidBackEditorCard(
    style: InstantFilmStyle,
    session: InstantFilmSession,
    elevationDp: androidx.compose.ui.unit.Dp,
    onUpdateSession: (InstantFilmSession) -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(style.cornerRadiusDp.dp)
    val inkColor = Color(style.inkColorHex)
    val paperColor = Color(style.paperColorHex)

    val textColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = inkColor,
        unfocusedTextColor = inkColor,
        focusedBorderColor = FlowCamColors.ShutterAmber,
        unfocusedBorderColor = inkColor.copy(alpha = 0.28f),
        focusedLabelColor = FlowCamColors.ShutterAmber,
        unfocusedLabelColor = inkColor.copy(alpha = 0.65f),
        cursorColor = FlowCamColors.ShutterAmber
    )

    Column(
        modifier = modifier
            .shadow(elevationDp, shape)
            .clip(shape)
            .background(paperColor)
            .border(1.dp, inkColor.copy(0.2f), shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "FLOWCAM INSTANT BACK · ${session.metadata.dateText}",
            color = inkColor.copy(alpha = 0.7f),
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace
        )

        OutlinedTextField(
            value = session.metadata.caption,
            onValueChange = {
                onUpdateSession(session.copy(metadata = session.metadata.copy(caption = it), hasUserEdits = true))
            },
            label = { Text("正面配文", fontSize = 11.sp) },
            singleLine = true,
            colors = textColors,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = session.metadata.locationText,
                onValueChange = {
                    onUpdateSession(session.copy(metadata = session.metadata.copy(locationText = it), hasUserEdits = true))
                },
                label = { Text("地点", fontSize = 11.sp) },
                singleLine = true,
                colors = textColors,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = session.metadata.weatherText,
                onValueChange = {
                    onUpdateSession(session.copy(metadata = session.metadata.copy(weatherText = it), hasUserEdits = true))
                },
                label = { Text("天气", fontSize = 11.sp) },
                singleLine = true,
                colors = textColors,
                modifier = Modifier.weight(1f)
            )
        }

        OutlinedTextField(
            value = session.metadata.backNote,
            onValueChange = {
                onUpdateSession(session.copy(metadata = session.metadata.copy(backNote = it), hasUserEdits = true))
            },
            label = { Text("背面心情备注", fontSize = 11.sp) },
            maxLines = 2,
            colors = textColors,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun ReviewActionPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean = true,
    highlight: Boolean = false,
    onClick: () -> Unit
) {
    LiquidGlassSurface(
        modifier = Modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.48f }
            .clickable(enabled = enabled, onClick = onClick),
        shape = CircleShape,
        darkStyle = !highlight
    ) {
        Row(
            modifier = Modifier
                .background(if (highlight) FlowCamColors.ShutterAmber else Color.Transparent)
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (highlight) Color.Black else Color.White,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = label,
                color = if (highlight) Color.Black else Color.White,
                fontSize = 12.sp,
                fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Medium
            )
        }
    }
}
