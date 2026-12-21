package io.github.jezdd.protecttv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The wording, sorting and layout arithmetic behind the TV screens. All data here is invented. */
class UiLogicTest {

    private fun device(
        id: String,
        name: String,
        state: DeviceState = DeviceState.ONLINE,
        model: String? = "USW Test 8",
        stats: NetDeviceStats? = null,
    ) = DeviceStatus(
        NetDevice(
            id = id, name = name, model = model, mac = null, ip = null, state = state,
            firmwareVersion = "1.0.0", firmwareUpdatable = false, supported = true, features = DeviceFeatures(),
        ),
        stats = stats,
    )

    private fun stats(cpu: Double? = null, mem: Double? = null, uptime: Long? = null, l1: Double? = null, l5: Double? = null, l15: Double? = null) =
        NetDeviceStats(uptime, cpu, mem, l1, l5, l15, null, null, null, null, emptyList())

    private fun client(
        id: String?,
        name: String?,
        type: ClientType = ClientType.WIRELESS,
        parent: String? = null,
        connectedAt: Long? = null,
        mac: String? = null,
        ip: String? = null,
    ) = NetClient(id, name, type, ip, mac, connectedAt, parent, AccessType.DEFAULT)

    private fun snapshot(
        devices: List<DeviceStatus> = emptyList(),
        clients: List<NetClient> = emptyList(),
        wifi: List<NetWifi>? = null,
        networks: List<NetNetwork>? = null,
        pending: Int? = null,
    ) = NetworkSnapshot(NetSite("site-1", "Default", "default"), devices, clients, networks, wifi, null, pending, fetchedAt = 1_000_000L)

    // ---- navigation ----

    @Test
    fun sectionsFollowTheNetworkSetting() {
        assertEquals(listOf(Section.WALL, Section.CAMERAS, Section.NETWORK, Section.CLIENTS, Section.SETTINGS), availableSections(true))
        assertEquals(listOf(Section.CAMERAS, Section.SETTINGS), availableSections(false))
    }

    @Test
    fun startSectionComesFromSettingsWhenAvailable() {
        assertEquals(Section.WALL, startSection(StartScreen.WALL, showNetwork = true))
        assertEquals(Section.CAMERAS, startSection(StartScreen.CAMERAS, showNetwork = true))
        assertEquals(Section.NETWORK, startSection(StartScreen.NETWORK, showNetwork = true))
        assertEquals("network screens are hidden", Section.CAMERAS, startSection(StartScreen.NETWORK, showNetwork = false))
        assertEquals(Section.CAMERAS, startSection(StartScreen.WALL, showNetwork = false))
    }

    @Test
    fun startScreenCyclesThroughAllThree() {
        var s = StartScreen.WALL
        val seen = (1..3).map { s.also { s = nextStartScreen(s) } }
        assertEquals(listOf(StartScreen.WALL, StartScreen.CAMERAS, StartScreen.NETWORK), seen)
        assertEquals(StartScreen.WALL, s)
        assertEquals(listOf("Wall", "Cameras", "Network"), seen.map(::startScreenLabel))
    }

    // ---- status sentence ----

    @Test
    fun allOnline() {
        val s = snapshot((1..6).map { device("d$it", "Device $it") })
        assertEquals(StatusSentence("All 6 devices online", StatusLevel.OK), networkStatusSentence(s, emptyList()))
        assertEquals("1 device online", networkStatusSentence(snapshot(listOf(device("d1", "Only"))), emptyList()).text)
        assertEquals(StatusSentence("No devices found", StatusLevel.WARNING), networkStatusSentence(snapshot(), emptyList()))
    }

    @Test
    fun oneDeviceOfflineIsNamed() {
        val s = snapshot(listOf(device("d1", "Rack Switch"), device("d2", "Shed AP", DeviceState.OFFLINE)))
        assertEquals(StatusSentence("1 device offline: Shed AP", StatusLevel.CRITICAL), networkStatusSentence(s, emptyList()))
    }

    @Test
    fun aBusyDeviceIsDescribedByItsStateAndIsOnlyAWarning() {
        val s = snapshot(listOf(device("d1", "Rack Switch", DeviceState.UPDATING)))
        assertEquals(StatusSentence("1 device updating: Rack Switch", StatusLevel.WARNING), networkStatusSentence(s, emptyList()))
    }

    @Test
    fun severalOfflineListsTwoNamesThenCounts() {
        val s = snapshot((1..4).map { device("d$it", "AP $it", DeviceState.OFFLINE) } + device("d9", "Core"))
        assertEquals("4 devices offline: AP 1, AP 2 and 2 more", networkStatusSentence(s, emptyList()).text)
        val mixed = snapshot(listOf(device("a", "One", DeviceState.OFFLINE), device("b", "Two", DeviceState.ADOPTING)))
        assertEquals(StatusSentence("2 devices not online: One, Two", StatusLevel.CRITICAL), networkStatusSentence(mixed, emptyList()))
    }

    @Test
    fun issuesNeedAttentionButNoticesDoNot() {
        val s = snapshot(listOf(device("d1", "Core"), device("d2", "AP")))
        val warn = HealthIssue(IssueSeverity.WARNING, IssueKind.MEMORY_HIGH, "Core memory is 95% full", "d1")
        val info = HealthIssue(IssueSeverity.INFO, IssueKind.FIRMWARE_UPDATE, "AP has a firmware update available", "d2")
        assertEquals(StatusSentence("1 issue needs attention", StatusLevel.WARNING), networkStatusSentence(s, listOf(warn, info)))
        assertEquals("2 issues need attention", networkStatusSentence(s, listOf(warn, warn)).text)
        assertEquals("All 2 devices online", networkStatusSentence(s, listOf(info)).text)
    }

    // ---- counts and small formatters ----

    @Test
    fun clientSplit() {
        assertEquals("", clientSplitText(emptyList()))
        val clients = listOf(
            client("1", "a", ClientType.WIRELESS), client("2", "b", ClientType.WIRELESS),
            client("3", "c", ClientType.WIRED), client("4", "d", ClientType.VPN),
        )
        assertEquals("2 wireless  ·  1 wired  ·  1 other", clientSplitText(clients))
        assertEquals("0 wireless  ·  1 wired", clientSplitText(listOf(client("3", "c", ClientType.WIRED))))
    }

    @Test
    fun countLinesLeaveOutWhatTheConsoleDoesNotOffer() {
        assertEquals(emptyList<String>(), networkCountLines(snapshot()))
        val wifi = listOf(NetWifi("w1", "Test WiFi", true, listOf(5.0), WifiSecurity.WPA2_PERSONAL))
        val nets = listOf(NetNetwork("n1", "Default", 1, true, true), NetNetwork("n2", "IoT", 20, true, false))
        assertEquals(
            listOf("1 Wi-Fi network  ·  2 networks", "No devices waiting for adoption"),
            networkCountLines(snapshot(wifi = wifi, networks = nets, pending = 0)),
        )
        assertEquals(listOf("2 devices waiting for adoption"), networkCountLines(snapshot(pending = 2)))
        assertEquals(listOf("1 device waiting for adoption"), networkCountLines(snapshot(pending = 1)))
    }

    @Test
    fun ageAndPercentAndRates() {
        assertEquals("Updated just now", formatAge(59))
        assertEquals("Updated 3 min ago", formatAge(200))
        assertEquals("Updated 2 h ago", formatAge(7_300))
        assertEquals("–", percentText(null))
        assertEquals("13%", percentText(12.6))
        assertEquals("–" to "", rateParts(null))
        assertEquals("24.5" to "Mbps", rateParts(24_500_000))
        assertEquals("850" to "bps", rateParts(850))
    }

    @Test
    fun deviceWordsAndSummary() {
        assertEquals("ONLINE", deviceStateWord(DeviceState.ONLINE))
        assertEquals("OFFLINE", deviceStateWord(DeviceState.OFFLINE))
        assertEquals("CONNECTION INTERRUPTED", deviceStateWord(DeviceState.CONNECTION_INTERRUPTED))
        assertEquals("UNKNOWN", deviceStateWord(DeviceState.UNKNOWN))
        assertEquals(StatusLevel.OK, deviceStateLevel(DeviceState.ONLINE))
        assertEquals(StatusLevel.WARNING, deviceStateLevel(DeviceState.UPDATING))
        assertEquals(StatusLevel.CRITICAL, deviceStateLevel(DeviceState.OFFLINE))
        val d = device("d1", "Core", stats = stats(cpu = 12.2, mem = 45.0, uptime = 2 * 86_400L + 13 * 3_600L))
        assertEquals("USW Test 8  ·  CPU 12%  ·  Mem 45%  ·  Up 2d 13h", deviceSummaryLine(d))
        assertEquals("no statistics: the model alone", "USW Test 8", deviceSummaryLine(device("d2", "Quiet")))
        assertEquals("", deviceSummaryLine(device("d3", "Bare", model = null)))
    }

    // ---- device detail ----

    @Test
    fun portSpeeds() {
        assertEquals("10", portSpeedLabel(10))
        assertEquals("100", portSpeedLabel(100))
        assertEquals("1G", portSpeedLabel(1000))
        assertEquals("2.5G", portSpeedLabel(2500))
        assertEquals("10G", portSpeedLabel(10_000))
        assertEquals("25G", portSpeedLabel(25_000))
        assertEquals("–", portSpeedLabel(null))
        assertEquals("–", portSpeedLabel(0))
    }

    @Test
    fun slowPortsAreMarkedInTextNotOnlyByColour() {
        fun port(state: LinkState, max: Int?, speed: Int?) = NetPort(1, state, "RJ45", max, speed, null)
        assertEquals("100!", portSpeedText(port(LinkState.UP, 1000, 100)))
        assertEquals("a genuine 100 Mbps port is not slow", "100", portSpeedText(port(LinkState.UP, 100, 100)))
        assertEquals("1G", portSpeedText(port(LinkState.UP, 1000, 1000)))
        assertEquals("1G!", portSpeedText(port(LinkState.UP, 10_000, 1000)))
        assertEquals("–", portSpeedText(port(LinkState.DOWN, 1000, null)))
        assertEquals("–", portSpeedText(port(LinkState.UNKNOWN, 1000, 100)))
        assertEquals("–", portSpeedText(port(LinkState.UP, 1000, null)))
    }

    // ---- positions in lists that reload ----

    @Test
    fun indexIsClampedToTheListAsItIsNow() {
        assertEquals(2, clampIndex(2, 3))
        assertEquals("the list came back one shorter", 1, clampIndex(2, 2))
        assertEquals(0, clampIndex(-1, 3))
        assertEquals(0, clampIndex(5, 1))
        assertEquals("an empty list never yields -1", 0, clampIndex(2, 0))
    }

    // ---- API key box ----

    @Test
    fun savedKeyIsKeptOnlyWhenNothingIsTypedAndTheConsoleIsTheSame() {
        val stored = "stored-key-0123456789"
        assertEquals(stored, chooseApiKey("", stored, hostChanged = false).value)
        assertEquals(stored, chooseApiKey("   ", stored, hostChanged = false).value)
        assertEquals("typed-key-abcdef", chooseApiKey(" typed-key-abcdef ", stored, hostChanged = false).value)
        assertEquals("typed-key-abcdef", chooseApiKey("typed-key-abcdef", stored, hostChanged = true).value)
        // A different console address needs the key typed again: the saved one is never sent elsewhere.
        val moved = chooseApiKey("", stored, hostChanged = true)
        assertNull(moved.value)
        assertEquals(KEY_NEEDED_FOR_NEW_ADDRESS, moved.error)
        assertEquals(ConsoleInput.KEY_EMPTY, chooseApiKey("", "", hostChanged = false).error)
        assertEquals(ConsoleInput.KEY_EMPTY, chooseApiKey("", "", hostChanged = true).error)
        val bad = chooseApiKey("has space", stored, hostChanged = false)
        assertNull("a bad new key does not fall back to the saved one", bad.value)
        assertEquals(ConsoleInput.KEY_INVALID, bad.error)
    }

    @Test
    fun savedKeyHintNeverShowsMoreThanFourCharacters() {
        assertNull(savedKeyHint(""))
        val hint = savedKeyHint("stored-key-0123456789")!!
        assertTrue(hint.contains("…6789"))
        assertFalse(hint.contains("56789"))
        assertFalse(hint.contains("stored"))
        val short = savedKeyHint("shortkey")!!
        assertFalse("a short key shows nothing of itself", short.contains("tkey") || short.contains("short"))
    }

    // ---- camera grid shape ----

    @Test
    fun cameraGridUsesTheColumnsThatGiveTheLargestTiles() {
        // The Cameras section: about 864 x 440 dp.
        assertEquals(1, cameraGridColumns(1, 864f, 440f))
        assertEquals(2, cameraGridColumns(2, 864f, 440f))
        assertEquals(2, cameraGridColumns(3, 864f, 440f))
        assertEquals(2, cameraGridColumns(4, 864f, 440f))
        assertEquals(3, cameraGridColumns(5, 864f, 440f))
        assertEquals(3, cameraGridColumns(6, 864f, 440f))
        assertEquals(3, cameraGridColumns(9, 864f, 440f))
        assertEquals("more than nine scroll in three columns", 3, cameraGridColumns(12, 864f, 440f))
        // The Wall's camera area: about 565 x 436 dp.
        assertEquals(1, cameraGridColumns(1, 565f, 436f))
        assertEquals(2, cameraGridColumns(4, 565f, 436f))
        assertEquals("two columns of three beat three columns of two", 2, cameraGridColumns(5, 565f, 436f))
        assertEquals(2, cameraGridColumns(6, 565f, 436f))
        assertEquals(3, cameraGridColumns(7, 565f, 436f))
        assertEquals(1, cameraGridColumns(0, 565f, 436f))

        // The chosen layout is never smaller than the old fixed rule (2 columns up to 4 cameras, else 3).
        for ((w, h) in listOf(864f to 440f, 565f to 436f)) {
            for (n in 1..9) {
                val chosen = cameraTileWidthDp(n, cameraGridColumns(n, w, h), w, h)
                val before = cameraTileWidthDp(n, if (n <= 4) 2 else 3, w, h)
                assertTrue("$n cameras in ${w}x$h", chosen >= before - 1f)
            }
        }
        assertTrue("one camera fills the Wall area", cameraTileWidthDp(1, 1, 565f, 436f) > 500f)
        assertTrue(cameraTileWidthDp(5, 2, 565f, 436f) > 220f)
        assertEquals(0f, cameraTileWidthDp(3, 3, 10f, 10f), 0f)
    }

    @Test
    fun portMapColumnsForCommonSwitchSizes() {
        assertEquals(1, portColumns(1))
        assertEquals(8, portColumns(8))
        assertEquals(11, portColumns(11))
        assertEquals("two rows of eight", 8, portColumns(16))
        assertEquals("two rows of twelve", 12, portColumns(24))
        assertEquals("four rows of twelve", 12, portColumns(48))
        assertEquals(1, portColumns(0))
        // A block must stay at least ~64dp wide in the 844dp the detail screen offers.
        for (n in listOf(1, 5, 8, 11, 12, 16, 24, 26, 48, 52)) assertTrue("$n ports", portColumns(n) in 1..12)
    }

    @Test
    fun retryWords() {
        assertEquals(RetryQuality.GOOD, retryQuality(0.0))
        assertEquals(RetryQuality.GOOD, retryQuality(9.9))
        assertEquals(RetryQuality.FAIR, retryQuality(10.0))
        assertEquals(RetryQuality.FAIR, retryQuality(24.9))
        assertEquals("Poor starts where the health rule fires", RetryQuality.POOR, retryQuality(HealthRules.RETRIES_HIGH_PCT))
        assertEquals("Good", RetryQuality.GOOD.word)
    }

    @Test
    fun wifiStandards() {
        assertEquals("Wi-Fi 7 (802.11be)", wifiStandardLabel("802.11be"))
        assertEquals("Wi-Fi 6 (802.11ax)", wifiStandardLabel("802.11AX"))
        assertEquals("Wi-Fi 5 (802.11ac)", wifiStandardLabel("802.11ac"))
        assertEquals("Wi-Fi 4 (802.11n)", wifiStandardLabel("802.11n"))
        assertEquals("802.11zz", wifiStandardLabel("802.11zz"))
        assertNull(wifiStandardLabel(null))
        assertNull(wifiStandardLabel("  "))
    }

    @Test
    fun loadAverages() {
        assertNull(loadAverageText(null))
        assertNull(loadAverageText(stats()))
        assertEquals("0.5 / 0.6 / 0.7", loadAverageText(stats(l1 = 0.52, l5 = 0.61, l15 = 0.70)))
        assertEquals("3.3 / – / 1.0", loadAverageText(stats(l1 = 3.27, l15 = 1.0)))
    }

    // ---- secrets and fingerprints ----

    @Test
    fun keyIsMaskedExceptItsLastFour() {
        assertEquals("••••••wxyz", maskKey("abcdefwxyz"))
        assertEquals("same length, so cursor positions still line up", 10, maskKey("abcdefwxyz").length)
        assertEquals("abc", maskKey("abc"))
        assertEquals("", maskKey(""))
        assertFalse(maskKey("not-a-real-key-0000").contains("not-a-real"))
    }

    @Test
    fun fingerprintIsCutToFirstAndLastEight() {
        val fp = "0123456789abcdef".repeat(4)
        assertEquals("01234567 … 89ABCDEF", shortFingerprint(fp))
        assertEquals("colons are ignored", "AB12CD34 … 55667788", shortFingerprint("ab:12:cd:34:00:00:00:00:00:00:55:66:77:88"))
        assertEquals("ABCD", shortFingerprint("abcd"))
        assertEquals("unknown", shortFingerprint(null))
        assertEquals("unknown", shortFingerprint(""))
    }

    // ---- clients ----

    private val clients = listOf(
        client("c1", "tablet", ClientType.WIRELESS, parent = "ap", connectedAt = 900_000L, ip = "192.0.2.21"),
        client("c2", "Printer", ClientType.WIRED, parent = "sw", connectedAt = 100_000L, ip = "192.0.2.22"),
        client("c3", "alarm", ClientType.WIRELESS, parent = "ap", connectedAt = null),
        client("c4", null, ClientType.VPN, parent = null, connectedAt = 990_000L, mac = "02:00:00:00:00:44"),
    )
    private val names = mapOf("ap" to "Hall AP", "sw" to "Rack Switch")

    @Test
    fun clientsSortByNameIgnoringCase() {
        val rows = buildClientRows(clients, names, ClientSort.NAME, ClientFilter(), nowMs = 1_000_000L)
        assertEquals(listOf("02:00:00:00:00:44", "alarm", "Printer", "tablet"), rows.map { it.name })
        val printer = rows[2]
        assertEquals("WIRED", printer.typeWord)
        assertEquals("192.0.2.22", printer.ip)
        assertEquals("Rack Switch", printer.parent)
        assertEquals("15m", printer.duration)
        assertEquals("c2", printer.key)
        val vpn = rows[0]
        assertEquals("VPN", vpn.typeWord)
        assertEquals("–", vpn.ip)
        assertEquals("–", vpn.parent)
        assertEquals("just now", vpn.duration)
        assertEquals("–", rows[1].duration)
    }

    @Test
    fun clientsSortNewestFirstWithUnknownLast() {
        val rows = buildClientRows(clients, names, ClientSort.NEWEST, ClientFilter(), nowMs = 1_000_000L)
        assertEquals(listOf("c4", "c1", "c2", "c3"), rows.map { it.key })
    }

    @Test
    fun clientsSortByTypeThenName() {
        val rows = buildClientRows(clients, names, ClientSort.TYPE, ClientFilter(), nowMs = 1_000_000L)
        assertEquals(listOf("alarm", "tablet", "Printer", "02:00:00:00:00:44"), rows.map { it.name })
    }

    @Test
    fun clientsFilter() {
        fun keys(f: ClientFilter) = buildClientRows(clients, names, ClientSort.NAME, f, 1_000_000L).map { it.key }
        assertEquals(listOf("c3", "c1"), keys(ClientFilter(ClientFilter.Kind.WIRELESS)))
        assertEquals(listOf("c2"), keys(ClientFilter(ClientFilter.Kind.WIRED)))
        assertEquals(listOf("c2"), keys(ClientFilter(ClientFilter.Kind.DEVICE, "sw")))
        assertEquals(emptyList<String>(), keys(ClientFilter(ClientFilter.Kind.DEVICE, "gone")))
        assertEquals(emptyList<String>(), keys(ClientFilter(ClientFilter.Kind.DEVICE, null)))
    }

    @Test
    fun clientKeysAreUniqueEvenWhenTheConsoleRepeatsOrOmitsIds() {
        val odd = listOf(
            client("same", "a"), client("same", "b"), client("same", "c"),
            client(null, "no id", mac = "02:00:00:00:00:01"), client(null, "no id", mac = "02:00:00:00:00:01"),
            client(null, null), client(null, null),
        )
        val rows = buildClientRows(odd, emptyMap(), ClientSort.NAME, ClientFilter(), 0L)
        assertEquals(7, rows.size)
        assertEquals(7, rows.map { it.key }.toSet().size)
        assertEquals("Unnamed client", rows.last().name)
    }

    @Test
    fun twoHundredClientsKeepStableKeysAcrossRefreshes() {
        val many = (1..200).map { client("id-$it", "Client ${"%03d".format(it)}", if (it % 3 == 0) ClientType.WIRED else ClientType.WIRELESS) }
        val first = buildClientRows(many, emptyMap(), ClientSort.NAME, ClientFilter(), 0L)
        val second = buildClientRows(many.shuffled(java.util.Random(7)), emptyMap(), ClientSort.NAME, ClientFilter(), 60_000L)
        assertEquals(200, first.size)
        assertEquals(first.map { it.key }, second.map { it.key })
        assertEquals("Client 001", first.first().name)
    }

    @Test
    fun showControlCyclesThroughTypesThenParentDevices() {
        val s = snapshot(
            devices = listOf(device("sw", "Rack Switch"), device("ap", "Hall AP"), device("idle", "Idle Switch")),
            clients = clients,
        )
        val options = clientFilterOptions(s)
        assertEquals(listOf("All", "Wireless", "Wired", "Hall AP", "Rack Switch"), options.map { it.label })
        var f = ClientFilter()
        val seen = (1..5).map { clientFilterLabel(f, options).also { f = nextClientFilter(f, options) } }
        assertEquals(listOf("All", "Wireless", "Wired", "Hall AP", "Rack Switch"), seen)
        assertEquals("wraps round", ClientFilter(), f)
        // A filter whose device has gone restarts at the beginning.
        val gone = ClientFilter(ClientFilter.Kind.DEVICE, "removed")
        assertEquals("All", clientFilterLabel(gone, options))
        assertEquals(ClientFilter(), nextClientFilter(gone, options))
        assertEquals(listOf("All", "Wireless", "Wired"), clientFilterOptions(null).map { it.label })
    }

    @Test
    fun sortControlCycles() {
        assertEquals(ClientSort.NEWEST, ClientSort.NAME.next())
        assertEquals(ClientSort.TYPE, ClientSort.NEWEST.next())
        assertEquals(ClientSort.NAME, ClientSort.TYPE.next())
    }

    // ---- trend ----

    @Test
    fun trendPeak() {
        assertNull(trendPeakBps(emptyList()))
        assertNull(trendPeakBps(listOf(RateSample(1, null, null))))
        assertEquals(900L, trendPeakBps(listOf(RateSample(1, 300, 900), RateSample(2, null, 100), RateSample(3, 500, null))))
    }
}
