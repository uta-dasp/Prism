package com.prism.music.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException

@OptIn(UnstableApi::class)
internal class PreferredAddonAudioSource(
    private val songId: String,
    private val fallback: DataSource,
    private val lookup: () -> Candidate?,
    private val onSelected: (Candidate) -> Unit,
) : DataSource {
    data class Candidate(val source: DataSource, val uri: Uri, val name: String)

    private val listeners = mutableListOf<TransferListener>()
    private var selected: Candidate? = null
    private var decided = false
    private var opened: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        fallback.addTransferListener(transferListener)
        selected?.source?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        if (!decided) {
            val candidate = if (dataSpec.position == 0L) lookup() else null
            if (candidate != null) {
                listeners.forEach(candidate.source::addTransferListener)
                val length = try {
                    candidate.source.open(candidateSpec(dataSpec, candidate))
                } catch (_: IOException) {
                    0L
                }
                if (length != 0L) {
                    selected = candidate
                    decided = true
                    opened = candidate.source
                    onSelected(candidate)
                    return length
                }
                runCatching { candidate.source.close() }
            }
            decided = true
        }

        // The extractor may reopen at byte offsets. Only a new media period can switch recordings.
        val candidate = selected
        if (candidate == null) {
            opened = fallback
            return fallback.open(dataSpec)
        }
        opened = candidate.source
        return fromAddon { candidate.source.open(candidateSpec(dataSpec, candidate)) }
    }

    private fun candidateSpec(spec: DataSpec, candidate: Candidate): DataSpec =
        spec.buildUpon().setUri(candidate.uri).setKey(null).build()

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val source = opened ?: return C.RESULT_END_OF_INPUT
        return if (source === fallback) source.read(buffer, offset, length)
        else fromAddon { source.read(buffer, offset, length) }
    }

    private inline fun <T> fromAddon(block: () -> T): T = try {
        block()
    } catch (error: IOException) {
        throw AddonAudioReadException(songId, error)
    }

    override fun getUri(): Uri? = opened?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = opened?.responseHeaders.orEmpty()

    override fun close() {
        val source = opened
        opened = null
        if (source === fallback) source.close()
        else if (source != null) fromAddon { source.close() }
    }
}

internal class AddonAudioReadException(val songId: String, cause: IOException) : IOException("Audio add-on source failed", cause)
