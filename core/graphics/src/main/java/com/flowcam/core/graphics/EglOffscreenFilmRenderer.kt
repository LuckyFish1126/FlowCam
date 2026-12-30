package com.flowcam.core.graphics

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.util.Log
import com.flowcam.core.common.RenderQualityTier
import com.flowcam.core.graphics.model.ColorGradingParams
import com.flowcam.core.graphics.model.RenderQualitySpec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 离屏 EGL 1.4 / OpenGL ES 3.0 高分辨率胶片成片渲染器。
 * - 与实时预览 SurfaceProcessor 共用同一份 GLSL 300 es 胶片着色器源码；
 * - 按 RenderQualityTier + GL_MAX_TEXTURE_SIZE + 运行时内存预算计算安全输出分辨率；
 * - 任何 EGL / GLES 异常时自动无感降级到 CpuFilmProcessor，绝不阻断拍照保存。
 */
object EglOffscreenFilmRenderer {

    private const val TAG = "FlowCamEglExport"
    private const val EGL_OPENGL_ES3_BIT_KHR = 0x0040

    /** CPU 回退像素上限（4MP），防止单线程逐像素处理高分辨率图造成数十秒等待 */
    private const val CPU_FALLBACK_MAX_PIXELS = 4_000_000L

    private val IDENTITY_MATRIX = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f
    )

    private val QUAD_VERTICES = floatArrayOf(
        // X, Y, U, V (翻转 V 以匹配 Android Bitmap 顶部为 y=0)
        -1f, -1f, 0f, 0f,
         1f, -1f, 1f, 0f,
        -1f,  1f, 0f, 1f,
         1f,  1f, 1f, 1f
    )

    data class ExportBudget(val targetWidth: Int, val targetHeight: Int)

    // 源图、读回缓冲、成片及相纸预留按 20 B/像素估算，同时限制为堆的 1/3 和 70 MB。
    fun exportPixelBudget(maxHeapBytes: Long) = (maxHeapBytes / 60L).coerceIn(1L, 70_000_000L / 20L)

    /** 计算受档位上限、可用堆内存和 GL 最大纹理边长共同约束的安全导出尺寸 */
    fun computeSafeExportSize(
        srcWidth: Int,
        srcHeight: Int,
        tier: RenderQualityTier,
        maxHeapBytes: Long = Runtime.getRuntime().maxMemory(),
        maxTextureSize: Int = 4096
    ): ExportBudget {
        val spec = RenderQualitySpec.forTier(tier)
        val memPixelBudget = exportPixelBudget(maxHeapBytes)
        val pixelLimit = minOf(spec.maxExportPixels, memPixelBudget)
        val srcPixels = srcWidth.toLong() * srcHeight.toLong()
        var scale = if (srcPixels > pixelLimit) {
            sqrt(pixelLimit.toDouble() / srcPixels.toDouble())
        } else {
            1.0
        }
        val maxSide = max(srcWidth, srcHeight)
        if (maxSide * scale > maxTextureSize) {
            scale = minOf(scale, maxTextureSize.toDouble() / maxSide.toDouble())
        }
        val w = (srcWidth * scale).toInt().coerceAtLeast(1)
        val h = (srcHeight * scale).toInt().coerceAtLeast(1)
        return ExportBudget(w, h)
    }

    /**
     * 渲染一张带非线性胶片效果的成片 Bitmap。
     * 优先执行离屏 GLES 3.0 渲染，若驱动不支持或异常则回退到同公式 CpuFilmProcessor。
     */
    fun render(
        source: Bitmap,
        params: ColorGradingParams,
        tier: RenderQualityTier,
        lut: Lut3DData? = null
    ): Bitmap {
        val clamped = params.clamped()
        if (clamped.isIdentity()) {
            return source.copy(Bitmap.Config.ARGB_8888, false)
        }
        return try {
            renderWithEgl(source, clamped, tier, lut)
        } catch (error: Exception) {
            // CPU 单线程逐像素处理大图可达数十秒：回退时强制降至 4MP 以内并明确打标，杜绝静默卡死
            val pixels = source.width.toLong() * source.height.toLong()
            val cpuSource = if (pixels > CPU_FALLBACK_MAX_PIXELS) {
                val scale = sqrt(CPU_FALLBACK_MAX_PIXELS.toDouble() / pixels.toDouble())
                Bitmap.createScaledBitmap(
                    source,
                    (source.width * scale).toInt().coerceAtLeast(1),
                    (source.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else source
            Log.w(
                TAG,
                "CPU_FALLBACK_DOWNSCALED eglFailed=true src=${source.width}x${source.height} " +
                    "cpu=${cpuSource.width}x${cpuSource.height} tier=$tier",
                error
            )
            try {
                CpuFilmProcessor.renderBitmap(cpuSource, clamped, tier, lut)
            } finally {
                if (cpuSource !== source) cpuSource.recycle()
            }
        }
    }

    private fun renderWithEgl(
        source: Bitmap,
        params: ColorGradingParams,
        tier: RenderQualityTier,
        lut: Lut3DData?
    ): Bitmap {
        var display: EGLDisplay? = null
        var displayInitialized = false
        var context: EGLContext? = null
        var surface: EGLSurface? = null
        var program = 0
        var srcTex = 0
        var lutTex = 0

        try {
            val disp = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(disp != null && disp != EGL14.EGL_NO_DISPLAY) { "eglGetDisplay failed" }
            display = disp
            val version = IntArray(2)
            check(EGL14.eglInitialize(disp, version, 0, version, 1)) { "eglInitialize failed" }
            displayInitialized = true

            fun chooseConfig(renderableType: Int): EGLConfig? {
                val configAttribs = intArrayOf(
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_RENDERABLE_TYPE, renderableType,
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_NONE
                )
                val configs = arrayOfNulls<EGLConfig>(1)
                val numConfigs = IntArray(1)
                val ok = EGL14.eglChooseConfig(disp, configAttribs, 0, configs, 0, 1, numConfigs, 0)
                return if (ok && numConfigs[0] > 0) configs[0] else null
            }
            // 与 FilmSurfaceProcessor 一致优先申请 ES3 配置，仅当驱动未声明 ES3 位时回退 ES2
            val config = checkNotNull(
                chooseConfig(EGL_OPENGL_ES3_BIT_KHR) ?: chooseConfig(EGL14.EGL_OPENGL_ES2_BIT)
            ) { "eglChooseConfig failed" }

            val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            val ctx = EGL14.eglCreateContext(disp, config, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
            check(ctx != null && ctx != EGL14.EGL_NO_CONTEXT) { "eglCreateContext GLES3 failed" }
            context = ctx

            // 先创建 1x1 临时 Pbuffer 查询 GL_MAX_TEXTURE_SIZE
            val probeAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
            val probeSurf = EGL14.eglCreatePbufferSurface(disp, config, probeAttribs, 0)
            check(probeSurf != null && probeSurf != EGL14.EGL_NO_SURFACE) { "Probe pbuffer failed" }
            surface = probeSurf
            check(EGL14.eglMakeCurrent(disp, probeSurf, probeSurf, ctx)) { "eglMakeCurrent probe failed" }

            val maxTex = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxTex, 0)
            val safeMax = maxTex[0].coerceAtLeast(2048)

            val budget = computeSafeExportSize(
                srcWidth = source.width,
                srcHeight = source.height,
                tier = tier,
                maxTextureSize = safeMax
            )
            val workingBitmap = if (budget.targetWidth != source.width || budget.targetHeight != source.height) {
                Bitmap.createScaledBitmap(source, budget.targetWidth, budget.targetHeight, true)
            } else {
                source
            }

            try {
                // 销毁临时 Pbuffer 并按最终尺寸创建目标 Pbuffer
                EGL14.eglMakeCurrent(disp, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(disp, probeSurf)
                surface = null

                val w = workingBitmap.width
                val h = workingBitmap.height
                val pbufferAttribs = intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE)
                val targetSurf = EGL14.eglCreatePbufferSurface(disp, config, pbufferAttribs, 0)
                check(targetSurf != null && targetSurf != EGL14.EGL_NO_SURFACE) { "Export pbuffer ($w x $h) failed" }
                surface = targetSurf
                check(EGL14.eglMakeCurrent(disp, targetSurf, targetSurf, ctx)) { "eglMakeCurrent export failed" }

                program = GlShaderUtils.linkProgram(
                    FilmShaderSource.FULLSCREEN_VERTEX_SHADER,
                    FilmShaderSource.OFFLINE_2D_FRAGMENT_SHADER
                )
                srcTex = GlShaderUtils.createTexture2D(workingBitmap)
                // 无论是否加载 3D LUT，都必须为 sampler3D 绑定独立纹理单元 1，防止与单元 0 的 sampler2D 冲突报 GL_INVALID_OPERATION
                lutTex = if (lut != null) {
                    GlShaderUtils.createTexture3D(lut)
                } else {
                    GlShaderUtils.createDummyTexture3D()
                }

                GLES30.glDisable(GLES30.GL_DEPTH_TEST)
                GLES30.glDisable(GLES30.GL_CULL_FACE)
                GLES30.glDisable(GLES30.GL_BLEND)
                GLES30.glViewport(0, 0, w, h)
                GLES30.glUseProgram(program)

                val vertexBuf = GlShaderUtils.createFloatBuffer(QUAD_VERTICES)
                GlShaderUtils.bindQuadAttributes(vertexBuf)

                val uniforms = GlShaderUtils.resolveFilmUniforms(program)

                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
                GLES30.glUniform1i(uniforms.texture, 0)

                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
                GLES30.glUniform1i(uniforms.lutTexture, 1)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)

                GlShaderUtils.uploadFilmUniforms(
                    uniforms = uniforms,
                    texMatrix = IDENTITY_MATRIX,
                    params = params,
                    width = w,
                    height = h,
                    tier = tier,
                    lutSize = lut?.size ?: 0
                )

                GlShaderUtils.clearGlErrors()
                GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
                val drawErr = GLES30.glGetError()
                check(drawErr == GLES30.GL_NO_ERROR) {
                    "Offscreen GL draw failed: 0x${drawErr.toString(16)}"
                }
                GLES30.glFinish()

                val pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
                GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
                pixels.rewind()

                val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                out.copyPixelsFromBuffer(pixels)
                return out
            } finally {
                if (workingBitmap !== source) {
                    workingBitmap.recycle()
                }
            }
        } finally {
            if (srcTex != 0) GLES30.glDeleteTextures(1, intArrayOf(srcTex), 0)
            if (lutTex != 0) GLES30.glDeleteTextures(1, intArrayOf(lutTex), 0)
            if (program != 0) GLES30.glDeleteProgram(program)
            if (displayInitialized && display != null && display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != null && surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (context != null && context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
            }
        }
    }
}

/**
 * 供 EglOffscreenFilmRenderer 与 FilmSurfaceProcessor 共用的 GLES 3.0 辅助工具。
 */
object GlShaderUtils {
    fun createFloatBuffer(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(data)
                position(0)
            }

    fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        check(shader != 0) { "glCreateShader failed for type=$type" }
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            error("GLSL compile error: $log")
        }
        return shader
    }

    fun linkProgram(vertexSource: String, fragmentSource: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSource)
        val fs = try {
            compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        } catch (e: Throwable) {
            GLES30.glDeleteShader(vs)
            throw e
        }
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            error("GLSL link error: $log")
        }
        return program
    }

    fun bindQuadAttributes(vertexBuffer: FloatBuffer) {
        vertexBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, vertexBuffer)
        vertexBuffer.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, vertexBuffer)
    }

    fun createTexture2D(bitmap: Bitmap): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val id = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        return id
    }

    fun createTexture3D(lut: Lut3DData): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val id = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, id)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGBA8,
            lut.size,
            lut.size,
            lut.size,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            lut.toRgba8Buffer()
        )
        return id
    }

    /**
     * 创建 1×1×1 占位 3D 纹理，确保 GLSL 中 sampler3D (uLutTexture) 始终绑定至纹理单元 1，
     * 避免与单元 0 的 samplerExternalOES/sampler2D 冲突触发 GL_INVALID_OPERATION 黑屏。
     */
    fun createDummyTexture3D(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val id = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, id)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        val pixel = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).apply {
            put(0xFF.toByte())
            put(0xFF.toByte())
            put(0xFF.toByte())
            put(0xFF.toByte())
            position(0)
        }
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGBA8,
            1,
            1,
            1,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            pixel
        )
        return id
    }

    /** 清理残留 GL 错误队列，便于对单次绘制精确检测 glGetError */
    fun clearGlErrors() {
        var guard = 0
        while (GLES30.glGetError() != GLES30.GL_NO_ERROR && guard < 16) {
            guard++
        }
    }

    /** 缓存胶片着色器全部 uniform location，避免每帧重复执行 glGetUniformLocation JNI 查询 */
    data class FilmUniformLocations(
        val texture: Int,
        val lutTexture: Int,
        val texMatrix: Int,
        val intensity: Int,
        val temperature: Int,
        val tint: Int,
        val saturation: Int,
        val contrast: Int,
        val highlightComp: Int,
        val shadowLift: Int,
        val blacks: Int,
        val fade: Int,
        val exposure: Int,
        val grain: Int,
        val vignette: Int,
        val bloom: Int,
        val softFocus: Int,
        val splitShadow: Int,
        val splitHighlight: Int,
        val aspectRatio: Int,
        val qualityTier: Int,
        val hasLut: Int,
        val lutStrength: Int,
        val lutSize: Int,
        val texelSize: Int
    )

    fun resolveFilmUniforms(program: Int): FilmUniformLocations = FilmUniformLocations(
        texture = GLES30.glGetUniformLocation(program, "uTexture"),
        lutTexture = GLES30.glGetUniformLocation(program, "uLutTexture"),
        texMatrix = GLES30.glGetUniformLocation(program, "uTexMatrix"),
        intensity = GLES30.glGetUniformLocation(program, "uIntensity"),
        temperature = GLES30.glGetUniformLocation(program, "uTemperature"),
        tint = GLES30.glGetUniformLocation(program, "uTint"),
        saturation = GLES30.glGetUniformLocation(program, "uSaturation"),
        contrast = GLES30.glGetUniformLocation(program, "uContrast"),
        highlightComp = GLES30.glGetUniformLocation(program, "uHighlightComp"),
        shadowLift = GLES30.glGetUniformLocation(program, "uShadowLift"),
        blacks = GLES30.glGetUniformLocation(program, "uBlacks"),
        fade = GLES30.glGetUniformLocation(program, "uFade"),
        exposure = GLES30.glGetUniformLocation(program, "uExposure"),
        grain = GLES30.glGetUniformLocation(program, "uGrain"),
        vignette = GLES30.glGetUniformLocation(program, "uVignette"),
        bloom = GLES30.glGetUniformLocation(program, "uBloom"),
        softFocus = GLES30.glGetUniformLocation(program, "uSoftFocus"),
        splitShadow = GLES30.glGetUniformLocation(program, "uSplitShadow"),
        splitHighlight = GLES30.glGetUniformLocation(program, "uSplitHighlight"),
        aspectRatio = GLES30.glGetUniformLocation(program, "uAspectRatio"),
        qualityTier = GLES30.glGetUniformLocation(program, "uQualityTier"),
        hasLut = GLES30.glGetUniformLocation(program, "uHasLut"),
        lutStrength = GLES30.glGetUniformLocation(program, "uLutStrength"),
        lutSize = GLES30.glGetUniformLocation(program, "uLutSize"),
        texelSize = GLES30.glGetUniformLocation(program, "uTexelSize")
    )

    fun uploadFilmUniforms(
        program: Int,
        texMatrix: FloatArray,
        params: ColorGradingParams,
        width: Int,
        height: Int,
        tier: RenderQualityTier,
        lutSize: Int
    ) {
        uploadFilmUniforms(resolveFilmUniforms(program), texMatrix, params, width, height, tier, lutSize)
    }

    fun uploadFilmUniforms(
        uniforms: FilmUniformLocations,
        texMatrix: FloatArray,
        params: ColorGradingParams,
        width: Int,
        height: Int,
        tier: RenderQualityTier,
        lutSize: Int
    ) {
        val p = params.clamped()
        GLES30.glUniformMatrix4fv(uniforms.texMatrix, 1, false, texMatrix, 0)
        GLES30.glUniform1f(uniforms.intensity, p.intensity)
        GLES30.glUniform1f(uniforms.temperature, p.temperature)
        GLES30.glUniform1f(uniforms.tint, p.tint)
        GLES30.glUniform1f(uniforms.saturation, p.saturation)
        GLES30.glUniform1f(uniforms.contrast, p.contrast)
        GLES30.glUniform1f(uniforms.highlightComp, p.highlightCompression)
        GLES30.glUniform1f(uniforms.shadowLift, p.shadowLift)
        GLES30.glUniform1f(uniforms.blacks, p.blacks)
        GLES30.glUniform1f(uniforms.fade, p.fade)
        GLES30.glUniform1f(uniforms.exposure, p.exposure)
        GLES30.glUniform1f(uniforms.grain, p.grain)
        GLES30.glUniform1f(uniforms.vignette, p.vignette)
        GLES30.glUniform1f(uniforms.bloom, p.bloom)
        GLES30.glUniform1f(uniforms.softFocus, p.softFocus)
        GLES30.glUniform3f(uniforms.splitShadow, p.splitShadowR, p.splitShadowG, p.splitShadowB)
        GLES30.glUniform3f(uniforms.splitHighlight, p.splitHighlightR, p.splitHighlightG, p.splitHighlightB)
        val aspect = width.toFloat() / max(height, 1).toFloat()
        GLES30.glUniform1f(uniforms.aspectRatio, aspect)
        GLES30.glUniform1i(uniforms.qualityTier, tier.ordinal)
        GLES30.glUniform1f(uniforms.hasLut, if (lutSize >= 2) 1f else 0f)
        GLES30.glUniform1f(uniforms.lutStrength, p.lutStrength)
        GLES30.glUniform1f(uniforms.lutSize, lutSize.toFloat())
        GLES30.glUniform2f(
            uniforms.texelSize,
            1f / max(width, 1).toFloat(),
            1f / max(height, 1).toFloat()
        )
    }
}
