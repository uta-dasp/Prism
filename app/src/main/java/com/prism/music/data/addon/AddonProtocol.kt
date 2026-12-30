package com.prism.music.data.addon

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.io.IOException
import kotlin.math.roundToInt

enum class AddonError { INVALID_URL, UNREACHABLE, INCOMPATIBLE, AUTH_REQUIRED, BITCHORD_AUTH_REQUIRED, UNAVAILABLE }

class AddonException(val kind: AddonError, message: String, internal val unsupportedTransport: Boolean = false) : IOException(message)

data class AddonManifest(val id: String, val name: String, val version: String)

data class AddonTrack(
    val id: String,
    val title: String,
    val artists: List<String>,
    val album: String?,
    val durationSec: Int,
    val explicit: Boolean? = null,
    val alternateType: Boolean = false,
    val surround: Boolean = false,
)

data class AddonStream(val url: String, val mimeType: String, val bitrateKbps: Int?, val surround: Boolean = false)

/** BitChord's public JSON endpoints, restricted to public progressive playback in Prism. */
internal object AddonProtocol {
    data class Manifest(val details: AddonManifest, val parameters: Map<String, String>)

    fun manifest(text: String): Manifest {
        val body = objectFrom(text)
        if (body.flag("bitchordAuth")) {
            throw AddonException(AddonError.BITCHORD_AUTH_REQUIRED, "This add-on requires the official BitChord app.")
        }
        if (body.flag("checkValidLossless")) incompatible("This add-on requires a verified lossless output.")
        val id = body.string("id").clean(200) ?: incompatible("The add-on manifest is missing its ID.")
        val resources = (body["resources"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.lowercase() }.orEmpty()
        if (resources.isNotEmpty() && ("search" !in resources || "stream" !in resources)) {
            incompatible("The add-on must offer search and a stream endpoint.")
        }
        val details = AddonManifest(id, body.string("name").clean(120) ?: id, body.string("version").clean(40).orEmpty())
        val parameters = linkedMapOf("quality" to "LOSSLESS")
        val settings = body["settings"] as? JsonArray ?: return Manifest(details, parameters)
        for (setting in settings.take(24).filterIsInstance<JsonObject>()) {
            val key = setting.string("key")?.takeIf { SETTING_KEY.matches(it) } ?: continue
            if (key.lowercase() in setOf("q", "atmos") || isCredentialSetting(key)) continue
            val default = setting.scalar("default")
            val firstOption = (setting["options"] as? JsonArray)?.firstNotNullOfOrNull { (it as? JsonObject)?.scalar("value") }
            val value = if (key == "quality") firstOption else default
            if (value != null) parameters[key] = value
        }
        return Manifest(details, parameters)
    }

    fun tracks(text: String): List<AddonTrack> {
        val rows = objectFrom(text)["tracks"] as? JsonArray ?: incompatible("The add-on did not return a track list.")
        return rows.asSequence().filterIsInstance<JsonObject>().mapNotNull { row ->
            val id = row.string("id")?.takeIf(::validTrackId) ?: return@mapNotNull null
            val title = row.string("title").clean(240) ?: return@mapNotNull null
            val artists = (row["artists"] as? JsonArray)?.take(8)?.mapNotNull { artist ->
                when (artist) {
                    is JsonPrimitive -> artist.contentOrNull.clean(160)
                    is JsonObject -> artist.string("name").clean(160)
                    else -> null
                }
            }.orEmpty().ifEmpty { listOfNotNull(row.string("artist").clean(160)) }
            val duration = (row["duration"] as? JsonPrimitive)?.doubleOrNull
                ?.takeIf { it.isFinite() && it in 0.0..604_800.0 }?.roundToInt() ?: 0
            AddonTrack(
                id, title, artists, row.string("album").clean(200), duration,
                explicit = row.boolean("explicit") ?: row.boolean("isExplicit"),
                alternateType = ALTERNATE_TRACK_FLAGS.any { row.flag(it) } ||
                    PREVIEW_TYPE_FIELDS.any { row.string(it)?.lowercase() in PREVIEW_TYPES },
                surround = row.surroundHint(),
            )
        }.distinctBy(AddonTrack::id).take(60).toList()
    }

    fun stream(text: String, preferSurround: Boolean = false): AddonStream {
        val body = objectFrom(text)
        if (DRM_FIELDS.any { body.hasProtection(it) }) incompatible("This add-on returned protected audio.")
        val manifest = body.string("manifest")?.lowercase().orEmpty()
        val mediaType = body.string("mediaType")?.lowercase().orEmpty()
        if (manifest in MANIFEST_HINTS || mediaType in MANIFEST_HINTS) unsupportedTransport()
        if (manifest !in DIRECT_TRANSPORTS || mediaType !in DIRECT_MEDIA_TYPES) incompatible("The add-on returned an unsupported audio stream type.")
        val rawUrl = body.string("url")?.takeIf { it.isNotBlank() }
            ?: throw AddonException(AddonError.UNAVAILABLE, "The add-on did not provide a playable URL for this track.")
        val url = addonHttpsUrl(rawUrl)
        if (isManifestFile(url)) unsupportedTransport()
        val extension = url.pathSegments.last().substringAfterLast('.', "").lowercase()
        val format = body.string("format")?.lowercase()
        val container = (body.string("container") ?: body.string("containerFormat"))?.lowercase()
        val codec = (body.string("codec") ?: body.string("fileCodec"))?.lowercase()?.takeIf { it.isNotBlank() }
        val declaredMime = body.string("mimeType")?.substringBefore(';')?.trim()?.lowercase()
        if (listOf(format, container, declaredMime).any { it in MANIFEST_HINTS }) unsupportedTransport()
        val dolby = listOfNotNull(codec, declaredMime, mediaType, format, container, extension).firstNotNullOfOrNull(::dolbyMime)
        val surround = dolby != null || body.surroundHint()
        if (surround && !preferSurround) incompatible("The add-on returned an unsupported audio stream type.")
        val mime = if (dolby != null && (codec == null || dolbyMime(codec) != null)) {
            // A Dolby sample inside MP4 needs the MP4 extractor, not the elementary AC-3 extractor.
            if (listOf(container, format, declaredMime, mediaType, extension).any { AUDIO_TYPES[it] == "audio/mp4" }) "audio/mp4" else dolby
        } else codec?.let { codecMime(it, container ?: format, extension) }
            ?: if (codec == null) listOf(declaredMime, format, container, extension).firstNotNullOfOrNull { AUDIO_TYPES[it] } else null
        if (mime == null) incompatible("The add-on returned an unsupported audio format.")
        val bitrate = (body["bitrate"] as? JsonPrimitive)?.doubleOrNull
            ?.takeIf { it.isFinite() && it in 1.0..100_000_000.0 }
            ?.let { (if (it >= 16_000) it / 1000 else it).roundToInt() }
        return AddonStream(url.toString(), mime, bitrate, surround)
    }

    // These are search hints only. Media3 must independently confirm the format and channel count.
    private fun JsonObject.surroundHint(): Boolean {
        fun immersive(value: String?): Boolean = value?.let {
            it.contains("atmos", ignoreCase = true) || it.lowercase() in SURROUND_LABELS
        } == true
        return flag("atmos") || immersive(string("audioMode")) || immersive(string("quality")) ||
            (this["audioModes"] as? JsonArray)?.any { immersive((it as? JsonPrimitive)?.contentOrNull) } == true ||
            ((scalar("channelCount") ?: scalar("channels"))?.toIntOrNull() ?: 0) in 3..8 ||
            string("codec")?.let(::dolbyMime) != null
    }

    private fun dolbyMime(codec: String): String? =
        when (codec.lowercase().removePrefix("audio/").replace("-", "").replace("_", "")) {
            "ac3" -> "audio/ac3"
            "eac3", "ec3" -> "audio/eac3"
            "eac3joc" -> "audio/eac3-joc"
            else -> null
        }

    private fun codecMime(codec: String, container: String?, extension: String): String? {
        val storage = AUDIO_TYPES[container] ?: AUDIO_TYPES[extension]
        return when {
            codec == "alac" -> if (container == "caf" || extension == "caf") null else "audio/mp4"
            codec in setOf("aac", "he-aac", "heaac") || codec.startsWith("mp4a.") ->
                if (storage == "audio/mp4") storage else "audio/aac"
            codec == "flac" -> if (storage in setOf("audio/mp4", "audio/ogg")) storage else "audio/flac"
            codec in setOf("opus", "vorbis") -> if (storage in setOf("audio/mp4", "audio/webm")) storage else "audio/ogg"
            codec.startsWith("pcm_") -> "audio/wav"
            else -> AUDIO_TYPES[codec]
        }
    }

    private fun objectFrom(text: String): JsonObject = try {
        Json.parseToJsonElement(text) as? JsonObject ?: incompatible("The add-on did not return a JSON object.")
    } catch (_: SerializationException) {
        incompatible("The add-on returned invalid JSON.")
    }

    private fun incompatible(message: String): Nothing = throw AddonException(AddonError.INCOMPATIBLE, message)
    private fun unsupportedTransport(): Nothing = throw AddonException(AddonError.INCOMPATIBLE,
        "The add-on returned a streaming manifest instead of an audio file.", unsupportedTransport = true)
    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun JsonObject.scalar(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
        ?.takeIf { it.isNotBlank() && it.length <= 160 && it.none(Char::isISOControl) }
    private fun JsonObject.flag(key: String): Boolean = boolean(key) == true
    private fun JsonObject.boolean(key: String): Boolean? = when (scalar(key)?.lowercase()) {
        "1", "true" -> true
        "0", "false" -> false
        else -> null
    }
    private fun JsonObject.hasProtection(key: String): Boolean {
        val value = this[key] ?: return false
        if (value is JsonNull) return false
        return value !is JsonPrimitive || value.content.lowercase() !in setOf("", "0", "false", "none")
    }

    private fun String?.clean(limit: Int): String? = this?.filterNot(Char::isISOControl)?.trim()?.take(limit)?.takeIf(String::isNotBlank)
    private fun isCredentialSetting(key: String): Boolean {
        val normalized = key.lowercase().filter(Char::isLetterOrDigit)
        return listOf("token", "secret", "cookie", "password", "authorization", "apikey", "session", "credential").any { it in normalized }
    }

    private val SETTING_KEY = Regex("[A-Za-z][A-Za-z0-9_-]{0,39}")
    private val ALTERNATE_TRACK_FLAGS = setOf("isLive", "live", "isVideo", "isEpisode", "isPreview", "preview", "previewOnly")
    private val SURROUND_LABELS = setOf("surround", "5.1", "7.1")
    private val PREVIEW_TYPE_FIELDS = setOf("type", "mediaType", "format")
    private val PREVIEW_TYPES = setOf("preview", "preview_clip", "preview-clip", "preview_only", "preview-only", "audio_preview", "snippet")
    private val DRM_FIELDS = setOf("encrypted", "drm", "licenseUrl", "licenseURL", "keySystem", "pssh")
    private val DIRECT_TRANSPORTS = setOf("", "none", "progressive", "file")
    private val DIRECT_MEDIA_TYPES = DIRECT_TRANSPORTS + setOf("audio", "audio/flac", "audio/mp4", "audio/mpeg", "audio/aac", "audio/ogg", "audio/wav", "audio/webm",
        "audio/ac3", "audio/eac3", "audio/eac3-joc")
    private val MANIFEST_HINTS = setOf("hls", "dash", "m3u", "m3u8", "mpd", "application/dash+xml", "application/vnd.apple.mpegurl", "application/x-mpegurl")
    private val AUDIO_TYPES = mapOf(
        "flac" to "audio/flac", "audio/flac" to "audio/flac", "audio/x-flac" to "audio/flac",
        "alac" to "audio/mp4", "m4a" to "audio/mp4", "mp4" to "audio/mp4", "audio/mp4" to "audio/mp4", "audio/x-m4a" to "audio/mp4",
        "aac" to "audio/aac", "adts" to "audio/aac", "audio/aac" to "audio/aac", "audio/aacp" to "audio/aac",
        "mp3" to "audio/mpeg", "audio/mpeg" to "audio/mpeg", "audio/mp3" to "audio/mpeg",
        "ogg" to "audio/ogg", "oga" to "audio/ogg", "opus" to "audio/ogg", "vorbis" to "audio/ogg",
        "audio/ogg" to "audio/ogg", "audio/opus" to "audio/ogg", "application/ogg" to "audio/ogg",
        "wav" to "audio/wav", "wave" to "audio/wav", "pcm" to "audio/wav", "audio/wav" to "audio/wav", "audio/x-wav" to "audio/wav",
        "webm" to "audio/webm", "audio/webm" to "audio/webm",
    )
}

internal fun validTrackId(id: String): Boolean {
    if (id.isBlank() || id.length > 512 || id == "." || id == ".." || id.any(Char::isISOControl)) return false
    val bytes = id.toByteArray(Charsets.UTF_8)
    return bytes.size <= 512 && bytes.toString(Charsets.UTF_8) == id
}
