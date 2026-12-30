package com.flowcam.core.designsystem

import com.flowcam.core.designsystem.components.panLimit
import org.junit.Assert.assertEquals
import org.junit.Test

class PrintPanTest {
    @Test fun shortAxisStaysCenteredUntilItOverflows() {
        assertEquals(0f, panLimit(240f, 800, 3f), .001f)
        assertEquals(80f, panLimit(240f, 800, 4f), .001f)
    }

    @Test fun fittedAxisCanReachBothEdges() {
        assertEquals(0f, panLimit(720f, 720, 1f), .001f)
        assertEquals(540f, panLimit(720f, 720, 2.5f), .001f)
    }
}
