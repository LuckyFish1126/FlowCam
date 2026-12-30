package com.flowcam.core.designsystem

import com.flowcam.core.designsystem.components.PolaroidBackBlockStyle
import com.flowcam.core.designsystem.components.PolaroidBackContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PolaroidBackContentTest {

    @Test
    fun allEmptyOrWhitespaceProducesZeroBlocksForPurePaperBack() {
        val blank = PolaroidBackContent("", "   ", "\t", "\n ")
        assertTrue(blank.isAllEmpty)
        assertTrue(blank.visibleBlocks.isEmpty())
    }

    @Test
    fun captionOnlyProducesSingleBlockWithoutEmptyRowsOrLabels() {
        val content = PolaroidBackContent(caption = "  西湖日落  ")
        assertFalse(content.isAllEmpty)
        assertEquals(1, content.visibleBlocks.size)
        assertEquals("西湖日落", content.visibleBlocks[0].text)
        assertEquals(PolaroidBackBlockStyle.CAPTION, content.visibleBlocks[0].style)
    }

    @Test
    fun partialAndFullFieldsRenderInCleanNaturalOrder() {
        val weatherOnly = PolaroidBackContent(weather = "微风晴")
        assertEquals(1, weatherOnly.visibleBlocks.size)
        assertEquals("微风晴", weatherOnly.visibleBlocks[0].text)
        assertEquals(PolaroidBackBlockStyle.PLACE_WEATHER, weatherOnly.visibleBlocks[0].style)

        val full = PolaroidBackContent(
            caption = "午后咖啡",
            location = "杭州",
            weather = "晴",
            backNote = "和老友重逢"
        )
        assertEquals(3, full.visibleBlocks.size)
        assertEquals("午后咖啡", full.visibleBlocks[0].text)
        assertEquals("和老友重逢", full.visibleBlocks[1].text)
        assertEquals("杭州 · 晴", full.visibleBlocks[2].text)
    }
}
