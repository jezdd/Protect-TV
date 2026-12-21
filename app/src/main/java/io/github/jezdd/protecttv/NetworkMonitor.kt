package io.github.jezdd.protecttv

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

// ---------------------------------------------------------------------------------------------
// State exposed to the UI
// ---------------------------------------------------------------------------------------------

/** A device from the list, with what the details and statistics calls added (either may be missing). */
data class DeviceStatus(val device: NetDevice, val detail: NetDevice? = null, val stats: NetDeviceStats? = null) {
    val id: String? get() = device.id
    val name: String get() = device.displayName
    val ports: List<NetPort> get() = detail?.ports.orEmpty()
    val radios: List<NetRadio> get() = detail?.radios.orEmpty()
    val uplinkDeviceId: String? get() = detail?.uplinkDeviceId
    val adoptedAt: Long? get() = detail?.adoptedAt
}

data class NetworkSnapshot(
    val site: NetSite,
    val devices: List<DeviceStatus>,
    val clients: List<NetClient>,
    /** Null: this console's Network version doesn't offer the list, or it hasn't been read yet. */
    val networks: List<NetNetwork>?,
    val wifi: List<NetWifi>?,
    val wans: List<NetWan>?,
    val pendingCount: Int?,
    /** When the device list and statistics were last read successfully (this TV's clock, epoch ms). */
    val fetchedAt: Long,
    /** Id of the gateway (see [selectGateway]), if one was identified. */
    val gatewayId: String? = null,
    /** Id of the device hosting UniFi Protect (see [selectConsole]). */
    val consoleId: String? = null,
    /** UniFi Network application version, e.g. "9.8.76". */
    val applicationVersion: String? = null,
    val clientsFetchedAt: Long? = null,
) {
    val gateway: DeviceStatus? get() = gatewayId?.let { id -> devices.firstOrNull { it.id == id } }
    val console: DeviceStatus? get() = consoleId?.let { id -> devices.firstOrNull { it.id == id } }

    /** Clients connected directly to the given access point or switch. */
    fun clientCount(deviceId: String?): Int = if (deviceId == null) 0 else clients.count { it.uplinkDeviceId == deviceId }
}

sealed class NetworkStatus {
    /** First read in progress; nothing to show yet. */
    object Loading : NetworkStatus()

    /** The snapshot is current. */
    object Ok : NetworkStatus()

    /** The latest read failed; the snapshot is the last good one, [ageSec] old. */
    data class Stale(val ageSec: Long, val reason: String) : NetworkStatus()

    /** The API key or console has no UniFi Network API access. */
    object NoAccess : NetworkStatus()

    /** Nothing could be read yet. [text] is a fixed sentence, safe to show. */
    data class Error(val text: String) : NetworkStatus()

    /** The console's certificate changed; reads are paused until the user decides. */
    data class CertificateChanged(val change: ConsoleCertificateChangedException) : NetworkStatus()
}

/** One uplink reading for the trend line. Rates are bits per second and may be missing. */
data class RateSample(val at: Long, val rxBps: Long?, val txBps: Long?)

data class NetworkState(
    val status: NetworkStatus = NetworkStatus.Loading,
    val snapshot: NetworkSnapshot? = null,
    /** Most severe first. */
    val issues: List<HealthIssue> = emptyList(),
    /** Gateway uplink rates, oldest first: up to 60 samples, one per 30 s (30 minutes). */
    val trend: List<RateSample> = emptyList(),
)

// ---------------------------------------------------------------------------------------------
// Ring buffer
// ---------------------------------------------------------------------------------------------

/** Fixed-size buffer that drops its oldest entry when full. Not thread-safe. */
class RingBuffer<T>(val capacity: Int) {
    init {
        require(capacity > 0)
    }

    private val items = arrayOfNulls<Any?>(capacity)
    private var start = 0

    var size: Int = 0
        private set

    fun add(item: T) {
        if (size < capacity) {
            items[(start + size) % capacity] = item
            size++
        } else {
            items[start] = item
            start = (start + 1) % capacity
        }
    }

    /** Oldest first. */
    @Suppress("UNCHECKED_CAST")
    fun toList(): List<T> = List(size) { items[(start + it) % capacity] as T }

    fun clear() {
        items.fill(null)
        start = 0
        size = 0
    }
}

// ---------------------------------------------------------------------------------------------
// Health issues (derived here: the API has no alerts or events)
// ---------------------------------------------------------------------------------------------

enum class IssueSeverity(val label: String) { CRITICAL("Problem"), WARNING("Warning"), INFO("Notice") }

enum class IssueKind {
    DEVICE_NOT_ONLINE, HEARTBEAT_LATE, FIRMWARE_UPDATE, UNSUPPORTED, PENDING_DEVICES,
    CPU_HIGH, MEMORY_HIGH, RADIO_RETRIES, PORT_SLOW, POE_LIMITED,
}

data class HealthIssue(
    val severity: IssueSeverity,
    val kind: IssueKind,
    /** A short sentence, complete without colour: "Garage AP is offline". */
    val message: String,
    val deviceId: String? = null,
)

object HealthRules {
    const val HEARTBEAT_LATE_MS = 3 * 60_000L
    const val CPU_HIGH_PCT = 85.0
    const val CPU_HIGH_SAMPLES = 2
    const val MEMORY_HIGH_PCT = 90.0
    const val RETRIES_HIGH_PCT = 25.0
    const val SLOW_PORT_MIN_CAPABILITY_MBPS = 1000
}

/** A port that is up but linked at a tenth of what it can do, or less (e.g. 100 Mbps on a gigabit port). */
fun isSlowPort(port: NetPort): Boolean {
    val max = port.maxSpeedMbps ?: return false
    val speed = port.speedMbps ?: return false
    return port.state == LinkState.UP && max >= HealthRules.SLOW_PORT_MIN_CAPABILITY_MBPS && speed <= max / 10
}

/** How many readings in a row each device has been at or above the CPU threshold. */
fun updateCpuStreaks(previous: Map<String, Int>, freshStats: Map<String, NetDeviceStats>): Map<String, Int> {
    val next = HashMap(previous)
    for ((id, stats) in freshStats) {
        val cpu = stats.cpuPct
        next[id] = if (cpu != null && cpu >= HealthRules.CPU_HIGH_PCT) (previous[id] ?: 0) + 1 else 0
    }
    return next
}

/**
 * Derives the list of things worth a person's attention from one snapshot.
 *
 * @param cpuHighStreak see [updateCpuStreaks]; CPU is only reported after two high readings in a row.
 */
fun deriveIssues(snapshot: NetworkSnapshot, cpuHighStreak: Map<String, Int> = emptyMap()): List<HealthIssue> {
    val issues = ArrayList<HealthIssue>()
    fun add(severity: IssueSeverity, kind: IssueKind, message: String, deviceId: String? = null) {
        issues += HealthIssue(severity, kind, message, deviceId)
    }

    val pending = snapshot.pendingCount ?: 0
    if (pending > 0) {
        add(IssueSeverity.INFO, IssueKind.PENDING_DEVICES, if (pending == 1) "1 device is waiting to be adopted" else "$pending devices are waiting to be adopted")
    }

    for (entry in snapshot.devices) {
        val d = entry.device
        val name = entry.name
        val id = d.id

        if (d.state != DeviceState.ONLINE) {
            val severity = if (d.state.isTransitional) IssueSeverity.WARNING else IssueSeverity.CRITICAL
            add(severity, IssueKind.DEVICE_NOT_ONLINE, "$name is ${d.state.label}", id)
        }
        if (d.supported == false) add(IssueSeverity.WARNING, IssueKind.UNSUPPORTED, "$name is no longer supported", id)
        if (d.firmwareUpdatable == true) add(IssueSeverity.INFO, IssueKind.FIRMWARE_UPDATE, "$name has a firmware update available", id)

        val stats = entry.stats
        if (stats != null) {
            // Judged at the moment the reading was taken, by the console's clock where known.
            val reference = stats.fetchedAt ?: snapshot.fetchedAt
            val next = stats.nextHeartbeatAt
            if (d.state == DeviceState.ONLINE && next != null && reference - next > HealthRules.HEARTBEAT_LATE_MS) {
                val minutes = (reference - next) / 60_000
                add(IssueSeverity.WARNING, IssueKind.HEARTBEAT_LATE, "$name has not reported for $minutes min", id)
            }
            val cpu = stats.cpuPct
            if (cpu != null && cpu >= HealthRules.CPU_HIGH_PCT && id != null && (cpuHighStreak[id] ?: 0) >= HealthRules.CPU_HIGH_SAMPLES) {
                add(IssueSeverity.WARNING, IssueKind.CPU_HIGH, "$name is busy (CPU ${cpu.roundToInt()}%)", id)
            }
            val mem = stats.memPct
            if (mem != null && mem >= HealthRules.MEMORY_HIGH_PCT) {
                add(IssueSeverity.WARNING, IssueKind.MEMORY_HIGH, "$name memory is ${mem.roundToInt()}% full", id)
            }
            for (radio in stats.radios) {
                val retries = radio.txRetriesPct ?: continue
                if (retries >= HealthRules.RETRIES_HIGH_PCT) {
                    val band = radio.frequencyGHz?.let { formatBand(it) + " " }.orEmpty()
                    add(IssueSeverity.WARNING, IssueKind.RADIO_RETRIES, "$name ${band}Wi-Fi retries are high (${retries.roundToInt()}%)", id)
                }
            }
        }

        // One sentence per device, however many ports are affected.
        val ports = entry.ports
        val slow = ports.filter(::isSlowPort)
        if (slow.isNotEmpty()) {
            val speeds = slow.mapNotNull { it.speedMbps }.distinct()
            val at = if (speeds.size == 1) " at ${formatLinkSpeed(speeds[0])}" else " at reduced speed"
            add(IssueSeverity.INFO, IssueKind.PORT_SLOW, "$name ${portWord(slow)} linked$at", id)
        }
        val limited = ports.filter { it.poe?.state == PoeState.LIMITED }
        if (limited.isNotEmpty()) {
            add(IssueSeverity.WARNING, IssueKind.POE_LIMITED, "$name ${portWord(limited)} PoE power limited", id)
        }
    }
    return issues.sortedBy { it.severity.ordinal } // stable: keeps device order within a severity
}

/** "port 3 is" / "ports 1, 2 and 5 are" (at most four numbers, then "and N more"). */
private fun portWord(ports: List<NetPort>): String {
    val numbers = ports.mapNotNull { it.idx }
    if (numbers.isEmpty()) return if (ports.size == 1) "1 port is" else "${ports.size} ports are"
    if (numbers.size == 1) return "port ${numbers[0]} is"
    val shown = numbers.take(4)
    val rest = numbers.size - shown.size
    val list = if (rest > 0) shown.joinToString(", ") + " and $rest more" else shown.dropLast(1).joinToString(", ") + " and " + shown.last()
    return "ports $list are"
}

// ---------------------------------------------------------------------------------------------
// Formatters
// ---------------------------------------------------------------------------------------------

/** Bits per second as "850 bps", "172 kbps", "1.2 Mbps", "250 Mbps" or "1.05 Gbps". */
fun formatRate(bps: Long): String {
    val v = bps.coerceAtLeast(0).toDouble()
    return when {
        v < 1_000 -> "${v.toLong()} bps"
        v < 999_500 -> "${(v / 1_000).roundToLong()} kbps"
        v < 99_950_000 -> String.format(Locale.US, "%.1f Mbps", v / 1_000_000)
        v < 999_500_000 -> "${(v / 1_000_000).roundToLong()} Mbps"
        else -> String.format(Locale.US, "%.2f Gbps", v / 1_000_000_000)
    }
}

/** A port's link speed: "100 Mbps", "1 Gbps", "2.5 Gbps", "10 Gbps". */
fun formatLinkSpeed(mbps: Int): String = when {
    mbps < 1000 -> "$mbps Mbps"
    mbps % 1000 == 0 -> "${mbps / 1000} Gbps"
    else -> String.format(Locale.US, "%.1f Gbps", mbps / 1000.0)
}

/** "2d 13h", "5h 12m" or "7m". */
fun formatUptime(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    val days = s / 86_400
    val hours = (s % 86_400) / 3_600
    val minutes = (s % 3_600) / 60
    return when {
        days > 0 -> "${days}d ${hours}h"
        hours > 0 -> "${hours}h ${minutes}m"
        else -> "${minutes}m"
    }
}

/** Time since [sinceMs] (e.g. a client's connectedAt): "just now", "7m", "5h 12m", "2d 13h". */
fun formatDuration(sinceMs: Long, nowMs: Long): String {
    val seconds = (nowMs - sinceMs) / 1000
    return if (seconds < 60) "just now" else formatUptime(seconds)
}

/** "2.4 GHz", "5 GHz", "6 GHz". */
fun formatBand(frequencyGHz: Double): String =
    if (frequencyGHz == Math.floor(frequencyGHz)) "${frequencyGHz.toLong()} GHz" else String.format(Locale.US, "%.1f GHz", frequencyGHz)

// ---------------------------------------------------------------------------------------------
// The poller
// ---------------------------------------------------------------------------------------------

/**
 * Polls the UniFi Network API (read-only) and exposes the result as [state].
 *
 * Polling runs only while [state] is being collected (e.g. `monitor.state.collectAsState()` on a
 * visible screen) and stops a few seconds after the last collector leaves; the last value is kept.
 *
 * Cadence: device list and statistics every 30 s (statistics at most 3 requests at a time),
 * clients and pending devices every 60 s, networks / Wi-Fi / WANs / device details every 5 minutes.
 * After a failure the wait doubles (60 s, 2 min, 4 min, then 5 min) until a read succeeds.
 *
 * Call [close] when the monitor is no longer needed.
 */
class NetworkMonitor(
    private val api: NetworkApi,
    private val clock: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    constructor(host: String, apiKey: String) : this(NetworkApi(host, apiKey))

    /** MAC address of the Protect NVR, if known: helps identify the console among the devices. */
    @Volatile
    var protectNvrMac: String? = null

    private val refreshSignal = Channel<Unit>(Channel.CONFLATED)
    private val pollLock = Mutex()

    // Everything below is only touched while holding pollLock.
    private var site: NetSite? = null
    private var devices: List<NetDevice> = emptyList()
    private var stats: Map<String, NetDeviceStats> = emptyMap()
    private var statsReadAt: Map<String, Long> = emptyMap()
    private var details: Map<String, NetDevice> = emptyMap()
    private var clients: List<NetClient> = emptyList()
    private var clientsReadAt: Long? = null
    private var networks: List<NetNetwork>? = null
    private var wifi: List<NetWifi>? = null
    private var wans: List<NetWan>? = null
    private var pendingCount: Int? = null
    private var applicationVersion: String? = null
    private var cpuStreaks: Map<String, Int> = emptyMap()
    private val trend = RingBuffer<RateSample>(TREND_SAMPLES)
    private var lastGood: NetworkSnapshot? = null
    private var lastIssues: List<HealthIssue> = emptyList()
    private var clientsDueAt = 0L
    private var slowDueAt = 0L
    private var failures = 0

    val state: StateFlow<NetworkState> = flow {
        while (true) {
            val result = pollOnce { emit(it) }
            emit(result)
            val waitMs = nextDelayMs(result.status, failures)
            // A refresh request cuts the wait short and re-reads everything.
            if (withTimeoutOrNull(waitMs) { refreshSignal.receive() } != null) {
                pollLock.withLock {
                    clientsDueAt = 0
                    slowDueAt = 0
                }
            }
        }
    }.stateIn(scope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), NetworkState())

    /** Read everything again now (e.g. a Refresh button, or after the user trusted a new certificate). */
    fun refresh() {
        refreshSignal.trySend(Unit)
    }

    /** Stops polling for good. */
    fun close() {
        scope.cancel()
    }

    /**
     * One polling pass: reads whatever is due and returns the new state. [onProgress] receives an
     * early state as soon as devices and statistics are in, before the slower lists.
     */
    internal suspend fun pollOnce(onProgress: suspend (NetworkState) -> Unit = {}): NetworkState = pollLock.withLock {
        val currentSite = site ?: when (val r = api.fetchSites()) {
            is NetResult.Ok -> pickSite(r.value) ?: return@withLock noAccess()
            is NetResult.NoAccess, is NetResult.NotFound -> return@withLock noAccess()
            is NetResult.CertificateChanged -> return@withLock certificateChanged(r.change)
            is NetResult.Failure -> return@withLock failed(r)
        }.also { site = it }

        // ---- every pass: devices and their statistics ----
        val listed = when (val r = api.fetchDevices(currentSite.id)) {
            is NetResult.Ok -> r.value
            is NetResult.NoAccess -> return@withLock noAccess()
            is NetResult.NotFound -> {
                site = null // the site has gone: look it up again next time
                return@withLock failed(NetResult.Failure(ConsoleHttpException(404), 404))
            }
            is NetResult.CertificateChanged -> return@withLock certificateChanged(r.change)
            is NetResult.Failure -> return@withLock failed(r)
        }
        val ids = listed.mapNotNull { it.id }
        val idsChanged = ids.toSet() != devices.mapNotNull { it.id }.toSet()
        devices = listed

        val gate = Semaphore(MAX_PARALLEL)
        val statResults = coroutineScope {
            ids.map { id -> async { gate.withPermit { id to api.fetchDeviceStats(currentSite.id, id) } } }.awaitAll()
        }
        statResults.firstNotNullOfOrNull { (it.second as? NetResult.CertificateChanged)?.change }
            ?.let { return@withLock certificateChanged(it) }
        val now = clock()
        val fresh = HashMap<String, NetDeviceStats>()
        for ((id, r) in statResults) if (r is NetResult.Ok) fresh[id] = r.value
        // A device whose statistics call failed keeps its last reading for a few minutes.
        val keptAt = statsReadAt.filter { (id, at) -> id in ids && id !in fresh && now - at <= STATS_KEEP_MS }
        stats = stats.filterKeys { it in keptAt } + fresh
        statsReadAt = keptAt + fresh.mapValues { now }
        cpuStreaks = updateCpuStreaks(cpuStreaks.filterKeys { it in ids }, fresh)
        details = details.filterKeys { it in ids }

        val gateway = selectGateway(listed, protectNvrMac)
        gateway?.id?.let { fresh[it] }?.let { s ->
            if (s.uplinkRxBps != null || s.uplinkTxBps != null) trend.add(RateSample(now, s.uplinkRxBps, s.uplinkTxBps))
        }
        failures = 0
        onProgress(publish(currentSite, now))

        // ---- less often: clients, pending devices, and the slow-changing lists ----
        var certificateChange: ConsoleCertificateChangedException? = null
        val clientsDue = now >= clientsDueAt
        val slowDue = now >= slowDueAt || idsChanged
        if (clientsDue || slowDue) {
            var slowFailed = false
            coroutineScope {
                val jobs = ArrayList<Deferred<() -> Unit>>()
                fun <T> read(call: suspend () -> NetResult<T>, apply: (NetResult<T>) -> Unit) {
                    jobs += async {
                        val r = gate.withPermit { call() }
                        val done: () -> Unit = {
                            if (r is NetResult.CertificateChanged) certificateChange = r.change
                            apply(r)
                        }
                        done
                    }
                }
                if (clientsDue) {
                    read({ api.fetchClients(currentSite.id) }) { r ->
                        if (r is NetResult.Ok) {
                            clients = r.value
                            clientsReadAt = clock()
                        }
                    }
                    read({ api.fetchPendingDevices() }) { r ->
                        when (r) {
                            is NetResult.Ok -> pendingCount = r.value.size
                            is NetResult.NotFound, is NetResult.NoAccess -> pendingCount = null
                            else -> Unit
                        }
                    }
                }
                if (slowDue) {
                    fun <T> list(r: NetResult<List<T>>, old: List<T>?): List<T>? = when (r) {
                        is NetResult.Ok -> r.value
                        is NetResult.NotFound, is NetResult.NoAccess -> null // not offered by this console
                        else -> {
                            slowFailed = true
                            old
                        }
                    }
                    read({ api.fetchNetworks(currentSite.id) }) { networks = list(it, networks) }
                    read({ api.fetchWifi(currentSite.id) }) { wifi = list(it, wifi) }
                    read({ api.fetchWans(currentSite.id) }) { wans = list(it, wans) }
                    read({ api.fetchInfo() }) { r -> if (r is NetResult.Ok) applicationVersion = r.value.applicationVersion }
                    for (id in ids) {
                        read({ api.fetchDevice(currentSite.id, id) }) { r ->
                            when (r) {
                                is NetResult.Ok -> details = details + (id to r.value)
                                is NetResult.NotFound -> details = details - id
                                else -> slowFailed = true
                            }
                        }
                    }
                }
                // Results are applied here, on the polling coroutine, one after another.
                jobs.awaitAll().forEach { it() }
            }
            val after = clock()
            if (clientsDue) clientsDueAt = after + CLIENTS_INTERVAL_MS
            if (slowDue) slowDueAt = after + if (slowFailed) SLOW_RETRY_MS else SLOW_INTERVAL_MS
        }
        certificateChange?.let { return@withLock certificateChanged(it) }
        publish(currentSite, now)
    }

    private fun pickSite(sites: List<NetSite>): NetSite? =
        sites.firstOrNull { it.internalReference == "default" } ?: sites.firstOrNull()

    private fun publish(currentSite: NetSite, fetchedAt: Long): NetworkState {
        val nvrMac = protectNvrMac
        val snapshot = NetworkSnapshot(
            site = currentSite,
            devices = devices.map { d -> DeviceStatus(d, d.id?.let { details[it] }, d.id?.let { stats[it] }) },
            clients = clients,
            networks = networks,
            wifi = wifi,
            wans = wans,
            pendingCount = pendingCount,
            fetchedAt = fetchedAt,
            gatewayId = selectGateway(devices, nvrMac)?.id,
            consoleId = selectConsole(devices, nvrMac)?.id,
            applicationVersion = applicationVersion,
            clientsFetchedAt = clientsReadAt,
        )
        lastGood = snapshot
        lastIssues = deriveIssues(snapshot, cpuStreaks)
        return NetworkState(NetworkStatus.Ok, snapshot, lastIssues, trend.toList())
    }

    private fun noAccess(): NetworkState {
        failures = 0
        site = null
        lastGood = null
        lastIssues = emptyList()
        return NetworkState(NetworkStatus.NoAccess)
    }

    private fun certificateChanged(change: ConsoleCertificateChangedException): NetworkState =
        NetworkState(NetworkStatus.CertificateChanged(change), lastGood, lastIssues, trend.toList())

    private fun failed(failure: NetResult.Failure): NetworkState {
        failures++
        ConsoleHttp.logFailure("Network read failed", failure.error)
        val text = failure.userText
        val last = lastGood
        val status = if (last != null) {
            NetworkStatus.Stale(((clock() - last.fetchedAt) / 1000).coerceAtLeast(0), text)
        } else {
            NetworkStatus.Error(text)
        }
        return NetworkState(status, last, lastIssues, trend.toList())
    }

    companion object {
        const val DEVICES_INTERVAL_MS = 30_000L
        const val CLIENTS_INTERVAL_MS = 60_000L
        const val SLOW_INTERVAL_MS = 5 * 60_000L
        const val SLOW_RETRY_MS = 60_000L
        const val MAX_BACKOFF_MS = 5 * 60_000L
        const val NO_ACCESS_RECHECK_MS = 10 * 60_000L
        const val CERTIFICATE_RECHECK_MS = 60_000L
        const val STATS_KEEP_MS = 3 * 60_000L
        const val STOP_AFTER_MS = 5_000L
        const val MAX_PARALLEL = 3
        const val TREND_SAMPLES = 60

        /** How long to wait before the next pass. [failures] is the number of failed passes in a row. */
        fun nextDelayMs(status: NetworkStatus, failures: Int): Long = when (status) {
            is NetworkStatus.NoAccess -> NO_ACCESS_RECHECK_MS
            is NetworkStatus.CertificateChanged -> CERTIFICATE_RECHECK_MS
            is NetworkStatus.Stale, is NetworkStatus.Error -> backoffMs(failures)
            else -> DEVICES_INTERVAL_MS
        }

        /** 30 s doubled per failure in a row, capped at 5 minutes: 60 s, 2 min, 4 min, 5 min, … */
        fun backoffMs(failures: Int): Long {
            if (failures <= 0) return DEVICES_INTERVAL_MS
            val shift = failures.coerceAtMost(10)
            return (DEVICES_INTERVAL_MS shl shift).coerceAtMost(MAX_BACKOFF_MS)
        }
    }
}
