package com.flowcam.feature.capture

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.net.Uri
import android.provider.Settings
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.flowcam.core.animation.FlowCamMotion
import com.flowcam.core.animation.MechanicalSoundEffect
import com.flowcam.core.animation.MechanicalSoundEngine
import com.flowcam.core.camera.AmbientFrame
import com.flowcam.core.camera.CameraSessionState
import com.flowcam.core.camera.CameraXController
import com.flowcam.core.common.BatchProgressBus
import com.flowcam.core.common.ColorOSFluidCloudAdapter
import com.flowcam.core.common.DevelopingKeepAliveService
import com.flowcam.core.common.FlowCamEvent
import com.flowcam.core.common.FlowCamState
import com.flowcam.core.common.PreviewRenderMode
import com.flowcam.core.common.RenderQualityTier
import com.flowcam.core.designsystem.components.LiquidGlassSurface
import com.flowcam.core.designsystem.components.OpticalShape
import com.flowcam.core.designsystem.components.ProvideGlassEnvironment
import com.flowcam.core.designsystem.components.ambientField
import com.flowcam.core.designsystem.theme.FinderLayout
import com.flowcam.core.designsystem.theme.FlowCamColors
import com.flowcam.core.designsystem.theme.PillGeometry
import com.flowcam.feature.instantfilm.InstantFilmStageOverlay
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 在 RenderNode graphicsLayer 阶段动态计算胶囊 -> 取景框的连续圆角裁剪轮廓：
 * - 外框布局尺寸固定为展开尺寸，避免每帧触发 Compose relayout 与 PreviewView resize；
 * - data class 按值比较，progress 变化时仅触发 GPU 图层更新，零顶层重组、零椭圆圆角畸变。
 */
private data class CapsuleMorphOutlineShape(
    val progress: Float,
    val pillWidthPx: Float,
    val pillHeightPx: Float,
    val shiftPx: Float
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val p = progress.coerceIn(0f, 1f)
        val pw = pillWidthPx.coerceAtMost(size.width)
        val ph = pillHeightPx.coerceAtMost(size.height)
        val curW = pw + (size.width - pw) * p
        val curH = ph + (size.height - ph) * p
        val shift = shiftPx * (1f - p)
        val maxLeft = (size.width - curW).coerceAtLeast(0f)
        val left = ((size.width - curW) * 0.5f + shift).coerceIn(0f, maxLeft)
        val pillCorner = ph * 0.5f
        val expandedCorner = minOf(size.width, size.height) * 0.162f
        val radius = (pillCorner + (expandedCorner - pillCorner) * p).coerceAtLeast(0f)
        return Outline.Rounded(
            RoundRect(
                left = left,
                top = 0f,
                right = left + curW,
                bottom = curH,
                cornerRadius = CornerRadius(radius, radius)
            )
        )
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun CaptureScreen(
    viewModel: CaptureViewModel,
    onOpenGallery: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    val dragScope = rememberCoroutineScope()
    val lifecycle by owner.lifecycle.currentStateAsState()
    val state by viewModel.camState.collectAsStateWithLifecycle()
    val ui by viewModel.uiModel.collectAsStateWithLifecycle()
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val recent by viewModel.recent.collectAsStateWithLifecycle()
    if (!prefs.guideSeen) {
        com.flowcam.core.designsystem.components.CameraGuide(prefs.animationsEnabled, viewModel::finishGuide)
    }
    val camera = remember(context) { CameraXController(context) }
    val soundEngine = remember { MechanicalSoundEngine() }
    DisposableEffect(soundEngine) { onDispose { soundEngine.release() } }
    // 保持单个稳定 PreviewView 实例，避免展开胶囊瞬间因状态变化重建 View 造成 SurfaceProvider 竞态黑屏
    val view = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    val front by camera.isFront.collectAsStateWithLifecycle()
    val session by camera.sessionState.collectAsStateWithLifecycle()
    val message by camera.message.collectAsStateWithLifecycle()
    val gpuActive by camera.gpuPipelineActive.collectAsStateWithLifecycle()

    val isCollapsed = state == FlowCamState.Collapsed
    val active = state == FlowCamState.Preview || state is FlowCamState.Adjusting
    val busy = state is FlowCamState.Capturing
    val resumed = lifecycle == Lifecycle.State.RESUMED
    val root = LocalView.current
    DisposableEffect(root, resumed) {
        val window = (context as? android.app.Activity)?.window
        val bars = window?.let { WindowInsetsControllerCompat(it, root) }
        val old = bars?.systemBarsBehavior
        if (resumed && bars != null) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.statusBars())
        }
        onDispose {
            if (resumed && bars != null) {
                bars.show(WindowInsetsCompat.Type.statusBars())
                if (old != null) bars.systemBarsBehavior = old
            }
        }
    }
    val permission = Manifest.permission.CAMERA
    fun granted() = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    var access by remember { mutableStateOf(granted()) }
    var asked by rememberSaveable { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var handledRetry by remember { mutableIntStateOf(0) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { access = it }
    val requestNotificationPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && android.os.Build.VERSION.SDK_INT >= 36 && !ColorOSFluidCloudAdapter.promoted(context)) {
            ColorOSFluidCloudAdapter.openNotificationOrPromotionSettings(context)
        }
    }
    // 回到前台时自动清除已完成/残留的后台显影通知与 shortService
    LaunchedEffect(resumed) {
        if (resumed) {
            DevelopingKeepAliveService.stop(context, postCompleted = false)
        }
    }

    // 手指 ACTION_DOWN 触摸收起态胶囊即预热绑定相机，利用 10dp 死区窗口错峰完成 camera.bind + 背景面挂载；
    // 若未展开（取消/长按进设置），在 350ms 宽限期后立即释放，绝不在收起态常驻占用摄像头。
    var prewarmCamera by remember { mutableStateOf(false) }
    var prewarmReleaseJob by remember { mutableStateOf<Job?>(null) }
    fun beginPrewarm() {
        prewarmReleaseJob?.cancel()
        prewarmReleaseJob = null
        if (access && resumed) prewarmCamera = true
    }
    fun schedulePrewarmRelease(immediate: Boolean = false) {
        prewarmReleaseJob?.cancel()
        if (immediate) {
            prewarmReleaseJob = null
            prewarmCamera = false
            return
        }
        prewarmReleaseJob = dragScope.launch {
            delay(350L)
            if (viewModel.camState.value == FlowCamState.Collapsed) {
                prewarmCamera = false
            }
        }
    }
    LaunchedEffect(isCollapsed, resumed) {
        if (!isCollapsed || !resumed) {
            prewarmReleaseJob?.cancel()
            prewarmReleaseJob = null
            prewarmCamera = false
        }
    }

    // 草稿只驱动调色板与渲染器。松手提交，切滤镜则从实际显示的参数过渡。
    val draft = remember(camera) { mutableStateOf<com.flowcam.core.graphics.model.ColorGradingParams?>(null) }
    val applied = remember(camera) { mutableStateOf(ui.gradingParams) }
    LaunchedEffect(camera, ui.gradingParams, prefs.animationsEnabled) {
        snapshotFlow { draft.value }.collectLatest { drag ->
            val target = drag ?: viewModel.uiModel.value.gradingParams
            val start = applied.value
            if (drag != null || !prefs.animationsEnabled || start == target) {
                camera.updateGradingParams(target)
                applied.value = target
            } else {
                androidx.compose.animation.core.animate(0f, 1f, animationSpec = tween(110)) { t, _ ->
                    val next = target.copy(
                        temperature = start.temperature + (target.temperature - start.temperature) * t,
                        saturation = start.saturation + (target.saturation - start.saturation) * t,
                        intensity = start.intensity + (target.intensity - start.intensity) * t
                    )
                    camera.updateGradingParams(next)
                    applied.value = next
                }
            }
        }
    }
    LaunchedEffect(prefs.renderQualityTier) {
        camera.updateQualityTier(prefs.renderQualityTier)
    }
    LaunchedEffect(prefs.backgroundBlurIntensity) {
        camera.updateBackgroundBlur(prefs.backgroundBlurIntensity)
    }

    LaunchedEffect(resumed, active) {
        if (resumed) {
            access = granted()
            if (active && !access && !asked) {
                asked = true
                request.launch(permission)
            }
        }
    }
    DisposableEffect(camera) { onDispose { camera.dispose() } }
    val inInstantFilmStage = state is FlowCamState.Ejecting ||
        state is FlowCamState.Developing ||
        state is FlowCamState.Reviewing
    val blurEnabled = prefs.backgroundBlurIntensity > 0.005f
    val bind = access && resumed && (prewarmCamera || (!isCollapsed && state !is FlowCamState.Gallery && !inInstantFilmStage))
    DisposableEffect(bind, front, ui.aspectRatio, prefs.renderQualityTier, prefs.previewRenderMode, blurEnabled, retry, owner) {
        if (bind && granted()) {
            val explicitRetry = retry != handledRetry
            handledRetry = retry
            camera.bind(
                owner = owner,
                view = view,
                width = ui.aspectRatio.ratioWidth,
                height = ui.aspectRatio.ratioHeight,
                samples = if (blurEnabled) listOf(36, 54, 80)[prefs.renderQualityTier.ordinal] else 0,
                renderMode = prefs.previewRenderMode,
                forceGpuRetry = explicitRetry
            )
        }
        onDispose { camera.unbind() }
    }

    // 手势本地 Animatable：拖动和弹簧形变期间不向 StateFlow 发射逐帧进度，也不在顶层读取 motion.value
    val motion = remember { Animatable(if (isCollapsed) 0f else 1f) }
    var pendingReleaseVelocity by remember { mutableFloatStateOf(0f) }

    // 仅以粗粒度形变阶段作为 LaunchedEffect key，杜绝 Ejecting/Developing 逐帧进度打断或重启协程
    val morphKey = when (val s = state) {
        is FlowCamState.Expanding -> "expand:${s.targetExpanded}:${s.initialProgress}"
        FlowCamState.Collapsed -> "collapsed"
        is FlowCamState.Dragging -> "dragging"
        else -> "expanded"
    }
    val isMorphAnimating = state is FlowCamState.Dragging || state is FlowCamState.Expanding
    // 胶囊拖拉与弹簧展开期间冻结背景多遍高斯模糊，降低动画帧 GPU 竞争；落定立即恢复
    LaunchedEffect(isMorphAnimating) {
        camera.setBackgroundBlurFrozen(isMorphAnimating)
        android.util.Log.d("FlowCamMorph", "frozen=$isMorphAnimating")
    }

    LaunchedEffect(morphKey) {
        when (val s = state) {
            is FlowCamState.Expanding -> {
                if (s.targetExpanded) {
                    soundEngine.play(MechanicalSoundEffect.CAPSULE_EXPAND, prefs.shutterSoundEnabled)
                }
                val initialVel = pendingReleaseVelocity
                pendingReleaseVelocity = 0f
                if (abs(motion.value - s.initialProgress) > 0.02f) {
                    motion.snapTo(s.initialProgress)
                }
                val target = if (s.targetExpanded) 1f else 0f
                if (!prefs.animationsEnabled) {
                    motion.snapTo(target)
                } else {
                    motion.animateTo(
                        targetValue = target,
                        animationSpec = if (s.targetExpanded) {
                            FlowCamMotion.capsuleExpandSpec(false, prefs.animationSpeed)
                        } else {
                            FlowCamMotion.capsuleCollapseSpec(false, prefs.animationSpeed)
                        },
                        initialVelocity = initialVel
                    )
                }
                if (prefs.hapticsEnabled) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                viewModel.dispatch(FlowCamEvent.AnimationSettled)
            }
            FlowCamState.Collapsed -> {
                pendingReleaseVelocity = 0f
                motion.snapTo(0f)
            }
            is FlowCamState.Dragging -> Unit
            else -> {
                pendingReleaseVelocity = 0f
                motion.snapTo(1f)
            }
        }
    }

    val gallery = remember(viewModel, onOpenGallery) {
        {
            viewModel.dispatch(FlowCamEvent.OpenGallery)
            if (viewModel.camState.value is FlowCamState.Gallery) onOpenGallery()
        }
    }
    val onOpenSettingsSafe = remember(onOpenSettings) {
        {
            schedulePrewarmRelease(immediate = true)
            onOpenSettings()
        }
    }
    val onShoot = remember(viewModel, camera, owner, soundEngine, prefs.shutterSoundEnabled) {
        {
            soundEngine.play(MechanicalSoundEffect.SHUTTER_TRIGGER, prefs.shutterSoundEnabled)
            viewModel.shoot(camera, owner.lifecycle)
        }
    }
    val onCycleAspect = remember(viewModel) { viewModel::cycleAspectRatio }
    val onCycleGuides = remember(viewModel) { viewModel::cycleGuides }

    BackHandler(active || busy || inInstantFilmStage || state is FlowCamState.Error) {
        when {
            state is FlowCamState.Error -> viewModel.dispatch(FlowCamEvent.RecoverFromError)
            inInstantFilmStage -> {
                ui.activeFilmSession?.let(viewModel::persistFilmSessionMetadata)
                viewModel.finishInstantFilmReview()
            }
            active -> viewModel.dispatch(FlowCamEvent.CollapseCapsule)
        }
    }

    CameraGlassEnvironment(camera, gpuActive, prefs.renderQualityTier) { frame ->
        Box(modifier.fillMaxSize().ambientField()) {
            Scene(
                camera = camera,
                frame = frame,
                attachGpuSurface = blurEnabled && (bind || gpuActive) && prefs.previewRenderMode == PreviewRenderMode.AUTO_GPU,
                gpuActive = gpuActive,
                strength = prefs.backgroundBlurIntensity
            )
            BoxWithConstraints(
                Modifier.fillMaxSize().navigationBarsPadding(),
                contentAlignment = Alignment.TopCenter
            ) {
                val density = LocalDensity.current
                val bar = WindowInsets.statusBarsIgnoringVisibility.getTop(density)
                val cut = WindowInsets.displayCutout.getTop(density)
                val hole = root.rootWindowInsets?.displayCutout?.boundingRects
                    ?.filter { it.bottom <= maxOf(cut, bar) && it.width() > 0 }
                    ?.minByOrNull { abs(it.centerX() - root.width / 2) }
                val d = density.density
                val pill = PillGeometry.measure(
                    maxWidth.value, bar / d,
                    hole?.exactCenterX()?.div(d) ?: maxWidth.value / 2,
                    hole?.exactCenterY()?.div(d) ?: bar / (2 * d),
                    (hole?.width() ?: 0) / d, (hole?.height() ?: 0) / d
                )
                val safe = maxOf(pill.bottom, cut / d) + 6f
                val m = remember(maxWidth, maxHeight, safe) { FinderLayout(maxWidth.value, maxHeight.value, safe) }
                val travel = with(density) { 140.dp.toPx() }
                val shift = pill.left + pill.width / 2 - maxWidth.value / 2
                val (targetW, targetH) = m.frameSize(ui.aspectRatio.ratioFloat)
                val frameW by animateFloatAsState(targetW, spring(1f, 700f), label = "取景宽")
                val frameH by animateFloatAsState(targetH, spring(1f, 700f), label = "取景高")
                val pillWPx = with(density) { pill.width.dp.toPx() }
                val pillHPx = with(density) { pill.height.dp.toPx() }
                val shiftPx = with(density) { shift.dp.toPx() }
                val frameWPx = with(density) { frameW.dp.toPx() }

                val latestPill by rememberUpdatedState(pill)
                val latestSafe by rememberUpdatedState(safe)
                val latestShift by rememberUpdatedState(shift)
                val latestPillWPx by rememberUpdatedState(pillWPx)
                val latestPillHPx by rememberUpdatedState(pillHPx)
                val latestFrameWPx by rememberUpdatedState(frameWPx)

                // 判断收起态触摸点是否位于胶囊及其下方 30dp 拉手热区，避免误拦截下方 ContactSheet 点击
                fun isInCollapsedPillHitZone(pos: Offset): Boolean {
                    val left = ((latestFrameWPx - latestPillWPx) * 0.5f + with(density) { latestShift.dp.toPx() }) -
                        with(density) { 18.dp.toPx() }
                    val right = left + latestPillWPx + with(density) { 36.dp.toPx() }
                    val bottom = latestPillHPx + with(density) { 34.dp.toPx() }
                    return pos.x in left..right && pos.y in 0f..bottom
                }

                val body = if (m.contentHeight(frameH) > maxHeight.value + .01f) {
                    Modifier.verticalScroll(rememberScrollState())
                } else {
                    Modifier
                }

                // 牵引绳常驻并在 drawBehind 内读取 motion.value，避免条件挂载导致的重组尖峰
                Box(
                    Modifier
                        .fillMaxSize()
                        .drawBehind {
                            val p = motion.value.coerceIn(0f, 1f)
                            val stretch = 4f * p * (1f - p)
                            if (stretch > 0.005f) {
                                val top = pill.top + (safe - pill.top) * p
                                val frameY = top + 32f * stretch
                                val x = size.width / 2f + (shift * (1f - p)).dp.toPx()
                                val yStart = pill.bottom.dp.toPx()
                                val yEnd = (frameY + 10f).dp.toPx()
                                val ink = Color.Black.copy(alpha = (stretch * (1f - p)).coerceIn(0f, 1f))
                                val radius = (10f - 7f * p).dp.toPx()
                                drawCircle(ink, radius, Offset(x, yStart))
                                drawLine(
                                    ink,
                                    Offset(x, yStart),
                                    Offset(x, yEnd),
                                    radius,
                                    cap = StrokeCap.Round
                                )
                            }
                        }
                )

                // 第六阶段机械准备：出片瞬间取景器轻微收缩
                val recoilScale by animateFloatAsState(
                    targetValue = if (state is FlowCamState.Ejecting) 0.965f else 1f,
                    animationSpec = tween(durationMillis = 180),
                    label = "ejectRecoilScale"
                )

                // 主内容区固定顶部基准为 safe.dp，展开/收起位移全部在 offset/graphicsLayer 阶段完成
                Column(
                    body
                        .width(m.widthDp.dp)
                        .padding(top = safe.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val opening = active && !access
                    val failed = session is CameraSessionState.Failed
                    val action = when {
                        opening -> if (asked) "相机权限" else "允许拍摄"
                        failed -> "重新连接"
                        else -> null
                    }

                    // 取景外框布局尺寸固定为展开尺寸 (frameW × frameH)，零每帧 relayout、零 PreviewView resize
                    Box(
                        Modifier
                            .size(frameW.dp, frameH.dp)
                            .offset {
                                val p = motion.value
                                val pClamped = p.coerceIn(0f, 1f)
                                val overshoot = (p - 1f).coerceIn(-0.08f, 0.12f)
                                val stretch = 4f * pClamped * (1f - pClamped)
                                val frameY = pill.top + (safe - pill.top) * pClamped + 32f * stretch
                                val dyPx = (frameY - safe).dp.toPx() +
                                    if (overshoot > 0f) overshoot * 8.dp.toPx() else 0f
                                IntOffset(0, dyPx.roundToInt())
                            }
                            .pointerInput(access, resumed) {
                                // 手指按下胶囊热区瞬间启动相机预热，利用死区窗口隐藏 camera.bind 耗时
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val collapsedNow = viewModel.camState.value == FlowCamState.Collapsed
                                    if (collapsedNow && isInCollapsedPillHitZone(down.position)) {
                                        beginPrewarm()
                                        try {
                                            do {
                                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                            } while (event.changes.any { it.pressed })
                                        } finally {
                                            if (viewModel.camState.value == FlowCamState.Collapsed) {
                                                schedulePrewarmRelease(immediate = false)
                                            }
                                        }
                                    }
                                }
                            }
                            .pointerInput(busy, travel, prefs.hapticsEnabled) {
                                if (busy) return@pointerInput
                                val velocity = VelocityTracker()
                                var pos = 0f
                                var pull = 0f
                                var crossedThreshold = false
                                var dragAllowed = true
                                detectVerticalDragGestures(
                                    onDragStart = { startOffset ->
                                        velocity.resetTracking()
                                        pos = motion.value.coerceIn(0f, 1f)
                                        crossedThreshold = pos >= 0.52f
                                        pull = 0f
                                        dragAllowed = viewModel.camState.value != FlowCamState.Collapsed ||
                                            isInCollapsedPillHitZone(startOffset)
                                    },
                                    onDragCancel = {
                                        if (viewModel.camState.value is FlowCamState.Dragging) {
                                            pendingReleaseVelocity = 0f
                                            viewModel.dispatch(FlowCamEvent.ReleaseDrag(pos, 0f))
                                        }
                                    },
                                    onDragEnd = {
                                        if (viewModel.camState.value is FlowCamState.Dragging) {
                                            val velPx = velocity.calculateVelocity().y
                                            pendingReleaseVelocity = (velPx / travel).coerceIn(-12f, 12f)
                                            viewModel.dispatch(FlowCamEvent.ReleaseDrag(pos, velPx / d))
                                        }
                                    }
                                ) { change, dy ->
                                    if (!dragAllowed || change.isConsumed) return@detectVerticalDragGestures
                                    // 死区降至 10dp 并平滑补位：收起态下移 10dp 即启动跟手形变，同时保留顶缘系统手势
                                    if (viewModel.camState.value !is FlowCamState.Dragging) {
                                        pull += dy
                                        val downDeadzone = 10.dp.toPx()
                                        val upDeadzone = 12.dp.toPx()
                                        val midDeadzone = 5.dp.toPx()
                                        val started = if (pos <= 0.01f) {
                                            pull >= downDeadzone
                                        } else if (pos >= 0.99f) {
                                            pull <= -upDeadzone
                                        } else {
                                            abs(pull) >= midDeadzone
                                        }
                                        if (!started) return@detectVerticalDragGestures
                                        // 死区补位：把已拖动的死区距离平滑计入初始进度，避免手指已移动但画面滞后跳变
                                        pos = (pos + pull / travel).coerceIn(0f, 1f)
                                        viewModel.dispatch(FlowCamEvent.StartDrag(pos))
                                        dragScope.launch { motion.snapTo(pos) }
                                        change.consume()
                                        return@detectVerticalDragGestures
                                    }
                                    change.consume()
                                    val pNow = motion.value.coerceIn(0f, 1f)
                                    val frameYNow = latestPill.top + (latestSafe - latestPill.top) * pNow +
                                        32f * 4f * pNow * (1f - pNow)
                                    velocity.addPosition(
                                        change.uptimeMillis,
                                        change.position + Offset(0f, frameYNow.dp.toPx())
                                    )
                                    pos = (pos + dy / travel).coerceIn(0f, 1f)
                                    val nowCrossed = pos >= 0.52f
                                    if (nowCrossed != crossedThreshold) {
                                        crossedThreshold = nowCrossed
                                        if (prefs.hapticsEnabled) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    }
                                    // 本地 Animatable 逐帧跟手，不向 StateFlow 发射 UpdateDrag 避免全屏重组
                                    dragScope.launch { motion.snapTo(pos) }
                                }
                            }
                            .graphicsLayer {
                                val p = motion.value
                                val overshoot = (p - 1f).coerceIn(-0.08f, 0.12f)
                                val scale = recoilScale * (1f + overshoot * 0.03f)
                                scaleX = scale
                                scaleY = scale
                                clip = true
                                shape = CapsuleMorphOutlineShape(
                                    progress = p,
                                    pillWidthPx = pillWPx,
                                    pillHeightPx = pillHPx,
                                    shiftPx = shiftPx
                                )
                            }
                            .background(Color(0xFF030305))
                            .pointerInput(active) {
                                if (active) {
                                    var distance = 0f
                                    detectHorizontalDragGestures(
                                        onDragStart = { distance = 0f },
                                        onDragCancel = { distance = 0f },
                                        onDragEnd = {
                                            if (abs(distance) >= 52.dp.toPx()) {
                                                viewModel.stepAspectRatio(if (distance < 0) 1 else -1)
                                            }
                                            distance = 0f
                                        }
                                    ) { change, dx ->
                                        if (change.isConsumed) return@detectHorizontalDragGestures
                                        distance += dx
                                        if (abs(distance) >= 12.dp.toPx()) {
                                            change.consume()
                                        }
                                    }
                                }
                            }
                            .pointerInput(isCollapsed) {
                                if (isCollapsed) {
                                    detectTapGestures(
                                        onLongPress = { offset ->
                                            if (isInCollapsedPillHitZone(offset)) {
                                                onOpenSettingsSafe()
                                            }
                                        },
                                        onTap = { offset ->
                                            if (isInCollapsedPillHitZone(offset)) {
                                                viewModel.dispatch(FlowCamEvent.TapCapsule)
                                            }
                                        }
                                    )
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        // FinderContent 与 PreviewView 预组合常驻，彻底消除起步与中段首次挂载尖峰
                        val w = frameW - 2 * m.bezel
                        val h = frameH - 2 * m.bezel
                        Box(
                            Modifier
                                .requiredSize(w.dp, h.dp)
                                .graphicsLayer {
                                    val p = motion.value.coerceIn(0f, 1f)
                                    alpha = ((p - 0.12f) / 0.88f).coerceIn(0f, 1f)
                                    val s = 0.90f + 0.10f * p
                                    scaleX = s
                                    scaleY = s
                                }
                                .clip(OpticalShape(.118f))
                                .background(Color(0xFF18212E)),
                            contentAlignment = Alignment.Center
                        ) {
                            FinderContent(view, camera, ui, active && session is CameraSessionState.Active, busy, draft)
                            if (action != null) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        if (opening) "开启相机后即可取景" else "相机暂不可用",
                                        color = Color.White,
                                        fontSize = 13.sp
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    LiquidGlassSurface(
                                        Modifier.clickable {
                                            if (failed && access) retry++
                                            else if ((context as? android.app.Activity)?.shouldShowRequestPermissionRationale(permission) == true) {
                                                request.launch(permission)
                                            } else {
                                                context.startActivity(
                                                    Intent(
                                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                        Uri.parse("package:" + context.packageName)
                                                    )
                                                )
                                            }
                                        },
                                        CircleShape,
                                        false
                                    ) {
                                        Text(
                                            action,
                                            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                            color = Color.White
                                        )
                                    }
                                }
                            }
                        }
                        // Bezel 预组合常驻，取消 progress > 0.85f 硬挂载悬崖，改由 graphicsLayer 连续淡入
                        Box(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = ((motion.value - 0.72f) / 0.28f).coerceIn(0f, 1f)
                                }
                        ) {
                            Bezel(m, ui, active, onCycleAspect, onCycleGuides, gallery)
                        }
                    }

                    // CameraControls 预组合常驻，取消 progress > 0.38f 硬挂载悬崖，改由 progress 驱动连续淡入+上移
                    Box(
                        Modifier.graphicsLayer {
                            val p = motion.value
                            val t = ((p - 0.22f) / 0.78f).coerceIn(0f, 1f)
                            alpha = t
                            translationY = (1f - t) * 26.dp.toPx()
                        }
                    ) {
                        CameraControls(
                            m, frameH,
                            draft, ui,
                            viewModel,
                            camera,
                            prefs.hapticsEnabled,
                            active,
                            session is CameraSessionState.Active,
                            onOpenSettingsSafe,
                            onShoot
                        )
                    }
                }

                // 收起态胶囊相机图标独立层（不随外框拉伸变形，零重组淡出）
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .offset {
                            val p = motion.value.coerceIn(0f, 1f)
                            val stretch = 4f * p * (1f - p)
                            val frameY = pill.top + (safe - pill.top) * p + 32f * stretch
                            val xPx = (pill.left - shift * p).dp.toPx()
                            IntOffset(xPx.roundToInt(), frameY.dp.toPx().roundToInt())
                        }
                        .size(pill.width.dp, pill.height.dp)
                        .graphicsLayer {
                            alpha = (1f - motion.value / 0.35f).coerceIn(0f, 1f)
                        },
                    contentAlignment = Alignment.CenterStart
                ) {
                    Row(
                        Modifier
                            .width(pill.width.dp)
                            .padding(start = (pill.width / 2 - 56.5f).dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Rounded.CameraAlt,
                            "展开相机",
                            Modifier.size(17.dp),
                            tint = FlowCamColors.ShutterAmber
                        )
                    }
                }

                // 收起态下方最近相纸网格（位于外框下沿之外、更高 Z 序，保证收起态点击完全不受固定尺寸外框影响）
                val showContactSheet by remember {
                    derivedStateOf { motion.value < 0.35f }
                }
                if (showContactSheet) {
                    Box(
                        Modifier
                            .align(Alignment.TopCenter)
                            .width(m.widthDp.dp)
                            .padding(top = (pill.bottom + 30f).dp)
                            .graphicsLayer {
                                alpha = (1f - motion.value / 0.32f).coerceIn(0f, 1f)
                            },
                        contentAlignment = Alignment.TopCenter
                    ) {
                        ContactSheet(recent, gallery) {
                            viewModel.dispatch(FlowCamEvent.TapCapsule)
                        }
                    }
                }

                val activeFilm = ui.activeFilmSession
                if (inInstantFilmStage && activeFilm != null) {
                    val showFluidPrompt = state is FlowCamState.Developing &&
                        !prefs.fluidCloudPromptSeen &&
                        ColorOSFluidCloudAdapter.needsAuthorizationPrompt(context)
                    InstantFilmStageOverlay(
                        pill = pill,
                        camState = state,
                        session = activeFilm,
                        animationsEnabled = prefs.animationsEnabled,
                        animationSpeed = prefs.animationSpeed,
                        developingSeconds = prefs.developingDuration.seconds,
                        hapticsEnabled = prefs.hapticsEnabled,
                        soundEnabled = prefs.shutterSoundEnabled,
                        soundEngine = soundEngine,
                        showFluidCloudPrompt = showFluidPrompt,
                        onRequestFluidCloudAuth = {
                            viewModel.markFluidCloudPromptSeen()
                            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                                !ColorOSFluidCloudAdapter.hasNotificationPermission(context)
                            ) {
                                requestNotificationPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                ColorOSFluidCloudAdapter.openNotificationOrPromotionSettings(context)
                            }
                        },
                        onDismissFluidCloudPrompt = viewModel::markFluidCloudPromptSeen,
                        onEjectionProgress = { viewModel.dispatch(FlowCamEvent.UpdateEjectionProgress(it)) },
                        onEjectionFinished = {
                            viewModel.dispatch(FlowCamEvent.EjectionCompleted(prefs.developingDuration.seconds))
                        },
                        onDevelopmentProgress = { viewModel.dispatch(FlowCamEvent.UpdateDevelopmentProgress(it)) },
                        onDevelopmentFinished = { viewModel.dispatch(FlowCamEvent.DevelopmentCompleted) },
                        onUpdateSession = viewModel::updateActiveFilmSession,
                        onPersistMetadata = viewModel::persistFilmSessionMetadata,
                        onExportedPrintSaved = viewModel::recordExportedInstantPrint,
                        onExportedNotice = viewModel::showStatusBanner,
                        onReturnToPreview = viewModel::finishInstantFilmReview
                    )
                }
                val batchProgress by BatchProgressBus.state.collectAsStateWithLifecycle()
                if (!inInstantFilmStage && batchProgress.isActiveOrHasReport) {
                    LiquidGlassSurface(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 52.dp)
                            .clickable(onClick = gallery),
                        shape = CircleShape,
                        darkStyle = true
                    ) {
                        Text(
                            text = "${batchProgress.summaryText} · 点按查看相册",
                            color = FlowCamColors.ShutterAmber,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
                        )
                    }
                }
                val error = state as? FlowCamState.Error
                val text = error?.message ?: message ?: ui.statusBanner
                if (text != null) {
                    fun clear() {
                        if (error != null) viewModel.dispatch(FlowCamEvent.RecoverFromError)
                        camera.dismiss()
                        viewModel.dismissStatusBanner()
                    }
                    LaunchedEffect(text) { delay(2300); clear() }
                    Text(
                        text,
                        Modifier
                            .align(Alignment.BottomCenter)
                            .background(Color(0xDA121720), CircleShape)
                            .clickable { clear() }
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        color = Color.White,
                        fontSize = 13.sp
                    )
                }
            }
        }
    }
}

internal fun quantizeSceneLuma(luma: Float) = (luma.coerceIn(0f, 1f) * 50).roundToInt() / 50f

/** 背景只订阅一次。原始帧交给 Scene，玻璃材质只感知 0.02 档位的变化。 */
@Composable
private fun CameraGlassEnvironment(
    camera: CameraXController,
    gpuActive: Boolean,
    qualityTier: RenderQualityTier,
    content: @Composable (State<AmbientFrame?>) -> Unit
) {
    val frame = camera.ambient.collectAsStateWithLifecycle()
    val gpuLuma = camera.gpuSceneLuminance.collectAsStateWithLifecycle()
    val luma by remember(gpuActive, frame, gpuLuma) {
        derivedStateOf {
            quantizeSceneLuma(if (gpuActive) gpuLuma.value else frame.value?.brightness ?: 0.32f)
        }
    }
    ProvideGlassEnvironment(qualityTier, luma) { content(frame) }
}

/**
 * 动态实时模糊背景层：
 * - 优先通过 TextureView 直接承接 FilmSurfaceProcessor 的 GPU 降采样 + 分离式高斯模糊输出（与取景器同源同色、零额外相机流）；
 * - 若 GPU 管线处于兼容降级状态，则自动呈现第二阶段 AmbientSampler 低分辨率模糊背景；
 * - 未授权或收起保留最后一帧时底层由 ambientField 多层环境渐变兜底。
 */
@Composable
private fun Scene(
    camera: CameraXController,
    frame: State<AmbientFrame?>,
    attachGpuSurface: Boolean,
    gpuActive: Boolean,
    strength: Float
) {
    // GPU 动态模糊背景 TextureView（仅在相机授权绑定后挂载，冷启动/未授权时零显存开销）
    val gpuBgAlpha by animateFloatAsState(
        targetValue = if (gpuActive) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "gpuBgAlpha"
    )

    val blurEnabled = strength > 0.005f

    Box(Modifier.fillMaxSize().clipToBounds()) {
        // 兼容降级路径：YUV 稀疏采样背景（模糊强度为 0 时彻底跳过绘制）
        if (blurEnabled && !gpuActive) {
            val f = frame.value
            if (f != null) {
                val dim = .12f + f.brightness * .36f
                BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
                    Image(
                        f.image.asImageBitmap(),
                        null,
                        Modifier
                            .align(Alignment.Center)
                            .requiredSize(maxOf(maxHeight, maxWidth) * 1.03f)
                            .graphicsLayer {
                                rotationZ = f.rotation.toFloat()
                                scaleX = if (f.mirrored) -1f else 1f
                            }
                            .blur((12 + strength * 30).dp)
                    )
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.verticalGradient(
                                listOf(
                                    Color.Black.copy(dim * .78f),
                                    Color(0xFF08142A).copy(dim),
                                    Color.Black.copy(dim + .16f)
                                )
                            )
                        )
                    )
                }
            }
        }

        // 主 GPU 动态背景表面（直接由 GLES 3.0 FBO 渲染，不创建 Bitmap）
        if (attachGpuSurface) {
            AndroidView(
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(gpuBgAlpha),
                factory = { ctx ->
                    TextureView(ctx).apply {
                        isOpaque = false
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            private var surface: Surface? = null
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                                // 旧 Surface 由 FilmSurfaceProcessor 在 GL 线程安全释放，主线程不直接 release
                                val s = Surface(st)
                                // 声明无固定帧率偏好，避免 30fps 相机背景拉低 LTPO 120Hz 窗口刷新率
                                runCatching {
                                    s.setFrameRate(
                                        0f,
                                        Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                                        Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
                                    )
                                }
                                surface = s
                                camera.attachGpuBackgroundSurface(s, width, height)
                            }

                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                                camera.updateGpuBackgroundSize(width, height)
                            }

                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                // 将 Surface 释放交由 GL 线程在 eglDestroySurface 之后执行，消除跨线程竞态
                                val owned = surface
                                surface = null
                                camera.detachGpuBackgroundSurface(owned, st)
                                return false
                            }

                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                        }
                    }
                }
            )
        }
    }
}
