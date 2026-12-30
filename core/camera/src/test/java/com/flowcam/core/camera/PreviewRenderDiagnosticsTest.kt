package com.flowcam.core.camera

import com.flowcam.core.common.PreviewDiagnosticsBus
import com.flowcam.core.common.PreviewRenderDiagnostic
import com.flowcam.core.common.PreviewRenderMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewRenderDiagnosticsTest {

    @Test
    fun selfHealingAndWatchdogTimeoutsAreReasonablyBounded() {
        assertEquals(2_800L, CameraXController.GPU_FIRST_FRAME_WATCHDOG_MS)
        assertEquals(6_000L, CameraXController.CAMERA_BIND_TIMEOUT_MS)
        assertEquals(8_000L, CameraXController.TAKE_PICTURE_TIMEOUT_MS)
        assertEquals(3, CameraXController.MAX_AUTO_RECOVERY_ATTEMPTS)
    }

    @Test
    fun diagnosticsBusTracksGpuActivationAndSilentFallback() {
        PreviewDiagnosticsBus.update { PreviewRenderDiagnostic() }
        assertEquals(PreviewRenderMode.AUTO_GPU, PreviewDiagnosticsBus.state.value.configuredMode)
        assertFalse(PreviewDiagnosticsBus.state.value.fallbackTriggered)

        PreviewDiagnosticsBus.update {
            it.copy(
                activeEngine = "兼容直通预览（GPU 异常自动回退）",
                fallbackTriggered = true,
                lastDetail = "GLES 预览绘制错误 (0x502)"
            )
        }
        val afterFallback = PreviewDiagnosticsBus.state.value
        assertTrue(afterFallback.fallbackTriggered)
        assertTrue(afterFallback.lastDetail.contains("0x502"))

        // 重置回自动 GPU 状态（模拟下次重启或重新切回自动模式）
        PreviewDiagnosticsBus.update { PreviewRenderDiagnostic() }
        assertFalse(PreviewDiagnosticsBus.state.value.fallbackTriggered)
    }
}
