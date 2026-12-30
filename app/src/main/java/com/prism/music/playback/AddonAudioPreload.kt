package com.prism.music.playback

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.source.FilteringMediaSource
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.source.preload.PreloadException
import androidx.media3.exoplayer.source.preload.PreloadMediaSource
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.extractor.DefaultExtractorsFactory
import com.prism.music.data.addon.traceAddonPlayback
import kotlinx.coroutines.CompletableDeferred
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

@OptIn(UnstableApi::class)
internal class AddonAudioPreload(
    context: Context,
    player: ExoPlayer,
    loadControl: LoadControl,
    bandwidthMeter: BandwidthMeter,
    item: MediaItem,
    dataSource: DataSource.Factory,
    original: Format,
    originalDurationMs: Long,
    positionMs: Long,
    preferSurround: Boolean = false,
    requireSurround: Boolean = false,
) {
    enum class WarmResult(val description: String) {
        READY("ready"),
        FORMAT_REJECTED("input format offered no upgrade"),
        POSITION_REJECTED("duration or seekability did not match"),
        SOURCE_ERROR("media could not be prepared"),
    }

    private val handler = Handler(player.playbackLooper)
    private val ready = CompletableDeferred<WarmResult>()
    private val released = AtomicBoolean()

    // These values are both set and consumed on the main player's playback thread.
    private var selectedFormat: Format? = null
    private var seekable = false
    private var durationMs = C.TIME_UNSET
    private val trackSelector = DefaultTrackSelector(context, player.trackSelectionParameters,
        ExoTrackSelection.Factory { definitions, bandwidth, period, timeline ->
            AdaptiveTrackSelection.Factory().createTrackSelections(definitions, bandwidth, period, timeline).also { selections ->
                selectedFormat = selections.firstOrNull { it?.trackGroup?.type == C.TRACK_TYPE_AUDIO }?.selectedFormat
            }
        },
    ).apply { init({}, bandwidthMeter) }

    private val progressive = ProgressiveMediaSource.Factory(dataSource, DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true))
        .setLoadErrorHandlingPolicy(AddonAudioLoadPolicy())
        // A slow CDN can have enough audio queued before Media3's default 1 MiB notification.
        .setContinueLoadingCheckIntervalBytes(128 * 1024)

    private val candidateSource = object : WrappingMediaSource(
        FilteringMediaSource(progressive.createMediaSource(item), C.TRACK_TYPE_AUDIO),
    ) {
        private var originalTimeline: Timeline? = null
        private var useHandoffPosition = true

        override fun onChildSourceInfoRefreshed(newTimeline: Timeline) {
            originalTimeline = newTimeline
            if (!newTimeline.isEmpty) {
                val window = newTimeline.getWindow(0, Timeline.Window())
                seekable = window.isSeekable
                durationMs = window.durationMs
            }
            val timeline = if (useHandoffPosition) object : ForwardingTimeline(newTimeline) {
                override fun getWindow(windowIndex: Int, window: Timeline.Window, defaultPositionProjectionUs: Long): Timeline.Window =
                    super.getWindow(windowIndex, window, defaultPositionProjectionUs).apply { defaultPositionUs = positionMs * 1_000 }
            } else newTimeline
            super.onChildSourceInfoRefreshed(timeline)
        }

        fun restoreDefaultPosition() {
            useHandoffPosition = false
            val timeline = originalTimeline ?: return
            super.onChildSourceInfoRefreshed(timeline)
        }
    }

    val source: PreloadMediaSource = PreloadMediaSource.Factory(
        progressive,
        object : PreloadMediaSource.PreloadControl {
            override fun onSourcePrepared(mediaSource: PreloadMediaSource) = true

            override fun onTracksSelected(mediaSource: PreloadMediaSource): Boolean {
                val eligible = isAddonAudioUpgrade(original, selectedFormat, preferSurround, requireSurround)
                traceAddonPlayback {
                    val format = selectedFormat
                    "Candidate input: ${format?.sampleMimeType ?: "unknown"}, ${format?.sampleRate ?: 0} Hz, " +
                        "${format?.channelCount ?: 0} channels"
                }
                if (!eligible) ready.complete(WarmResult.FORMAT_REJECTED)
                return eligible
            }

            override fun onContinueLoadingRequested(mediaSource: PreloadMediaSource, bufferedDurationUs: Long): Boolean {
                if (bufferedDurationUs < 1_200_000) return true
                completeRange()
                return false
            }

            override fun onLoadedToTheEndOfSource(mediaSource: PreloadMediaSource) {
                completeRange()
            }

            override fun onUsedByPlayer(mediaSource: PreloadMediaSource) {
                // The playback period claims the preloaded samples after prepareSource returns.
                handler.postDelayed({
                    candidateSource.restoreDefaultPosition()
                    release()
                }, 500L)
            }

            override fun onPreloadError(error: PreloadException, mediaSource: PreloadMediaSource) {
                ready.complete(WarmResult.SOURCE_ERROR)
            }

            private fun completeRange() {
                val aligned = seekable && durationMs > positionMs + 1_200 && abs(durationMs - originalDurationMs) <= 1_750
                ready.complete(if (aligned) WarmResult.READY else WarmResult.POSITION_REJECTED)
            }
        },
        trackSelector,
        bandwidthMeter,
        Array(player.rendererCount) { player.getRenderer(it).capabilities },
        loadControl,
        player.playbackLooper,
    ).createMediaSource(candidateSource).also { it.preload(positionMs * 1_000) }

    suspend fun awaitReady(): WarmResult = ready.await()

    fun release() {
        if (!released.compareAndSet(false, true)) return
        source.releasePreloadMediaSource()
        handler.post(trackSelector::release)
    }
}

internal fun isAddonAudioUpgrade(
    original: Format,
    candidate: Format?,
    preferSurround: Boolean = false,
    requireSurround: Boolean = false,
): Boolean {
    if (candidate == null || candidate.sampleRate < 44_100 || candidate.channelCount < 1 ||
        candidate.drmInitData != null || candidate.cryptoType != C.CRYPTO_TYPE_NONE ||
        original.sampleRate <= 0 || original.channelCount < 1 || candidate.channelCount < original.channelCount) return false
    val lossless = candidate.sampleMimeType in setOf(MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_ALAC, MimeTypes.AUDIO_RAW)
    if (candidate.sampleMimeType == MimeTypes.AUDIO_RAW && candidate.pcmEncoding == C.ENCODING_PCM_8BIT) return false
    if (preferSurround && candidate.channelCount in 3..8 && candidate.channelCount > original.channelCount &&
        (lossless || candidate.sampleMimeType in SURROUND_INPUTS)) return true
    if (requireSurround || !lossless) return false
    return if (original.sampleMimeType in setOf(MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_ALAC, MimeTypes.AUDIO_RAW)) {
        candidate.sampleRate > original.sampleRate
    } else candidate.sampleRate >= minOf(original.sampleRate, 44_100)
}

private val SURROUND_INPUTS = setOf(MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC,
    MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_VORBIS)

internal class AddonAudioReadException(val songId: String, cause: IOException) : IOException("Audio add-on source failed", cause)
