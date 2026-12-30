package com.flowcam.core.datastore

import com.flowcam.core.common.AspectRatio
import com.flowcam.core.common.DevelopingDuration
import com.flowcam.core.common.PreviewRenderMode
import com.flowcam.core.common.RenderQualityTier

/**
 * FlowCam 持久化用户配置（全部字段均已接入实际业务，无未接线死配置）。
 */
data class FlowCamPreferences(
    val defaultAspectRatio: AspectRatio = AspectRatio.RATIO_1_1,
    val defaultFilterId: String = "instant",
    val instantFilmStyleId: String = "classic_white",
    val developingDuration: DevelopingDuration = DevelopingDuration.FAST_3S,
    val animationSpeed: Float = 1.0f,
    val animationsEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val shutterSoundEnabled: Boolean = true,
    val backgroundBlurIntensity: Float = 0.72f,
    val renderQualityTier: RenderQualityTier = RenderQualityTier.MEDIUM,
    val previewRenderMode: PreviewRenderMode = PreviewRenderMode.AUTO_GPU,
    val saveOriginalPhoto: Boolean = false,
    // 默认只保存拍立得相框成品，避免系统相册一次出现两张；滤镜图可在设置中重新开启
    val saveFilteredPhoto: Boolean = false,
    val saveFramedInstantPhoto: Boolean = true,
    val jpegQuality: Int = 95,
    val guideSeen: Boolean = false,
    /** 是否已在首次显影时展示过流体云/显影通知授权引导 */
    val fluidCloudPromptSeen: Boolean = false,
    val signatureEnabled: Boolean = false,
    val signatureText: String = "",
    val monoWatermark: Boolean = false,
    val dateWatermarkEnabled: Boolean = true,
    /** 跨会话保存的各滤镜独立二维调色配置（FilmGradingSerializer schema v1 JSON） */
    val savedFilterGradesJson: String = "",
    /** 已完成首次自动铺图的照片墙 key 集合（用于区分“未初始化”与“用户主动清空”） */
    val seededWallKeys: Set<String> = emptySet()
)
