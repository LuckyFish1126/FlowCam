package com.flowcam.feature.photowall

import com.flowcam.core.database.entity.PhotoWallItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoWallExportBoundsTest {

    @Test
    fun dynamicBoundsIncludeNegativeAndFarOffsetsWithoutExceedingMaxCanvas() {
        val items = listOf(
            PhotoWallItemEntity("a", "p1", "DESK_SCATTER", -320f, -180f, -15f, 1.2f, 0),
            PhotoWallItemEntity("b", "p2", "DESK_SCATTER", 920f, 1140f, 18f, 1.0f, 1)
        )
        val bounds = PhotoWallViewportEngine.computeExportBounds(items)
        assertFalse(bounds.truncated)
        assertEquals(2, bounds.exportedCount)
        assertEquals(2, bounds.totalCount)
        assertTrue("minX should cover negative offset", bounds.minX < -320f)
        assertTrue("maxX should cover far right card", bounds.maxX > 1050f)
        assertTrue(bounds.canvasWidthPx in 800..2400)
        assertTrue(bounds.canvasHeightPx in 800..3200)
    }

    @Test
    fun truncationFlagReportedWhenItemsExceedLimit() {
        val items = (0 until 60).map { idx ->
            PhotoWallViewportEngine.generateDefaultItem("photo_$idx", idx, PhotoWallTheme.CORKBOARD)
        }
        val bounds = PhotoWallViewportEngine.computeExportBounds(items)
        assertTrue(bounds.truncated)
        assertEquals(PhotoWallViewportEngine.MAX_EXPORT_ITEMS, bounds.exportedCount)
        assertEquals(60, bounds.totalCount)
    }

    @Test fun distantRotatedCardsFitEvenBelowHalfScale() {
        val first = PhotoWallViewportEngine.generateDefaultItem("a", 0, PhotoWallTheme.CORKBOARD)
            .copy(offsetX = -8800f, rotationDegrees = 45f, scale = 3f)
        val last = first.copy(offsetX = 9600f, offsetY = 13000f)
        val b = PhotoWallViewportEngine.computeExportBounds(listOf(first, last))
        assertTrue(b.scalePxPerDp in 0f..0.5f)
        assertTrue((b.maxX - b.minX) * b.scalePxPerDp <= b.canvasWidthPx + .01f)
        assertTrue((b.maxY - b.minY) * b.scalePxPerDp <= b.canvasHeightPx + .01f)
    }
}
