package com.prism.music.ui.tv.kinetic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KineticBeatTest {
    @Test fun kicksDecayAndCalibrationDoesNotShiftTheWords() {
        val beat = KineticBeat()
        fun pulse(time: Long, energy: Float, offset: Int = 0) = beat.sample(time, energy, offset, false, .12f)
        assertEquals(.12f, pulse(0, 0f), .001f)
        assertEquals(0f, pulse(100, .8f, 100), .001f)
        assertEquals(1f, pulse(200, .15f, 100), .001f)
        assertTrue(pulse(300, 0f, 100) < .6f)
        assertEquals(.12f, pulse(1400, 0f), .001f)
        assertEquals(.12f, pulse(0, 0f), .001f)
        for (i in 0..3) {
            val t = 100L + 500L * i
            pulse(t, .9f)
            pulse(t + 100, .01f)
            pulse(t + 300, 0f)
        }
        assertEquals(1f, pulse(2000, 0f, -100), .001f)
    }
}
