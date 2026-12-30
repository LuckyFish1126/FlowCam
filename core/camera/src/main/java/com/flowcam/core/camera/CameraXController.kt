package com.flowcam.core.camera

import android.animation.ValueAnimator
import android.view.Choreographer
import android.content.Context
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.util.Size
import android.view.Surface
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import com.flowcam.core.common.PreviewDiagnosticsBus
import com.flowcam.core.common.PreviewRenderMode
import com.flowcam.core.common.RenderQualityTier
import com.flowcam.core.graphics.model.ColorGradingParams
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 由取景页持有。所有绑定和控制操作在主线程执行，销毁仅解绑本实例的用例。 */
@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
class CameraXController(context: Context) : CameraController {
    private val app = context.applicationContext
    private val main = app.mainExecutor
    private val executor = Executors.newSingleThreadExecutor()
    private val session = MutableStateFlow<CameraSessionState>(CameraSessionState.Idle)
    private val hardware = MutableStateFlow(CameraHardwareProfile())
    override val sessionState = session.asStateFlow()
    override val hardwareProfile = hardware.asStateFlow()
    private val front = MutableStateFlow(false)
    val isFront = front.asStateFlow()
    private val zoom = MutableStateFlow(1f)
    val ratio = zoom.asStateFlow()
    private val exposure = MutableStateFlow(0)
    val exposureIndex = exposure.asStateFlow()
    private val lock = MutableStateFlow(false)
    val locked = lock.asStateFlow()
    private val scene = MutableStateFlow<AmbientFrame?>(null)
    val ambient = scene.asStateFlow()
    private val notice = MutableStateFlow<String?>(null)
    val message = notice.asStateFlow()
    fun dismiss() { notice.value = null }

    private data class ActiveBindRequest(
        val token: Int,
        val owner: LifecycleOwner,
        val view: PreviewView,
        val width: Int,
        val height: Int,
        val samples: Int,
        val renderMode: PreviewRenderMode
    )

    companion object {
        /** 慢机型首帧容忍窗口（2.8s），避免冷启动 HAL 稍慢时误触发 GPU 回退 */
        internal const val GPU_FIRST_FRAME_WATCHDOG_MS = 2_800L
        /** bind() 启动超时（6s），防止相机卡死在 Binding 态 */
        internal const val CAMERA_BIND_TIMEOUT_MS = 6_000L
        /** 单次拍照超时（8s），防止 ImageCapture 无回调导致 FSM 永久卡在 Capturing */
        internal const val TAKE_PICTURE_TIMEOUT_MS = 8_000L
        /** 相机被占用/意外关闭时的有界自动重试次数 */
        internal const val MAX_AUTO_RECOVERY_ATTEMPTS = 3
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var watchdogRunnable: Runnable? = null
    private var bindTimeoutRunnable: Runnable? = null
    private var recoveryRunnable: Runnable? = null
    private var autoRecoveryAttempts = 0
    private var activeBindRequest: ActiveBindRequest? = null
    private var lastConfiguredMode: PreviewRenderMode = PreviewRenderMode.AUTO_GPU
    private var sessionGpuFallback = false

    // 第三阶段/黑屏修复：GLES 3.0 实时渲染处理器（首帧校验 + 异常或超时自动静默回退至 RenderEffect + AmbientSampler）
    private val gpuProcessor = FilmSurfaceProcessor(
        onFirstFrameRendered = { width, height ->
            main.execute {
                cancelFirstFrameWatchdog()
                PreviewDiagnosticsBus.update {
                    it.copy(
                        activeEngine = "GLES 3.0 实时胶片管线 (${width}×${height})",
                        fallbackTriggered = false,
                        renderedFrames = maxOf(it.renderedFrames + 1L, 1L),
                        lastDetail = "首帧已通过 glGetError 校验并正常输出"
                    )
                }
            }
        },
        onPipelineFailure = { reason ->
            main.execute {
                triggerSilentGpuFallback(reason)
            }
        }
    )
    val gpuPipelineActive: StateFlow<Boolean> = gpuProcessor.gpuActive
    val gpuSceneLuminance: StateFlow<Float> = gpuProcessor.smoothedLuminance

    private var camera: Camera? = null
    private var capture: ImageCapture? = null
    private var provider: ProcessCameraProvider? = null
    private var useCases = emptyList<UseCase>()
    private var generation = 0
    private var focusToken = 0
    private var flash = FlashMode.AUTO
    private var sounds: android.media.MediaActionSound? = null
    private var requestedZoom = 1f
    private var zoomAnimator: ValueAnimator? = null
    private var zoomToken = 0
    private val zoomObserver = Observer<ZoomState> { zoom.value = it.zoomRatio }
    private var pinchFrame: Choreographer.FrameCallback? = null
    private val cameraState = Observer<CameraState> { state ->
        val err = state.error
        if (err != null) {
            cancelFirstFrameWatchdog()
            cancelBindTimeout()
            val recoverable = err.code == CameraState.ERROR_CAMERA_IN_USE ||
                err.code == CameraState.ERROR_MAX_CAMERAS_IN_USE ||
                err.code == CameraState.ERROR_OTHER_RECOVERABLE_ERROR
            val req = activeBindRequest
            if (recoverable && req != null && autoRecoveryAttempts < MAX_AUTO_RECOVERY_ATTEMPTS) {
                autoRecoveryAttempts++
                val delayMs = 1_200L * autoRecoveryAttempts
                notice.value = "相机被其他应用占用，${delayMs / 1000}s 后自动恢复 ($autoRecoveryAttempts/$MAX_AUTO_RECOVERY_ATTEMPTS)"
                session.value = CameraSessionState.Binding
                scheduleAutoRecovery(req, delayMs)
            } else {
                session.value = CameraSessionState.Failed("相机暂不可用，请关闭占用相机的应用后重试")
            }
            return@Observer
        }

        when (state.type) {
            CameraState.Type.OPEN -> {
                cancelBindTimeout()
                cancelAutoRecovery()
                autoRecoveryAttempts = 0
                session.value = CameraSessionState.Active(hardware.value)
                val req = activeBindRequest
                if (req != null && req.renderMode == PreviewRenderMode.AUTO_GPU && !sessionGpuFallback && !gpuProcessor.gpuActive.value) {
                    scheduleFirstFrameWatchdog(req.token)
                }
            }
            CameraState.Type.CLOSED -> {
                cancelFirstFrameWatchdog()
                val req = activeBindRequest
                if (session.value is CameraSessionState.Active && req != null && autoRecoveryAttempts < MAX_AUTO_RECOVERY_ATTEMPTS) {
                    // 相机在活跃取景期间被系统意外关闭：清理状态并尝试有界自愈重绑
                    autoRecoveryAttempts++
                    session.value = CameraSessionState.Idle
                    scheduleAutoRecovery(req, 900L * autoRecoveryAttempts)
                } else if (session.value is CameraSessionState.Active) {
                    session.value = CameraSessionState.Failed("相机已关闭，请重新连接")
                }
            }
            else -> Unit
        }
    }

    private fun scheduleFirstFrameWatchdog(token: Int) {
        cancelFirstFrameWatchdog()
        val runnable = Runnable {
            if (generation == token && !sessionGpuFallback && !gpuProcessor.gpuActive.value) {
                triggerSilentGpuFallback("GPU 首帧超时 (${GPU_FIRST_FRAME_WATCHDOG_MS}ms)，已静默切换兼容直通预览")
            }
        }
        watchdogRunnable = runnable
        mainHandler.postDelayed(runnable, GPU_FIRST_FRAME_WATCHDOG_MS)
    }

    private fun cancelFirstFrameWatchdog() {
        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        watchdogRunnable = null
    }

    private fun scheduleBindTimeout(token: Int) {
        cancelBindTimeout()
        val runnable = Runnable {
            if (generation == token && session.value is CameraSessionState.Binding) {
                android.util.Log.w("FlowCam", "Camera bind timed out after ${CAMERA_BIND_TIMEOUT_MS}ms")
                unbind() // 令迟到的 provider / OPEN 回调失效
                session.value = CameraSessionState.Failed("相机启动超时，请点击重新连接")
            }
        }
        bindTimeoutRunnable = runnable
        mainHandler.postDelayed(runnable, CAMERA_BIND_TIMEOUT_MS)
    }

    private fun cancelBindTimeout() {
        bindTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        bindTimeoutRunnable = null
    }

    private fun scheduleAutoRecovery(req: ActiveBindRequest, delayMs: Long) {
        cancelAutoRecovery()
        val token = req.token
        val runnable = Runnable {
            if (generation == token && activeBindRequest?.token == token) {
                bindInternal(req.owner, req.view, req.width, req.height, req.samples, req.renderMode, isAutoRetry = true)
            }
        }
        recoveryRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelAutoRecovery() {
        recoveryRunnable?.let { mainHandler.removeCallbacks(it) }
        recoveryRunnable = null
    }

    private fun triggerSilentGpuFallback(reason: String) {
        val req = activeBindRequest ?: return
        if (req.token != generation) return
        if (sessionGpuFallback) return
        sessionGpuFallback = true
        cancelFirstFrameWatchdog()
        PreviewDiagnosticsBus.update {
            it.copy(
                activeEngine = "兼容直通预览（GPU 异常自动回退）",
                configuredMode = req.renderMode,
                fallbackTriggered = true,
                lastDetail = reason
            )
        }
        android.util.Log.w("FlowCam", "Silent fallback to direct PreviewView + RenderEffect: $reason")
        bindInternal(req.owner, req.view, req.width, req.height, req.samples, req.renderMode, isAutoRetry = true)
    }

    fun updateGradingParams(params: ColorGradingParams) {
        gpuProcessor.updateGradingParams(params)
    }

    fun updateQualityTier(tier: RenderQualityTier) {
        gpuProcessor.updateQualityTier(tier)
    }

    fun updateBackgroundBlur(intensity: Float) {
        gpuProcessor.updateBackgroundBlur(intensity)
    }

    /** 胶囊拖拉/弹簧形变期间冻结背景多遍高斯模糊，降低动画帧 GPU 竞争 */
    fun setBackgroundBlurFrozen(frozen: Boolean) {
        gpuProcessor.setBackgroundBlurFrozen(frozen)
    }

    fun attachGpuBackgroundSurface(surface: Surface, width: Int, height: Int) {
        gpuProcessor.attachBackgroundSurface(surface, width, height)
    }

    fun updateGpuBackgroundSize(width: Int, height: Int) {
        gpuProcessor.updateBackgroundSize(width, height)
    }

    fun detachGpuBackgroundSurface(surfaceToRelease: Surface?, texture: android.graphics.SurfaceTexture) {
        gpuProcessor.detachBackgroundSurface(surfaceToRelease, texture)
    }

    fun bind(
        owner: LifecycleOwner,
        view: PreviewView,
        width: Int,
        height: Int,
        samples: Int,
        renderMode: PreviewRenderMode = PreviewRenderMode.AUTO_GPU,
        forceGpuRetry: Boolean = false
    ) {
        autoRecoveryAttempts = 0
        bindInternal(
            owner = owner,
            view = view,
            width = width,
            height = height,
            samples = samples,
            renderMode = renderMode,
            isAutoRetry = false,
            forceGpuRetry = forceGpuRetry
        )
    }

    private fun bindInternal(
        owner: LifecycleOwner,
        view: PreviewView,
        width: Int,
        height: Int,
        samples: Int,
        renderMode: PreviewRenderMode,
        isAutoRetry: Boolean,
        forceGpuRetry: Boolean = false
    ) {
        unbind()
        val switchingBackToAutoGpu = renderMode == PreviewRenderMode.AUTO_GPU && lastConfiguredMode != PreviewRenderMode.AUTO_GPU
        if (switchingBackToAutoGpu || (forceGpuRetry && renderMode == PreviewRenderMode.AUTO_GPU)) {
            // 仅当用户手动切回自动 GPU 或点击“重新连接”时重置 GPU 降级状态；普通切画幅/切镜头保持已降级状态避免反复超时黑屏
            sessionGpuFallback = false
        }
        lastConfiguredMode = renderMode
        val token = generation
        activeBindRequest = ActiveBindRequest(token, owner, view, width, height, samples, renderMode)
        session.value = CameraSessionState.Binding
        scheduleBindTimeout(token)

        val preferGpu = renderMode == PreviewRenderMode.AUTO_GPU && !sessionGpuFallback
        if (preferGpu) {
            gpuProcessor.resetSessionState(allowEglRetry = switchingBackToAutoGpu || forceGpuRetry)
            PreviewDiagnosticsBus.update {
                it.copy(
                    activeEngine = "GLES 3.0 启动中（等待首帧校验）",
                    configuredMode = renderMode,
                    fallbackTriggered = false
                )
            }
        } else if (renderMode == PreviewRenderMode.COMPAT_RENDER_EFFECT) {
            PreviewDiagnosticsBus.update {
                it.copy(
                    activeEngine = "兼容直通预览（用户手动锁定）",
                    configuredMode = renderMode,
                    fallbackTriggered = false,
                    lastDetail = "已按设置使用 PreviewView + RenderEffect 直通模式"
                )
            }
        } else {
            PreviewDiagnosticsBus.update {
                it.copy(
                    activeEngine = "兼容直通预览（GPU 异常自动回退）",
                    configuredMode = renderMode,
                    fallbackTriggered = true
                )
            }
        }

        val future = ProcessCameraProvider.getInstance(app)
        future.addListener({
            if (generation != token) return@addListener
            try {
                val p = future.get()
                provider = p
                val back = p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                val selfie = p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
                check(back || selfie)
                val useFront = !back || (front.value && selfie)
                if (front.value != useFront) {
                    front.value = useFront
                    return@addListener
                }
                val selector = if (useFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                val rotation = view.display?.rotation ?: Surface.ROTATION_0
                // 预览分辨率上限按取景框像素预算收敛（<=1280×1280 级别），避免 HAL 协商 4K 预览流拖慢首帧与 GPU 渲染
                val dm = app.resources.displayMetrics
                val viewShort = minOf(view.width, view.height).takeIf { it > 0 } ?: dm.widthPixels
                val viewLong = maxOf(view.width, view.height).takeIf { it > 0 } ?: (dm.widthPixels * 4 / 3)
                val targetShort = viewShort.coerceIn(720, 1080)
                val targetLong = viewLong.coerceIn(targetShort, 1440)
                val previewResolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(targetLong, targetShort),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()
                val preview = Preview.Builder()
                    .setTargetRotation(rotation)
                    .setResolutionSelector(previewResolutionSelector)
                    .build()
                preview.setSurfaceProvider(view.surfaceProvider)
                val shot = ImageCapture.Builder().setTargetRotation(rotation)
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setJpegQuality(98).build()
                val blurEnabled = samples > 0
                val analysis = if (blurEnabled) {
                    ImageAnalysis.Builder().setTargetRotation(rotation)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build().also {
                            it.setAnalyzer(executor, AmbientSampler(samples, useFront, main) { frame ->
                                if (token == generation) scene.value = frame
                            })
                        }
                } else {
                    scene.value = null
                    null
                }
                val viewport = ViewPort.Builder(Rational(width, height), rotation)
                    .setScaleType(ViewPort.FILL_CENTER).build()

                fun start(withGpuEffect: Boolean, vararg cases: UseCase): Camera {
                    useCases = cases.toList()
                    val group = UseCaseGroup.Builder().setViewPort(viewport)
                    if (withGpuEffect) {
                        val effect = FilmPreviewCameraEffect(gpuProcessor.glExecutor, gpuProcessor) { err ->
                            android.util.Log.w("FlowCam", "GPU CameraEffect runtime error; rebinding RenderEffect fallback", err)
                            main.execute {
                                triggerSilentGpuFallback("CameraEffect 回调错误: ${err.message ?: err.javaClass.simpleName}")
                            }
                        }
                        group.addEffect(effect)
                    }
                    cases.forEach { group.addUseCase(it) }
                    return p.bindToLifecycle(owner, selector, group.build())
                }

                // 优先挂载 GLES 3.0 SurfaceProcessor 单路纹理渲染（同时输出清晰取景与 GPU 模糊背景）
                val bound = if (preferGpu) {
                    try {
                        analysis?.clearAnalyzer()
                        start(true, preview, shot)
                    } catch (e: IllegalArgumentException) {
                        android.util.Log.w("FlowCam", "GPU CameraEffect unsupported on stream; falling back to RenderEffect", e)
                        sessionGpuFallback = true
                        PreviewDiagnosticsBus.update {
                            it.copy(
                                activeEngine = "兼容直通预览（GPU 异常自动回退）",
                                configuredMode = renderMode,
                                fallbackTriggered = true,
                                lastDetail = "CameraX 流组合不支持 CameraEffect: ${e.message}"
                            )
                        }
                        p.unbind(preview, shot)
                        if (analysis != null) {
                            try {
                                start(false, preview, shot, analysis)
                            } catch (_: IllegalArgumentException) {
                                analysis.clearAnalyzer()
                                p.unbind(preview, shot, analysis)
                                scene.value = null
                                start(false, preview, shot)
                            }
                        } else {
                            start(false, preview, shot)
                        }
                    }
                } else {
                    if (analysis != null) {
                        try {
                            start(false, preview, shot, analysis)
                        } catch (_: IllegalArgumentException) {
                            // 部分设备不能同时输出三路，保留取景和拍照。
                            analysis.clearAnalyzer()
                            p.unbind(preview, shot, analysis)
                            scene.value = null
                            start(false, preview, shot)
                        }
                    } else {
                        start(false, preview, shot)
                    }
                }

                camera = bound
                capture = shot
                // 硬件探测容错：个别机型 Camera2 属性异常绝不拆掉已经成功绑定的摄像头
                hardware.value = runCatching {
                    val manager = app.getSystemService(CameraManager::class.java)
                    if (manager != null) bound.cameraInfo.probe(manager, back && selfie)
                    else CameraHardwareProfile(canFlip = back && selfie)
                }.getOrElse { probeError ->
                    android.util.Log.w("FlowCam", "Camera2 capability probe failed; using safe default profile", probeError)
                    CameraHardwareProfile(canFlip = back && selfie)
                }
                bound.cameraInfo.cameraState.observe(owner, cameraState)
                exposure.value = bound.cameraInfo.exposureState.exposureCompensationIndex
                setFlashMode(flash)
                bound.cameraInfo.zoomState.observe(owner, zoomObserver)
                sendZoom(bound, clampZoom(requestedZoom), true)
                val negotiated = preview.resolutionInfo?.resolution
                if (negotiated != null) {
                    PreviewDiagnosticsBus.update {
                        it.copy(lastDetail = "预览协商分辨率 ${negotiated.width}×${negotiated.height}（目标上限 ${targetLong}×${targetShort}）")
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("FlowCam", "Camera bind", e)
                unbind()
                session.value = CameraSessionState.Failed("无法启动相机，请检查权限或重试")
            }
        }, main)
    }

    fun unbind() {
        generation++
        focusToken++
        cancelFirstFrameWatchdog()
        cancelBindTimeout()
        cancelAutoRecovery()
        activeBindRequest = null
        cancelZoom()
        camera?.cameraInfo?.zoomState?.removeObserver(zoomObserver)
        camera?.cameraInfo?.cameraState?.removeObserver(cameraState)
        useCases.filterIsInstance<ImageAnalysis>().forEach { it.clearAnalyzer() }
        provider?.unbind(*useCases.toTypedArray())
        camera = null
        capture = null
        useCases = emptyList()
        lock.value = false
        session.value = CameraSessionState.Idle
    }

    fun dispose() {
        unbind()
        gpuProcessor.release()
        executor.shutdown()
        sounds?.release()
        sounds = null
    }

    override fun toggleLensFacing() {
        if (!hardware.value.canFlip) return
        cancelZoom()
        requestedZoom = 1f
        scene.value = null
        front.value = !front.value
    }

    override fun setFlashMode(mode: FlashMode) {
        flash = mode
        capture?.flashMode = when (if (hardware.value.hasFlashUnit) mode else FlashMode.OFF) {
            FlashMode.ON -> ImageCapture.FLASH_MODE_ON
            FlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
            FlashMode.OFF -> ImageCapture.FLASH_MODE_OFF
        }
    }

    private fun clampZoom(value: Float) =
        value.coerceIn(hardware.value.minZoomRatio, hardware.value.maxZoomRatio)

    private fun cancelZoom() {
        zoomToken++
        zoomAnimator?.cancel()
        zoomAnimator = null
        pinchFrame?.let { Choreographer.getInstance().removeFrameCallback(it) }
        pinchFrame = null
    }

    fun beginPinch(): Int {
        cancelZoom()
        requestedZoom = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: zoom.value
        return zoomToken
    }

    fun pinch(token: Int, factor: Float) {
        if (token != zoomToken) return
        requestedZoom = clampZoom(requestedZoom * factor)
        if (pinchFrame != null) return
        pinchFrame = Choreographer.FrameCallback {
            pinchFrame = null
            camera?.let { sendZoom(it, requestedZoom, false) }
        }.also { Choreographer.getInstance().postFrameCallback(it) }
    }

    fun endPinch(token: Int) {
        if (token != zoomToken) return
        pinchFrame?.let { Choreographer.getInstance().removeFrameCallback(it) }
        pinchFrame = null
        camera?.let { sendZoom(it, requestedZoom, true) }
    }

    override fun requestZoomRatio(ratio: Float) {
        val c = camera ?: return
        cancelZoom()
        val ramp = ZoomRamp(c.cameraInfo.zoomState.value?.zoomRatio ?: zoom.value, clampZoom(ratio))
        zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ramp.durationMs
            interpolator = null
            addUpdateListener {
                val t = it.animatedFraction
                sendZoom(c, ramp.at(t), t >= 1f)
            }
            start()
        }
    }

    // CameraX 会取消被下一帧替代的请求，仅末帧回调可校正倍率或提示失败。
    private fun sendZoom(c: Camera, value: Float, last: Boolean) {
        requestedZoom = value
        val task = c.cameraControl.setZoomRatio(value)
        if (!last) return
        val token = zoomToken
        task.addListener({
            if (camera === c && token == zoomToken) {
                runCatching { task.get() }.onFailure { notice.value = "无法调整倍率" }
                requestedZoom = c.cameraInfo.zoomState.value?.zoomRatio ?: zoom.value
            }
        }, main)
    }

    fun compensate(direction: Int) {
        val c = camera ?: return
        val index = (exposure.value + direction).coerceIn(hardware.value.exposure)
        val task = c.cameraControl.setExposureCompensationIndex(index)
        task.addListener({
            if (camera === c) runCatching { task.get() }
                .onSuccess { exposure.value = it }
                .onFailure { notice.value = "曝光调整未生效" }
        }, main)
    }

    fun focus(view: PreviewView, x: Float, y: Float, hold: Boolean) {
        val c = camera ?: return
        val hw = hardware.value
        if (hold && !hw.supportsAeAfLock) {
            notice.value = "本镜头不支持 AE/AF 锁定"
            return
        }
        val token = ++focusToken
        val ctrl = c.cameraControl
        val interop = Camera2CameraControl.from(ctrl)
        interop.clearCaptureRequestOptions()
        ctrl.cancelFocusAndMetering()
        if (lock.value) {
            lock.value = false
            notice.value = "已解除锁定"
            return
        }
        val point = view.meteringPointFactory.createPoint(x, y)
        val mode = (if (hw.supportsAf) FocusMeteringAction.FLAG_AF else 0) or
            (if (hw.supportsAe) FocusMeteringAction.FLAG_AE else 0)
        if (mode == 0) return
        val action = FocusMeteringAction.Builder(point, mode).apply {
            if (hold) disableAutoCancel()
        }.build()
        if (!c.cameraInfo.isFocusMeteringSupported(action)) {
            notice.value = "该镜头不支持点按测光对焦"
            return
        }
        val task = ctrl.startFocusAndMetering(action)
        task.addListener({
            if (token != focusToken) return@addListener
            if (runCatching { task.get().isFocusSuccessful }.getOrDefault(false).not() && hw.supportsAf) {
                ctrl.cancelFocusAndMetering()
                notice.value = "对焦未成功"
            } else if (hold) {
                val ae = interop.setCaptureRequestOptions(CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true).build())
                ae.addListener({
                    if (token == focusToken) {
                        lock.value = runCatching { ae.get() }.isSuccess
                        if (!lock.value) {
                            ctrl.cancelFocusAndMetering()
                            notice.value = "锁定失败"
                        }
                    }
                }, main)
            }
        }, main)
    }

    fun onShutter(enabled: Boolean) {
        // 在准备原片文件之前停止推拉，避免写盘期间倍率继续走向目标档位。
        cancelZoom()
        requestedZoom = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: zoom.value
        if (!enabled && (android.os.Build.VERSION.SDK_INT < 33 || !android.media.MediaActionSound.mustPlayShutterSound())) return
        runCatching {
            val player = sounds ?: android.media.MediaActionSound().also { sounds = it }
            player.play(android.media.MediaActionSound.SHUTTER_CLICK)
        }
    }

    suspend fun take(file: File, onLateSaved: () -> Unit = {}) = suspendCancellableCoroutine<Unit> { continuation ->
        val shot = checkNotNull(capture) { "相机尚未就绪" }
        check(session.value is CameraSessionState.Active) { "相机未处于活跃取景状态" }
        val finished = AtomicBoolean(false)
        // 超时仅终止等待；CameraX 回调仍可能迟到成功，届时通过 onLateSaved 立即通知待导出队列恢复。
        val timeoutRunnable = Runnable {
            if (finished.compareAndSet(false, true) && continuation.isActive) {
                continuation.resumeWithException(IllegalStateException("拍照超时，请重试"))
            }
        }
        mainHandler.postDelayed(timeoutRunnable, TAKE_PICTURE_TIMEOUT_MS)
        continuation.invokeOnCancellation {
            mainHandler.removeCallbacks(timeoutRunnable)
            finished.set(true)
        }
        val options = ImageCapture.OutputFileOptions.Builder(file)
            .setMetadata(ImageCapture.Metadata().apply { isReversedHorizontal = front.value }).build()
        shot.takePicture(options, main, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                mainHandler.removeCallbacks(timeoutRunnable)
                if (finished.compareAndSet(false, true)) {
                    if (continuation.isActive) continuation.resume(Unit)
                } else {
                    // 已超时但 CameraX 迟到落盘成功：立刻触发后台恢复，无需等到下次重启
                    onLateSaved()
                }
            }
            override fun onError(exception: ImageCaptureException) {
                mainHandler.removeCallbacks(timeoutRunnable)
                if (finished.compareAndSet(false, true)) {
                    runCatching { file.delete() }
                    if (continuation.isActive) {
                        continuation.resumeWithException(exception)
                    }
                }
            }
        })
    }
}
