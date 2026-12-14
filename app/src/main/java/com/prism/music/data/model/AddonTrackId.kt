package com.prism.music.data.model

import java.security.MessageDigest
import java.util.Base64

/** The track's identity includes the add-on it came from without storing its URL or a temporary audio link. */
internal class AddonTrackId private constructor(private val manifestHash: String, val trackId: String) {
    fun belongsTo(manifestUrl: String): Boolean = manifestHash == hash(manifestUrl)

    companion object {
        private const val PREFIX = "addon:"
        private const val MAX_TRACK_BYTES = 512
        private val pattern by lazy { Regex("([0-9a-f]{64}):([A-Za-z0-9_-]{1,683})") }
        private val encoder by lazy { Base64.getUrlEncoder().withoutPadding() }
        private val decoder by lazy { Base64.getUrlDecoder() }

        /** [manifestUrl] is the canonical URL returned by the add-on client. */
        fun create(manifestUrl: String, trackId: String): String {
            val bytes = trackId.toByteArray(Charsets.UTF_8)
            require(trackId.isNotBlank() && bytes.size <= MAX_TRACK_BYTES && bytes.toString(Charsets.UTF_8) == trackId)
            return "$PREFIX${hash(manifestUrl)}:${encoder.encodeToString(bytes)}"
        }

        fun hasPrefix(id: String): Boolean = id.startsWith(PREFIX)

        fun parse(id: String): AddonTrackId? {
            if (!hasPrefix(id)) return null
            val (manifestHash, encoded) = pattern.matchEntire(id.removePrefix(PREFIX))?.destructured ?: return null
            val bytes = runCatching { decoder.decode(encoded) }.getOrNull() ?: return null
            val trackId = bytes.toString(Charsets.UTF_8)
            if (trackId.isBlank() || bytes.size > MAX_TRACK_BYTES || encoder.encodeToString(trackId.toByteArray(Charsets.UTF_8)) != encoded) return null
            return AddonTrackId(manifestHash, trackId)
        }

        private fun hash(manifestUrl: String): String = MessageDigest.getInstance("SHA-256")
            .digest(manifestUrl.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
