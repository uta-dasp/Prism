package com.prism.music

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import com.prism.music.ui.tv.kinetic.KTimeline
import com.prism.music.ui.tv.kinetic.KineticEffects
import com.prism.music.ui.tv.kinetic.buildTimeline
import com.prism.music.ui.tv.kinetic.lyricIcon
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class KineticEffectsTest {
    private val lines = listOf("I love stars", "Hold the sky", "Counting tiny drops", "Hear them sing").mapIndexed { i, lyric ->
        val t = i * 3000L
        val cues = lyric.split(" ").mapIndexed { j, w -> LyricWord(t + j * 1000, t + (j + 1) * 1000, w) }
        LyricLine(t, lyric, t + 3000, cues)
    }
    private val words = buildTimeline(lines)
    private val plain = buildTimeline(lines.map { it.copy(words = emptyList()) })
    private val effects = KineticEffects()

    private fun frame(
        track: KTimeline, t: Long, lens: Boolean, amount: Float = 0.8f, beat: Float = 0f, width: Int = 640,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width, 360, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val depth = canvas.saveCount
        effects.draw(canvas, width, 360, track, track.active(t), t, lens, Color.CYAN, amount, beat, Typeface.DEFAULT_BOLD)
        assertTrue("unbalanced canvas stack", depth == canvas.saveCount)
        return bmp
    }

    @Test fun seekingBackRestoresTheSameMeshAndParticlesAfterReusingTheCache() {
        for (lens in listOf(true, false)) {
            val first = frame(words, 2220, lens)
            assertFalse("empty scene", first.sameAs(frame(words, -1, lens)))
            frame(words, 5320, lens)
            frame(words, 8100, lens)
            frame(words, 9740, lens, beat = 1f)
            assertTrue("seek did not restore the same frame for lens=$lens", first.sameAs(frame(words, 2220, lens)))
            frame(words, 2740, lens, width = 320)
            assertTrue("resize did not invalidate the scene", first.sameAs(frame(words, 2220, lens)))
        }
    }

    @Test fun lineTimingUsesDustAndReducedMotionSuppressesDriftAndBeats() {
        assertTrue(plain.lineOnly)
        val dust = frame(plain, 760, false)
        assertTrue(dust.sameAs(frame(plain, 760, true)))
        assertFalse(dust.sameAs(frame(plain, 760, false, beat = 1f)))
        val calm = frame(plain, 760, false, amount = 0f)
        assertTrue(calm.sameAs(frame(plain, 1570, false, amount = 0f, beat = 1f)))
        assertFalse(calm.sameAs(frame(plain, -1, false, amount = 0f)))
    }

    @Test fun lensSymbolsUseWholeWordsAndHandlePunctuationAndIndicMarks() {
        val subjects = "wait time heart fire rain night sun star music phone car money home eyes fly magic energy king diamond flower city drink gift photo smile dead ghost rocket key lock letter text world ocean snow wind umbrella coffee bed walk mic headphones sky mountain forest bird baby hand mind forever"
        for (word in subjects.split(" ")) assertNotNull(word, lyricIcon(word))
        assertSame(lyricIcon("love"), lyricIcon("दिल"))
        assertSame(lyricIcon("heart"), lyricIcon("HEART’S!"))
        assertSame(lyricIcon("dream"), lyricIcon("Dreams"))
        assertNull(lyricIcon("heartland"))
    }
}
