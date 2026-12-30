package com.prism.music.playback

import android.media.AudioDeviceInfo
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercise the Media3 boundary without a device clock, native library or real AudioTrack. */
@OptIn(UnstableApi::class)
class SurroundAudioOutputTest {
    private companion object {
        const val BLOCK = SurroundPcm.BLOCK
        const val PACKET = 1_792
    }

    private val encoder = FakeEncoder()
    private val track = FakeTrack()
    private var failures = 0
    private fun adapter(rate: Int = 48_000) =
        EncodedOutput(track, encoder, SurroundPcm(rate, 6, false)) { failures++ }

    private fun pcm(frames: Int) = ByteBuffer.allocateDirect(frames * 6 * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
        repeat(frames * 6) { putShort(16384) }
        flip()
    }

    @Test fun splitPcmBuffersProduceWholePacketsAndReleaseBothResources() {
        val output = adapter()
        output.setVolume(.5f)
        assertTrue(output.write(pcm(500), 1, 0L))
        assertTrue(track.writes.isEmpty())
        val rest = pcm(2 * BLOCK - 500)
        assertTrue(output.write(rest, 1, 10_416L))
        assertFalse(rest.hasRemaining())
        assertEquals(listOf(PACKET, PACKET), track.writes)
        assertEquals(2, encoder.blocks.size)
        assertEquals(.25f, encoder.blocks.first().first(), 0f)
        output.release()
        assertTrue(track.released)
        assertTrue(encoder.closed)
    }

    @Test fun finalPcmAndEncoderOverlapArePaddedOnceAtPacketBoundary() {
        val output = adapter()
        for (frames in listOf(0, 1, BLOCK - 256, BLOCK - 255, BLOCK)) {
            output.flush()
            if (frames > 0) assertTrue(output.write(pcm(frames), 1, 0L))
            output.stop()
            val expected = if (frames == 0) 0 else (frames + 256 + BLOCK - 1) / BLOCK
            assertEquals("frames=$frames", expected, encoder.blocks.size)
            assertEquals(List(expected) { PACKET }, track.writes)
            if (frames > 0) {
                assertEquals(.5f, encoder.blocks.first()[frames - 1], 0f)
                assertEquals(0f, encoder.blocks.last().last(), 0f)
            }
        }
    }

    @Test fun clockCountsInputFramesAt44100WithoutCountingFinalAc3Padding() {
        val output = adapter(rate = 44_100)
        assertEquals(44_100, output.getSampleRate())
        assertTrue(output.write(pcm(4_411), 1, 0L))
        track.clockUs = 3_000L
        assertEquals(0L, output.getPositionUs())
        track.clockUs = 32_000L
        assertEquals(26_666L, output.getPositionUs())
        output.stop()
        assertEquals(4, track.writes.size)
        track.clockUs = 128_000L
        // Media3 floors elapsed time to whole frames in its pending-data check.
        assertEquals(4_411L, output.getPositionUs() * 44_100 / 1_000_000)
    }

    @Test fun fullPcmConsumptionTransfersOwnershipEvenWhenThePacketIsPartlyWritten() {
        val output = adapter()
        track.limit = 217
        val first = pcm(BLOCK)
        assertTrue(output.write(first, 1, 20_000L))
        assertFalse(first.hasRemaining())
        track.limit = 0
        val next = pcm(BLOCK)
        assertFalse(output.write(next, 1, 52_000L))
        assertEquals(0, next.position())
        track.limit = PACKET
        assertTrue(output.write(next, 1, 52_000L))
        assertEquals(2, encoder.blocks.size)
        assertEquals(listOf(217, 0, PACKET - 217, PACKET), track.writes)
        assertEquals(listOf(1, 1, 1, 2), track.tags)
        assertEquals(track.times[0], track.times[1])
        assertEquals(track.times[0], track.times[2])
    }

    @Test fun stopRetriesBackpressuredTailBeforeStoppingTheTrack() {
        val output = adapter()
        assertTrue(output.write(pcm(BLOCK + 200), 1, 0L))
        track.limit = 0
        output.stop()
        assertFalse(track.stopped)
        track.limit = PACKET
        track.clockUs = 32_000L
        output.getPositionUs()
        assertTrue(track.stopped)
        assertEquals(2, encoder.blocks.size)
        assertEquals(listOf(PACKET, PACKET), track.writes.filter { it > 0 })
        assertEquals(2, track.tags.last())
    }

    @Test fun flushDiscardsBothAnUnsentPacketAndAnUnfinishedPcmBlock() {
        val output = adapter()
        track.limit = 18
        assertTrue(output.write(pcm(BLOCK), 1, 0L))
        output.flush()
        track.limit = PACKET
        assertTrue(output.write(pcm(BLOCK - 1), 1, 0L))
        assertTrue(track.writes.isEmpty())
        output.flush()
        assertTrue(output.write(pcm(1), 1, 0L))
        assertTrue(track.writes.isEmpty())
        assertTrue(output.write(pcm(BLOCK - 1), 1, 20L))
        assertEquals(listOf(PACKET), track.writes)
        assertEquals(2, encoder.resets)
        assertEquals(0, failures)
    }

    @Test fun firstTrackErrorIsReportedAndPropagated() {
        val output = adapter()
        val error = AudioOutput.WriteException(-6, true)
        track.error = error
        assertSame(error, assertThrows(AudioOutput.WriteException::class.java) { output.write(pcm(BLOCK), 1, 0L) })
        assertEquals(1, failures)
    }

    @Test fun shortEncoderOutputNeverReachesHardware() {
        val output = adapter()
        encoder.size = PACKET - 1
        assertThrows(AudioOutput.WriteException::class.java) { output.write(pcm(BLOCK), 1, 0L) }
        assertEquals(1, failures)
        assertTrue(track.writes.isEmpty())
    }

    @Test fun failedEncoderResetCannotWriteStaleAudioAndNextFlushRecovers() {
        val output = adapter()
        encoder.failReset = true
        output.flush()
        assertThrows(AudioOutput.WriteException::class.java) { output.write(pcm(BLOCK), 1, 0L) }
        assertTrue(track.writes.isEmpty())
        assertEquals(1, failures)
        encoder.failReset = false
        output.flush()
        assertTrue(output.write(pcm(BLOCK), 1, 0L))
        assertEquals(listOf(PACKET), track.writes)
    }

    private class FakeEncoder : SurroundEncoder {
        val blocks = mutableListOf<FloatArray>()
        var size = PACKET
        var resets = 0
        var closed = false
        var failReset = false

        override fun encode(input: ByteBuffer, output: ByteBuffer): Int {
            // Capture the left channel and tag each packet using absolute offsets, as JNI would.
            blocks += FloatArray(BLOCK) { input.getFloat(it * SurroundPcm.FRAME_BYTES) }
            repeat(size) { output.put(it, blocks.size.toByte()) }
            return size
        }

        override fun reset() {
            check(!failReset)
            resets++
            blocks.clear()
        }
        override fun close() { closed = true }
    }

    private class FakeTrack : AudioOutput {
        val writes = mutableListOf<Int>()
        val tags = mutableListOf<Int>()
        val times = mutableListOf<Long>()
        var limit = PACKET
        var clockUs = 0L
        var stopped = false
        var released = false
        var error: AudioOutput.WriteException? = null

        override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
            error?.let { throw it }
            assertFalse(stopped)
            assertEquals(1, encodedAccessUnitCount)
            tags += buffer.get(buffer.position()).toInt()
            times += presentationTimeUs
            val count = minOf(limit, buffer.remaining())
            writes += count
            buffer.position(buffer.position() + count)
            return !buffer.hasRemaining()
        }

        override fun flush() {
            writes.clear()
            tags.clear()
            times.clear()
            clockUs = 0
            stopped = false
        }

        override fun stop() { stopped = true }
        override fun release() { released = true }
        override fun getPositionUs() = clockUs
        override fun getSampleRate() = 48_000
        override fun getBufferSizeInFrames() = 24L * BLOCK
        override fun play() = Unit
        override fun pause() = Unit
        override fun isStalled() = false
        override fun isOffloadedPlayback() = false
        override fun getAudioSessionId() = 42
        override fun getPlaybackParameters() = PlaybackParameters.DEFAULT
        override fun setPlaybackParameters(playbackParams: PlaybackParameters) = Unit
        override fun setVolume(volume: Float) = Unit
        override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) = Unit
        override fun setOffloadEndOfStream() = Unit
        override fun attachAuxEffect(effectId: Int) = Unit
        override fun setAuxEffectSendLevel(level: Float) = Unit
        override fun setPreferredDevice(preferredDevice: AudioDeviceInfo?) = Unit
        override fun addListener(listener: AudioOutput.Listener) = Unit
        override fun removeListener(listener: AudioOutput.Listener) = Unit
    }
}
