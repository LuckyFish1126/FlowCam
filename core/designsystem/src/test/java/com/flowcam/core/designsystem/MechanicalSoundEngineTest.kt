package com.flowcam.core.designsystem

import com.flowcam.core.animation.MechanicalSoundEffect
import com.flowcam.core.animation.MechanicalSoundEngine
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MechanicalSoundEngineTest {

    @Test
    fun allEightMechanicalEffectsSynthesizeNonEmptyBoundedPcm() {
        val engine = MechanicalSoundEngine()
        try {
            MechanicalSoundEffect.entries.forEach { effect ->
                val pcm = engine.synthesize(effect)
                assertTrue("Effect $effect should have samples", pcm.size >= 400)
                val peak = pcm.maxOf { abs(it.toInt()) }
                assertTrue("Effect $effect should produce audible non-zero energy", peak > 500)
                assertTrue("Effect $effect should not clip Short.MAX_VALUE", peak <= Short.MAX_VALUE)
            }
        } finally {
            engine.release()
        }
    }
}
