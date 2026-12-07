package com.prism.music.ui.tv

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import com.prism.music.ui.player.drawStillMesh
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import com.prism.music.data.prefs.LightStyle
import com.prism.music.data.prefs.SurfaceTint
import com.prism.music.ui.components.rememberArtPalette
import com.prism.music.ui.player.rememberArtworkMesh
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTokens
import kotlin.math.roundToInt

/*
 * Quiet surfaces let the covers carry the color. Browsing uses a single cover-tinted gradient and the player
 * keeps the still cover mesh. The Spectrum or White light ring marks remote focus.
 */

/** Soft corners, as the phone's ([PrismTokens.Radius]). */
object TvShapes {
    val card = RoundedCornerShape(10.dp)
    val panel = RoundedCornerShape(16.dp)
    val art = RoundedCornerShape(12.dp)
    /** A side panel's (the queue, a menu): soft on its leading edge, against the screen's edge on the other. */
    val panelStart = RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp)
}

/** The focus mark's width on cards and on buttons. */
val TV_RING = 3.dp
val TV_RING_THIN = 2.dp

/** The split light round what has focus (the phone's play ring, round any shape). */
@Composable
fun tvRing(): Brush = PrismTokens.spectrumRing()

/** The split light along a line (progress, the playing title, the current place's mark). */
@Composable
fun tvLight(): Brush = PrismTokens.spectrum(dark = true)

/** A focused card's or button's border: the split light round it. */
@Composable
fun tvFocusBorder(shape: Shape, width: androidx.compose.ui.unit.Dp = TV_RING): Border = Border(BorderStroke(width, tvRing()), shape = shape)

/** Fill for controls at rest. */
val TvGlassFill = Color(0xFF253347)
/** Fill for dialogs and choice panels. */
val TvPanelFill = Color(0xFF141D29)
/**
 * Side panels lying over a page's own words (the player's queue and ⋯): nearly solid, or the title and "Up next" under
 * them read through their rows (Reddit, 1.8.1: "Up next" over the list).
 */
val TvPanelOverPage = Color(0xFF141D29)

/** A panel with a subtle outline so its edge reads against cover art. */
fun Modifier.tvGlass(shape: Shape, fill: Color = TvGlassFill): Modifier = this
    .background(fill, shape)
    .border(1.dp, Color.White.copy(alpha = 0.12f), shape)

/**
 * The current place's mark (the side navigation, Settings' groups): a short bar at its leading edge with the split
 * light running down it, as the phone's tab mark (White light: white). [light] is kept for callers; the bar reads the
 * light itself, top to bottom (a bar this thin across a left-to-right light would show only its red end).
 */
@Suppress("UNUSED_PARAMETER")
fun Modifier.tvCurrentMark(on: Boolean, light: Brush? = null): Modifier = if (!on) this else drawWithContent {
    drawContent()
    val h = size.height * 0.5f
    val top = (size.height - h) / 2
    val run = Brush.verticalGradient(*PrismTokens.spectrumColors(dark = true).toTypedArray(), startY = top, endY = top + h)
    drawRoundRect(run, topLeft = Offset(4.dp.toPx(), top), size = Size(4.dp.toPx(), h), cornerRadius = CornerRadius(2.dp.toPx()))
}

/**
 * The background of Home, Search, Library and Settings takes its color from the current or most recent cover.
 */
@Composable
fun TvAura(modifier: Modifier = Modifier) {
    val c = LocalContainer.current
    val current by c.player.currentSong.collectAsState()
    val recent by c.library.recent.collectAsState()
    TvAuraFrom(current?.thumbnail ?: recent.firstOrNull()?.thumbnail, modifier)
}

/** [TvAura] from the cover at [url] (the design pages draw it without the app around them). */
@Composable
fun TvAuraFrom(url: String?, modifier: Modifier = Modifier) {
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    val settings = LocalAppSettings.current
    val canvas = modifier.fillMaxSize()
    if (!settings.frostedPages || settings.pureBlack) {
        Box(canvas.background(scheme.background))
        return
    }

    val palette = rememberArtPalette(if (settings.surfaceTint == SurfaceTint.AUTO) url else null)
    val tint = when (settings.surfaceTint) {
        SurfaceTint.AUTO -> palette?.dominant ?: scheme.surfaceVariant
        SurfaceTint.NEUTRAL -> Color.Gray
        SurfaceTint.ACCENT -> scheme.primary
        SurfaceTint.CUSTOM -> Color(settings.surfaceColor)
    }
    val color = if (settings.lightStyle == LightStyle.WHITE || settings.surfaceTint == SurfaceTint.NEUTRAL) {
        val gray = tint.luminance()
        Color(gray, gray, gray)
    } else tint
    val strength = when (settings.surfaceTint) {
        SurfaceTint.ACCENT, SurfaceTint.CUSTOM -> settings.surfaceTintStrength.coerceIn(0f, 3f) * 0.07f
        else -> 0.16f
    }
    val top = lerp(scheme.background, color, strength)
    val brush = remember(top, scheme.background) {
        Brush.verticalGradient(listOf(top, scheme.background))
    }
    Box(canvas.background(brush))
}

/**
 * A backdrop that doesn't move: drawn into a layer of its own, whose pixels the TV keeps and puts back each frame (a
 * focus move redraws what moved, not the frost and its grain under it).
 */
fun Modifier.tvStill(): Modifier = graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }

/**
 * The album, playlist or artist cover supplies the page tint.
 */
@Composable
fun TvPictureBackdrop(url: String?, modifier: Modifier = Modifier) {
    TvAuraFrom(url, modifier)
}

/**
 * The player's (and lyrics') backdrop: the phone's cover-made mesh, still, without a live blur; until the mesh is made
 * (a moment after a new cover), the cover's frost, so the player is never flat black.
 */
@Composable
fun TvMeshBackdrop(url: String?, modifier: Modifier = Modifier) {
    val mesh = rememberArtworkMesh(url)
    // Settings → Look → Background (1.8.1): darker, as the listener likes it behind the lyrics.
    val shade = com.prism.music.data.prefs.TvPrefs.coverShade(LocalAppSettings.current.tv.backdropDim)
    if (mesh == null) androidx.compose.foundation.layout.Box(modifier.fillMaxSize()) {
        TvAuraFrom(url)
        // A moment, till the mesh is made.
        if (shade > 0f) androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = shade)))
    }
    // Made once into a picture, as the frost is (drawn live it cost the TV's GPU most of each frame); the shade is made
    // into it too, so it costs nothing as the lyrics move.
    else TvBaked(mesh to shade, modifier) {
        drawStillMesh(mesh)
        if (shade > 0f) drawRect(Color.Black.copy(alpha = shade))
    }
}

/** Bakes the smooth cover mesh at half resolution off the main thread, once per [key] or size change. */
@Composable
fun TvBaked(key: Any, modifier: Modifier = Modifier, draw: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit) {
    var size by remember { androidx.compose.runtime.mutableStateOf(IntSize.Zero) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val latest by androidx.compose.runtime.rememberUpdatedState(draw)
    val picture by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, key, size, density) {
        if (size.width <= 0 || size.height <= 0) return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val textureSize = IntSize((size.width + 1) / 2, (size.height + 1) / 2)
            runCatching { com.prism.music.ui.components.bakeFrost(textureSize, density, latest) }.getOrNull()
        } ?: value
    }
    Canvas(modifier.fillMaxSize().onSizeChanged { size = it }) {
        val texture = picture
        if (texture == null) drawRect(com.prism.music.ui.player.PlayerFallbackBackdrop)
        else drawImage(texture, dstSize = IntSize(this.size.width.roundToInt(), this.size.height.roundToInt()))
    }
}

/**
 * Settings → Colors (TV): the split light (Spectrum, as Prism comes) or White light (a white ring and white lines:
 * monochrome highlights). The phone's own setting ([com.prism.music.data.prefs.AppSettings.lightStyle]), so the phone
 * and the TV agree. Each choice shows a focused card and a progress line in its light; OK picks it.
 */
@Composable
fun androidx.compose.foundation.layout.BoxScope.TvLightChoice(
    current: com.prism.music.data.prefs.LightStyle,
    onPick: (com.prism.music.data.prefs.LightStyle) -> Unit,
) {
    val scheme = androidx.tv.material3.MaterialTheme.colorScheme
    androidx.compose.foundation.layout.Box(Modifier.matchParentSize().background(Brush.horizontalGradient(listOf(Color.Transparent, scheme.background.copy(alpha = 0.85f)))))
    androidx.compose.foundation.layout.Column(
        Modifier.align(androidx.compose.ui.Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(0.5f).tvGlass(TvShapes.panelStart, TvPanelFill)
            .padding(horizontal = 32.dp, vertical = 27.dp).testTag(TAG_LIGHT),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(20.dp, androidx.compose.ui.Alignment.CenterVertically),
    ) {
        androidx.tv.material3.Text(com.prism.music.tr(com.prism.music.R.string.colors), style = androidx.tv.material3.MaterialTheme.typography.headlineSmall, color = scheme.onSurface)
        androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(24.dp)) {
            for (style in com.prism.music.data.prefs.LightStyle.entries) {
                val white = style == com.prism.music.data.prefs.LightStyle.WHITE
                androidx.tv.material3.Surface(
                    onClick = { onPick(style) },
                    modifier = Modifier.weight(1f).tvItem("$TAG_LIGHT/${style.name.lowercase()}", entry = style == current),
                    shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(TvShapes.card),
                    colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(containerColor = TvGlassFill, focusedContainerColor = scheme.onSurface.copy(alpha = 0.16f)),
                    border = androidx.tv.material3.ClickableSurfaceDefaults.border(focusedBorder = tvFocusBorder(TvShapes.card, TV_RING_THIN)),
                    scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
                ) {
                    androidx.compose.foundation.layout.Column(Modifier.padding(18.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp)) {
                        TvLightExample(white)
                        androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            androidx.tv.material3.Text(style.label, style = androidx.tv.material3.MaterialTheme.typography.titleMedium, color = scheme.onSurface, modifier = Modifier.weight(1f))
                            if (style == current) androidx.tv.material3.Icon(com.prism.music.ui.theme.PrismIcons.Check, null, Modifier.size(22.dp), tint = scheme.onSurface)
                        }
                    }
                }
            }
        }
    }
}

/** A focused card and a progress line in the split light ([white] false) or White light, whichever is in use now. */
@Composable
private fun TvLightExample(white: Boolean) {
    val ring = Brush.sweepGradient(PrismTokens.ringOf(white, PrismTokens.whiteAccent, PrismTokens.light))
    val line = Brush.horizontalGradient(*PrismTokens.runOf(white, PrismTokens.whiteAccent, PrismTokens.light, dark = true).toTypedArray())
    androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
        androidx.compose.foundation.layout.Box(
            Modifier.size(96.dp).border(TV_RING, ring, TvShapes.card).padding(6.dp)
                .background(Brush.linearGradient(listOf(Color(0xFF36B8FF), Color(0xFF3DDC97))), TvShapes.card),
        )
        androidx.compose.foundation.layout.Box(Modifier.width(150.dp).height(6.dp).background(Color.White.copy(alpha = 0.18f), androidx.compose.foundation.shape.CircleShape)) {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(0.55f).height(6.dp).background(line, androidx.compose.foundation.shape.CircleShape))
        }
    }
}

/** Test tags: Settings → Colors' choices ("tv_light/spectrum", "tv_light/white"). */
const val TAG_LIGHT = "tv_light"
