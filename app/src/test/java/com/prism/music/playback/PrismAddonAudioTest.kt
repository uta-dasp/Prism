package com.prism.music.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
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

    @Test fun automaticUpgradeRequiresABetterObservedAudioFormat() {
        fun format(type: String, rate: Int, channelCount: Int = 2, bits: Int = C.ENCODING_INVALID) = Format.Builder()
            .setSampleMimeType(type).setSampleRate(rate).setChannelCount(channelCount).setPcmEncoding(bits).build()
        val youtube = format(MimeTypes.AUDIO_OPUS, 48_000)
        val pcm = format(MimeTypes.AUDIO_RAW, 48_000, bits = C.ENCODING_PCM_16BIT)
        val hires = format(MimeTypes.AUDIO_RAW, 96_000, bits = C.ENCODING_PCM_24BIT)
        assertTrue(isAddonAudioUpgrade(youtube, hires))
        assertTrue(isAddonAudioUpgrade(pcm, hires))
        assertTrue(isAddonAudioUpgrade(youtube, format(MimeTypes.AUDIO_FLAC, 44_100)))
        assertFalse(isAddonAudioUpgrade(pcm, pcm))
        assertFalse(isAddonAudioUpgrade(youtube, format(MimeTypes.AUDIO_AAC, 96_000)))
        assertFalse(isAddonAudioUpgrade(youtube, format(MimeTypes.AUDIO_FLAC, 96_000, channelCount = 1)))
        assertFalse(isAddonAudioUpgrade(youtube, null))
    }

    @Test fun fallbackRetainsSongIdentityAndExplicitQueuePlacement() {
        val song = Song("YtmExample1", "Track")
        val original = song.toMediaItem().withQueuedMark(true)
        val upgraded = original.withPlayingAddon(3)
        val fallback = upgraded.withAddonFallback()
        assertEquals(original.mediaId, fallback.mediaId)
        assertEquals(song, fallback.toSong())
        assertTrue(fallback.queuedMark)
        assertTrue(upgraded.playingAddon)
        assertFalse(fallback.playingAddon)
        assertEquals(original.mediaId, upgraded.mediaId)
        assertTrue(fallback.addonFallback)
        assertFalse(original.addonFallback)
        assertNotEquals(original.localConfiguration?.uri, fallback.localConfiguration?.uri)
    }

    @Test fun surroundHandoffRequiresVerifiedMultichannelAudioAndNoProtection() {
        fun format(type: String, channels: Int, sampleRate: Int = 48_000) = Format.Builder()
            .setSampleMimeType(type).setSampleRate(sampleRate).setChannelCount(channels).build()
        val original = format(MimeTypes.AUDIO_OPUS, 2)
        for (mime in listOf(MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC)) {
            val six = format(mime, 6)
            assertFalse(isAddonAudioUpgrade(original, six))
            assertTrue(isAddonAudioUpgrade(original, six, preferSurround = true, requireSurround = true))
            assertFalse(isAddonAudioUpgrade(original, format(mime, 2), preferSurround = true))
            assertFalse(isAddonAudioUpgrade(original, format(mime, 6, 32_000), preferSurround = true))
            assertFalse(isAddonAudioUpgrade(original, six.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build(), true))
        }
        val stereo = format(MimeTypes.AUDIO_FLAC, 2)
        assertTrue(isAddonAudioUpgrade(original, stereo, preferSurround = true))
        assertFalse(isAddonAudioUpgrade(original, stereo, preferSurround = true, requireSurround = true))
        assertTrue(isAddonAudioUpgrade(stereo, format(MimeTypes.AUDIO_FLAC, 6), preferSurround = true))
        assertTrue(isAddonAudioUpgrade(original, format(MimeTypes.AUDIO_AAC, 6), preferSurround = true))
        assertFalse(isAddonAudioUpgrade(original, format(MimeTypes.AUDIO_AAC, 2), preferSurround = true))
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
