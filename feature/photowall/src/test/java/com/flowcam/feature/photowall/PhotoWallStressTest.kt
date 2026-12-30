package com.flowcam.feature.photowall

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 第七阶段 1000 张相册/照片墙压力与视口裁剪性能测试。
 */
class PhotoWallStressTest {

    @Test
    fun thousandPhotosViewportCullingStaysBoundedAndFast() {
        val items = List(1000) { idx ->
            PhotoWallViewportEngine.generateDefaultItem(
                photoRecordId = "photo_%04d".format(idx),
                index = idx,
                theme = if (idx % 2 == 0) PhotoWallTheme.DESK_SCATTER else PhotoWallTheme.CORKBOARD
            )
        }

        val startNs = System.nanoTime()
        var maxVisible = 0
        repeat(100) { frame ->
            val panY = -frame * 420f
            val visible = PhotoWallViewportEngine.cullVisibleItems(
                items = items,
                viewportWidthDp = 412f,
                viewportHeightDp = 873f,
                canvasOffsetXDp = 0f,
                canvasOffsetYDp = panY,
                canvasScale = 1.0f
            )
            if (visible.size > maxVisible) maxVisible = visible.size
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertTrue("Expected bounded visible cards per viewport (<= 36), got $maxVisible", maxVisible in 1..36)
        assertTrue("100 culling passes across 1000 items should finish in <200ms, took ${elapsedMs}ms", elapsedMs < 200L)
    }

    @Test fun fiftyCardsHaveFewerVisibleSetChangesThanZoomSamples() {
        val items = List(50) { PhotoWallViewportEngine.generateDefaultItem("p$it", it, PhotoWallTheme.CORKBOARD) }
        val sets = List(121) { sample ->
            PhotoWallViewportEngine.cullVisibleItems(items, 412f, 873f, 0f, 0f, 1f + sample / 240f)
        }
        val changed = sets.zipWithNext().count { (old, new) -> old != new }
        println("wall zoom updates=120 visible changes=$changed")
        assertTrue(changed in 1 until 120)
    }

    @org.junit.Test fun draggedItemIsRetainedOutsideViewportUntilReleased() {
        val items = (0 until 50).map {
            PhotoWallViewportEngine.generateDefaultItem("photo-$it", it, PhotoWallTheme.CORKBOARD)
        }
        val id = items.last().itemId
        fun visible(draggingId: String?) = PhotoWallViewportEngine.cullVisibleItems(
            items, 360f, 720f, -10000f, -10000f, 1f, draggingId = draggingId
        )
        org.junit.Assert.assertEquals(listOf(items.last()), visible(id))
        org.junit.Assert.assertTrue(visible(null).isEmpty())
    }
}
