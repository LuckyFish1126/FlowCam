package com.flowcam.core.common

enum class AspectRatio(
    val displayLabel: String,
    val ratioWidth: Int,
    val ratioHeight: Int
) {
    RATIO_1_1("1:1", 1, 1),
    RATIO_3_4("3:4", 3, 4),
    RATIO_4_3("4:3", 4, 3),
    RATIO_9_16("9:16", 9, 16),
    RATIO_16_9("16:9", 16, 9),
    RATIO_2_3("2:3", 2, 3);

    val ratioFloat: Float
        get() = ratioWidth.toFloat() / ratioHeight.toFloat()
}

enum class DevelopingDuration(val seconds: Int, val label: String) {
    FAST_3S(3, "3 秒"),
    STANDARD_8S(8, "8 秒"),
    CLASSIC_15S(15, "15 秒"),
    REALISTIC_30S(30, "30 秒")
}

enum class RenderQualityTier(val label: String) {
    LOW("低功耗"),
    MEDIUM("均衡"),
    HIGH("高性能")
}

/**
 * 实时取景渲染模式：
 * - AUTO_GPU：优先使用 OpenGL ES 3.0 实时胶片管线，出现驱动错误或首帧超时时自动静默回退至直通兼容预览；
 * - COMPAT_RENDER_EFFECT：直接使用 CameraX PreviewView + RenderEffect 兼容直通模式。
 */
enum class PreviewRenderMode(val label: String, val subtitle: String) {
    AUTO_GPU("自动 GPU（推荐）", "优先 GLES 3.0 实时胶片与模糊背景，异常自动兜底"),
    COMPAT_RENDER_EFFECT("兼容直通预览", "跳过 GLES 预览拦截，使用系统 RenderEffect 直通画面")
}

/**
 * 实时预览管线运行态诊断快照（用于设置页排查真机 EGL/GLES 行为）。
 */
data class PreviewRenderDiagnostic(
    val activeEngine: String = "待机（未进入取景）",
    val configuredMode: PreviewRenderMode = PreviewRenderMode.AUTO_GPU,
    val fallbackTriggered: Boolean = false,
    val renderedFrames: Long = 0L,
    val lastDetail: String = "尚未检测到异常"
)

/**
 * 轻量级进程内诊断总线，供 CameraXController 上报渲染状态、SettingsScreen 只读展示。
 */
object PreviewDiagnosticsBus {
    private val _state = kotlinx.coroutines.flow.MutableStateFlow(PreviewRenderDiagnostic())
    val state: kotlinx.coroutines.flow.StateFlow<PreviewRenderDiagnostic> = _state

    fun update(transform: (PreviewRenderDiagnostic) -> PreviewRenderDiagnostic) {
        _state.value = transform(_state.value)
    }
}

enum class AdjustmentPanel {
    FILTER_PRESETS,
    COLOR_MATRIX_2D,
    EXPOSURE_AND_FOCUS
}

enum class FlowCamErrorCode {
    CAMERA_PERMISSION_DENIED,
    CAMERA_UNAVAILABLE,
    STORAGE_WRITE_FAILED,
    SHADER_FALLBACK,
    UNKNOWN
}

object AppRoutes {
    const val CAPTURE = "capture"
    const val GALLERY = "gallery"
    const val SETTINGS = "settings"
}

/**
 * 只读 Camera2 硬件探测快照（用于设置页诊断面板，严禁写死镜头 ID 或虚构能力）。
 */
data class CameraDeviceDiagnostic(
    val cameraId: String,
    val facingLabel: String,
    val hardwareLevel: String,
    val physicalIds: List<String>,
    val focalLengthsMm: List<Float>,
    val apertures: List<Float>,
    val zoomRangeLabel: String,
    val fpsRangesLabel: String,
    val maxJpegResolution: String,
    val supportsAeLock: Boolean,
    val supportsAf: Boolean
)

