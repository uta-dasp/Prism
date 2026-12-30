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
    preferSurround: Boolean = false,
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
    val stereoFallback = mutableListOf<CatalogAddonStream>()
    for ((index, configuredUrl) in urls.withIndex()) {
        if (remaining <= Duration.ZERO || !canContinue()) break
        val provider = "Provider ${index + 1}"
        var budget = minOf(providerLimit, remaining)
        suspend fun <T> lookup(block: suspend () -> T): T? {
            if (budget <= Duration.ZERO || !canContinue()) return null
            val started = TimeSource.Monotonic.markNow()
            val result = withTimeoutOrNull(budget) {
                withContext(Dispatchers.IO) {
                    try {
                        block()
                    } catch (error: IOException) {
                        val reason = (error as? AddonException)?.message ?: "I/O error"
                        diagnostic("$provider could not supply a stream. $reason")
                        null
                    }
                }
            }
            val elapsed = started.elapsedNow()
            if (result == null && elapsed >= budget) diagnostic("$provider lookup reached its time limit")
            budget -= elapsed
            remaining -= elapsed
            return result
        }
        val (url, matches) = lookup {
            val url = BitChordAddon.manifestUrl(configuredUrl)
            val tracks = search(url, query, title, artist, preferSurround)
            val matches = catalogAddonCandidates(song, tracks, preferSurround)
            if (matches.isEmpty()) diagnostic("$provider found no unambiguous recording in ${tracks.size} results")
            url to matches
        } ?: continue
        for (track in matches) {
            val stream = lookup { resolveCancellable(url, track.id, preferSurround) } ?: continue
            // Some providers use the same ID for both mixes and mark only the stream. Others
            // use separate IDs. Never trust a spatial label as proof of an actual upgrade.
            val candidate = if (track.surround) stream.copy(surround = true) else stream
            val found = CatalogAddonStream(url, track.id, candidate, providerName(url))
            diagnostic("$provider returned a matching stream")
            if (preferSurround && !candidate.surround) stereoFallback += found
            else if (canContinue() && accept(found)) return found
        }
    }
    // Keep provider priority inside each tier. Only URLs wait here, never audio buffers.
    for (fallback in stereoFallback) if (canContinue() && accept(fallback)) return fallback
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
internal fun catalogAddonMatch(song: Song, tracks: List<AddonTrack>, preferSurround: Boolean = false): AddonTrack? =
    catalogAddonCandidates(song, tracks, preferSurround).firstOrNull()

private fun catalogAddonCandidates(song: Song, tracks: List<AddonTrack>, preferSurround: Boolean): List<AddonTrack> {
    if (!catalogAddonEligible(song)) return emptyList()
    val title = matchKey(song.title)
    val artists = song.artists.map { artistKey(it.name) }.filter { it.isNotEmpty() }
    val album = song.album?.title?.let(::matchKey)?.takeIf { it.isNotEmpty() }
    val titleMarks = ImportKeys.versionMarks(song.title)
    val albumMarks = albumVersionMarks(album)
    val matches = tracks.filter { track ->
        if (track.alternateType || (track.surround && !preferSurround) || !durationMatches(song.durationSec, track.durationSec)) return@filter false
        if (matchKey(track.title) != title || ImportKeys.versionMarks(track.title) != titleMarks) return@filter false
        if (song.explicit != (track.explicit ?: false)) return@filter false
        val credited = track.artists.flatMap(ImportKeys::artists).map(::artistKey).filter { it.isNotEmpty() }
        if (credited.firstOrNull() != artists.first()) return@filter false
        if (credited.size > 1 && artists.size > 1 && credited.toSet() != artists.toSet()) return@filter false
        val release = track.album?.let(::matchKey)
        albumVersionMarks(release).all { it in albumMarks || it in titleMarks }
    }
    val sameRelease = if (album == null) {
        if (matches.map { it.album?.let(::matchKey) }.distinct().size > 1) return emptyList()
        matches
    } else {
        matches.filter { it.album?.let(::matchKey) == album }.ifEmpty {
            // An undeclared release can still match a plain studio track. Any contradictory release is a miss.
            if (matches.any { !it.album.isNullOrBlank() } || titleMarks.isNotEmpty() || albumMarks.isNotEmpty()) return emptyList()
            matches
        }
    }
    return listOfNotNull(sameRelease.singleOrNull { it.surround }, sameRelease.singleOrNull { !it.surround })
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
