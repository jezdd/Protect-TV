package io.github.jezdd.protecttv

import kotlinx.coroutines.CancellationException
import org.json.JSONException
import java.io.IOException

/** Outcome of one Network API read. */
sealed class NetResult<out T> {
    data class Ok<T>(val value: T) : NetResult<T>()

    /**
     * This key or console has no UniFi Network Integration API access: HTTP 401/403 on any
     * call, or 404 on the entry points (/info, /sites). Not transient; asking again won't help
     * until the user changes something.
     */
    data class NoAccess(val httpCode: Int) : NetResult<Nothing>()

    /**
     * HTTP 404 below a site: this Network version doesn't have the endpoint (the 10.0 lists),
     * or the device has gone. Treat the data as "not available".
     */
    data class NotFound(val httpCode: Int = 404) : NetResult<Nothing>()

    /** The console's certificate no longer matches the pinned one. Needs the user. */
    data class CertificateChanged(val change: ConsoleCertificateChangedException) : NetResult<Nothing>()

    /** Anything else: timeouts, connection errors, 5xx, an unreadable reply. Worth retrying. */
    data class Failure(val error: Throwable, val httpCode: Int? = null) : NetResult<Nothing>() {
        /** Fixed sentence, safe to show. */
        val userText: String get() = SafeErrors.userText(error)
    }

    fun valueOrNull(): T? = (this as? Ok<T>)?.value
}

/**
 * Typed, read-only client for the UniFi Network Integration API
 * (https://console/proxy/network/integration/v1/...). GET only, by construction: [ConsoleTransport]
 * has no other verb, and [ConsoleHttp] refuses anything else on the wire.
 *
 * Deliberately not called: wifi broadcast details, hotspot vouchers and guests (they return secrets).
 */
class NetworkApi(private val transport: ConsoleTransport, private val clock: () -> Long = System::currentTimeMillis) {

    constructor(host: String, apiKey: String) : this(ConsoleHttp.transport(host, apiKey, BASE_PATH))

    suspend fun fetchInfo(): NetResult<NetworkInfo> =
        get("/v1/info", entryPoint = true) { body, _ -> NetworkParser.parseInfo(body) }

    suspend fun fetchSites(): NetResult<List<NetSite>> =
        getAll("/v1/sites", entryPoint = true, parse = NetworkParser::parseSites)

    suspend fun fetchDevices(siteId: String): NetResult<List<NetDevice>> =
        site(siteId) { getAll("/v1/sites/$siteId/devices", parse = NetworkParser::parseDevices) }

    /** Details for one device: adds uplink, adoption time, ports and radios. */
    suspend fun fetchDevice(siteId: String, deviceId: String): NetResult<NetDevice> =
        device(siteId, deviceId) { get("/v1/sites/$siteId/devices/$deviceId") { body, _ -> NetworkParser.parseDevice(body) } }

    suspend fun fetchDeviceStats(siteId: String, deviceId: String): NetResult<NetDeviceStats> =
        device(siteId, deviceId) {
            get("/v1/sites/$siteId/devices/$deviceId/statistics/latest") { body, serverTime ->
                NetworkParser.parseDeviceStats(body, fetchedAt = serverTime ?: clock())
            }
        }

    suspend fun fetchClients(siteId: String): NetResult<List<NetClient>> =
        site(siteId) { getAll("/v1/sites/$siteId/clients", parse = NetworkParser::parseClients) }

    suspend fun fetchNetworks(siteId: String): NetResult<List<NetNetwork>> =
        site(siteId) { getAll("/v1/sites/$siteId/networks", parse = NetworkParser::parseNetworks) }

    suspend fun fetchWifi(siteId: String): NetResult<List<NetWifi>> =
        site(siteId) { getAll("/v1/sites/$siteId/wifi/broadcasts", parse = NetworkParser::parseWifi) }

    suspend fun fetchWans(siteId: String): NetResult<List<NetWan>> =
        site(siteId) { getAll("/v1/sites/$siteId/wans", parse = NetworkParser::parseWans) }

    /** Devices waiting to be adopted (not site-scoped). */
    suspend fun fetchPendingDevices(): NetResult<List<NetPendingDevice>> =
        getAll("/v1/pending-devices", parse = NetworkParser::parsePendingDevices)

    // ---- plumbing ----

    private inline fun <T> site(siteId: String, block: () -> NetResult<T>): NetResult<T> =
        if (ConsoleInput.isSafePathId(siteId)) block() else NetResult.Failure(ConsoleRequestBlockedException("Blocked unsafe id"))

    private inline fun <T> device(siteId: String, deviceId: String, block: () -> NetResult<T>): NetResult<T> =
        if (ConsoleInput.isSafePathId(siteId) && ConsoleInput.isSafePathId(deviceId)) block()
        else NetResult.Failure(ConsoleRequestBlockedException("Blocked unsafe id"))

    private suspend fun <T> get(path: String, entryPoint: Boolean = false, parse: (String, Long?) -> T): NetResult<T> {
        val reply = try {
            transport.get(path)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            findCertificateChange(e)?.let { return NetResult.CertificateChanged(it) }
            return NetResult.Failure(e)
        }
        return when {
            reply.code == 401 || reply.code == 403 -> NetResult.NoAccess(reply.code)
            reply.code == 404 -> if (entryPoint) NetResult.NoAccess(404) else NetResult.NotFound(404)
            !reply.isSuccessful -> NetResult.Failure(ConsoleHttpException(reply.code), reply.code)
            else -> try {
                NetResult.Ok(parse(reply.body, reply.serverTimeMs))
            } catch (e: JSONException) {
                NetResult.Failure(e)
            } catch (e: RuntimeException) {
                NetResult.Failure(IOException("Unreadable reply"))
            }
        }
    }

    /** Reads every page: limit=200, offset += count until totalCount is reached. */
    private suspend fun <T> getAll(
        path: String,
        entryPoint: Boolean = false,
        parse: (String) -> NetPage<T>,
    ): NetResult<List<T>> {
        val all = ArrayList<T>()
        var offset = 0L
        repeat(MAX_PAGES) {
            val page = when (val r = get("$path?limit=$PAGE_SIZE&offset=$offset", entryPoint) { body, _ -> parse(body) }) {
                is NetResult.Ok -> r.value
                is NetResult.NoAccess -> return r
                is NetResult.NotFound -> return r
                is NetResult.CertificateChanged -> return r
                is NetResult.Failure -> return r
            }
            all += page.items
            offset += page.count
            if (page.count <= 0 || offset >= page.totalCount) return NetResult.Ok(all)
        }
        return NetResult.Ok(all)
    }

    companion object {
        const val BASE_PATH = "/proxy/network/integration"
        const val PAGE_SIZE = 200
        /** A runaway totalCount can't make this loop forever (50 pages = 10,000 entries). */
        const val MAX_PAGES = 50
    }
}
