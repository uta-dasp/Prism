package com.prism.music.playback

import android.app.Application
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import com.prism.music.ui.tv.kinetic.KineticMood
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DasTimingTest {
    private val host = "com.prism.music.dev"
    private val caller = "io.freemytv.personal"
    private fun timed(text: String, start: Long = 0, end: Long = start + 300) =
        LyricLine(start, text, end, listOf(LyricWord(start, end, text)))

    @Test fun exactHostCallerUidAndSigningCertificateAreAllRequired() {
        assertTrue(DasTiming.allowed(host, caller, 10200, 10200, true))
        assertFalse(DasTiming.allowed("com.prism.music", caller, 10200, 10200, true))
        assertFalse(DasTiming.allowed(host, null, 10200, 10200, true))
        assertFalse(DasTiming.allowed(host, "$caller.themepreview", 10200, 10200, true))
        assertFalse(DasTiming.allowed(host, caller, 10200, 10300, true))
        assertFalse(DasTiming.allowed(host, caller, -1, -1, true))
        assertFalse(DasTiming.allowed(host, caller, 10200, 10200, false))
    }

    @Test fun inactiveOverlayCoverOnlyMissingSongAndStaleItemFailClosed() {
        // CarLyrics passes no song when the overlay is off or the real player's item has changed.
        assertFalse(DasTiming.eligible(null, "a", true, false, true))
        assertFalse(DasTiming.eligible("a", null, true, false, true))
        assertFalse(DasTiming.eligible("a", "b", true, false, true))
        assertFalse(DasTiming.eligible("a", "a", false, false, true))
        assertFalse(DasTiming.eligible("a", "a", true, true, false))
        assertTrue(DasTiming.eligible("a", "a", true, false, false))
        // Prism's TEXT mode always puts the lyric in the title.
        assertTrue(DasTiming.eligible("a", "a", true, true, true))
    }

    @Test fun sourceSyllablesUsePrismWordBoundariesAndDuetsKeepOriginalLineNumbers() {
        val lyrics = listOf(
            LyricLine(0, "", 900, isGap = true),
            LyricLine(900, "Sunrise now", 2100, listOf(
                LyricWord(900, 1060, "Sun"), LyricWord(1060, 1640, "rise "), LyricWord(1800, 2100, "now"),
            )),
            timed("আলো", 1300, 1950),
        )
        val track = requireNotNull(DasTrack.prepare("one", lyrics, "hard rock"))
        assertEquals(KineticMood.ROCK, track.mood)
        val reply = requireNotNull(track.response("one", track.mood, 90L))
        assertEquals(setOf("id", "mood", "offsetMs", "text", "line", "flags", "startMs", "endMs"), reply.keySet())
        assertEquals("one", reply.getString("id"))
        assertEquals("ROCK", reply.getString("mood"))
        assertEquals(90L, reply.getLong("offsetMs"))
        assertArrayEquals(arrayOf("Sunrise", "আলো", "now"), reply.getStringArray("text"))
        assertArrayEquals(longArrayOf(900, 1300, 1800), reply.getLongArray("startMs"))
        assertArrayEquals(longArrayOf(1640, 1950, 2100), reply.getLongArray("endMs"))
        assertArrayEquals(intArrayOf(1, 2, 1), reply.getIntArray("line"))
        assertArrayEquals(byteArrayOf(1, 3, 2), reply.getByteArray("flags"))
    }

    @Test fun staleIdIsRejectedAndChangingOffsetOrMoodDoesNotRetimeWords() {
        val track = requireNotNull(DasTrack.prepare("one", listOf(timed("hello", 100)), null))
        assertNull(track.response("two", track.mood, 0))
        assertNull(track.response("one", track.mood, Long.MIN_VALUE))
        assertNull(track.response("one", track.mood, 86_400_001))
        val first = requireNotNull(track.response("one", KineticMood.ROCK, -125L))
        val next = requireNotNull(track.response("one", KineticMood.HIPHOP, 200L))
        assertEquals("ROCK", first.getString("mood"))
        assertEquals(-125L, first.getLong("offsetMs"))
        assertEquals("HIPHOP", next.getString("mood"))
        assertEquals(200L, next.getLong("offsetMs"))
        assertArrayEquals(longArrayOf(100), next.getLongArray("startMs"))
        assertArrayEquals(longArrayOf(400), next.getLongArray("endMs"))
    }

    @Test fun plainLineTimingProvidesMoodAndOffsetWithoutTextOrSyntheticWords() {
        val track = requireNotNull(DasTrack.prepare("one", listOf(LyricLine(1200, "hello again", 2100)), "folk"))
        val data = requireNotNull(track.response("one", track.mood, 250))
        assertEquals(setOf("id", "mood", "offsetMs"), data.keySet())
        assertEquals("INDIE", data.getString("mood"))
        assertEquals(250L, data.getLong("offsetMs"))
    }

    @Test fun invalidIdsEmptyInputsAndOutOfBoundsStampsNeverProduceATrack() {
        assertNull(DasTrack.prepare("", listOf(timed("a")), null))
        assertNull(DasTrack.prepare("a".repeat(501), listOf(timed("a")), null))
        assertNull(DasTrack.prepare("one", emptyList(), null))
        assertNull(DasTrack.prepare("one", listOf(LyricLine(0, "♪", isGap = true)), null))
        assertNull(DasTrack.prepare("one", listOf(timed("b", -3, 200)), null))
        assertNull(DasTrack.prepare("one", listOf(timed("b", 86_400_000)), null))
        assertNotNull(DasTrack.prepare("one", listOf(timed("b", 86_399_999, 86_400_000)), null))
    }

    @Test fun payloadLimitsCountUtf16CharactersAndActualOutputWords() {
        assertNotNull(DasTrack.prepare("one", listOf(timed("🎵x".repeat(133))), null))
        assertNull(DasTrack.prepare("one", listOf(timed("x".repeat(401))), null))
        val full = List(4096) { timed("abcdefgh", 300L * it) }
        assertNotNull(DasTrack.prepare("one", full, null))
        assertNull(DasTrack.prepare("one", full.dropLast(1) + timed("abcdefghi"), null))
        val dense = List(4097) { LyricWord(100L * it, 100L * it + 90, "a ") }
        assertNull(DasTrack.prepare("one", listOf(LyricLine(0, "a", words = dense)), null))
    }
}
