package com.flowcam.core.graphics

import com.flowcam.core.graphics.model.ColorGradingParams
import org.junit.Assert.*
import org.junit.Test

class FilmMatrixTest {
    @Test fun zeroStrengthIsIdentity() {
        assertArrayEquals(filmMatrix(ColorGradingParams()),
            filmMatrix(ColorGradingParams(temperature = .4f, saturation = -.6f, intensity = 0f)),
            .00001f)
    }
    @Test fun fullMonoHasEqualChannels() {
        val m = filmMatrix(ColorGradingParams(saturation = -1f, intensity = 1f))
        for (i in 0..4) {
            assertEquals(m[i], m[i+5], .00001f)
            assertEquals(m[i], m[i+10], .00001f)
        }
        assertEquals(1f, m[18], 0f)
    }
}
