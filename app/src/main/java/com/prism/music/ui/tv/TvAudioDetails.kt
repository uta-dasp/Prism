package com.prism.music.ui.tv

import com.prism.music.R
import com.prism.music.data.local.OwnFiles
import com.prism.music.data.model.Song
import com.prism.music.playback.NerdStats
import com.prism.music.tr
import com.prism.music.ui.player.codecName
import com.prism.music.ui.player.sampleRateText

/** Formats the source and the observed input for this song only. */
internal fun tvAudioDetails(song: Song, stats: NerdStats): TvAudioDetails? {
    val current = stats.takeIf { it.videoId == song.id }
    val route = current?.source?.takeUnless { it.isBlank() || it == "—" }
    val provider = current?.addonProvider?.takeIf(String::isNotBlank)
    val source = provider ?: when {
        song.isAddon -> route ?: tr(R.string.audio_addon)
        song.isRss || route == "Podcast feed" -> tr(R.string.podcast)
        song.isLocal || route.isLocalAudio() -> tr(R.string.local_files)
        route == "Downloaded" -> tr(R.string.downloaded)
        route == "Cached" -> tr(R.string.saved_while_playing)
        route == "Streaming" || route == "Live" -> tr(R.string.youtube_music_2)
        route == "Downloading" -> null
        else -> route
    }
    val quality = current?.observedAudio?.let {
        val codec = it.codec.takeIf(String::isNotBlank)?.let(::codecName)
        val depth = it.bitDepth.takeIf { bits -> bits > 0 }?.let { bits -> "$bits-bit" }
        val rate = it.sampleRate.takeIf { hz -> hz > 0 }?.let(::sampleRateText)
        val bitrate = it.bitrateKbps.takeIf { kbps -> kbps > 0 }?.let { kbps -> tr(R.string.kbps_2, kbps) }
        val resolution = depth != null || codec in setOf("PCM", "FLAC", "ALAC", "WAV", "AIFF") || bitrate == null
        if (resolution) listOfNotNull(codec, depth, rate).joinToString(" · ")
        else listOfNotNull(codec, bitrate).joinToString(" ")
    }?.takeIf(String::isNotBlank)
    return if (source == null && quality == null) null else TvAudioDetails(source, quality)
}

private fun String?.isLocalAudio(): Boolean =
    this != null && (startsWith("On this phone") || startsWith(OwnFiles.SOURCE) || endsWith("on this phone"))
