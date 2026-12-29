package com.prism.music.ui.tv

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.prism.music.data.prefs.PerformancePart
import com.prism.music.playback.Spectrum
import com.prism.music.playback.VisualizerTap
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.tv.kinetic.KineticSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One speaker-aligned FFT per lyric clock value, shared with Kinetic's existing beat reader. */
internal class LyricsSpectrum {
    private val spectrum = Spectrum()
    private var last = Long.MIN_VALUE
    val bands get() = spectrum.bands
    var pulse = 0f
        private set

    fun read(ms: Long): Float {
        if (ms != last) {
            val elapsed = ms - last
            val continuous = elapsed in 1L..350L
            spectrum.update(if (continuous) elapsed.toFloat() else 1000f)
            pulse = glowEnvelope(if (continuous) pulse else 0f, spectrum.level)
            last = ms
        }
        return spectrum.level
    }
}

// Same fast attack and softer release as Listening Room. Both outputs use this exact value.
internal fun glowEnvelope(previous: Float, energy: Float): Float {
    val level = if (energy.isFinite()) energy.coerceIn(0f, 1f) else 0f
    return previous + (level - previous) * (if (level > previous) .82f else .38f)
}

internal fun glowColor(art: Int?, palette: Int): Int {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(art ?: 0xff48ede6.toInt(), hsv)
    // Give dark artwork enough light to reach the strip. A gray cover gets a cool white.
    if (hsv[1] < .10f) { hsv[0] = 203f; hsv[1] = .28f }
    hsv[2] = hsv[2].coerceAtLeast(.9f)
    val accent = android.graphics.Color.HSVToColor(hsv)
    return when (palette) {
        1 -> ColorUtils.blendARGB(0xff24cfef.toInt(), accent, .26f)
        2 -> ColorUtils.blendARGB(0xffff7430.toInt(), accent, .20f)
        else -> accent
    }
}

/** The drawing layer is independent of word placement, font choice and lyric timing. */
class TvLyricsLighting internal constructor(
    internal val mode: Int,
    internal val rgb: Int,
    internal val clock: State<Long>,
    internal val audio: LyricsSpectrum?,
    internal val animate: Boolean,
    internal val led: TvLyricsLed?,
)

@Composable
internal fun rememberLyricsLighting(
    session: KineticSession?, playing: Boolean, accent: Color?, clock: State<Long>,
    status: MutableState<TvLedState>,
): TvLyricsLighting? {
    val prefs = session?.prefs ?: return null
    val mode = prefs.edgeGlow.coerceIn(0, 2)
    if (mode == 0 && !prefs.syncLights) return null
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    val settings = LocalAppSettings.current
    val active = state.isAtLeast(Lifecycle.State.RESUMED) && playing &&
        !settings.performancePauses(PerformancePart.VISUALIZER)
    val animate = active && mode != 0 && !settings.reduceMotion && !prefs.reduceMotion
    val send = active && prefs.syncLights
    val led = if (send) remember(context) { TvLyricsLed(context) { status.value = it } } else null
    if (led != null) DisposableEffect(led) {
        led.start()
        onDispose { led.stop() }
    }
    val audio = if (animate || send) {
        DisposableEffect(Unit) {
            VisualizerTap.listen()
            onDispose { VisualizerTap.stop() }
        }
        remember(session.songId) { LyricsSpectrum() }
    } else null
    val rgb = remember(accent, prefs.glowColor) { glowColor(accent?.toArgb(), prefs.glowColor) }
    return remember(mode, rgb, clock, audio, animate, led) {
        TvLyricsLighting(mode, rgb, clock, audio, animate, led)
    }
}

@Composable
internal fun TvGlowLayer(lighting: TvLyricsLighting?) {
    val light = lighting ?: return
    if (light.mode == 0 && light.led == null) return
    // The first instance prepares the shared gradient textures. Keep that work off the remote's UI thread.
    val mesh = if (light.mode != 0) produceState<TvGlowEdges?>(null) {
        value = withContext(Dispatchers.Default) { TvGlowEdges(1920f, 1080f) }
    }.value else null
    val quiet = remember { FloatArray(Spectrum.BANDS) }
    val edges = remember(mesh, light.rgb) {
        mesh?.apply { setPalette(light.rgb, ColorUtils.blendARGB(light.rgb, 0xfff5f2eb.toInt(), .72f)) }
    }
    // Read time only in this draw node. No second clock, full-screen alpha layer or bitmap blur.
    Canvas(Modifier.fillMaxSize().graphicsLayer().testTag("$TAG_LYRICS/glow-layer")) {
        val ms = if (light.audio != null) light.clock.value else 0L
        val audio = light.audio
        if (audio != null) {
            audio.read(ms)
            light.led?.frame(light.rgb, audio.pulse)
        }
        if (edges == null) return@Canvas
        val moving = audio?.takeIf { light.animate }
        val canvas = drawContext.canvas.nativeCanvas
        val saved = canvas.save()
        canvas.scale(size.width / 1920f, size.height / 1080f)
        edges.draw(canvas, if (moving != null) ms * .001f else 0f, moving?.pulse ?: .10f,
            moving?.bands ?: quiet, light.mode == 2 && moving != null)
        canvas.restoreToCount(saved)
    }
}
