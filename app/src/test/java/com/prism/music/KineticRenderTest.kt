package com.prism.music

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import com.prism.music.ui.tv.kinetic.KTimeline
import com.prism.music.ui.tv.kinetic.KineticEffects
import com.prism.music.ui.tv.kinetic.KineticMood
import com.prism.music.ui.tv.kinetic.KineticStyle
import com.prism.music.ui.tv.kinetic.KineticTypography
import com.prism.music.ui.tv.kinetic.amount
import com.prism.music.ui.tv.kinetic.buildTimeline
import com.prism.music.ui.tv.kinetic.clusterEnds
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Native Canvas previews at fixed playhead positions, independent of a music account or network. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class KineticRenderTest {
    private val width = 576
    private val height = 324
    private val styles = KineticStyle.entries.filter { it != KineticStyle.AUTO }
    private val samples = listOf(
        "A silver moon",
        "Our paper planets come to life in glowing constellations",
        "सुबह की रोशनी",
    )
    private val accents = intArrayOf(0xff7ef1d3.toInt(), 0xffffb787.toInt(), 0xffc4b2ff.toInt())

    private fun lyrics(text: String, start: Long): LyricLine {
        var at = start
        val tokens = text.split(' ')
        val words = tokens.mapIndexed { i, word ->
            val time = at
            at += if (i == tokens.lastIndex) 1400L else 360L
            LyricWord(time, at, word)
        }
        return LyricLine(start, text, at, words)
    }

    private inner class Scene(val style: KineticStyle, input: KTimeline, val accent: Int) {
        val mood = when (style) {
            KineticStyle.TYPEWRITER -> KineticMood.INDIE
            KineticStyle.FADE -> KineticMood.ROMANTIC
            KineticStyle.EDIT -> KineticMood.HIPHOP
            else -> KineticMood.POP
        }
        val track = input.withMood(mood)
        val effects = KineticEffects()
        val resources = RuntimeEnvironment.getApplication().resources
        val typography = KineticTypography(resources.getFont(R.font.kinetic_pinyonscript), resources.getFont(R.font.kinetic_pirataone))
        val face = resources.getFont(when (style) {
            KineticStyle.TYPEWRITER -> R.font.kinetic_courierprime
            KineticStyle.FADE -> R.font.kinetic_cormorantgaramond
            KineticStyle.EDIT -> R.font.kinetic_anton
            else -> R.font.outfit
        })

        fun frame(ms: Long, still: Boolean = false): Bitmap {
            val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            val amount = if (still) 0f else mood.amount(false)
            val save = canvas.saveCount
            when (style) {
                KineticStyle.LENS, KineticStyle.DUST ->
                    effects.draw(canvas, width, height, track, track.active(ms), ms,
                        style == KineticStyle.LENS, accent, amount, .48f, face, mood)
                else -> {
                    val i = if (style == KineticStyle.TYPEWRITER) track.active(ms) else track.leadIndex(ms)
                    typography.draw(canvas, width, height, track, i, ms, style, mood, accent, amount, .48f, face)
                }
            }
            assertEquals("Unbalanced canvas in $style", save, canvas.saveCount)
            return image
        }
    }

    private fun assertInk(frame: Bitmap, name: String) {
        val pixels = IntArray(width * height)
        frame.getPixels(pixels, 0, width, 0, 0, width, height)
        var bright = 0
        var edge = 0
        pixels.forEachIndexed { index, color ->
            if (Color.alpha(color) > 150) {
                bright++
                if (index % width !in 1 until width - 1 || index / width !in 1 until height - 1) edge++
            }
        }
        assertTrue("$name lacks readable foreground ($bright pixels)", bright > 75)
        assertTrue("$name clips foreground at the viewport ($edge pixels)", edge < 8)
    }

    @Test fun sixStylesAtTheSameWordAndAfterSeeking() {
        val margin = 24
        val gap = 12
        val gutter = 162
        val top = 72
        val sheet = Bitmap.createBitmap(
            gutter + samples.size * (width + gap) - gap + margin,
            top + styles.size * (height + gap) - gap + margin, Bitmap.Config.ARGB_8888,
        )
        val out = Canvas(sheet)
        out.drawColor(0xff090b10.toInt())
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
        val issues = mutableListOf<String>()
        samples.forEachIndexed { col, sample ->
            val left = gutter + col * (width + gap)
            val prev = if (col == 2) "बारिश के बाद" else "Beneath the stars"
            val track = buildTimeline(listOf(lyrics(prev, 0L), lyrics(sample, 2500L)), KineticMood.POP)
            val time = track.words.last().startMs + 740L
            label.color = accents[col]
            label.textSize = 21f
            out.drawText(listOf("Short phrase", "Long line", "Devanagari")[col], left.toFloat(), 46f, label)
            val backdrop = Paint().apply {
                shader = RadialGradient(width * .5f, height * .62f, width * .55f,
                    intArrayOf(0xff254443.toInt(), 0xff493329.toInt(), 0xff302946.toInt())[col],
                    0xff10141e.toInt(), Shader.TileMode.CLAMP)
            }
            styles.forEachIndexed { row, style ->
                val y = top + row * (height + gap)
                if (col == 0) {
                    label.color = Color.WHITE
                    label.textSize = 22f
                    out.drawText(style.name.lowercase().replaceFirstChar { it.uppercase() },
                        margin.toFloat(), y + height * .5f, label)
                }
                val scene = Scene(style, track, accents[col])
                val first = scene.frame(time)
                out.save()
                out.translate(left.toFloat(), y.toFloat())
                out.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backdrop)
                out.drawBitmap(first, 0f, 0f, null)
                out.restore()
                try {
                    assertInk(first, "$style / $sample")
                    val before = scene.frame(1250L)
                    assertFalse("$style did not change on backward seek", first.sameAs(before))
                    assertInk(scene.frame(time, still = true), "$style in reduced motion / $sample")
                } catch (e: AssertionError) {
                    issues.add(e.message.orEmpty())
                }
            }
        }
        // Retain the sheet even when a visual check fails.
        val dir = File("build/kinetic-previews").apply { mkdirs() }
        File(dir, "six-styles.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    @Test fun lineOnlyDustAndComplexTextStayReadable() {
        val line = LyricLine(0, "One long line of words without individual timestamps", 4200L)
        val track = buildTimeline(listOf(line))
        assertTrue(track.lineOnly)
        val scene = Scene(KineticStyle.DUST, track, accents[0])
        assertInk(scene.frame(1720L), "Dust line timing")
        assertInk(scene.frame(1720L, still = true), "Dust line timing in reduced motion")
        for (text in listOf("रोशनी", "আলো", "روشنی", "👨‍👧")) assertArrayEquals(intArrayOf(text.length), clusterEnds(text))
        assertArrayEquals(intArrayOf(2, 3), clusterEnds("e\u0301x"))
    }

    @Test fun seekingDuringAnEntranceRestoresTheSameTypography() {
        val track = buildTimeline(listOf(lyrics("A silver moon", 0L), lyrics("Turn the page", 2500L)))
        for (style in listOf(KineticStyle.EDIT, KineticStyle.FADE, KineticStyle.TYPEWRITER, KineticStyle.CASCADE)) {
            val scene = Scene(style, track, accents.first())
            val entering = scene.frame(2530L)
            scene.frame(3690L)
            scene.frame(230L)
            assertTrue("$style moved when revisiting a paused frame", entering.sameAs(scene.frame(2530L)))
        }
    }
}
