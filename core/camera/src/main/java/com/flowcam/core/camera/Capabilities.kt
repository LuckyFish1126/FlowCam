package com.flowcam.core.camera

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics as Ch
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import com.flowcam.core.common.CameraDeviceDiagnostic
import java.util.Locale

/** 倍率只是逻辑相机的缩放请求，物理镜头切换由 HAL 决定。 */
fun zoomStops(min: Float, max: Float): List<CameraLensCapability> {
    if (!min.isFinite() || !max.isFinite() || min <= 0 || max < min) return emptyList()
    return listOf(min, 1f, 2f, 3f, 3.5f, 5f)
        .filter { it in min..max }.distinct().sorted().map { ratio ->
            val number = String.format(Locale.US, "%.2f", ratio).trimEnd('0').trimEnd('.')
            CameraLensCapability("zoom_$number", "$number×", ratio, isOptical = false)
        }
}

data class OpticalUnit(val id: String, val focalLengthsMm: List<Float>, val apertures: List<Float>)

private fun hardwareLevelName(level: Int?): String = when (level) {
    CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
    CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
    CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
    CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
    CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
    else -> "UNKNOWN"
}

private fun facingName(facing: Int?): String = when (facing) {
    CameraMetadata.LENS_FACING_BACK -> "后置"
    CameraMetadata.LENS_FACING_FRONT -> "前置"
    CameraMetadata.LENS_FACING_EXTERNAL -> "外置"
    else -> "未知"
}

/**
 * 探测设备真实开放的所有 Camera2 Camera ID、物理镜头列表、焦距、缩放区间、分辨率与预览帧率。
 * 严格只读取系统 CameraManager 返回的真实值，禁止写死镜头 ID 或虚构光学焦段。
 */
object Camera2DiagnosticsProbe {
    fun inspectAll(context: Context): List<CameraDeviceDiagnostic> {
        val manager = context.applicationContext.getSystemService(CameraManager::class.java)
            ?: return emptyList()
        val ids = runCatching { manager.cameraIdList.toList() }.getOrElse { emptyList() }
        return ids.mapNotNull { id ->
            runCatching {
                val c = manager.getCameraCharacteristics(id)
                val physical = c.physicalCameraIds.toList().sorted()
                val focals = c[Ch.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.toList().orEmpty()
                val apertures = c[Ch.LENS_INFO_AVAILABLE_APERTURES]?.toList().orEmpty()
                val zoomRange = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    c[Ch.CONTROL_ZOOM_RATIO_RANGE]?.let {
                        String.format(Locale.US, "%.2f× ~ %.1f×", it.lower, it.upper)
                    }
                } else {
                    null
                } ?: c[Ch.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM]?.let {
                    String.format(Locale.US, "1.0× ~ %.1f×", it)
                } ?: "未知"

                val fpsRanges = c[Ch.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]
                    ?.sortedWith(compareBy({ it.upper }, { it.lower }))
                    ?.joinToString(", ") { "${it.lower}-${it.upper}" }
                    ?.ifEmpty { "未知" } ?: "未知"

                val map = c[Ch.SCALER_STREAM_CONFIGURATION_MAP]
                val maxSize = map?.getOutputSizes(ImageFormat.JPEG)
                    ?.maxByOrNull { it.width.toLong() * it.height.toLong() }
                val resLabel = maxSize?.let { "${it.width}×${it.height}" } ?: "未知"

                val af = c[Ch.CONTROL_AF_AVAILABLE_MODES]?.contains(Ch.CONTROL_AF_MODE_AUTO) == true
                val aeLock = c[Ch.CONTROL_AE_LOCK_AVAILABLE] == true

                CameraDeviceDiagnostic(
                    cameraId = id,
                    facingLabel = facingName(c[Ch.LENS_FACING]),
                    hardwareLevel = hardwareLevelName(c[Ch.INFO_SUPPORTED_HARDWARE_LEVEL]),
                    physicalIds = physical,
                    focalLengthsMm = focals,
                    apertures = apertures,
                    zoomRangeLabel = zoomRange,
                    fpsRangesLabel = fpsRanges,
                    maxJpegResolution = resLabel,
                    supportsAeLock = aeLock,
                    supportsAf = af
                )
            }.getOrNull()
        }
    }
}

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
internal fun CameraInfo.probe(manager: CameraManager, canFlip: Boolean): CameraHardwareProfile {
    val interop = Camera2CameraInfo.from(this)
    val logical = manager.getCameraCharacteristics(interop.cameraId)
    val optics = (logical.physicalCameraIds + interop.cameraId).mapNotNull { id ->
        runCatching {
            val c = manager.getCameraCharacteristics(id)
            OpticalUnit(id, c[Ch.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.toList().orEmpty(),
                c[Ch.LENS_INFO_AVAILABLE_APERTURES]?.toList().orEmpty())
        }.getOrNull()
    }
    val zoom = requireNotNull(zoomState.value)
    val ae = exposureState
    val af = logical[Ch.CONTROL_AF_AVAILABLE_MODES]?.contains(Ch.CONTROL_AF_MODE_AUTO) == true
    val fpsRanges = logical[Ch.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]
        ?.map { "${it.lower}-${it.upper}fps" }.orEmpty()
    val maxJpeg = logical[Ch.SCALER_STREAM_CONFIGURATION_MAP]
        ?.getOutputSizes(ImageFormat.JPEG)
        ?.maxByOrNull { it.width.toLong() * it.height.toLong() }
        ?.let { "${it.width}×${it.height}" } ?: ""

    return CameraHardwareProfile(
        availableLenses = zoomStops(zoom.minZoomRatio, zoom.maxZoomRatio),
        minZoomRatio = zoom.minZoomRatio, maxZoomRatio = zoom.maxZoomRatio,
        hasFlashUnit = hasFlashUnit(), canFlip = canFlip, opticalUnits = optics,
        supportsAeAfLock = af && logical[Ch.CONTROL_AE_LOCK_AVAILABLE] == true,
        supportsAf = af, supportsAe = logical[Ch.CONTROL_AE_AVAILABLE_MODES]?.any { it != Ch.CONTROL_AE_MODE_OFF } == true,
        exposure = if (ae.isExposureCompensationSupported)
            ae.exposureCompensationRange.lower..ae.exposureCompensationRange.upper else 0..0,
        evStep = ae.exposureCompensationStep.toFloat(),
        logicalCameraId = interop.cameraId,
        hardwareLevel = hardwareLevelName(logical[Ch.INFO_SUPPORTED_HARDWARE_LEVEL]),
        supportedFpsRanges = fpsRanges,
        maxJpegResolution = maxJpeg,
        isHardwareProbed = true
    )
}
