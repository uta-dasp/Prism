package com.prism.music

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.prism.music.data.addon.BitChordAddon
import com.prism.music.data.model.AddonTrackId
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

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

    /** A silent 24-bit, 96 kHz WAV with enough duration to seek. */
    private fun wav(): ByteArray {
        val rate = 96_000
        val bytesPerSample = 3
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
            putShort(24)
            put("data".encodeToByteArray())
            putInt(audioBytes)
        }.array()
    }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!condition()) {
            if (SystemClock.elapsedRealtime() >= deadline) throw AssertionError("Timed out waiting for $description")
            SystemClock.sleep(80)
        }
    }

    private companion object {
        const val HOST = "https://addon.example"
    }
}
