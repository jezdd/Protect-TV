package io.github.jezdd.protecttv

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Where a D-pad list was left: scroll position and the row that had focus. Kept above the sections. */
@Stable
open class ListUi {
    var lastKey by mutableStateOf<String?>(null)

    /** Position of the row that had focus last: where to land if that row disappears. */
    @Volatile
    var lastIndex: Int = 0
    val listState = LazyListState()

    /** Attached to the row that should take focus when the list is entered. */
    val entry = FocusRequester()

    /** True while a control above the list (Sort, Show) has focus: the list must not take it away. */
    @Volatile
    var controlsFocused: Boolean = false
}

@Stable
class NetworkUi : ListUi() {
    /** Key of the device whose detail screen is open, or null for the overview. */
    var detailKey by mutableStateOf<String?>(null)
}

/**
 * The row that had focus has left the list: make the row now at its position the entry row,
 * bring it on screen if needed (an unattached row can't take focus) and, with [takeFocus], focus it.
 *
 * @param itemIndex where row number n sits in the lazy list, when the list also holds headings.
 */
internal suspend fun refocusNearestRow(ui: ListUi, keys: List<String>, takeFocus: Boolean, itemIndex: (Int) -> Int = { it }) {
    if (keys.isEmpty()) return
    val index = clampIndex(ui.lastIndex, keys.size)
    ui.lastIndex = index
    ui.lastKey = keys[index]
    if (!takeFocus) return
    val item = itemIndex(index)
    if (ui.listState.layoutInfo.visibleItemsInfo.none { it.index == item }) ui.listState.scrollToItem(item)
    withFrameNanos { } // let the row be composed before asking it to take focus
    runCatching { ui.entry.requestFocus() }
}

/** Download is the solid blue line, upload the dashed amber one: told apart by shape as well as colour. */
internal val DownloadColor = Tv.AccentText
internal val UploadColor = Tv.Warning

/** A device's key in lists: its id, or its position when the console gave it none. */
internal fun deviceKey(device: DeviceStatus, index: Int): String = device.id ?: "device-$index"

/** What the network screens need to know about the rest of the app, for their explanations. */
class NetworkAbout(
    val consoleName: String?,
    /** "5 cameras · 4 live, 1 snapshot", or null while the camera list isn't loaded. */
    val cameraSummary: String?,
    /** Switches network status off in Settings, which removes the Wall, Network and Clients tabs. */
    val onHideNetwork: () -> Unit,
) {
    val console: String get() = consoleName ?: "the console"
}

/**
 * The Network section: a status banner, three number tiles (gateway throughput, clients,
 * networks) and the device health table. States: loading, live, old data (kept, dimmed and
 * marked with its age), console unreachable, no Network API access, and console certificate
 * changed. OK on a device opens [DeviceDetailScreen]; Back there returns here with focus on the
 * same row.
 */
@Composable
fun NetworkScreen(
    network: NetworkState,
    ui: NetworkUi,
    focus: ContentFocus,
    about: NetworkAbout,
    onOpenClients: (deviceId: String?) -> Unit,
    onRetry: () -> Unit,
    onReviewCertificate: (ConsoleCertificateChangedException) -> Unit,
) {
    val snapshot = network.snapshot
    if (snapshot == null || network.status is NetworkStatus.CertificateChanged || network.status is NetworkStatus.NoAccess) {
        NetworkUnavailable(network, focus, about, onRetry, onReviewCertificate)
        return
    }
    val detailKey = ui.detailKey
    val detailIndex = if (detailKey == null) -1 else snapshot.devices.indices.firstOrNull { deviceKey(snapshot.devices[it], it) == detailKey } ?: -1
    if (detailKey != null && detailIndex < 0) {
        // The device left the network while its details were open: back to the list.
        LaunchedEffect(detailKey) { ui.detailKey = null }
    }
    if (detailIndex >= 0) {
        DeviceDetailScreen(
            device = snapshot.devices[detailIndex],
            snapshot = snapshot,
            issues = network.issues,
            stale = network.status as? NetworkStatus.Stale,
            focus = focus,
            onOpenClients = onOpenClients,
            onBack = { ui.detailKey = null },
        )
        return
    }

    val stale = network.status as? NetworkStatus.Stale
    val asOf = if (stale != null) localTime(snapshot.fetchedAt).format(timeFormatter()) else null
    // "Try now" exists only while the data is old. If it had focus when the console answered
    // again, it leaves the screen and would take focus with it: hand focus to the device list.
    val isStale = stale != null
    val staleNow by rememberUpdatedState(isStale)
    val tryNowFocused = remember { booleanArrayOf(false) }
    LaunchedEffect(isStale) {
        if (!isStale && tryNowFocused[0]) {
            tryNowFocused[0] = false
            ui.controlsFocused = false
            withFrameNanos { }
            if (!focus.tabsFocused && runCatching { ui.entry.requestFocus() }.isFailure) focus.enterContent()
        }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Tv.Space3)) {
        StatusBanner(network, snapshot, about, onRetry, onControlFocus = { focused ->
            ui.controlsFocused = focused
            // Losing focus because the button itself went away must not clear the mark.
            if (focused) tryNowFocused[0] = true else if (staleNow) tryNowFocused[0] = false
        })
        Row(Modifier.fillMaxWidth().height(105.dp), horizontalArrangement = Arrangement.spacedBy(Tv.Space4)) {
            ThroughputTile(network, snapshot, stale, asOf, Modifier.weight(864f).fillMaxHeight())
            ClientsTile(snapshot, stale, network.status is NetworkStatus.Loading, Modifier.weight(420f).fillMaxHeight(), onFocusChange = { ui.controlsFocused = it }) { onOpenClients(null) }
            NetworksTile(snapshot, Modifier.weight(396f).fillMaxHeight())
        }
        // Old data stays on screen, dimmed, so it can't be mistaken for a live reading.
        Column(Modifier.weight(1f).fillMaxWidth().alpha(if (stale != null) 0.72f else 1f).clip(Tv.PanelShape).background(Tv.Panel)) {
            TvTableHeader {
                TvText(if (asOf != null) "DEVICE · AS OF ${asOf.uppercase()}" else "DEVICE", Tv.ColumnHead, Modifier.weight(DeviceColumn))
                TvText("STATUS", Tv.ColumnHead, Modifier.weight(StatusColumn))
                TvText("CPU", Tv.ColumnHead, Modifier.weight(MeterColumn))
                TvText("MEMORY", Tv.ColumnHead, Modifier.weight(MeterColumn))
                TvText("UPTIME", Tv.ColumnHead, Modifier.weight(UptimeColumn))
                TvText("FIRMWARE", Tv.ColumnHead, Modifier.weight(FirmwareColumn))
            }
            DeviceList(snapshot, network.issues, ui, focus, about)
        }
    }
}

// Column shares of the device table. The design draws 30 / 14 / 13 / 13 / 12 / 18 percent with
// short sample values; a little of the name's and uptime's room goes to the others so that
// "100%" fits beside its HIGH pill and a four-part firmware version fits beside UPDATE.
private const val DeviceColumn = 25f
private const val StatusColumn = 15f
private const val MeterColumn = 14f
private const val UptimeColumn = 11f
private const val FirmwareColumn = 21f

/**
 * The banner across the top: a mark and one sentence for the whole network, with a few words on
 * the right. While the console can't be reached it says so instead, with the time of the data
 * on screen and a "Try now" button.
 */
@Composable
private fun StatusBanner(
    network: NetworkState,
    snapshot: NetworkSnapshot,
    about: NetworkAbout,
    onRetry: () -> Unit,
    onControlFocus: (Boolean) -> Unit,
) {
    val headline = remember(snapshot, network.issues) { networkHeadline(snapshot, network.issues) }
    val status = network.status
    val level = if (status is NetworkStatus.Stale) StatusLevel.WARNING else headline.level
    Row(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(Tv.PanelShape)
            .background(level.panel())
            .padding(start = 14.dp, end = if (status is NetworkStatus.Stale) Tv.FocusRoom else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusBadge(level)
        Spacer(Modifier.width(Tv.FocusRoom))
        if (status is NetworkStatus.Stale) {
            Column(Modifier.weight(1f)) {
                TvText("Can't reach ${about.console}", Tv.TitleSmall)
                TvText(
                    "Showing data from ${localTime(snapshot.fetchedAt).format(timeFormatter())} · trying again automatically",
                    Tv.Small,
                    color = Tv.TextSoft,
                )
            }
            Spacer(Modifier.width(Tv.Space4))
            TvButton("Try now", onClick = onRetry, compact = true, onFocusChange = onControlFocus)
        } else {
            TvText(headline.text, Tv.Title, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(Tv.Space4))
            val step = loadingStep(snapshot)
            if (step < 3 && status is NetworkStatus.Loading) {
                // The first read is still going: devices are here, clients are next. (Once the
                // read is over, a client list that failed is the Clients tile's to report: the
                // banner goes back to the network's status.)
                TvText("Step $step of 3: clients", Tv.Small, color = Tv.TextSoft)
                Spacer(Modifier.width(Tv.Space3))
                StepBars(step)
            } else {
                val now = rememberNowMs()
                val pending = snapshot.pendingCount?.takeIf { it > 0 }
                    ?.let { if (it == 1) "1 device waiting for adoption" else "$it devices waiting for adoption" }
                val right = when {
                    headline.level != StatusLevel.OK -> listOfNotNull(onlineCountText(snapshot), pending).joinToString(" · ")
                    else -> listOfNotNull(
                        "Updated ${agoText(((now - snapshot.fetchedAt) / 1000).coerceAtLeast(0))}",
                        pending ?: "every ${NetworkMonitor.DEVICES_INTERVAL_MS / 1000} s",
                    ).joinToString(" · ")
                }
                TvText(right, Tv.Small)
            }
        }
    }
}

/** The frame of a number tile: 105 dp tall, a label at the top left and an age tag at the right when the data is old. */
@Composable
private fun NumberTile(
    label: String,
    stale: NetworkStatus.Stale?,
    modifier: Modifier = Modifier,
    background: Color = Tv.Panel,
    content: @Composable () -> Unit,
) {
    Column(
        modifier.clip(Tv.PanelShape).background(background).padding(horizontal = 13.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        // The age tag is taller than the label; it may stand proud of this line (into the tile's
        // padding) so that the numbers below keep exactly the room they have without it.
        Row(Modifier.height(15.dp), verticalAlignment = Alignment.CenterVertically) {
            TvLabel(label, Modifier.weight(1f))
            if (stale != null) StatusPill(agePillText(stale.ageSec), PillStyle.AGE, Modifier.wrapContentHeight(unbounded = true))
        }
        content()
    }
}

@Composable
private fun ThroughputTile(network: NetworkState, snapshot: NetworkSnapshot, stale: NetworkStatus.Stale?, asOf: String?, modifier: Modifier) {
    NumberTile(if (asOf != null) "GATEWAY THROUGHPUT AT ${asOf.uppercase()}" else "GATEWAY THROUGHPUT NOW", stale, modifier) {
        val stats = snapshot.gateway?.stats
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                TileRate(stats?.uplinkRxBps, "down", DownloadColor)
                TileRate(stats?.uplinkTxBps, "up", UploadColor)
            }
            Column(Modifier.width(210.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                UplinkTrend(network.trend, Modifier.fillMaxWidth().weight(1f))
                val peak = trendPeakBps(network.trend)?.takeIf { network.trend.size >= 2 }
                TvText(if (peak != null) "Last 30 min · peak ${formatRate(peak)}" else "Last 30 min", Tv.Caption)
            }
        }
    }
}

@Composable
private fun TileRate(bps: Long?, direction: String, color: Color) {
    val (number, unit) = rateParts(bps)
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        TvText(number, Tv.HeroTight, modifier = Modifier.alignByBaseline())
        if (unit.isNotEmpty()) TvText(unit, Tv.BodyStrong, modifier = Modifier.alignByBaseline())
        TvText(direction, Tv.SmallStrong, color = color, modifier = Modifier.alignByBaseline())
    }
}

/** The client count. Focusable: OK opens the Clients section. */
@Composable
private fun ClientsTile(
    snapshot: NetworkSnapshot,
    stale: NetworkStatus.Stale?,
    loading: Boolean,
    modifier: Modifier,
    onFocusChange: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    NumberTile(
        "CLIENTS", stale.takeIf { snapshot.clientsFetchedAt != null },
        modifier
            .onFocusChanged { onFocusChange(it.isFocused) }
            .tvFocus(focused, FocusScale.TILE)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        background = if (focused) Tv.FocusFill else Tv.Panel,
    ) {
        if (snapshot.clientsFetchedAt == null) {
            // The client list hasn't been read yet: an empty list here means "unknown", not "nobody connected".
            TvText("–", Tv.Display, color = Tv.TextMuted)
            TvText(if (loading) "Reading clients" else "Client list not available", Tv.Body, color = Tv.TextDim)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(Tv.Space2)) {
                TvText("${snapshot.clients.size}", Tv.Display, modifier = Modifier.alignByBaseline())
                TvText("connected", Tv.Row, color = Tv.TextSoft, modifier = Modifier.alignByBaseline())
            }
            TvText(remember(snapshot.clients) { clientSplitText(snapshot.clients).replace("  ·  ", " · ") }, Tv.Body, color = Tv.TextSoft)
        }
    }
}

@Composable
private fun NetworksTile(snapshot: NetworkSnapshot, modifier: Modifier) {
    NumberTile("NETWORKS", null, modifier) {
        val wifi = snapshot.wifi
        val networks = snapshot.networks
        if (wifi == null && networks == null) {
            TvText("Not reported", Tv.Caption)
        } else {
            if (wifi != null) CountLine(wifi.size, if (wifi.size == 1) "Wi-Fi network" else "Wi-Fi networks")
            if (networks != null) CountLine(networks.size, if (networks.size == 1) "network / VLAN" else "networks / VLANs")
        }
    }
}

@Composable
private fun CountLine(count: Int, what: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        TvText("$count", Tv.HeroSmall, modifier = Modifier.alignByBaseline())
        TvText(what, Tv.BodyStrong, modifier = Modifier.alignByBaseline())
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeviceList(snapshot: NetworkSnapshot, issues: List<HealthIssue>, ui: NetworkUi, focus: ContentFocus, about: NetworkAbout) {
    val devices = snapshot.devices
    if (devices.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(Tv.Space5)) {
            TvText("${about.console.replaceFirstChar { it.uppercase() }} reports no UniFi devices.", Tv.BodyLong, color = Tv.TextSoft, maxLines = 2)
        }
        return
    }
    val keys = remember(devices) { devices.mapIndexed { i, d -> deviceKey(d, i) } }
    val keySet = remember(keys) { keys.toSet() }
    val entryKey = remember(keys) {
        derivedStateOf { ui.lastKey?.takeIf { it in keySet } ?: keys.getOrNull(clampIndex(ui.lastIndex, keys.size)) }
    }
    val issuesByDevice = remember(issues) { issues.filter { it.deviceId != null }.groupBy { it.deviceId } }
    ContentEntry(focus, "network-list") { ui.entry.requestFocus() }
    // If the focused device disappears from the list, move focus to the nearest row that still exists.
    LaunchedEffect(keys) {
        val last = ui.lastKey
        if (last != null && last !in keySet) {
            refocusNearestRow(ui, keys, takeFocus = !focus.tabsFocused && !ui.controlsFocused)
        }
    }
    // The list scrolls only when it must, keeping the focused row two rows from the edge.
    CompositionLocalProvider(LocalBringIntoViewSpec provides rememberNearestEdgeBringIntoView(TableScrollRoom)) {
    LazyColumn(state = ui.listState, modifier = Modifier.fillMaxSize()) {
        items(devices.size, key = { keys[it] }) { i ->
            val key = keys[i]
            val isEntry by remember(key, entryKey) { derivedStateOf { entryKey.value == key } }
            DeviceRow(
                device = devices[i],
                isGateway = devices[i].id != null && devices[i].id == snapshot.gatewayId,
                issues = issuesByDevice[devices[i].id].orEmpty(),
                isEntry = isEntry,
                entry = ui.entry,
                onFocused = {
                    ui.lastKey = key
                    ui.lastIndex = i
                },
                onClick = {
                    ui.lastKey = key
                    ui.lastIndex = i
                    ui.detailKey = key
                },
            )
        }
    }
    }
}

/** One device: name and model, status pill, CPU and memory with a meter, uptime, firmware. OK opens its details. */
@Composable
private fun DeviceRow(
    device: DeviceStatus,
    isGateway: Boolean,
    issues: List<HealthIssue>,
    isEntry: Boolean,
    entry: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    val d = device.device
    val online = d.state == DeviceState.ONLINE
    val stats = device.stats
    TvTableRow(isEntry = isEntry, entry = entry, onFocused = onFocused, onClick = onClick, minHeight = 38.dp) {
        Column(Modifier.weight(DeviceColumn).padding(end = Tv.Space3), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            TvText(device.name, Tv.Row)
            val note = remember(issues) { deviceRowNote(issues) }
            val model = deviceModelLine(device, isGateway, withRole = false)
            Row {
                if (model.isNotEmpty()) TvText(model, Tv.Caption, modifier = Modifier.weight(1f, fill = false))
                if (note.isNotEmpty()) TvText(if (model.isNotEmpty()) " · $note" else note, Tv.Caption, color = Tv.Warning)
            }
        }
        Box(Modifier.weight(StatusColumn).padding(end = Tv.Space3)) {
            val (word, style) = devicePill(d.state)
            StatusPill(word, style)
        }
        MeterCell(stats?.cpuPct, online, high = issues.any { it.kind == IssueKind.CPU_HIGH })
        MeterCell(stats?.memPct, online, high = issues.any { it.kind == IssueKind.MEMORY_HIGH })
        TvText(
            stats?.uptimeSec?.takeIf { online }?.let { formatUptime(it) } ?: "—",
            Tv.Body,
            color = if (stats?.uptimeSec != null && online) Tv.TextBody else Tv.TextMuted,
            modifier = Modifier.weight(UptimeColumn),
        )
        Row(
            Modifier.weight(FirmwareColumn),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tv.Space2),
        ) {
            TvText(
                d.firmwareVersion ?: "—",
                Tv.Body,
                color = if (d.firmwareVersion != null) Tv.TextSoft else Tv.TextMuted,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (d.firmwareUpdatable == true) StatusPill("UPDATE", PillStyle.UPDATE)
        }
    }
}

/** A percentage with a small meter; with the HIGH pill instead of the meter when it is an issue. */
@Composable
private fun RowScope.MeterCell(pct: Double?, online: Boolean, high: Boolean) {
    // The HIGH pill is the widest thing this cell shows: it gets the cell's whole width.
    Row(Modifier.weight(MeterColumn).padding(end = if (high && online && pct != null) Tv.Space1 else Tv.Space3), verticalAlignment = Alignment.CenterVertically) {
        when {
            !online -> TvText("—", Tv.Row, color = Tv.TextMuted)
            pct == null -> TvText("Not reported", Tv.Caption)
            high -> {
                TvText(percentText(pct), Tv.RowStrong, color = Tv.Warning)
                Spacer(Modifier.width(Tv.Space1))
                StatusPill("HIGH", PillStyle.WARNING)
            }
            else -> {
                TvText(percentText(pct), Tv.Row, modifier = Modifier.width(34.dp))
                Spacer(Modifier.width(Tv.Space2))
                Meter((pct / 100.0).toFloat(), Tv.AccentText, Modifier.width(45.dp))
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Pieces shared with the Wall and the Clients list
// ---------------------------------------------------------------------------------------------

/** The key to the trend's two lines: a solid sample and a dashed one, each with its word. */
@Composable
internal fun TrendLegend(down: String, up: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tv.Space1)) {
        Canvas(Modifier.width(18.dp).height(Tv.ChartStroke)) {
            drawLine(DownloadColor, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), size.height)
        }
        TvText(down, Tv.Caption)
        Spacer(Modifier.width(Tv.Space2))
        Canvas(Modifier.width(18.dp).height(Tv.ChartStroke)) {
            drawLine(
                UploadColor, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), size.height,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
            )
        }
        TvText(up, Tv.Caption)
    }
}

/**
 * Download (solid) and upload (dashed) over the last 30 minutes. Samples are placed by time, so
 * a short history sits at the right-hand edge; with fewer than two samples it says so in words.
 * Redrawn once per sample; never animated.
 */
@Composable
internal fun UplinkTrend(trend: List<RateSample>, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.CenterStart) {
        if (trend.size < 2) {
            TvText("Trend starts after the first 30 s sample", Tv.Caption, maxLines = 2)
        } else Canvas(Modifier.fillMaxSize()) {
            val stroke = Tv.ChartStroke.toPx()
            val hairline = Tv.Stroke.toPx()
            val top = stroke
            val bottom = size.height - hairline - stroke / 2
            val peak = (trendPeakBps(trend) ?: 0L).coerceAtLeast(1L).toFloat()
            val end = trend.last().at
            val windowMs = (NetworkMonitor.TREND_SAMPLES * NetworkMonitor.DEVICES_INTERVAL_MS).toFloat()
            fun x(sample: RateSample): Float = size.width * (1f - ((end - sample.at) / windowMs).coerceIn(0f, 1f))
            fun y(bps: Long): Float = bottom - (bottom - top) * (bps / peak).coerceIn(0f, 1f)
            fun line(value: (RateSample) -> Long?): Path {
                val path = Path()
                var open = false
                for (sample in trend) {
                    val v = value(sample)
                    if (v == null) {
                        open = false // a missing reading leaves a gap rather than a made-up value
                        continue
                    }
                    if (open) path.lineTo(x(sample), y(v)) else path.moveTo(x(sample), y(v))
                    open = true
                }
                return path
            }
            // Baseline, so an idle link doesn't look like an empty chart.
            drawLine(Tv.Line, Offset(0f, size.height - hairline / 2), Offset(size.width, size.height - hairline / 2), hairline)
            drawPath(
                line { it.txBps },
                UploadColor,
                style = Stroke(
                    width = stroke,
                    cap = StrokeCap.Butt,
                    join = StrokeJoin.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
                ),
            )
            drawPath(line { it.rxBps }, DownloadColor, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

private enum class RetryFeedback { IDLE, CHECKING, NO_CHANGE }

/** Long enough for a connection attempt to an unreachable console to give up (8 s) and be reported. */
private const val RETRY_FEEDBACK_MS = 10_000L

/**
 * Full-size loading / unreachable / no-access / certificate-changed state, with its buttons.
 *
 * @param loading the placeholders shown during the first read: the Network overview's by default.
 */
@Composable
internal fun NetworkUnavailable(
    network: NetworkState,
    focus: ContentFocus,
    about: NetworkAbout,
    onRetry: () -> Unit,
    onReviewCertificate: (ConsoleCertificateChangedException) -> Unit,
    loading: @Composable () -> Unit = { NetworkLoading(about) },
) {
    val first = remember { FocusRequester() }
    // "Try again" / "Check again" must answer the press even when the result is the same as
    // before (the state then doesn't change at all): say "Checking…" until a new state arrives
    // or the check has had time to fail, then say that nothing changed.
    var checking by remember { mutableStateOf(RetryFeedback.IDLE) }
    var presses by remember { mutableStateOf(0) }
    LaunchedEffect(network) { if (checking == RetryFeedback.CHECKING) checking = RetryFeedback.IDLE }
    LaunchedEffect(presses) {
        if (presses > 0) {
            checking = RetryFeedback.CHECKING
            delay(RETRY_FEEDBACK_MS)
            if (checking == RetryFeedback.CHECKING) checking = RetryFeedback.NO_CHANGE
        }
    }
    val retry: () -> Unit = {
        presses++
        onRetry()
    }
    fun detail(normal: String): String = when (checking) {
        RetryFeedback.CHECKING -> "Checking…"
        RetryFeedback.NO_CHANGE -> "Checked just now: no change. $normal".trim()
        RetryFeedback.IDLE -> normal
    }
    when (val status = network.status) {
        is NetworkStatus.NoAccess -> {
            ContentEntry(focus, "network-no-access") { first.requestFocus() }
            NoAccessScreen(about, detail(""), first, retry)
        }
        is NetworkStatus.CertificateChanged -> {
            ContentEntry(focus, "network-certificate") { first.requestFocus() }
            StatePanel(
                title = "Console identity changed",
                glyph = Glyph.SHIELD,
                glyphColor = Tv.AccentText,
                body = SafeErrors.CERT_CHANGED.substringBefore(" Open Settings"),
                detail = detail("Network readings are paused until you review the new certificate."),
            ) {
                TvButton("Review certificate", primary = true, onClick = { onReviewCertificate(status.change) }, focusRequester = first)
                TvButton("Check again", onClick = retry)
            }
        }
        is NetworkStatus.Error -> {
            ContentEntry(focus, "network-error") { first.requestFocus() }
            StatePanel(
                title = "Can't reach ${about.console}",
                body = status.text,
                detail = detail("Trying again automatically."),
            ) {
                TvButton("Try now", onClick = retry, focusRequester = first)
            }
        }
        // Each section draws its own shape while it loads.
        else -> loading()
    }
}

/**
 * "This API key can't see network data": what still works, the three steps that fix it, and the
 * way to stop being asked.
 */
@Composable
private fun NoAccessScreen(about: NetworkAbout, feedback: String, first: FocusRequester, onRetry: () -> Unit) {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Tv.Space5)) {
        Column(
            Modifier.weight(1f).fillMaxHeight().clip(Tv.PanelShape).background(Tv.Panel).padding(horizontal = 28.dp, vertical = Tv.Space6),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                TvGlyph(Glyph.LOCK, Tv.AccentText, 32.dp)
                TvText("This API key can't see network data", Tv.TitleMedium, maxLines = 2)
            }
            TvText(
                "Cameras work as normal. To show network status, devices and clients, give the key read access to UniFi Network:",
                Tv.BodyLong, color = Tv.TextSoft, maxLines = 3,
            )
            NumberedStep(1, "On a computer, open ${about.console} and go to Settings › Control Plane › Integrations.")
            NumberedStep(2, "Edit the key Protect TV uses and allow Network, read-only. No other changes are needed.")
            NumberedStep(3, "Come back here. Protect TV checks again every ${NetworkMonitor.NO_ACCESS_RECHECK_MS / 60_000} minutes, or press Check again.")
            Spacer(Modifier.weight(1f))
            if (feedback.isNotBlank()) TvText(feedback, Tv.Small)
            Row(Modifier.padding(start = Tv.Space1, bottom = Tv.Space1), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TvButton("Check again", onClick = onRetry, compact = true, focusRequester = first)
                TvButton("Hide network sections", onClick = about.onHideNetwork, compact = true)
            }
        }
        Column(Modifier.width(230.dp), verticalArrangement = Arrangement.spacedBy(Tv.FocusRoom)) {
            SideNote("CAMERAS") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    StatusBadge(StatusLevel.OK, 20.dp)
                    TvText("Working", Tv.Number)
                }
                if (about.cameraSummary != null) TvText(about.cameraSummary, Tv.Body, color = Tv.TextSoft, maxLines = 2)
            }
            SideNote("NETWORK") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(Modifier.width(20.dp).height(20.dp).dashedBorder(Tv.TextDim), contentAlignment = Alignment.Center) {
                        TvGlyph(Glyph.DASH, Tv.TextDim, 12.dp)
                    }
                    TvText("No access", Tv.Number)
                }
                TvText("The wall view hides its network rail until access is granted.", Tv.Body, color = Tv.TextSoft, maxLines = 3)
            }
        }
    }
}

@Composable
private fun SideNote(label: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(Tv.PanelShape).background(Tv.Panel).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(Tv.Space2),
    ) {
        TvLabel(label)
        content()
    }
}

/**
 * First connect: the screen's own shape in still placeholders, and a three-step bar that moves
 * in whole steps. No shimmer and no spinner.
 */
@Composable
private fun NetworkLoading(about: NetworkAbout) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Tv.Space3)) {
        Row(
            Modifier.fillMaxWidth().height(48.dp).clip(Tv.PanelShape).background(Tv.Panel).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvText("Loading network data from ${about.console}", Tv.TitleSmall, modifier = Modifier.weight(1f))
            TvText("Step 1 of 3: connecting", Tv.Small, color = Tv.TextSoft)
            Spacer(Modifier.width(Tv.Space3))
            StepBars(1)
        }
        Row(Modifier.fillMaxWidth().height(105.dp), horizontalArrangement = Arrangement.spacedBy(Tv.Space4)) {
            NumberTile("GATEWAY THROUGHPUT NOW", null, Modifier.weight(864f).fillMaxHeight()) {
                Spacer(Modifier.height(3.dp))
                TvText("Trend starts after the first 30 s sample", Tv.Body, color = Tv.TextDim)
                Spacer(Modifier.height(3.dp))
                Placeholder(150.dp, 28.dp)
            }
            NumberTile("CLIENTS", null, Modifier.weight(420f).fillMaxHeight()) {
                Spacer(Modifier.height(3.dp))
                Placeholder(80.dp, 32.dp)
                Spacer(Modifier.height(3.dp))
                Placeholder(120.dp, 14.dp)
            }
            NumberTile("NETWORKS", null, Modifier.weight(396f).fillMaxHeight()) {
                Spacer(Modifier.height(3.dp))
                Placeholder(110.dp, 24.dp)
                Spacer(Modifier.height(3.dp))
                Placeholder(130.dp, 24.dp)
            }
        }
        Column(Modifier.weight(1f).fillMaxWidth().clip(Tv.PanelShape).background(Tv.Panel)) {
            TvTableHeader { TvText("DEVICES · LOADING", Tv.ColumnHead) }
            repeat(6) {
                Row(
                    Modifier.fillMaxWidth().height(38.dp).padding(horizontal = TableCellPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Placeholder(190.dp, 14.dp)
                    Placeholder(75.dp, 14.dp)
                    Placeholder(80.dp, 14.dp)
                    Placeholder(80.dp, 14.dp)
                    Placeholder(70.dp, 14.dp)
                }
                Divider(Modifier.fillMaxWidth(), Tv.PanelRaised)
            }
        }
    }
}
