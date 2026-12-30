package com.prism.music.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatConfig
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatSupport
import androidx.media3.exoplayer.audio.AudioOutputProvider.OutputConfig
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import com.prism.music.data.prefs.SurroundMode
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Sits after the normal PCM chain. Prism's effects, timing and visualizer still see PCM. */
@UnstableApi
internal class SurroundAudioOutputProvider(
    context: Context,
    private val mode: () -> SurroundMode,
    private val failed: () -> Boolean,
    private val onFailure: () -> Unit,
) : ForwardingAudioOutputProvider(AudioTrackAudioOutputProvider.Builder(context).build()) {
    private val manager = context.getSystemService(AudioManager::class.java)

    private fun optical(): Boolean = manager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        ?.any { it.type == AudioDeviceInfo.TYPE_LINE_DIGITAL } == true

    override fun getFormatSupport(formatConfig: FormatConfig): FormatSupport {
        val support = super.getFormatSupport(formatConfig)
        val mime = formatConfig.format.sampleMimeType
        // Optical can carry AC-3, but not Dolby Digital Plus / JOC. Let the device decode
        // those formats so a real six-channel mix can be repacked for this receiver.
        if (mode() != SurroundMode.ORIGINAL &&
            (mime == MimeTypes.AUDIO_E_AC3 || mime == MimeTypes.AUDIO_E_AC3_JOC) && optical()
        ) return FormatSupport.UNSUPPORTED
        return support
    }

    private fun supportsAc3(config: OutputConfig): Boolean {
        if (Build.VERSION.SDK_INT < 29 || config.isTunneling || config.isOffload) return false
        val devices = manager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) ?: return false
        var digital = false
        for (device in devices) {
            when (device.type) {
                AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC,
                AudioDeviceInfo.TYPE_HDMI_EARC -> digital = true
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> Unit
                else -> return false
            }
        }
        if (!digital) return false
        val format = AudioFormat.Builder().setSampleRate(SurroundPcm.RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1).setEncoding(AudioFormat.ENCODING_AC3).build()
        return AudioTrack.isDirectPlaybackSupported(format, config.audioAttributes.audioAttributesV21.audioAttributes)
    }

    override fun getAudioOutput(config: OutputConfig): AudioOutput {
        val selected = mode()
        val channels = Integer.bitCount(config.channelMask)
        val pcm = config.encoding == C.ENCODING_PCM_16BIT || config.encoding == C.ENCODING_PCM_FLOAT
        val convert = selected != SurroundMode.ORIGINAL && !failed() && pcm && config.sampleRate in 32000..192000 &&
            (channels == 6 || (channels == 2 && selected.upmix))
        if (convert && runCatching { supportsAc3(config) }.getOrDefault(false)) {
            val converted = createEncoded(config, channels)
            if (converted != null) {
                SurroundStatus.report(if (channels == 2) SurroundOutput.UPMIX_51 else SurroundOutput.SURROUND_51)
                return converted
            }
        }
        val output = super.getAudioOutput(config)
        SurroundStatus.report(when (config.encoding) {
            C.ENCODING_AC3 -> SurroundOutput.DIRECT_AC3
            C.ENCODING_E_AC3 -> SurroundOutput.DIRECT_EAC3
            C.ENCODING_E_AC3_JOC -> SurroundOutput.DIRECT_ATMOS
            else -> if (selected != SurroundMode.ORIGINAL && channels <= 2) SurroundOutput.STEREO_FALLBACK
                else SurroundOutput.ORIGINAL
        })
        return output
    }

    private fun createEncoded(config: OutputConfig, channels: Int): AudioOutput? {
        val encoder = try { Ac3Encoder() } catch (_: LinkageError) { return null }
            catch (_: IllegalStateException) { return null }
        var track: AudioOutput? = null
        try {
            val encoded = config.buildUpon().setEncoding(C.ENCODING_AC3)
                .setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1).setSampleRate(SurroundPcm.RATE)
                .setUsePlaybackParameters(false).setBufferSize(PACKET_BYTES * 24).build()
            track = super.getAudioOutput(encoded)
            return EncodedOutput(track, encoder, SurroundPcm(config.sampleRate, channels,
                config.encoding == C.ENCODING_PCM_FLOAT), onFailure)
        } catch (_: Exception) {
            encoder.close()
            track?.release()
            return null
        }
    }
}

private const val PACKET_BYTES = 1792 // 448 kbit/s, 1536 samples at 48 kHz

/** Nonblocking adapter. Hold a partially written packet, never re-encode a retried buffer. */
@UnstableApi
internal class EncodedOutput(
    output: AudioOutput,
    private val encoder: SurroundEncoder,
    private val mixer: SurroundPcm,
    private val onFailure: () -> Unit,
) : ForwardingAudioOutput(output) {
    private val block = ByteBuffer.allocateDirect(SurroundPcm.BLOCK * SurroundPcm.FRAME_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    private val packet = ByteBuffer.allocateDirect(4096).apply { limit(0) }
    private var packetTimeUs = 0L
    private var stopped = false
    private var ending = false
    private var tailBytes = 0
    private var submitted = 0L
    private var resetFailed = false

    // Media3 counts the processed PCM input frames. The hardware clock is in microseconds.
    override fun getSampleRate() = mixer.rate
    override fun getBufferSizeInFrames(): Long = 24L * SurroundPcm.BLOCK * mixer.rate / SurroundPcm.RATE

    override fun setVolume(volume: Float) {
        // Compressed AudioTracks may ignore gain. Apply the player's volume before encoding.
        mixer.volume = volume.coerceIn(0f, 1f)
    }

    override fun getPositionUs(): Long {
        // Media3 polls for pending data after stop(). Finish any partial nonblocking writes
        // here if the hardware queue was full on the first attempt.
        if (ending && !stopped) finish()
        val position = super.getPositionUs()
        if (stopped && position >= submitted * 32_000L - 50L)
            return (mixer.inputFrames * 1_000_000L + mixer.rate - 1) / mixer.rate
        return (position - 5_334L).coerceAtLeast(0L) // 256 samples of AC-3 analysis overlap
    }

    private fun encode(timeUs: Long) {
        packet.clear()
        val size = encoder.encode(block, packet)
        if (size != PACKET_BYTES) throw AudioOutput.WriteException(AudioTrack.ERROR_INVALID_OPERATION, true)
        packet.limit(size)
        packetTimeUs = timeUs
        block.clear()
    }

    private fun drain(): Boolean {
        if (!packet.hasRemaining()) return true
        if (!super.write(packet, 1, packetTimeUs)) return false
        submitted++
        return true
    }

    override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
        try {
            if (resetFailed) throw AudioOutput.WriteException(AudioTrack.ERROR_INVALID_OPERATION, true)
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            while (true) {
                if (!drain()) return !buffer.hasRemaining()
                val start = buffer.position()
                mixer.fill(buffer, block)
                if (block.hasRemaining()) {
                    if (buffer.hasRemaining() && buffer.position() == start)
                        throw AudioOutput.WriteException(AudioTrack.ERROR_BAD_VALUE, true)
                    return !buffer.hasRemaining()
                }
                encode(presentationTimeUs)
            }
        } catch (failure: AudioOutput.WriteException) {
            onFailure()
            throw failure
        }
    }

    override fun flush() {
        super.flush()
        mixer.clear()
        block.clear()
        packet.limit(0)
        submitted = 0
        stopped = false
        ending = false
        tailBytes = 0
        resetFailed = runCatching { encoder.reset() }.isFailure
    }

    override fun stop() {
        if (ending) return
        ending = true
        // No padding between gapless tracks that reuse this output.
        if (mixer.inputFrames > 0) tailBytes = block.position() + 256 * SurroundPcm.FRAME_BYTES
        finish()
    }

    private fun finish() {
        try {
            while (true) {
                if (!drain()) return
                if (tailBytes <= 0) break
                while (block.hasRemaining()) block.putFloat(0f)
                encode(C.TIME_END_OF_SOURCE)
                tailBytes -= block.capacity()
            }
        } catch (_: AudioOutput.WriteException) {
            onFailure()
        }
        stopped = true
        super.stop()
    }

    override fun release() {
        encoder.close()
        super.release()
    }
}
