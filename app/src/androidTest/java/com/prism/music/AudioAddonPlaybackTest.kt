package com.prism.music

import android.os.SystemClock
import androidx.media3.common.Timeline
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.prism.music.data.addon.BitChordAddon
import com.prism.music.data.model.AddonTrackId
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.InterruptedIOException

@RunWith(AndroidJUnit4::class)
class AudioAddonPlaybackTest {
    @Test fun aCatalogTrackPlaysAndSeeksThroughTheAddon() {
        val c = Fixture.container
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val manifest = BitChordAddon.manifestUrl(HOST)
        val search = "$HOST/search"
        val stream = "$HOST/stream/test-tone"
        val media = "https://media.addon.example/test.wav"
        fun serve(url: String, type: String, bytes: ByteArray) {
            RecordedNetwork.byteAnswers[url] = ByteAnswer(type, bytes)
        }
        fun json(url: String, body: String) = serve(url, "application/json", body.encodeToByteArray())
        json(manifest, """{"id":"test-audio","name":"Test Audio","resources":["search","stream"]}""")
        json(search, """{"tracks":[{"id":"test-tone","title":"Test Tone","artist":"Test Artist","duration":16}]}""")
        json(stream, """{"url":"$media","codec":"pcm","container":"wav","manifest":"none","encrypted":false}""")
        serve(media, "audio/wav", wav())
        val youtubeRequests = CopyOnWriteArrayList<String>()
        val previousAnswer = RecordedNetwork.answering
        RecordedNetwork.answering = { url, body ->
            if (url.contains("youtube.com/")) youtubeRequests.add("$url\n$body")
            previousAnswer?.invoke(url, body)
        }

        try {
            Fixture.ready()
            c.settings.setAudioAddonManifest(manifest)
            val track = runBlocking {
                withTimeout(10_000) { c.settings.flow.first { manifest in it.audioAddonManifests } }
                assertEquals("Test Audio", c.audioAddon.inspect(manifest).name)
                c.audioAddon.search(manifest, "Test Tone").single()
            }
            val song = Song(
                id = AddonTrackId.create(manifest, track.id),
                title = track.title,
                artists = track.artists.map { ArtistRef(it, null) },
                durationSec = track.durationSec,
            )
            Fixture.launch().use {
                instrumentation.runOnMainSync { c.player.playSingle(song) }
                fun position(): Long {
                    var ms = 0L
                    instrumentation.runOnMainSync { ms = c.player.position }
                    return ms
                }
                await("add-on plays") { c.player.isPlaying.value && position() > 250 }
                assertEquals(song.id, c.player.currentSong.value?.id)
                instrumentation.runOnMainSync { c.player.seekTo(8_000) }
                await("add-on seeks") { c.player.isPlaying.value && position() >= 8_000 }
                val requests = RecordedNetwork.asked.filter { it.url.host.endsWith(".addon.example") || it.url.host == "addon.example" }
                assertNotNull(requests.firstOrNull { it.url.toString().startsWith(search) && it.url.queryParameter("q") == "Test Tone" })
                assertNotNull(requests.firstOrNull { it.url.toString().startsWith(stream) })
                assertNotNull(requests.firstOrNull { it.url.toString() == media })
                for (request in requests) {
                    assertNull(request.header("Cookie"))
                    assertNull(request.header("Authorization"))
                }
                assertFalse("add-on track ID was sent to YouTube", youtubeRequests.any { song.id in it })
            }
        } finally {
            instrumentation.runOnMainSync { c.player.stop() }
            c.settings.setAudioAddonManifest("", replacing = manifest)
            listOf(manifest, search, stream, media).forEach(RecordedNetwork.byteAnswers::remove)
            RecordedNetwork.asked.clear()
            RecordedNetwork.answering = previousAnswer
        }
    }

    @Test fun youtubeStartsWithoutWaitingAndTheMatchingAddonCanTakeOver() {
        val c = Fixture.container
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val catalog = "https://studio.addon.example"
        val manifest = BitChordAddon.manifestUrl(catalog)
        val search = "$catalog/search"
        val preferred = "https://preferred.addon.example"
        val preferredManifest = BitChordAddon.manifestUrl(preferred)
        val preferredSearch = "$preferred/search"
        val artist = "Fixture Artist"
        val provider = "Fixture Studio"
        // Home can open a song without a duration in the YouTube Music row. The WAV still measures 16 s.
        val matched = Song("addonOkay01", "Studio Recording", listOf(ArtistRef(artist)))
        val refused = Song("addonFail02", "Refused Recording", listOf(ArtistRef(artist)), durationSec = 16)
        val unreadable = Song("addonData03", "Unreadable Recording", listOf(ArtistRef(artist)), durationSec = 16)
        val disabled = Song("addonPref04", "Preference Disabled", listOf(ArtistRef(artist)), durationSec = 16)
        val equivalent = Song("addonSame05", "Same Resolution", listOf(ArtistRef(artist)), durationSec = 16)
        val tracks = listOf(matched, refused, unreadable, equivalent, disabled)
        val addonMedia = "https://media.addon.example"
        val preferredAudio = "$addonMedia/preferred.wav"
        val youtubeMedia = "https://rr1---sn-test.googlevideo.com/videoplayback"
        val originalAnswer = RecordedNetwork.answering
        val previousAutoplay = c.settings.current.autoplay
        val previousPreference = c.settings.current.preferAudioAddons
        val previousDiagnostics = c.settings.current.audioDiagnostics
        val usedUrls = mutableListOf<String>()
        val fallbackAudio = wav(rate = 48_000, bytesPerSample = 2)
        val lookupEntered = CountDownLatch(1)
        val releaseLookup = CountDownLatch(1)
        val releaseAddonAudio = CountDownLatch(1)
        fun serve(url: String, type: String, body: ByteArray, code: Int = 200) {
            RecordedNetwork.byteAnswers[url] = ByteAnswer(type, body, code)
            usedUrls.add(url)
        }
        fun json(url: String, body: String) = serve(url, "application/json", body.encodeToByteArray())
        fun streamUrl(id: String) = "$youtubeMedia?id=o-$id&itag=251&expire=9999999999&clen=${fallbackAudio.size}&c=VISIONOS"

        json(manifest, """{"id":"fixture-studio","name":"$provider","resources":["search","stream"]}""")
        val rows = tracks.mapIndexed { i, song ->
            """{"id":"take$i","title":"${song.title}","artist":"$artist","duration":16}"""
        }
        json(search, """{"tracks":[${rows.joinToString(",")}]}""")
        json(preferredManifest, """{"id":"preferred-studio","name":"First Studio","resources":["search","stream"]}""")
        json(preferredSearch, """{"tracks":[${rows.first()}]}""")
        json("$preferred/stream/take0", """{"url":"$preferredAudio","codec":"pcm","container":"wav"}""")
        serve(preferredAudio, "audio/wav", fallbackAudio)
        tracks.forEachIndexed { i, song ->
            json("$catalog/stream/take$i", """{"url":"$addonMedia/take$i.wav","codec":"pcm","container":"wav"}""")
            serve("$youtubeMedia?id=o-${song.id}", "audio/wav", fallbackAudio)
        }
        val upgradedAudio = "$addonMedia/take0.wav"
        RecordedNetwork.byteAnswers[upgradedAudio] = bufferedPrefix(wav(), releaseAddonAudio)
        usedUrls += upgradedAudio
        serve("$addonMedia/take1.wav", "text/plain", byteArrayOf(), code = 404)
        serve("$addonMedia/take2.wav", "audio/wav", "invalid WAV data".encodeToByteArray())
        serve("$addonMedia/take3.wav", "audio/wav", fallbackAudio)
        serve("$addonMedia/take4.wav", "audio/wav", wav())
        RecordedNetwork.answering = { url, body ->
            if (url.startsWith(preferredSearch) && url.contains("Studio")) {
                lookupEntered.countDown()
                releaseLookup.await(5, TimeUnit.SECONDS)
            }
            val song = tracks.firstOrNull { url.substringBefore('?').endsWith("/player") && body.contains(it.id) }
            if (song == null) originalAnswer?.invoke(url, body)
            else """{"playabilityStatus":{"status":"OK"},"streamingData":{"expiresInSeconds":"21600","adaptiveFormats":
                [{"itag":251,"mimeType":"audio/webm; codecs=\"opus\"","url":"${streamUrl(song.id)}","averageBitrate":"768000",
                "contentLength":"${fallbackAudio.size}","approxDurationMs":"16000"}]},
                "videoDetails":{"videoId":"${song.id}","lengthSeconds":"16"}}"""
        }
        try {
            Fixture.ready()
            c.settings.setAutoplay(false)
            c.settings.setAudioDiagnostics(true)
            c.settings.setAudioAddonManifest(preferredManifest)
            c.settings.setAudioAddonManifest(manifest)
            runBlocking {
                withTimeout(10_000) {
                    c.settings.flow.first {
                        preferredManifest in it.audioAddonManifests && manifest in it.audioAddonManifests &&
                            !it.autoplay && it.audioDiagnostics
                    }
                }
            }
            assertTrue(c.settings.current.preferAudioAddons)
            val order = c.settings.current.audioAddonManifests
            assertTrue(order.indexOf(preferredManifest) < order.indexOf(manifest))
            Fixture.launch().use {
                fun position(): Long {
                    var ms = 0L
                    instrumentation.runOnMainSync { ms = c.player.position }
                    return ms
                }
                fun plays(song: Song, rate: Int, depth: Int, expectedProvider: String?): Boolean {
                    val stats = c.nerdStats.value
                    val audio = stats.observedAudio
                    return c.player.currentSong.value?.id == song.id && c.player.isPlaying.value &&
                        stats.videoId == song.id && audio != null && audio.sampleRate == rate && audio.bitDepth == depth &&
                        stats.addonProvider == expectedProvider
                }
                for ((index, song) in tracks.withIndex()) {
                    if (song == disabled) {
                        c.settings.setPreferAudioAddons(false)
                        runBlocking { withTimeout(10_000) { c.settings.flow.first { !it.preferAudioAddons } } }
                    }
                    instrumentation.runOnMainSync { c.player.playSingle(song) }
                    if (song == matched) assertTrue("The add-on lookup did not start", lookupEntered.await(15, TimeUnit.SECONDS))
                    await("${song.title} to start from YouTube Music") { plays(song, 48_000, 16, null) }
                    if (song == matched) {
                        val startedAt = position()
                        // Keep the first response pending beyond the old 1.65 s per-provider deadline.
                        val releaseAt = SystemClock.elapsedRealtime() + 1_800
                        await("YouTube Music to continue while the provider responds slowly") {
                            SystemClock.elapsedRealtime() >= releaseAt && plays(song, 48_000, 16, null) && position() >= startedAt + 1_250
                        }
                        assertFalse("The first provider's audio was fetched before releasing its search",
                            RecordedNetwork.asked.any { it.url.toString() == preferredAudio })
                        val before = position()
                        releaseLookup.countDown()
                        await("the add-on to take over Studio Recording", diagnostics = {
                            "source=${c.nerdStats.value.source}, input=${c.nerdStats.value.observedAudio}, " +
                                "position=${position()}, add-on requests=${RecordedNetwork.asked.filter { it.url.host.endsWith(".addon.example") }.map { it.url.encodedPath }}"
                        }) { plays(song, 96_000, 24, provider) }
                        releaseAddonAudio.countDown()
                        val requests = RecordedNetwork.asked.toList()
                        val firstAudio = requests.indexOfFirst { it.url.toString() == preferredAudio }
                        val nextSearch = requests.indexOfFirst { it.url.toString().startsWith(search) }
                        assertTrue("The next provider was searched before the first provider's audio was checked",
                            firstAudio >= 0 && nextSearch > firstAudio)
                        assertTrue("The switch reset the song position", position() >= before - 500)
                        assertEquals(0, c.player.currentSong.value?.durationSec)
                        var visitedSong = false
                        var originalUri: String? = null
                        var refreshedUri: String? = null
                        val refreshAt = position()
                        instrumentation.runOnMainSync {
                            val active = c.player.player
                            originalUri = active?.currentMediaItem?.localConfiguration?.uri?.toString()
                            c.player.refreshCovers { candidate ->
                                (candidate.id == song.id).also { if (it) visitedSong = true }
                            }
                            refreshedUri = active?.currentMediaItem?.localConfiguration?.uri?.toString()
                        }
                        assertTrue("The cover refresh did not reach the current song", visitedSong)
                        assertNotNull(originalUri)
                        assertEquals("Refreshing metadata replaced the selected audio source", originalUri, refreshedUri)
                        await("the upgraded audio to continue after a cover refresh") {
                            plays(song, 96_000, 24, provider) && position() >= refreshAt + 200
                        }
                        await("the upgraded track's default start to return to the beginning") {
                            var defaultPositionMs = -1L
                            instrumentation.runOnMainSync {
                                c.player.player?.let { active ->
                                    defaultPositionMs = active.currentTimeline
                                        .getWindow(active.currentMediaItemIndex, Timeline.Window()).defaultPositionMs
                                }
                            }
                            defaultPositionMs == 0L
                        }
                        instrumentation.runOnMainSync { c.player.player?.seekToDefaultPosition() }
                        await("the upgraded track to restart from the beginning") {
                            plays(song, 96_000, 24, provider) && position() < 2_000
                        }
                    } else if (song != disabled) {
                        await("an add-on response for ${song.title}") {
                            RecordedNetwork.asked.any { it.url.toString() == "$addonMedia/take$index.wav" }
                        }
                        val before = position()
                        await("YouTube Music to continue playing ${song.title}") {
                            plays(song, 48_000, 16, null) && position() > before + 700
                        }
                    }
                    val requests = RecordedNetwork.asked.toList()
                    assertEquals(song != disabled, requests.any { it.url.toString() == "$addonMedia/take$index.wav" })
                    assertTrue(requests.any { it.url.host.endsWith("googlevideo.com") && it.url.queryParameter("id") == "o-${song.id}" })
                }
            }
        } finally {
            releaseLookup.countDown()
            releaseAddonAudio.countDown()
            instrumentation.runOnMainSync { c.player.stop() }
            c.settings.setAutoplay(previousAutoplay)
            c.settings.setAudioDiagnostics(previousDiagnostics)
            c.settings.setPreferAudioAddons(previousPreference)
            c.settings.setAudioAddonManifest("", replacing = preferredManifest)
            c.settings.setAudioAddonManifest("", replacing = manifest)
            usedUrls.forEach(RecordedNetwork.byteAnswers::remove)
            RecordedNetwork.asked.clear()
            RecordedNetwork.answering = originalAnswer
        }
    }

    /** Each range starts with over 1.2 s of this WAV, below Media3's default 1 MiB progress interval. */
    private fun bufferedPrefix(bytes: ByteArray, resume: CountDownLatch): ByteAnswer = object : ByteAnswer("audio/wav", bytes) {
        override fun respond(request: Request): Response {
            val response = super.respond(request)
            val body = response.body ?: return response
            val gatedSource = object : ForwardingSource(body.source()) {
                private var available = 512L * 1024

                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (available == 0L) {
                        try {
                            if (!resume.await(10, TimeUnit.SECONDS)) throw InterruptedIOException("Fixture audio remained paused")
                        } catch (interrupted: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw InterruptedIOException("Fixture audio was canceled").apply { initCause(interrupted) }
                        }
                        return super.read(sink, byteCount)
                    }
                    return super.read(sink, minOf(available, byteCount)).also { if (it > 0) available -= it }
                }
            }.buffer()
            return response.newBuilder().body(object : ResponseBody() {
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                override fun source() = gatedSource
            }).build()
        }
    }

    /** A silent WAV with enough duration to seek. */
    private fun wav(rate: Int = 96_000, bytesPerSample: Int = 3): ByteArray {
        val audioBytes = rate * bytesPerSample * 16
        return ByteBuffer.allocate(44 + audioBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".encodeToByteArray())
            putInt(36 + audioBytes)
            put("WAVEfmt ".encodeToByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(rate)
            putInt(rate * bytesPerSample)
            putShort(bytesPerSample.toShort())
            putShort((8 * bytesPerSample).toShort())
            put("data".encodeToByteArray())
            putInt(audioBytes)
        }.array()
    }

    private fun await(description: String, diagnostics: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!condition()) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                val detail = diagnostics()
                throw AssertionError("Timed out waiting for $description" + if (detail.isBlank()) "" else "\n$detail")
            }
            SystemClock.sleep(80)
        }
    }

    private companion object {
        const val HOST = "https://addon.example"
    }
}
