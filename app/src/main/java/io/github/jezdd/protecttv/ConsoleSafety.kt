package io.github.jezdd.protecttv

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException

// Safety checks for everything the app sends to, or accepts from, the console.
// Adapted from work by christopher-nance (github.com/jezdd/Protect-TV, pull request 1).

/** A cleaned-up [value], or an [error] to show the user. */
data class Validated(val value: String?, val error: String?)

object ConsoleInput {
    const val HOST_EMPTY = "Enter the console IP address."
    const val HOST_INVALID = "That console address isn't valid. Enter an IP address such as 192.168.1.1."
    const val KEY_EMPTY = "Enter the API key."
    const val KEY_INVALID = "The API key has a space or a character that isn't allowed. Check it and enter it again."

    private const val MAX_KEY_LENGTH = 512
    private val LABEL = Regex("[A-Za-z0-9_]([A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?")

    /**
     * Accepts an IPv4 address or a plain host name. A leading http(s)://, a port and a path are
     * dropped: the app always uses HTTPS on port 443.
     */
    fun validateHost(input: String?): Validated {
        val raw = input?.trim().orEmpty()
        if (raw.isEmpty()) return Validated(null, HOST_EMPTY)
        val invalid = Validated(null, HOST_INVALID)
        if (raw.any { it.code !in 0x21..0x7E || it in "@#?\\%[]" }) return invalid

        val scheme = listOf("https://", "http://").firstOrNull { raw.startsWith(it, ignoreCase = true) }.orEmpty()
        val authority = raw.drop(scheme.length).substringBefore('/')
        if (':' in authority && authority.substringAfter(':').toPortOrNull() == null) return invalid

        val host = authority.substringBefore(':').lowercase()
        val labels = host.split('.')
        if (host.length > 253 || labels.any { !LABEL.matches(it) }) return invalid
        // A name ending in a number is treated as an IP address, so it must be a complete one.
        if (labels.last().all { it in '0'..'9' } && !isIpv4(labels)) return invalid
        return Validated(host, null)
    }

    private fun String.toPortOrNull(): Int? =
        takeIf { it.length in 1..5 && it.all { c -> c in '0'..'9' } }?.toInt()?.takeIf { it in 1..65535 }

    private fun isIpv4(labels: List<String>): Boolean =
        labels.size == 4 && labels.all { l ->
            l.length in 1..3 && l.all { it in '0'..'9' } && (l.length == 1 || l[0] != '0') && l.toInt() <= 255
        }

    /** The error never repeats the key. (Left unchecked, OkHttp's own error message would.) */
    fun validateApiKey(input: String?): Validated {
        val key = input?.trim().orEmpty()
        return when {
            key.isEmpty() -> Validated(null, KEY_EMPTY)
            key.length > MAX_KEY_LENGTH || key.any { it.code !in 0x21..0x7E } -> Validated(null, KEY_INVALID)
            else -> Validated(key, null)
        }
    }
}

/** A request was stopped before it was sent: not a read, or not addressed to the console. */
class ConsoleRequestBlockedException(reason: String) : IOException(reason)

/**
 * Keeps the app read-only: refuses anything that isn't a GET to the console the user entered.
 * Changing streams on the console breaks links other apps rely on, so this must never be loosened.
 */
class ConsoleGuard(private val host: String, private val scheme: String, private val port: Int) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (request.method != "GET") throw ConsoleRequestBlockedException("Blocked a request that wasn't a read")
        if (host.isEmpty() || !url.host.equals(host, ignoreCase = true) || url.scheme != scheme || url.port != port) {
            throw ConsoleRequestBlockedException("Blocked a request to another address")
        }
        return chain.proceed(request)
    }
}

/**
 * This client, limited to read requests to [host]. Redirects aren't followed, because OkHttp
 * would send the API key on to wherever the redirect points. Only tests change [scheme] and [port].
 */
internal fun OkHttpClient.limitedToConsole(host: String, scheme: String = "https", port: Int = 443): OkHttpClient {
    val guard = ConsoleGuard(host, scheme, port)
    return newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(guard)
        .addNetworkInterceptor(guard) // checks again what is actually put on the wire
        .build()
}

/**
 * Converts a stream link from the console into the one the player should open, or null if it isn't
 * a proper stream link. The host always comes from the settings, never from the link.
 *
 * By default we use the console's plain RTSP port (7447), which ExoPlayer plays reliably;
 * with [useRtsps] the encrypted rtsps:// link (port 7441) is used.
 */
internal fun buildPlayableUrl(host: String, link: String?, useRtsps: Boolean): String? {
    val raw = link?.trim().orEmpty()
    if (host.isEmpty() || raw.length > 2048 || raw.any { it.code !in 0x21..0x7E }) return null
    val uri = try {
        URI(raw)
    } catch (e: URISyntaxException) {
        return null
    }
    if (uri.scheme?.lowercase() !in setOf("rtsps", "rtsp")) return null
    if (uri.host == null || uri.rawUserInfo != null || uri.port > 65535) return null
    val path = uri.rawPath.orEmpty()
    if (path.length < 2) return null
    return if (useRtsps) {
        val port = if (uri.port > 0) uri.port else 7441
        "rtsps://$host:$port$path${uri.rawQuery?.let { "?$it" }.orEmpty()}"
    } else {
        val port = if (uri.port <= 0 || uri.port == 7441) 7447 else uri.port
        "rtsp://$host:$port$path"
    }
}
