package com.prism.music.data.podcast

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.prism.music.data.model.AddonTrackId
import com.prism.music.data.model.Song
import java.io.IOException

/**
 * Selects a transport by the track ID in a Prism media URI. Each source keeps its HTTP client,
 * resolver and cache policy separate. The main player, tail player and Cast decoder share this route.
 */
@OptIn(UnstableApi::class)
class RssOrSongSource(private val rss: DataSource, private val songs: DataSource) : DataSource {
    private var createAddon: (() -> DataSource)? = null
    private var opened: DataSource? = null
    private var addon: DataSource? = null
    private var addonListeners: List<TransferListener> = emptyList()

    internal constructor(rss: DataSource, songs: DataSource, createAddon: () -> DataSource) : this(rss, songs) {
        this.createAddon = createAddon
    }

    override fun addTransferListener(transferListener: TransferListener) {
        rss.addTransferListener(transferListener)
        val source = addon
        if (source == null) addonListeners += transferListener else source.addTransferListener(transferListener)
        songs.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val id = dataSpec.uri.takeIf { it.scheme == "prism" }?.lastPathSegment.orEmpty()
        val source = when {
            AddonTrackId.hasPrefix(id) -> addonSource()
            isRss(dataSpec.uri) -> rss
            else -> songs
        }
        opened = source
        return source.open(dataSpec)
    }

    private fun addonSource(): DataSource {
        addon?.let { return it }
        val source = createAddon?.invoke() ?: throw IOException("Add-on audio is unavailable")
        addonListeners.forEach(source::addTransferListener)
        addonListeners = emptyList()
        addon = source
        return source
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = opened?.read(buffer, offset, length) ?: error("not open")
    override fun getUri(): Uri? = opened?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = opened?.responseHeaders ?: emptyMap()

    override fun close() {
        val source = opened
        opened = null
        source?.close()
    }

    companion object {
        fun isRss(uri: Uri): Boolean = uri.scheme == "prism" && uri.lastPathSegment?.startsWith(Song.RSS_PREFIX) == true
    }
}
