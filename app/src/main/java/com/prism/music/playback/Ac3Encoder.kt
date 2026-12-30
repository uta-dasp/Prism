package com.prism.music.playback

import androidx.annotation.Keep
import java.nio.ByteBuffer

internal interface SurroundEncoder : AutoCloseable {
    fun encode(input: ByteBuffer, output: ByteBuffer): Int
    fun reset()
    override fun close()
}

/** Per-output encoder. Loaded only for an actual PCM -> AC-3 request. */
@Keep
internal class Ac3Encoder : SurroundEncoder {
    private external fun nativeCreate(): Long
    private external fun nativeEncode(handle: Long, samples: ByteBuffer, packet: ByteBuffer): Int
    private external fun nativeRelease(handle: Long)

    private var handle = 0L

    init {
        System.loadLibrary("prismsurround")
        reset()
    }

    override fun reset() {
        close()
        handle = nativeCreate()
        check(handle != 0L) { "AC-3 encoder unavailable" }
    }

    override fun encode(input: ByteBuffer, output: ByteBuffer): Int = nativeEncode(handle, input, output)

    override fun close() {
        if (handle != 0L) nativeRelease(handle)
        handle = 0L
    }
}
