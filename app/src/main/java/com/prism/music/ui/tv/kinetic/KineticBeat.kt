// Visual accents adapted from Dot-Play beatSync.ts (0c73d0cf).
// Copyright (c) 2026 Ansh Bhatt. MIT license, see assets/licenses/dot-play.txt.
package com.prism.music.ui.tv.kinetic

import kotlin.math.abs
import kotlin.math.exp

/**
 * Sample the existing speaker-aligned visualizer once per drawn frame. A bass rise triggers a
 * short pulse. Repeated intervals let a negative calibration anticipate the next kick. The
 * prediction expires on a missed beat, silence or a seek. Never change the lyric playhead here.
 */
internal class KineticBeat {
    private var last = -1L
    private var bass = 0f
    private var floor = 0f
    private var onset = -1L
    private var period = 0L
    private var consistent = 0
    private var strength = 0f
    private var sampled = -1L

    fun sample(ms: Long, energy: Float, offsetMs: Int, everyKick: Boolean, fallback: Float): Float {
        if (ms < last || ms - last > 350L) {
            onset = -1
            sampled = -1
            consistent = 0
            period = 0
            floor = 0f
            bass = 0f
        }
        if (ms != last) {
            last = ms
            val rise = energy - bass
            if (energy > 0.02f) sampled = ms
            if (rise > 0.075f && energy > floor * 1.12f && (onset < 0 || ms - onset >= 180)) {
                val interval = ms - onset
                if (onset >= 0 && interval in 240..1100) {
                    if (abs(interval - period) <= 75) {
                        period = (period * 2 + interval) / 3
                        consistent++
                    } else {
                        period = interval
                        consistent = 0
                    }
                } else {
                    consistent = 0
                    period = 0
                }
                onset = ms
                strength = when {
                    energy > 0.42f || rise > 0.25f -> (energy + rise).coerceIn(0.55f, 1f)
                    everyKick -> 0.6f
                    else -> 0f
                }
            }
            floor += (energy - floor) * 0.09f
            bass = energy
        }
        if (sampled < 0 || ms - sampled > 400 || onset < 0 || ms - onset > 1500) return fallback
        var age = ms - onset - offsetMs.coerceIn(-150, 150)
        if (consistent > 0 && offsetMs < 0 && age >= period && ms - onset < period) age -= period
        if (age !in 0..799) return 0f
        return (strength * exp(-age / 170.0)).toFloat()
    }
}
