package com.prism.music.data.addon

import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AddonCatalogTest {
    private val song = Song(
        id = "abcdefghijk", title = "L’été", artists = listOf(ArtistRef("Jamie & Co. ")),
        album = AlbumRef("Studio release"), durationSec = 240,
    )
    private val track = AddonTrack("tone-01", "L'ete", listOf("jamie and co"), "Studio Release", 242)

    @Test fun exactAlbumCanIdentifyARecordingButSearchRankCannot() {
        val rerelease = track.copy(id = "other", album = "Later Release", durationSec = 240)
        assertEquals(track, catalogAddonMatch(song, listOf(rerelease, track)))
        assertNull(catalogAddonMatch(song, listOf(rerelease)))
        assertNull(catalogAddonMatch(song.copy(album = null), listOf(rerelease, track)))
        assertNull(catalogAddonMatch(song, listOf(track, track.copy(id = "same-album", durationSec = 240))))
    }

    @Test fun refusesDifferentTitlesUnknownLengthsOtherArtistsAndIncompatibleEdits() {
        for (wrong in listOf(
            track.copy(title = "L'ete (Remix)"), track.copy(title = "L'eternite"),
            track.copy(album = "Live at Wembley"), track.copy(album = "Instrumental Edition"),
            track.copy(artists = listOf("Different Artist", "Jamie & Co.")),
            track.copy(durationSec = 0), track.copy(durationSec = 236), track.copy(explicit = true),
            track.copy(alternateType = true),
        )) assertNull("Unexpected match: $wrong", catalogAddonMatch(song, listOf(wrong)))
        assertNull(catalogAddonMatch(song.copy(explicit = true), listOf(track)))
        assertEquals(track.copy(explicit = true), catalogAddonMatch(song.copy(explicit = true), listOf(track.copy(explicit = true))))
    }

    @Test fun onlyOrdinaryYoutubeTracksCanStartAnAddonLookup() {
        for (ineligible in listOf(
            song.copy(isVideo = true), song.copy(isLive = true), song.copy(isEpisode = true), song.copy(isUpload = true),
            song.copy(unavailable = true), song.copy(id = "local:123"), song.copy(durationSec = 0),
            song.copy(artists = emptyList()), song.copy(title = "L’été (Live)"),
        )) {
            assertFalse(catalogAddonEligible(ineligible))
            assertNull(catalogAddonMatch(ineligible, listOf(track)))
        }
    }

    @Test fun shortTracksRequireOneSecondAgreementAndCannotBePreviewRows() {
        val short = song.copy(durationSec = 16)
        val near = track.copy(durationSec = 17)
        assertTrue(catalogAddonEligible(short))
        assertEquals(near, catalogAddonMatch(short, listOf(near)))
        assertNull(catalogAddonMatch(short, listOf(near.copy(durationSec = 18))))
        assertNull(catalogAddonMatch(short, listOf(near.copy(durationSec = 0))))
        assertNull(catalogAddonMatch(short, listOf(near.copy(alternateType = true))))
    }

    @Test fun continuesAfterAnUnusableProviderAndSendsOnlySearchWords() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val addon = BitChordAddon(Interceptor { chain ->
            val request = chain.request()
            requests += request
            when (request.url.pathSegments.first()) {
                "manifest.json" -> reply(request, """{"id":"test","name":"Fixture\nAudio","resources":["search","stream"]}""")
                "search" -> reply(request, """{"tracks":[{"id":"tone-01","title":"L'ete","artist":"Jamie and Co",
                    "album":"Studio Release","duration":241}]}""")
                "stream" -> if (request.url.host == "first.example") reply(request, "", code = 404)
                    else reply(request, """{"url":"https://media.example/tone.flac","codec":"flac"}""")
                else -> error("Unexpected add-on request")
            }
        })
        val found = addon.findCatalog(listOf("https://first.example", "https://second.example"), song)
        assertEquals(CatalogAddonStream("https://second.example/manifest.json", "tone-01", AddonStream("https://media.example/tone.flac", "audio/flac", null), "FixtureAudio"), found)
        assertEquals(2, requests.count { it.url.encodedPath == "/manifest.json" })
        val searches = requests.filter { it.url.encodedPath == "/search" }
        assertEquals(listOf("first.example", "second.example"), searches.map { it.url.host })
        for (request in searches) {
            assertEquals(setOf("q", "quality", "title", "artist"), request.url.queryParameterNames)
            assertEquals("L’été Jamie & Co.", request.url.queryParameter("q"))
            assertEquals("L’été", request.url.queryParameter("title"))
            assertEquals("Jamie & Co.", request.url.queryParameter("artist"))
            assertFalse(song.id in request.url.toString())
            assertFalse("Studio release" in request.url.toString())
            assertNull(request.header("Authorization"))
            assertNull(request.header("Cookie"))
        }
    }

    @Test fun theFirstMatchingProviderWinsInEitherConfiguredOrder() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val addon = BitChordAddon(Interceptor { chain ->
            val request = chain.request()
            requests += request
            when (request.url.pathSegments.first()) {
                "manifest.json" -> reply(request, """{"id":"fixture","resources":["search","stream"]}""")
                "search" -> reply(request, """{"tracks":[{"id":"tone-01","title":"L'ete","artist":"Jamie and Co",
                    "album":"Studio Release","duration":241}]}""")
                "stream" -> reply(request, """{"url":"https://${request.url.host}/tone.flac","codec":"flac"}""")
                else -> error("Unexpected add-on request")
            }
        })
        val first = "https://zulu.example/manifest.json"
        val second = "https://alpha.example/manifest.json"
        for (order in listOf(listOf(first, second), listOf(second, first))) {
            requests.clear()
            val found = addon.findCatalog(order, song)
            assertEquals(order.first(), found?.manifestUrl)
            assertEquals(order.first().substringBeforeLast('/') + "/tone.flac", found?.stream?.url)
            assertEquals(listOf("/manifest.json", "/search", "/stream/tone-01"), requests.map { it.url.encodedPath })
            assertEquals(listOf(order.first().removePrefix("https://").substringBefore('/')), requests.map { it.url.host }.distinct())
        }
    }

    @Test fun doesNotAskForAConflictingRecordingOrStream() = runBlocking {
        val requests = CopyOnWriteArrayList<String>()
        val addon = BitChordAddon(Interceptor { chain ->
            val request = chain.request()
            requests += request.url.encodedPath
            when (request.url.encodedPath) {
                "/manifest.json" -> reply(request, """{"id":"test"}""")
                "/search" -> reply(request, """{"tracks":[{"id":"wrong-master","title":"L'ete","artist":"Jamie and Co",
                    "album":"Unplugged","duration":240}]}""")
                else -> error("Should not resolve an uncertain track")
            }
        })
        assertNull(addon.findCatalog(listOf("https://first.example"), song))
        assertEquals(listOf("/manifest.json", "/search"), requests)
    }

    @Test fun cancelingTheLookupCancelsTheActiveProviderRequest() = runBlocking {
        val activeRequest = CompletableDeferred<Call>()
        val release = CountDownLatch(1)
        val addon = BitChordAddon(Interceptor { chain ->
            val request = chain.request()
            check(request.url.host == "first.example")
            when (request.url.encodedPath) {
                "/manifest.json" -> reply(request, """{"id":"test"}""")
                "/search" -> {
                    activeRequest.complete(chain.call())
                    release.await(5, TimeUnit.SECONDS)
                    reply(request, """{"tracks":[]}""")
                }
                else -> error("Unexpected add-on request")
            }
        })
        val lookup = launch { addon.findCatalog(listOf("https://first.example", "https://second.example"), song) }
        try {
            val call = withTimeout(2_000) { activeRequest.await() }
            assertTrue(lookup.isActive)
            assertFalse(call.isCanceled())
            lookup.cancelAndJoin()
            assertTrue(call.isCanceled())
        } finally {
            release.countDown()
            lookup.cancel()
        }
    }

    @Test fun readsRecordingFlagsWhenTheProviderSuppliesThem() {
        val previews = AddonProtocol.tracks("""{"tracks":[
            {"id":"tone","title":"Test","duration":16,"explicit":"0","isPreview":true},
            {"id":"other","title":"Test","duration":16,"mediaType":"preview"}]}""")
        assertEquals(false, previews.first().explicit)
        assertTrue(previews.all { it.alternateType })
    }

    @Test fun surroundSelectsOnlyAnUnambiguousMixOfTheSameRecording() {
        val multi = track.copy(id = "six", surround = true)
        assertEquals(track, catalogAddonMatch(song, listOf(multi, track)))
        assertNull(catalogAddonMatch(song, listOf(multi)))
        assertEquals(multi, catalogAddonMatch(song, listOf(track, multi), preferSurround = true))
        assertEquals(track, catalogAddonMatch(song, listOf(track, multi.copy(album = "A different album")), preferSurround = true))
        assertNull(catalogAddonMatch(song, listOf(multi, multi.copy(id = "duplicate")), preferSurround = true))
        assertNull(catalogAddonMatch(song, listOf(multi.copy(alternateType = true)), preferSurround = true))
        assertNull(catalogAddonMatch(song, listOf(multi.copy(explicit = true)), preferSurround = true))
    }

    @Test fun triesSurroundAcrossProvidersBeforeOrderedLosslessFallback() = runBlocking {
        val addon = BitChordAddon(Interceptor { chain ->
            val request = chain.request()
            val encoded = request.url.host == "second.example"
            when (request.url.pathSegments.first()) {
                "manifest.json" -> reply(request, """{"id":"fixture","resources":["search","stream"]}""")
                "search" -> reply(request, """{"tracks":[{"id":"mix","title":"L'ete","artist":"Jamie and Co",
                    "album":"Studio Release","duration":240}]}""")
                "stream" -> if (encoded) reply(request, """{"url":"https://media.example/main.ac3","codec":"ac3"}""")
                    else reply(request, """{"url":"https://media.example/main.flac","codec":"flac"}""")
                else -> error("Unexpected request")
            }
        })
        val order = listOf("https://first.example", "https://second.example")
        val preferred = addon.findCatalog(order, song, preferSurround = true)
        assertEquals("audio/ac3", preferred?.stream?.mimeType)
        val attempted = mutableListOf<String>()
        val fallback = addon.findCatalog(order, song, preferSurround = true) { match ->
            attempted += match.stream.mimeType
            !match.stream.surround // e.g., Media3 selected a 2ch stream for the supposedly surround URL.
        }
        assertEquals(listOf("audio/ac3", "audio/flac"), attempted)
        assertEquals("https://first.example/manifest.json", fallback?.manifestUrl)
    }

    @Test fun aSeparateSurroundIdCanFallBackOnTheSameProvider() = runBlocking {
        val selected = mutableListOf<String>()
        val addon = BitChordAddon(Interceptor { chain ->
            val request = chain.request()
            when (request.url.pathSegments.last()) {
                "manifest.json" -> reply(request, """{"id":"fixture"}""")
                "search" -> reply(request, """{"tracks":[
                    {"id":"stereo","title":"L'ete","artist":"Jamie and Co","album":"Studio Release","duration":240},
                    {"id":"mix","title":"L'ete","artist":"Jamie and Co","album":"Studio Release","duration":240,"atmos":true}
                ]}""")
                "mix", "stereo" -> reply(request, """{"url":"https://media.example/tone.flac","codec":"flac"}""")
                else -> error("Unexpected request")
            }
        })
        val fallback = addon.findCatalog(listOf("https://first.example"), song, preferSurround = true) {
            selected += it.trackId
            !it.stream.surround
        }
        assertEquals(listOf("mix", "stereo"), selected)
        assertEquals("stereo", fallback?.trackId)
    }

    private fun reply(request: Request, text: String, code: Int = 200): Response = Response.Builder().request(request)
        .protocol(Protocol.HTTP_1_1).code(code).message("Fixture").body(text.toResponseBody("application/json".toMediaType())).build()
}
