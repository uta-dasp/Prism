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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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

    private class ProbeSource : DataSource {
        var opens = 0
        private var current: Uri? = null

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            opens++
            current = dataSpec.uri
            return 0L
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int) = -1

        override fun getUri(): Uri? = current

        override fun close() {
            current = null
        }
    }
}
