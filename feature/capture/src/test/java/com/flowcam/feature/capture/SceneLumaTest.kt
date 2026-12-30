package com.flowcam.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class SceneLumaTest {
    @Test
    fun smallFluctuationsStayInOneBucket() {
        assertEquals(.32f, quantizeSceneLuma(.311f), 0f)
        assertEquals(.32f, quantizeSceneLuma(.329f), 0f)
        assertEquals(.34f, quantizeSceneLuma(.331f), 0f)
        assertEquals(0f, quantizeSceneLuma(-.1f), 0f)
        assertEquals(1f, quantizeSceneLuma(1.1f), 0f)
    }
}
