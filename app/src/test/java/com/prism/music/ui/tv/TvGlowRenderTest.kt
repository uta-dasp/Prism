package com.prism.music.ui.tv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.prism.music.data.prefs.TvKineticPrefs
import com.prism.music.playback.Spectrum
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class TvGlowRenderTest {
    @Test fun edgeMasksLightBothSidesAndKeepTheLyricCenterClear() {
        val bitmap = Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap).apply { scale(.5f, .5f) }
        val edges = TvGlowEdges(1920f, 1080f)
        val bands = FloatArray(Spectrum.BANDS) { .4f }
        edges.setPalette(0xff29caff.toInt(), Color.WHITE)
        for (immersive in listOf(false, true)) {
            var last = 0
            for (level in listOf(0f, .4f, 1f)) {
                bitmap.eraseColor(Color.TRANSPARENT)
                edges.draw(canvas, .8f, level, bands, immersive)
                val alpha = Color.alpha(bitmap.getPixel(1, 270))
                assertTrue(alpha > last)
                last = alpha
                assertTrue(Color.alpha(bitmap.getPixel(958, 270)) > 0)
                for (x in 330..630 step 30) for (y in 120..420 step 30) {
                    assertEquals(0, bitmap.getPixel(x, y))
                }
            }
        }
    }

    @Test fun tvWashBreaksUpFlatBandsAndFadesToPureBlackWithoutShimmer() {
        val frame = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val edges = TvGlowEdges(1920f, 1080f)
        edges.setPalette(0xff43d2ff.toInt(), Color.WHITE)
        val bands = FloatArray(Spectrum.BANDS)
        val black = requireNotNull(lyricsGround(1)).toArgb()
        assertEquals(Color.BLACK, black)
        fun draw() {
            frame.eraseColor(black)
            edges.draw(Canvas(frame), .8f, .7f, bands, false)
        }
        draw()
        // Sample deep in each wash, away from the moving bloom. The old 1D ramps
        // painted whole rows and columns in exactly one shade at these coordinates.
        val pixels = IntArray(96)
        frame.getPixels(pixels, 0, 1, 448, 217, 1, pixels.size)
        assertTrue(pixels.distinct().size >= 3)
        frame.getPixels(pixels, 0, pixels.size, 860, 115, pixels.size, 1)
        assertTrue(pixels.distinct().size >= 2)
        for (x in 600..1320 step 24) for (y in 200..880 step 20) {
            assertEquals(black, frame.getPixel(x, y))
        }
        val first = frame.copy(Bitmap.Config.ARGB_8888, false)
        draw()
        assertTrue(frame.sameAs(first))
        assertNull(lyricsGround(0))
        assertNull(lyricsGround(null))
        assertEquals(3, (1..3).map { lyricsGround(it) }.distinct().size)
    }

    @Test fun oldPrefsStayOptInAndTheTwoOutputsAreIndependent() {
        val before = Json.decodeFromString<TvKineticPrefs>("""{"enabled":true,"style":"EDIT","beatSync":true}""")
        assertEquals(0, before.edgeGlow)
        assertEquals(0, before.lyricsBackground)
        assertFalse(before.syncLights)
        for (mode in 0..2) for (sync in listOf(false, true)) {
            val state = before.copy(edgeGlow = mode, syncLights = sync, glowColor = 2, lyricsBackground = 1)
            assertEquals(state, Json.decodeFromString<TvKineticPrefs>(Json.encodeToString(TvKineticPrefs.serializer(), state)))
        }
    }

    @Test fun paletteKeepsDarkArtVisibleAndAlternativesDistinct() {
        val low = glowColor(0xff280401.toInt(), 0)
        assertTrue(Color.red(low) > 200)
        assertTrue(Color.blue(glowColor(low, 1)) > Color.blue(low))
        assertTrue(Color.red(glowColor(null, 2)) > Color.red(glowColor(null, 1)))
        assertEquals(255, Color.alpha(glowColor(null, 0)))
    }

    @Test fun lightFollowsListeningRoomAttackAndRelease() {
        val attack = glowEnvelope(0f, 2f)
        assertEquals(.82f, attack, .0001f)
        assertEquals(.5084f, glowEnvelope(attack, 0f), .0001f)
        assertEquals(.5084f, glowEnvelope(attack, Float.NaN), .0001f)
        assertEquals(0f, glowEnvelope(0f, -1f), .0001f)
    }
}
