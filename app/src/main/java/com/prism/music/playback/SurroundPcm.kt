package com.prism.music.playback

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * PCM after Prism's normal effects, in 48 kHz WAV order for the AC-3 encoder.
 * The fractional phase and filter history belong to the output, not individual decoder buffers.
 * The audio thread does not allocate per sample or per packet.
 */
internal class SurroundPcm(val rate: Int, val channels: Int, private val floating: Boolean) {
    init {
        require(rate in 32000..192000 && (channels == 2 || channels == 6))
    }

    private val stride = channels * if (floating) 4 else 2
    private val resample = rate != RATE
    private val coefficients = if (resample) kernel(rate) else FloatArray(0)
    private val history = FloatArray(TAPS * channels)
    private val sample = FloatArray(channels)
    private val ambience = FloatArray(1024)
    private var cursor = 0
    private var phase = 0
    private var delay = 0
    private var low = 0f
    private var bass = 0f
    private var sideLow = 0f
    private var sideHigh = 0f
    var volume = 1f
    var inputFrames = 0L
        private set

    fun clear() {
        cursor = 0
        phase = 0
        delay = 0
        inputFrames = 0
        low = 0f
        bass = 0f
        sideLow = 0f
        sideHigh = 0f
        history.fill(0f)
        ambience.fill(0f)
    }

    /** May leave a fractional output sample pending even when all input bytes were consumed. */
    fun fill(input: ByteBuffer, output: ByteBuffer) {
        while (output.remaining() >= FRAME_BYTES) {
            if (phase < rate) {
                if (input.remaining() < stride) return
                for (ch in 0 until channels) {
                    val v = if (floating) input.float else input.short * (1f / 32768f)
                    val safe = if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
                    if (resample) history[cursor * channels + ch] = safe else sample[ch] = safe
                }
                inputFrames++
                cursor = (cursor + 1) and (TAPS - 1)
                phase += RATE
                if (phase < rate) continue
            }
            phase -= rate
            if (resample) {
                val start = (phase * PHASES / RATE) * TAPS
                for (ch in 0 until channels) {
                    var value = 0f
                    for (tap in 0 until TAPS) {
                        val pos = (cursor + tap) and (TAPS - 1)
                        value += history[pos * channels + ch] * coefficients[start + tap]
                    }
                    sample[ch] = value.coerceIn(-1f, 1f)
                }
            }
            if (channels == 6) {
                for (ch in 0 until 6) output.putFloat(sample[ch] * volume)
            } else {
                upmix(output, sample[0], sample[1])
            }
        }
    }

    private fun upmix(out: ByteBuffer, left: Float, right: Float) {
        val mid = (left + right) * .5f
        val side = (left - right) * .5f
        // A shared vocal stays at the front. The difference drives two staggered,
        // band-limited reflections (13 and 19 ms), with no delayed vocal copy for mono.
        sideLow += .01944f * (side - sideLow)
        sideHigh += .625f * (side - sideLow - sideHigh)
        ambience[delay] = sideHigh
        val rearL = ambience[(delay - 624) and 1023]
        val rearR = ambience[(delay - 912) and 1023]
        delay = (delay + 1) and 1023
        // Two low-pass poles at 110 Hz. Allow for the receiver's LFE gain.
        low += .01430f * (mid - low)
        bass += .01430f * (low - bass)
        out.putFloat((left * .80f - mid * .16f) * volume)
        out.putFloat((right * .80f - mid * .16f) * volume)
        out.putFloat(mid * .55f * volume)
        out.putFloat(bass * .16f * volume)
        out.putFloat(rearL * .48f * volume)
        out.putFloat(-rearR * .48f * volume)
    }

    companion object {
        const val RATE = 48000
        const val FRAME_BYTES = 6 * 4
        const val BLOCK = 1536
        private const val TAPS = 32
        private const val PHASES = 160

        // Blackman-windowed sinc. Unity gain for every phase, including 44.1 -> 48 kHz.
        private fun kernel(rate: Int): FloatArray {
            val table = FloatArray(TAPS * PHASES)
            val cutoff = min(1.0, RATE.toDouble() / rate) * .94
            for (p in 0 until PHASES) {
                var sum = 0.0
                for (tap in 0 until TAPS) {
                    val x = tap - TAPS / 2 + p.toDouble() / PHASES
                    val angle = 2 * PI * tap / (TAPS - 1)
                    val w = .42 - .5 * cos(angle) + .08 * cos(2 * angle)
                    val v = w * if (x == 0.0) cutoff else sin(PI * cutoff * x) / (PI * x)
                    table[p * TAPS + tap] = v.toFloat()
                    sum += v
                }
                for (tap in 0 until TAPS) {
                    val at = p * TAPS + tap
                    table[at] = (table[at] / sum).toFloat()
                }
            }
            return table
        }
    }
}
