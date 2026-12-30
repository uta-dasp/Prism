package com.prism.music.ui.tv

import com.prism.music.R
import com.prism.music.data.local.OwnFiles
import com.prism.music.data.model.Song
import com.prism.music.playback.NerdStats
import com.prism.music.playback.SurroundOutput
import com.prism.music.tr
import com.prism.music.ui.player.codecName
import com.prism.music.ui.player.sampleRateText

/** Show what Prism sends to Android. An Atmos source cannot tell us what the receiver decodes. */
private fun SurroundOutput.label(): String? = when (this) {
    SurroundOutput.ORIGINAL -> null
    SurroundOutput.DIRECT_AC3 -> "AC-3"
    SurroundOutput.DIRECT_EAC3 -> "E-AC-3"
    SurroundOutput.DIRECT_ATMOS -> "E-AC-3 JOC"
    SurroundOutput.SURROUND_51 -> "Dolby Digital 5.1"
    SurroundOutput.UPMIX_51 -> "Dolby Digital 5.1 · ${tr(R.string.tv_surround_upmix)}"
    SurroundOutput.STEREO_FALLBACK -> tr(R.string.tv_surround_stereo_fallback)
}

private fun tvInputCodec(codec: String): String = when (codec.substringAfterLast('/').lowercase()) {
    "ac3", "ac-3" -> "AC-3"
    "eac3", "ec-3", "e-ac-3" -> "E-AC-3"
    "eac3-joc", "ec+3", "e-ac-3-joc" -> "Dolby Atmos"
    else -> codecName(codec)
}

/** Formats the source and the observed input for this song only. */
internal fun tvAudioDetails(
    song: Song,
    stats: NerdStats,
    output: SurroundOutput = SurroundOutput.ORIGINAL,
): TvAudioDetails? {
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
        val codec = it.codec.takeIf(String::isNotBlank)?.let(::tvInputCodec)
        val depth = it.bitDepth.takeIf { bits -> bits > 0 }?.let { bits -> "$bits-bit" }
        val rate = it.sampleRate.takeIf { hz -> hz > 0 }?.let(::sampleRateText)
        val bitrate = it.bitrateKbps.takeIf { kbps -> kbps > 0 }?.let { kbps -> tr(R.string.kbps_2, kbps) }
        val resolution = depth != null || codec in setOf("PCM", "FLAC", "ALAC", "WAV", "AIFF") || bitrate == null
        val channels = it.channels.takeIf { n -> n > 2 || (n > 0 && output != SurroundOutput.ORIGINAL) }
            ?.let { n -> tr(R.string.tv_surround_channels, n) }
        if (resolution) listOfNotNull(codec, depth, rate, channels).joinToString(" · ")
        else listOfNotNull(listOfNotNull(codec, bitrate).joinToString(" "), channels).joinToString(" · ")
    }?.takeIf(String::isNotBlank)
    return if (source == null && quality == null) null
    else TvAudioDetails(source, quality, output.label().takeIf { current?.observedAudio != null })
}

private fun String?.isLocalAudio(): Boolean =
    this != null && (startsWith("On this phone") || startsWith(OwnFiles.SOURCE) || endsWith("on this phone"))
