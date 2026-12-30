package com.prism.music.data.addon

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class BitChordAddonTest {
    @Test fun readsAProgressiveTrackWithoutChangingItsIdOrSearch() = runBlocking {
        val requests = mutableListOf<Request>()
        val addon = BitChordAddon(Interceptor { chain ->
            val request = chain.request()
            requests += request
            when (request.url.pathSegments.last()) {
                "manifest.json" -> answer(request, """{
                    "id":"test.catalog","name":"Fixture","version":"1.0","resources":["search","stream"],
                    "settings":[{"key":"quality","default":"high","options":[{"value":"max"}]},
                                {"key":"apiKey","default":"ignored"},{"key":"region","default":"us"}]
                    }""")
                "search" -> answer(request, """{"tracks":[
                    {"id":"set/雪?x","title":"Night Drive","artist":"Example Artist","album":"Night","duration":242.4},
                    {"id":"${"雪".repeat(180)}","title":"Too long on disk"},
                    {"id":"..","title":"Path"},{"id":"","title":"No ID"}
                    ]}""")
                else -> answer(request, """{"url":"https://media.example/track.flac?stamp=123",
                    "format":"flac","codec":"flac","manifest":"none","encrypted":false,"bitrate":1411000}""")
            }
        })
        assertEquals(AddonManifest("test.catalog", "Fixture", "1.0"), addon.inspect(BASE))
        val song = addon.search(BASE, "Night & day").single()
        assertEquals(AddonTrack("set/雪?x", "Night Drive", listOf("Example Artist"), "Night", 242), song)
        assertEquals(AddonStream("https://media.example/track.flac?stamp=123", "audio/flac", 1411), addon.resolve(BASE, song.id))
        assertEquals("/prefix/manifest.json", requests[0].url.encodedPath)
        assertEquals("/prefix/search", requests[1].url.encodedPath)
        assertEquals("Night & day", requests[1].url.queryParameter("q"))
        assertEquals(listOf("prefix", "stream", song.id), requests[2].url.pathSegments)
        assertEquals(listOf("max", "max"), requests.drop(1).map { it.url.queryParameter("quality") })
        assertEquals("us", requests[2].url.queryParameter("region"))
        assertNull(requests[1].url.queryParameter("apiKey"))
    }

    @Test fun rejectsProtectedOrManifestAudioAndKeepsTheActualCodecType() {
        val media = "https://media.example/play"
        for (fields in listOf("\"encrypted\":true", "\"drm\":{}", "\"manifest\":\"hls\"", "\"format\":\"dash\"", "\"codec\":\"ac4\"")) {
            val error = assertThrows(AddonException::class.java) { AddonProtocol.stream("""{"url":"$media",$fields}""") }
            assertEquals(AddonError.INCOMPATIBLE, error.kind)
        }
        assertEquals("audio/mp4", AddonProtocol.stream("""{"url":"$media","codec":"alac","container":"m4a"}""").mimeType)
        assertEquals("audio/aac", AddonProtocol.stream("""{"url":"$media","codec":"aac","quality":"Lossless"}""").mimeType)
        val protected = assertThrows(AddonException::class.java) {
            AddonProtocol.manifest("""{"id":"locked","resources":["search","stream"],"bitchordAuth":"1"}""")
        }
        assertEquals(AddonError.BITCHORD_AUTH_REQUIRED, protected.kind)
        assertEquals("LOSSLESS", AddonProtocol.manifest("""{"id":"p","settings":[{"key":"quality","default":"low"}]}""").parameters["quality"])
    }

    @Test fun surroundHintIsAnOptInOnSearchAndStreamAndNeverLeaksThroughTheManifestCache() = runBlocking {
        val requests = mutableListOf<Request>()
        val addon = BitChordAddon(Interceptor { chain ->
            val request = chain.request()
            requests += request
            when (request.url.pathSegments.last()) {
                "manifest.json" -> answer(request, """{"id":"fixture","settings":[{"key":"atmos","default":"on"}]}""")
                "search" -> answer(request, """{"tracks":[{"id":"one","title":"Song","audioModes":["DOLBY_ATMOS"]}]}""")
                else -> if (request.url.queryParameter("atmos") == "auto") {
                    answer(request, """{"url":"https://media.example/song.m4a","codec":"eac3_joc","audioMode":"DOLBY_ATMOS"}""")
                } else answer(request, """{"url":"https://media.example/song.flac"}""")
            }
        })
        val track = addon.search(BASE, "Song", preferSurround = true).single()
        assertTrue(track.surround)
        assertFalse(track.alternateType)
        val expected = AddonStream("https://media.example/song.m4a", "audio/mp4", null, surround = true)
        assertEquals(expected, addon.resolve(BASE, track.id, preferSurround = true))
        assertEquals(expected, addon.resolveCancellable(BASE, track.id, preferSurround = true))
        addon.search(BASE, "Song")
        assertFalse(addon.resolve(BASE, track.id).surround)
        assertEquals(listOf(null, "auto", "auto", "auto", null, null), requests.map { it.url.queryParameter("atmos") })
    }

    @Test fun surroundStillRequiresPublicProgressiveUnprotectedAudio() {
        val media = "https://media.example/track"
        val codecs = mapOf("ac-3" to "audio/ac3", "ec-3" to "audio/eac3", "E-AC-3_JOC" to "audio/eac3-joc")
        for ((codec, mime) in codecs) {
            val body = """{"url":"$media","codec":"$codec"}"""
            assertThrows(AddonException::class.java) { AddonProtocol.stream(body) }
            val stream = AddonProtocol.stream(body, preferSurround = true)
            assertEquals(mime, stream.mimeType)
            assertTrue(stream.surround)
        }
        val flac = AddonProtocol.stream("""{"url":"$media.flac","channels":6}""", preferSurround = true)
        assertTrue(flac.surround)
        assertEquals("audio/flac", flac.mimeType)
        for (extra in listOf(""" "manifest":"dash" """, """ "encrypted":true """, """ "licenseUrl":"x" """,
            """ "format":"hls" """, """ "drm":{"enabled":true} """)) {
            assertThrows(AddonException::class.java) {
                AddonProtocol.stream("""{"url":"$media","codec":"eac3-joc",$extra}""", preferSurround = true)
            }
        }
        for (url in listOf("https://127.0.0.1/track.ac3", "$media.mpd", "$media.m3u8")) {
            assertThrows(AddonException::class.java) {
                AddonProtocol.stream("""{"url":"$url","codec":"ac3"}""", preferSurround = true)
            }
        }
    }

    @Test fun unsupportedDolbyManifestFallsBackToProgressiveButDrmNeverRetries() = runBlocking {
        val hints = mutableListOf<String?>()
        val addon = BitChordAddon(Interceptor { chain ->
            val request = chain.request()
            if (request.url.pathSegments.last() == "manifest.json") return@Interceptor answer(request, """{"id":"fixture"}""")
            val hint = request.url.queryParameter("atmos")
            hints += hint
            when {
                request.url.pathSegments.last() == "protected" -> answer(request, """{"drm":true,"manifest":"dash"}""")
                hint != null -> answer(request, """{"manifest":"dash","url":"https://media.example/song.mpd"}""")
                else -> answer(request, """{"url":"https://media.example/song.flac"}""")
            }
        })
        assertEquals("audio/flac", addon.resolveCancellable(BASE, "one", preferSurround = true).mimeType)
        assertEquals("audio/flac", addon.resolve(BASE, "one", preferSurround = true).mimeType)
        assertThrows(AddonException::class.java) { addon.resolve(BASE, "protected", preferSurround = true) }
        assertEquals(listOf("auto", null, "auto", null, "auto"), hints)
    }

    @Test fun onlyPublicHttpsAddressesAreAllowed() {
        assertEquals("https://catalog.example/prefix/manifest.json", BitChordAddon.manifestUrl(BASE))
        assertEquals("https://catalog.example/prefix/manifest.json", BitChordAddon.manifestUrl("$BASE/manifest.json/"))
        for (url in listOf("http://catalog.example", "https://user:pw@catalog.example", "https://127.0.0.1", "https://[::1]", "https://test.local", "$BASE?secret=x")) {
            val error = assertThrows(AddonException::class.java) { BitChordAddon.manifestUrl(url) }
            assertEquals(AddonError.INVALID_URL, error.kind)
        }
        assertFalse(isPublicAddress(InetAddress.getByName("100.64.0.1")))
        assertFalse(isPublicAddress(InetAddress.getByName("192.0.2.1")))
        assertFalse(isPublicAddress(InetAddress.getByName("64:ff9b::c000:201")))
        assertTrue(isPublicAddress(InetAddress.getByName("1.1.1.1")))
    }

    @Test fun mediaRedirectsAreValidatedBeforeUseAndDoNotCarryCredentials() {
        var location = "https://edge.example/audio.flac"
        val requests = mutableListOf<Request>()
        val addon = BitChordAddon(Interceptor { chain ->
            val request = chain.request()
            requests += request
            if (request.url.host == "media.example") answer(request, "", 302, location = location)
            else answer(request, "sample", mime = "audio/flac")
        })
        val request = Request.Builder().url("https://media.example/play")
            .header("Authorization", "test").header("Cookie", "test").header("Range", "bytes=4-").build()
        addon.audioHttp.newCall(request).execute().use { assertEquals(200, it.code) }
        assertEquals(listOf("media.example", "edge.example"), requests.map { it.url.host })
        assertTrue(requests.all { it.header("Authorization") == null && it.header("Cookie") == null && it.header("Range") == "bytes=4-" })

        location = "https://127.0.0.1/audio.flac"
        val refused = assertThrows(AddonException::class.java) { addon.audioHttp.newCall(request).execute().close() }
        assertEquals(AddonError.INVALID_URL, refused.kind)
        assertEquals(3, requests.size)
    }

    @Test fun configAndSearchStayBoundedAndDoNotRedirectToAnotherOrigin() = runBlocking {
        val oversized = BitChordAddon(Interceptor { answer(it.request(), " ".repeat(256 * 1024 + 1)) })
        val metadataError = assertThrows(AddonException::class.java) { runBlocking { oversized.inspect(BASE) } }
        assertEquals(AddonError.INCOMPATIBLE, metadataError.kind)

        val redirected = BitChordAddon(Interceptor { answer(it.request(), "", 302, location = "https://elsewhere.example/manifest.json") })
        val redirectError = assertThrows(AddonException::class.java) { runBlocking { redirected.inspect(BASE) } }
        assertEquals(AddonError.INCOMPATIBLE, redirectError.kind)
    }

    @Test fun cancelingTheCallerCancelsTheInFlightRequest() = runBlocking {
        val started = CountDownLatch(1)
        val canceled = CountDownLatch(1)
        val addon = BitChordAddon(Interceptor { chain ->
            started.countDown()
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
            while (!chain.call().isCanceled() && System.nanoTime() < end) Thread.sleep(10)
            if (chain.call().isCanceled()) canceled.countDown()
            throw IOException("Fixture terminated")
        })
        val request = launch(start = CoroutineStart.UNDISPATCHED) { addon.inspect(BASE) }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        request.cancelAndJoin()
        assertTrue(canceled.await(2, TimeUnit.SECONDS))
    }

    private fun answer(request: Request, text: String, code: Int = 200, mime: String = "application/json", location: String? = null): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Fixture")
            .header("Content-Type", mime).body(text.toResponseBody(mime.toMediaType()))
            .apply { location?.let { header("Location", it) } }.build()

    private companion object { const val BASE = "https://catalog.example/prefix" }
}
