package io.github.jezdd.protecttv

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime

// Models for the UniFi Network Integration API (read-only), and the pure functions that parse
// them. Nothing here touches Android, so it is all unit-tested on the JVM.
//
// Parsing is defensive: every field is optional, a wrong type reads as "missing", and an enum
// value this app doesn't know maps to UNKNOWN. A missing value is null, never 0 or "".

data class NetworkInfo(val applicationVersion: String?)

data class NetSite(val id: String, val name: String?, val internalReference: String?)

enum class DeviceState(val label: String) {
    ONLINE("online"),
    OFFLINE("offline"),
    PENDING_ADOPTION("waiting for adoption"),
    UPDATING("updating"),
    GETTING_READY("getting ready"),
    ADOPTING("adopting"),
    DELETING("being removed"),
    CONNECTION_INTERRUPTED("connection interrupted"),
    ISOLATED("isolated"),
    U5G_INCORRECT_TOPOLOGY("wired incorrectly"),
    UNKNOWN("in an unknown state");

    /** Busy with something that normally finishes by itself. */
    val isTransitional: Boolean get() = this == UPDATING || this == GETTING_READY || this == ADOPTING || this == PENDING_ADOPTION
}

enum class LinkState { UP, DOWN, UNKNOWN }
enum class PoeState { UP, DOWN, LIMITED, UNKNOWN }
enum class ClientType { WIRED, WIRELESS, VPN, TELEPORT, UNKNOWN }
enum class AccessType { DEFAULT, GUEST, UNKNOWN }
enum class WifiSecurity(val label: String) {
    OPEN("Open"),
    WPA2_PERSONAL("WPA2"),
    WPA3_PERSONAL("WPA3"),
    WPA2_WPA3_PERSONAL("WPA2/WPA3"),
    WPA2_ENTERPRISE("WPA2 Enterprise"),
    WPA3_ENTERPRISE("WPA3 Enterprise"),
    WPA2_WPA3_ENTERPRISE("WPA2/WPA3 Enterprise"),
    UNKNOWN("Unknown"),
}

data class DeviceFeatures(val gateway: Boolean = false, val switching: Boolean = false, val accessPoint: Boolean = false)

data class NetPoe(val standard: String?, val enabled: Boolean?, val state: PoeState)

data class NetPort(
    val idx: Int?,
    val state: LinkState,
    /** RJ45, SFP, SFPPLUS, SFP28, QSFP28 or whatever the console says. */
    val connector: String?,
    val maxSpeedMbps: Int?,
    val speedMbps: Int?,
    val poe: NetPoe?,
)

data class NetRadio(
    val frequencyGHz: Double?,
    val channel: Int?,
    val channelWidthMHz: Int?,
    /** e.g. "802.11be". */
    val wlanStandard: String?,
)

/**
 * An adopted device. The device list gives the scalar fields and the feature names (the only
 * place "gateway" appears); the per-device details call adds [uplinkDeviceId], [adoptedAt],
 * [ports] and [radios], which are null when parsed from the list.
 */
data class NetDevice(
    /** Null if the console listed the device without one: no details or statistics can be read. */
    val id: String?,
    val name: String?,
    val model: String?,
    val mac: String?,
    /** For the gateway this can be its public (internet) address. */
    val ip: String?,
    val state: DeviceState,
    val firmwareVersion: String?,
    val firmwareUpdatable: Boolean?,
    val supported: Boolean?,
    val features: DeviceFeatures,
    val uplinkDeviceId: String? = null,
    /** Epoch milliseconds. */
    val adoptedAt: Long? = null,
    val ports: List<NetPort>? = null,
    val radios: List<NetRadio>? = null,
) {
    val displayName: String get() = name ?: model ?: "Device"
}

data class NetRadioStats(val frequencyGHz: Double?, val txRetriesPct: Double?)

data class NetDeviceStats(
    val uptimeSec: Long?,
    val cpuPct: Double?,
    val memPct: Double?,
    val loadAverage1Min: Double?,
    val loadAverage5Min: Double?,
    val loadAverage15Min: Double?,
    /** Bits per second on the link towards the parent device (for the gateway: its WAN side). */
    val uplinkTxBps: Long?,
    val uplinkRxBps: Long?,
    /** Epoch milliseconds. */
    val lastHeartbeatAt: Long?,
    val nextHeartbeatAt: Long?,
    val radios: List<NetRadioStats>,
    /**
     * When this reading was taken, by the console's own clock where it sent one (HTTP Date), so
     * heartbeat lateness can be judged without trusting this TV's clock. Epoch milliseconds.
     */
    val fetchedAt: Long? = null,
)

data class NetClient(
    val id: String?,
    val name: String?,
    val type: ClientType,
    val ip: String?,
    val mac: String?,
    /** Epoch milliseconds. */
    val connectedAt: Long?,
    val uplinkDeviceId: String?,
    val access: AccessType,
)

data class NetNetwork(val id: String?, val name: String?, val vlanId: Int?, val enabled: Boolean?, val isDefault: Boolean?)

data class NetWifi(
    val id: String?,
    /** The SSID. */
    val name: String?,
    val enabled: Boolean?,
    /** Bands it is broadcast on, e.g. [2.4, 5.0, 6.0]. Empty when the console doesn't say. */
    val frequenciesGHz: List<Double>,
    val security: WifiSecurity,
)

data class NetWan(val id: String?, val name: String?)

data class NetPendingDevice(val mac: String?, val ip: String?, val model: String?, val state: DeviceState)

/** One page of a paginated list. */
data class NetPage<T>(val items: List<T>, val offset: Long, val count: Int, val totalCount: Long)

/** UniFi OS consoles and gateways, by model name. Used when the device list has no "gateway" feature. */
val CONSOLE_MODELS = Regex("Dream Machine|Dream Router|Cloud Gateway|Cloud Key|UDM|UDR|UCG|UXG|UNVR|UCK|NVR", RegexOption.IGNORE_CASE)

/** The subset of [CONSOLE_MODELS] that route traffic (rather than only hosting applications). */
private val GATEWAY_MODELS = Regex("Dream Machine|Dream Router|Cloud Gateway|UDM|UDR|UCG|UXG", RegexOption.IGNORE_CASE)

/** "020000AABBCC", "02:00:00:aa:bb:cc" and "02-00-00-aa-bb-cc" all compare equal. */
fun normalizeMac(mac: String?): String? =
    mac?.filter { it.isLetterOrDigit() }?.lowercase()?.takeIf { it.isNotEmpty() }

/**
 * Picks the gateway: the device whose listed features include "gateway"; else one whose model
 * matches [CONSOLE_MODELS] (routing models before application-only consoles); else the device
 * with the Protect NVR's MAC address. Null if none fits.
 */
fun selectGateway(devices: List<NetDevice>, nvrMac: String?): NetDevice? {
    devices.firstOrNull { it.features.gateway }?.let { return it }
    devices.firstOrNull { d -> d.model?.let { GATEWAY_MODELS.containsMatchIn(it) } == true }?.let { return it }
    devices.firstOrNull { d -> d.model?.let { CONSOLE_MODELS.containsMatchIn(it) } == true }?.let { return it }
    val wanted = normalizeMac(nvrMac) ?: return null
    return devices.firstOrNull { normalizeMac(it.mac) == wanted }
}

/** The device hosting UniFi Protect: the one with the NVR's MAC address, else the gateway. */
fun selectConsole(devices: List<NetDevice>, nvrMac: String?): NetDevice? {
    val wanted = normalizeMac(nvrMac)
    if (wanted != null) devices.firstOrNull { normalizeMac(it.mac) == wanted }?.let { return it }
    return selectGateway(devices, nvrMac)
}

object NetworkParser {

    // ---- tolerant accessors: a wrong type is the same as a missing value ----

    private fun JSONObject.value(key: String): Any? = if (has(key) && !isNull(key)) opt(key) else null

    private fun JSONObject.str(key: String): String? = when (val v = value(key)) {
        is String -> v.trim().takeIf { it.isNotEmpty() }
        is Number -> v.toString()
        else -> null
    }

    private fun JSONObject.num(key: String): Double? = when (val v = value(key)) {
        is Number -> v.toDouble().takeIf { it.isFinite() }
        is String -> v.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }

    private fun JSONObject.int(key: String): Int? =
        num(key)?.takeIf { it >= Int.MIN_VALUE && it <= Int.MAX_VALUE }?.toInt()

    private fun JSONObject.long(key: String): Long? = when (val v = value(key)) {
        is Long -> v
        is Int -> v.toLong()
        else -> num(key)?.takeIf { it >= -9.0e18 && it <= 9.0e18 }?.toLong()
    }

    private fun JSONObject.bool(key: String): Boolean? = value(key) as? Boolean

    private fun JSONObject.obj(key: String): JSONObject? = value(key) as? JSONObject

    private fun JSONObject.arr(key: String): JSONArray? = value(key) as? JSONArray

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { opt(it) as? JSONObject }

    private fun JSONObject.time(key: String): Long? = parseTime(str(key))

    /** ISO-8601 date-time ("2026-01-02T03:04:05Z", with or without fractions or an offset) to epoch ms. */
    fun parseTime(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        return try {
            Instant.parse(text).toEpochMilli()
        } catch (e: Exception) {
            try {
                OffsetDateTime.parse(text).toInstant().toEpochMilli()
            } catch (e2: Exception) {
                null
            }
        }
    }

    private inline fun <reified E : Enum<E>> enumOf(text: String?, unknown: E): E {
        if (text == null) return unknown
        return enumValues<E>().firstOrNull { it.name == text.trim().uppercase() } ?: unknown
    }

    fun deviceState(text: String?): DeviceState = enumOf(text, DeviceState.UNKNOWN)
    fun linkState(text: String?): LinkState = enumOf(text, LinkState.UNKNOWN)
    fun poeState(text: String?): PoeState = enumOf(text, PoeState.UNKNOWN)
    fun clientType(text: String?): ClientType = enumOf(text, ClientType.UNKNOWN)
    fun accessType(text: String?): AccessType = enumOf(text, AccessType.UNKNOWN)
    fun wifiSecurity(text: String?): WifiSecurity = enumOf(text, WifiSecurity.UNKNOWN)

    // ---- envelopes ----

    /** @throws org.json.JSONException if [body] isn't a JSON object. */
    fun <T> parsePage(body: String, item: (JSONObject) -> T?): NetPage<T> = parsePage(JSONObject(body), item)

    fun <T> parsePage(json: JSONObject, item: (JSONObject) -> T?): NetPage<T> {
        val raw = json.arr("data")?.objects().orEmpty()
        val items = raw.mapNotNull(item)
        return NetPage(
            items = items,
            offset = json.long("offset") ?: 0L,
            // Number of entries the console sent, including any this app skipped: drives paging.
            count = json.int("count")?.takeIf { it >= 0 } ?: raw.size,
            totalCount = json.long("totalCount")?.takeIf { it >= 0 } ?: raw.size.toLong(),
        )
    }

    // ---- endpoints ----

    fun parseInfo(body: String): NetworkInfo = NetworkInfo(JSONObject(body).str("applicationVersion"))

    fun parseSites(body: String): NetPage<NetSite> = parsePage(body, ::parseSite)

    /** A site without a usable id can't be queried, so it is skipped. */
    fun parseSite(json: JSONObject): NetSite? {
        val id = json.str("id")?.takeIf { ConsoleInput.isSafePathId(it) } ?: return null
        return NetSite(id, json.str("name"), json.str("internalReference"))
    }

    fun parseDevices(body: String): NetPage<NetDevice> = parsePage(body, ::parseDevice)

    fun parseDevice(body: String): NetDevice = parseDevice(JSONObject(body))

    /** Accepts both the list form (features/interfaces are name arrays) and the details form (objects). */
    fun parseDevice(json: JSONObject): NetDevice {
        val featureNames: Set<String> = when (val f = json.value("features")) {
            is JSONArray -> (0 until f.length()).mapNotNull { f.opt(it) as? String }.toSet()
            is JSONObject -> f.keys().asSequence().toSet()
            else -> emptySet()
        }
        val interfaces = json.obj("interfaces")
        return NetDevice(
            id = json.str("id")?.takeIf { ConsoleInput.isSafePathId(it) },
            name = json.str("name"),
            model = json.str("model"),
            mac = json.str("macAddress"),
            ip = json.str("ipAddress"),
            state = deviceState(json.str("state")),
            firmwareVersion = json.str("firmwareVersion"),
            firmwareUpdatable = json.bool("firmwareUpdatable"),
            supported = json.bool("supported"),
            features = DeviceFeatures(
                gateway = "gateway" in featureNames,
                switching = "switching" in featureNames,
                accessPoint = "accessPoint" in featureNames,
            ),
            uplinkDeviceId = json.obj("uplink")?.str("deviceId"),
            adoptedAt = json.time("adoptedAt"),
            // The console lists ports in text order (1, 10, 11, 2, …); the port map and the issue
            // sentences need them as they sit on the device. Ports without a number go last.
            ports = interfaces?.arr("ports")?.objects()?.map(::parsePort)?.sortedBy { it.idx ?: Int.MAX_VALUE },
            radios = interfaces?.arr("radios")?.objects()?.map(::parseRadio),
        )
    }

    fun parsePort(json: JSONObject): NetPort = NetPort(
        idx = json.int("idx"),
        state = linkState(json.str("state")),
        connector = json.str("connector"),
        maxSpeedMbps = json.int("maxSpeedMbps"),
        speedMbps = json.int("speedMbps"),
        poe = json.obj("poe")?.let { NetPoe(it.str("standard"), it.bool("enabled"), poeState(it.str("state"))) },
    )

    fun parseRadio(json: JSONObject): NetRadio = NetRadio(
        frequencyGHz = json.num("frequencyGHz"),
        channel = json.int("channel"),
        channelWidthMHz = json.int("channelWidthMHz"),
        wlanStandard = json.str("wlanStandard"),
    )

    fun parseDeviceStats(body: String, fetchedAt: Long? = null): NetDeviceStats = parseDeviceStats(JSONObject(body), fetchedAt)

    fun parseDeviceStats(json: JSONObject, fetchedAt: Long? = null): NetDeviceStats {
        val uplink = json.obj("uplink")
        return NetDeviceStats(
            uptimeSec = json.long("uptimeSec")?.takeIf { it >= 0 },
            cpuPct = json.num("cpuUtilizationPct"),
            memPct = json.num("memoryUtilizationPct"),
            loadAverage1Min = json.num("loadAverage1Min"),
            loadAverage5Min = json.num("loadAverage5Min"),
            loadAverage15Min = json.num("loadAverage15Min"),
            uplinkTxBps = uplink?.long("txRateBps")?.takeIf { it >= 0 },
            uplinkRxBps = uplink?.long("rxRateBps")?.takeIf { it >= 0 },
            lastHeartbeatAt = json.time("lastHeartbeatAt"),
            nextHeartbeatAt = json.time("nextHeartbeatAt"),
            radios = json.obj("interfaces")?.arr("radios")?.objects().orEmpty()
                .map { NetRadioStats(it.num("frequencyGHz"), it.num("txRetriesPct")) },
            fetchedAt = fetchedAt,
        )
    }

    fun parseClients(body: String): NetPage<NetClient> = parsePage(body, ::parseClient)

    fun parseClient(json: JSONObject): NetClient = NetClient(
        id = json.str("id"),
        name = json.str("name"),
        type = clientType(json.str("type")),
        ip = json.str("ipAddress"),
        mac = json.str("macAddress"),
        connectedAt = json.time("connectedAt"),
        uplinkDeviceId = json.str("uplinkDeviceId"),
        access = accessType(json.obj("access")?.str("type")),
    )

    fun parseNetworks(body: String): NetPage<NetNetwork> = parsePage(body) { j ->
        NetNetwork(j.str("id"), j.str("name"), j.int("vlanId"), j.bool("enabled"), j.bool("default"))
    }

    fun parseWifi(body: String): NetPage<NetWifi> = parsePage(body) { j ->
        val bands = j.arr("broadcastingFrequenciesGHz")
        NetWifi(
            id = j.str("id"),
            name = j.str("name"),
            enabled = j.bool("enabled"),
            frequenciesGHz = if (bands == null) emptyList() else (0 until bands.length()).mapNotNull { i ->
                (bands.opt(i) as? Number)?.toDouble()?.takeIf { it.isFinite() }
            },
            security = wifiSecurity(j.obj("securityConfiguration")?.str("type")),
        )
    }

    fun parseWans(body: String): NetPage<NetWan> = parsePage(body) { j -> NetWan(j.str("id"), j.str("name")) }

    fun parsePendingDevices(body: String): NetPage<NetPendingDevice> = parsePage(body) { j ->
        NetPendingDevice(j.str("macAddress"), j.str("ipAddress"), j.str("model"), deviceState(j.str("state")))
    }
}
