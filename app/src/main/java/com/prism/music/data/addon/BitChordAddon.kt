package com.prism.music.data.addon

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** An isolated client for a user-configured public BitChord-compatible audio catalog. */
class BitChordAddon internal constructor(networkHook: Interceptor?) {
    constructor() : this(null)

    private val metadataHttp = addonHttpClient(audio = false, networkHook = networkHook)
    val audioHttp: OkHttpClient = addonHttpClient(audio = true, networkHook = networkHook)

    private data class CachedManifest(val value: AddonProtocol.Manifest, val expiresAtNs: Long)
    private val manifests = LinkedHashMap<String, CachedManifest>(8, 0.75f, true)

    suspend fun inspect(configuredUrl: String): AddonManifest {
        val url = manifestUrl(configuredUrl)
        return get(url.toHttpUrl(), AddonError.INCOMPATIBLE, AddonProtocol::manifest).also { cache(url, it) }.details
    }

    suspend fun search(
        configuredUrl: String,
        query: String,
        title: String? = null,
        artist: String? = null,
        preferSurround: Boolean = false,
    ): List<AddonTrack> {
        val words = query.trim().take(200)
        if (words.isEmpty()) return emptyList()
        val url = manifestUrl(configuredUrl)
        val request = endpoint(url, manifestFor(url), preferSurround).addPathSegment("search").addQueryParameter("q", words)
        title?.take(200)?.let { request.setQueryParameter("title", it) }
        artist?.take(160)?.let { request.setQueryParameter("artist", it) }
        return get(request.build(), AddonError.INCOMPATIBLE, AddonProtocol::tracks)
    }

    /** Playback's data source calls this off the main thread. Media reads use [audioHttp]. */
    fun resolve(configuredUrl: String, trackId: String, preferSurround: Boolean = false): AddonStream {
        if (!validTrackId(trackId)) throw AddonException(AddonError.UNAVAILABLE, "The track ID is missing or invalid.")
        val url = manifestUrl(configuredUrl)
        val manifest = cached(url) ?: loadManifest(url)
        return resolveMix(preferSurround) { surround ->
            AddonProtocol.stream(getBlocking(streamEndpoint(url, manifest, trackId, surround), AddonError.UNAVAILABLE), surround)
        }
    }

    internal suspend fun resolveCancellable(configuredUrl: String, trackId: String, preferSurround: Boolean = false): AddonStream {
        if (!validTrackId(trackId)) throw AddonException(AddonError.UNAVAILABLE, "The track ID is missing or invalid.")
        val url = manifestUrl(configuredUrl)
        val manifest = manifestFor(url)
        return resolveMix(preferSurround) { surround ->
            get(streamEndpoint(url, manifest, trackId, surround), AddonError.UNAVAILABLE) {
                AddonProtocol.stream(it, surround)
            }
        }
    }

    // A single ID can yield DASH for Dolby and a progressive file for the ordinary mix.
    // Only an unsupported transport grants this one retry, never authentication or DRM errors.
    private inline fun resolveMix(preferSurround: Boolean, resolve: (Boolean) -> AddonStream): AddonStream = try {
        resolve(preferSurround)
    } catch (error: AddonException) {
        if (!preferSurround || !error.unsupportedTransport) throw error
        resolve(false)
    }

    private suspend fun manifestFor(url: String): AddonProtocol.Manifest =
        cached(url) ?: get(url.toHttpUrl(), AddonError.INCOMPATIBLE, AddonProtocol::manifest).also { cache(url, it) }

    private fun streamEndpoint(url: String, manifest: AddonProtocol.Manifest, trackId: String, preferSurround: Boolean): HttpUrl =
        endpoint(url, manifest, preferSurround).addPathSegment("stream").addPathSegment(trackId).build()

    private fun loadManifest(url: String): AddonProtocol.Manifest =
        AddonProtocol.manifest(getBlocking(url.toHttpUrl(), AddonError.INCOMPATIBLE)).also { cache(url, it) }

    private fun cached(url: String): AddonProtocol.Manifest? = synchronized(manifests) {
        manifests[url]?.takeIf { System.nanoTime() - it.expiresAtNs < 0 }?.value
    }

    /** The name from a manifest already read during playback. This never contacts the add-on. */
    internal fun providerName(manifestUrl: String): String? = cached(manifestUrl)?.details?.name

    private fun cache(url: String, value: AddonProtocol.Manifest) = synchronized(manifests) {
        manifests[url] = CachedManifest(value, System.nanoTime() + MANIFEST_TTL_NS)
        if (manifests.size > MAX_CACHED_MANIFESTS) manifests.remove(manifests.keys.first())
    }

    private fun endpoint(manifestUrl: String, manifest: AddonProtocol.Manifest, preferSurround: Boolean): HttpUrl.Builder {
        val manifestLocation = manifestUrl.toHttpUrl()
        return manifestLocation.newBuilder()
            .removePathSegment(manifestLocation.pathSize - 1)
            .apply {
                manifest.parameters.forEach { (key, value) -> addQueryParameter(key, value) }
                if (preferSurround) addQueryParameter("atmos", "auto")
            }
    }

    private fun call(url: HttpUrl): Call = metadataHttp.newCall(
        Request.Builder().url(url).header("Accept", "application/json").header("User-Agent", "Prism").build(),
    )

    private suspend fun <T> get(url: HttpUrl, onMissing: AddonError, parse: (String) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = call(url)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e.forAddon())

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use { parse(readMetadata(it, onMissing)) }
                    } catch (e: IOException) {
                        continuation.resumeWithException(e.forAddon())
                        return
                    }
                    continuation.resume(result)
                }
            })
        }

    private fun getBlocking(url: HttpUrl, onMissing: AddonError): String = try {
        call(url).execute().use { readMetadata(it, onMissing) }
    } catch (e: IOException) {
        throw e.forAddon()
    }

    private fun IOException.forAddon(): AddonException = this as? AddonException
        ?: AddonException(AddonError.UNREACHABLE, "Prism could not reach the add-on. Check its address and try again.")

    private fun readMetadata(response: Response, onMissing: AddonError): String {
        if (response.code in setOf(401, 403)) {
            throw AddonException(AddonError.AUTH_REQUIRED, "The add-on refused public access or requires authentication.")
        }
        if (response.code == 404) {
            val message = if (onMissing == AddonError.UNAVAILABLE) "The add-on does not have this track." else "The add-on endpoint was not found."
            throw AddonException(onMissing, message)
        }
        if (!response.isSuccessful) {
            val kind = if (response.code == 429 || response.code >= 500) AddonError.UNREACHABLE else AddonError.INCOMPATIBLE
            throw AddonException(kind, "The add-on returned HTTP ${response.code}.")
        }
        val body = response.body
        if (body.contentLength() > MAX_METADATA_BYTES) tooLarge()
        val source = body.source()
        val buffer = Buffer()
        while (buffer.size <= MAX_METADATA_BYTES) {
            if (source.read(buffer, MAX_METADATA_BYTES + 1 - buffer.size) == -1L) return buffer.readUtf8()
        }
        tooLarge()
    }

    private fun tooLarge(): Nothing = throw AddonException(AddonError.INCOMPATIBLE, "The add-on returned too much metadata.")

    companion object {
        private const val MAX_METADATA_BYTES = 256L * 1024
        private const val MANIFEST_TTL_NS = 120L * 1_000_000_000
        private const val MAX_CACHED_MANIFESTS = 8
        private const val MANIFEST_PATH = "/manifest.json"

        /** Normalizes a base address or a manifest address to the same saved URL. */
        fun manifestUrl(input: String): String {
            val url = addonHttpsUrl(input.trim())
            if (url.query != null) {
                throw AddonException(AddonError.INVALID_URL, "Use an add-on address without query parameters.")
            }
            val path = url.encodedPath.trimEnd('/')
            val manifest = if (url.pathSegments.lastOrNull { it.isNotEmpty() } == "manifest.json") path else path + MANIFEST_PATH
            return url.newBuilder().encodedPath(manifest).build().toString()
        }
    }
}
