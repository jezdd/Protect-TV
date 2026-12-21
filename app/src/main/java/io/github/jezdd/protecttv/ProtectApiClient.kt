package io.github.jezdd.protecttv

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException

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
    /** False if the console couldn't be asked which streams are on (e.g. a network blip). */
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

/**
 * A failure talking to UniFi Protect. The message is always one of the fixed sentences in
 * [SafeErrors] (or below), safe to show on screen; the original error is kept as [cause] so a
 * certificate change can still be detected with [findCertificateChange].
 */
class ProtectApiException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The Protect console's name and MAC address (from Protect's /nvrs). */
data class ConsoleInfo(val name: String?, val mac: String?)

/**
 * Turns a stream URL supplied by the console into the URL the player opens, or null if the value
 * can't be trusted (the stream is then treated as unavailable).
 *
 * Only the port, path and query are taken from [consoleUrl], and only after it parses as an
 * rtsp(s):// URL with a path starting with '/' and no user-info part. The host always comes from
 * [configuredHost], so a hostile or garbled value (for example "@evil.example/x", which naive
 * concatenation would turn into rtsp://console:7447@evil.example/x) can never redirect playback.
 *
 * By default the console's plain RTSP port (7447) is used, which ExoPlayer plays reliably; with
 * [useRtsps] the encrypted form is used, always on port 7441.
 */
internal fun buildPlayableUrl(configuredHost: String, consoleUrl: String?, useRtsps: Boolean): String? {
    val host = ConsoleInput.validateHost(configuredHost).value ?: return null
    val raw = consoleUrl?.trim().orEmpty()
    if (raw.isEmpty() || raw.length > 2048) return null
    if (raw.any { it.code < 0x21 || it.code > 0x7E || it == '\\' }) return null
    val uri = try {
        URI(raw)
    } catch (e: URISyntaxException) {
        return null
    }
    val scheme = uri.scheme?.lowercase()
    if (scheme != "rtsps" && scheme != "rtsp") return null
    if (uri.isOpaque) return null
    val authority = uri.rawAuthority ?: return null
    if (uri.host == null || uri.rawUserInfo != null || '@' in authority) return null
    val path = uri.rawPath
    if (path.isNullOrEmpty() || !path.startsWith("/") || path == "/") return null
    if (uri.port != -1 && uri.port !in 1..65535) return null
    val sourcePort = uri.port.takeIf { it != -1 }
    val result = if (useRtsps) {
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        // Always the console's RTSPS port, whatever port the reply named: the certificate pin
        // for the stream is then made for one known port only, never one chosen by the reply.
        "rtsps://$host:${Pins.RTSPS_PORT}$path$query"
    } else {
        "rtsp://$host:${if (sourcePort == null || sourcePort == Pins.RTSPS_PORT) 7447 else sourcePort}$path"
    }
    // Belt and braces: whatever was assembled must still point at the configured console.
    val check = try {
        URI(result)
    } catch (e: URISyntaxException) {
        return null
    }
    if (check.rawUserInfo != null || !host.equals(check.host, ignoreCase = true)) return null
    return result
}

/**
 * What a failed snapshot read means: nothing to show (null) for ordinary failures, but a
 * certificate change is rethrown so it can't be mistaken for a missing picture and retried forever.
 */
internal fun snapshotFailure(error: Exception): ByteArray? {
    findCertificateChange(error)?.let { throw it }
    return null
}

/**
 * Reads the stream URLs out of a /rtsps-stream reply, keeping only qualities that are switched on
 * and whose URL passes [buildPlayableUrl]'s checks.
 */
internal fun parseStreamUrls(body: String, configuredHost: String): Map<String, String> {
    val json = JSONObject(body)
    val result = mutableMapOf<String, String>()
    for (q in listOf("high", "medium", "low")) {
        val url = (if (json.isNull(q)) null else json.opt(q) as? String)?.trim()
        if (!url.isNullOrEmpty() && buildPlayableUrl(configuredHost, url, useRtsps = true) != null) result[q] = url
    }
    return result
}

/**
 * Client for the UniFi Protect local Integration API (UniFi Protect 5.3+), authenticated with
 * X-API-Key. Read-only: every request is a GET, sent through [ConsoleHttp] (pinned TLS, no
 * redirects, configured host only).
 */
class ProtectApiClient(host: String, private val apiKey: String) {

    private val hostInput = host

    /** Validated bare host/IP, without scheme, path or port. Empty if the stored value is invalid. */
    val host: String = ConsoleInput.validateHost(host).value.orEmpty()

    /** @throws ConsoleConfigException if the stored address or key is unusable. */
    private fun target(): ConsoleHttp.Target = ConsoleHttp.target(hostInput, apiKey)

    suspend fun fetchCameras(): List<ProtectCamera> = withContext(Dispatchers.IO) {
        val body = execute("/cameras")
        val array = try {
            JSONArray(body)
        } catch (e: Exception) {
            throw ProtectApiException(SafeErrors.BAD_REPLY, e)
        }

        val connected = (0 until array.length())
            .mapNotNull { array.optJSONObject(it) }
            .filter { it.opt("state") == "CONNECTED" }
            // The id goes into request paths, so ignore anything that doesn't look like one.
            .filter { ConsoleInput.isSafePathId(it.opt("id") as? String) }

        coroutineScope {
            connected.map { obj ->
                async {
                    val id = obj.getString("id")
                    val name = (if (obj.isNull("name")) null else obj.opt("name") as? String)
                        ?.trim().orEmpty().ifBlank { "Camera" }
                    val streams = getStreams(id)
                    val hasAudio = obj.optBoolean("isMicEnabled", true) && obj.optInt("micVolume", 100) > 0
                    ProtectCamera(id, name, streams ?: emptyMap(), hasAudio, streamsChecked = streams != null)
                }
            }.awaitAll()
        }.sortedBy { it.name.lowercase() }
    }

    /**
     * The Protect console's display name (e.g. "Home NVR") and MAC address, from GET /nvrs.
     * Returns null on any failure: it's only used in the header, so it must never stop the cameras loading.
     */
    suspend fun fetchConsoleInfo(): ConsoleInfo? = withContext(Dispatchers.IO) {
        try {
            val body = execute("/nvrs").trim()
            // Documented as a single object; accept an array too, to be safe across Protect versions.
            val nvr = if (body.startsWith("[")) JSONArray(body).optJSONObject(0) else JSONObject(body)
            nvr?.let {
                fun text(key: String) = (if (it.isNull(key)) null else it.opt(key) as? String)?.trim()?.takeIf { v -> v.isNotEmpty() }
                ConsoleInfo(name = text("name"), mac = text("mac"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ConsoleHttp.logFailure("Couldn't read console info", e)
            null
        }
    }

    /**
     * Returns the RTSPS streams the camera already has switched on. Read-only: this app never
     * creates, changes or removes streams, because other apps may rely on the existing links.
     * Qualities that are off are simply not used (the grid falls back to snapshots).
     */
    private fun getStreams(cameraId: String): Map<String, String>? {
        val streams = try {
            parseStreamUrls(execute("/cameras/$cameraId/rtsps-stream"), host)
        } catch (e: Exception) {
            ConsoleHttp.logFailure("Couldn't read camera streams", e)
            null
        }
        Log.i(TAG, "Camera streams switched on: ${streams?.keys ?: "unknown"}")
        return streams
    }

    /**
     * JPEG snapshot of a camera, or null if unavailable. Blocking: call from Dispatchers.IO.
     *
     * @throws ConsoleCertificateChangedException if the console no longer presents its pinned
     *   certificate. That is never reported as "no image": the caller must stop and tell the user.
     */
    @Throws(ConsoleCertificateChangedException::class)
    fun fetchSnapshot(cameraId: String): ByteArray? = try {
        if (!ConsoleInput.isSafePathId(cameraId)) null
        else ConsoleHttp.execute(target(), "$BASE/cameras/$cameraId/snapshot", accept = "image/jpeg")
            .use { r -> if (r.isSuccessful) r.body?.bytes() else null }
    } catch (e: Exception) {
        snapshotFailure(e)
    }

    /**
     * Converts a console stream URL into the one the player should open, always addressed to the
     * configured console. Null if the console-supplied value fails validation: treat the stream
     * as unavailable. See [buildPlayableUrl].
     */
    fun playableUrl(url: String, useRtsps: Boolean): String? = buildPlayableUrl(host, url, useRtsps)

    /** GET [path] below the Protect API base and return the body, or throw a safe-to-show error. */
    private fun execute(path: String): String {
        try {
            ConsoleHttp.execute(target(), BASE + path).use { resp ->
                if (!resp.isSuccessful) throw ConsoleHttpException(resp.code)
                return resp.body?.string().orEmpty()
            }
        } catch (e: ConsoleHttpException) {
            throw ProtectApiException(httpError(e.code), e)
        } catch (e: IOException) {
            throw ProtectApiException(SafeErrors.userText(e), e)
        }
    }

    private fun httpError(code: Int): String = when (code) {
        404 -> PROTECT_NOT_FOUND
        else -> SafeErrors.httpText(code)
    }

    companion object {
        private const val TAG = "ProtectTV"
        private const val BASE = "/proxy/protect/integration/v1"
        const val PROTECT_NOT_FOUND = "UniFi Protect Integration API not found. Update UniFi Protect to version 5.3 or later."
    }
}
