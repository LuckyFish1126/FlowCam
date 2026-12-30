package com.flowcam.core.camera

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import androidx.core.util.Consumer
import com.flowcam.core.common.RenderQualityTier
import com.flowcam.core.graphics.FilmShaderSource
import com.flowcam.core.graphics.GlShaderUtils
import com.flowcam.core.graphics.Lut3DData
import com.flowcam.core.graphics.model.ColorGradingParams
import com.flowcam.core.graphics.model.FilterPreset
import com.flowcam.core.graphics.model.ImageProcessingPipeline
import com.flowcam.core.graphics.model.RenderQualitySpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max

/**
 * CameraX 1.4.2 官方 CameraEffect 封装，将 OpenGL ES 3.0 FilmSurfaceProcessor 挂载到 Preview 流。
 */
internal class FilmPreviewCameraEffect(
    executor: Executor,
    processor: SurfaceProcessor,
    onError: Consumer<Throwable>
) : CameraEffect(PREVIEW, executor, processor, onError)

/**
 * 基于 OpenGL ES 3.0 + EGL 1.4 的单路 OES 纹理实时渲染管线（CameraX SurfaceProcessor）。
 *
 * 渲染数据流：
 * 1. CameraX 单路相机纹理 -> External OES SurfaceTexture
 * 2. Pass 1（清晰主取景器）：经 GLSL 300 es 胶片着色器渲染到 PreviewView 的 SurfaceOutput
 * 3. Pass 2~4（GPU 动态模糊背景，仅当背景 Surface 已挂接时）：
 *    同一 OES 纹理降采样渲染到 FBO_A -> 水平高斯模糊 FBO_B -> 垂直高斯模糊 FBO_A -> 输出至背景 TextureView
 * 4. 节流亮度估算（每 ~240ms 从极小 FBO 读取 4×4 均值 + EMA 平滑阻尼），杜绝背景明暗闪烁。
 *
 * 线程与生命周期：
 * - 全部 EGL/GL 操作严格收敛于专用 HandlerThread("FlowCam-GL")；
 * - 所有参数更新均为无锁 AtomicReference，拖动调色面板时不重建摄像头或阻塞主线程；
 * - 若设备驱动不支持 GLES 3.0 或 EGL 初始化失败，立即置 gpuActive=false 供外层回退到 RenderEffect 降级链路。
 */
class FilmSurfaceProcessor(
    private val onFirstFrameRendered: (width: Int, height: Int) -> Unit = { _, _ -> },
    private val onPipelineFailure: (reason: String) -> Unit = {}
) : SurfaceProcessor, ImageProcessingPipeline {

    companion object {
        private const val TAG = "FlowCamGlProcessor"
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private const val EGL_OPENGL_ES3_BIT_KHR = 0x0040

        private val IDENTITY_MATRIX = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f
        )

        private val FULLSCREEN_QUAD = floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f
        )
    }

    private val glThread = HandlerThread("FlowCam-GL").apply { start() }
    private val glHandler = Handler(glThread.looper)

    /** 统一包装 GL 线程任务：任何驱动异常均被兜底上报回退，严禁未捕获异常崩掉主进程 */
    private inline fun postGl(crossinline block: () -> Unit) {
        if (released.get()) return
        glHandler.post {
            try {
                block()
            } catch (t: Throwable) {
                Log.e(TAG, "Unhandled exception on FlowCam-GL thread", t)
                reportFailureOnce("GL 线程异常: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    val glExecutor: Executor = Executor { command ->
        postGl { command.run() }
    }

    /** 专用于 CameraX Surface 释放回调的执行器：即使已进入 release() 流程也必须排入 GL 线程完成安全清理 */
    private val glReleaseExecutor: Executor = Executor { command ->
        val task = Runnable {
            try {
                command.run()
            } catch (t: Throwable) {
                Log.w(TAG, "Surface release callback failed on FlowCam-GL", t)
            }
        }
        if (!glHandler.post(task)) {
            task.run()
        }
    }

    private val released = AtomicBoolean(false)
    private val glShutdownCompleted = AtomicBoolean(false)
    private val firstGoodFrameDelivered = AtomicBoolean(false)
    private val failureReportedForSession = AtomicBoolean(false)

    private class InputResource(
        val surfaceTexture: SurfaceTexture,
        val surface: Surface,
        val texId: Int,
        val disposed: AtomicBoolean = AtomicBoolean(false)
    )

    private val pendingInputs = LinkedHashSet<InputResource>()
    private var eglDisplayInitialized = false
    @Volatile var eglCleanupCount: Int = 0
        private set
    @Volatile var activeInputCount: Int = 0
        private set

    private val _gpuActive = MutableStateFlow(false)
    val gpuActive: StateFlow<Boolean> = _gpuActive.asStateFlow()

    private val _smoothedLuminance = MutableStateFlow(0.32f)
    val smoothedLuminance: StateFlow<Float> = _smoothedLuminance.asStateFlow()

    private val _renderedFrameCount = MutableStateFlow(0L)
    val renderedFrameCount: StateFlow<Long> = _renderedFrameCount.asStateFlow()

    private val paramsRef = AtomicReference(ColorGradingParams())
    private val qualityRef = AtomicReference(RenderQualityTier.HIGH)
    private val blurIntensityRef = AtomicReference(0.72f)
    private val backgroundBlurFrozen = AtomicBoolean(false)
    private val pendingLutRef = AtomicReference<Lut3DData?>(null)
    private val lutDirty = AtomicBoolean(false)

    @Volatile
    override var activePresetId: String = "instant"
        private set

    // EGL / GL 状态（仅在 glThread 访问；使用可空引用以兼容无 EGL 驱动或 Robolectric 环境）
    private var eglDisplay: EGLDisplay? = null
    private var eglContext: EGLContext? = null
    private var eglConfig: EGLConfig? = null
    private var dummySurface: EGLSurface? = null
    private var eglInitialized = false
    private var eglFailed = false
    private var eglFailureReason = ""

    private var oesProgram = 0
    private var blurProgram = 0
    private var blitProgram = 0
    private var oesUniforms: GlShaderUtils.FilmUniformLocations? = null
    private var blurTexMatrixLoc = -1
    private var blurTextureLoc = -1
    private var blurDirectionLoc = -1
    private var blurRadiusLoc = -1
    private var blitTexMatrixLoc = -1
    private var blitTextureLoc = -1
    private var blitDimAmountLoc = -1
    private var oesTextureId = 0
    private var lutTextureId = 0
    private var dummyLutTextureId = 0
    private var activeLutSize = 0
    private val quadBuffer = GlShaderUtils.createFloatBuffer(FULLSCREEN_QUAD)

    // 复用离屏模糊 FBO (Ping-Pong)
    private var fboSide = 0
    private val fboIds = IntArray(2)
    private val fboTextures = IntArray(2)
    private var bgPassDisabled = false

    // 输入 SurfaceTexture
    private var inputSurfaceTexture: SurfaceTexture? = null
    private var inputSurface: Surface? = null
    private var hasConsumedInputFrame = false
    private val stMatrix = FloatArray(16)
    private val outputTexMatrix = FloatArray(16)

    // 主取景输出 SurfaceOutput
    private var activeOutput: SurfaceOutput? = null
    private var previewEglSurface: EGLSurface? = null
    private var previewWidth = 1
    private var previewHeight = 1
    private var renderedFramesCount = 0L

    // 动态背景输出 Surface（由背景 TextureView 提供）
    private var bgSurface: Surface? = null
    private var bgEglSurface: EGLSurface? = null
    private var bgWidth = 1
    private var bgHeight = 1

    // 亮度采样节流（避免每帧 glReadPixels 与亮度闪烁）
    private var lastLumaSampleMs = 0L
    private var emaLuma = 0.32f
    private val lumaReadBuf = ByteBuffer.allocateDirect(4 * 4 * 4).order(ByteOrder.nativeOrder())

    /** 在每次新的相机绑定前重置首帧校验、单次失败上报标记与可重试 EGL 状态 */
    fun resetSessionState(allowEglRetry: Boolean = false) {
        firstGoodFrameDelivered.set(false)
        failureReportedForSession.set(false)
        _gpuActive.value = false
        postGl {
            hasConsumedInputFrame = false
            bgPassDisabled = false
            if (allowEglRetry && eglFailed && !eglInitialized) {
                eglFailed = false
                eglFailureReason = ""
            }
        }
    }

    private fun reportFailureOnce(reason: String) {
        _gpuActive.value = false
        if (failureReportedForSession.compareAndSet(false, true)) {
            Log.w(TAG, "GPU preview pipeline failure -> fallback: $reason")
            onPipelineFailure(reason)
        }
    }

    override fun updatePreset(preset: FilterPreset) {
        activePresetId = preset.id
        paramsRef.set(preset.defaultParams.clamped())
    }

    override fun updateGradingParams(params: ColorGradingParams) {
        paramsRef.set(params.clamped())
    }

    override fun updateQualityTier(tier: RenderQualityTier) {
        qualityRef.set(tier)
    }

    override fun updateBackgroundBlur(intensity: Float) {
        blurIntensityRef.set(intensity.coerceIn(0f, 1f))
    }

    /** 胶囊拖拉/弹簧形变期间冻结背景多遍高斯模糊，降低动画帧 GPU 竞争；落定后立即恢复 */
    fun setBackgroundBlurFrozen(frozen: Boolean) {
        backgroundBlurFrozen.set(frozen)
    }

    fun updateLut(lut: Lut3DData?) {
        pendingLutRef.set(lut)
        lutDirty.set(true)
    }

    /** 挂接全屏背景 TextureView 的 Surface，由同一 OES 纹理直接输出 GPU 高斯模糊背景 */
    fun attachBackgroundSurface(surface: Surface, width: Int, height: Int) {
        postGl {
            destroyBgSurfaceOnGl(releaseOwnedSurface = true)
            bgSurface = surface
            bgWidth = max(width, 1)
            bgHeight = max(height, 1)
            bgPassDisabled = false
            if (eglInitialized && surface.isValid) {
                bgEglSurface = createWindowSurfaceSafe(surface)
            }
        }
    }

    fun updateBackgroundSize(width: Int, height: Int) {
        postGl {
            bgWidth = max(width, 1)
            bgHeight = max(height, 1)
        }
    }

    /**
     * 时序安全地解绑背景 Surface：先在 GL 线程销毁 EGLSurface，再释放底层 Surface，
     * 杜绝主线程提前 release() 与 GL 线程 eglSwapBuffers() 并发冲突导致的黑屏或原生崩溃。
     */
    fun detachBackgroundSurface(surfaceToRelease: Surface? = null, texture: SurfaceTexture? = null) {
        // TextureView 返回 false 后由此处接管纹理，EGL 解绑后才能释放生产者和消费者。
        val detach = Runnable {
            try {
                if (surfaceToRelease != null && surfaceToRelease === bgSurface) {
                    destroyBgSurfaceOnGl(releaseOwnedSurface = true)
                } else {
                    surfaceToRelease?.release()
                }
            } catch (failure: Throwable) {
                Log.w(TAG, "背景解绑失败", failure)
            } finally {
                runCatching { texture?.release() }
            }
        }
        // 退出消息循环后 EGL 清理已执行完，此时直接回收剩余引用。
        if (!glHandler.post(detach)) {
            runCatching { surfaceToRelease?.release() }
            runCatching { texture?.release() }
        }
    }

    private fun makeDummyCurrentOnGl() {
        val disp = eglDisplay
        val ctx = eglContext
        val dummy = dummySurface
        if (isValidDisplay(disp) && isValidContext(ctx) && isValidSurface(dummy)) {
            EGL14.eglMakeCurrent(disp, dummy, dummy, ctx)
        }
    }

    private fun createOesTextureOnGl(): Int {
        val texIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)
        val id = texIds[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        return id
    }

    override fun onInputSurface(request: SurfaceRequest) {
        if (released.get()) {
            request.willNotProvideSurface()
            return
        }
        postGl {
            if (released.get()) {
                request.willNotProvideSurface()
                return@postGl
            }
            if (!ensureEglInitialized()) {
                request.willNotProvideSurface()
                reportFailureOnce(eglFailureReason.ifBlank { "EGL/GLES 3.0 初始化失败" })
                return@postGl
            }
            makeDummyCurrentOnGl()
            hasConsumedInputFrame = false
            val texId = createOesTextureOnGl()
            oesTextureId = texId
            val resolution = request.resolution
            val st = SurfaceTexture(texId).apply {
                setDefaultBufferSize(resolution.width, resolution.height)
                setOnFrameAvailableListener({ renderAvailableFrame(this, texId) }, glHandler)
            }
            val surface = Surface(st)
            val resource = InputResource(st, surface, texId)
            pendingInputs.add(resource)
            activeInputCount = pendingInputs.size
            inputSurfaceTexture = st
            inputSurface = surface
            request.provideSurface(surface, glReleaseExecutor) {
                releaseInputResourceOnGl(resource)
            }
        }
    }

    /** 在 GL 线程幂等释放单个输入流资源（无 double-release），全部归还后自动收尾 EGL 与线程 */
    private fun releaseInputResourceOnGl(resource: InputResource) {
        if (!resource.disposed.compareAndSet(false, true)) return
        runCatching { resource.surfaceTexture.setOnFrameAvailableListener(null) }
        runCatching { resource.surfaceTexture.release() }
        runCatching { resource.surface.release() }
        if (eglInitialized && resource.texId != 0) {
            runCatching {
                makeDummyCurrentOnGl()
                GLES30.glDeleteTextures(1, intArrayOf(resource.texId), 0)
            }
        }
        pendingInputs.remove(resource)
        activeInputCount = pendingInputs.size
        if (inputSurfaceTexture === resource.surfaceTexture) {
            inputSurfaceTexture = null
            inputSurface = null
            oesTextureId = 0
            hasConsumedInputFrame = false
        }
        if (released.get() && pendingInputs.isEmpty()) {
            finishReleaseOnGl(forceDrainInputs = false)
        }
    }

    override fun onOutputSurface(surfaceOutput: SurfaceOutput) {
        if (released.get()) {
            surfaceOutput.close()
            return
        }
        postGl {
            if (!ensureEglInitialized()) {
                surfaceOutput.close()
                reportFailureOnce(eglFailureReason.ifBlank { "EGL/GLES 3.0 输出面初始化失败" })
                return@postGl
            }
            closeActiveOutputOnGl()
            activeOutput = surfaceOutput
            previewWidth = max(surfaceOutput.size.width, 1)
            previewHeight = max(surfaceOutput.size.height, 1)
            val surface = surfaceOutput.getSurface(glExecutor) {
                // 身份校验：仅当回调归属当前活跃 SurfaceOutput 时才关闭，防止旧输出面延迟关闭误杀新取景流
                if (activeOutput === surfaceOutput) {
                    closeActiveOutputOnGl()
                } else {
                    runCatching { surfaceOutput.close() }
                }
            }
            val created = createWindowSurfaceSafe(surface)
            previewEglSurface = created
            if (!isValidSurface(created)) {
                val eglErr = EGL14.eglGetError()
                reportFailureOnce("预览 EGLSurface 创建失败 (0x${eglErr.toString(16)})")
                return@postGl
            }
            // 不再提前置 gpuActive=true；仅在首帧无 GL 错误完成 swapBuffers 后才激活。
            // 若在 onOutputSurface 到达前已有输入帧被排空缓存，立即渲染首帧。
            if (hasConsumedInputFrame) {
                renderCurrentTextureToOutputs()
            }
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        _gpuActive.value = false
        glHandler.post {
            try {
                closeActiveOutputOnGl()
                destroyBgSurfaceOnGl(releaseOwnedSurface = true)
                if (pendingInputs.isEmpty()) {
                    finishReleaseOnGl(forceDrainInputs = false)
                } else {
                    // 等待 CameraX 通过 glReleaseExecutor 归还全部输入 Surface；2.5s 兜底防止线程永久滞留
                    glHandler.postDelayed({ finishReleaseOnGl(forceDrainInputs = true) }, 2_500L)
                }
            } catch (failure: Throwable) {
                Log.w(TAG, "GL 资源清理异常", failure)
                finishReleaseOnGl(forceDrainInputs = true)
            }
        }
    }

    private fun finishReleaseOnGl(forceDrainInputs: Boolean) {
        if (!glShutdownCompleted.compareAndSet(false, true)) return
        try {
            if (forceDrainInputs && pendingInputs.isNotEmpty()) {
                val snapshot = pendingInputs.toList()
                for (res in snapshot) {
                    if (res.disposed.compareAndSet(false, true)) {
                        runCatching { res.surfaceTexture.setOnFrameAvailableListener(null) }
                        runCatching { res.surfaceTexture.release() }
                        runCatching { res.surface.release() }
                        if (eglInitialized && res.texId != 0) {
                            runCatching {
                                makeDummyCurrentOnGl()
                                GLES30.glDeleteTextures(1, intArrayOf(res.texId), 0)
                            }
                        }
                    }
                    pendingInputs.remove(res)
                }
                activeInputCount = pendingInputs.size
                inputSurfaceTexture = null
                inputSurface = null
                oesTextureId = 0
                hasConsumedInputFrame = false
            }
            destroyEglOnGl(releaseOwnedBgSurface = true)
        } catch (failure: Throwable) {
            Log.w(TAG, "GL 最终收尾异常", failure)
        } finally {
            glThread.quitSafely()
        }
    }

    /** 统一在 GL 线程清理全部 EGL/GLES 资源，供初始化失败回滚与 release() 复用，避免半初始化资源泄露 */
    private fun destroyEglOnGl(releaseOwnedBgSurface: Boolean) {
        eglCleanupCount++
        runCatching { closeActiveOutputOnGl() }
        runCatching { destroyBgSurfaceOnGl(releaseOwnedSurface = releaseOwnedBgSurface) }
        if (eglInitialized || isValidContext(eglContext)) {
            runCatching { makeDummyCurrentOnGl() }
            runCatching { destroyFbosOnGl() }
            if (lutTextureId != 0) {
                runCatching { GLES30.glDeleteTextures(1, intArrayOf(lutTextureId), 0) }
                lutTextureId = 0
                activeLutSize = 0
            }
            if (dummyLutTextureId != 0) {
                runCatching { GLES30.glDeleteTextures(1, intArrayOf(dummyLutTextureId), 0) }
                dummyLutTextureId = 0
            }
            if (oesProgram != 0) { runCatching { GLES30.glDeleteProgram(oesProgram) }; oesProgram = 0 }
            if (blurProgram != 0) { runCatching { GLES30.glDeleteProgram(blurProgram) }; blurProgram = 0 }
            if (blitProgram != 0) { runCatching { GLES30.glDeleteProgram(blitProgram) }; blitProgram = 0 }
            oesUniforms = null
        }
        val disp = eglDisplay
        if (isValidDisplay(disp)) {
            if (eglDisplayInitialized) {
                runCatching {
                    EGL14.eglMakeCurrent(disp, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                }
                if (isValidSurface(dummySurface)) {
                    runCatching { EGL14.eglDestroySurface(disp, dummySurface) }
                }
                if (isValidContext(eglContext)) {
                    runCatching { EGL14.eglDestroyContext(disp, eglContext) }
                }
                runCatching { EGL14.eglTerminate(disp) }
            }
        }
        dummySurface = null
        eglContext = null
        eglConfig = null
        eglDisplay = null
        eglDisplayInitialized = false
        eglInitialized = false
    }

    private fun isValidDisplay(d: EGLDisplay?): Boolean = d != null && d != EGL14.EGL_NO_DISPLAY
    private fun isValidContext(c: EGLContext?): Boolean = c != null && c != EGL14.EGL_NO_CONTEXT
    private fun isValidSurface(s: EGLSurface?): Boolean = s != null && s != EGL14.EGL_NO_SURFACE

    private fun chooseEglConfig(disp: EGLDisplay): EGLConfig {
        val candidates = listOf(
            // 优先：GLES 3 + EGL_RECORDABLE_ANDROID（对齐 CameraX 官方 OpenGlRenderer 配置）
            intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
            ),
            // 备选 1：GLES 2 bit + EGL_RECORDABLE_ANDROID
            intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
            ),
            // 备选 2：通用最小配置
            intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE
            )
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        for (attribs in candidates) {
            if (EGL14.eglChooseConfig(disp, attribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
                val chosen = configs[0]
                if (chosen != null) return chosen
            }
        }
        error("eglChooseConfig failed (0x${EGL14.eglGetError().toString(16)})")
    }

    private fun ensureEglInitialized(): Boolean {
        if (eglInitialized) return true
        if (eglFailed) return false
        return try {
            val disp = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(isValidDisplay(disp)) { "eglGetDisplay failed" }
            eglDisplay = disp
            val version = IntArray(2)
            check(EGL14.eglInitialize(disp, version, 0, version, 1)) { "eglInitialize failed" }
            eglDisplayInitialized = true

            val cfg = chooseEglConfig(disp)
            eglConfig = cfg
            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            val ctx = EGL14.eglCreateContext(disp, cfg, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            check(isValidContext(ctx)) { "eglCreateContext GLES3 failed (0x${EGL14.eglGetError().toString(16)})" }
            eglContext = ctx

            val pbufferAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
            val pbuf = EGL14.eglCreatePbufferSurface(disp, cfg, pbufferAttribs, 0)
            check(isValidSurface(pbuf)) { "Dummy pbuffer failed" }
            dummySurface = pbuf
            check(EGL14.eglMakeCurrent(disp, pbuf, pbuf, ctx)) { "eglMakeCurrent failed" }

            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            GLES30.glDisable(GLES30.GL_CULL_FACE)
            GLES30.glDisable(GLES30.GL_BLEND)

            oesProgram = GlShaderUtils.linkProgram(
                FilmShaderSource.FULLSCREEN_VERTEX_SHADER,
                FilmShaderSource.LIVE_OES_FRAGMENT_SHADER
            )
            blurProgram = GlShaderUtils.linkProgram(
                FilmShaderSource.FULLSCREEN_VERTEX_SHADER,
                FilmShaderSource.SEPARABLE_BLUR_FRAGMENT_SHADER
            )
            blitProgram = GlShaderUtils.linkProgram(
                FilmShaderSource.FULLSCREEN_VERTEX_SHADER,
                FilmShaderSource.BACKGROUND_BLIT_FRAGMENT_SHADER
            )

            // 一次性缓存全部 uniform location，杜绝每帧数十次 glGetUniformLocation JNI 查表开销
            oesUniforms = GlShaderUtils.resolveFilmUniforms(oesProgram)
            blurTexMatrixLoc = GLES30.glGetUniformLocation(blurProgram, "uTexMatrix")
            blurTextureLoc = GLES30.glGetUniformLocation(blurProgram, "uTexture")
            blurDirectionLoc = GLES30.glGetUniformLocation(blurProgram, "uDirection")
            blurRadiusLoc = GLES30.glGetUniformLocation(blurProgram, "uRadius")
            blitTexMatrixLoc = GLES30.glGetUniformLocation(blitProgram, "uTexMatrix")
            blitTextureLoc = GLES30.glGetUniformLocation(blitProgram, "uTexture")
            blitDimAmountLoc = GLES30.glGetUniformLocation(blitProgram, "uDimAmount")

            // 创建 1×1×1 占位 3D 纹理，彻底消除 samplerExternalOES 与 sampler3D 共享纹理单元 0 导致的 GL_INVALID_OPERATION 黑屏
            dummyLutTextureId = GlShaderUtils.createDummyTexture3D()
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)

            bgSurface?.takeIf { it.isValid }?.let { surface ->
                bgEglSurface = createWindowSurfaceSafe(surface)
            }

            eglInitialized = true
            true
        } catch (t: Throwable) {
            Log.w(TAG, "GLES 3.0 SurfaceProcessor initialization failed; cleaning partial EGL resources", t)
            // 先统一清理半初始化 EGL/GLES 资源，再置 eglFailed，避免重试或退出时泄露句柄
            destroyEglOnGl(releaseOwnedBgSurface = false)
            eglFailed = true
            eglFailureReason = t.message ?: t.javaClass.simpleName
            _gpuActive.value = false
            false
        }
    }

    private fun renderAvailableFrame(st: SurfaceTexture, texId: Int) {
        if (released.get() || !eglInitialized) return
        if (inputSurfaceTexture !== st || oesTextureId != texId || texId == 0) return
        val disp = eglDisplay ?: return
        val ctx = eglContext ?: return

        val prevSurf = previewEglSurface
        val outputReady = activeOutput != null && isValidSurface(prevSurf)

        try {
            if (outputReady && prevSurf != null) {
                if (!EGL14.eglMakeCurrent(disp, prevSurf, prevSurf, ctx)) {
                    val eglErr = EGL14.eglGetError()
                    reportFailureOnce("eglMakeCurrent(preview) 失败 (0x${eglErr.toString(16)})")
                    return
                }
                st.updateTexImage()
                st.getTransformMatrix(stMatrix)
                hasConsumedInputFrame = true
                renderCurrentTextureToOutputs()
            } else if (isValidSurface(dummySurface)) {
                // 输出 Surface 尚未就绪时仍排空相机帧，防止 Android HAL BufferQueue 阻塞停帧
                if (EGL14.eglMakeCurrent(disp, dummySurface, dummySurface, ctx)) {
                    st.updateTexImage()
                    st.getTransformMatrix(stMatrix)
                    hasConsumedInputFrame = true
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Frame render error", t)
            reportFailureOnce("帧渲染异常: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun renderCurrentTextureToOutputs() {
        val output = activeOutput ?: return
        val disp = eglDisplay ?: return
        val ctx = eglContext ?: return
        val prevSurf = previewEglSurface ?: return
        if (!isValidSurface(prevSurf)) return

        if (!EGL14.eglMakeCurrent(disp, prevSurf, prevSurf, ctx)) {
            val eglErr = EGL14.eglGetError()
            reportFailureOnce("eglMakeCurrent 失败 (0x${eglErr.toString(16)})")
            return
        }

        output.updateTransformMatrix(outputTexMatrix, stMatrix)
        syncPendingLutOnGl()

        val params = paramsRef.get()
        val tier = qualityRef.get()

        // Pass 1: 清晰主取景器直接渲染到 PreviewView SurfaceOutput
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, previewWidth, previewHeight)
        GlShaderUtils.clearGlErrors()
        drawFilmPass(outputTexMatrix, params, previewWidth, previewHeight, tier)

        val drawErr = GLES30.glGetError()
        if (drawErr != GLES30.GL_NO_ERROR) {
            reportFailureOnce("GLES 预览绘制错误 (0x${drawErr.toString(16)})")
            return
        }

        val swapped = EGL14.eglSwapBuffers(disp, prevSurf)
        if (!swapped) {
            val eglErr = EGL14.eglGetError()
            if (eglErr != EGL14.EGL_SUCCESS) {
                reportFailureOnce("eglSwapBuffers 失败 (0x${eglErr.toString(16)})")
            }
            return
        }

        // 首帧确认无 GL/EGL 错误落盘后，正式激活 GPU 实时管线标志
        renderedFramesCount++
        if (firstGoodFrameDelivered.compareAndSet(false, true)) {
            _gpuActive.value = true
            _renderedFrameCount.value = renderedFramesCount
            onFirstFrameRendered(previewWidth, previewHeight)
        } else if (renderedFramesCount % 30L == 0L) {
            _renderedFrameCount.value = renderedFramesCount
        }

        // Pass 2~4: 同一 OES 纹理驱动 GPU 动态模糊背景（模糊强度为 0 或胶囊动画冻结期间跳过 FBO Pass）
        if (blurIntensityRef.get() > 0.005f &&
            !backgroundBlurFrozen.get() &&
            !bgPassDisabled &&
            isValidSurface(bgEglSurface)
        ) {
            runCatching {
                renderBlurredBackgroundPass(outputTexMatrix, params, tier)
            }.onFailure { err ->
                Log.w(TAG, "GPU blurred background pass failed; keeping main preview active", err)
                bgPassDisabled = true
            }
        }
    }

    private fun drawFilmPass(
        texMatrix: FloatArray,
        params: ColorGradingParams,
        width: Int,
        height: Int,
        tier: RenderQualityTier
    ) {
        val uniforms = oesUniforms ?: GlShaderUtils.resolveFilmUniforms(oesProgram).also { oesUniforms = it }
        GLES30.glUseProgram(oesProgram)
        GlShaderUtils.bindQuadAttributes(quadBuffer)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(uniforms.texture, 0)

        // 始终将 uLutTexture 显式绑定到纹理单元 1（无 LUT 时使用 1×1×1 占位纹理），杜绝 GLES 3.0 纹理单元类型冲突
        val boundLutTex = if (activeLutSize >= 2 && lutTextureId != 0) lutTextureId else dummyLutTextureId
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, boundLutTex)
        GLES30.glUniform1i(uniforms.lutTexture, 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)

        GlShaderUtils.uploadFilmUniforms(
            uniforms = uniforms,
            texMatrix = texMatrix,
            params = params,
            width = width,
            height = height,
            tier = tier,
            lutSize = activeLutSize
        )
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun renderBlurredBackgroundPass(
        texMatrix: FloatArray,
        params: ColorGradingParams,
        tier: RenderQualityTier
    ) {
        val spec = RenderQualitySpec.forTier(tier)
        ensureFbosOnGl(spec.backgroundFboSide)
        if (fboSide <= 0) return

        // 1. 降采样并同步应用当前胶片色调到 FBO[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboIds[0])
        GLES30.glViewport(0, 0, fboSide, fboSide)
        // 背景不需要颗粒和暗角，避免模糊后产生脏噪点
        val bgParams = params.copy(grain = 0f, vignette = 0f, bloom = 0f, softFocus = 0f)
        drawFilmPass(texMatrix, bgParams, fboSide, fboSide, RenderQualityTier.LOW)

        // 2. 分离式高斯模糊：水平 Pass (FBO[0] -> FBO[1]) + 垂直 Pass (FBO[1] -> FBO[0])
        val blurStrength = blurIntensityRef.get()
        val radius = 0.8f + blurStrength * 2.8f
        val passes = if (tier == RenderQualityTier.HIGH) 2 else 1

        GLES30.glUseProgram(blurProgram)
        GlShaderUtils.bindQuadAttributes(quadBuffer)
        GLES30.glUniformMatrix4fv(blurTexMatrixLoc, 1, false, IDENTITY_MATRIX, 0)
        GLES30.glUniform1i(blurTextureLoc, 0)

        repeat(passes) { passIdx ->
            val passRadius = radius * (1f + passIdx * 0.55f)
            // 水平
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboIds[1])
            GLES30.glViewport(0, 0, fboSide, fboSide)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTextures[0])
            GLES30.glUniform2f(blurDirectionLoc, 1f / fboSide, 0f)
            GLES30.glUniform1f(blurRadiusLoc, passRadius)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

            // 垂直
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboIds[0])
            GLES30.glViewport(0, 0, fboSide, fboSide)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTextures[1])
            GLES30.glUniform2f(blurDirectionLoc, 0f, 1f / fboSide)
            GLES30.glUniform1f(blurRadiusLoc, passRadius)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }

        // 3. 节流读取中心 4×4 采样估算亮度，EMA 平滑防止明暗跳变
        val now = SystemClock.elapsedRealtime()
        if (now - lastLumaSampleMs >= 240L && fboSide >= 4) {
            lastLumaSampleMs = now
            val ox = (fboSide - 4) / 2
            lumaReadBuf.clear()
            GLES30.glReadPixels(ox, ox, 4, 4, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, lumaReadBuf)
            var sum = 0f
            for (i in 0 until 16) {
                val r = (lumaReadBuf.get(i * 4).toInt() and 0xFF) / 255f
                val g = (lumaReadBuf.get(i * 4 + 1).toInt() and 0xFF) / 255f
                val b = (lumaReadBuf.get(i * 4 + 2).toInt() and 0xFF) / 255f
                sum += 0.2126f * r + 0.7152f * g + 0.0722f * b
            }
            val measured = (sum / 16f).coerceIn(0f, 1f)
            emaLuma += (measured - emaLuma) * 0.18f
            _smoothedLuminance.value = emaLuma
        }

        // 4. 合成输出至背景 TextureView Surface
        val disp = eglDisplay ?: return
        val ctx = eglContext ?: return
        val bgSurf = bgEglSurface ?: return
        if (!isValidSurface(bgSurf)) return
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (!EGL14.eglMakeCurrent(disp, bgSurf, bgSurf, ctx)) return
        GLES30.glViewport(0, 0, bgWidth, bgHeight)
        GLES30.glUseProgram(blitProgram)
        GlShaderUtils.bindQuadAttributes(quadBuffer)
        GLES30.glUniformMatrix4fv(blitTexMatrixLoc, 1, false, IDENTITY_MATRIX, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTextures[0])
        GLES30.glUniform1i(blitTextureLoc, 0)
        val dimAmount = 0.16f + emaLuma * 0.36f
        GLES30.glUniform1f(blitDimAmountLoc, dimAmount)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        EGL14.eglSwapBuffers(disp, bgSurf)
    }

    private fun syncPendingLutOnGl() {
        if (!lutDirty.compareAndSet(true, false)) return
        if (lutTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(lutTextureId), 0)
            lutTextureId = 0
            activeLutSize = 0
        }
        val lut = pendingLutRef.get()
        if (lut != null) {
            lutTextureId = GlShaderUtils.createTexture3D(lut)
            activeLutSize = lut.size
        }
    }

    private fun ensureFbosOnGl(targetSide: Int) {
        if (fboSide == targetSide && fboIds[0] != 0) return
        destroyFbosOnGl()
        fboSide = targetSide
        GLES30.glGenFramebuffers(2, fboIds, 0)
        GLES30.glGenTextures(2, fboTextures, 0)
        for (i in 0..1) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTextures[i])
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_RGBA8,
                targetSide,
                targetSide,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_UNSIGNED_BYTE,
                null
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboIds[i])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER,
                GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D,
                fboTextures[i],
                0
            )
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun destroyFbosOnGl() {
        if (fboIds[0] != 0 || fboIds[1] != 0) {
            GLES30.glDeleteFramebuffers(2, fboIds, 0)
            fboIds[0] = 0
            fboIds[1] = 0
        }
        if (fboTextures[0] != 0 || fboTextures[1] != 0) {
            GLES30.glDeleteTextures(2, fboTextures, 0)
            fboTextures[0] = 0
            fboTextures[1] = 0
        }
        fboSide = 0
    }

    private fun createWindowSurfaceSafe(surface: Surface): EGLSurface? {
        val disp = eglDisplay ?: return null
        val cfg = eglConfig ?: return null
        if (!isValidDisplay(disp) || !surface.isValid) return null
        return runCatching {
            val attribs = intArrayOf(EGL14.EGL_NONE)
            EGL14.eglCreateWindowSurface(disp, cfg, surface, attribs, 0)
        }.getOrNull()
    }

    private fun closeActiveOutputOnGl() {
        val disp = eglDisplay
        if (isValidSurface(previewEglSurface) && isValidDisplay(disp)) {
            if (isValidSurface(dummySurface) && isValidContext(eglContext)) {
                EGL14.eglMakeCurrent(disp, dummySurface, dummySurface, eglContext)
            }
            EGL14.eglDestroySurface(disp, previewEglSurface)
            previewEglSurface = null
        }
        activeOutput?.close()
        activeOutput = null
        _gpuActive.value = false
    }

    private fun destroyBgSurfaceOnGl(releaseOwnedSurface: Boolean = true) {
        val disp = eglDisplay
        if (isValidSurface(bgEglSurface) && isValidDisplay(disp)) {
            if (isValidSurface(dummySurface) && isValidContext(eglContext)) {
                EGL14.eglMakeCurrent(disp, dummySurface, dummySurface, eglContext)
            }
            EGL14.eglDestroySurface(disp, bgEglSurface)
            bgEglSurface = null
        }
        val oldSurface = bgSurface
        bgSurface = null
        if (releaseOwnedSurface && oldSurface != null) {
            runCatching { oldSurface.release() }
        }
    }
}
