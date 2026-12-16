// Adapted from Dot-Play kineticMotion.test.ts (0c73d0cf).
// Copyright (c) 2026 Ansh Bhatt. MIT license, see the Dot-Play notice in assets/licenses.
package com.prism.music.ui.tv.kinetic

import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class KineticMotionTest {
    private val sample = run {
        val text = "great nothing turn the circle around hope winter river velvet mist falling sunsets love dream".split(" ")
        val starts = listOf(2400L, 2640L, 2870L, 3070L, 3280L, 3500L, 4280L, 4490L, 4870L, 5190L, 5320L, 5900L, 9200L, 10100L, 10800L)
        val words = text.mapIndexed { i, word ->
            val duration = when (i) {
                5 -> 730L
                11 -> 250L
                13 -> 660L
                14 -> 750L
                else -> 150L
            }
            LyricWord(starts[i], starts[i] + duration, word)
        }
        words.chunked(6).map { line ->
            LyricLine(line.first().startMs, line.joinToString(" ") { it.text }, line.last().endMs, line)
        }
    }

    @Test fun hashAndGlyphWidthMatchTheReferenceAcrossScripts() {
        assertEquals(1335831723L, hash32(0, "hello"))
        assertEquals(2301020055L, hash32(3, "🙌"))
        assertEquals(4.65f, glyphUnits("사랑해"), 0.001f)
        assertEquals(4.55f, glyphUnits("愛 me"), 0.001f)
        assertEquals(1f, glyphUnits("🙌"), 0.001f)
        assertTrue(isFiller("The,") && isFiller("ka") && !isFiller("midnight"))
    }

    // Golden results from running Dot-Play's buildMotionTrack and cameraAt on the sample above.
    @Test fun fixedTrackMatchesOriginalCardsAndEntrances() {
        val t = buildTimeline(sample)
        assertEquals(listOf(0..5, 6..11, 12..12, 13..14), t.cards.map { it.from..it.to })
        assertEquals(listOf(5, -1, 12, -1), t.cards.map { it.hero })
        assertEquals(listOf(KLayout.SIDE, KLayout.SPLIT, KLayout.HERO, KLayout.STACK), t.cards.map { it.layout })
        assertEquals(listOf(KMove.PUSH, KMove.PULL, KMove.PUSH, KMove.RISE), t.cards.map { it.move })
        assertEquals(listOf(2, 1, 2, 0), t.cards.map { it.align })
        assertEquals(listOf(1, 0, 1, 1), t.cards.map { it.shift })
        assertEquals(
            "ZOOM STRETCH CUT ZOOM STRETCH SNAP STRETCH ZOOM STRETCH CUT STRETCH ZOOM SNAP SOFT SOFT",
            t.motion.joinToString(" ") { it.entrance.name },
        )
        assertEquals(listOf(32, 32, 30, 32, 32, 110, 32, 51, 43, 30, 65, 78, 120, 120, 120), t.motion.map { it.leadMs.toInt() })
        assertEquals(730L, t.motion[5].holdMs)
    }

    @Test fun cameraAndHitMatchAtFixedTimesRegardlessOfSeekOrder() {
        val t = buildTimeline(sample)
        val pose = t.camera(4650)
        assertEquals(0.3850787f, pose.x, 0.00001f)
        assertEquals(-1.3477755f, pose.tilt, 0.00001f)
        assertEquals(1.0718436f, pose.scale, 0.00001f)
        assertEquals(-1.9860593f, t.camera(11500).y, 0.00001f)
        assertEquals(-0.1555625f, t.camera(0).x, 0.00001f)
        assertEquals(-0.1036887f, t.camera(7000).x, 0.00001f)
        assertEquals(0.7347119f, t.camera(9540).x, 0.00001f)
        assertEquals(0f, t.wordHit(1500))
        assertEquals(1f, t.wordHit(3500))
        assertEquals(0.1975158f, t.wordHit(2500), 0.00001f)
        assertEquals(pose, t.camera(4650))
        assertEquals(pose.x / 2f, t.camera(4650, 0.5f).x, 0.00001f)
        assertEquals(KCamera(), t.camera(4650, 0f))
    }

    @Test fun everyMoodCoversEachWordOnceAndOnlyLeadsByHalfTheGap() {
        val original = buildTimeline(sample)
        for (mood in KineticMood.entries) {
            val t = original.withMood(mood)
            assertSame(t.words, original.words)
            assertSame(t, t.withMood(mood))
            assertEquals(t.words.indices.toList(), t.cards.flatMap { card -> card.rows.flatMap { it.from..it.to } })
            for ((i, w) in t.words.withIndex()) {
                val card = t.cards[t.cardIndex(i)]
                assertEquals(t.words[card.from].line, w.line)
                assertTrue(i in card.from..card.to)
                if (card.hero >= 0) assertTrue(!isFiller(t.words[card.hero].text))
                val lead = t.motion[i].leadMs
                assertTrue(lead in 0L..120L)
                if (i > 0) assertTrue(lead <= (w.startMs - t.words[i - 1].startMs) / 2)
                assertEquals(i, t.leadIndex(w.startMs - lead))
                assertEquals(i - 1, t.leadIndex(w.startMs - lead - 1))
            }
            if (mood == KineticMood.ROMANTIC || mood == KineticMood.SUFI) {
                assertTrue(t.cards.all { it.layout == KLayout.STACK })
            }
        }
    }

    @Test fun preservesWordOrderAndSeparatesLongPausesWithinALine() {
        val words = listOf(LyricWord(0, 1200, "the"), LyricWord(1300, 1500, "blue"), LyricWord(2500, 2800, "sky"))
        val t = buildTimeline(listOf(LyricLine(0, "the blue sky", 2800, words)))
        assertEquals(listOf(0..1, 2..2), t.cards.map { it.from..it.to })
        assertEquals(-1, t.cards[0].hero)
        var prev = -1
        for (ms in -300L..5000L step 10) {
            val index = t.leadIndex(ms)
            assertTrue(index >= prev)
            assertTrue(t.wordHit(ms) in 0f..1f)
            assertTrue(t.camera(ms).x in -1.05f..1.05f)
            prev = index
        }
        assertEquals(t.words.lastIndex, prev)
    }
}
