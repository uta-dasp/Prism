// Adapted from Dot-Play kineticWords.test.ts, interlude.test.ts and songMood.test.ts (0c73d0cf).
// Copyright (c) 2026 Ansh Bhatt. MIT license, see the Dot-Play notice in assets/licenses.
package com.prism.music.ui.tv.kinetic

import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KineticTimelineTest {
    @Test fun supportsBothLeadingAndTrailingSyllableBoundaries() {
        for ((a, b, c) in listOf(Triple("oh", " bab", "y"), Triple("oh ", "bab", "y"))) {
            val line = LyricLine(
                1000, "oh baby", 4000, listOf(
                    LyricWord(1000, 1500, a), LyricWord(2000, 2400, b), LyricWord(2400, 3200, c),
                ), background = listOf(LyricWord(1300, 1800, "echo")),
            )
            val t = buildTimeline(listOf(line))
            assertEquals(
                listOf(KWord("oh", 1000, 1500, 0, first = true), KWord("baby", 2000, 3200, 0, last = true)),
                t.words,
            )
            assertEquals(0.5f, t.words[1].progress(2600), 0f)
        }
    }

    @Test fun handlesEmptyAndInstrumentalInputWithoutInventingCues() {
        val t = buildTimeline(listOf(LyricLine(0, " ♪♩ ♬ "), LyricLine(100, "break", isGap = true), LyricLine(200, "")))
        assertTrue(t.words.isEmpty())
        assertEquals(-1, t.leadIndex(0))
        assertEquals(-1, t.active(3000))
        assertEquals(-1, t.cardIndex(-1))
        assertTrue(t.group(-1).isEmpty())
        assertEquals(KCamera(), t.camera(0))
        assertEquals(0f, t.wordHit(0))
        assertEquals(-1f, t.introProgress(0))
        assertEquals(-1f, t.breakProgress(0))
    }

    @Test fun lineOnlyDustBalancesAndStaggersWithoutLosingLineNumbers() {
        val long = "I can see the stars from way up here tonight my love"
        val t = buildTimeline(
            listOf(
                LyricLine(0, "♫"),
                LyricLine(500, "short line"),
                LyricLine(3000, "hold me closer tiny dancer now", 6000),
                LyricLine(6000, long, 9000),
            ),
        )
        assertTrue(t.lineOnly)
        assertEquals(KWord("short line", 500, 2500, 1, first = true, last = true), t.words[0])
        assertEquals(listOf("hold me closer", "tiny dancer now"), t.words.slice(1..2).map { it.text })
        val rows = t.words.slice(t.group(4))
        assertEquals(long, rows.joinToString(" ") { it.text })
        assertEquals(listOf(6000L, 6060L, 6120L), rows.map { it.startMs })
        assertTrue(rows.all { it.line == 3 && it.endMs == 9000L })
        assertTrue(rows.first().first && rows.last().last)
    }

    @Test fun mixedTimingFillsOnlyTheUntimedLine() {
        val lines = listOf(
            LyricLine(500, "空海", 1700, listOf(LyricWord(500, 500, " "), LyricWord(500, 900, "空"), LyricWord(1100, 1100, "海"))),
            LyricLine(2000, "red blue green white", 6000),
        )
        val t = buildTimeline(lines)
        assertTrue(!t.lineOnly)
        assertEquals(listOf(500L, 1100L, 2000L, 3000L, 4000L, 5000L), t.words.map { it.startMs })
        assertEquals(1400L, t.words[1].endMs)
        assertEquals(2..5, t.lineRange(4))
        assertEquals(2..4, t.group(4))
        assertEquals(5..5, t.group(5))
        assertTrue(lines.last().words.isEmpty())
    }

    @Test fun simultaneousAndInterleavedCuesRemainStableAndSeekable() {
        val t = buildTimeline(
            listOf(
                LyricLine(1000, "one three", 3000, listOf(LyricWord(1000, 1500, "one"), LyricWord(2000, 2500, "three"))),
                LyricLine(1000, "two", 1800, alignEnd = true),
            ),
        )
        assertEquals(listOf("one", "two", "three"), t.words.map { it.text })
        assertEquals(listOf(0, 1, 0), t.words.map { it.line })
        assertEquals(-1, t.active(999))
        assertEquals(1, t.active(1000))
        assertEquals(2, t.active(20000))
        assertEquals(1, t.leadIndex(1000))
        assertEquals(0L, t.motion[1].leadMs)
        assertEquals(1..1, t.group(1))
        assertTrue(t.cards.all { it.from == it.to })
        assertTrue(t.camera(1000).scale.isFinite())
    }

    @Test fun introAndBreakThresholdsRespectSettleAndLeadOut() {
        val t = buildTimeline(listOf(LyricLine(2000, "one", 3000), LyricLine(6000, "two", 6800)))
        assertEquals(0.5f, t.introProgress(800))
        assertEquals(-1f, t.introProgress(1600))
        assertEquals(-1f, t.breakProgress(3599))
        assertEquals(0f, t.breakProgress(3600))
        assertEquals(0.5f, t.breakProgress(4600))
        assertEquals(-1f, t.breakProgress(5600))
        assertEquals(-1f, t.breakProgress(8000))
        val short = buildTimeline(listOf(LyricLine(1999, "one", 3000), LyricLine(5999, "two", 6800)))
        assertEquals(-1f, short.introProgress(500))
        assertEquals(-1f, short.breakProgress(4600))
    }

    @Test fun genreOrderAndAutomaticStylesMatchDotPlay() {
        val tags = listOf("Punjabi hip hop", "R&B/Soul", "indie rock", "dance pop", "EDM", "bedroom pop", "Punjabi pop", "Qawwali")
        val moods = tags.map { detectMood(emptyList(), it) }
        assertEquals(KineticMood.entries.toList(), moods)
        assertEquals(
            listOf("EDIT", "FADE", "EDIT", "LENS", "LENS", "TYPEWRITER", "LENS", "EDIT"),
            moods.map { it.autoStyle().name },
        )
        assertEquals(1f, KineticMood.HIPHOP.amount(true))
        assertEquals(0.56f, KineticMood.ROMANTIC.amount(true), 0.0001f)
    }

    @Test fun majorityIndicOverridesDeliveryRateButGenreWins() {
        fun timed(n: Int, indic: Int = 0) = List(n) { i ->
            KWord(if (i < indic) "মন" else "bird", i * 10000L / n, (i + 1) * 10000L / n, 0)
        }
        assertEquals(KineticMood.POP, detectMood(emptyList(), null))
        assertEquals(KineticMood.ROMANTIC, detectMood(timed(12), "memo therapy"))
        assertEquals(KineticMood.POP, detectMood(timed(13), null))
        assertEquals(KineticMood.HIPHOP, detectMood(timed(28, 14), null))
        assertEquals(KineticMood.DESI, detectMood(timed(28, 15), null))
        assertEquals(KineticMood.SUFI, detectMood(timed(28, 15), "Ghazal"))
    }
}
