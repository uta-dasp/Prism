package com.prism.music.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.prism.music.R
import com.prism.music.data.model.BrowseItem
import com.prism.music.tr
import com.prism.music.ui.components.Artwork
import com.prism.music.ui.theme.PrismIcons
import kotlinx.coroutines.launch

/** Prism TV's top-level places, in the side navigation's order. */
enum class TvSection(val label: () -> String, val icon: () -> ImageVector) {
    HOME({ tr(R.string.home) }, { PrismIcons.Home }),
    SEARCH({ tr(R.string.search) }, { PrismIcons.Search }),
    LIBRARY({ tr(R.string.library) }, { PrismIcons.Library }),
    SETTINGS({ tr(R.string.settings) }, { PrismIcons.Settings }),
}

/** A page opened over the top-level places (Back closes it). [key] files its scroll and focus. */
sealed interface TvRoute {
    val key: String

    data object Player : TvRoute { override val key = "player" }
    data object Lyrics : TvRoute { override val key = "lyrics" }
    data object Video : TvRoute { override val key = "video" }
    /** An album or a playlist. */
    data class Collection(val item: BrowseItem) : TvRoute { override val key = "collection:${item.id}" }
    data class Artist(val id: String) : TvRoute { override val key = "artist:$id" }
    /** Pairing a phone: to sign in with it ([signIn]), or as a remote. */
    data class Pair(val signIn: Boolean, val firstRun: Boolean = false) : TvRoute { override val key = "pair:$signIn" }
    data object Sing : TvRoute { override val key = "sing" }
    /** The first run's welcome. */
    data object Welcome : TvRoute { override val key = "welcome" }
    /** Customize Home: which rows show, in what order. */
    data object HomeEditor : TvRoute { override val key = "home_editor" }
    /** A mood or genre's page (Home's Moods & genres tiles). */
    data class Mood(val item: com.prism.music.data.model.MoodItem) : TvRoute { override val key = "mood:${item.id}:${item.params}" }
}

/** Moving between Prism TV's pages: [go] opens one over the others, [back] closes the top one. */
class TvNav(private val stack: SnapshotStateList<TvRoute>, private val memory: TvFocusMemory, private val sectionKey: () -> String) {
    val top: TvRoute? get() = stack.lastOrNull()

    fun go(route: TvRoute) {
        if (stack.lastOrNull() == route) return
        memory.opening(route.key)
        stack += route
    }

    /** Closes the top page; false when none is open (Back then belongs to the places). */
    fun back(): Boolean {
        if (stack.isEmpty()) return false
        stack.removeAt(stack.lastIndex)
        memory.opening(stack.lastOrNull()?.key ?: sectionKey())
        return true
    }

    /** Closes every page: back to the places. */
    fun clear() {
        while (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
        memory.opening(sectionKey())
    }

    /** The first run is over (signed in with the phone, or not): its pages go, Home shows. */
    var firstRunDone: () -> Unit = {}
}

/**
 * The navigation rail and the place picked in it, with pages (the player, an album…) opened over them.
 * Back closes a page, then goes to Home from another place; Back on
 * Home leaves Prism, and the music plays on. Each page keeps its scroll and the item that had focus.
 */
@Composable
fun TvRoot(link: kotlinx.coroutines.flow.MutableStateFlow<android.net.Uri?> = remember { kotlinx.coroutines.flow.MutableStateFlow(null) }) {
    TvTheme {
        var section by rememberSaveable { mutableStateOf(TvSection.HOME) }
        val stack = remember { mutableStateListOf<TvRoute>() }
        val memory = remember { TvFocusMemory() }
        val sectionKey = "section:${section.name}"
        val nav = remember(stack, memory) { TvNav(stack, memory) { "section:${section.name}" } }
        // First run (plan §2): welcome, then sign in with the phone or carry on without an account.
        val c = com.prism.music.ui.theme.LocalContainer.current
        nav.firstRunDone = { c.settings.setOnboarded(true); c.settings.setTvWelcomed(); nav.clear() }
        // Once per TV, signed out: also a TV that had Prism's phone app before (onboarded there, never offered the
        // sign-in with the phone).
        androidx.compose.runtime.LaunchedEffect(Unit) {
            val s = c.settings.current
            if (tvWelcomeDue(s.tv.welcomed, s.isLoggedIn)) nav.go(TvRoute.Welcome)
        }
        // What the player has to say (a song that wouldn't play, Sing letting go so the song plays): the phone showed it,
        // the TV said nothing, and a song that failed looked as if it were still loading (1.8.1, Reddit).
        androidx.compose.runtime.LaunchedEffect(Unit) {
            c.player.errors.collect { android.widget.Toast.makeText(c.app, it, android.widget.Toast.LENGTH_LONG).show() }
        }
        BackHandler(enabled = stack.isNotEmpty() || section != TvSection.HOME) {
            if (!nav.back()) { section = TvSection.HOME; memory.opening("section:${TvSection.HOME.name}") }
        }
        val holder = rememberSaveableStateHolder()
        val top = stack.lastOrNull()
        val pick: (TvSection) -> Unit = { section = it; memory.opening("section:${it.name}") }
        // The song only (not its progress, which moves twice a second): the shell redraws when it changes, not as it plays.
        val playingNow by c.player.currentSong.collectAsState()
        // A link the TV was opened with (a YouTube Music link, the media notification): its song plays, or its page opens.
        val pending by link.collectAsState()
        androidx.compose.runtime.LaunchedEffect(pending) {
            val uri = pending ?: return@LaunchedEffect
            link.value = null
            when (val l = tvLinkFor(uri)) {
                // On the app's scope: clearing the link above starts this effect again, which cancelled the song's play
                // halfway (the player said "One moment", then went back).
                is TvLink.Song -> { nav.go(TvRoute.Player); c.scope.launch(kotlinx.coroutines.Dispatchers.Main) { TvPlay.single(c, l.id) } }
                is TvLink.Page -> nav.go(l.route)
                null -> Unit
            }
        }
        // Over everything, when the room has gone quiet while music plays; nothing is drawn under it meanwhile (no
        // lyrics or progress moving unseen), and each page comes back as it was.
        CompositionLocalProvider(LocalTvFocusMemory provides memory) { AmbientHost(onTv = true) { Box(Modifier.fillMaxSize()) {
            // Prism's Aura behind every place and page: the frost of what's playing (or played last).
            TvAura()
            // The side navigation stays put while the places change beside it (focus moves from it into the new place);
            // each place keeps its own scroll and focus.
            if (top == null) TvNavFrame(section, pick, focusNav = false, now = playingNow?.let { it.title to it.thumbnail }, onNowPlaying = { nav.go(TvRoute.Player) }) {
                holder.SaveableStateProvider(sectionKey) {
                    CompositionLocalProvider(LocalTvScreen provides sectionKey) { TvPlace(section, nav, pick) }
                }
            }
            else holder.SaveableStateProvider(top.key) {
                CompositionLocalProvider(LocalTvScreen provides top.key) {
                    when (top) {
                        TvRoute.Player -> TvPlayerPage(nav)
                        TvRoute.Lyrics -> TvLyricsPage(nav)
                        TvRoute.Video -> TvVideoPage(nav)
                        is TvRoute.Collection -> TvCollectionPage(top.item, nav)
                        is TvRoute.Artist -> TvArtistPage(top.id, nav)
                        is TvRoute.Pair -> if (top.firstRun) TvPairPage(top.signIn, nav) { nav.firstRunDone() } else TvPairPage(top.signIn, nav)
                        TvRoute.Sing -> TvSingPage(nav)
                        TvRoute.Welcome -> TvWelcomePage(nav)
                        TvRoute.HomeEditor -> TvHomeEditorPage(nav)
                        is TvRoute.Mood -> TvMoodPage(top.item, nav)
                    }
                }
            }
            // A phone bringing its Prism here: a card in the corner over any screen (never takes focus).
            TvBringBanner()
        } } }
    }
}

/**
 * The side navigation beside a top-level place's [content]. [focusNav]: focus opens on the picked place's item (while
 * a place has nothing to focus yet); otherwise the place's own first item takes it. While something plays ([now]) it
 * ends with "Now playing" and the song's cover, the way back to the player from any place.
 */
@Composable
fun TvNavFrame(
    section: TvSection,
    onSection: (TvSection) -> Unit,
    focusNav: Boolean,
    /** What's playing (its title and cover), for the navigation's "Now playing"; null with nothing lined up. */
    now: Pair<String, String?>? = null,
    onNowPlaying: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    // Entering the navigation (Left from a place) lands on the place being shown.
    val current = remember { FocusRequester() }
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxSize()) {
        // A fixed-width rail keeps all destinations readable and leaves the browsing viewport in place during focus moves.
        CompositionLocalProvider(LocalTvScreen provides NAV_SCREEN) {
            Column(
                Modifier.width(TV_RAIL).fillMaxHeight().background(scheme.surface)
                    .padding(start = 20.dp, end = 12.dp, top = TV_SAFE_V, bottom = TV_SAFE_V)
                    .focusRestorerTo(current).testTag(TAG_NAV),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(33.dp))
                    Text(tr(R.string.app_name), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold), color = scheme.onSurface)
                }
                Column(
                    Modifier.weight(1f).selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                ) {
                    for (destination in TvSection.entries) {
                        val active = destination == section
                        TvRailItem(
                            destination.label(), onClick = { onSection(destination) }, active = active,
                            modifier = (if (active) Modifier.focusRequester(current) else Modifier)
                                .tvItem("$TAG_NAV/${destination.name}", entry = focusNav && active),
                            icon = { Icon(destination.icon(), contentDescription = null, Modifier.size(21.dp)) },
                        )
                    }
                }
                if (now != null) TvRailItem(
                    tr(R.string.now_playing), onClick = onNowPlaying, modifier = Modifier.tvItem(TAG_NAV_NOW), subtitle = now.first,
                    icon = { Artwork(now.second, Modifier.size(26.dp), shape = RoundedCornerShape(5.dp), size = 96) },
                )
            }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(scheme.borderVariant))
        Box(Modifier.weight(1f).fillMaxHeight()) {
            CompositionLocalProvider(LocalTvNavFocus provides current) { content() }
        }
    }
}

@Composable
private fun TvRailItem(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    subtitle: String? = null,
    icon: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().semantics { selected = active },
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (active) scheme.primary.copy(alpha = 0.14f) else scheme.surface,
            contentColor = if (active) scheme.primary else scheme.onSurfaceVariant,
            focusedContainerColor = scheme.onSurface,
            focusedContentColor = scheme.surface,
        ),
        border = ClickableSurfaceDefaults.border(focusedBorder = tvFocusBorder(shape, TV_RING_THIN)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f, pressedScale = 1f),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 9.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon()
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The side navigation's place being shown, for a screen whose Left should open the navigation (Home's hero). */
val LocalTvNavFocus = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.ui.focus.FocusRequester?> { null }

/** Test tag: the side navigation's "Now playing". */
const val TAG_NAV_NOW = "tv_nav/now"

/** One top-level place. */
@Composable
private fun TvPlace(section: TvSection, nav: TvNav, onSection: (TvSection) -> Unit) {
    Box(Modifier.fillMaxSize().testTag("$TAG_PLACE/${section.name}")) {
        when (section) {
            TvSection.HOME -> TvHomePlace(nav) { onSection(TvSection.SEARCH) }
            TvSection.SEARCH -> TvSearchPlace(nav)
            TvSection.LIBRARY -> TvLibraryPlace(nav)

            TvSection.SETTINGS -> TvSettingsPlace(nav)
        }
    }
}

private val TV_SAFE_V = 27.dp
private val TV_RAIL = 148.dp
/** Whether the TV's welcome (sign in with the phone) shows now: once per TV, and only signed out. */
fun tvWelcomeDue(welcomed: Boolean, signedIn: Boolean): Boolean = !welcomed && !signedIn

/** The side navigation's own focus key. */
private const val NAV_SCREEN = "nav"

/** Focus coming into this group goes to [target] (the navigation's current place), whatever was focused in it before. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private fun Modifier.focusRestorerTo(target: androidx.compose.ui.focus.FocusRequester): Modifier =
    this.focusProperties { onEnter = { target.requestFocus() } }.focusGroup()
/** Test tags (TV in-app tests): the side navigation, its items ("tv_nav/HOME"), and the shown place ("tv_place/HOME"). */
const val TAG_NAV = "tv_nav"
const val TAG_PLACE = "tv_place"
