package com.flowcam.core.camera

import kotlinx.coroutines.flow.StateFlow

enum class FlashMode(val label: String) {
    OFF("关闭"),
    AUTO("自动"),
    ON("开启")
}

enum class LensFacing {
    BACK,
    FRONT
}

data class CameraLensCapability(
    val id: String,
    val label: String,
    val zoomRatio: Float,
    val focalLengthMm: Float? = null,
    val isOptical: Boolean = false
)

data class CameraHardwareProfile(
    val availableLenses: List<CameraLensCapability> = emptyList(),
    val opticalUnits: List<OpticalUnit> = emptyList(),
    val canFlip: Boolean = false,
    val supportsAf: Boolean = false,
    val supportsAe: Boolean = false,
    val exposure: IntRange = 0..0,
    val evStep: Float = 0f,
    val minZoomRatio: Float = 1.0f,
    val maxZoomRatio: Float = 1.0f,
    val hasFlashUnit: Boolean = false,
    val supportsAeAfLock: Boolean = false,
    val logicalCameraId: String = "",
    val hardwareLevel: String = "",
    val supportedFpsRanges: List<String> = emptyList(),
    val maxJpegResolution: String = "",
    val isHardwareProbed: Boolean = false
)

sealed interface CameraSessionState {
    data object Idle : CameraSessionState
    data object PermissionRequired : CameraSessionState
    data object Binding : CameraSessionState
    data class Active(val profile: CameraHardwareProfile) : CameraSessionState
    data class Failed(val reason: String) : CameraSessionState
}

/**
 * 相机硬件控制接口契约。
 */
interface CameraController {
    val sessionState: StateFlow<CameraSessionState>
    val hardwareProfile: StateFlow<CameraHardwareProfile>
    fun requestZoomRatio(ratio: Float)
    fun setFlashMode(mode: FlashMode)
    fun toggleLensFacing()
}
