package com.prism.music.ui.tv

import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import com.prism.music.R
import com.prism.music.data.innertube.SearchRank
import com.prism.music.data.model.AddonTrackId
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.BrowseItem
import com.prism.music.data.model.Song
import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.model.SongItem
import com.prism.music.data.innertube.TopSearch
import com.prism.music.tr
import com.prism.music.ui.screens.RecentSearches
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Searches typed (or said) lately: the phone's own list (one store, as Prism is one app on both), kept as the phone keeps
 * it ([RecentSearches.KEEP]: a TV search once cut the phone's 30 to 12). The TV shows the newest [RecentSearches.SHOWN].
 */
internal object TvSearchHistory {
    private fun prefs(context: Context) = context.getSharedPreferences("search", Context.MODE_PRIVATE)

    fun read(context: Context): List<String> = prefs(context).getString("q", "")!!.split("\n").filter { it.isNotBlank() }

    /** What the TV's Search lists. */
    fun shown(context: Context): List<String> = read(context).take(RecentSearches.SHOWN)

    fun add(context: Context, q: String) {
        val v = q.trim().takeIf { it.isNotBlank() } ?: return
        prefs(context).edit().putString("q", RecentSearches.add(read(context), v).joinToString("\n")).apply()
    }
}

/** How long typing pauses before the results are asked for (each key on a TV keyboard is slow; this keeps up). */
private const val TYPE_PAUSE_MS = 450L

/** The rows Search shows under the top result and the songs, in this order (as the phone's Top results). */
private val SEARCH_ROWS = listOf(SearchFilter.ALBUMS, SearchFilter.ARTISTS, SearchFilter.PLAYLISTS, SearchFilter.VIDEOS)

private sealed interface TvAddonResults {
    data object Loading : TvAddonResults
    data class Found(val songs: List<Song>) : TvAddonResults
    data class Failed(val message: String) : TvAddonResults
}

private fun Song.toSearchSong() =
    TvSong(id, title, artistText, if (isLive || durationSec <= 0) null else tvTime(durationSec * 1000L), thumbnail)

/**
 * Search (TV): typing on the TV's keyboard (results come as you type), or by voice (the microphone button opens the
 * TV's speech recognizer; the remote's own Assistant button works anywhere through "Play … on Prism"). The results
 * are the phone's Top results, leaned toward what the listener plays.
 */
@Composable
fun TvSearchPlace(nav: TvNav) {
    val c = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var typing by remember { mutableStateOf(false) }
    val recent = remember { mutableStateListOf<String>().apply { addAll(TvSearchHistory.shown(context)) } }
    val settings by c.settings.flow.collectAsState()
    val addons = settings.audioAddonManifests
    var selectedAddon by rememberSaveable { mutableStateOf<String?>(null) }
    var returningToSong by rememberSaveable { mutableStateOf<String?>(null) }
    var submitted by remember { mutableIntStateOf(0) }
    var focusResult by remember { mutableStateOf(false) }
    val addon = selectedAddon?.takeIf { it in addons }
    val sourceRemoved = selectedAddon != null && addon == null
    // A provider removed in Settings must not send its saved query to YouTube when Search reopens.
    val visibleQuery = if (sourceRemoved) "" else query
    LaunchedEffect(sourceRemoved) {
        if (sourceRemoved) {
            query = ""
            typing = false
            returningToSong = null
            focusResult = false
            selectedAddon = null
        }
    }
    var choosingSource by remember { mutableStateOf(false) }
    val sourceFocus = remember { FocusRequester() }
    var returnToSource by remember { mutableStateOf(false) }
    LaunchedEffect(choosingSource, returnToSource) {
        if (!choosingSource && returnToSource) {
            runCatching { sourceFocus.requestFocus() }
            returnToSource = false
        }
    }
    val closeSource = {
        choosingSource = false
        returnToSource = true
    }
    val searchText = visibleQuery.trim()
    var result by remember { mutableStateOf<Pair<String, TopSearch>?>(null) }
    LaunchedEffect(searchText, addon) {
        if (searchText.isEmpty()) { result = null; return@LaunchedEffect }
        if (addon != null) return@LaunchedEffect
        delay(TYPE_PAUSE_MS)
        val taste = runCatching { c.taste.searchTaste() }.getOrDefault(SearchRank.Taste.NONE)
        try {
            val found = withContext(Dispatchers.Default) { c.ytm.searchTop(searchText, taste) }
            result = searchText to found
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep the last successful result for this query.
        }
    }
    var retry by remember { mutableIntStateOf(0) }
    val preferSurround = settings.surroundMode.prefersSource
    var addonResults by remember(addon, searchText, retry, preferSurround) { mutableStateOf<TvAddonResults>(TvAddonResults.Loading) }
    LaunchedEffect(addon, searchText, retry, preferSurround) {
        if (addon == null || searchText.isEmpty()) return@LaunchedEffect
        delay(TYPE_PAUSE_MS)
        try {
            val results = c.audioAddon.search(addon, searchText, preferSurround = preferSurround)
            addonResults = TvAddonResults.Found(results.map { track ->
                Song(
                    id = AddonTrackId.create(addon, track.id),
                    title = track.title,
                    artists = track.artists.map { ArtistRef(it) },
                    album = track.album?.let { AlbumRef(it) },
                    durationSec = track.durationSec,
                )
            }.distinctBy { it.id })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            addonResults = TvAddonResults.Failed(audioAddonError(e))
        }
    }
    val submit: (String) -> Unit = { q ->
        query = q; typing = false; submitted++; focusResult = true; returningToSong = null
        TvSearchHistory.add(context, q)
        recent.clear(); recent.addAll(TvSearchHistory.shown(context))
    }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(submit)
    }
    val r = result?.takeIf { addon == null && it.first == searchText }?.second
    val addonSongs = (addonResults as? TvAddonResults.Found)?.songs.orEmpty()
    val addonError = (addonResults as? TvAddonResults.Failed)?.message
    val songs = r?.sections?.firstOrNull { it.first == SearchFilter.SONGS }?.second.orEmpty().filterIsInstance<SongItem>()
    val rows = SEARCH_ROWS.mapNotNull { f -> r?.sections?.firstOrNull { it.first == f }?.second?.takeIf { it.isNotEmpty() }?.let { f to it } }
    val openIt: (BrowseItem) -> Unit = { item ->
        if (item is SongItem) { c.player.playTappedSingle(item.song); nav.go(TvRoute.Player) }
        else open(c, nav, item, listOf(item), 0, query, radio = false) { scope.launch { it() } }
    }
    Box(Modifier.fillMaxSize()) {
        TvSearchScreen(
            visibleQuery,
            onType = { typing = true },
            onVoice = {
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, tr(R.string.tv_search_hint))
                runCatching { voice.launch(intent) }.onFailure { Toast.makeText(context, tr(R.string.tv_no_voice), Toast.LENGTH_LONG).show() }
            },
            recent = recent,
            onRecent = submit,
            top = r?.top?.toTvItem(),
            songs = if (addon == null) songs.map { it.song.toSearchSong() } else addonSongs.map { it.toSearchSong() },
            shelves = rows.map { (f, items) -> TvShelf(f.label, items.map { it.toTvItem() }) },
            onItem = { item ->
                val found = (listOfNotNull(r?.top) + rows.flatMap { it.second }).firstOrNull { it.id == item.id }
                if (found != null) openIt(found)
            },
            onSong = { s ->
                if (addon == null) songs.firstOrNull { it.id == s.id }?.let(openIt)
                else addonSongs.firstOrNull { it.id == s.id }?.let {
                    returningToSong = it.id
                    openIt(SongItem(it))
                }
            },
            typing = typing && !sourceRemoved,
            onQueryChange = { query = it },
            onSubmit = { submit(query) },
            onStopTyping = { typing = false },
            submitted = if (focusResult) submitted else 0,
            addonSource = if (addons.isEmpty()) null else TvSearchAddonSource(
                label = addon?.let(::audioAddonLabel) ?: tr(R.string.youtube_music_2),
                selected = addon != null,
                focus = sourceFocus,
                onOpen = { choosingSource = true },
                status = when {
                    addon == null -> null
                    addonError != null -> addonError
                    addonResults is TvAddonResults.Loading -> tr(R.string.loading)
                    addonSongs.isEmpty() -> tr(R.string.no_results)
                    else -> null
                },
                onRetry = addonError?.let { { retry++; submitted++; focusResult = true } },
                restoreSongId = returningToSong,
                onRestoreFinished = { returningToSong = null },
            ),
        )
        if (choosingSource) TvPanel("source", closeSource) {
            fun choose(source: String?) {
                if (selectedAddon != source) {
                    selectedAddon = source
                    focusResult = false
                    returningToSong = null
                }
                closeSource()
            }
            TvActionPanel(
                tr(R.string.source),
                listOf(TvAction(tr(R.string.youtube_music_2), if (addon == null) PrismIcons.Check else PrismIcons.Song) { choose(null) }) +
                    addons.map { url ->
                        TvAction(audioAddonLabel(url), if (addon == url) PrismIcons.Check else PrismIcons.Song) { choose(url) }
                    },
            )
        }
    }
}

/** Library's tabs, in order. */
enum class TvLibraryTab { PLAYLISTS, ALBUMS, ARTISTS, LIKED, HISTORY }

/**
 * Library (TV): your playlists (YouTube's and Prism's own), albums, artists, liked songs and history, as on the phone
 * (signed in, what YouTube Music keeps for the account; Prism's own lists in any case). View and play only.
 */
@Composable
fun TvLibraryPlace(nav: TvNav) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(TvLibraryTab.PLAYLISTS) }
    val ytPlaylists by c.library.playlists.collectAsState()
    val ytAlbums by c.library.albums.collectAsState()
    val artists by c.library.artists.collectAsState()
    val prismLists by c.prismLibrary.lists.collectAsState()
    val savedPlaylists by c.prismLibrary.playlists.collectAsState()
    val savedAlbums by c.prismLibrary.albums.collectAsState()
    val liked by c.library.likedShown.collectAsState()
    val recent by c.library.recent.collectAsState()
    val items: List<BrowseItem> = remember(tab, ytPlaylists, ytAlbums, artists, prismLists, savedPlaylists, savedAlbums, liked, recent) {
        when (tab) {
            TvLibraryTab.PLAYLISTS -> (prismLists.map { it.item() } + savedPlaylists.map { it.item() } + ytPlaylists).distinctBy { it.id.removePrefix("VL") }
            TvLibraryTab.ALBUMS -> (savedAlbums.map { it.item() } + ytAlbums).distinctBy { it.id }
            TvLibraryTab.ARTISTS -> artists
            TvLibraryTab.LIKED -> liked.map(::SongItem)
            TvLibraryTab.HISTORY -> recent.distinctBy { it.id }.map(::SongItem)
        }
    }
    val labels = listOf(tr(R.string.playlists), tr(R.string.albums), tr(R.string.artists), tr(R.string.liked_songs), tr(R.string.history))
    val settings by c.settings.flow.collectAsState()
    TvLibraryScreen(
        labels, tab.ordinal, { tab = TvLibraryTab.entries[it] },
        remember(items) { items.map { it.toTvItem() } },
        onItem = { item ->
            val i = items.indexOfFirst { it.id == item.id }
            if (i >= 0) open(c, nav, items[i], items, i, labels[tab.ordinal], radio = false) { scope.launch { it() } }
        },
        // Prism's own lists and history show signed out too; an empty tab says why, and how to fill it.
        empty = { TvLibraryEmpty(settings.isLoggedIn) { nav.go(TvRoute.Pair(signIn = true)) } },
    )
}
