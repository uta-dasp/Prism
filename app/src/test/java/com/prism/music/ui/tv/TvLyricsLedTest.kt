package com.prism.music.ui.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvLyricsLedTest {
    @Test fun packsOnlyRgbAndAClampedFinitePulse() {
        val frames = TvLedFrames()
        frames.offer(0x7f183782, 0.5436f)
        assertEquals(0x183782, frames.rgb)
        assertEquals(544, frames.pulse)
        frames.offer(-1, 12f)
        assertEquals(0xffffff, frames.rgb)
        assertEquals(1000, frames.pulse)
        for (bad in listOf(-0.5f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            frames.offer(0, bad)
            assertEquals(0, frames.pulse)
        }
    }

    @Test fun newestFrameWinsWithoutQueuingOrReplayingStalePulses() {
        val frames = TvLedFrames()
        assertEquals(-1L, frames.delayMs(120))
        frames.offer(0xaaaaaa, 1f)
        assertEquals(0L, frames.delayMs(120))
        frames.sent(120)
        assertEquals(-1L, frames.delayMs(121))
        frames.offer(0xbbbbbb, 0.7f)
        assertEquals(50L, frames.delayMs(153))
        frames.offer(0xcccccc, 0.3f)
        assertEquals(17L, frames.delayMs(186))
        assertEquals(0L, frames.delayMs(203))
        assertEquals(0xcccccc, frames.rgb)
        assertEquals(300, frames.pulse)
        frames.sent(203)
        assertEquals(-1L, frames.delayMs(5000))
    }

    @Test fun aLongFrameDoesNotCauseABurstAndNewSessionsCanStartImmediately() {
        val frames = TvLedFrames()
        frames.offer(123, 1f)
        frames.sent(100)
        frames.offer(234, 1f)
        assertEquals(0L, frames.delayMs(700))
        frames.sent(700)
        frames.offer(345, 0f)
        assertEquals(83L, frames.delayMs(700))
        val next = TvLedFrames()
        assertEquals(-1L, next.delayMs(700))
        next.offer(456, 1f)
        assertEquals(0L, next.delayMs(700))
    }

    @Test fun onlyTheActiveSessionAndDashboardUidCanChangeStatus() {
        assertNull(tvLedReply(false, 10112, 10112, 3, 1))
        assertNull(tvLedReply(true, 10112, 10113, 3, 1))
        assertNull(tvLedReply(true, -1, -1, 3, 1))
        assertNull(tvLedReply(true, 10112, 10112, 2, 1))
        assertNull(tvLedReply(true, 10112, 10112, 3, 2))
        assertEquals(TvLedState.LINKED, tvLedReply(true, 10112, 10112, 3, 1))
        assertEquals(TvLedState.CONNECTING, tvLedReply(true, 10112, 10112, 3, 0))
        assertEquals(TvLedState.UNAVAILABLE, tvLedReply(true, 10112, 10112, 3, -1))
    }
}
