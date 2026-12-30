package com.prism.music.playback

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SurroundPcmTest {
    private fun buffer(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())

    private fun floats(count: Int, at: (Int) -> Float) = buffer(count * 4).apply {
        repeat(count) { putFloat(at(it)) }
        flip()
    }

    /** Vary both the decoder's packets and the amount of space the encoder has left. */
    private fun render(
        mixer: SurroundPcm,
        input: ByteBuffer,
        stride: Int,
        packet: Int = Int.MAX_VALUE,
        outputFrames: Int = Int.MAX_VALUE,
    ): FloatArray {
        val size = input.remaining()
        val expected = (size / stride).toLong() * 48_000 / mixer.rate
        val out = buffer((expected.toInt() + 1) * 24)
        var consumed = 0
        while (consumed < size) {
            val frames = minOf(packet, (size - consumed) / stride)
            val end = consumed + frames * stride
            input.limit(end)
            while (input.hasRemaining()) {
                val space = minOf(outputFrames, (out.capacity() - out.position()) / 24)
                out.limit(out.position() + space * 24)
                val before = input.position() to out.position()
                mixer.fill(input, out)
                assertTrue("mixer stalled", input.position() > before.first || out.position() > before.second)
            }
            consumed = end
        }
        // An upsampled frame can still be pending when the last decoder buffer is empty.
        out.limit(out.capacity())
        mixer.fill(input, out)
        assertEquals((size / stride).toLong(), mixer.inputFrames)
        assertEquals("frame count at ${mixer.rate} Hz", expected * 24, out.position().toLong())
        out.flip()
        return FloatArray(out.remaining() / 4).also { out.asFloatBuffer().get(it) }
    }

    @Test fun countsAndSamplesAreIndependentOfBufferBoundaries() {
        val frames = 6_157
        val input = floats(frames * 2) { ((it * 31) % 257 - 128) / 128f }
        for (rate in listOf(32_000, 44_100, 48_000, 88_200, 96_000, 192_000)) {
            val contiguous = render(SurroundPcm(rate, 2, true), input, 8)
            for ((packet, capacity) in listOf(1 to 1, 113 to 17, 1024 to SurroundPcm.BLOCK)) {
                input.rewind()
                val split = render(SurroundPcm(rate, 2, true), input, 8, packet, capacity)
                assertArrayEquals("$rate Hz, packet $packet, output $capacity", contiguous, split, 0f)
            }
            input.rewind()
        }
    }

    @Test fun pcm16HasTheSameScaleAndTimingAsFloat() {
        val values = shortArrayOf(Short.MIN_VALUE, Short.MAX_VALUE, -8192, 16384, 0, 1, -1, 0)
        val count = 2 * 2_053
        val shorts = buffer(count * 2).apply {
            repeat(count) { putShort(values[it % values.size]) }
            flip()
        }
        val normalized = floats(count) { values[it % values.size] / 32768f }
        for (rate in listOf(44_100, 48_000)) {
            shorts.rewind()
            normalized.rewind()
            val actual = render(SurroundPcm(rate, 2, false), shorts, 4, 13, 47)
            val reference = render(SurroundPcm(rate, 2, true), normalized, 8)
            assertArrayEquals(reference, actual, 0f)
        }
    }

    @Test fun sixChannelSourcePreservesEachChannelIncludingLfe() {
        val values = floatArrayOf(-1f, .75f, -.5f, .25f, -.125f, .0625f)
        val signal = floats(6 * 8) { values[it % 6] }
        val direct = render(SurroundPcm(48_000, 6, true), signal, 24, 3, 1)
        assertArrayEquals(FloatArray(48) { values[it % 6] }, direct, 0f)

        val shorts = buffer(12).apply {
            for (v in values) putShort((v * 32768f).toInt().toShort())
            flip()
        }
        val attenuated = SurroundPcm(48_000, 6, false).apply { volume = .5f }
        assertArrayEquals(FloatArray(6) { values[it] * .5f }, render(attenuated, shorts, 12), 0f)
    }

    @Test fun centerAndBassStayInFrontForIdenticalStereo() {
        val samples = render(SurroundPcm(48_000, 2, true), floats(2 * 2048) { .5f }, 8)
        assertEquals(.32f, samples[0], 1e-6f)
        assertEquals(samples[0], samples[1], 0f)
        assertEquals(.275f, samples[2], 1e-6f)
        assertTrue(samples[samples.size - 3] > samples[3])
        for (frame in 0 until 2048) {
            assertEquals(0f, samples[frame * 6 + 4], 0f)
            assertEquals(0f, samples[frame * 6 + 5], 0f)
        }
    }

    @Test fun differenceSignalReachesStaggeredRearsWithNoCenterOrBass() {
        val input = floats(2 * 1100) { when (it) { 0 -> 1f; 1 -> -1f; else -> 0f } }
        val out = render(SurroundPcm(48_000, 2, true), input, 8, 19, 7)
        fun onset(ch: Int) = (0 until 1100).first { abs(out[it * 6 + ch]) > 1e-5f }
        assertEquals(0, onset(0))
        assertEquals(0, onset(1))
        assertEquals(624, onset(4))
        assertEquals(912, onset(5))
        assertTrue((0 until 1100).all { out[it * 6 + 2] == 0f && out[it * 6 + 3] == 0f })
    }

    @Test fun clearResetsTheResamplerAndBothFilterTailsButKeepsVolume() {
        val mixer = SurroundPcm(44_100, 2, true).apply { volume = .25f }
        render(mixer, floats(2 * 701) { if (it % 2 == 0) 1f else .25f }, 8)
        mixer.clear()
        assertEquals(0L, mixer.inputFrames)
        assertEquals(.25f, mixer.volume, 0f)
        val silence = render(mixer, floats(2 * 1200) { 0f }, 8, 1, 1)
        assertTrue(silence.all { it == 0f })
    }

    @Test fun clipsOutOfRangeFloatsAndSilencesNonFiniteValues() {
        val extremes = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -7f, 9f, .25f)
        val frame = render(SurroundPcm(48_000, 6, true), floats(6) { extremes[it] }, 24)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, -1f, 1f, .25f), frame, 0f)
        for (rate in listOf(32_000, 44_100, 48_000, 96_000)) {
            val input = floats(2 * 2017) { extremes[it % extremes.size] }
            val samples = render(SurroundPcm(rate, 2, true), input, 8, 97, 31)
            assertTrue(samples.any { abs(it) > .01f })
            assertTrue(samples.all { it.isFinite() && abs(it) <= 1f })
        }
    }

    @Test fun aPartialInputOrOutputFrameIsNeverConsumed() {
        val input = buffer(8).putFloat(.5f).putFloat(.5f)
        input.flip()
        val output = buffer(24)
        val mixer = SurroundPcm(48_000, 2, true)
        input.limit(7)
        mixer.fill(input, output)
        assertEquals(0, input.position())
        assertEquals(0, output.position())
        input.limit(8)
        output.limit(23)
        mixer.fill(input, output)
        assertEquals(0, input.position())
        assertEquals(0, output.position())
        output.limit(24)
        mixer.fill(input, output)
        assertEquals(8, input.position())
        assertEquals(24, output.position())
    }
}
