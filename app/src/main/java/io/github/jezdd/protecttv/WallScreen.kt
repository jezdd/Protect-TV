package io.github.jezdd.protecttv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

/**
 * The Wall: cameras on a little over half of the screen, a network rail on the rest. Meant to be
 * read from across the room with no interaction; the only focusable things are the camera tiles
 * (OK opens a camera full screen, exactly as in the Cameras section).
 *
 * Without access to the UniFi Network application the rail is left out and the cameras take the
 * whole width; the Network tab explains why.
 */
@Composable
fun WallScreen(
    consoleName: String?,
    cameraState: CameraListState,
    settings: AppSettings,
    network: NetworkState,
    ui: CameraGridUi,
    focus: ContentFocus,
    onOpenCamera: (Int) -> Unit,
    onRetryCameras: () -> Unit,
    onOpenSettings: () -> Unit,
    onReviewCertificate: (ConsoleCertificateChangedException) -> Unit,
) {
    val railShown = network.status !is NetworkStatus.NoAccess
    Row(Modifier.fillMaxSize()) {
        CameraArea(
            consoleName = consoleName,
            state = cameraState,
            settings = settings,
            ui = ui,
            focus = focus,
            onOpenCamera = onOpenCamera,
            onRetry = onRetryCameras,
            onOpenSettings = onOpenSettings,
            onReviewCertificate = onReviewCertificate,
            modifier = Modifier.weight(998f).fillMaxHeight(),
            spacing = Tv.Space3,
            emptySlots = railShown,
            wallTiles = railShown,
        )
        if (railShown) {
            Spacer(Modifier.width(15.dp))
            NetworkRail(network, consoleName, Modifier.weight(700f).fillMaxHeight())
        }
    }
}

/**
 * The whole answer in the layer that reads from across the room: a status mark and sentence, the
 * gateway's throughput now and over 30 minutes, the client count, and what needs attention.
 * States: loading, live, old data (marked with its time), unreachable and certificate changed.
 */
@Composable
private fun NetworkRail(network: NetworkState, consoleName: String?, modifier: Modifier = Modifier) {
    val console = consoleName ?: "the console"
    // What needs attention, one row per device. Things that are only good to know (a firmware
    // update, say) stay on the Network tab: the Wall then still says "Nothing needs attention".
    val attention = remember(network.issues, network.snapshot) {
        network.snapshot?.let { wallAttentionRows(network.issues, it) }.orEmpty()
    }
    // With a list of things needing attention the rail is fuller: as in the design, the
    // dividers go and the blocks sit a little closer, so the trend keeps a readable height.
    val calm = attention.isEmpty()
    Column(
        modifier
            .clip(Tv.PanelShape)
            .background(Tv.Panel)
            .padding(Tv.Space5),
        verticalArrangement = Arrangement.spacedBy(if (calm) Tv.Space4 else Tv.FocusRoom),
    ) {
        val snapshot = network.snapshot
        val status = network.status
        if (snapshot == null || status is NetworkStatus.CertificateChanged) {
            Column(verticalArrangement = Arrangement.spacedBy(Tv.Space2)) {
                TvLabel("NETWORK")
                when (status) {
                    is NetworkStatus.CertificateChanged -> {
                        RailHeadline(StatusLevel.WARNING, "Console identity changed")
                        TvText("Network readings are paused until the new certificate is reviewed.", Tv.Body, color = Tv.TextSoft, maxLines = 3)
                        TvText("Open the Network tab to review it.", Tv.Small, maxLines = 2)
                    }
                    is NetworkStatus.Error -> {
                        RailHeadline(StatusLevel.WARNING, "Can't reach $console")
                        TvText(status.text, Tv.Body, color = Tv.TextSoft, maxLines = 4)
                        TvText("Trying again automatically.", Tv.Small)
                    }
                    else -> {
                        TvText("Loading network data from $console", Tv.Title, maxLines = 3)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tv.Space3)) {
                            TvText("Step 1 of 3: connecting", Tv.Small, color = Tv.TextSoft)
                            StepBars(1)
                        }
                    }
                }
            }
            return@Column
        }

        val headline = remember(snapshot, network.issues) { networkHeadline(snapshot, network.issues) }
        val now = rememberNowMs()
        val stale = status as? NetworkStatus.Stale
        Column(verticalArrangement = Arrangement.spacedBy(Tv.Space2)) {
            TvLabel("NETWORK")
            if (stale != null) {
                // The same banner as the Network screen, in the rail's own status block.
                RailHeadline(StatusLevel.WARNING, "Can't reach $console")
                TvText("Showing data from ${localTime(snapshot.fetchedAt).format(timeFormatter())}", Tv.Body, color = Tv.TextDim)
            } else {
                // On the rail the sentence stops at the colon; the names go on the line below.
                RailHeadline(headline.level, headline.text.substringBefore(":"))
                val names = notOnlineNames(snapshot)
                val detail = when {
                    names.isNotEmpty() -> listOfNotNull(names, onlineCountText(snapshot)).joinToString(" · ")
                    headline.level == StatusLevel.OK -> "Healthy · checked ${agoText(((now - snapshot.fetchedAt) / 1000).coerceAtLeast(0))}"
                    else -> headline.text.substringAfter(": ", "").replaceFirstChar { it.uppercase() }
                        .ifEmpty { onlineCountText(snapshot).orEmpty() }
                }
                TvText(detail, Tv.Body, color = Tv.TextDim)
            }
        }
        if (calm) Divider(Modifier.fillMaxWidth())

        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TvLabel(if (stale != null) "THROUGHPUT AT ${localTime(snapshot.fetchedAt).format(timeFormatter()).uppercase()}" else "THROUGHPUT NOW", Modifier.weight(1f))
                if (stale != null) StatusPill(agePillText(stale.ageSec), PillStyle.AGE)
            }
            val stats = snapshot.gateway?.stats
            Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                WallRate("Download", stats?.uplinkRxBps, DownloadColor)
                WallRate("Upload", stats?.uplinkTxBps, UploadColor)
            }
            UplinkTrend(network.trend, Modifier.weight(1f, fill = false).fillMaxWidth().height(75.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TvText("30 min ago", Tv.Caption, modifier = Modifier.weight(1f))
                TrendLegend("Down", "Up")
                TvText("Now", Tv.Caption, modifier = Modifier.weight(1f), align = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
        if (calm) Divider(Modifier.fillMaxWidth())

        Row {
            val known = snapshot.clientsFetchedAt != null
            val count = snapshot.clients.size
            TvText(if (known) "$count" else "–", Tv.Display, modifier = Modifier.alignByBaseline())
            Spacer(Modifier.width(9.dp))
            TvText(if (count == 1 && known) "client" else "clients", Tv.Row, color = Tv.TextSoft, modifier = Modifier.alignByBaseline())
            TvText(
                if (known) remember(snapshot.clients) { clientSplitText(snapshot.clients).replace("  ·  ", " · ") } else "Reading clients",
                Tv.Body,
                color = Tv.TextDim,
                align = androidx.compose.ui.text.style.TextAlign.End,
                modifier = Modifier.alignByBaseline().weight(1f).padding(start = Tv.Space3),
            )
        }

        if (calm) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                TvGlyph(Glyph.CHECK, Tv.Online, 16.dp)
                TvText("Nothing needs attention", Tv.Body, color = Tv.TextSoft)
            }
        } else {
            // The rail doesn't scroll, so what it lists must fit: two rows, then how many more.
            val shown = if (attention.size > 2) attention.take(if (stale != null) 1 else 2) else attention
            Column(verticalArrangement = Arrangement.spacedBy(Tv.Space2)) {
                TvLabel("NEEDS ATTENTION")
                shown.forEach { AttentionLine(it) }
                if (attention.size > shown.size) TvText("and ${attention.size - shown.size} more on the Network tab", Tv.Caption)
            }
        }
    }
}

@Composable
private fun RailHeadline(level: StatusLevel, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        StatusBadge(level)
        TvText(text, Tv.Title, maxLines = 2)
    }
}

/** A wall-sized rate: the number, its unit, and which direction it is in the line's own colour. */
@Composable
private fun WallRate(label: String, bps: Long?, color: androidx.compose.ui.graphics.Color) {
    val (number, unit) = rateParts(bps)
    Column {
        Row {
            TvText(number, Tv.Display, modifier = Modifier.alignByBaseline())
            if (unit.isNotEmpty()) TvText(" $unit", Tv.Row, color = Tv.TextSoft, modifier = Modifier.alignByBaseline())
        }
        TvText(label, Tv.SmallStrong, color = color)
    }
}

/** One thing that needs attention: who, a few words, and its pill. */
@Composable
private fun AttentionLine(row: AttentionRow) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(Tv.InnerShape)
            .background(Tv.PanelRaised)
            .padding(horizontal = Tv.Space3, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        TvText(row.name, Tv.Row, modifier = Modifier.weight(1f))
        if (row.detail.isNotEmpty()) TvText(row.detail, Tv.Caption)
        StatusPill(row.pillText, row.pill)
    }
}
