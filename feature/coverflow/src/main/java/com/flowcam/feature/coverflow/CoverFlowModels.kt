package com.flowcam.feature.coverflow

/**
 * 横向 3D Cover Flow 三种沉浸式空间排列模式。
 */
enum class CoverFlowLayoutMode(val label: String) {
    CLASSIC("经典封面流"),
    DEPTH("纵深排列"),
    FAN("扇形排列")
}

data class CoverFlowConfig(
    val layoutMode: CoverFlowLayoutMode = CoverFlowLayoutMode.CLASSIC,
    val maxRotationYDegrees: Float = 42f,
    val centerScale: Float = 1.0f,
    val sideScale: Float = 0.78f,
    val cameraDistanceMultiplier: Float = 14f
)

data class CoverFlowPhotoItem(
    val id: String,
    val mediaStoreUri: String,
    val dateLabel: String,
    val aspectRatio: String,
    val filterId: String,
    val captionText: String,
    val locationLabel: String,
    val weatherLabel: String,
    val ratio: Float,
    val backNote: String,
    val filmStyleId: String = "classic_white",
    val paperColorHex: Long = 0xFFFCFBF8,
    val inkColorHex: Long = 0xFF2B2824,
    val cornerRadiusDp: Float = 4f,
    val textureAlpha: Float = 0.08f,
    val isDarkPaper: Boolean = false,
    val useMonospaceFont: Boolean = false
)

data class CoverFlowState(
    val selectedIndex: Int = 0,
    val totalCount: Int = 0,
    val layoutMode: CoverFlowLayoutMode = CoverFlowLayoutMode.CLASSIC
)
