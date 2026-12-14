package com.prism.music.data.addon

import android.util.Log
import com.prism.music.data.imports.ImportKeys
import com.prism.music.data.model.Song
import com.prism.music.data.model.UNKNOWN_ARTIST
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

internal data class CatalogAddonStream(val manifestUrl: String, val trackId: String, val stream: AddonStream, val providerName: String?)

/** Candidates are considered in saved order, with time spent checking audio excluded from the lookup budget. */
internal suspend fun BitChordAddon.findCatalog(
    configuredUrls: List<String>,
    song: Song,
    canContinue: () -> Boolean = { true },
    diagnostic: (String) -> Unit = {},
    accept: suspend (CatalogAddonStream) -> Boolean = { true },
): CatalogAddonStream? {
    if (configuredUrls.isEmpty() || !catalogAddonEligible(song)) return null
    // No account, YouTube ID or listening context goes to an add-on. The remaining metadata is checked locally.
    val title = song.title.trim()
    val artist = song.primaryArtist.trim()
    val query = "$title $artist"
    val urls = configuredUrls.distinct()
    var remaining = CATALOG_LOOKUP_MS.milliseconds
    val providerLimit = if (urls.size == 1) remaining else ONE_ADDON_LOOKUP_MS.milliseconds
    for ((index, configuredUrl) in urls.withIndex()) {
        if (remaining <= Duration.ZERO || !canContinue()) break
        val started = TimeSource.Monotonic.markNow()
        val limit = minOf(providerLimit, remaining)
        val provider = "Provider ${index + 1}"
        val found = withTimeoutOrNull(limit) {
            withContext(Dispatchers.IO) {
                try {
                    val url = BitChordAddon.manifestUrl(configuredUrl)
                    val tracks = search(url, query, title, artist)
                    val track = catalogAddonMatch(song, tracks)
                    if (track == null) {
                        diagnostic("$provider found no unambiguous recording in ${tracks.size} results")
                        return@withContext null
                    }
                    val stream = resolveCancellable(url, track.id)
                    diagnostic("$provider returned a matching stream")
                    CatalogAddonStream(url, track.id, stream, providerName(url))
                } catch (error: IOException) {
                    val reason = (error as? AddonException)?.message ?: "I/O error"
                    diagnostic("$provider could not supply a stream. $reason")
                    null
                }
            }
        }
        val elapsed = started.elapsedNow()
        if (found == null && elapsed >= limit) diagnostic("$provider lookup reached its time limit")
        remaining -= elapsed
        if (found != null && canContinue() && accept(found)) return found
    }
    return null
}

internal inline fun traceAddonPlayback(message: () -> String) {
    if (Log.isLoggable("PrismAddon", Log.DEBUG)) Log.d("PrismAddon", message())
}

internal fun catalogAddonEligible(song: Song): Boolean =
    YOUTUBE_ID.matches(song.id) && !song.isVideo && !song.isLive && !song.isEpisode && !song.isUpload && !song.unavailable &&
        song.durationSec > 0 && matchKey(song.title).isNotEmpty() && artistKey(song.primaryArtist).let { it.isNotEmpty() && it != UNKNOWN_ARTIST_KEY } &&
        ImportKeys.versionMarks(song.title).none { it in NON_STUDIO_TAKES }

/** No provider rank or runtime tie-break can choose between otherwise plausible recordings. */
internal fun catalogAddonMatch(song: Song, tracks: List<AddonTrack>): AddonTrack? {
    if (!catalogAddonEligible(song)) return null
    val title = matchKey(song.title)
    val artists = song.artists.map { artistKey(it.name) }.filter { it.isNotEmpty() }
    val album = song.album?.title?.let(::matchKey)?.takeIf { it.isNotEmpty() }
    val titleMarks = ImportKeys.versionMarks(song.title)
    val albumMarks = albumVersionMarks(album)
    val matches = tracks.filter { track ->
        if (track.alternateType || !durationMatches(song.durationSec, track.durationSec)) return@filter false
        if (matchKey(track.title) != title || ImportKeys.versionMarks(track.title) != titleMarks) return@filter false
        if (song.explicit != (track.explicit ?: false)) return@filter false
        val credited = track.artists.flatMap(ImportKeys::artists).map(::artistKey).filter { it.isNotEmpty() }
        if (credited.firstOrNull() != artists.first()) return@filter false
        if (credited.size > 1 && artists.size > 1 && credited.toSet() != artists.toSet()) return@filter false
        val release = track.album?.let(::matchKey)
        albumVersionMarks(release).all { it in albumMarks || it in titleMarks }
    }
    if (album == null) return matches.singleOrNull()
    val onAlbum = matches.filter { it.album?.let(::matchKey) == album }
    if (onAlbum.isNotEmpty()) return onAlbum.singleOrNull()
    // An undeclared release can still match a plain studio track. Any contradictory release is a miss.
    return matches.singleOrNull()?.takeIf { it.album.isNullOrBlank() && titleMarks.isEmpty() && albumMarks.isEmpty() }
}

private fun matchKey(value: String): String = ImportKeys.norm(value.replace(SPACE, " "))
private fun artistKey(value: String): String = matchKey(ImportKeys.mainArtist(value))
private fun albumVersionMarks(album: String?): Set<String> = album?.let { ImportKeys.versionMarks("($it)") }.orEmpty()

private fun durationMatches(wanted: Int, offered: Int): Boolean {
    val limit = if (minOf(wanted, offered) <= SHORT_TRACK_SECONDS) 1 else 3
    return offered > 0 && abs(wanted - offered) <= limit
}

// Playback has already started. Allow for a TV's cold connections and a provider's own catalog fan-out.
private const val CATALOG_LOOKUP_MS = 12_000L
private const val ONE_ADDON_LOOKUP_MS = 6_000L
private const val SHORT_TRACK_SECONDS = 30
private val YOUTUBE_ID = Regex("[A-Za-z0-9_-]{11}")
private val SPACE = Regex("[\\s\\p{Z}]+")
private val NON_STUDIO_TAKES = setOf("live", "karaoke", "cover", "tribute", "8d")
private val UNKNOWN_ARTIST_KEY = artistKey(UNKNOWN_ARTIST)
