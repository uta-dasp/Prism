// TV adaptation of Dot-Play KineticLyrics.tsx and songMood.ts, revision 0c73d0cf.
// Copyright (c) 2026 Ansh Bhatt. MIT license, see assets/licenses/dot-play.txt.
package com.prism.music.ui.tv.kinetic

import androidx.annotation.FontRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import com.prism.music.ui.tv.lyricsGround
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.Text
import com.prism.music.R
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.PerformancePart
import com.prism.music.data.prefs.TvKineticPrefs
import com.prism.music.ui.tv.LyricsSpectrum
import com.prism.music.ui.tv.TvGlowLayer
import com.prism.music.ui.tv.TvLyricsLighting
import com.prism.music.playback.VisualizerTap
import com.prism.music.ui.theme.LanguageFonts
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.tv.HoldsAmbient
import com.prism.music.ui.tv.TAG_LYRICS
import com.prism.music.ui.tv.TvLyricsCounts
import com.prism.music.ui.tv.TvNow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.min

data class KineticSession(
    val songId: String,
    val prefs: TvKineticPrefs,
    val mood: KineticMood,
    val timeline: KTimeline?,
    val save: (TvKineticPrefs) -> Unit,
) {
    val chosen = KineticStyle.entries.firstOrNull { it.name == prefs.style } ?: KineticStyle.AUTO
    val style = when {
        timeline?.lineOnly == true -> KineticStyle.DUST
        chosen == KineticStyle.AUTO -> mood.autoStyle()
        else -> chosen
    }
    val ready get() = prefs.enabled && !timeline?.words.isNullOrEmpty()
}

/** Only the dedicated TV lyrics page creates this session. No repository or timeline work while off. */
@Composable
fun rememberKineticSession(
    song: Song,
    lines: List<LyricLine>,
    roman: List<LyricLine?>?,
    romanInstead: Boolean,
): KineticSession {
    val c = LocalContainer.current
    val prefs = LocalAppSettings.current.tv.kinetic
    val override = KineticMood.entries.firstOrNull { it.name == prefs.moods[song.id] }
    val synced = remember(lines) { lines.any { it.timeMs >= 0 && !it.isGap && it.text.isNotBlank() } }
    val prepared = if (prefs.enabled && synced) key(song.id, lines, if (romanInstead) roman else null, romanInstead) {
        // A new song must never inherit the old produceState value, even during a fast skip.
        val data by produceState<Pair<KTimeline, KineticMood>?>(null, override) {
            value = withContext(Dispatchers.Default) {
                val display = if (romanInstead && roman != null) lines.mapIndexed { i, line -> roman.getOrNull(i) ?: line } else lines
                val source = buildTimeline(display)
                val mood = override ?: run {
                    val genre = runCatching { c.meta.cachedGenres(listOf(song))[song.id] }.getOrNull()
                    detectMood(source.words, genre)
                }
                source.withMood(mood) to mood
            }
        }
        data
    } else null
    return remember(song.id, prefs, prepared) {
        KineticSession(song.id, prefs, prepared?.second ?: override ?: KineticMood.POP, prepared?.first, c.settings::setTvKinetic)
    }
}

private fun accentFor(art: Color?, mood: KineticMood): Int {
    if (art == null) return 0xffebebeb.toInt()
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(art.toArgb(), hsl)
    if (hsl[1] < 0.15f) return when (mood) {
        KineticMood.HIPHOP -> 0xffffcf3f
        KineticMood.ROMANTIC -> 0xffff8fa3
        KineticMood.ROCK -> 0xffff4d5a
        KineticMood.POP -> 0xffff5ccd
        KineticMood.ELECTRONIC -> 0xff3cf2ff
        KineticMood.INDIE -> 0xffb5d99c
        KineticMood.DESI -> 0xffffb347
        KineticMood.SUFI -> 0xffffd7a0
    }.toInt()
    hsl[1] = min(0.85f, hsl[1] * 1.2f)
    for (light in 55..85 step 2) {
        hsl[2] = light / 100f
        val color = ColorUtils.HSLToColor(hsl)
        if (ColorUtils.calculateContrast(color, 0xff242428.toInt()) >= 4.5) return color
    }
    return ColorUtils.HSLToColor(hsl)
}

private fun face(mood: KineticMood, style: KineticStyle) = when {
    style == KineticStyle.FADE -> R.font.kinetic_cormorantgaramond
    else -> when (mood) {
        KineticMood.HIPHOP -> R.font.kinetic_anton
        KineticMood.ROMANTIC -> R.font.kinetic_cormorantgaramond
        KineticMood.ROCK -> R.font.kinetic_archivoblack
        KineticMood.ELECTRONIC -> R.font.kinetic_unbounded
        KineticMood.INDIE -> R.font.kinetic_courierprime
        KineticMood.DESI -> R.font.kinetic_rozhaone
        KineticMood.SUFI -> R.font.kinetic_tirodevanagarihindi
        KineticMood.POP -> R.font.outfit
    }
}

private class BeatReader(private val spectrum: LyricsSpectrum) {
    private val pulse = KineticBeat()
    fun read(ms: Long, offset: Int, hipHop: Boolean, fallback: Float): Float =
        pulse.sample(ms, spectrum.read(ms), offset, hipHop, fallback)
}

@Composable
private fun rememberBeat(active: Boolean, timeline: KTimeline, shared: LyricsSpectrum?): BeatReader? {
    if (!active) return null
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    if (!state.isAtLeast(Lifecycle.State.STARTED)) return null
    if (shared == null) DisposableEffect(Unit) {
        VisualizerTap.listen()
        onDispose { VisualizerTap.stop() }
    }
    return remember(timeline, shared) { BeatReader(shared ?: LyricsSpectrum()) }
}

/** The clock is read in draw and layer callbacks. Changes to ordinary progress never lay out the scene. */
@Composable
fun KineticStage(
    session: KineticSession, now: TvNow, clock: State<Long>, accent: Color?, lines: List<LyricLine>, current: Int,
    roman: List<LyricLine?>?, romanInstead: Boolean, translations: List<String?>?,
    lighting: TvLyricsLighting? = null,
) {
    val timeline = session.timeline ?: return
    // This is a full-screen performance. Resume the usual idle timer on exit.
    HoldsAmbient()
    val prefs = session.prefs
    val settings = LocalAppSettings.current
    val style = session.style
    val mood = session.mood
    val still = settings.reduceMotion || prefs.reduceMotion
    val amount = if (still) 0f else mood.amount(prefs.lively)
    val color = remember(accent, mood) { accentFor(accent, mood) }
    val beat = rememberBeat(now.playing && !still && prefs.beatSync && !settings.performancePauses(PerformancePart.VISUALIZER), timeline, lighting?.audio)
    val resources = LocalContext.current.resources
    val languageFonts = LanguageFonts.current
    val fonts = remember(resources, style, mood, languageFonts) {
        fun font(@FontRes id: Int) = LanguageFonts.withFallback(resources, id) ?: resources.getFont(id)
        val base = font(face(mood, style))
        val script = if (style == KineticStyle.FADE || style == KineticStyle.CASCADE) font(R.font.kinetic_pinyonscript) else base
        val hero = if (mood == KineticMood.HIPHOP && style == KineticStyle.EDIT) font(R.font.kinetic_pirataone) else null
        Triple(base, script, hero)
    }
    val special = style == KineticStyle.DUST || style == KineticStyle.LENS
    val lead = when (style) {
        KineticStyle.LENS -> 70L
        KineticStyle.DUST -> 60L
        KineticStyle.TYPEWRITER -> 30L
        else -> 0L
    }
    val line = lines.getOrNull(current)
    val secondary = remember(lines, current, roman, romanInstead, translations) {
        listOfNotNull(
            line?.backgroundLine?.text,
            lines.getOrNull(current - 1)?.takeIf { line != null && it.alignEnd != line.alignEnd && it.endMs > line.timeMs }?.text,
            if (!romanInstead) roman?.getOrNull(current)?.text else null,
            translations?.getOrNull(current),
        ).filter { it.isNotBlank() }.distinct().joinToString("\n")
    }
    val text = if (romanInstead) roman?.getOrNull(current)?.text ?: line?.text else line?.text
    val subtitle = remember(lines, roman, translations) {
        lines.any { it.background.isNotEmpty() || it.alignEnd } || roman != null || translations != null
    }
    val top = if (subtitle) 36.dp else 32.dp
    val bottom = if (subtitle) 108.dp else 32.dp
    DisposableEffect(style) {
        TvLyricsCounts.kinetic = style.name
        onDispose { TvLyricsCounts.kinetic = null }
    }
    Box(
        Modifier.fillMaxSize()
            .then(if (lyricsGround(prefs.lyricsBackground) == null) Modifier.background(Color(0xff07070d).copy(alpha = 0.76f)) else Modifier)
            .testTag("$TAG_LYRICS/kinetic/${style.name}")
            .semantics { contentDescription = text.orEmpty() },
    ) {
        TvGlowLayer(lighting)
        if (timeline.words.first().startMs >= 2000L) Column(
            Modifier.align(Alignment.Center).fillMaxWidth(.82f).graphicsLayer {
                val p = timeline.introProgress(clock.value)
                alpha = if (p < 0f) 0f else min(1f, (1f - p) * 4f)
                if (!still) { scaleX = 0.96f + 0.04f * p; scaleY = scaleX }
            },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(now.title, color = Color.White, fontSize = 48.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(now.artist, color = Color(color), fontSize = 24.sp, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 32.dp).padding(top = top, bottom = bottom)) {
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val effects = remember(timeline, style, width, height, fonts, languageFonts) { if (special) KineticEffects() else null }
            val typography = remember(timeline, style, width, height, fonts, languageFonts) {
                val serif = if (style == KineticStyle.FADE) LanguageFonts.serif() else null
                if (!special) KineticTypography(fonts.second, fonts.third, serif) else null
            }
            Canvas(Modifier.fillMaxSize().graphicsLayer {
                // Avoid a full-screen offscreen buffer during instrumental breaks.
                compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                val ms = clock.value
                val i = timeline.active(ms)
                // Ease the outgoing words down in long instrumental passages. Hold a dim
                // phrase until the next onset, including the final 400 ms of the break.
                val next = timeline.words.getOrNull(i + 1)
                val last = timeline.words.getOrNull(i)
                alpha = if (!special && last != null && (next == null || next.startMs - last.endMs >= 3000L))
                    (1f - (ms - last.endMs - 600L) / 850f).coerceIn(0.36f, 1f) else 1f
            }) {
                val ms = clock.value
                val t = ms + lead
                val index = if (lead > 0) timeline.active(t) else timeline.leadIndex(t)
                if (index !in timeline.words.indices) return@Canvas
                val hit = if (still) 0f else timeline.wordHit(ms)
                val pulse = beat?.read(ms, prefs.beatOffsetMs, mood == KineticMood.HIPHOP, hit) ?: hit
                val native = drawContext.canvas.nativeCanvas
                effects?.draw(native, width, height, timeline, index, t, style == KineticStyle.LENS, color, amount, pulse, fonts.first, mood)
                typography?.draw(native, width, height, timeline, index, t, style, mood, color, amount, pulse, fonts.first)
            }
        }
        if (secondary.isNotBlank()) Text(
            secondary, Modifier.align(Alignment.BottomCenter).padding(horizontal = 48.dp, vertical = 28.dp),
            color = Color.White.copy(alpha = .86f), textAlign = TextAlign.Center, fontSize = 18.sp,
            maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
    }
}
