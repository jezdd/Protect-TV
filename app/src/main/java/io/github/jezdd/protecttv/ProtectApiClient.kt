package io.github.jezdd.protecttv

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class ProtectCamera(
    val id: String,
    val name: String,
    /** Quality name ("high", "medium", "low") -> rtsps:// URL as returned by the console. */
    val streams: Map<String, String>,
    /**
     * Whether the camera's microphone is on. With it off, the RTSP stream still advertises an
     * audio track but never sends audio, and the player would wait for it forever.
     */
    val hasAudio: Boolean,
    /** False if it isn't known for sure which streams are on (e.g. a network blip, or a link that made no sense). */
    val streamsChecked: Boolean = true,
) {
    /** RTSP is switched off for every quality: no live video, snapshots only. */
    val rtspOff: Boolean get() = streamsChecked && streams.isEmpty()

    /** RTSP is on, but only "high", which is too heavy for live grid tiles. */
    val highOnly: Boolean get() = streamsChecked && streams.isNotEmpty() && streams["medium"] == null && streams["low"] == null

    /**
     * Lightweight stream for live grid tiles. Never "high": several full-resolution decodes at
     * once exhaust a FireStick's memory and the system kills the app. Null -> tile shows snapshots.
     */
    fun gridStream(cameraCount: Int): String? =
        // Medium (~720p) looks sharp on a TV-sized tile and a FireStick can decode up to 4 at once;
        // beyond that, drop to low (~360p) to stay within memory.
        if (cameraCount <= 4) streams["medium"] ?: streams["low"] else streams["low"] ?: streams["medium"]

    /** Best stream, used for full-screen playback. */
    val liveStream: String? get() = streams["high"] ?: streams["medium"] ?: streams["low"]
}

class ProtectApiException(message: String) : Exception(message)

/** The Protect console's name and MAC address (from Protect's /nvrs). */
data class ConsoleInfo(val name: String?, val mac: String?)

/** Where the console appears in the UniFi Network API. */
data class NetworkDeviceRef(val siteId: String, val deviceId: String)

/** Latest console load, from the UniFi Network API. Any value may be missing. */
data class ConsoleStats(val cpuPct: Double?, val memPct: Double?, val uptimeSec: Long?)

/** The key or console has no UniFi Network Integration API (HTTP 401/403/404): stop asking. */
class NetworkApiUnavailable(message: String) : Exception(message)

/**
 * UniFi consoles ship with a self-signed certificate, so on the local network we accept it.
 * Traffic never leaves the LAN: the only host contacted is the console address you enter.
 */
object SslHelper {
    val trustAllManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }

    val sslSocketFactory: SSLSocketFactory by lazy {
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        sslContext.socketFactory
    }
}

/** The stream links a console reply contained. [complete] is false if any had to be ignored. */
internal data class StreamLinks(val links: Map<String, String>, val complete: Boolean)

/** Reads the streams that are switched on, ignoring any link that isn't a proper stream link. */
internal fun parseStreamLinks(body: String, host: String): StreamLinks {
    val json = JSONObject(body)
    val all = listOf("high", "medium", "low")
        .associateWith { json.optString(it, "") }
        .filterValues { it.isNotBlank() && it != "null" }
    val good = all.filterValues { buildPlayableUrl(host, it, useRtsps = false) != null }
    return StreamLinks(good, complete = good.size == all.size)
}

/** Client for the UniFi Protect local Integration API (UniFi Protect 5.3+), authenticated with X-API-Key. */
class ProtectApiClient(host: String, apiKey: String) {

    private val checkedHost = ConsoleInput.validateHost(host)
    private val checkedKey = ConsoleInput.validateApiKey(apiKey)

    /** Bare host/IP the user typed, without scheme, path or port. Empty if it isn't valid. */
    val host: String = checkedHost.value.orEmpty()

    /** Can only read, and only from [host]. */
    private val client by lazy { sharedClient.limitedToConsole(this.host) }

    private val base = "https://${this.host}/proxy/protect/integration/v1"

    /** A read request to the console. Nothing is sent if the saved address or key isn't valid. */
    private fun request(url: String, accept: String = "application/json"): Request {
        (checkedHost.error ?: checkedKey.error)?.let { throw ProtectApiException(it) }
        return Request.Builder().url(url)
            .header("X-API-Key", checkedKey.value.orEmpty())
            .header("Accept", accept)
            .get()
            .build()
    }

    suspend fun fetchCameras(): List<ProtectCamera> = withContext(Dispatchers.IO) {
        val body = execute(request("$base/cameras"))
        val array = try {
            JSONArray(body)
        } catch (e: Exception) {
            throw ProtectApiException("Unexpected reply from ${this@ProtectApiClient.host}. Is this a UniFi Protect console?")
        }

        val connected = (0 until array.length())
            .map { array.getJSONObject(it) }
            .filter { it.optString("state") == "CONNECTED" }

        coroutineScope {
            connected.map { obj ->
                async {
                    val id = obj.getString("id")
                    val name = obj.optString("name").ifBlank { "Camera" }
                    val streams = getStreams(id, name)
                    val hasAudio = obj.optBoolean("isMicEnabled", true) && obj.optInt("micVolume", 100) > 0
                    Log.i(TAG, "Camera \"$name\" audio: ${if (hasAudio) "on" else "off"}")
                    ProtectCamera(id, name, streams?.links ?: emptyMap(), hasAudio, streamsChecked = streams?.complete == true)
                }
            }.awaitAll()
        }.sortedBy { it.name.lowercase() }
    }

    /**
     * The Protect console's display name (e.g. "Home NVR") and MAC address, from GET /nvrs.
     * Returns null on any failure: it's only used in the header, so it must never stop the cameras loading.
     */
    suspend fun fetchConsoleInfo(): ConsoleInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val body = execute(request("$base/nvrs")).trim()
            // Documented as a single object; accept an array too, to be safe across Protect versions.
            val nvr = if (body.startsWith("[")) JSONArray(body).optJSONObject(0) else JSONObject(body)
            nvr?.let {
                ConsoleInfo(
                    name = it.optString("name").trim().takeIf { n -> n.isNotEmpty() && n != "null" },
                    mac = it.optString("mac").takeIf { m -> m.isNotBlank() && m != "null" },
                )
            }
        }.onFailure { Log.w(TAG, "Couldn't read console info: ${it.message}") }
            .getOrNull()
            ?.also { Log.i(TAG, "Connected to console \"${it.name}\"") }
    }

    // ---- UniFi Network Integration API (read-only), for the console's CPU / memory / uptime ----

    private val networkBase = "https://${this.host}/proxy/network/integration/v1"

    /** GET only. 401/403/404 mean this key or console has no Network API: [NetworkApiUnavailable]. */
    private fun networkGet(path: String): JSONObject {
        client.newCall(request(networkBase + path)).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403 || resp.code == 404) throw NetworkApiUnavailable("HTTP ${resp.code}")
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return JSONObject(text)
        }
    }

    /**
     * Finds the console in the Network app's device list: by MAC address (from Protect), or
     * failing that the first UniFi OS gateway / NVR. Null if it isn't listed.
     */
    suspend fun findConsoleInNetwork(consoleMac: String?): NetworkDeviceRef? = withContext(Dispatchers.IO) {
        val wanted = consoleMac?.let(::normalizeMac)
        var fallback: NetworkDeviceRef? = null
        val sites = networkGet("/sites").optJSONArray("data") ?: return@withContext null
        for (i in 0 until sites.length()) {
            val siteId = sites.getJSONObject(i).optString("id")
            val devices = networkGet("/sites/$siteId/devices?limit=200").optJSONArray("data") ?: continue
            for (j in 0 until devices.length()) {
                val d = devices.getJSONObject(j)
                val ref = NetworkDeviceRef(siteId, d.optString("id"))
                if (wanted != null && normalizeMac(d.optString("macAddress")) == wanted) return@withContext ref
                if (fallback == null && CONSOLE_MODELS.containsMatchIn(d.optString("model"))) fallback = ref
            }
        }
        fallback
    }

    /** Latest CPU / memory / uptime for the console. */
    suspend fun fetchConsoleStats(ref: NetworkDeviceRef): ConsoleStats = withContext(Dispatchers.IO) {
        val json = networkGet("/sites/${ref.siteId}/devices/${ref.deviceId}/statistics/latest")
        fun num(key: String): Double? = if (json.has(key) && !json.isNull(key)) json.optDouble(key).takeIf { !it.isNaN() } else null
        ConsoleStats(
            cpuPct = num("cpuUtilizationPct"),
            memPct = num("memoryUtilizationPct"),
            uptimeSec = num("uptimeSec")?.toLong(),
        )
    }

    private fun normalizeMac(mac: String): String = mac.filter { it.isLetterOrDigit() }.lowercase()

    /**
     * Returns the RTSPS streams the camera already has switched on. Read-only: this app never
     * creates, changes or removes streams, because other apps may rely on the existing links.
     * Qualities that are off are simply not used (the grid falls back to snapshots).
     */
    private fun getStreams(cameraId: String, cameraName: String): StreamLinks? {
        val streams = runCatching {
            parseStreamLinks(execute(request("$base/cameras/$cameraId/rtsps-stream")), host)
        }.onFailure { Log.w(TAG, "Couldn't read streams for $cameraName: ${it.message}") }
            .getOrNull()
        Log.i(TAG, "Camera \"$cameraName\" streams switched on: ${streams?.links?.keys ?: "unknown"}")
        return streams
    }

    /** JPEG snapshot of a camera, or null if unavailable. Blocking: call from Dispatchers.IO. */
    fun fetchSnapshot(cameraId: String): ByteArray? = runCatching {
        client.newCall(
            request("$base/cameras/$cameraId/snapshot", accept = "image/jpeg")
        ).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
    }.getOrNull()

    /** The link the player should open for one of the console's stream links. See [buildPlayableUrl]. */
    fun playableUrl(link: String, useRtsps: Boolean): String? = buildPlayableUrl(host, link, useRtsps)

    private fun execute(req: Request): String {
        try {
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw ProtectApiException(httpError(resp.code))
                return text
            }
        } catch (e: ProtectApiException) {
            throw e
        } catch (e: UnknownHostException) {
            throw ProtectApiException("Can't find a console at \"$host\". Check the IP address.")
        } catch (e: ConnectException) {
            throw ProtectApiException("Couldn't connect to $host. Check the IP address and that this TV is on the same network as the console.")
        } catch (e: SocketTimeoutException) {
            throw ProtectApiException("$host didn't respond in time. Check the IP address.")
        } catch (e: IOException) {
            Log.w(TAG, "Request failed: ${e.javaClass.simpleName}")
            throw ProtectApiException("Network error while talking to $host. Check the connection and try again.")
        }
    }

    private fun httpError(code: Int): String = when (code) {
        401, 403 -> "The API key was rejected (HTTP $code). Create a new one in UniFi OS → Settings → Control Plane → Integrations."
        404 -> "UniFi Protect Integration API not found (HTTP 404). Update UniFi Protect to version 5.3 or later."
        in 300..399 -> "$host tried to send the app to another address, so it stopped (HTTP $code). Check this is your UniFi console's IP address."
        else -> "The console returned an error (HTTP $code)."
    }

    companion object {
        private const val TAG = "ProtectTV"
        private val CONSOLE_MODELS = Regex("Dream Machine|Dream Router|Cloud Gateway|Cloud Key|UDM|UDR|UCG|UXG|UNVR|UCK|NVR", RegexOption.IGNORE_CASE)

        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .sslSocketFactory(SslHelper.sslSocketFactory, SslHelper.trustAllManager)
                .hostnameVerifier { _, _ -> true }
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
        }
    }
}
