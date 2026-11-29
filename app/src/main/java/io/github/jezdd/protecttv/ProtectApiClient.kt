package io.github.jezdd.protecttv

import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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
) {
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

/** Client for the UniFi Protect local Integration API (UniFi Protect 5.3+), authenticated with X-API-Key. */
class ProtectApiClient(host: String, private val apiKey: String) {

    /** Bare host/IP the user typed, without scheme, path or port. */
    val host: String = host.trim()
        .removePrefix("https://").removePrefix("http://")
        .substringBefore('/')
        .substringBefore(':')

    private val base = "https://${this.host}/proxy/protect/integration/v1"

    private fun request(path: String): Request.Builder =
        Request.Builder().url(base + path).header("X-API-Key", apiKey.trim())

    suspend fun fetchCameras(): List<ProtectCamera> = withContext(Dispatchers.IO) {
        val body = execute(request("/cameras").header("Accept", "application/json").get().build())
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
                    val streams = runCatching { getStreams(id, name) }.getOrDefault(emptyMap())
                    val hasAudio = obj.optBoolean("isMicEnabled", true) && obj.optInt("micVolume", 100) > 0
                    Log.i(TAG, "Camera \"$name\" audio: ${if (hasAudio) "on" else "off"}")
                    ProtectCamera(id, name, streams, hasAudio)
                }
            }.awaitAll()
        }.sortedBy { it.name.lowercase() }
    }

    /**
     * The Protect console's display name (e.g. "Home NVR"), from GET /nvrs. Returns null on any
     * failure: it's only shown in the header, so it must never stop the cameras loading.
     */
    suspend fun fetchServerName(): String? = withContext(Dispatchers.IO) {
        runCatching {
            val body = execute(request("/nvrs").header("Accept", "application/json").get().build()).trim()
            // Documented as a single object; accept an array too, to be safe across Protect versions.
            val nvr = if (body.startsWith("[")) JSONArray(body).optJSONObject(0) else JSONObject(body)
            nvr?.optString("name")?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
        }.onFailure { Log.w(TAG, "Couldn't read console name: ${it.message}") }
            .getOrNull()
            ?.also { Log.i(TAG, "Connected to console \"$it\"") }
    }

    /**
     * Returns the camera's RTSPS streams, asking the console to enable any missing quality.
     * Many consoles only have "high" enabled, but the grid needs "low"/"medium" to stay light.
     */
    private fun getStreams(cameraId: String, cameraName: String): Map<String, String> {
        val path = "/cameras/$cameraId/rtsps-stream"
        val streams = runCatching {
            parseStreams(execute(request(path).header("Accept", "application/json").get().build()))
        }.getOrDefault(emptyMap()).toMutableMap()

        if (!streams.keys.containsAll(ALL_QUALITIES)) {
            for (qualities in listOf(ALL_QUALITIES, listOf("medium", "low"), listOf("high"))) {
                val payload = JSONObject().put("qualities", JSONArray(qualities)).toString()
                    .toRequestBody("application/json".toMediaType())
                val created = runCatching {
                    parseStreams(execute(request(path).header("Accept", "application/json").post(payload).build()))
                }.onFailure { Log.w(TAG, "Enabling $qualities for $cameraName failed: ${it.message}") }
                    .getOrDefault(emptyMap())
                streams.putAll(created)
                if (streams.keys.containsAll(ALL_QUALITIES)) break
            }
        }
        Log.i(TAG, "Camera \"$cameraName\" streams available: ${streams.keys}")
        return streams
    }

    private fun parseStreams(body: String): Map<String, String> {
        val json = JSONObject(body)
        val result = mutableMapOf<String, String>()
        for (q in listOf("high", "medium", "low")) {
            val url = json.optString(q, "")
            if (url.isNotBlank() && url != "null") result[q] = url
        }
        return result
    }

    /** JPEG snapshot of a camera, or null if unavailable. Blocking: call from Dispatchers.IO. */
    fun fetchSnapshot(cameraId: String): ByteArray? = runCatching {
        client.newCall(
            request("/cameras/$cameraId/snapshot").header("Accept", "image/jpeg").get().build()
        ).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
    }.getOrNull()

    /**
     * Converts a console stream URL into the one the player should open.
     * By default we use the console's plain RTSP port (7447), which ExoPlayer plays reliably;
     * with [useRtsps] the encrypted rtsps://:7441 URL is used as-is.
     */
    fun playableUrl(url: String, useRtsps: Boolean): String {
        val uri = Uri.parse(url)
        val path = uri.encodedPath.orEmpty()
        return if (useRtsps) {
            val port = if (uri.port > 0) uri.port else 7441
            val query = uri.encodedQuery?.let { "?$it" }.orEmpty()
            "rtsps://$host:$port$path$query"
        } else {
            val port = if (uri.port <= 0 || uri.port == 7441) 7447 else uri.port
            "rtsp://$host:$port$path"
        }
    }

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
            throw ProtectApiException("Network error: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun httpError(code: Int): String = when (code) {
        401, 403 -> "The API key was rejected (HTTP $code). Create a new one in UniFi OS → Settings → Control Plane → Integrations."
        404 -> "UniFi Protect Integration API not found (HTTP 404). Update UniFi Protect to version 5.3 or later."
        else -> "The console returned an error (HTTP $code)."
    }

    companion object {
        private const val TAG = "ProtectTV"
        private val ALL_QUALITIES = listOf("high", "medium", "low")

        private val client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .sslSocketFactory(SslHelper.sslSocketFactory, SslHelper.trustAllManager)
                .hostnameVerifier { _, _ -> true }
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
        }
    }
}
