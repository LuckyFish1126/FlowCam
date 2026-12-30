package com.flowcam.feature.instantfilm

import kotlin.math.pow

/**
 * 8 套原创拍立得相纸风格（对应 AGENTS.md §13）。
 */
data class InstantFilmStyle(
    val id: String,
    val displayName: String,
    val paperColorHex: Long,
    val inkColorHex: Long,
    val borderWidthRatio: Float,
    val bottomChinRatio: Float,
    val cornerRadiusDp: Float,
    val textureAlpha: Float = 0.08f,
    val isDarkPaper: Boolean = false
)

data class InstantFilmMetadata(
    val dateText: String = "",
    val caption: String = "",
    val weatherText: String = "",
    val locationText: String = "",
    val backNote: String = "",
    val exifSummary: String = "",
    val useMonospaceFont: Boolean = false
)

data class InstantFilmSession(
    val captureId: String,
    /** 展示层使用的无框调色预览 URI（固定不随相框成片替换，杜绝“相框套相框”） */
    val savedMediaUri: String,
    val aspectRatioLabel: String,
    val aspectRatioFloat: Float,
    val filterName: String,
    val styleId: String,
    val metadata: InstantFilmMetadata,
    /** 后台高清导出是否仍在执行中（期间禁用分享与 PNG 导出） */
    val isExportingHighRes: Boolean = false,
    /** 后台导出得到的 MediaStore 正式相框成品 URI（优先直接分享） */
    val framedMediaUri: String? = null,
    /** 未加框的高清源图 URI（用于重绘高清相纸 PNG 或相框分享，避免双层套框） */
    val unframedHighResUri: String? = null,
    /** 用户是否在展示页调整了相纸风格、配文、地点、天气、背面备注 */
    val hasUserEdits: Boolean = false
)

object InstantFilmCatalog {
    val styles: List<InstantFilmStyle> = listOf(
        InstantFilmStyle("classic_white", "经典白色", 0xFFF8F6F1, 0xFF23252A, 0.06f, 0.22f, 4f, 0.06f, false),
        InstantFilmStyle("vintage_ivory", "乳白复古", 0xFFEDE6D6, 0xFF3A3128, 0.065f, 0.24f, 4f, 0.11f, false),
        InstantFilmStyle("cinema_black", "黑色电影", 0xFF141519, 0xFFE9EBF0, 0.055f, 0.20f, 3f, 0.08f, true),
        InstantFilmStyle("kraft_paper", "牛皮纸", 0xFFC5A37A, 0xFF2F2418, 0.065f, 0.23f, 3f, 0.16f, false),
        InstantFilmStyle("cream_beige", "奶油米色", 0xFFF5ECDD, 0xFF423A30, 0.06f, 0.22f, 6f, 0.09f, false),
        InstantFilmStyle("clear_acrylic", "透明亚克力", 0xDCEAF1FA, 0xFF1C2029, 0.055f, 0.20f, 10f, 0.03f, false),
        InstantFilmStyle("date_film", "日期胶片", 0xFF1A1B20, 0xFFFF9F43, 0.05f, 0.18f, 2f, 0.07f, true),
        InstantFilmStyle("wide_cinema", "宽幅电影相纸", 0xFFF6F4EE, 0xFF1F2228, 0.045f, 0.16f, 4f, 0.07f, false)
    )

    fun findById(id: String): InstantFilmStyle {
        return styles.firstOrNull { it.id == id } ?: styles.first()
    }
}

/**
 * 真实参数驱动的化学显影曲线模型：
 * - progress = 0.0：乳白色未显影药膜（极低对比度、去饱和、高亮雾底）
 * - progress = 0.35：隐约浮现暗部轮廓与暖灰影调
 * - progress = 0.70：色彩与对比度迅速建立，带轻微柔和雾感
 * - progress = 1.0：完全恒等矩阵，呈现 100% 原始成片色彩
 */
object ChemicalDevelopingCurve {

    fun computeColorMatrix(progress: Float): FloatArray {
        val p = progress.coerceIn(0f, 1f)
        // 轮廓先显影，色彩随后完全建立
        val contour = p.pow(0.72f)
        val colorBuild = ((p - 0.12f) / 0.88f).coerceIn(0f, 1f).pow(1.15f)
        val contrast = 0.16f + 0.84f * contour
        val saturation = 0.08f + 0.92f * colorBuild
        val milkyLift = (1f - contour) * 188f
        val warmChemicalR = (1f - p) * 14f
        val warmChemicalG = (1f - p) * 10f
        val warmChemicalB = (1f - p) * 4f

        val weights = floatArrayOf(0.2126f, 0.7152f, 0.0722f)
        val bias = floatArrayOf(
            milkyLift + warmChemicalR + 128f * (1f - contrast) * 0.25f,
            milkyLift + warmChemicalG + 128f * (1f - contrast) * 0.25f,
            milkyLift + warmChemicalB + 128f * (1f - contrast) * 0.25f
        )

        return FloatArray(20).also { m ->
            for (row in 0..2) {
                for (col in 0..2) {
                    val base = if (row == col) 1f else 0f
                    m[row * 5 + col] = contrast * (base * saturation + (1f - saturation) * weights[col])
                }
                m[row * 5 + 4] = bias[row]
            }
            m[18] = 1f
        }
    }

    /** 非均匀化学显影遮罩透明度（0.0 时完全乳白，1.0 时完全透明） */
    fun computeEmulsionVeilAlpha(progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        return ((1f - p).pow(1.45f) * 0.82f).coerceIn(0f, 0.85f)
    }
}
