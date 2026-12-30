package com.flowcam.core.designsystem.theme

/** 窗口坐标统一换算为 dp。右上保留系统隐私区，靠边挖孔尽量用非对称的胶囊包住。 */
data class PillGeometry(val left: Float, val top: Float, val width: Float, val height: Float) {
    val bottom get() = top + height
    companion object {
        fun measure(screen: Float, bar: Float, cx: Float = screen / 2, cy: Float = bar / 2,
                    holeWidth: Float = 0f, holeHeight: Float = 0f): PillGeometry {
            val height = if (holeHeight > 0f) (holeHeight + 6f).coerceIn(34f, 40f) else 36f
            val right = (screen - 44f).coerceAtLeast(1f)
            // 部分机型返回整段传感器安全区，仅采用中心坐标定位。
            val physicalWidth = if (holeWidth > 60f) 0f else holeWidth
            val width = (physicalWidth + 76f).coerceIn(148f, 168f).coerceAtMost(right)
            return PillGeometry((cx - width / 2).coerceIn(0f, right - width),
                (cy - height / 2).coerceAtLeast(2f), width, height)
        }
    }
}
