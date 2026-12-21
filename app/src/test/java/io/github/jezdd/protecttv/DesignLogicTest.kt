package io.github.jezdd.protecttv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure logic behind the design system: pills, header words, port maps, client grouping. All data here is invented. */
class DesignLogicTest {

    private fun device(
        id: String,
        name: String,
        state: DeviceState = DeviceState.ONLINE,
        model: String? = "Test Model",
        features: DeviceFeatures = DeviceFeatures(),
        stats: NetDeviceStats? = null,
    ) = DeviceStatus(
        NetDevice(
            id = id, name = name, model = model, mac = null, ip = null, state = state,
            firmwareVersion = "1.0.0", firmwareUpdatable = false, supported = true, features = features,
        ),
        stats = stats,
    )

    private fun stats(cpu: Double? = null, mem: Double? = null) =
        NetDeviceStats(null, cpu, mem, null, null, null, null, null, null, null, emptyList())

    private fun snapshot(
        devices: List<DeviceStatus> = emptyList(),
        gatewayId: String? = null,
        clientsFetchedAt: Long? = 1L,
    ) = NetworkSnapshot(
        NetSite("site-1", "Default", "default"), devices, emptyList(), null, null, null, null,
        fetchedAt = 1_000_000L, gatewayId = gatewayId, clientsFetchedAt = clientsFetchedAt,
    )

    private fun port(idx: Int, state: LinkState = LinkState.UP, connector: String? = "RJ45", speed: Int? = 1000, max: Int? = 1000, poe: PoeState? = null) =
        NetPort(idx, state, connector, max, speed, poe?.let { NetPoe("802.3at", true, it) })

    private fun row(key: String, parent: String) = ClientRow(key, key, ClientType.WIRELESS, "WIRELESS", "–", parent, "–")

    // ---- pills ----

    @Test
    fun everyDeviceStateHasAWordAndAShape() {
        assertEquals("ONLINE" to PillStyle.ONLINE, devicePill(DeviceState.ONLINE))
        assertEquals("OFFLINE" to PillStyle.OFFLINE, devicePill(DeviceState.OFFLINE))
        assertEquals("busy states are a warning, not a problem", "UPDATING" to PillStyle.WARNING, devicePill(DeviceState.UPDATING))
        assertEquals("UNKNOWN" to PillStyle.OFFLINE, devicePill(DeviceState.UNKNOWN))
        for (state in DeviceState.entries) assertTrue(devicePill(state).first.isNotBlank())
        // One short word in a table's pill; the full wording where there is room.
        for (state in DeviceState.entries) {
            val word = devicePill(state).first
            assertTrue("$word fits the status column", word.length <= 8 && ' ' !in word)
        }
        assertEquals("STARTING", devicePill(DeviceState.GETTING_READY).first)
        assertEquals("CONNECTION INTERRUPTED" to PillStyle.OFFLINE, devicePill(DeviceState.CONNECTION_INTERRUPTED, long = true))
    }

    @Test
    fun retryPillsAndLegendFollowTheThresholds() {
        assertEquals("GOOD" to PillStyle.GOOD, retryPill(retryQuality(4.2)))
        assertEquals("FAIR" to PillStyle.FAIR, retryPill(retryQuality(13.8)))
        assertEquals("POOR" to PillStyle.POOR, retryPill(retryQuality(HealthRules.RETRIES_HIGH_PCT)))
        assertEquals("Retries: good under 10% · fair 10–25% · poor over 25%", retryLegend())
        assertEquals(0f, retryBarFraction(-1.0), 0f)
        assertEquals(0.5f, retryBarFraction(15.0), 0.001f)
        assertEquals(1f, retryBarFraction(80.0), 0f)
    }

    // ---- device wording ----

    @Test
    fun modelLineNamesTheRole() {
        val gateway = device("g", "Gate", model = "Model G", features = DeviceFeatures(gateway = true, switching = true))
        val ap = device("a", "Hall AP", model = "Model A", features = DeviceFeatures(accessPoint = true))
        assertEquals("Model G · gateway", deviceModelLine(gateway, isGateway = true, withRole = false))
        assertEquals("the table names only the gateway", "Model A", deviceModelLine(ap, isGateway = false, withRole = false))
        assertEquals("Model A · access point", deviceModelLine(ap, isGateway = false, withRole = true))
        assertEquals("", deviceModelLine(device("x", "Bare", model = null), isGateway = false, withRole = true))
        assertEquals("switch", deviceRoleLabel(DeviceFeatures(switching = true)))
        assertNull(deviceRoleLabel(DeviceFeatures()))
    }

    @Test
    fun agesAreSaidInSteps() {
        assertEquals("just now", agoText(9))
        assertEquals("10 s ago", agoText(19))
        assertEquals("50 s ago", agoText(59))
        assertEquals("6 min ago", agoText(360))
        assertEquals("2 h ago", agoText(7_300))
        assertEquals("40 S OLD", agePillText(40))
        assertEquals("6 MIN OLD", agePillText(380))
        assertEquals("2 H OLD", agePillText(7_300))
    }

    @Test
    fun headlineNamesABusyGateway() {
        val gate = device("g", "Gate", stats = stats(cpu = 88.0, mem = 91.0))
        val other = device("s", "Switch")
        val snap = snapshot(listOf(gate, other), gatewayId = "g")
        val issues = listOf(
            HealthIssue(IssueSeverity.WARNING, IssueKind.CPU_HIGH, "Gate is busy (CPU 88%)", "g"),
            HealthIssue(IssueSeverity.WARNING, IssueKind.MEMORY_HIGH, "Gate memory is 91% full", "g"),
        )
        assertEquals(StatusSentence("Gateway under load: CPU 88%, memory 91%", StatusLevel.WARNING), networkHeadline(snap, issues))
        assertEquals("a busy switch is named", "Gate under load: CPU 88%", networkHeadline(snapshot(listOf(gate, other)), issues.take(1)).text)
        assertEquals("All 2 devices online", networkHeadline(snap, emptyList()).text)
        val mixed = issues + HealthIssue(IssueSeverity.WARNING, IssueKind.POE_LIMITED, "x", "s")
        assertEquals("other trouble keeps the plain count", "3 issues need attention", networkHeadline(snap, mixed).text)
        val offline = snapshot(listOf(gate, device("a", "Hall AP", state = DeviceState.OFFLINE)), gatewayId = "g")
        assertEquals("an offline device comes first", "1 device offline: Hall AP", networkHeadline(offline, issues).text)
        assertEquals("1 of 2 online", onlineCountText(offline))
        assertEquals("All devices online", onlineCountText(snap))
        assertNull(onlineCountText(snapshot()))
        assertEquals("Hall AP", notOnlineNames(offline))
        assertEquals("", notOnlineNames(snap))
    }

    @Test
    fun headerSaysWhatIsLoaded() {
        assertEquals("5 cameras", headerMeta(Section.WALL, 5, NetworkStatus.Ok, 6, 55))
        assertEquals("1 camera", headerMeta(Section.CAMERAS, 1, NetworkStatus.Loading, null, null))
        assertEquals("Connecting", headerMeta(Section.CAMERAS, null, NetworkStatus.Ok, 6, 55))
        assertEquals("6 devices · 55 clients", headerMeta(Section.NETWORK, 5, NetworkStatus.Ok, 6, 55))
        assertEquals("clients not read yet", "6 devices", headerMeta(Section.NETWORK, 5, NetworkStatus.Ok, 6, null))
        assertEquals("55 clients", headerMeta(Section.CLIENTS, 5, NetworkStatus.Ok, 6, 55))
        assertEquals("Connecting", headerMeta(Section.NETWORK, 5, NetworkStatus.Loading, null, null))
        assertEquals("Cameras only", headerMeta(Section.NETWORK, 5, NetworkStatus.NoAccess, null, null))
        assertEquals("Offline · data 6 min old", headerMeta(Section.NETWORK, 5, NetworkStatus.Stale(370, "x"), 6, 55))
        assertEquals("Offline · data 20 s old", headerMeta(Section.CLIENTS, 5, NetworkStatus.Stale(20, "x"), 6, 55))
        assertEquals("Offline", headerMeta(Section.NETWORK, 5, NetworkStatus.Error("x"), null, null))
        assertEquals("Read-only", headerMeta(Section.SETTINGS, null, NetworkStatus.Loading, null, null))
    }

    @Test
    fun loadingMovesInThreeSteps() {
        assertEquals(1, loadingStep(null))
        assertEquals(2, loadingStep(snapshot(clientsFetchedAt = null)))
        assertEquals(3, loadingStep(snapshot()))
    }

    // ---- all-day rules ----

    @Test
    fun pixelShiftStartsAtHomeAndStaysWithinTwoDp() {
        assertEquals(0 to 0, pixelShiftDp(0))
        val seen = (0L..40L).map { pixelShiftDp(it) }
        assertTrue(seen.all { (x, y) -> Math.abs(x) <= PIXEL_SHIFT_MAX_DP && Math.abs(y) <= PIXEL_SHIFT_MAX_DP })
        assertTrue("it really moves", seen.toSet().size >= 8)
        assertTrue("one step at a time never jumps across the screen", seen.zipWithNext().all { (a, b) -> Math.abs(a.first - b.first) + Math.abs(a.second - b.second) <= 2 * PIXEL_SHIFT_MAX_DP })
        assertEquals(2, PIXEL_SHIFT_MAX_DP)
        assertEquals(600_000L, PIXEL_SHIFT_INTERVAL_MS)
        assertEquals(30_000L, WALL_TABS_DIM_AFTER_MS)
    }

    @Test
    fun snapshotBadgeVisitsEveryCorner() {
        assertEquals(listOf(0, 1, 2, 3, 0), (0L..4L).map { snapshotBadgeCorner(it) })
    }

    // ---- attention rows ----

    @Test
    fun attentionRowsNameTheDeviceAndCarryAPill() {
        val gate = device("g", "Gate", stats = stats(cpu = 88.0, mem = 91.0))
        val ap = device("a", "Hall AP", state = DeviceState.OFFLINE)
        val snap = snapshot(listOf(gate, ap))
        assertEquals(
            AttentionRow("Hall AP", "", "OFFLINE", PillStyle.OFFLINE),
            attentionRow(HealthIssue(IssueSeverity.CRITICAL, IssueKind.DEVICE_NOT_ONLINE, "Hall AP is offline", "a"), snap),
        )
        assertEquals(
            AttentionRow("Gate", "CPU 88%", "HIGH LOAD", PillStyle.WARNING),
            attentionRow(HealthIssue(IssueSeverity.WARNING, IssueKind.CPU_HIGH, "Gate is busy (CPU 88%)", "g"), snap),
        )
        assertEquals(
            AttentionRow("Gate", "", "UPDATE", PillStyle.UPDATE),
            attentionRow(HealthIssue(IssueSeverity.INFO, IssueKind.FIRMWARE_UPDATE, "Gate has a firmware update available", "g"), snap),
        )
        val pending = attentionRow(HealthIssue(IssueSeverity.INFO, IssueKind.PENDING_DEVICES, "2 devices are waiting to be adopted"), snap)
        assertEquals("2 devices are waiting to be adopted", pending.name)
        for (kind in IssueKind.entries) {
            val r = attentionRow(HealthIssue(IssueSeverity.WARNING, kind, "Something happened", "g"), snap)
            assertTrue(r.name.isNotBlank() && r.pillText.isNotBlank())
        }
    }

    @Test
    fun wallListsOneRowPerDeviceAndLeavesOutWhatIsOnlyGoodToKnow() {
        val gate = device("g", "Gate", stats = stats(cpu = 88.0, mem = 91.0))
        val ap = device("a", "Hall AP", state = DeviceState.OFFLINE)
        val snap = snapshot(listOf(gate, ap))
        val update = HealthIssue(IssueSeverity.INFO, IssueKind.FIRMWARE_UPDATE, "Gate has a firmware update available", "g")
        assertTrue("an update alone leaves the Wall calm", wallAttentionRows(listOf(update), snap).isEmpty())
        val issues = listOf(
            HealthIssue(IssueSeverity.CRITICAL, IssueKind.DEVICE_NOT_ONLINE, "Hall AP is offline", "a"),
            HealthIssue(IssueSeverity.WARNING, IssueKind.CPU_HIGH, "Gate is busy (CPU 88%)", "g"),
            HealthIssue(IssueSeverity.WARNING, IssueKind.MEMORY_HIGH, "Gate is low on memory (91%)", "g"),
            update,
        )
        assertEquals(
            listOf(
                AttentionRow("Hall AP", "", "OFFLINE", PillStyle.OFFLINE),
                AttentionRow("Gate", "CPU 88% · Memory 91%", "HIGH LOAD", PillStyle.WARNING),
            ),
            wallAttentionRows(issues, snap),
        )
        assertEquals(
            "memory alone keeps its own row",
            listOf(AttentionRow("Gate", "Memory 91%", "HIGH", PillStyle.WARNING)),
            wallAttentionRows(issues.subList(2, 4), snap),
        )
    }

    @Test
    fun rowNoteCoversWhatTheCellsDoNotShow() {
        val issues = listOf(
            HealthIssue(IssueSeverity.WARNING, IssueKind.CPU_HIGH, "x", "d"),
            HealthIssue(IssueSeverity.WARNING, IssueKind.POE_LIMITED, "x", "d"),
            HealthIssue(IssueSeverity.INFO, IssueKind.PORT_SLOW, "x", "d"),
            HealthIssue(IssueSeverity.INFO, IssueKind.FIRMWARE_UPDATE, "x", "d"),
        )
        assertEquals("PoE limited · slow port", deviceRowNote(issues))
        assertEquals("", deviceRowNote(issues.take(1)))
    }

    // ---- port map ----

    @Test
    fun eightPortsSitInOneRow() {
        val layout = portMapLayout((1..8).map { port(it) })
        assertEquals(listOf((1..8).toList()), layout.banks.single().rows.map { r -> r.map { it.idx } })
        assertFalse(layout.compact)
        assertEquals(95, layout.blockWidthDp)
        assertEquals(75, layout.blockHeightDp)
        assertEquals(8, layout.columns)
        assertTrue(layout.fiber.isEmpty())
    }

    @Test
    fun elevenPortGatewayPairsCopperAndSetsFiberBeside() {
        val ports = (1..9).map { port(it) } + listOf(port(10, connector = "SFPPLUS", speed = 10_000, max = 10_000), port(11, LinkState.DOWN, "SFPPLUS", null, 10_000))
        val layout = portMapLayout(ports)
        assertEquals(listOf(listOf(1, 3, 5, 7, 9), listOf(2, 4, 6, 8)), layout.banks.single().rows.map { r -> r.map { it.idx } })
        assertEquals(listOf(10, 11), layout.fiber.map { it.idx })
        assertTrue(layout.fiberBeside)
        assertEquals("five copper columns and one of fibre", 6, layout.columns)
        assertEquals(85, layout.blockWidthDp)
    }

    @Test
    fun sixteenPortsAreOddOverEvenWithFiberBeside() {
        val ports = (1..16).map { port(it) } + (17..18).map { port(it, connector = "SFPPLUS") }
        val layout = portMapLayout(ports)
        val rows = layout.banks.single().rows.map { r -> r.map { it.idx } }
        assertEquals(listOf(1, 3, 5, 7, 9, 11, 13, 15), rows[0])
        assertEquals(listOf(2, 4, 6, 8, 10, 12, 14, 16), rows[1])
        assertTrue(layout.fiberBeside)
        assertEquals(2, layout.bankRows)
        assertEquals(9, layout.columns)
        assertFalse(layout.compact)
        assertEquals("the widest line fits the 836 dp panel", true, layout.columns * layout.blockWidthDp + 7 * 8 + 14 <= 836)
    }

    @Test
    fun twentyFourPortsUseCompactBlocks() {
        val layout = portMapLayout((1..24).map { port(it) })
        assertTrue(layout.compact)
        assertEquals(1, layout.banks.size)
        assertEquals(12, layout.banks[0].rows[0].size)
        assertEquals(listOf(2, 4, 6), layout.banks[0].rows[1].take(3).map { it.idx })
        assertEquals(64, layout.blockWidthDp)
        assertEquals(63, layout.blockHeightDp)
        assertEquals(12, layout.columns)
    }

    @Test
    fun fortyEightPortsFormTwoBanksWithFiberBelow() {
        val ports = (1..48).map { port(it) } + (49..52).map { port(it, connector = "SFP28") }
        val layout = portMapLayout(ports)
        assertEquals(2, layout.banks.size)
        assertEquals(listOf(25, 27, 29), layout.banks[1].rows[0].take(3).map { it.idx })
        assertEquals(listOf(26, 28, 30), layout.banks[1].rows[1].take(3).map { it.idx })
        assertEquals(55, layout.blockHeightDp)
        assertFalse("twelve columns leave no room beside", layout.fiberBeside)
        assertEquals(12, layout.columns)
        assertEquals(4, layout.fiber.size)
        assertEquals("every port is drawn once", 52, layout.banks.sumOf { b -> b.rows.sumOf { it.size } } + layout.fiber.size)
    }

    @Test
    fun oddPortSetsStillLayOut() {
        assertEquals(1, portMapLayout(emptyList()).columns)
        val fiberOnly = portMapLayout(listOf(port(1, connector = "SFP"), port(2, connector = "SFP")))
        assertTrue(fiberOnly.banks.isEmpty())
        assertFalse(fiberOnly.fiberBeside)
        assertEquals(2, fiberOnly.columns)
        val zeroBased = portMapLayout((0..9).map { port(it) })
        assertEquals("pairs by position, whatever the numbering", listOf(0, 2, 4, 6, 8), zeroBased.banks.single().rows[0].map { it.idx })
    }

    @Test
    fun portWording() {
        assertEquals("PORTS · 16 RJ45 + 2 SFP+ · 17 UP", portSummary((1..16).map { port(it) } + listOf(port(17, connector = "SFPPLUS"), port(18, LinkState.DOWN, "SFPPLUS"))))
        assertEquals("PORTS · 1 port · 0 UP", portSummary(listOf(port(1, LinkState.DOWN, connector = null))))
        assertEquals("SFP+", connectorLabel("sfpplus"))
        assertTrue(isFiberConnector("QSFP28"))
        assertFalse(isFiberConnector("RJ45"))
        assertFalse(isFiberConnector(null))
        assertEquals("1G", portSpeedShort(port(1)))
        assertEquals("2.5G", portSpeedShort(port(1, speed = 2500, max = 2500)))
        assertEquals("100M!", portSpeedShort(port(1, speed = 100)))
        assertEquals("—", portSpeedShort(port(1, LinkState.DOWN)))
        assertEquals("1 Gbps", portSpeedLong(port(1)))
        assertEquals("100 Mbps!", portSpeedLong(port(1, speed = 100)))
        assertEquals("—", portSpeedLong(port(1, speed = null)))
        assertEquals("Port 7 · Up · 1 Gbps · PoE on", portDescription(port(7, poe = PoeState.UP)))
        assertEquals("Port 9 · Down", portDescription(port(9, LinkState.DOWN)))
        assertEquals("Port 8 · Up · 100 Mbps (port can do 1 Gbps)", portDescription(port(8, speed = 100)))
        assertEquals("Port 17 · SFP+ · Up · 10 Gbps", portDescription(port(17, connector = "SFPPLUS", speed = 10_000, max = 10_000)))
        assertEquals("Port 3 · Up · 1 Gbps · PoE power limited", portDescription(port(3, poe = PoeState.LIMITED)))
    }

    // ---- clients ----

    @Test
    fun groupingGathersClientsUnderTheirParent() {
        val rows = listOf(row("c1", "Rack Switch"), row("c2", "Hall AP"), row("c3", "–"), row("c4", "Hall AP"))
        val flat = groupClientRows(rows, ClientGroup.NONE)
        assertEquals(listOf("c1", "c2", "c3", "c4"), flat.map { it.key })
        assertEquals(listOf(0, 1, 2, 3), flat.map { (it as ClientListItem.Client).rowIndex })

        val grouped = groupClientRows(rows, ClientGroup.PARENT)
        assertEquals(
            listOf("heading|Hall AP", "c2", "c4", "heading|Rack Switch", "c1", "heading|–", "c3"),
            grouped.map { it.key },
        )
        val headings = grouped.filterIsInstance<ClientListItem.Heading>()
        assertEquals(listOf("Hall AP" to 2, "Rack Switch" to 1, "Not reported" to 1), headings.map { it.title to it.count })
        assertEquals("rows are numbered in the order drawn", listOf(0, 1, 2, 3), grouped.filterIsInstance<ClientListItem.Client>().map { it.rowIndex })
        assertEquals("keys stay unique", grouped.size, grouped.map { it.key }.toSet().size)
        assertTrue(groupClientRows(emptyList(), ClientGroup.PARENT).isEmpty())
        assertEquals(ClientGroup.PARENT, ClientGroup.NONE.next())
        assertEquals(ClientGroup.NONE, ClientGroup.PARENT.next())
    }

    @Test
    fun clientLabels() {
        assertEquals("Newest connection", clientSortLabel(ClientSort.NEWEST))
        assertEquals("Wireless", clientTypeLabel(ClientType.WIRELESS))
        assertEquals("Other", clientTypeLabel(ClientType.UNKNOWN))
    }

    @Test
    fun pageTextCountsRowsOnScreen() {
        assertEquals("Page 1 of 7 · rows 1–8 of 55", clientPageText(0, 8, 55))
        assertEquals("Page 2 of 7 · rows 9–16 of 55", clientPageText(8, 8, 55))
        assertEquals("the end of the list is the last page", "Page 7 of 7 · rows 48–55 of 55", clientPageText(47, 8, 55))
        assertEquals("Page 1 of 1 · rows 1–3 of 3", clientPageText(0, 10, 3))
        assertEquals("", clientPageText(0, 8, 0))
        assertEquals("Page 1 of 5 · rows 1–1 of 5", clientPageText(0, 0, 5))
        // The page count follows the fixed page size, not how many rows happen to be whole on screen.
        assertEquals("Page 1 of 5 · rows 1–10 of 55", clientPageText(0, 10, 55, pageSize = 11))
        assertEquals("Page 1 of 5 · rows 4–14 of 55", clientPageText(3, 11, 55, pageSize = 11))
        assertEquals("Page 5 of 5 · rows 47–55 of 55", clientPageText(46, 9, 55, pageSize = 11))
    }

    // ---- settings and cameras ----

    @Test
    fun savedKeyIsShownAsDots() {
        assertNull(maskedKeyDisplay(""))
        assertEquals("•••• ••••", maskedKeyDisplay("shortkey"))
        val shown = maskedKeyDisplay("0123456789abcdefWXYZ")
        assertEquals("•••• •••• WXYZ", shown)
        assertFalse("nothing but the last four characters", shown!!.contains("0123"))
        assertEquals("Every 10 s", snapshotIntervalLabel(10))
    }

    @Test
    fun cameraWording() {
        assertEquals("5 cameras · 4 live, 1 snapshot", cameraSummaryText(5, 4))
        assertEquals("1 camera · 0 live, 1 snapshot", cameraSummaryText(1, 0))
        assertEquals(
            listOf("Garage has RTSP turned off in Protect, so it shows a snapshot every 10 s"),
            cameraFooterHints(listOf("Garage"), emptyList(), 10),
        )
        assertEquals(
            "every note that applies is kept, the Protect advice before the busy console",
            listOf(
                "2 cameras have RTSP turned off in Protect, so they show a snapshot every 30 s",
                "C only has High quality on. Turn on Medium in Protect for live video in the grid",
                "Console busy (CPU 91%), live video may stutter",
            ),
            cameraFooterHints(listOf("A", "B"), listOf("C"), 30, busyCpuPct = 91),
        )
        assertEquals(
            listOf("Porch only has High quality on. Turn on Medium in Protect for live video in the grid"),
            cameraFooterHints(emptyList(), listOf("Porch"), 10),
        )
        assertEquals(listOf("Console busy (CPU 88%), live video may stutter"), cameraFooterHints(emptyList(), emptyList(), 10, 88))
        assertTrue(cameraFooterHints(emptyList(), emptyList(), 10).isEmpty())
    }
}
