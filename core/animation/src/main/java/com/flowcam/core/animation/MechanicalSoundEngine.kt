package com.flowcam.core.animation

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * 原创程序合成 16-bit PCM 机械声效引擎（完全离线、零第三方版权音频依赖）。
 * 覆盖 AGENTS.md §15 全部 8 类机械交互音效：
 * 胶囊展开、镜头切换、快门触发、机械滚轴、相纸摩擦、相纸脱离、照片翻转、滤镜切换。
 */
enum class MechanicalSoundEffect {
    CAPSULE_EXPAND,
    LENS_SWITCH,
    SHUTTER_TRIGGER,
    MECHANICAL_ROLLER,
    PAPER_FRICTION,
    PAPER_DETACH,
    PAPER_FLIP,
    FILTER_SWITCH
}

class MechanicalSoundEngine {
    companion object {
        private const val SAMPLE_RATE = 22050
    }

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "FlowCam-Sound").apply { isDaemon = true }
    }
    private val cache = HashMap<MechanicalSoundEffect, ShortArray>()

    @Volatile
    private var released = false

    fun play(effect: MechanicalSoundEffect, enabled: Boolean) {
        if (!enabled || released) return
        // release 可能在前置检查后关闭执行器，此时丢弃音效。
        try {
            executor.execute {
                if (released) return@execute
                runCatching {
                    val pcm = synchronized(cache) {
                        cache.getOrPut(effect) { synthesize(effect) }
                    }
                    playPcm(pcm)
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            if (!released) throw e
        }
    }

    fun release() {
        released = true
        executor.shutdownNow()
        synchronized(cache) { cache.clear() }
    }

    private fun playPcm(pcm: ShortArray) {
        val byteLen = pcm.size * 2
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(byteLen, minBuf.coerceAtLeast(2048))
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            val durationMs = (pcm.size * 1000L / SAMPLE_RATE) + 35L
            Thread.sleep(durationMs.coerceAtMost(900L))
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    /** 确定性物理声学包络合成（短促、清脆、克制的相机机械质感） */
    fun synthesize(effect: MechanicalSoundEffect): ShortArray {
        val rng = Random(effect.ordinal * 7919 + 13)
        return when (effect) {
            MechanicalSoundEffect.CAPSULE_EXPAND -> buildSamples(0.11f) { t ->
                val freq = 260f + 420f * (t / 0.11f)
                val env = sin(PI * (t / 0.11f)).toFloat() * exp(-t * 14f)
                sin(2f * PI.toFloat() * freq * t) * env * 0.24f
            }
            MechanicalSoundEffect.LENS_SWITCH -> buildSamples(0.045f) { t ->
                val click = sin(2f * PI.toFloat() * 1450f * t) * exp(-t * 95f)
                val body = sin(2f * PI.toFloat() * 380f * t) * exp(-t * 55f)
                (click * 0.45f + body * 0.35f) * 0.42f
            }
            MechanicalSoundEffect.SHUTTER_TRIGGER -> buildSamples(0.085f) { t ->
                val curtain1 = (rng.nextFloat() * 2f - 1f) * exp(-t * 80f) * 0.55f
                val metal = sin(2f * PI.toFloat() * 920f * t) * exp(-t * 60f) * 0.35f
                val curtain2 = if (t > 0.032f) {
                    val dt = t - 0.032f
                    ((rng.nextFloat() * 2f - 1f) * 0.35f + sin(2f * PI.toFloat() * 680f * dt) * 0.25f) * exp(-dt * 90f)
                } else 0f
                (curtain1 + metal + curtain2) * 0.62f
            }
            MechanicalSoundEffect.MECHANICAL_ROLLER -> buildSamples(0.55f) { t ->
                val ramp = (t / 0.08f).coerceAtMost(1f) * ((0.55f - t) / 0.10f).coerceIn(0f, 1f)
                val motor = sin(2f * PI.toFloat() * 118f * t) * 0.45f +
                    sin(2f * PI.toFloat() * 236f * t) * 0.28f +
                    sin(2f * PI.toFloat() * 36f * t) * 0.18f
                val gearNoise = (rng.nextFloat() * 2f - 1f) * 0.16f
                (motor + gearNoise) * ramp * 0.28f
            }
            MechanicalSoundEffect.PAPER_FRICTION -> buildSamples(0.42f) { t ->
                val env = sin(PI * (t / 0.42f)).toFloat()
                val raw = (rng.nextFloat() * 2f - 1f)
                val mod = 0.7f + 0.3f * sin(2f * PI.toFloat() * 19f * t)
                raw * env * mod * 0.15f
            }
            MechanicalSoundEffect.PAPER_DETACH -> buildSamples(0.065f) { t ->
                val pop = sin(2f * PI.toFloat() * (520f - t * 2400f) * t) * exp(-t * 65f)
                val snap = (rng.nextFloat() * 2f - 1f) * exp(-t * 110f) * 0.25f
                (pop + snap) * 0.42f
            }
            MechanicalSoundEffect.PAPER_FLIP -> buildSamples(0.14f) { t ->
                val env = sin(PI * (t / 0.14f)).toFloat()
                val swish = (rng.nextFloat() * 2f - 1f) * 0.22f
                val tone = sin(2f * PI.toFloat() * (320f + t * 900f) * t) * 0.14f
                (swish + tone) * env * 0.36f
            }
            MechanicalSoundEffect.FILTER_SWITCH -> buildSamples(0.030f) { t ->
                sin(2f * PI.toFloat() * 1820f * t) * exp(-t * 130f) * 0.28f
            }
        }
    }

    private fun buildSamples(durationSec: Float, fn: (Float) -> Float): ShortArray {
        val count = (SAMPLE_RATE * durationSec).toInt().coerceAtLeast(1)
        return ShortArray(count) { i ->
            val sample = fn(i.toFloat() / SAMPLE_RATE).coerceIn(-0.98f, 0.98f)
            (sample * Short.MAX_VALUE).toInt().toShort()
        }
    }
}
