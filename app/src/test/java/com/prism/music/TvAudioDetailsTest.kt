package com.prism.music

import com.prism.music.data.model.AddonTrackId
import com.prism.music.data.model.Song
import com.prism.music.playback.NerdStats
import com.prism.music.playback.ObservedAudio
import com.prism.music.ui.tv.TvAudioDetails
import com.prism.music.ui.tv.tvAudioDetails
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvAudioDetailsTest {
    private val song = Song("youtube-id", "A song")

    @Test fun providerAndQualityFollowTheCurrentTracksPlayback() {
        val played = NerdStats(
            videoId = song.id, source = "Streaming", addonProvider = "JioSaavn",
            observedAudio = ObservedAudio(codec = "mp4a.40.2", sampleRate = 44_100, bitDepth = 0, channels = 2, bitrateKbps = 256),
        )
        assertEquals(TvAudioDetails("JioSaavn", "AAC 256 kbps"), tvAudioDetails(song, played))
        assertNull(tvAudioDetails(song.copy(id = "next-id"), played))
        assertEquals(
            TvAudioDetails("YouTube Music", "Opus 160 kbps"),
            tvAudioDetails(song, played.copy(
                source = "Streaming", addonProvider = null,
                observedAudio = ObservedAudio(codec = "opus", sampleRate = 48_000, bitDepth = 0, channels = 2, bitrateKbps = 160),
            )),
        )
    }

    @Test fun waitingForInputShowsOnlyTheIdentifiedSource() {
        val loading = NerdStats(videoId = song.id, source = "Streaming", codec = "opus", streamBitrateKbps = 160)
        assertEquals(TvAudioDetails("YouTube Music", null), tvAudioDetails(song, loading))
        assertNull(tvAudioDetails(song, NerdStats(videoId = song.id)))
    }

    @Test fun savedAudioUsesInputResolution() {
        val cached = NerdStats(
            videoId = song.id, source = "Cached", streamBitrateKbps = 4608,
            observedAudio = ObservedAudio(codec = "audio/raw", sampleRate = 96_000, bitDepth = 24, channels = 2, bitrateKbps = 0),
        )
        assertEquals(TvAudioDetails("Saved while playing", "PCM · 24-bit · 96 kHz"), tvAudioDetails(song, cached))
    }

    @Test fun anExplicitAddonTrackHasNoBorrowedMetadataWhileLoading() {
        val addon = song.copy(id = AddonTrackId.create("https://music.example/manifest.json", "track"))
        val old = NerdStats(videoId = song.id, source = "Streaming", codec = "opus", sampleRate = 48_000)
        assertEquals(TvAudioDetails("Audio add-on", null), tvAudioDetails(addon, old))
    }
}
