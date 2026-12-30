package com.flowcam.core.camera

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/** 对数空间三次缓出。两倍以内用相同节奏，跨度更大时延长推拉。 */
internal class ZoomRamp(private val from: Float, private val to: Float) {
    private val start = ln(from)
    private val delta = ln(to) - start
    val durationMs = (280 + 120 * (abs(delta) - ln(2f)).coerceAtLeast(0f)).toLong().coerceAtMost(450)

    fun at(t: Float): Float {
        if (t <= 0f) return from
        if (t >= 1f) return to
        val u = 1f - t
        return exp(start + delta * (1f - u * u * u)).coerceIn(minOf(from, to), maxOf(from, to))
    }
}
