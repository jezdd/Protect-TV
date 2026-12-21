package io.github.jezdd.protecttv

import java.util.Locale

// Pure helpers behind the TV screens: wording, sorting, filtering and layout arithmetic.
// Nothing here touches Android or Compose, so it is all unit-tested on the JVM.

// ---------------------------------------------------------------------------------------------
// Navigation
// ---------------------------------------------------------------------------------------------

/** The top-level sections, in tab order. */
enum class Section(val label: String) {
    WALL("Wall"), CAMERAS("Cameras"), NETWORK("Network"), CLIENTS("Clients"), SETTINGS("Settings")
}

/** With network monitoring switched off, only the camera grid and the settings remain. */
fun availableSections(showNetwork: Boolean): List<Section> =
    if (showNetwork) Section.entries.toList() else listOf(Section.CAMERAS, Section.SETTINGS)

/** The section shown at launch: the user's choice if it is available, else the cameras. */
fun startSection(start: StartScreen, showNetwork: Boolean): Section {
    val wanted = when (start) {
        StartScreen.WALL -> Section.WALL
        StartScreen.CAMERAS -> Section.CAMERAS
        StartScreen.NETWORK -> Section.NETWORK
    }
    return if (wanted in availableSections(showNetwork)) wanted else Section.CAMERAS
}

fun startScreenLabel(start: StartScreen): String = when (start) {
    StartScreen.WALL -> "Wall"
    StartScreen.CAMERAS -> "Cameras"
    StartScreen.NETWORK -> "Network"
}

fun nextStartScreen(start: StartScreen): StartScreen =
    StartScreen.entries[(start.ordinal + 1) % StartScreen.entries.size]

// ---------------------------------------------------------------------------------------------
// Network summary wording
// ---------------------------------------------------------------------------------------------

enum class StatusLevel { OK, WARNING, CRITICAL }

/** One sentence describing the whole network, readable without colour. */
data class StatusSentence(val text: String, val level: StatusLevel)

/** "All 6 devices online" / "1 device offline: Garage AP" / "2 issues need attention". */
fun networkStatusSentence(snapshot: NetworkSnapshot, issues: List<HealthIssue>): StatusSentence {
    val devices = snapshot.devices
    val notOnline = devices.filter { it.device.state != DeviceState.ONLINE }
    if (notOnline.isNotEmpty()) {
        val allBusy = notOnline.all { it.device.state.isTransitional }
        val level = if (allBusy) StatusLevel.WARNING else StatusLevel.CRITICAL
        if (notOnline.size == 1) {
            val d = notOnline[0]
            val what = if (d.device.state == DeviceState.OFFLINE) "offline" else d.device.state.label
            return StatusSentence("1 device $what: ${d.name}", level)
        }
        val word = if (notOnline.all { it.device.state == DeviceState.OFFLINE }) "offline" else "not online"
        val shown = notOnline.take(2).joinToString(", ") { it.name }
        val rest = notOnline.size - 2
        val more = if (rest > 0) " and $rest more" else ""
        return StatusSentence("${notOnline.size} devices $word: $shown$more", level)
    }
    val attention = issues.count { it.severity != IssueSeverity.INFO }
    if (attention > 0) {
        val worst = if (issues.any { it.severity == IssueSeverity.CRITICAL }) StatusLevel.CRITICAL else StatusLevel.WARNING
        return StatusSentence(if (attention == 1) "1 issue needs attention" else "$attention issues need attention", worst)
    }
    return when (devices.size) {
        0 -> StatusSentence("No devices found", StatusLevel.WARNING)
        1 -> StatusSentence("1 device online", StatusLevel.OK)
        else -> StatusSentence("All ${devices.size} devices online", StatusLevel.OK)
    }
}

/** "15 wireless · 8 wired" (plus "· 2 other" for VPN and similar). Empty when there are no clients. */
fun clientSplitText(clients: List<NetClient>): String {
    if (clients.isEmpty()) return ""
    val wireless = clients.count { it.type == ClientType.WIRELESS }
    val wired = clients.count { it.type == ClientType.WIRED }
    val other = clients.size - wireless - wired
    return listOfNotNull("$wireless wireless", "$wired wired", if (other > 0) "$other other" else null).joinToString("  ·  ")
}

private fun plural(count: Int, one: String, many: String) = if (count == 1) "1 $one" else "$count $many"

/** Compact count lines: Wi-Fi networks and networks on one line, pending devices on the next. */
fun networkCountLines(snapshot: NetworkSnapshot): List<String> {
    val first = listOfNotNull(
        snapshot.wifi?.let { plural(it.size, "Wi-Fi network", "Wi-Fi networks") },
        snapshot.networks?.let { plural(it.size, "network", "networks") },
    ).joinToString("  ·  ")
    val pending = snapshot.pendingCount?.let {
        if (it == 0) "No devices waiting for adoption" else plural(it, "device", "devices") + " waiting for adoption"
    }
    return listOfNotNull(first.takeIf { it.isNotEmpty() }, pending)
}

/** "Updated just now", "Updated 3 min ago", "Updated 2 h ago". */
fun formatAge(ageSec: Long): String = when {
    ageSec < 60 -> "Updated just now"
    ageSec < 3_600 -> "Updated ${ageSec / 60} min ago"
    else -> "Updated ${ageSec / 3_600} h ago"
}

/** "12%", or a dash when the console didn't report it. */
fun percentText(value: Double?): String = if (value == null) "–" else "${Math.round(value)}%"

/** A rate split into number and unit, for showing the number large: ("24.5", "Mbps"). */
fun rateParts(bps: Long?): Pair<String, String> {
    if (bps == null) return "–" to ""
    val text = formatRate(bps)
    return text.substringBefore(' ') to text.substringAfter(' ', "")
}

/** "ONLINE", "OFFLINE", "UPDATING", …: the word shown next to a device. */
fun deviceStateWord(state: DeviceState): String = when (state) {
    DeviceState.UNKNOWN -> "UNKNOWN"
    else -> state.label.uppercase(Locale.US)
}

fun deviceStateLevel(state: DeviceState): StatusLevel = when {
    state == DeviceState.ONLINE -> StatusLevel.OK
    state.isTransitional -> StatusLevel.WARNING
    else -> StatusLevel.CRITICAL
}

/** "UDM Pro  ·  CPU 12%  ·  Mem 45%  ·  Up 2d 13h": the second line of a device row. */
fun deviceSummaryLine(device: DeviceStatus): String {
    val s = device.stats
    return listOfNotNull(
        device.device.model,
        s?.cpuPct?.let { "CPU ${percentText(it)}" },
        s?.memPct?.let { "Mem ${percentText(it)}" },
        s?.uptimeSec?.let { "Up ${formatUptime(it)}" },
    ).joinToString("  ·  ")
}

// ---------------------------------------------------------------------------------------------
// Device detail
// ---------------------------------------------------------------------------------------------

/** A port's speed as printed on a switch: 10, 100, 1G, 2.5G, 10G. A dash when the link is down. */
fun portSpeedLabel(mbps: Int?): String = when {
    mbps == null || mbps <= 0 -> "–"
    mbps < 1000 -> "$mbps"
    mbps % 1000 == 0 -> "${mbps / 1000}G"
    else -> String.format(Locale.US, "%.1fG", mbps / 1000.0)
}

/**
 * Columns of the port map, chosen so every block stays wide enough for 16sp text on a 960dp
 * screen: up to 12 ports sit in one row, 16 in two rows of 8, anything larger in rows of 12.
 */
fun portColumns(portCount: Int): Int = when {
    portCount <= 1 -> 1
    portCount <= 12 -> portCount
    portCount <= 16 -> 8
    else -> 12
}

enum class RetryQuality(val word: String) { GOOD("Good"), FAIR("Fair"), POOR("Poor") }

/** Wi-Fi retries judged in a word; Poor starts where the health rules raise an issue. */
fun retryQuality(pct: Double): RetryQuality = when {
    pct >= HealthRules.RETRIES_HIGH_PCT -> RetryQuality.POOR
    pct >= 10.0 -> RetryQuality.FAIR
    else -> RetryQuality.GOOD
}

/** "Wi-Fi 6 (802.11ax)"; the raw value when it isn't one this app knows. */
fun wifiStandardLabel(standard: String?): String? {
    val raw = standard?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val lower = raw.lowercase(Locale.US)
    val generation = when (lower) {
        "802.11be" -> "Wi-Fi 7"
        "802.11ax" -> "Wi-Fi 6"
        "802.11ac" -> "Wi-Fi 5"
        "802.11n" -> "Wi-Fi 4"
        else -> return raw
    }
    return "$generation ($lower)"
}

/** Load averages to one decimal: "0.5 / 0.6 / 0.7". Null when none was reported. */
fun loadAverageText(stats: NetDeviceStats?): String? {
    val values = listOf(stats?.loadAverage1Min, stats?.loadAverage5Min, stats?.loadAverage15Min)
    if (values.all { it == null }) return null
    return values.joinToString(" / ") { if (it == null) "–" else String.format(Locale.US, "%.1f", it) }
}

// ---------------------------------------------------------------------------------------------
// Secrets and fingerprints
// ---------------------------------------------------------------------------------------------

/** A secret as dots except its last [visible] characters. Same length as the input. */
fun maskKey(text: String, visible: Int = 4): String {
    val hidden = (text.length - visible).coerceAtLeast(0)
    return "•".repeat(hidden) + text.substring(hidden)
}

/** A certificate fingerprint cut to its first and last 8 hex characters: "AB12CD34 … 89EF0123". */
fun shortFingerprint(fingerprint: String?): String {
    val hex = fingerprint.orEmpty().filter { it.isLetterOrDigit() }.uppercase(Locale.US)
    if (hex.isEmpty()) return "unknown"
    if (hex.length <= 16) return hex
    return hex.take(8) + " … " + hex.takeLast(8)
}

// ---------------------------------------------------------------------------------------------
// Clients list
// ---------------------------------------------------------------------------------------------

enum class ClientSort(val label: String) {
    NAME("Name"), NEWEST("Newest"), TYPE("Type");

    fun next(): ClientSort = entries[(ordinal + 1) % entries.size]
}

/** What the clients list shows: everything, one connection type, or one parent device. */
data class ClientFilter(val kind: Kind = Kind.ALL, val deviceId: String? = null) {
    enum class Kind { ALL, WIRELESS, WIRED, DEVICE }
}

/** A choice of the "Show" control with the words to display for it. */
data class ClientFilterOption(val filter: ClientFilter, val label: String)

/** All / Wireless / Wired, then each device that has at least one client, by name. */
fun clientFilterOptions(snapshot: NetworkSnapshot?): List<ClientFilterOption> {
    val fixed = listOf(
        ClientFilterOption(ClientFilter(ClientFilter.Kind.ALL), "All"),
        ClientFilterOption(ClientFilter(ClientFilter.Kind.WIRELESS), "Wireless"),
        ClientFilterOption(ClientFilter(ClientFilter.Kind.WIRED), "Wired"),
    )
    if (snapshot == null) return fixed
    val parents = snapshot.clients.mapNotNull { it.uplinkDeviceId }.toSet()
    val devices = snapshot.devices
        .filter { it.id != null && it.id in parents }
        .sortedBy { it.name.lowercase(Locale.US) }
        .map { ClientFilterOption(ClientFilter(ClientFilter.Kind.DEVICE, it.id), it.name) }
    return fixed + devices
}

/** The option after [current]; a filter that no longer exists (its device went away) restarts at All. */
fun nextClientFilter(current: ClientFilter, options: List<ClientFilterOption>): ClientFilter {
    if (options.isEmpty()) return ClientFilter()
    val index = options.indexOfFirst { it.filter == current }
    return options[(index + 1) % options.size].filter
}

fun clientFilterLabel(current: ClientFilter, options: List<ClientFilterOption>): String =
    options.firstOrNull { it.filter == current }?.label ?: "All"

fun clientTypeWord(type: ClientType): String = when (type) {
    ClientType.WIRED -> "WIRED"
    ClientType.WIRELESS -> "WIRELESS"
    ClientType.VPN -> "VPN"
    ClientType.TELEPORT -> "TELEPORT"
    ClientType.UNKNOWN -> "OTHER"
}

/** One row of the clients list, with every string already built so drawing a row is cheap. */
data class ClientRow(
    /** Unique and stable across refreshes. */
    val key: String,
    val name: String,
    val type: ClientType,
    val typeWord: String,
    val ip: String,
    val parent: String,
    val duration: String,
)

/**
 * Filters, sorts and formats the clients for display.
 *
 * @param deviceNames device id to display name, for the "connected to" column.
 * @param nowMs the moment the client list was read, so durations don't tick between refreshes.
 */
fun buildClientRows(
    clients: List<NetClient>,
    deviceNames: Map<String, String>,
    sort: ClientSort,
    filter: ClientFilter,
    nowMs: Long,
): List<ClientRow> {
    fun displayName(c: NetClient) = c.name ?: c.mac ?: "Unnamed client"
    val filtered = clients.filter { c ->
        when (filter.kind) {
            ClientFilter.Kind.ALL -> true
            ClientFilter.Kind.WIRELESS -> c.type == ClientType.WIRELESS
            ClientFilter.Kind.WIRED -> c.type == ClientType.WIRED
            ClientFilter.Kind.DEVICE -> filter.deviceId != null && c.uplinkDeviceId == filter.deviceId
        }
    }
    val byName = compareBy<NetClient> { displayName(it).lowercase(Locale.US) }.thenBy { it.mac.orEmpty() }
    val sorted = when (sort) {
        ClientSort.NAME -> filtered.sortedWith(byName)
        // Most recently connected first; clients with no connection time go last.
        ClientSort.NEWEST -> filtered.sortedWith(compareByDescending<NetClient> { it.connectedAt ?: Long.MIN_VALUE }.then(byName))
        ClientSort.TYPE -> filtered.sortedWith(compareBy<NetClient> { typeOrder(it.type) }.then(byName))
    }
    val used = HashSet<String>(sorted.size * 2)
    return sorted.map { c ->
        var key = c.id ?: c.mac ?: "${displayName(c)}|${c.ip.orEmpty()}"
        if (!used.add(key)) {
            var n = 2
            while (!used.add("$key#$n")) n++
            key = "$key#$n"
        }
        ClientRow(
            key = key,
            name = displayName(c),
            type = c.type,
            typeWord = clientTypeWord(c.type),
            ip = c.ip ?: "–",
            parent = c.uplinkDeviceId?.let { deviceNames[it] } ?: "–",
            duration = c.connectedAt?.let { formatDuration(it, nowMs) } ?: "–",
        )
    }
}

private fun typeOrder(type: ClientType): Int = when (type) {
    ClientType.WIRELESS -> 0
    ClientType.WIRED -> 1
    ClientType.VPN -> 2
    ClientType.TELEPORT -> 3
    ClientType.UNKNOWN -> 4
}

// ---------------------------------------------------------------------------------------------
// Uplink trend
// ---------------------------------------------------------------------------------------------

/** The highest rate in the trend, in bits per second, or null if no sample has a value. */
fun trendPeakBps(trend: List<RateSample>): Long? =
    trend.flatMap { listOfNotNull(it.rxBps, it.txBps) }.maxOrNull()

// ---------------------------------------------------------------------------------------------
// Review fixes: indices, the API key field, port text and the camera grid's shape
// ---------------------------------------------------------------------------------------------

/**
 * An index that is always valid for a list of [size] (0 for an empty list). Lists are reloaded
 * while a screen that remembers a position is open, and may come back shorter.
 */
fun clampIndex(index: Int, size: Int): Int = if (size <= 0) 0 else index.coerceIn(0, size - 1)

const val KEY_NEEDED_FOR_NEW_ADDRESS = "Enter the API key again to use it with a different console address."

/**
 * The API key to save. The stored key is never put into the text field, so an empty field means
 * "keep the saved key" - but only for the same console: after the address is edited the key must
 * be typed again, so the saved key can't be sent to another device by changing the address.
 */
fun chooseApiKey(typed: String, stored: String, hostChanged: Boolean): Validated = when {
    typed.isNotBlank() -> ConsoleInput.validateApiKey(typed)
    stored.isBlank() -> Validated(null, ConsoleInput.KEY_EMPTY)
    hostChanged -> Validated(null, KEY_NEEDED_FOR_NEW_ADDRESS)
    else -> ConsoleInput.validateApiKey(stored)
}

/** What the key box says about the stored key. Shows its last 4 characters only when it is long. */
fun savedKeyHint(stored: String): String? = when {
    stored.isBlank() -> null
    stored.length >= 16 -> "Key saved (ends …${stored.takeLast(4)}). Press OK to enter a new key; leave it empty to keep this one."
    else -> "Key saved. Press OK to enter a new key; leave it empty to keep this one."
}

/**
 * The speed line of a port block: "–" when down, else the speed, with "!" added when the link
 * runs far below what the port can do, so a slow port is marked by more than its colour.
 */
fun portSpeedText(port: NetPort): String = when {
    port.state != LinkState.UP -> "–"
    isSlowPort(port) -> portSpeedLabel(port.speedMbps) + "!"
    else -> portSpeedLabel(port.speedMbps)
}

/** Width of one 16:9 tile when [count] cameras are laid out in [columns] inside the given area. */
fun cameraTileWidthDp(count: Int, columns: Int, widthDp: Float, heightDp: Float, spacingDp: Float = 16f, padDp: Float = 8f): Float {
    val rows = ((count + columns - 1) / columns).coerceIn(1, CAMERA_GRID_MAX_ROWS)
    val byHeight = (heightDp - padDp * 2 - spacingDp * (rows - 1)) / rows * (16f / 9f)
    val byWidth = (widthDp - padDp * 2 - spacingDp * (columns - 1)) / columns
    return minOf(byHeight, byWidth).coerceAtLeast(0f)
}

/** Rows of camera tiles shown at once; more than this scrolls. */
const val CAMERA_GRID_MAX_ROWS = 3

/**
 * How many columns give the largest tiles for [count] cameras in an area of the given size,
 * among the layouts that show every camera without scrolling (1 to 3 columns, up to 3 rows).
 * One camera fills the area; more than nine use 3 columns and scroll.
 */
fun cameraGridColumns(count: Int, widthDp: Float, heightDp: Float, spacingDp: Float = 16f, padDp: Float = 8f): Int {
    if (count <= 1) return 1
    var best = 3
    var bestWidth = -1f
    for (columns in 1..3) {
        if ((count + columns - 1) / columns > CAMERA_GRID_MAX_ROWS) continue
        val width = cameraTileWidthDp(count, columns, widthDp, heightDp, spacingDp, padDp)
        // A clear gain is needed to prefer more columns, so ties keep the squarer layout.
        if (width > bestWidth + 1f) {
            best = columns
            bestWidth = width
        }
    }
    return best
}

// ---------------------------------------------------------------------------------------------
// Design system: status pills, header, ages, all-day rules
// ---------------------------------------------------------------------------------------------

/**
 * The looks a status pill can have. Each pairs a colour with a shape (drawn by the theme) and is
 * always shown with a word: check, X, triangle, up arrow, dot, half circle, dash or nothing.
 */
enum class PillStyle { ONLINE, OFFLINE, WARNING, UPDATE, LIVE, GOOD, FAIR, POOR, AGE, UNKNOWN }

/**
 * One word for a device's state, short enough for a status pill in a table column (at most 8
 * capitals). The full wording ([deviceStateWord]) is for sentences and the device's own page.
 */
fun deviceStateShortWord(state: DeviceState): String = when (state) {
    DeviceState.ONLINE -> "ONLINE"
    DeviceState.OFFLINE -> "OFFLINE"
    DeviceState.PENDING_ADOPTION -> "PENDING"
    DeviceState.UPDATING -> "UPDATING"
    DeviceState.GETTING_READY -> "STARTING"
    DeviceState.ADOPTING -> "ADOPTING"
    DeviceState.DELETING -> "REMOVING"
    DeviceState.CONNECTION_INTERRUPTED -> "DROPPED"
    DeviceState.ISOLATED -> "ISOLATED"
    DeviceState.U5G_INCORRECT_TOPOLOGY -> "MISWIRED"
    DeviceState.UNKNOWN -> "UNKNOWN"
}

/**
 * The pill for a device's state: its word and whether it reads as fine, busy or a problem.
 * Tables and the Wall use the short word; [long] gives the full wording where there is room.
 */
fun devicePill(state: DeviceState, long: Boolean = false): Pair<String, PillStyle> =
    (if (long) deviceStateWord(state) else deviceStateShortWord(state)) to when (deviceStateLevel(state)) {
    StatusLevel.OK -> PillStyle.ONLINE
    StatusLevel.WARNING -> PillStyle.WARNING
    StatusLevel.CRITICAL -> PillStyle.OFFLINE
}

fun retryPill(quality: RetryQuality): Pair<String, PillStyle> = when (quality) {
    RetryQuality.GOOD -> "GOOD" to PillStyle.GOOD
    RetryQuality.FAIR -> "FAIR" to PillStyle.FAIR
    RetryQuality.POOR -> "POOR" to PillStyle.POOR
}

/** "Retries: good under 10% · fair 10–25% · poor over 25%", from the thresholds actually used. */
fun retryLegend(): String {
    val poor = Math.round(HealthRules.RETRIES_HIGH_PCT)
    return "Retries: good under 10% · fair 10–$poor% · poor over $poor%"
}

/** How far along the retries bar is filled: 30% retries or more fills it. */
fun retryBarFraction(pct: Double): Float = (pct / 30.0).coerceIn(0.0, 1.0).toFloat()

/** "gateway", "switch" or "access point", from what the console says the device does. */
fun deviceRoleLabel(features: DeviceFeatures): String? = when {
    features.gateway -> "gateway"
    features.switching -> "switch"
    features.accessPoint -> "access point"
    else -> null
}

/**
 * "UDM Pro · gateway": the line under a device's name. The gateway is always named as such;
 * [withRole] adds "switch" / "access point" for the others. Empty when nothing is known.
 */
fun deviceModelLine(device: DeviceStatus, isGateway: Boolean, withRole: Boolean): String {
    val role = if (isGateway) "gateway" else if (withRole) deviceRoleLabel(device.device.features) else null
    return listOfNotNull(device.device.model, role).joinToString(" · ")
}

/** "just now", "20 s ago", "3 min ago", "2 h ago". Seconds are shown in steps of ten. */
fun agoText(ageSec: Long): String = when {
    ageSec < 10 -> "just now"
    ageSec < 60 -> "${ageSec / 10 * 10} s ago"
    ageSec < 3_600 -> "${ageSec / 60} min ago"
    else -> "${ageSec / 3_600} h ago"
}

/** The tag put on every number that comes from old data: "40 S OLD", "6 MIN OLD", "2 H OLD". */
fun agePillText(ageSec: Long): String = when {
    ageSec < 60 -> "${ageSec.coerceAtLeast(0)} S OLD"
    ageSec < 3_600 -> "${ageSec / 60} MIN OLD"
    else -> "${ageSec / 3_600} H OLD"
}

fun cameraCountText(count: Int): String = plural(count, "camera", "cameras")

/** "5 cameras · 4 live, 1 snapshot". */
fun cameraSummaryText(total: Int, live: Int): String {
    val snapshot = (total - live).coerceAtLeast(0)
    return "${cameraCountText(total)} · $live live, $snapshot snapshot"
}

/**
 * The network status line, as [networkStatusSentence], except that a network whose only trouble
 * is one busy device says so directly: "Gateway under load: CPU 88%, memory 91%".
 */
fun networkHeadline(snapshot: NetworkSnapshot, issues: List<HealthIssue>): StatusSentence {
    val base = networkStatusSentence(snapshot, issues)
    if (snapshot.devices.any { it.device.state != DeviceState.ONLINE }) return base
    val attention = issues.filter { it.severity != IssueSeverity.INFO }
    if (attention.isEmpty()) return base
    val loadOnly = attention.all { it.kind == IssueKind.CPU_HIGH || it.kind == IssueKind.MEMORY_HIGH }
    val ids = attention.map { it.deviceId }.distinct()
    if (!loadOnly || ids.size != 1 || ids[0] == null) return base
    val device = snapshot.devices.firstOrNull { it.id == ids[0] } ?: return base
    val who = if (device.id == snapshot.gatewayId) "Gateway" else device.name
    val parts = listOfNotNull(
        device.stats?.cpuPct?.takeIf { attention.any { i -> i.kind == IssueKind.CPU_HIGH } }?.let { "CPU ${percentText(it)}" },
        device.stats?.memPct?.takeIf { attention.any { i -> i.kind == IssueKind.MEMORY_HIGH } }?.let { "memory ${percentText(it)}" },
    )
    if (parts.isEmpty()) return base
    return StatusSentence("$who under load: ${parts.joinToString(", ")}", StatusLevel.WARNING)
}

/** "5 of 6 online" while a device is away, "All devices online" otherwise. Null with no devices. */
fun onlineCountText(snapshot: NetworkSnapshot): String? {
    val total = snapshot.devices.size
    if (total == 0) return null
    val online = snapshot.devices.count { it.device.state == DeviceState.ONLINE }
    return if (online == total) "All devices online" else "$online of $total online"
}

/** The names of the devices that are not online, for the line under "1 device offline". */
fun notOnlineNames(snapshot: NetworkSnapshot, max: Int = 2): String {
    val names = snapshot.devices.filter { it.device.state != DeviceState.ONLINE }.map { it.name }
    val rest = names.size - max
    return names.take(max).joinToString(", ") + if (rest > 0) " and $rest more" else ""
}

/**
 * The few words on the right of the header.
 *
 * @param cameraCount null while the camera list is loading.
 * @param clientCount null until the client list has been read.
 */
fun headerMeta(
    section: Section,
    cameraCount: Int?,
    network: NetworkStatus,
    deviceCount: Int?,
    clientCount: Int?,
): String = when (section) {
    Section.WALL, Section.CAMERAS -> cameraCount?.let { cameraCountText(it) } ?: "Connecting"
    Section.SETTINGS -> "Read-only"
    Section.NETWORK, Section.CLIENTS -> when (network) {
        is NetworkStatus.Loading -> if (deviceCount == null) "Connecting" else networkCounts(section, deviceCount, clientCount)
        is NetworkStatus.NoAccess -> "Cameras only"
        is NetworkStatus.CertificateChanged -> "Not connected"
        is NetworkStatus.Error -> "Offline"
        is NetworkStatus.Stale -> "Offline · data ${agePillText(network.ageSec).lowercase(Locale.US)}"
        is NetworkStatus.Ok -> networkCounts(section, deviceCount, clientCount)
    }
}

/** The header's few words, with the update note after them when there is one. */
fun withUpdateNote(meta: String, note: String?): String = if (note == null) meta else "$meta · $note"

private fun networkCounts(section: Section, deviceCount: Int?, clientCount: Int?): String {
    val clients = clientCount?.let { plural(it, "client", "clients") }
    if (section == Section.CLIENTS) return clients ?: "Reading clients"
    return listOfNotNull(deviceCount?.let { plural(it, "device", "devices") }, clients).joinToString(" · ")
}

/** First read of the network: 1 while nothing has arrived, 2 while the clients are still to come, 3 when complete. */
fun loadingStep(snapshot: NetworkSnapshot?): Int = when {
    snapshot == null -> 1
    snapshot.clientsFetchedAt == null -> 2
    else -> 3
}

const val PIXEL_SHIFT_INTERVAL_MS = 10 * 60_000L
const val PIXEL_SHIFT_MAX_DP = 2
const val WALL_TABS_DIM_AFTER_MS = 30_000L

/**
 * Where the whole layout sits during the [step]-th ten minutes, in dp from its home position:
 * a slow walk around a square of [PIXEL_SHIFT_MAX_DP], starting at home, so nothing bright
 * stays on the same pixels all day.
 */
fun pixelShiftDp(step: Long): Pair<Int, Int> {
    val m = PIXEL_SHIFT_MAX_DP
    val path = listOf(0 to 0, m to 0, m to m, 0 to m, -m to m, -m to 0, -m to -m, 0 to -m, m to -m)
    return path[Math.floorMod(step, path.size.toLong()).toInt()]
}

/** The corner the full-screen SNAPSHOT MODE badge sits in: 0 bottom-left, then clockwise. */
fun snapshotBadgeCorner(step: Long): Int = Math.floorMod(step, 4L).toInt()

// ---------------------------------------------------------------------------------------------
// "Needs attention" rows and per-device notes
// ---------------------------------------------------------------------------------------------

/** One line of the Wall's attention list: who, a few words of detail, and a pill. */
data class AttentionRow(val name: String, val detail: String, val pillText: String, val pill: PillStyle)

/** An issue as a row. The device's name comes from the snapshot; issues without a device use their sentence. */
fun attentionRow(issue: HealthIssue, snapshot: NetworkSnapshot): AttentionRow {
    val device = issue.deviceId?.let { id -> snapshot.devices.firstOrNull { it.id == id } }
    val name = device?.name ?: issue.message
    return when (issue.kind) {
        IssueKind.DEVICE_NOT_ONLINE -> {
            val (word, style) = devicePill(device?.device?.state ?: DeviceState.OFFLINE)
            AttentionRow(name, "", word, style)
        }
        IssueKind.CPU_HIGH -> AttentionRow(name, device?.stats?.cpuPct?.let { "CPU ${percentText(it)}" }.orEmpty(), "HIGH LOAD", PillStyle.WARNING)
        IssueKind.MEMORY_HIGH -> AttentionRow(name, device?.stats?.memPct?.let { "Memory ${percentText(it)}" }.orEmpty(), "HIGH", PillStyle.WARNING)
        IssueKind.HEARTBEAT_LATE -> AttentionRow(name, "Not reporting", "LATE", PillStyle.WARNING)
        IssueKind.FIRMWARE_UPDATE -> AttentionRow(name, "", "UPDATE", PillStyle.UPDATE)
        IssueKind.UNSUPPORTED -> AttentionRow(name, "", "UNSUPPORTED", PillStyle.WARNING)
        IssueKind.PENDING_DEVICES -> AttentionRow(issue.message.replaceFirstChar { it.uppercase() }, "", "PENDING", PillStyle.UNKNOWN)
        IssueKind.RADIO_RETRIES -> AttentionRow(name, "Wi-Fi retries", "POOR", PillStyle.POOR)
        IssueKind.PORT_SLOW -> AttentionRow(name, "Port speed", "SLOW", PillStyle.UNKNOWN)
        IssueKind.POE_LIMITED -> AttentionRow(name, "PoE", "LIMITED", PillStyle.WARNING)
    }
}

/**
 * The Wall's "needs attention" list: one row per device, from the issues that really need
 * attention. Things that are only good to know (a firmware update, a slow port, devices waiting
 * for adoption) are left to the Network tab. A device that is not online says so; one that is
 * busy gets a single row for CPU and memory together; issues without a device keep a row each.
 */
fun wallAttentionRows(issues: List<HealthIssue>, snapshot: NetworkSnapshot): List<AttentionRow> {
    val attention = issues.filter { it.severity != IssueSeverity.INFO }
    val rows = ArrayList<AttentionRow>()
    val seen = HashSet<String>()
    for (issue in attention) {
        val id = issue.deviceId
        if (id == null) {
            rows += attentionRow(issue, snapshot)
            continue
        }
        if (!seen.add(id)) continue
        val own = attention.filter { it.deviceId == id }
        val offline = own.firstOrNull { it.kind == IssueKind.DEVICE_NOT_ONLINE }
        val cpu = own.firstOrNull { it.kind == IssueKind.CPU_HIGH }
        val memory = own.firstOrNull { it.kind == IssueKind.MEMORY_HIGH }
        rows += when {
            offline != null -> attentionRow(offline, snapshot)
            cpu != null && memory != null -> {
                val both = listOf(attentionRow(cpu, snapshot), attentionRow(memory, snapshot))
                both[0].copy(detail = both.map { it.detail }.filter { it.isNotEmpty() }.joinToString(" · "), pillText = "HIGH LOAD")
            }
            else -> attentionRow(own[0], snapshot)
        }
    }
    return rows
}

/**
 * A few words for the device's row in the health table about issues the row's own cells don't
 * show (state, CPU, memory and firmware each have a cell): "not reporting · PoE limited".
 */
fun deviceRowNote(issues: List<HealthIssue>): String = issues.mapNotNull {
    when (it.kind) {
        IssueKind.HEARTBEAT_LATE -> "not reporting"
        IssueKind.UNSUPPORTED -> "no longer supported"
        IssueKind.RADIO_RETRIES -> "Wi-Fi retries high"
        IssueKind.PORT_SLOW -> "slow port"
        IssueKind.POE_LIMITED -> "PoE limited"
        else -> null
    }
}.distinct().joinToString(" · ")

// ---------------------------------------------------------------------------------------------
// Port map: the faceplate layout
// ---------------------------------------------------------------------------------------------

/** True for SFP, SFP+, SFP28, QSFP28 and the like: drawn in their own group. */
fun isFiberConnector(connector: String?): Boolean = connector?.uppercase(Locale.US)?.contains("SFP") == true

/** A connector name as printed: "RJ45", "SFP+", "SFP28". */
fun connectorLabel(connector: String?): String = when (val c = connector?.trim()?.uppercase(Locale.US)) {
    null, "" -> "port"
    "SFPPLUS" -> "SFP+"
    else -> c
}

/** "PORTS · 16 RJ45 + 2 SFP+ · 12 UP". */
fun portSummary(ports: List<NetPort>): String {
    val kinds = ports.groupBy { connectorLabel(it.connector) }
        .map { (label, list) -> if (label == "port") plural(list.size, "port", "ports") else "${list.size} $label" }
        .joinToString(" + ")
    return "PORTS · $kinds · ${ports.count { it.state == LinkState.UP }} UP"
}

/** One block of copper ports as it sits on the device: one row, or odd numbers above even. */
data class PortBank(val rows: List<List<NetPort>>)

/**
 * How a device's ports are drawn.
 *
 * @param compact smaller blocks with short speed labels (more than 16 copper ports).
 * @param blockWidthDp widest a block gets; they shrink to fit the panel.
 * @param fiberBeside the SFP group stands to the right of the copper ports rather than below.
 */
data class PortMapLayout(
    val banks: List<PortBank>,
    val fiber: List<NetPort>,
    val compact: Boolean,
    val blockWidthDp: Int,
    val blockHeightDp: Int,
    val fiberBeside: Boolean,
) {
    /** Rows in the tallest bank: the SFP group beside it is stacked this high. */
    val bankRows: Int get() = banks.maxOfOrNull { it.rows.size }?.coerceAtLeast(1) ?: 1

    /** Blocks side by side in the widest line, counting an SFP group standing beside the copper. */
    val columns: Int get() {
        val copper = banks.maxOfOrNull { b -> b.rows.maxOfOrNull { it.size } ?: 0 } ?: 0
        val beside = if (fiberBeside) (fiber.size + bankRows - 1) / bankRows else 0
        return maxOf(copper + beside, if (fiberBeside) 0 else fiber.size, 1)
    }
}

const val PORT_BANK_SIZE = 24

/**
 * Lays ports out like the faceplate: up to 8 copper ports in one row; more in two rows with odd
 * numbers on top and even below; more than 24 in banks of 24. SFP ports form their own group,
 * beside the copper ports when those take 8 columns or fewer, else on a line below.
 */
fun portMapLayout(ports: List<NetPort>): PortMapLayout {
    val fiber = ports.filter { isFiberConnector(it.connector) }
    val copper = ports.filterNot { isFiberConnector(it.connector) }
    val compact = copper.size > 16
    val banks = when {
        copper.isEmpty() -> emptyList()
        copper.size <= 8 -> listOf(PortBank(listOf(copper)))
        else -> copper.chunked(PORT_BANK_SIZE).map { bank ->
            // By position within the bank, so a device that numbers from 0, or skips numbers, still pairs up.
            PortBank(listOf(bank.filterIndexed { i, _ -> i % 2 == 0 }, bank.filterIndexed { i, _ -> i % 2 == 1 }))
        }
    }
    val copperColumns = banks.maxOfOrNull { b -> b.rows.maxOfOrNull { it.size } ?: 0 } ?: 0
    val fiberBeside = fiber.isNotEmpty() && copperColumns in 1..8
    return PortMapLayout(
        banks = banks,
        fiber = fiber,
        compact = compact,
        blockWidthDp = when {
            compact -> 64
            copper.size <= 8 && fiber.isEmpty() -> 95
            else -> 85
        },
        blockHeightDp = when {
            !compact -> 75
            copper.size > PORT_BANK_SIZE -> 55
            else -> 63
        },
        fiberBeside = fiberBeside,
    )
}

/** Speed for a compact block: "1G", "2.5G", "100M". A dash when the link is down. */
fun portSpeedShort(port: NetPort): String {
    val mbps = port.speedMbps
    if (port.state != LinkState.UP || mbps == null || mbps <= 0) return "—"
    val text = if (mbps < 1000) "${mbps}M" else portSpeedLabel(mbps)
    return if (isSlowPort(port)) "$text!" else text
}

/** Speed for a standard block: "1 Gbps", "100 Mbps!" when linked far below the port's capability. */
fun portSpeedLong(port: NetPort): String {
    val mbps = port.speedMbps
    if (port.state != LinkState.UP || mbps == null || mbps <= 0) return "—"
    return formatLinkSpeed(mbps) + if (isSlowPort(port)) "!" else ""
}

/** "Port 7 · Up · 1 Gbps · PoE on": the focused port in words. */
fun portDescription(port: NetPort): String {
    val state = when (port.state) {
        LinkState.UP -> "Up"
        LinkState.DOWN -> "Down"
        LinkState.UNKNOWN -> "Not reported"
    }
    val speed = port.speedMbps?.takeIf { port.state == LinkState.UP && it > 0 }?.let {
        formatLinkSpeed(it) + if (isSlowPort(port)) " (port can do ${formatLinkSpeed(port.maxSpeedMbps ?: it)})" else ""
    }
    val poe = when (port.poe?.state) {
        PoeState.UP -> "PoE on"
        PoeState.LIMITED -> "PoE power limited"
        else -> null
    }
    val connector = connectorLabel(port.connector).takeIf { isFiberConnector(port.connector) }
    return listOfNotNull("Port ${port.idx ?: "?"}", connector, state, speed, poe).joinToString(" · ")
}

// ---------------------------------------------------------------------------------------------
// Clients: grouping, labels and paging text
// ---------------------------------------------------------------------------------------------

enum class ClientGroup(val label: String) {
    NONE("None"), PARENT("Access point / switch");

    fun next(): ClientGroup = entries[(ordinal + 1) % entries.size]
}

fun clientSortLabel(sort: ClientSort): String = when (sort) {
    ClientSort.NAME -> "Name"
    ClientSort.NEWEST -> "Newest connection"
    ClientSort.TYPE -> "Type"
}

fun clientTypeLabel(type: ClientType): String = when (type) {
    ClientType.WIRED -> "Wired"
    ClientType.WIRELESS -> "Wireless"
    ClientType.VPN -> "VPN"
    ClientType.TELEPORT -> "Teleport"
    ClientType.UNKNOWN -> "Other"
}

/** What the clients list draws: a group heading, or a client. */
sealed class ClientListItem {
    abstract val key: String

    data class Heading(override val key: String, val title: String, val count: Int) : ClientListItem()

    /** @param rowIndex position among the rows only (headings not counted). */
    data class Client(val row: ClientRow, val rowIndex: Int) : ClientListItem() {
        override val key: String get() = row.key
    }
}

/**
 * The rows as list items. With [ClientGroup.PARENT] they are gathered under the device each is
 * connected through (by name; clients with no known parent last), keeping their order within a group.
 */
fun groupClientRows(rows: List<ClientRow>, group: ClientGroup): List<ClientListItem> {
    if (group == ClientGroup.NONE) return rows.mapIndexed { i, r -> ClientListItem.Client(r, i) }
    val groups = rows.groupBy { it.parent }.toList()
        .sortedWith(compareBy<Pair<String, List<ClientRow>>> { it.first == "–" }.thenBy { it.first.lowercase(Locale.US) })
    val items = ArrayList<ClientListItem>(rows.size + groups.size)
    var index = 0
    for ((parent, members) in groups) {
        items += ClientListItem.Heading("heading|$parent", if (parent == "–") "Not reported" else parent, members.size)
        for (r in members) items += ClientListItem.Client(r, index++)
    }
    return items
}

/**
 * "Page 2 of 7 · rows 9–16 of 55". Empty for an empty list.
 *
 * @param visibleRows rows fully on screen now, starting at [firstRow]: the range that is named.
 * @param pageSize rows a full screen holds. It must not change while scrolling, so that the
 *   number of pages stays put when a group heading or a half row comes into view.
 */
fun clientPageText(firstRow: Int, visibleRows: Int, total: Int, pageSize: Int = visibleRows): String {
    if (total <= 0) return ""
    val perPage = pageSize.coerceIn(1, total)
    val first = firstRow.coerceIn(0, total - 1)
    val last = (first + visibleRows.coerceIn(1, total) - 1).coerceAtMost(total - 1)
    val pages = (total + perPage - 1) / perPage
    val page = if (last == total - 1) pages else first / perPage + 1
    return "Page $page of $pages · rows ${first + 1}–${last + 1} of $total"
}

// ---------------------------------------------------------------------------------------------
// Settings and camera wording
// ---------------------------------------------------------------------------------------------

/** The saved API key as the settings screen shows it: dots, plus its last 4 characters when it is long. */
fun maskedKeyDisplay(stored: String): String? = when {
    stored.isBlank() -> null
    stored.length >= 16 -> "•••• •••• ${stored.takeLast(4)}"
    else -> "•••• ••••"
}

fun snapshotIntervalLabel(seconds: Int): String = "Every $seconds s"

/**
 * The notes under the camera grid, most useful first: cameras that can't be live, naming the
 * camera when it is the only one ("Garage has RTSP turned off in Protect, so it shows a snapshot
 * every 10 s"), cameras that need Medium switched on, and a busy console.
 *
 * @param rtspOffNames cameras with every stream off.
 * @param highOnlyNames cameras with only High on, counted only while the grid plays live video.
 * @param busyCpuPct the console's CPU while it is high enough to be an issue.
 */
fun cameraFooterHints(rtspOffNames: List<String>, highOnlyNames: List<String>, snapshotSeconds: Int, busyCpuPct: Int? = null): List<String> = listOfNotNull(
    when {
        rtspOffNames.size == 1 -> "${rtspOffNames[0]} has RTSP turned off in Protect, so it shows a snapshot every $snapshotSeconds s"
        rtspOffNames.size > 1 -> "${rtspOffNames.size} cameras have RTSP turned off in Protect, so they show a snapshot every $snapshotSeconds s"
        else -> null
    },
    when {
        highOnlyNames.size == 1 -> "${highOnlyNames[0]} only has High quality on. Turn on Medium in Protect for live video in the grid"
        highOnlyNames.size > 1 -> "${highOnlyNames.size} cameras only have High quality on. Turn on Medium in Protect for live video in the grid"
        else -> null
    },
    busyCpuPct?.let { "Console busy (CPU $it%), live video may stutter" },
)
