package com.flowcam.core.designsystem

import com.flowcam.core.designsystem.theme.FinderLayout
import com.flowcam.core.common.AspectRatio
import org.junit.Assert.*
import org.junit.Test

class FinderLayoutTest {
    @Test fun portraitBudgets() {
        for ((w,h) in listOf(320 to 550, 360 to 680, 393 to 800, 412 to 870, 600 to 960, 840 to 1100)) {
            val m = FinderLayout(w.toFloat(), h.toFloat())
            assertTrue(m.controls >= 4 * maxOf(48f,m.button) + m.shutter)
            assertTrue(m.controls >= 282f)
            for (r in AspectRatio.entries) {
                val (fw, fh) = m.frameSize(r.ratioFloat)
                assertTrue(m.pad(fh) in 80f..100f)
                val x = fw - 2 * m.bezel
                val y = fh - 2 * m.bezel
                val limit = if (r.ratioFloat == 1f) minOf(m.widthDp * .922f, m.widthDp - 24f) else m.widthDp - 24f
                assertTrue(fw <= limit + .01f)
                assertTrue(m.contentHeight(fh) <= h + .01f)
                assertTrue(fw >= limit - .01f || (m.gap(fh) <= 4.01f && m.contentHeight(fh) >= h - .01f))
                assertEquals(r.ratioFloat, x/y, .00001f)
            }
        }
    }

    @Test fun portraitAndLandscapeLimits() {
        val m = FinderLayout(424f, 940f, 48f)
        val (w, h) = m.frameSize(.75f)
        assertEquals(340f, w - 2 * m.bezel, .01f)
        assertEquals(453.33f, h - 2 * m.bezel, .01f)
        assertTrue(m.frameSize(9f / 16).first < w)
        assertTrue(m.frameSize(16f / 9).second < h)
    }

    @Test fun referenceProportions() {
        val m = FinderLayout(400f, 860f)
        assertEquals(.922f, m.frameSize(1f).first / 400, .001f)
        assertEquals(.771f, (m.frameSize(1f).first - 2 * m.bezel) / 400, .002f)
        assertEquals(.183f, m.shutter / 400, .01f)
    }

    @Test fun cutoutAndShortScreen() {
        val p = com.flowcam.core.designsystem.theme.PillGeometry.measure(393f, 40f, 196.5f, 22f, 34f, 34f)
        assertEquals(148f, p.width, .01f)
        val wide = com.flowcam.core.designsystem.theme.PillGeometry.measure(393f, 40f, 196.5f, 22f, 210f, 34f)
        assertEquals(p, wide)
        assertEquals(40f, p.height, .01f)
        assertEquals(22f, p.top + p.height / 2, .01f)
        assertEquals(196.5f, p.left + p.width / 2, .01f)
        assertTrue(p.left + p.width <= 393f - 44)
        val m = FinderLayout(320f, 600f, 48f)
        assertTrue(m.contentHeight(m.frameSize(.75f).second) <= 600.01f)
        assertTrue(m.pad(m.frameSize(.75f).second) >= 80f)
        val tiny = FinderLayout(320f, 460f, 48f)
        val frame = tiny.frameSize(.75f).second
        assertTrue(tiny.contentHeight(frame) > 460f)
        assertTrue(48f + frame + tiny.gap(frame) * 3.93f + tiny.lens + tiny.shutter <= 460f)
    }

    @Test fun fallbackAndSideCutout() {
        val p = com.flowcam.core.designsystem.theme.PillGeometry.measure(360f, 48f)
        assertEquals(6f, p.top, .01f)
        val flat = com.flowcam.core.designsystem.theme.PillGeometry.measure(360f, 24f)
        assertEquals(2f, flat.top, .01f)
        val side = com.flowcam.core.designsystem.theme.PillGeometry.measure(360f, 32f, 25f, 18f, 20f, 20f)
        assertEquals(0f, side.left, .01f)
        assertTrue(side.bottom >= 28f)
    }
}
