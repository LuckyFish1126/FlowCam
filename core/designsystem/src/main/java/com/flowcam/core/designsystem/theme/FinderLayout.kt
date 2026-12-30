package com.flowcam.core.designsystem.theme

import kotlin.math.min

/** 输入为扣除导航栏后的全屏 dp。先给下方控件留足触控空间，短屏再缩小机身。 */
class FinderLayout(width: Float, height: Float, private val topInset: Float = 0f) {
    private val available = height - topInset
    val widthDp = min(width, 510f)
    val controls = (widthDp * .87f).coerceAtLeast(282f).coerceAtMost(width)
    val shutter = (widthDp * .188f).coerceIn(66f, 88f)
    val button = (widthDp * .113f).coerceIn(40f, 54f)
    val filter = (controls / 5f * .74f).coerceIn(38f, 62f)
    val summary = (widthDp * .09f).coerceIn(34f, 44f)
    val lens = (widthDp * .085f).coerceIn(32f, 42f)
    private val rows = shutter + filter + 10f + summary + lens
    val bezel = 30f
    // 预留模式条、最小间距和 80dp 调色板，剩余高度优先用于取景。
    private val budget = available - rows - 18f
    private val maxHeight = (budget - 80f - 6.8f * 4f).coerceAtLeast(202f)
    fun pad(frameHeight: Float) = (budget - frameHeight - 6.8f * 4f).coerceIn(80f, 100f)

    // 正方形沿用原机身宽度，其他画幅由先触及的宽或高限制。
    fun frameSize(ratio: Float): Pair<Float, Float> {
        val limit = if (ratio == 1f) min(widthDp * .922f, widthDp - 24f) else widthDp - 24f
        val w = min(limit - 2 * bezel, (maxHeight - 2 * bezel) * ratio)
        return (w + 2 * bezel) to (w / ratio + 2 * bezel)
    }

    fun gap(frameHeight: Float) =
        ((budget - frameHeight - pad(frameHeight)) / 6.8f).coerceIn(4f, 12f)

    fun contentHeight(frameHeight: Float) =
        topInset + frameHeight + rows + pad(frameHeight) + 18f + gap(frameHeight) * 6.8f
}
