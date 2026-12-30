package com.flowcam.camera

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.flowcam.core.designsystem.theme.FlowCamTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 主相机与常规页面默认锁定竖屏；进入 3D Cover Flow 时由 CoverFlowScreen 动态切至横屏并自动恢复
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        requestHighestRefreshRate()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        val container = (application as FlowCamApplication).container

        setContent {
            FlowCamTheme {
                FlowCamNavHost(container = container)
            }
        }
    }

    /** 申请同分辨率下最高刷新率显示模式（如 Find X9 120Hz OLED），流畅承载胶囊形变与物理动画 */
    private fun requestHighestRefreshRate() {
        runCatching {
            val currentDisplay = display ?: return
            val currentMode = currentDisplay.mode
            val bestMode = currentDisplay.supportedModes
                .filter {
                    it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight
                }
                .maxByOrNull { it.refreshRate }
                ?: currentDisplay.supportedModes.maxByOrNull { it.refreshRate }
                ?: return
            if (bestMode.refreshRate > 60f) {
                window.attributes = window.attributes.apply {
                    preferredDisplayModeId = bestMode.modeId
                    preferredRefreshRate = bestMode.refreshRate
                }
            }
        }
    }
}
