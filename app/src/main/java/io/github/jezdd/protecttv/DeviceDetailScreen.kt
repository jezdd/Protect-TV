package io.github.jezdd.protecttv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Everything known about one device: a summary panel with CPU, memory and load beside it, the
 * port map for devices with ports, and a card per radio for access points.
 *
 * Remote: focus moves from port to port (the line under the map says what the focused port is
 * doing) and to "Show the clients"; Down past the last of them scrolls a page that is taller
 * than the screen, Up from the top row reaches the tabs, Back returns to the device list. A
 * device with nothing to move between gets one focusable panel instead, as before.
 *
 * @param stale set while the console can't be reached: the readings are then the last ones it
 *   gave, so each number tile carries their age and the port map and radio cards are dimmed.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DeviceDetailScreen(
    device: DeviceStatus,
    snapshot: NetworkSnapshot,
    issues: List<HealthIssue>,
    stale: NetworkStatus.Stale?,
    focus: ContentFocus,
    onOpenClients: (deviceId: String?) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val entry = remember { FocusRequester() }
    ContentEntry(focus, "device-detail") { entry.requestFocus() }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val stepPx = with(LocalDensity.current) { 120.dp.toPx() }

    val d = device.device
    val stats = device.stats
    val isGateway = device.id != null && device.id == snapshot.gatewayId
    val parentName = device.uplinkDeviceId?.let { id -> snapshot.devices.firstOrNull { it.id == id }?.name }
    val clientCount = snapshot.clientCount(device.id)
    val ownIssues = remember(issues, device.id) { issues.filter { device.id != null && it.deviceId == device.id } }
    val ports = device.ports
    val radios = device.radios
    val clientsButton = clientCount > 0 && device.id != null
    // Something must hold focus; with no ports and no button it is the summary panel.
    val onlyPanel = ports.isEmpty() && !clientsButton
    // An access point without clients has no button either, and its ports sit below the radio
    // cards, beyond the first screen: it opens on the summary panel too, so the page starts at
    // its top, and Down moves on to the ports.
    val panelFocusable = onlyPanel || (radios.isNotEmpty() && !clientsButton)
    val oldDataAlpha = if (stale != null) 0.72f else 1f
    var focusedPort by remember(device.id) { mutableStateOf<Int?>(null) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(24.dp), verticalAlignment = Alignment.CenterVertically) {
            TvText("Network › ", Tv.Body, color = Tv.TextDim)
            TvText(device.name, Tv.Body.copy(fontWeight = Tv.Row.fontWeight), color = Tv.Text, modifier = Modifier.weight(1f))
            KeyCap("Back")
            Spacer(Modifier.width(Tv.Space2))
            TvText("to Network", Tv.Small, color = Tv.TextSoft)
        }
        Spacer(Modifier.height(2.dp))
        // Focusing something lower down scrolls only as far as needed to show it: the television
        // default would pull it up to a fixed line and push the summary off the top.
        CompositionLocalProvider(LocalBringIntoViewSpec provides rememberNearestEdgeBringIntoView(Tv.Space2)) {
        Column(
            modifier = Modifier
                .weight(1f)
                // Room for focus rings at the sides; top and bottom get it from the padding below.
                .bleed(Tv.FocusRoom, 0.dp)
                // Back at the tabs, the page returns to its top, so it is never left half scrolled.
                .onFocusChanged { if (!it.hasFocus && scroll.value > 0) scope.launch { scroll.scrollTo(0) } }
                .onKeyEvent { event ->
                    when (event.key) {
                        Key.DirectionDown -> {
                            // Nothing further down to focus: scroll what is left of the page into view.
                            // At the very bottom the key is swallowed, so focus stays put.
                            if (event.type == KeyEventType.KeyDown && !focusManager.moveFocus(FocusDirection.Down) && scroll.canScrollForward) {
                                scope.launch { scroll.scrollBy(stepPx) }
                            }
                            true
                        }
                        Key.DirectionUp -> if (onlyPanel && scroll.canScrollBackward) {
                            if (event.type == KeyEventType.KeyDown) scope.launch { scroll.scrollBy(-stepPx) }
                            true
                        } else {
                            false // the next port up, or the tab bar
                        }
                        else -> false
                    }
                }
                .verticalScroll(scroll)
                .padding(horizontal = Tv.FocusRoom, vertical = Tv.Space2),
            verticalArrangement = Arrangement.spacedBy(Tv.Space3),
        ) {
            // ---- summary, CPU, memory, load ----
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Tv.Space4)) {
                SummaryPanel(
                    device = device,
                    isGateway = isGateway,
                    parentName = parentName,
                    focusRequester = entry.takeIf { panelFocusable },
                    modifier = Modifier.weight(900f).fillMaxHeight().heightIn(min = 148.dp),
                )
                PercentTile("CPU", stats?.cpuPct, stale, Modifier.weight(250f).fillMaxHeight())
                PercentTile("MEMORY", stats?.memPct, stale, Modifier.weight(250f).fillMaxHeight())
                LoadTile(stats, stale, Modifier.weight(256f).fillMaxHeight())
            }

            // What the pills above don't already say (state, update and support each have one).
            val notes = ownIssues.filter {
                it.kind != IssueKind.DEVICE_NOT_ONLINE && it.kind != IssueKind.FIRMWARE_UPDATE && it.kind != IssueKind.UNSUPPORTED
            }
            if (notes.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tv.Space2)) {
                    TvGlyph(Glyph.TRIANGLE, Tv.Warning, 12.dp)
                    // On the device's own page its name needn't be repeated in every sentence.
                    TvText(
                        notes.joinToString(" · ") { it.message.removePrefix("${device.name} ").replaceFirstChar { c -> c.uppercase() } },
                        Tv.Small,
                        color = Tv.Warning,
                        maxLines = 2,
                    )
                }
            }

            // ---- radios ----
            if (radios.isNotEmpty()) {
                // Three cards to a line, as wide as in the design; a device with more radios gets another line.
                radios.chunked(3).forEach { line ->
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).alpha(oldDataAlpha), horizontalArrangement = Arrangement.spacedBy(Tv.Space4)) {
                        line.forEach { radio ->
                            val retries = stats?.radios?.firstOrNull { it.frequencyGHz != null && it.frequencyGHz == radio.frequencyGHz }?.txRetriesPct
                            RadioCard(radio, retries, Modifier.weight(1f).fillMaxHeight())
                        }
                        repeat(3 - line.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }

            // An access point's page is its radios, then "Show the clients" (where focus lands),
            // with its port or two below; every other device leads with its port map.
            val buttonIsEntry = clientsButton && (radios.isNotEmpty() || ports.isEmpty())
            val portsPanel: @Composable () -> Unit = {
                Column(
                    Modifier.fillMaxWidth().clip(Tv.PanelShape).background(Tv.Panel).padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        TvLabel(portSummary(ports), Modifier.weight(1f))
                        PortLegend()
                    }
                    PortMap(
                        layout = remember(ports) { portMapLayout(ports) },
                        // Old data is dimmed; the focus ring on a port stays at full strength.
                        contentAlpha = oldDataAlpha,
                        entry = entry.takeIf { !buttonIsEntry && !panelFocusable },
                        onFocused = { port, firstRow ->
                            focusedPort = port.idx
                            // The top row of ports brings the panels above it back with it.
                            if (firstRow && radios.isEmpty() && scroll.value > 0) scope.launch { scroll.scrollTo(0) }
                        },
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        val port = ports.firstOrNull { it.idx == focusedPort }
                        TvLabel("FOCUSED")
                        TvText(
                            port?.let { portDescription(it) } ?: "Move to a port to see its speed and power",
                            Tv.BodyStrong,
                            color = if (port != null) Tv.Text else Tv.TextDim,
                        )
                    }
                }
            }
            val clientsRow: @Composable () -> Unit = {
                Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).padding(start = Tv.Space1, end = Tv.Space4)) {
                        if (clientsButton) {
                            TvButton(
                                if (clientCount == 1) "Show the 1 client on ${device.name}" else "Show the $clientCount clients on ${device.name}",
                                onClick = { onOpenClients(device.id) },
                                focusRequester = entry.takeIf { buttonIsEntry },
                            )
                        }
                    }
                    if (radios.isNotEmpty()) TvText(retryLegend(), Tv.Caption)
                }
            }
            if (radios.isNotEmpty()) {
                clientsRow()
                if (ports.isNotEmpty()) portsPanel()
            } else {
                if (ports.isNotEmpty()) portsPanel()
                if (clientsButton) clientsRow()
            }

            if (ports.isEmpty() && radios.isEmpty() && device.detail == null) {
                TvText("Ports and radios haven't been read yet.", Tv.Small)
            }
        }
        }
    }
}

/** Name, model and role, the status pills, and the four facts: firmware, uptime, uplink and parent. */
@Composable
private fun SummaryPanel(device: DeviceStatus, isGateway: Boolean, parentName: String?, focusRequester: FocusRequester?, modifier: Modifier) {
    val d = device.device
    val stats = device.stats
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Column(
        modifier
            .then(
                if (focusRequester != null) {
                    Modifier.focusRequester(focusRequester).tvFocus(focused, FocusScale.NONE).focusable(interactionSource = interaction)
                } else {
                    Modifier
                }
            )
            .clip(Tv.PanelShape)
            .background(if (focused) Tv.FocusFill else Tv.Panel)
            .padding(horizontal = 14.dp, vertical = Tv.FocusRoom),
        verticalArrangement = Arrangement.spacedBy(Tv.Space2),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Tv.Space3)) {
            Column(Modifier.weight(1f)) {
                TvText(device.name, Tv.Title)
                TvText(deviceModelLine(device, isGateway, withRole = true).ifEmpty { "Model not reported" }, Tv.Body, color = Tv.TextDim)
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                // The full wording: there is room for it here.
                val (word, style) = devicePill(d.state, long = true)
                StatusPill(word, style)
                if (d.firmwareUpdatable == true) StatusPill("UPDATE AVAILABLE", PillStyle.UPDATE)
                if (d.supported == false) StatusPill("UNSUPPORTED", PillStyle.WARNING)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Tv.Space4)) {
            Fact("Firmware", d.firmwareVersion, Modifier.weight(1f))
            Fact("Uptime", stats?.uptimeSec?.let { formatUptime(it) }, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Tv.Space4)) {
            val down = stats?.uplinkRxBps
            val up = stats?.uplinkTxBps
            Fact(
                "Uplink down / up",
                if (down == null && up == null) null else "${down?.let { formatRate(it) } ?: "–"} / ${up?.let { formatRate(it) } ?: "–"}",
                Modifier.weight(1f),
            )
            Fact("Connected to", parentName, Modifier.weight(1f))
        }
    }
}

/** A dim key over its value; a dash when the console didn't say. */
@Composable
private fun Fact(key: String, value: String?, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(1.dp)) {
        TvText(key, Tv.Caption)
        TvText(value ?: "—", Tv.Row, color = if (value != null) Tv.Text else Tv.TextMuted)
    }
}

/** A reading as a key number. While the data is old, its age takes the place of the line below. */
@Composable
private fun PercentTile(label: String, pct: Double?, stale: NetworkStatus.Stale?, modifier: Modifier) {
    Column(
        modifier.clip(Tv.PanelShape).background(Tv.Panel).padding(horizontal = 13.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(Tv.Space1),
    ) {
        TvLabel(label)
        TvText(if (pct != null) percentText(pct) else "—", Tv.HeroLarge, color = if (pct != null) Tv.Text else Tv.TextMuted)
        when {
            pct == null -> TvText("Not reported", Tv.Small)
            // The tile is too narrow for the tag beside its label, as the wider tiles have it.
            stale != null -> StatusPill(agePillText(stale.ageSec), PillStyle.AGE)
            else -> TvText("of 100%", Tv.Small)
        }
    }
}

@Composable
private fun LoadTile(stats: NetDeviceStats?, stale: NetworkStatus.Stale?, modifier: Modifier) {
    Column(
        modifier.clip(Tv.PanelShape).background(Tv.Panel).padding(horizontal = 13.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        TvLabel("LOAD AVG")
        listOf("1 min" to stats?.loadAverage1Min, "5 min" to stats?.loadAverage5Min, "15 min" to stats?.loadAverage15Min).forEach { (key, value) ->
            Row {
                TvText(key, Tv.Caption, modifier = Modifier.weight(1f).alignByBaseline())
                TvText(
                    value?.let { String.format(Locale.US, "%.2f", it) } ?: "—",
                    Tv.Number,
                    color = if (value != null) Tv.Text else Tv.TextMuted,
                    modifier = Modifier.alignByBaseline(),
                )
            }
        }
        if (stale != null && loadAverageText(stats) != null) {
            StatusPill(agePillText(stale.ageSec), PillStyle.AGE, Modifier.padding(top = 2.dp))
        }
    }
}

/** What the port blocks mean: filled with a green bar is up, a dashed outline is down, the bolt is PoE. */
@Composable
private fun PortLegend() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(
            Modifier.size(width = 18.dp, height = 13.dp).clip(Tv.InnerShape).background(Tv.PanelRaised)
                .drawBehind { drawRect(Tv.Online, size = Size(size.width, 3.dp.toPx())) }
        )
        TvText("Up", Tv.Caption, color = Tv.TextSoft)
        Spacer(Modifier.width(Tv.Space3))
        Box(Modifier.size(width = 18.dp, height = 13.dp).dashedBorder(Tv.LineStrong, radius = 3.dp))
        TvText("Down", Tv.Caption, color = Tv.TextSoft)
        Spacer(Modifier.width(Tv.Space3))
        TvGlyph(Glyph.BOLT, Tv.Warning, 11.dp)
        TvText("PoE on", Tv.Caption, color = Tv.TextSoft)
    }
}

/**
 * The ports as they sit on the device (see [portMapLayout]): copper in one row or in odd-over-even
 * pairs, in banks of 24, with the SFP group beside or below. Blocks shrink to fit the panel.
 */
@Composable
private fun PortMap(layout: PortMapLayout, contentAlpha: Float, entry: FocusRequester?, onFocused: (NetPort, firstRow: Boolean) -> Unit) {
    val gap = if (layout.compact) Tv.Space2 else Tv.Space3
    val groupGap = 14.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = layout.columns
        val gaps = if (layout.fiberBeside) gap * (columns - 2).coerceAtLeast(0) + groupGap else gap * (columns - 1)
        val blockWidth: Dp = minOf(layout.blockWidthDp.dp, (maxWidth - gaps) / columns)
        val blockHeight = layout.blockHeightDp.dp
        val first = layout.banks.firstOrNull()?.rows?.firstOrNull()?.firstOrNull() ?: layout.fiber.firstOrNull()

        @Composable
        fun block(port: NetPort, firstRow: Boolean) {
            PortBlock(
                port = port,
                compact = layout.compact,
                contentAlpha = contentAlpha,
                modifier = (if (port === first && entry != null) Modifier.focusRequester(entry) else Modifier).size(blockWidth, blockHeight),
                onFocused = { onFocused(port, firstRow) },
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            Row(horizontalArrangement = Arrangement.spacedBy(groupGap)) {
                if (layout.banks.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                        layout.banks.forEachIndexed { b, bank ->
                            // A little more air between banks than between a bank's own two rows.
                            if (b > 0) Spacer(Modifier.height(Tv.Space1))
                            bank.rows.forEachIndexed { r, row ->
                                Row(horizontalArrangement = Arrangement.spacedBy(gap)) { row.forEach { block(it, firstRow = b == 0 && r == 0) } }
                            }
                        }
                    }
                }
                if (layout.fiberBeside) {
                    val rows = layout.bankRows
                    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                        repeat(rows) { r ->
                            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                                layout.fiber.filterIndexed { i, _ -> i % rows == r }.forEach { block(it, firstRow = r == 0) }
                            }
                        }
                    }
                }
            }
            if (!layout.fiberBeside && layout.fiber.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) { layout.fiber.forEach { block(it, firstRow = layout.banks.isEmpty()) } }
            }
        }
    }
}

/**
 * One port. Up: a filled block with a green bar across the top and the word UP. Down: a dashed
 * outline and the word DOWN. Not reported: a dark block that says so. Never colour alone.
 */
@Composable
private fun PortBlock(port: NetPort, compact: Boolean, contentAlpha: Float, modifier: Modifier, onFocused: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val up = port.state == LinkState.UP
    val down = port.state == LinkState.DOWN
    val number = port.idx?.toString() ?: "?"
    val numberStyle = if (compact) Tv.RowStrong else Tv.Number
    Column(
        modifier
            .onFocusChanged { if (it.isFocused) onFocused() }
            .tvFocus(focused, FocusScale.TILE, radius = Tv.RadiusInner)
            .alpha(contentAlpha)
            .then(
                when {
                    up -> Modifier.clip(Tv.InnerShape).background(Tv.PanelRaised).drawBehind { drawRect(Tv.Online, size = Size(size.width, 4.dp.toPx())) }
                    down -> Modifier.dashedBorder(Tv.LineStrong)
                    else -> Modifier.clip(Tv.InnerShape).background(Tv.PortUnknown).border(Tv.Stroke, Tv.FocusFill, Tv.InnerShape)
                }
            )
            .focusable(interactionSource = interaction)
            .padding(start = Tv.Space2, end = Tv.Space2, top = if (up) 7.dp else 5.dp, bottom = 5.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        when {
            up -> {
                Row(Modifier.fillMaxWidth()) {
                    TvText(number, numberStyle, modifier = Modifier.weight(1f).alignByBaseline())
                    TvText("UP", Tv.Pill.copy(letterSpacing = Tv.Caption.letterSpacing), color = Tv.Online, modifier = Modifier.alignByBaseline())
                }
                val slow = isSlowPort(port)
                val poe = port.poe?.state
                if (compact) {
                    val speed = portSpeedShort(port)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        TvText(speed, Tv.CaptionStrong, color = if (slow) Tv.Warning else Tv.TextBody)
                        if (poe == PoeState.UP || poe == PoeState.LIMITED) {
                            // No room for the word at this width: the bolt stands for PoE (the key above
                            // the map says so), red with "!" when power is limited.
                            TvGlyph(Glyph.BOLT, if (poe == PoeState.LIMITED) Tv.Error else Tv.Warning, 11.dp)
                            if (poe == PoeState.LIMITED) TvText("!", Tv.CaptionStrong, color = Tv.Error)
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        TvText(portSpeedLong(port), Tv.SmallStrong, color = if (slow) Tv.Warning else Tv.TextBody)
                        when (poe) {
                            PoeState.UP, PoeState.LIMITED -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                val color = if (poe == PoeState.LIMITED) Tv.Error else Tv.Warning
                                TvGlyph(Glyph.BOLT, color, 11.dp)
                                TvText(if (poe == PoeState.LIMITED) "Limited" else "PoE", Tv.CaptionStrong, color = color)
                            }
                            else -> TvText("No PoE", Tv.Caption, color = Tv.TextMuted)
                        }
                    }
                }
            }
            down && compact -> {
                TvText(number, numberStyle, color = Tv.TextDim)
                TvText("DOWN", Tv.Pill.copy(letterSpacing = Tv.Caption.letterSpacing), color = Tv.TextDim)
            }
            down -> {
                Row(Modifier.fillMaxWidth()) {
                    TvText(number, numberStyle, color = Tv.TextDim, modifier = Modifier.weight(1f).alignByBaseline())
                    TvText("DOWN", Tv.Pill.copy(letterSpacing = Tv.Caption.letterSpacing), color = Tv.TextDim, modifier = Modifier.alignByBaseline())
                }
                TvText("—", Tv.SmallStrong, color = Tv.TextMuted)
            }
            else -> {
                TvText(number, numberStyle, color = Tv.TextMuted)
                TvText(if (compact) "No data" else "Not reported", Tv.CaptionStrong, color = Tv.TextMuted)
            }
        }
    }
}

/** One radio band: channel and width as key numbers, then transmit retries with a word, a shape and a bar. */
@Composable
private fun RadioCard(radio: NetRadio, retriesPct: Double?, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(Tv.PanelShape).background(Tv.Panel).padding(horizontal = 14.dp, vertical = Tv.FocusRoom),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvText(radio.frequencyGHz?.let { formatBand(it) } ?: "Radio", Tv.Title, modifier = Modifier.weight(1f))
            // "WI-FI 7" when the console says which standard the radio speaks.
            TvLabel(wifiStandardLabel(radio.wlanStandard)?.substringBefore(" (")?.uppercase(Locale.US) ?: "RADIO")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column {
                TvText("Channel", Tv.Caption)
                TvText(radio.channel?.toString() ?: "Auto", Tv.Hero)
            }
            Column {
                TvText("Width", Tv.Caption)
                Row {
                    TvText(radio.channelWidthMHz?.toString() ?: "—", Tv.Hero, modifier = Modifier.alignByBaseline())
                    if (radio.channelWidthMHz != null) TvText(" MHz", Tv.BodyStrong, modifier = Modifier.alignByBaseline())
                }
            }
        }
        Divider(Modifier.fillMaxWidth())
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            TvText("Transmit retries", Tv.Caption)
            if (retriesPct == null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TvText("—", Tv.HeroSmall, color = Tv.TextMuted, modifier = Modifier.weight(1f))
                    StatusPill("NOT REPORTED", PillStyle.UNKNOWN, large = true)
                }
                Meter(0f, Tv.Line, Modifier.fillMaxWidth(), height = 7.dp)
            } else {
                val quality = retryQuality(retriesPct)
                val (word, style) = retryPill(quality)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TvText(String.format(Locale.US, "%.1f%%", retriesPct), Tv.HeroSmall, modifier = Modifier.weight(1f))
                    StatusPill(word, style, large = true)
                }
                val color = when (quality) {
                    RetryQuality.GOOD -> Tv.Online
                    RetryQuality.FAIR -> Tv.Warning
                    RetryQuality.POOR -> Tv.Error
                }
                Meter(retryBarFraction(retriesPct), color, Modifier.fillMaxWidth(), height = 7.dp)
            }
        }
    }
}
