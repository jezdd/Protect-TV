package io.github.jezdd.protecttv

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Stable
class ClientsUi : ListUi() {
    var sort by mutableStateOf(ClientSort.NAME)
    var group by mutableStateOf(ClientGroup.NONE)
    var filter by mutableStateOf(ClientFilter())
}

// Column shares of the clients table, as in the design: 28 / 16 / 18 / 20 / 18 percent.
private const val NameColumn = 28f
private const val TypeColumn = 16f
private const val IpColumn = 18f
private const val ViaColumn = 20f
private const val ForColumn = 18f

/**
 * The Clients section: every connected client, one table row each, under "Sort", "Group" and
 * "Show" controls, with a position bar at the right and the page position below. States:
 * loading, list, no clients, nothing matches the filter, old data, and the same unreachable /
 * no-access / certificate states as the Network section.
 *
 * Built for a couple of hundred rows: all strings are prepared once per refresh, rows have
 * stable keys, and the remote's rewind / fast-forward keys move a page at a time.
 */
@Composable
fun ClientsScreen(
    network: NetworkState,
    ui: ClientsUi,
    focus: ContentFocus,
    about: NetworkAbout,
    onRetry: () -> Unit,
    onReviewCertificate: (ConsoleCertificateChangedException) -> Unit,
) {
    val snapshot = network.snapshot
    if (snapshot == null || network.status is NetworkStatus.CertificateChanged || network.status is NetworkStatus.NoAccess) {
        NetworkUnavailable(network, focus, about, onRetry, onReviewCertificate, loading = { ClientsLoading(about) })
        return
    }
    val clientsReadAt = snapshot.clientsFetchedAt
    val options = remember(snapshot.clients, snapshot.devices) { clientFilterOptions(snapshot) }
    val deviceNames = remember(snapshot.devices) {
        snapshot.devices.mapNotNull { d -> d.id?.let { it to d.name } }.toMap()
    }
    // A filter on a device that has gone (or has no clients left) falls back to All.
    val filter = ui.filter.takeIf { f -> options.any { it.filter == f } } ?: ClientFilter()
    val sorted = remember(snapshot.clients, deviceNames, ui.sort, filter, clientsReadAt) {
        buildClientRows(snapshot.clients, deviceNames, ui.sort, filter, clientsReadAt ?: snapshot.fetchedAt)
    }
    val entries = remember(sorted, ui.group) { groupClientRows(sorted, ui.group) }
    val sortButton = remember { FocusRequester() }
    val listShown = clientsReadAt != null && sorted.isNotEmpty()
    val stale = network.status as? NetworkStatus.Stale
    val filterLabel = if (filter.kind == ClientFilter.Kind.ALL) "All types" else clientFilterLabel(filter, options)

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Tv.Space3)) {
        Row(Modifier.fillMaxWidth().height(42.dp).padding(start = Tv.Space1), verticalAlignment = Alignment.CenterVertically) {
            // The controls sit in their own group so the list knows when one of them has focus.
            Row(
                Modifier
                    .onFocusChanged { ui.controlsFocused = it.hasFocus }
                    .onPreviewKeyEvent { event ->
                        // Down from the controls returns to the row that had focus last, not
                        // merely the nearest one. (If that row isn't on screen, the ordinary
                        // focus search takes the key.)
                        if (!listShown || event.key != Key.DirectionDown) return@onPreviewKeyEvent false
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        runCatching { ui.entry.requestFocus() }.isSuccess
                    },
                horizontalArrangement = Arrangement.spacedBy(Tv.FocusRoom),
            ) {
                TvCycleButton("Sort", clientSortLabel(ui.sort), onClick = { ui.sort = ui.sort.next() }, focusRequester = sortButton)
                TvCycleButton("Group", ui.group.label, onClick = { ui.group = ui.group.next() })
                TvCycleButton("Show", filterLabel, onClick = { ui.filter = nextClientFilter(filter, options) })
            }
            Spacer(Modifier.width(Tv.Space4))
            TvText(
                clientSplitText(snapshot.clients).replace("  ·  ", " · "),
                Tv.Body,
                color = Tv.TextDim,
                align = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
            if (stale != null) {
                Spacer(Modifier.width(Tv.Space3))
                StatusPill(agePillText(stale.ageSec), PillStyle.AGE)
            }
        }

        when {
            clientsReadAt == null -> {
                ContentEntry(focus, "clients-loading", autoFocus = { false }) { sortButton.requestFocus() }
                if (network.status is NetworkStatus.Loading) {
                    StatePanel(title = "Reading clients from ${about.console}", body = "Devices are loaded; the client list is next.", progressStep = 2, modifier = Modifier.weight(1f))
                } else {
                    // The read is over and the devices arrived, but the client list didn't.
                    StatePanel(
                        title = "Client list not available",
                        body = "${about.console.replaceFirstChar { it.uppercase() }} answered for its devices but not for its clients. Protect TV asks again with every refresh.",
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            snapshot.clients.isEmpty() -> {
                ContentEntry(focus, "clients-none", autoFocus = { false }) { sortButton.requestFocus() }
                StatePanel(title = "No clients connected", body = "Nothing is connected to this network right now.", modifier = Modifier.weight(1f))
            }
            sorted.isEmpty() -> {
                ContentEntry(focus, "clients-no-match", autoFocus = { !ui.controlsFocused }) { sortButton.requestFocus() }
                StatePanel(
                    title = if (filter.kind == ClientFilter.Kind.DEVICE) "No clients on $filterLabel right now" else "No ${filterLabel.lowercase()} clients right now",
                    body = "Press OK on Show to see other clients.",
                    modifier = Modifier.weight(1f),
                )
            }
            else -> ClientTable(sorted, entries, ui, focus, sortButton, dimmed = stale != null, modifier = Modifier.weight(1f))
        }
    }
}

/** The table, its position bar and the line below it saying which page of rows is on screen. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClientTable(
    rows: List<ClientRow>,
    entries: List<ClientListItem>,
    ui: ClientsUi,
    focus: ContentFocus,
    sortButton: FocusRequester,
    dimmed: Boolean,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    // Rows in the order they are drawn (grouping reorders them), and where each sits in the list.
    val ordered = remember(entries) { entries.filterIsInstance<ClientListItem.Client>() }
    val itemIndexOfRow = remember(entries) {
        IntArray(ordered.size).also { positions -> entries.forEachIndexed { i, item -> if (item is ClientListItem.Client) positions[item.rowIndex] = i } }
    }
    val keySet = remember(rows) { rows.mapTo(HashSet(rows.size * 2)) { it.key } }
    val entryKey = remember(ordered) {
        derivedStateOf { ui.lastKey?.takeIf { it in keySet } ?: ordered.getOrNull(clampIndex(ui.lastIndex, ordered.size))?.key }
    }
    // Down from the tab bar lands on Sort, which is directly below it, so the controls are one
    // press away however far down the list the user was; Down again returns to their row.
    // Coming back to this screen without the tab bar (after a certificate review, say) goes
    // straight to the row.
    ContentEntry(focus, "clients-list", autoFocus = { !ui.controlsFocused }) {
        if (focus.tabsFocused) sortButton.requestFocus() else ui.entry.requestFocus()
    }
    // If the focused client left the network, move focus to the nearest row that still exists
    // (the one now at its position), scrolling it into view first: a row that isn't composed
    // can't take focus, and focus would silently vanish.
    LaunchedEffect(ordered) {
        val last = ui.lastKey
        if (last != null && last !in keySet) {
            refocusNearestRow(ui, ordered.map { it.key }, takeFocus = !focus.tabsFocused && !ui.controlsFocused) { itemIndexOfRow[it] }
        } else if (last != null) {
            // Sorting or grouping moved the row: remember where it is now.
            ui.lastIndex = ordered.indexOfFirst { it.key == last }.coerceAtLeast(0)
        }
    }

    /** Client rows fully on screen, at least one. */
    fun visibleRows(): Int = ui.listState.layoutInfo.visibleItemsInfo.count { it.contentType == "client" }.coerceAtLeast(1)

    /** Moves focus [pages] screens up or down: jump the list first, then focus the row it landed on. */
    fun jump(pages: Int) {
        val current = ordered.indexOfFirst { it.key == entryKey.value }.coerceAtLeast(0)
        val pageSize = (visibleRows() - 1).coerceAtLeast(1)
        val target = (current + pages * pageSize).coerceIn(0, ordered.lastIndex)
        if (target == current) return
        ui.lastKey = ordered[target].key
        ui.lastIndex = target
        scope.launch {
            ui.listState.scrollToItem(itemIndexOfRow[target])
            withFrameNanos { } // let the row be composed before asking it to take focus
            runCatching { ui.entry.requestFocus() }
        }
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Tv.Space3)) {
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Tv.Space4)) {
            Column(Modifier.weight(1f).fillMaxHeight().alpha(if (dimmed) 0.72f else 1f).clip(Tv.PanelShape).background(Tv.Panel)) {
                TvTableHeader {
                    TvText("NAME", Tv.ColumnHead, Modifier.weight(NameColumn))
                    TvText("TYPE", Tv.ColumnHead, Modifier.weight(TypeColumn))
                    TvText("IP ADDRESS", Tv.ColumnHead, Modifier.weight(IpColumn))
                    TvText("CONNECTED VIA", Tv.ColumnHead, Modifier.weight(ViaColumn))
                    TvText("CONNECTED FOR", Tv.ColumnHead, Modifier.weight(ForColumn))
                }
                // The list scrolls only when it must, keeping the focused row two rows from the edge.
                CompositionLocalProvider(LocalBringIntoViewSpec provides rememberNearestEdgeBringIntoView(TableScrollRoom)) {
                LazyColumn(
                    state = ui.listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .onPreviewKeyEvent { event ->
                            if (event.key == Key.DirectionLeft) {
                                // Rows have nothing to their left: Left is the quick way to Sort, Group and Show.
                                if (event.type == KeyEventType.KeyDown) runCatching { sortButton.requestFocus() }
                                return@onPreviewKeyEvent true
                            }
                            val pages = when (event.key) {
                                Key.MediaFastForward, Key.PageDown, Key.ChannelDown -> 1
                                Key.MediaRewind, Key.PageUp, Key.ChannelUp -> -1
                                else -> return@onPreviewKeyEvent false
                            }
                            if (event.type == KeyEventType.KeyDown) jump(pages)
                            true
                        },
                ) {
                    // One list item per entry, in order, so an entry's position in [entries] is
                    // its position in the list. A group's heading stays under the column header
                    // while its rows scroll, so it is always clear whose clients are on screen.
                    entries.forEach { item ->
                        when (item) {
                            is ClientListItem.Heading -> stickyHeader(key = item.key, contentType = "heading") { GroupHeading(item) }
                            is ClientListItem.Client -> item(key = item.key, contentType = "client") {
                                val row = item.row
                                val isEntry by remember(row.key, entryKey) { derivedStateOf { entryKey.value == row.key } }
                                TvTableRow(
                                    isEntry = isEntry,
                                    entry = ui.entry,
                                    onFocused = {
                                        ui.lastKey = row.key
                                        ui.lastIndex = item.rowIndex
                                    },
                                ) {
                                    ClientCells(row)
                                }
                            }
                        }
                    }
                }
                }
            }
            PositionBar(ui, Modifier.width(8.dp).fillMaxHeight())
        }
        Row(Modifier.fillMaxWidth().height(22.dp), verticalAlignment = Alignment.CenterVertically) {
            val position by remember(entries, ordered) {
                derivedStateOf {
                    val info = ui.listState.layoutInfo
                    val all = info.visibleItemsInfo
                    // A pinned group heading covers the top of the list.
                    val covered = all.firstOrNull { it.contentType == "heading" && it.offset <= 0 }?.size ?: 0
                    // Only rows that are wholly on screen are named: a row cut off at the bottom isn't.
                    val whole = all.filter { it.contentType == "client" && it.offset >= covered && it.offset + it.size <= info.viewportEndOffset }
                    val first = whole.firstOrNull()?.let { (entries.getOrNull(it.index) as? ClientListItem.Client)?.rowIndex } ?: 0
                    // The page size comes from the table's height, not from what happens to be
                    // on screen, so the number of pages doesn't change while scrolling.
                    val rowHeight = all.firstOrNull { it.contentType == "client" }?.size ?: 0
                    val pageSize = if (rowHeight > 0) (info.viewportEndOffset - info.viewportStartOffset) / rowHeight else whole.size
                    clientPageText(first, whole.size, ordered.size, pageSize)
                }
            }
            TvText(position.substringBefore(" · "), Tv.SmallStrong)
            TvText(position.substringAfter(" · ", "").let { if (it.isEmpty()) "" else " · $it" }, Tv.Small)
            TvText(
                "Up / Down: row · Rewind / Fast-forward: page · Left: Sort, Group, Show",
                Tv.Small,
                align = TextAlign.End,
                modifier = Modifier.weight(1f).padding(start = Tv.Space4),
            )
        }
    }
}

/**
 * First connect, in the Clients section's own shape: where the controls will be, the table's
 * heading and still placeholder rows, with the same three-step bar as the Network section.
 */
@Composable
private fun ClientsLoading(about: NetworkAbout) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Tv.Space3)) {
        Row(Modifier.fillMaxWidth().height(42.dp).padding(start = Tv.Space1), verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy(Tv.FocusRoom)) {
                Placeholder(150.dp, 36.dp)
                Placeholder(160.dp, 36.dp)
                Placeholder(140.dp, 36.dp)
            }
            Spacer(Modifier.weight(1f))
            TvText("Step 1 of 3: connecting", Tv.Small, color = Tv.TextSoft)
            Spacer(Modifier.width(Tv.Space3))
            StepBars(1)
        }
        Column(Modifier.weight(1f).fillMaxWidth().clip(Tv.PanelShape).background(Tv.Panel)) {
            TvTableHeader {
                TvText("NAME", Tv.ColumnHead, Modifier.weight(NameColumn))
                TvText("TYPE", Tv.ColumnHead, Modifier.weight(TypeColumn))
                TvText("IP ADDRESS", Tv.ColumnHead, Modifier.weight(IpColumn))
                TvText("CONNECTED VIA", Tv.ColumnHead, Modifier.weight(ViaColumn))
                TvText("CONNECTED FOR", Tv.ColumnHead, Modifier.weight(ForColumn))
            }
            repeat(11) {
                Row(Modifier.fillMaxWidth().height(30.dp).padding(horizontal = TableCellPadding), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(NameColumn)) { Placeholder(150.dp, 12.dp) }
                    Box(Modifier.weight(TypeColumn)) { Placeholder(70.dp, 12.dp) }
                    Box(Modifier.weight(IpColumn)) { Placeholder(90.dp, 12.dp) }
                    Box(Modifier.weight(ViaColumn)) { Placeholder(100.dp, 12.dp) }
                    Box(Modifier.weight(ForColumn)) { Placeholder(70.dp, 12.dp) }
                }
                Divider(Modifier.fillMaxWidth(), Tv.PanelRaised)
            }
        }
        Row(Modifier.fillMaxWidth().height(22.dp), verticalAlignment = Alignment.CenterVertically) {
            TvText("Loading clients from ${about.console}", Tv.Small)
        }
    }
}

/** The name of a group ("Hall AP") and how many clients are in it. */
@Composable
private fun GroupHeading(heading: ClientListItem.Heading) {
    Row(
        Modifier.fillMaxWidth().height(32.dp).background(Tv.Bg).padding(horizontal = TableCellPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tv.Space3),
    ) {
        TvText(heading.title, Tv.Heading, modifier = Modifier.weight(1f, fill = false).alignByBaseline())
        TvText(if (heading.count == 1) "1 client" else "${heading.count} clients", Tv.Small, modifier = Modifier.alignByBaseline())
    }
}

/** The five cells of a client's row, in the header's column shares so they always line up. */
@Composable
private fun RowScope.ClientCells(row: ClientRow) {
    TvText(row.name, Tv.Row, Modifier.weight(NameColumn).padding(end = Tv.Space3))
    Row(Modifier.weight(TypeColumn).padding(end = Tv.Space3), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        // The word says which it is; the shape and colour only help the eye down the column.
        when (row.type) {
            ClientType.WIRELESS -> TvGlyph(Glyph.WIFI, Tv.AccentText, 13.dp)
            ClientType.WIRED -> TvGlyph(Glyph.WIRED, Tv.TextDim, 13.dp)
            else -> TvGlyph(Glyph.DASH, Tv.TextDim, 13.dp)
        }
        TvText(clientTypeLabel(row.type), Tv.Body)
    }
    TvText(row.ip, Tv.Body, Modifier.weight(IpColumn).padding(end = Tv.Space3))
    TvText(row.parent, Tv.Body, Modifier.weight(ViaColumn).padding(end = Tv.Space3))
    TvText(row.duration, Tv.Body, Modifier.weight(ForColumn))
}

/** Where the rows on screen sit in the whole list. Shows position only; it can't be dragged. */
@Composable
private fun PositionBar(ui: ClientsUi, modifier: Modifier = Modifier) {
    val span by remember(ui) {
        derivedStateOf {
            val info = ui.listState.layoutInfo
            val total = info.totalItemsCount
            val visible = info.visibleItemsInfo
            if (total <= 0 || visible.isEmpty()) 0f to 1f
            else (visible.first().index.toFloat() / total) to ((visible.last().index + 1).toFloat() / total)
        }
    }
    Box(modifier.clip(Tv.RoundShape).background(Tv.PanelRaised)) {
        Canvas(Modifier.fillMaxSize()) {
            val top = size.height * span.first
            val height = (size.height * (span.second - span.first)).coerceAtLeast(size.width * 2).coerceAtMost(size.height)
            drawRoundRect(
                Tv.TextDim,
                topLeft = Offset(0f, top.coerceAtMost(size.height - height)),
                size = Size(size.width, height),
                cornerRadius = CornerRadius(size.width / 2, size.width / 2),
            )
        }
    }
}
