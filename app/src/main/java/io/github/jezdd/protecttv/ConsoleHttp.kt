package io.github.jezdd.protecttv

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// ---------------------------------------------------------------------------------------------
// Exceptions. Their messages are fixed strings or contain only public values (HTTP status,
// certificate fingerprints): never the API key, a URL or response text.
// ---------------------------------------------------------------------------------------------

/**
 * The console presented a different certificate from the one this app pinned on first use.
 * Either the console's certificate was renewed, or something else is answering at its address.
 * Extends [CertificateException] so the TLS stack reports it as a handshake failure and keeps it
 * as the cause; find it again with [findCertificateChange].
 */
class ConsoleCertificateChangedException(
    val host: String,
    val port: Int,
    /** SHA-256 of the pinned leaf certificate, 64 lower-case hex characters. */
    val expected: String,
    /** SHA-256 of the certificate that was presented instead. */
    val presented: String,
) : CertificateException("Console certificate changed")

/** The console answered with a non-2xx HTTP status. Carries the status only, never the body. */
class ConsoleHttpException(val code: Int) : IOException("HTTP $code")

/** The stored console address or API key failed validation; nothing was sent. */
class ConsoleConfigException(val userMessage: String) : IOException("Invalid console settings")

/** A request was refused locally: not a GET, or not addressed to the configured console. */
class ConsoleRequestBlockedException(reason: String) : IOException(reason)

/** Walks the cause (and suppressed) chain looking for a certificate-change failure. */
fun findCertificateChange(error: Throwable?): ConsoleCertificateChangedException? {
    fun search(t: Throwable?, depth: Int): ConsoleCertificateChangedException? {
        if (t == null || depth > 12) return null
        if (t is ConsoleCertificateChangedException) return t
        search(t.cause.takeIf { it !== t }, depth + 1)?.let { return it }
        for (s in t.suppressed) search(s, depth + 1)?.let { return it }
        return null
    }
    return search(error, 0)
}

// ---------------------------------------------------------------------------------------------
// Input validation (pure, unit-tested)
// ---------------------------------------------------------------------------------------------

/** Result of validating user input: either a cleaned [value] or a fixed [error] sentence. */
data class Validated(val value: String?, val error: String?) {
    val isValid: Boolean get() = value != null
}

object ConsoleInput {
    const val HOST_EMPTY = "Enter the console IP address."
    const val HOST_INVALID = "That console address isn't valid. Enter an IP address such as 192.168.1.1."
    const val KEY_EMPTY = "Enter the API key."
    const val KEY_INVALID = "The API key contains characters that aren't allowed. Enter it again."

    private const val MAX_KEY_LENGTH = 512
    private val FORBIDDEN_HOST_CHARS = charArrayOf('@', '#', '?', '\\', '%', '[', ']')
    private val LABEL = Regex("[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?")

    /**
     * Cleans and validates the console address. A leading http(s):// and any path or port are
     * dropped (as before); what remains must be an IPv4 literal or a plain host name made of
     * letters, digits, dots and hyphens. Anything with '@', '#', '?', a backslash or whitespace is
     * rejected outright, so the value can never smuggle credentials or point at another host.
     */
    fun validateHost(input: String?): Validated {
        val raw = input?.trim().orEmpty()
        if (raw.isEmpty()) return Validated(null, HOST_EMPTY)
        if (raw.any { it.isWhitespace() || it.code < 0x21 || it.code > 0x7E || it in FORBIDDEN_HOST_CHARS }) {
            return Validated(null, HOST_INVALID)
        }
        var rest = raw
        for (scheme in listOf("https://", "http://")) {
            if (rest.startsWith(scheme, ignoreCase = true)) {
                rest = rest.substring(scheme.length)
                break
            }
        }
        rest = rest.substringBefore('/')
        val colon = rest.indexOf(':')
        if (colon >= 0) {
            // A port is tolerated and ignored (the app always uses 443), but it must look like one.
            val port = rest.substring(colon + 1)
            if (port.isEmpty() || port.length > 5 || !port.all { it in '0'..'9' } || port.toInt() !in 1..65535) {
                return Validated(null, HOST_INVALID)
            }
            rest = rest.substring(0, colon)
        }
        val host = rest.lowercase()
        if (host.isEmpty() || host.length > 253) return Validated(null, HOST_INVALID)
        val labels = host.split('.')
        if (labels.any { !LABEL.matches(it) }) return Validated(null, HOST_INVALID)
        // A name whose last label is numeric is an IP address to resolvers ("017.0.0.1", "3232235777"),
        // so it must be a plain dotted quad.
        if (labels.last().all { it in '0'..'9' } && !isIpv4(labels)) return Validated(null, HOST_INVALID)
        return Validated(host, null)
    }

    private fun isIpv4(labels: List<String>): Boolean =
        labels.size == 4 && labels.all { l ->
            l.length in 1..3 && l.all { it in '0'..'9' } && (l.length == 1 || l[0] != '0') && l.toInt() <= 255
        }

    /**
     * Validates the API key: printable ASCII with no whitespace. The error text is generic and
     * never repeats the key. (A stray character would otherwise make the HTTP library throw an
     * error that quotes the header value.)
     */
    fun validateApiKey(input: String?): Validated {
        val key = input?.trim().orEmpty()
        if (key.isEmpty()) return Validated(null, KEY_EMPTY)
        if (key.length > MAX_KEY_LENGTH || key.any { it.code < 0x21 || it.code > 0x7E }) return Validated(null, KEY_INVALID)
        return Validated(key, null)
    }

    /** Ids from the console are placed in URL paths, so only accept harmless ones. */
    fun isSafePathId(id: String?): Boolean =
        id != null && id.length in 1..64 && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }
}

// ---------------------------------------------------------------------------------------------
// Safe error text (pure, unit-tested)
// ---------------------------------------------------------------------------------------------

object SafeErrors {
    const val CERT_CHANGED = "The console's security certificate has changed. Open Settings to check it before reconnecting."
    const val KEY_REJECTED = "The API key was rejected. Create a new one in UniFi OS: Settings, Control Plane, Integrations."
    const val NOT_FOUND = "The console doesn't offer this feature. Update UniFi OS and its applications."
    const val BUSY = "The console is busy. Trying again shortly."
    const val SERVER_ERROR = "The console reported an error. Trying again shortly."
    const val UNKNOWN_HOST = "Can't find the console. Check the IP address."
    const val NO_CONNECTION = "Couldn't connect to the console. Check the IP address and that this TV is on the same network."
    const val TIMEOUT = "The console didn't respond in time."
    const val TLS = "Couldn't make a secure connection to the console."
    const val BAD_REPLY = "Unexpected reply. Is this a UniFi console?"
    const val BLOCKED = "That request isn't allowed. This app only reads from the configured console."
    const val NETWORK = "Network error. Check the connection to the console."
    const val GENERIC = "Something went wrong. Try again."

    /**
     * A fixed sentence for the screen. Never includes the exception's own message, which can
     * contain the API key (header errors), a stream URL or text sent by whatever answered.
     */
    fun userText(error: Throwable?): String {
        if (findCertificateChange(error) != null) return CERT_CHANGED
        var t = error
        var depth = 0
        while (t != null && depth < 8) {
            when (t) {
                is ProtectApiException -> return t.message ?: GENERIC // only ever built from the constants here
                is ConsoleConfigException -> return t.userMessage
                is ConsoleRequestBlockedException -> return BLOCKED
                is ConsoleHttpException -> return httpText(t.code)
                is UnknownHostException -> return UNKNOWN_HOST
                is ConnectException, is NoRouteToHostException -> return NO_CONNECTION
                is SocketTimeoutException -> return TIMEOUT
                is SSLException, is CertificateException -> return TLS
                is JSONException -> return BAD_REPLY
                is InterruptedIOException -> return TIMEOUT
            }
            t = t.cause.takeIf { it !== t }
            depth++
        }
        return if (error is IOException) NETWORK else GENERIC
    }

    fun httpText(code: Int): String = when (code) {
        401, 403 -> KEY_REJECTED
        404 -> NOT_FOUND
        429 -> BUSY
        in 500..599 -> SERVER_ERROR
        else -> SERVER_ERROR
    }

    /**
     * What may go to logcat: exception class names along the cause chain and an HTTP status.
     * No messages, no stack traces.
     */
    fun logText(error: Throwable?): String {
        if (error == null) return "unknown"
        val parts = ArrayList<String>()
        var t: Throwable? = error
        var depth = 0
        while (t != null && depth < 5) {
            val name = t.javaClass.simpleName.ifEmpty { "Throwable" }
            parts += if (t is ConsoleHttpException) "$name(HTTP ${t.code})" else name
            t = t.cause.takeIf { it !== t }
            depth++
        }
        return parts.joinToString(" <- ")
    }
}

// ---------------------------------------------------------------------------------------------
// Certificate pinning (trust on first use)
// ---------------------------------------------------------------------------------------------

/** Where pinned fingerprints live. Keys are "host|port"; values are 64 lower-case hex characters. */
interface PinStore {
    fun get(key: String): String?
    fun put(key: String, fingerprint: String)
    fun remove(key: String)
    fun keys(): Set<String>
}

class InMemoryPinStore : PinStore {
    private val map = ConcurrentHashMap<String, String>()
    override fun get(key: String): String? = map[key]
    override fun put(key: String, fingerprint: String) { map[key] = fingerprint }
    override fun remove(key: String) { map.remove(key) }
    override fun keys(): Set<String> = map.keys.toSet()
}

/** Pins kept in their own private preferences file, separate from the app's settings. */
private class PrefsPinStore(context: Context) : PinStore {
    private val prefs = context.applicationContext.getSharedPreferences("console_pins", Context.MODE_PRIVATE)
    override fun get(key: String): String? = prefs.getString(key, null)?.takeIf { Pins.isFingerprint(it) }
    // commit(), not apply(): a pin must not be lost if the app is killed right after first use.
    override fun put(key: String, fingerprint: String) { prefs.edit().putString(key, fingerprint).commit() }
    override fun remove(key: String) { prefs.edit().remove(key).commit() }
    override fun keys(): Set<String> = prefs.all.keys.toSet()
}

object Pins {
    const val HTTPS_PORT = 443

    /** UniFi Protect's encrypted stream port. The only port RTSPS playback is allowed to use (and pin). */
    const val RTSPS_PORT = 7441

    fun key(host: String, port: Int): String = "${host.lowercase()}|$port"

    fun isFingerprint(value: String): Boolean = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

    fun fingerprint(certificate: X509Certificate): String = sha256Hex(certificate.encoded)

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** "AB:CD:EF:…" for showing a fingerprint to the user; [groups] byte pairs, or all 32 if null. */
    fun display(fingerprint: String, groups: Int? = null): String {
        val pairs = fingerprint.uppercase().chunked(2)
        val shown = if (groups != null && groups < pairs.size) pairs.take(groups) else pairs
        return shown.joinToString(":") + if (shown.size < pairs.size) "…" else ""
    }
}

/**
 * Trust-on-first-use check for one console endpoint. The chain is accepted only if the leaf
 * certificate's SHA-256 equals the stored pin; with no pin yet, the presented certificate is
 * recorded and accepted. No CA validation is done: consoles use self-signed certificates.
 */
class PinningTrustManager(
    private val host: String,
    private val port: Int,
    private val pins: PinStore,
    /** Called whenever the presented certificate is the pinned one (or was just pinned on first use). */
    private val onMatch: () -> Unit = {},
    private val onMismatch: (ConsoleCertificateChangedException) -> Unit = {},
) : X509TrustManager {

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("Client certificates are not used")
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("No certificate presented")
        check(Pins.fingerprint(leaf))
    }

    /** Compares [presented] with the pin, recording it on first use. Visible for tests. */
    fun check(presented: String) {
        val key = Pins.key(host, port)
        synchronized(pins) {
            val expected = pins.get(key)
            if (expected == null) {
                pins.put(key, presented)
            } else if (!MessageDigest.isEqual(expected.toByteArray(Charsets.US_ASCII), presented.toByteArray(Charsets.US_ASCII))) {
                val error = ConsoleCertificateChangedException(host, port, expected, presented)
                onMismatch(error)
                throw error
            }
        }
        // The pinned certificate is being presented (again): an earlier mismatch is no longer current.
        onMatch()
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
}

/**
 * [alert] if it is about the console at [configuredHost]: its HTTPS port, or (with
 * [includeStream]) its RTSPS port. Null for an alert about any other host or port.
 */
fun consoleCertificateChange(
    alert: ConsoleCertificateChangedException?,
    configuredHost: String?,
    includeStream: Boolean,
): ConsoleCertificateChangedException? {
    if (alert == null) return null
    val host = ConsoleInput.validateHost(configuredHost).value ?: return null
    if (!alert.host.equals(host, ignoreCase = true)) return null
    return alert.takeIf { it.port == Pins.HTTPS_PORT || (includeStream && it.port == Pins.RTSPS_PORT) }
}

/**
 * [alert] if it explains a failure to play [streamUrl]: the URL must be rtsps:// on the console
 * at [configuredHost], and the alert must be for that same host and port. A plain rtsp:// stream
 * never involves a certificate, so it never matches.
 */
fun streamCertificateChange(
    alert: ConsoleCertificateChangedException?,
    configuredHost: String?,
    streamUrl: String?,
): ConsoleCertificateChangedException? {
    if (alert == null || streamUrl == null) return null
    val host = ConsoleInput.validateHost(configuredHost).value ?: return null
    val uri = try {
        java.net.URI(streamUrl)
    } catch (e: java.net.URISyntaxException) {
        return null
    }
    if (!"rtsps".equals(uri.scheme, ignoreCase = true)) return null
    val port = if (uri.port == -1) Pins.RTSPS_PORT else uri.port
    val sameHost = host.equals(uri.host, ignoreCase = true) && alert.host.equals(host, ignoreCase = true)
    return alert.takeIf { sameHost && it.port == port }
}

// ---------------------------------------------------------------------------------------------
// HTTP
// ---------------------------------------------------------------------------------------------

/** A console reply: status, body text and the console's own clock (HTTP Date header) if sent. */
class HttpReply(val code: Int, val body: String, val serverTimeMs: Long? = null) {
    val isSuccessful: Boolean get() = code in 200..299
}

/**
 * The only thing the Network API client needs from the network: a GET of a path below a fixed
 * base URL on the configured console. Tests supply a fake.
 */
fun interface ConsoleTransport {
    /** @throws IOException on transport failure. Non-2xx statuses are returned, not thrown. */
    suspend fun get(path: String): HttpReply
}

/**
 * Refuses anything that isn't an HTTPS GET to the configured console on port 443. Installed both
 * as an application and a network interceptor, so it also sees what is actually put on the wire.
 */
class ConsoleGuardInterceptor(private val host: String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        checkAllowed(request.method, request.url.scheme, request.url.host, request.url.port, host)
        return chain.proceed(request)
    }

    companion object {
        /** @throws ConsoleRequestBlockedException unless this is an HTTPS GET to [configuredHost]:443. */
        fun checkAllowed(method: String, scheme: String, host: String, port: Int, configuredHost: String) {
            if (method != "GET") throw ConsoleRequestBlockedException("Blocked non-GET request")
            if (scheme != "https" || port != Pins.HTTPS_PORT) throw ConsoleRequestBlockedException("Blocked non-HTTPS request")
            if (configuredHost.isEmpty() || !host.equals(configuredHost, ignoreCase = true)) {
                throw ConsoleRequestBlockedException("Blocked request to another host")
            }
        }
    }
}

/**
 * The single place that builds network clients. Everything the app sends goes to the one console
 * the user configured, over TLS pinned to that console's certificate, and only ever as a GET.
 */
object ConsoleHttp {
    private const val TAG = "ProtectTV"
    const val API_KEY_HEADER = "X-API-Key"

    @Volatile
    private var pins: PinStore = InMemoryPinStore()
    private val clients = ConcurrentHashMap<String, OkHttpClient>()
    private val rtspsFactories = ConcurrentHashMap<String, SSLSocketFactory>()
    private val alert = MutableStateFlow<ConsoleCertificateChangedException?>(null)

    /**
     * The most recent certificate mismatch seen on any connection (HTTPS or RTSPS), or null.
     * Cleared by [trustNewCertificate], [forgetCertificate], [dismissAlert], [retainAlertFor], and
     * as soon as a later handshake on the same host and port presents the pinned certificate
     * again, so it never outlives the condition it reports. Observable from Compose.
     *
     * Use [consoleCertificateChange] / [streamCertificateChange] to decide whether it concerns
     * what is on screen; never act on it without checking its host and port.
     */
    val certificateAlert: StateFlow<ConsoleCertificateChangedException?> get() = alert

    /** Drops [change] if it is still the pending alert, so the failing connection is tried afresh. */
    fun dismissAlert(change: ConsoleCertificateChangedException) {
        alert.compareAndSet(change, null)
    }

    /** Drops a pending alert that belongs to a console other than [host] (the address was changed). */
    fun retainAlertFor(host: String?) {
        val current = alert.value ?: return
        val h = ConsoleInput.validateHost(host).value
        if (h == null || !current.host.equals(h, ignoreCase = true)) alert.compareAndSet(current, null)
    }

    private fun clearAlert(host: String, port: Int) {
        val current = alert.value ?: return
        if (current.port == port && current.host.equals(host, ignoreCase = true)) alert.compareAndSet(current, null)
    }

    /** Call once from the activity. Until then pins only live in memory. */
    fun init(context: Context) {
        if (pins is PrefsPinStore) return
        pins = PrefsPinStore(context)
        reset()
    }

    /** For tests. */
    internal fun usePinStore(store: PinStore) {
        pins = store
        reset()
        alert.value = null
    }

    private fun reset() {
        clients.values.forEach { it.connectionPool.evictAll() }
        clients.clear()
        rtspsFactories.clear()
    }

    // ---- pins ----

    /** The pinned SHA-256 fingerprint for the console's HTTPS (or another [port]'s) certificate. */
    fun pinnedFingerprint(host: String, port: Int = Pins.HTTPS_PORT): String? {
        val h = ConsoleInput.validateHost(host).value ?: return null
        return pins.get(Pins.key(h, port))
    }

    /**
     * "Trust new certificate": replaces the pin named in [change] with the certificate that was
     * presented, then drops cached connections so the next request handshakes afresh.
     */
    fun trustNewCertificate(change: ConsoleCertificateChangedException) {
        if (!Pins.isFingerprint(change.presented)) return
        synchronized(pins) { pins.put(Pins.key(change.host, change.port), change.presented) }
        dropConnections(change.host)
        if (alert.value?.let { it.host == change.host && it.port == change.port } == true) alert.value = null
        Log.i(TAG, "Console certificate pin replaced by the user")
    }

    /** Forgets every pin for [host] (all ports); the next connection pins whatever is presented. */
    fun forgetCertificate(host: String) {
        val h = ConsoleInput.validateHost(host).value ?: return
        synchronized(pins) {
            pins.keys().filter { it.startsWith("$h|") }.forEach { pins.remove(it) }
        }
        dropConnections(h)
        if (alert.value?.host == h) alert.value = null
    }

    private fun dropConnections(host: String) {
        clients.remove(host.lowercase())?.connectionPool?.evictAll()
        rtspsFactories.keys.filter { it.startsWith("${host.lowercase()}|") }.forEach { rtspsFactories.remove(it) }
    }

    internal fun trustManager(host: String, port: Int): PinningTrustManager =
        PinningTrustManager(host, port, pins, onMismatch = { alert.value = it }, onMatch = { clearAlert(host, port) })

    private fun socketFactory(tm: X509TrustManager): SSLSocketFactory {
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf<TrustManager>(tm), SecureRandom())
        return context.socketFactory
    }

    /**
     * Socket factory for RTSPS playback, enforcing the same trust-on-first-use pinning. The
     * stream port can present a different certificate from the web port, so each port has its
     * own pin. [host] must be the configured console address and [port] the console's RTSPS port
     * ([Pins.RTSPS_PORT]): a first-use pin is never created for a port the console merely named.
     */
    fun rtspsSocketFactory(host: String, port: Int): SSLSocketFactory {
        val h = ConsoleInput.validateHost(host).value
            ?: throw IllegalArgumentException("Invalid console address")
        if (port != Pins.RTSPS_PORT) throw IllegalArgumentException("Unsupported stream port")
        return rtspsFactories.getOrPut(Pins.key(h, port)) { socketFactory(trustManager(h, port)) }
    }

    // ---- HTTP client ----

    /** The pinned, GET-only client for [host] (already validated). One per console, reused. */
    internal fun client(host: String): OkHttpClient = clients.getOrPut(host.lowercase()) {
        val tm = trustManager(host.lowercase(), Pins.HTTPS_PORT)
        val guard = ConsoleGuardInterceptor(host.lowercase())
        OkHttpClient.Builder()
            .sslSocketFactory(socketFactory(tm), tm)
            // Hostname verification is deliberately permissive, and ONLY because identity is
            // established by the certificate pin above: consoles are addressed by IP address and
            // present a self-signed certificate whose names never match. The pin is checked on
            // every handshake, so a certificate for any name is accepted only if it is the pinned one.
            .hostnameVerifier { _, _ -> true }
            // Never follow redirects: a redirect could carry the X-API-Key header to another host.
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(guard)
            .addNetworkInterceptor(guard)
            .connectTimeout(8, TimeUnit.SECONDS)
            // The Network Integration API can stall for tens of seconds before answering.
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    /** The validated settings for one console, or a [ConsoleConfigException] to throw. */
    class Target internal constructor(val host: String, internal val apiKey: String)

    /** @throws ConsoleConfigException with a fixed message if either value is unusable. */
    fun target(host: String?, apiKey: String?): Target {
        val h = ConsoleInput.validateHost(host)
        val k = ConsoleInput.validateApiKey(apiKey)
        return Target(
            h.value ?: throw ConsoleConfigException(h.error ?: ConsoleInput.HOST_INVALID),
            k.value ?: throw ConsoleConfigException(k.error ?: ConsoleInput.KEY_INVALID),
        )
    }

    /** Builds the only kind of request this app sends: GET https://host/<absolutePath>. */
    internal fun request(target: Target, absolutePath: String, accept: String): Request {
        if (!absolutePath.startsWith("/") || absolutePath.startsWith("//") || absolutePath.any { it.isWhitespace() || it == '\\' || it == '#' }) {
            throw ConsoleRequestBlockedException("Blocked malformed path")
        }
        return Request.Builder()
            .url("https://${target.host}$absolutePath")
            .header(API_KEY_HEADER, target.apiKey)
            .header("Accept", accept)
            .get()
            .build()
    }

    /** Blocking GET. Call from a background thread. The caller must close the response. */
    @Throws(IOException::class)
    internal fun execute(target: Target, absolutePath: String, accept: String = "application/json"): Response =
        try {
            client(target.host).newCall(request(target, absolutePath, accept)).execute()
        } catch (e: IllegalArgumentException) {
            // URL/header builders quote their input in the message; never let that travel.
            throw ConsoleRequestBlockedException("Blocked malformed request")
        }

    /**
     * Cancellable GET transport rooted at [basePath] (e.g. "/proxy/network/integration") on the
     * console. Invalid settings surface as a [ConsoleConfigException] from each call.
     */
    fun transport(host: String?, apiKey: String?, basePath: String): ConsoleTransport = ConsoleTransport { path ->
        val target = target(host, apiKey)
        val call = try {
            client(target.host).newCall(request(target, basePath + path, "application/json"))
        } catch (e: IllegalArgumentException) {
            throw ConsoleRequestBlockedException("Blocked malformed request")
        }
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val reply = try {
                        response.use { HttpReply(it.code, it.body?.string().orEmpty(), it.headers.getDate("Date")?.time) }
                    } catch (e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                        return
                    }
                    if (cont.isActive) cont.resume(reply)
                }
            })
        }
    }

    /** Logs a failure without its message or stack trace: class names and HTTP status only. */
    fun logFailure(what: String, error: Throwable?) {
        Log.w(TAG, "$what: ${SafeErrors.logText(error)}")
    }
}
