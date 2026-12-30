package com.flowcam.core.camera

import org.junit.Assert.*
import org.junit.Test

class ZoomTest {
    @Test fun continuousZoomBothDirections() {
        val up = ZoomRamp(.6f, 5f)
        val down = ZoomRamp(5f, .6f)
        assertEquals(450L, up.durationMs)
        assertEquals(280L, ZoomRamp(1f, 2f).durationMs)
        assertEquals(.6f, up.at(0f), 0f)
        assertEquals(5f, up.at(1f), 0f)
        for (i in 1..60) {
            val t = i / 60f
            assertTrue(up.at(t) >= up.at((i - 1) / 60f))
            assertEquals(3f, up.at(t) * down.at(t), .00001f)
        }
    }

    @Test fun restartFromCurrentRatio() {
        val current = ZoomRamp(1f, 3.5f).at(.32f)
        val reverse = ZoomRamp(current, 1f)
        assertEquals(current, reverse.at(0f), 0f)
        assertTrue(reverse.at(.5f) in 1f..current)
        assertEquals(1f, reverse.at(1f), 0f)
    }

    @Test fun noInventedOptics() {
        val stops = zoomStops(.6f, 3.45f)
        assertEquals(listOf(.6f, 1f, 2f, 3f), stops.map { it.zoomRatio })
        assertFalse(stops.any { it.isOptical })
        assertTrue(CameraHardwareProfile().availableLenses.isEmpty())
    }

    @Test fun fixedOrInvalidRange() {
        assertEquals("1×", zoomStops(1f,1f).single().label)
        assertTrue(zoomStops(1f, .5f).isEmpty())
        assertTrue(zoomStops(Float.NaN, 4f).isEmpty())
    }
}
