package com.flowcam.core.designsystem.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.random.Random

/** 背面查看态单个非空文本块样式级别 */
enum class PolaroidBackBlockStyle {
    CAPTION,
    NOTE,
    PLACE_WEATHER
}

data class PolaroidBackTextBlock(
    val text: String,
    val style: PolaroidBackBlockStyle
)

/**
 * 拍立得背面查看态内容模型（Cover Flow / 相册详情 / Reviewing / 导出背面 PNG 四处共用）：
 * - 四项全空时 visibleBlocks 为空、isAllEmpty = true，绝不展示任何抬头、日期、字段标签或占位词；
 * - 仅保留有内容的字段，空字段不占位、不留空行，排版居中自然。
 */
data class PolaroidBackContent(
    val caption: String = "",
    val location: String = "",
    val weather: String = "",
    val backNote: String = ""
) {
    val cleanCaption: String get() = caption.trim()
    val cleanPlaceWeather: String
        get() = listOf(location.trim(), weather.trim())
            .filter { it.isNotEmpty() }
            .joinToString(" · ")
    val cleanBackNote: String get() = backNote.trim()

    val visibleBlocks: List<PolaroidBackTextBlock>
        get() = buildList {
            if (cleanCaption.isNotEmpty()) {
                add(PolaroidBackTextBlock(cleanCaption, PolaroidBackBlockStyle.CAPTION))
            }
            if (cleanBackNote.isNotEmpty()) {
                add(PolaroidBackTextBlock(cleanBackNote, PolaroidBackBlockStyle.NOTE))
            }
            if (cleanPlaceWeather.isNotEmpty()) {
                add(PolaroidBackTextBlock(cleanPlaceWeather, PolaroidBackBlockStyle.PLACE_WEATHER))
            }
        }

    val isAllEmpty: Boolean get() = visibleBlocks.isEmpty()
}

/**
 * 三端一致的拍立得相纸背面查看卡片：
 * 全空时只呈现纯净相纸底色与纤维微纹理，部分有内容时垂直与水平自然居中排版。
 */
@Composable
fun PolaroidBackSurface(
    content: PolaroidBackContent,
    paperColorHex: Long,
    inkColorHex: Long,
    cornerRadiusDp: Float,
    textureAlpha: Float,
    isDarkPaper: Boolean,
    styleSeed: Int,
    useMonospaceFont: Boolean = false,
    elevationDp: Dp = 6.dp,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(cornerRadiusDp.dp)
    val paperColor = Color(paperColorHex)
    val inkColor = Color(inkColorHex)
    val fontFamily = if (useMonospaceFont) FontFamily.Monospace else FontFamily.Serif
    val blocks = content.visibleBlocks

    Box(
        modifier = modifier
            .shadow(elevationDp, shape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(shape)
            .background(paperColor)
            .border(1.dp, inkColor.copy(alpha = 0.16f), shape),
        contentAlignment = Alignment.Center
    ) {
        // 纯净相纸纤维微纹理
        Canvas(Modifier.fillMaxSize()) {
            val rng = Random(styleSeed)
            val strokeColor = if (isDarkPaper) {
                Color.White.copy(alpha = textureAlpha)
            } else {
                Color(0xFF423426).copy(alpha = textureAlpha)
            }
            repeat(200) {
                val x = rng.nextFloat() * size.width
                val y = rng.nextFloat() * size.height
                drawLine(strokeColor, Offset(x, y), Offset(x + 4.5f, y + 1.1f), 1f)
            }
        }

        // 仅当存在非空用户字段时居中渲染文字；全空时不挂载任何文字节点
        if (blocks.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                blocks.forEach { block ->
                    when (block.style) {
                        PolaroidBackBlockStyle.CAPTION -> Text(
                            text = block.text,
                            color = inkColor,
                            fontSize = 16.sp,
                            lineHeight = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = fontFamily,
                            textAlign = TextAlign.Center
                        )
                        PolaroidBackBlockStyle.NOTE -> Text(
                            text = block.text,
                            color = inkColor.copy(alpha = 0.86f),
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            fontFamily = fontFamily,
                            textAlign = TextAlign.Center
                        )
                        PolaroidBackBlockStyle.PLACE_WEATHER -> Text(
                            text = block.text,
                            color = inkColor.copy(alpha = 0.68f),
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            fontFamily = fontFamily,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}
