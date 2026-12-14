package com.prism.music.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.prism.music.data.model.AddonTrackId
import com.prism.music.data.model.Song
import com.prism.music.data.podcast.RssOrSongSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PrismAddonAudioTest {
    private val manifest = "https://addon.example/catalog/manifest.json"
    private val otherManifest = "https://addon.example/other/manifest.json"

    @Test fun savedTrackKeepsItsOriginalAddonAndOpaqueTrackId() {
        val trackId = "recording/곡?one=two"
        val id = AddonTrackId.create(manifest, trackId)
        val song = Song(id, "Track")
        assertTrue(song.isAddon)
        assertNotEquals(id, AddonTrackId.create(otherManifest, trackId))
        assertFalse(id.contains("addon.example"))
        val item = song.toMediaItem(videoId = "otherVideo")
        val restored = item.toSong()!!
        assertEquals(song, restored)
        assertEquals(id, item.localConfiguration!!.uri.lastPathSegment)
        assertNull(item.videoModeId)
        val ref = AddonTrackId.parse(restored.id)!!
        assertEquals(trackId, ref.trackId)
        assertTrue(ref.belongsTo(manifest))
        assertFalse(ref.belongsTo(otherManifest))
    }

    @Test fun plainAndMalformedAddonIdsStayInSeparateTransports() {
        val songs = ProbeSource()
        val rss = ProbeSource()
        val addon = ProbeSource()
        var addonSources = 0
        val output = RssOrSongSource(rss, songs) { addonSources++; addon }

        fun open(id: String) {
            val uri = Uri.Builder().scheme("prism").authority("audio").appendPath(id).build()
            output.open(DataSpec(uri))
            assertEquals(uri, output.getUri())
            output.close()
            assertNull(output.getUri())
        }

        open("youtube123")
        open("rss:episode")
        assertEquals(0, addonSources)
        open(AddonTrackId.create(manifest, "track"))
        open("addon:invalid")

        assertNull(AddonTrackId.parse("addon:invalid"))
        assertEquals(1, songs.opens)
        assertEquals(1, rss.opens)
        assertEquals(1, addonSources)
        assertEquals(2, addon.opens)
    }

    @Test fun preferredAudioUsesTheAddonBeforeYoutubeAndKeepsItsBytesAcrossSeeks() {
        val addon = ProbeSource(length = 16)
        val youtube = ProbeSource(length = 32)
        val sourceUri = Uri.parse("https://audio.example/signed.wav")
        var lookups = 0
        var name: String? = null
        val audio = PreferredAddonAudioSource("YtmExample1", youtube, {
            lookups++
            PreferredAddonAudioSource.Candidate(addon, sourceUri, "Test provider")
        }, { name = it.name })
        val primary = audioRequest()

        assertEquals(16L, audio.open(primary))
        assertEquals("Test provider", name)
        assertEquals(sourceUri, addon.request?.uri)
        assertNull(addon.request?.key)
        audio.close()
        assertEquals(16L, audio.open(primary.buildUpon().setPosition(5).build()))
        assertEquals(5L, addon.request?.position)

        addon.failRead = true
        val error = assertThrows(AddonAudioReadException::class.java) { audio.read(ByteArray(1), 0, 1) }
        assertEquals("YtmExample1", error.songId)
        assertEquals(1, lookups)
        assertEquals(0, youtube.opens)
        audio.close()
    }

    @Test fun missingOrUnreachableAddonOpensTheOriginalYoutubeSource() {
        val addon = ProbeSource(failOpen = true)
        val sourceUri = Uri.parse("https://audio.example/unavailable.wav")
        for (candidate in listOf(null, PreferredAddonAudioSource.Candidate(addon, sourceUri, "Offline provider"))) {
            val youtube = ProbeSource(length = 32)
            val audio = PreferredAddonAudioSource("YtmExample1", youtube, { candidate }, {
                throw AssertionError("Unreachable source was selected")
            })
            val request = audioRequest()
            assertEquals(32L, audio.open(request))
            assertEquals(request, youtube.request)
            audio.close()
            assertEquals(32L, audio.open(request.buildUpon().setPosition(5).build()))
            assertEquals("YtmExample1", youtube.request?.key)
            audio.close()
        }
        assertEquals(1, addon.opens)
        assertNull(addon.getUri())
    }

    @Test fun fallbackRetainsSongIdentityAndExplicitQueuePlacement() {
        val song = Song("YtmExample1", "Track")
        val original = song.toMediaItem().withQueuedMark(true)
        val fallback = original.withAddonFallback()
        assertEquals(original.mediaId, fallback.mediaId)
        assertEquals(song, fallback.toSong())
        assertTrue(fallback.queuedMark)
        assertTrue(fallback.addonFallback)
        assertFalse(original.addonFallback)
        assertNotEquals(original.localConfiguration?.uri, fallback.localConfiguration?.uri)
    }

    private fun audioRequest(): DataSpec = DataSpec.Builder()
        .setUri("prism://audio/YtmExample1")
        .setKey("YtmExample1")
        .build()

    private class ProbeSource(private val length: Long = 0, private val failOpen: Boolean = false) : DataSource {
        var opens = 0
        var request: DataSpec? = null
        var failRead = false
        private var current: Uri? = null

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            opens++
            request = dataSpec
            current = dataSpec.uri
            if (failOpen) throw IOException("Unavailable")
            return length
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (failRead) throw IOException("Interrupted")
            return -1
        }

        override fun getUri(): Uri? = current

        override fun close() {
            current = null
        }
    }
}
