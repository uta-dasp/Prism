package com.prism.music.data.addon

import com.prism.music.data.podcast.RssGuard
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

private const val MAX_URL_LENGTH = 4096
private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

// Search words stay at the configured origin. Media can use an HTTPS CDN, but every hop must be public.
internal fun addonHttpClient(audio: Boolean, networkHook: Interceptor?): OkHttpClient = OkHttpClient.Builder()
    .proxy(Proxy.NO_PROXY)
    .cookieJar(CookieJar.NO_COOKIES)
    .dns(Dns { host ->
        Dns.SYSTEM.lookup(host).also { addresses ->
            if (addresses.isEmpty() || addresses.any { !isPublicAddress(it) }) {
                throw UnknownHostException("The add-on address is not public")
            }
        }
    })
    .followRedirects(false)
    .followSslRedirects(false)
    .connectTimeout(5, TimeUnit.SECONDS)
    .readTimeout(if (audio) 15 else 5, TimeUnit.SECONDS)
    .apply { if (!audio) callTimeout(8, TimeUnit.SECONDS) }
    .addInterceptor { chain -> checkedRequest(chain, audio) }
    .apply { networkHook?.let { addInterceptor(it) } }
    .build()

internal fun addonHttpsUrl(value: String): HttpUrl {
    if (value.length > MAX_URL_LENGTH || value.any(Char::isISOControl) || !value.startsWith("https://", ignoreCase = true)) {
        invalidUrl()
    }
    return (value.toHttpUrlOrNull() ?: invalidUrl()).also(::checkPublicUrl)
}

private fun checkPublicUrl(url: HttpUrl) {
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null || url.toString().length > MAX_URL_LENGTH) {
        invalidUrl()
    }
    val host = url.host.trimEnd('.')
    if (RssGuard.isPrivateHost(host)) invalidUrl()
    // OkHttp can skip DNS for an IP literal. Check it here as well as addresses returned by DNS.
    if (':' in host || host.all { it in '0'..'9' || it == '.' }) {
        val address = try { InetAddress.getByName(host) } catch (_: UnknownHostException) { invalidUrl() }
        if (!isPublicAddress(address)) invalidUrl()
    }
}

private fun invalidUrl(): Nothing = throw AddonException(AddonError.INVALID_URL, "Use a public HTTPS add-on URL without credentials.")

private fun checkedRequest(chain: Interceptor.Chain, audio: Boolean): Response {
    var request = chain.request().newBuilder()
        .removeHeader("Authorization").removeHeader("Proxy-Authorization").removeHeader("Cookie")
        .removeHeader("Referer").removeHeader("Origin").removeHeader("X-BitChord-Token").removeHeader("X-BitChord-Proof")
        .build()
    val origin = request.url
    repeat(4) { hop ->
        checkPublicUrl(request.url)
        if (audio && isManifestFile(request.url)) {
            throw AddonException(AddonError.INCOMPATIBLE, "The add-on returned a streaming manifest instead of an audio file.")
        }
        val response = chain.proceed(request)
        if (response.code !in REDIRECT_CODES) {
            if (audio && response.isSuccessful && !isAudioResponse(response)) {
                response.close()
                throw AddonException(AddonError.INCOMPATIBLE, "The add-on did not return a supported audio file.")
            }
            return response
        }
        val redirected = response.use { it.header("Location")?.let(request.url::resolve) }
            ?: throw AddonException(AddonError.INCOMPATIBLE, "The add-on sent an invalid redirect.")
        if (hop == 3 || (!audio && (redirected.host != origin.host || redirected.port != origin.port))) {
            throw AddonException(AddonError.INCOMPATIBLE, "The add-on sent a redirect outside its supported endpoint.")
        }
        request = request.newBuilder().url(redirected).build()
    }
    error("Redirect limit exceeded")
}

internal fun isManifestFile(url: HttpUrl): Boolean =
    url.pathSegments.last().substringAfterLast('.', "").lowercase() in setOf("m3u", "m3u8", "mpd")

private fun isAudioResponse(response: Response): Boolean {
    val type = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase() ?: return true
    return type in SUPPORTED_AUDIO_CONTENT_TYPES
}

private val SUPPORTED_AUDIO_CONTENT_TYPES = setOf(
    "application/octet-stream", "binary/octet-stream", "application/ogg", "application/x-ogg",
    "audio/flac", "audio/x-flac", "audio/aac", "audio/aacp", "audio/adts", "audio/mp4a-latm",
    "audio/mp4", "audio/x-m4a", "video/mp4", "audio/alac", "audio/mpeg", "audio/mp3", "audio/x-mp3",
    "audio/ogg", "audio/x-ogg", "audio/opus", "audio/vorbis", "audio/webm", "video/webm",
    "audio/wav", "audio/wave", "audio/x-wav", "audio/vnd.wave",
    "audio/ac3", "audio/eac3", "audio/eac3-joc", "audio/x-ac3", "audio/x-eac3",
)

internal fun isPublicAddress(address: InetAddress): Boolean {
    if (RssGuard.isPrivateAddress(address)) return false
    val bytes = address.address
    fun octet(index: Int): Int = bytes[index].toInt() and 255
    val a = octet(0)
    val b = octet(1)
    val c = octet(2)
    if (bytes.size == 16) {
        // Only global unicast, excluding common tunneling, transition and documentation prefixes.
        return a in 0x20..0x3f && !(a == 0x20 && (b == 2 || (b == 1 && (c in 0..1 || (c == 0x0d && octet(3) == 0xb8))))) &&
            !(a == 0x3f && b in 0xf0..0xff)
    }
    return bytes.size == 4 && a in 1..223 &&
        !(a == 192 && ((b == 0 && (c == 0 || c == 2)) || (b == 88 && c == 99))) &&
        !(a == 198 && (b in 18..19 || (b == 51 && c == 100))) && !(a == 203 && b == 0 && c == 113)
}
