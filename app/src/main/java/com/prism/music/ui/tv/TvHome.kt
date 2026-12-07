package com.prism.music.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.prism.music.R
import com.prism.music.tr
import com.prism.music.ui.components.Artwork
import com.prism.music.ui.theme.PrismIcons

/**
 * A screen's light behind everything (TV, 1.8.0): the cover's color glowing from the top corner into the background.
 * No blur and no motion (TVs before Android 12 can't blur, and slow ones stutter on moving backgrounds).
 */
fun Modifier.tvBackdrop(accent: Color?, base: Color): Modifier = drawBehind {
    drawRect(base)
    if (accent != null) drawRect(
        Brush.radialGradient(
            listOf(accent.copy(alpha = 0.42f), accent.copy(alpha = 0.12f), Color.Transparent),
            center = Offset(size.width * 0.18f, 0f), radius = size.width * 0.75f,
        ),
    )
}

/**
 * Home (TV): what's playing as a large hero at the top, then rows the remote moves through (Quick picks, Speed dial,
 * your mixes, recently played, YouTube's shelves). Focus opens on the hero's "Now playing" (or the first row's first
 * card when nothing plays); each row remembers its column. [now] reads playback state inside the hero item.
 */
@Composable
fun TvHomeScreen(
    greeting: String,
    now: (@Composable () -> TvNow?)?,
    shelves: List<TvShelf>,
    onPlayPause: () -> Unit,
    onOpenPlayer: () -> Unit,
    onOpenLyrics: () -> Unit,
    onItem: (row: Int, index: Int) -> Unit,
    modifier: Modifier = Modifier,
    banner: (@Composable () -> Unit)? = null,
    onSearch: (() -> Unit)? = null,
    /** Where the now-playing hero sits among [shelves] (0: on top, as it comes); -1: hidden (Customize Home). */
    heroAt: Int = 0,
    /** Customize Home, at the end of Home. */
    onCustomize: (() -> Unit)? = null,
) {
    val heroShown = now != null && heroAt >= 0
    val heroIndex = if (heroShown) heroAt.coerceIn(0, shelves.size) else -1
    // Search stands in while Home loads; if it had focus when the song or the rows come (it goes), focus goes to their
    // first item as on opening Home, not to the side navigation.
    val memory = LocalTvFocusMemory.current
    val screen = LocalTvScreen.current
    val nav = LocalTvNavFocus.current
    if ((heroShown || shelves.isNotEmpty()) && memory.lastFocused[screen] == "$TAG_HOME/search") {
        memory.lastFocused.remove(screen)
        memory.opening(screen)
    }
    // Rows run to the screen's edges (their cards grow when focused, and slide in from the edge); everything else keeps
    // the 48 dp margins.
    // Keys that stay with each row (and card) as Home refreshes, so what's on screen isn't redrawn for nothing.
    val rowKeys = remember(shelves) { occurrenceKeys(shelves.map { it.title }) }
    LazyColumn(
        modifier.fillMaxSize().testTag(TAG_HOME),
        contentPadding = PaddingValues(top = 30.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        if (banner != null) item(contentType = "banner") { Box(Modifier.padding(horizontal = 48.dp)) { banner() } }
        // Focus opens on Home's first thing: the hero's "Now playing" when it's on top, else the first row's first card.
        val hero: @Composable () -> Unit = {
            Box(Modifier.padding(horizontal = 48.dp).testTag("$TAG_HOME/hero")) {
                now?.invoke()?.let { playing ->
                    TvNowHero(playing, onPlayPause, onOpenPlayer, onOpenLyrics, entry = heroIndex == 0)
                }
            }
        }
        if (!heroShown) item(contentType = "heading") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 48.dp)) {
                TvBrowseHeading(greeting)
                // Search is the entry action while Home is empty or offline.
                if (shelves.isEmpty() && onSearch != null) {
                    Spacer(Modifier.height(20.dp))
                    TvButton(tr(R.string.search), onSearch, Modifier.tvItem("$TAG_HOME/search", entry = true), icon = PrismIcons.Search)
                }
            }
        }
        if (heroIndex == 0) item(key = HERO_ITEM, contentType = "playing") { hero() }
        shelves.forEachIndexed { r, shelf ->
            item(key = rowKeys[r], contentType = "shelf") {
                Column {
                    TvRowTitle(shelf.title, Modifier.padding(start = 48.dp).testTag("$TAG_HOME/title$r"))
                    LazyRow(
                        Modifier.rememberedFocus().testTag("$TAG_HOME/row$r"),
                        contentPadding = TvRowPadding,
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        itemsIndexed(shelf.items, key = { i, item -> item.id + "#" + i }) { i, item ->
                            val first = heroIndex != 0 && r == 0 && i == 0
                            val toNav = if (i == 0 && nav != null) Modifier.focusProperties { start = nav } else Modifier
                            TvCard(
                                item.art, item.title, item.subtitle, { onItem(r, i) },
                                modifier = toNav.tvItem("$TAG_HOME/row$r/$i", entry = first),
                                round = item.kind == TvItem.Kind.ARTIST,
                                width = if (r == 0) 148.dp else 136.dp,
                            )
                        }
                    }
                }
            }
            if (heroIndex == r + 1) item(key = HERO_ITEM, contentType = "playing") { hero() }
        }
        // The way to Customize Home from Home itself: at its end, after the last row.
        if (onCustomize != null && (heroShown || shelves.isNotEmpty())) item {
            Box(Modifier.padding(horizontal = 48.dp)) {
                TvButton(tr(R.string.customize_home), onCustomize, Modifier.tvItem("$TAG_HOME/customize"), icon = PrismIcons.Customize)
            }
        }
    }
}

@Composable
internal fun TvBrowseHeading(title: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(3.dp).height(26.dp).background(scheme.primary, RoundedCornerShape(2.dp)))
        Text(
            title, style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
            color = scheme.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Home's hero: the playing song's cover, title, artist and progress, with play/pause, the player and its lyrics. */
@Composable
private fun TvNowHero(now: TvNow, onPlayPause: () -> Unit, onOpenPlayer: () -> Unit, onOpenLyrics: () -> Unit, entry: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 206.dp).background(scheme.surface, TvShapes.panel)
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(tr(R.string.now_playing), style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = scheme.primary)
            Spacer(Modifier.height(4.dp))
            Text(now.title, style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold), color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(now.artist, style = MaterialTheme.typography.titleMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(14.dp))
            TvProgress(now.fraction, now.played, now.total, Modifier.widthIn(max = 420.dp).fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            // The first button can move directly toward the navigation rail.
            val nav = LocalTvNavFocus.current
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                TvIconButton(
                    if (now.playing) PrismIcons.Pause else PrismIcons.Play,
                    tr(if (now.playing) R.string.widget_pause else R.string.widget_play), onPlayPause,
                    Modifier.focusProperties { if (nav != null) start = nav }.tvItem("$TAG_HOME/playpause"),
                )
                TvButton(tr(R.string.now_playing), onOpenPlayer, Modifier.tvItem("$TAG_HOME/player", entry = entry), icon = PrismIcons.PlayCircle, primary = true)
                if (now.hasLyrics) TvButton(tr(R.string.lyrics), onOpenLyrics, Modifier.tvItem("$TAG_HOME/lyrics"), icon = PrismIcons.Lyrics)
            }
        }
        Artwork(now.art, Modifier.size(154.dp), shape = TvShapes.art, size = 544)
    }
}

/** The update banner on Home (TV): a new Prism is out; OK downloads and installs it (Android asks once to allow it). */
@Composable
fun TvUpdateBanner(version: String, onUpdate: () -> Unit, modifier: Modifier = Modifier, note: String? = null) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().background(scheme.surface, TvShapes.card).padding(horizontal = 22.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(tr(R.string.tv_update_ready, version), style = MaterialTheme.typography.titleMedium, color = scheme.onSurface)
            Text(note ?: tr(R.string.tv_update_note), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        }
        TvButton(tr(R.string.update), onUpdate, Modifier.tvItem("$TAG_HOME/update"), icon = PrismIcons.Update, primary = true)
    }
}

const val TAG_HOME = "tv_home"
/** The hero's item key in Home's list (row keys are their titles, which never start with a space). */
private const val HERO_ITEM = " hero"

/** Keys from [titles], unique: a title that comes twice gets "#2" the second time. */
internal fun occurrenceKeys(titles: List<String>): List<String> {
    val seen = HashMap<String, Int>()
    return titles.map { t -> val n = seen.merge(t, 1, Int::plus) ?: 1; if (n == 1) t else "$t#$n" }
}
