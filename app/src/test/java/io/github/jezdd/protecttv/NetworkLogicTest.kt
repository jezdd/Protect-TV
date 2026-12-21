package io.github.jezdd.protecttv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkLogicTest {

    private fun device(id: String?, model: String? = "USW", mac: String? = null, gateway: Boolean = false, name: String? = id) =
        NetDevice(id, name, model, mac, null, DeviceState.ONLINE, null, false, true, DeviceFeatures(gateway = gateway))

    // ---- gateway selection ----

    @Test
    fun gatewayByFeatureWinsOverModelAndMac() {
        val devices = listOf(
            device("sw"), device("udm", model = "UDM SE", mac = "02:00:00:00:00:02"), device("gw", model = "Mystery Box", gateway = true),
        )
        assertEquals("gw", selectGateway(devices, "020000000002")!!.id)
    }

    @Test
    fun gatewayByModelWhenNoFeatureSaysSo() {
        // A console can list its gateway with only "switching": fall back to the model name.
        val devices = listOf(device("sw", model = "USW 24 PoE"), device("ap", model = "U6 Lite"), device("udm", model = "UDM SE"))
        assertEquals("udm", selectGateway(devices, null)!!.id)
        for (model in listOf("Dream Machine Pro", "Dream Router 7", "Cloud Gateway Ultra", "UCG-Max", "UXG-Lite", "UDR", "udm se")) {
            assertEquals(model, "x", selectGateway(listOf(device("sw"), device("x", model = model)), null)!!.id)
        }
    }

    @Test
    fun routingModelsBeatApplicationOnlyConsoles() {
        val devices = listOf(device("nvr", model = "UNVR Pro"), device("uxg", model = "UXG-Pro"))
        assertEquals("uxg", selectGateway(devices, null)!!.id)
        assertEquals("nvr", selectGateway(listOf(device("sw"), device("nvr", model = "UNVR Pro")), null)!!.id)
        assertEquals("ck", selectGateway(listOf(device("ck", model = "Cloud Key Gen2 Plus")), null)!!.id)
    }

    @Test
    fun gatewayByNvrMacAsLastResort() {
        val devices = listOf(device("sw", mac = "02:00:00:00:00:01"), device("box", model = "Some Appliance", mac = "02:00:00:AA:bb:02"))
        assertEquals("box", selectGateway(devices, "020000AABB02")!!.id)
        assertEquals("box", selectGateway(devices, "02-00-00-aa-bb-02")!!.id)
        assertNull(selectGateway(devices, "020000000099"))
        assertNull(selectGateway(devices, null))
        assertNull(selectGateway(emptyList(), "020000000001"))
    }

    @Test
    fun consoleIsTheNvrMacDeviceElseTheGateway() {
        val devices = listOf(device("udm", model = "UDM SE", mac = "02:00:00:00:00:02"), device("nvr", model = "UNVR", mac = "02:00:00:00:00:09"))
        assertEquals("nvr", selectConsole(devices, "020000000009")!!.id)
        assertEquals("udm", selectConsole(devices, null)!!.id)
        assertEquals("udm", selectConsole(devices, "0200000000FF")!!.id)
    }

    @Test
    fun macNormalising() {
        assertEquals("020000aabb02", normalizeMac("02:00:00:AA:BB:02"))
        assertEquals("020000aabb02", normalizeMac("020000AABB02"))
        assertNull(normalizeMac(null))
        assertNull(normalizeMac("::"))
    }

    // ---- issue derivation ----

    private val t0 = 1_800_000_000_000L
    private val site = NetSite("s1", "Default", "default")

    private fun stats(
        cpu: Double? = 10.0, mem: Double? = 20.0, nextHeartbeatAt: Long? = t0 + 10_000, fetchedAt: Long? = t0,
        radios: List<NetRadioStats> = emptyList(),
    ) = NetDeviceStats(1000, cpu, mem, null, null, null, null, null, t0 - 20_000, nextHeartbeatAt, radios, fetchedAt)

    private fun snapshot(vararg devices: DeviceStatus, pending: Int? = 0) =
        NetworkSnapshot(site, devices.toList(), emptyList(), null, null, null, pending, fetchedAt = t0)

    private fun entry(
        id: String = "d1", name: String = "Garage AP", state: DeviceState = DeviceState.ONLINE,
        updatable: Boolean? = false, supported: Boolean? = true, stats: NetDeviceStats? = stats(), ports: List<NetPort>? = null,
    ): DeviceStatus {
        val d = NetDevice(id, name, "U6 Lite", null, null, state, "1.0", updatable, supported, DeviceFeatures())
        return DeviceStatus(d, d.copy(ports = ports), stats)
    }

    private fun kinds(issues: List<HealthIssue>) = issues.map { it.kind }

    @Test
    fun healthyNetworkHasNoIssues() {
        assertEquals(emptyList<HealthIssue>(), deriveIssues(snapshot(entry(), entry(id = "d2", name = "Switch", stats = null))))
        assertEquals(emptyList<HealthIssue>(), deriveIssues(snapshot(pending = null)))
    }

    @Test
    fun deviceNotOnline() {
        val issues = deriveIssues(snapshot(entry(state = DeviceState.OFFLINE, stats = null)))
        assertEquals(listOf(HealthIssue(IssueSeverity.CRITICAL, IssueKind.DEVICE_NOT_ONLINE, "Garage AP is offline", "d1")), issues)
        val updating = deriveIssues(snapshot(entry(state = DeviceState.UPDATING))).single()
        assertEquals(IssueSeverity.WARNING, updating.severity)
        assertEquals("Garage AP is updating", updating.message)
        // A state this app has never heard of is "not online".
        val unknown = deriveIssues(snapshot(entry(state = DeviceState.UNKNOWN))).single()
        assertEquals(IssueSeverity.CRITICAL, unknown.severity)
        for (state in DeviceState.entries.filter { it != DeviceState.ONLINE }) {
            assertEquals(listOf(IssueKind.DEVICE_NOT_ONLINE), kinds(deriveIssues(snapshot(entry(state = state, stats = null)))))
        }
    }

    @Test
    fun lateHeartbeat() {
        val threeMin = 3 * 60_000L
        assertTrue(deriveIssues(snapshot(entry(stats = stats(nextHeartbeatAt = t0 - threeMin)))).isEmpty())
        val late = deriveIssues(snapshot(entry(stats = stats(nextHeartbeatAt = t0 - threeMin - 61_000)))).single()
        assertEquals(IssueKind.HEARTBEAT_LATE, late.kind)
        assertEquals(IssueSeverity.WARNING, late.severity)
        assertEquals("Garage AP has not reported for 4 min", late.message)
        // Judged by the reading's own (console) time, so a wrong TV clock doesn't raise a false alarm.
        val reading = stats(nextHeartbeatAt = t0 + 10_000, fetchedAt = t0)
        val tvClockTenMinutesFast = snapshot(entry(stats = reading)).copy(fetchedAt = t0 + 600_000)
        assertTrue(deriveIssues(tvClockTenMinutesFast).isEmpty())
        // No console time: fall back to when the snapshot was read.
        val noServerTime = snapshot(entry(stats = stats(nextHeartbeatAt = t0 - 4 * 60_000L, fetchedAt = null)))
        assertEquals(listOf(IssueKind.HEARTBEAT_LATE), kinds(deriveIssues(noServerTime)))
        assertTrue(deriveIssues(snapshot(entry(stats = stats(nextHeartbeatAt = null)))).isEmpty())
    }

    @Test
    fun firmwareSupportAndPending() {
        val issues = deriveIssues(snapshot(entry(updatable = true, supported = false), pending = 2))
        assertEquals(listOf(IssueKind.UNSUPPORTED, IssueKind.PENDING_DEVICES, IssueKind.FIRMWARE_UPDATE), kinds(issues))
        assertEquals(listOf(IssueSeverity.WARNING, IssueSeverity.INFO, IssueSeverity.INFO), issues.map { it.severity })
        assertEquals("Garage AP is no longer supported", issues[0].message)
        assertEquals("2 devices are waiting to be adopted", issues[1].message)
        assertEquals("Garage AP has a firmware update available", issues[2].message)
        assertEquals("1 device is waiting to be adopted", deriveIssues(snapshot(pending = 1)).single().message)
        // Unknown (missing) flags are not problems.
        assertTrue(deriveIssues(snapshot(entry(updatable = null, supported = null))).isEmpty())
    }

    @Test
    fun cpuNeedsTwoHighSamplesInARow() {
        val busy = snapshot(entry(stats = stats(cpu = 93.4)))
        assertTrue(deriveIssues(busy).isEmpty())
        assertTrue(deriveIssues(busy, mapOf("d1" to 1)).isEmpty())
        val issue = deriveIssues(busy, mapOf("d1" to 2)).single()
        assertEquals(IssueKind.CPU_HIGH, issue.kind)
        assertEquals("Garage AP is busy (CPU 93%)", issue.message)

        var streaks = emptyMap<String, Int>()
        streaks = updateCpuStreaks(streaks, mapOf("d1" to stats(cpu = 85.0), "d2" to stats(cpu = 20.0)))
        assertEquals(mapOf("d1" to 1, "d2" to 0), streaks)
        streaks = updateCpuStreaks(streaks, mapOf("d1" to stats(cpu = 99.0)))
        assertEquals(2, streaks["d1"])
        assertEquals("a device with no new reading keeps its count", 0, streaks["d2"])
        streaks = updateCpuStreaks(streaks, mapOf("d1" to stats(cpu = 84.9)))
        assertEquals(0, streaks["d1"])
        streaks = updateCpuStreaks(mapOf("d1" to 5), mapOf("d1" to stats(cpu = null)))
        assertEquals(0, streaks["d1"])
    }

    @Test
    fun memoryAndRadioRetries() {
        assertTrue(deriveIssues(snapshot(entry(stats = stats(mem = 89.9)))).isEmpty())
        assertEquals("Garage AP memory is 90% full", deriveIssues(snapshot(entry(stats = stats(mem = 90.0)))).single().message)
        val radios = listOf(NetRadioStats(2.4, 24.9), NetRadioStats(5.0, 25.0), NetRadioStats(null, 39.6), NetRadioStats(6.0, null))
        val issues = deriveIssues(snapshot(entry(stats = stats(radios = radios))))
        assertEquals(listOf(IssueKind.RADIO_RETRIES, IssueKind.RADIO_RETRIES), kinds(issues))
        assertEquals("Garage AP 5 GHz Wi-Fi retries are high (25%)", issues[0].message)
        assertEquals("Garage AP Wi-Fi retries are high (40%)", issues[1].message)
    }

    private fun port(idx: Int, state: LinkState, max: Int?, speed: Int?, poe: PoeState? = null) =
        NetPort(idx, state, "RJ45", max, speed, poe?.let { NetPoe("802.3at", true, it) })

    @Test
    fun slowPorts() {
        assertTrue(isSlowPort(port(1, LinkState.UP, 1000, 100)))
        assertTrue(isSlowPort(port(1, LinkState.UP, 1000, 10)))
        assertTrue(isSlowPort(port(1, LinkState.UP, 2500, 100)))
        assertTrue(isSlowPort(port(1, LinkState.UP, 10000, 1000)))
        assertFalse(isSlowPort(port(1, LinkState.UP, 1000, 1000)))
        assertFalse(isSlowPort(port(1, LinkState.UP, 2500, 1000)))
        assertFalse("a 100 Mbps port can't do better", isSlowPort(port(1, LinkState.UP, 100, 10)))
        assertFalse("ports that are down report a placeholder speed", isSlowPort(port(1, LinkState.DOWN, 1000, 10)))
        assertFalse(isSlowPort(port(1, LinkState.UNKNOWN, 1000, 10)))
        assertFalse(isSlowPort(port(1, LinkState.UP, 1000, null)))
        assertFalse(isSlowPort(port(1, LinkState.UP, null, 100)))

        val one = deriveIssues(
            snapshot(entry(name = "Rack Switch", ports = listOf(port(3, LinkState.UP, 1000, 100), port(4, LinkState.UP, 1000, 1000))))
        ).single()
        assertEquals(HealthIssue(IssueSeverity.INFO, IssueKind.PORT_SLOW, "Rack Switch port 3 is linked at 100 Mbps", "d1"), one)
        val many = (1..6).map { port(it, LinkState.UP, 1000, 100) }
        assertEquals(
            "Rack Switch ports 1, 2, 3, 4 and 2 more are linked at 100 Mbps",
            deriveIssues(snapshot(entry(name = "Rack Switch", ports = many))).single().message,
        )
        val mixed = listOf(port(1, LinkState.UP, 1000, 100), port(2, LinkState.UP, 10000, 1000))
        assertEquals(
            "Rack Switch ports 1 and 2 are linked at reduced speed",
            deriveIssues(snapshot(entry(name = "Rack Switch", ports = mixed))).single().message,
        )
    }

    @Test
    fun poeLimited() {
        val ports = listOf(
            port(1, LinkState.UP, 1000, 1000, PoeState.UP),
            port(5, LinkState.UP, 1000, 1000, PoeState.LIMITED),
            port(6, LinkState.DOWN, 1000, null, PoeState.DOWN),
        )
        val issue = deriveIssues(snapshot(entry(name = "Rack Switch", ports = ports))).single()
        assertEquals(HealthIssue(IssueSeverity.WARNING, IssueKind.POE_LIMITED, "Rack Switch port 5 is PoE power limited", "d1"), issue)
    }

    @Test
    fun issuesAreSortedMostSevereFirst() {
        val issues = deriveIssues(
            snapshot(
                entry(id = "a", name = "A", updatable = true),
                entry(id = "b", name = "B", stats = stats(mem = 95.0)),
                entry(id = "c", name = "C", state = DeviceState.OFFLINE, stats = null),
                pending = 1,
            )
        )
        assertEquals(listOf(IssueSeverity.CRITICAL, IssueSeverity.WARNING, IssueSeverity.INFO, IssueSeverity.INFO), issues.map { it.severity })
        assertEquals("C is offline", issues.first().message)
    }

    // ---- formatters ----

    @Test
    fun rates() {
        assertEquals("0 bps", formatRate(0))
        assertEquals("0 bps", formatRate(-5))
        assertEquals("999 bps", formatRate(999))
        assertEquals("1 kbps", formatRate(1_000))
        assertEquals("15 kbps", formatRate(14_600))
        assertEquals("172 kbps", formatRate(172_000))
        assertEquals("999 kbps", formatRate(999_499))
        assertEquals("1.0 Mbps", formatRate(999_500))
        assertEquals("1.2 Mbps", formatRate(1_200_000))
        assertEquals("45.3 Mbps", formatRate(45_250_001))
        assertEquals("250 Mbps", formatRate(250_000_000))
        assertEquals("1.00 Gbps", formatRate(999_600_000))
        assertEquals("1.05 Gbps", formatRate(1_050_000_000))
        assertEquals("10.00 Gbps", formatRate(10_000_000_000))
    }

    @Test
    fun formattingIgnoresTheDeviceLocale() {
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("1.2 Mbps", formatRate(1_200_000))
            assertEquals("1.05 Gbps", formatRate(1_050_000_000))
            assertEquals("2.5 Gbps", formatLinkSpeed(2500))
            assertEquals("2.4 GHz", formatBand(2.4))
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun linkSpeedsAndBands() {
        assertEquals("10 Mbps", formatLinkSpeed(10))
        assertEquals("100 Mbps", formatLinkSpeed(100))
        assertEquals("1 Gbps", formatLinkSpeed(1000))
        assertEquals("2.5 Gbps", formatLinkSpeed(2500))
        assertEquals("10 Gbps", formatLinkSpeed(10000))
        assertEquals("5 GHz", formatBand(5.0))
        assertEquals("6 GHz", formatBand(6.0))
        assertEquals("2.4 GHz", formatBand(2.4))
    }

    @Test
    fun uptimeAndDuration() {
        assertEquals("0m", formatUptime(0))
        assertEquals("0m", formatUptime(-10))
        assertEquals("7m", formatUptime(7 * 60 + 59))
        assertEquals("5h 12m", formatUptime(5 * 3600 + 12 * 60))
        assertEquals("2d 13h", formatUptime(2 * 86_400 + 13 * 3600 + 40 * 60))
        assertEquals("26d 11h", formatUptime(2_288_870))

        assertEquals("just now", formatDuration(t0, t0 + 59_000))
        assertEquals("just now", formatDuration(t0 + 5_000, t0)) // clock skew: never negative
        assertEquals("1m", formatDuration(t0, t0 + 60_000))
        assertEquals("3h 0m", formatDuration(t0, t0 + 3 * 3_600_000L))
        assertEquals("23d 3h", formatDuration(t0, t0 + 23 * 86_400_000L + 3 * 3_600_000L + 1))
    }

    // ---- ring buffer ----

    @Test
    fun ringBufferKeepsTheNewest() {
        val ring = RingBuffer<Int>(3)
        assertEquals(emptyList<Int>(), ring.toList())
        ring.add(1)
        ring.add(2)
        assertEquals(listOf(1, 2), ring.toList())
        assertEquals(2, ring.size)
        ring.add(3)
        ring.add(4)
        ring.add(5)
        assertEquals(listOf(3, 4, 5), ring.toList())
        assertEquals(3, ring.size)
        for (i in 6..20) ring.add(i)
        assertEquals(listOf(18, 19, 20), ring.toList())
        ring.clear()
        assertEquals(0, ring.size)
        ring.add(7)
        assertEquals(listOf(7), ring.toList())
    }

    @Test
    fun ringBufferOfSixtySamples() {
        val ring = RingBuffer<RateSample>(NetworkMonitor.TREND_SAMPLES)
        for (i in 0 until 100) ring.add(RateSample(i * 30_000L, i.toLong(), null))
        val list = ring.toList()
        assertEquals(60, list.size)
        assertEquals(40L, list.first().rxBps)
        assertEquals(99L, list.last().rxBps)
        assertEquals("thirty minutes end to end", 59 * 30_000L, list.last().at - list.first().at)
    }

    @Test(expected = IllegalArgumentException::class)
    fun ringBufferNeedsRoom() {
        RingBuffer<Int>(0)
    }

    // ---- settings ----

    @Test
    fun startScreenAndDefaults() {
        assertEquals(StartScreen.CAMERAS, StartScreen.fromStored(null))
        assertEquals(StartScreen.CAMERAS, StartScreen.fromStored("SOMETHING_ELSE"))
        assertEquals(StartScreen.WALL, StartScreen.fromStored("WALL"))
        assertEquals(StartScreen.NETWORK, StartScreen.fromStored("NETWORK"))
        val defaults = AppSettings()
        assertTrue(defaults.showNetwork)
        assertEquals(StartScreen.CAMERAS, defaults.startScreen)
        assertFalse(defaults.isConfigured)
    }

    // ---- backoff ----

    @Test
    fun backoffDoublesAndIsCapped() {
        assertEquals(30_000L, NetworkMonitor.backoffMs(0))
        assertEquals(60_000L, NetworkMonitor.backoffMs(1))
        assertEquals(120_000L, NetworkMonitor.backoffMs(2))
        assertEquals(240_000L, NetworkMonitor.backoffMs(3))
        assertEquals(300_000L, NetworkMonitor.backoffMs(4))
        assertEquals(300_000L, NetworkMonitor.backoffMs(1000))
        assertEquals(30_000L, NetworkMonitor.nextDelayMs(NetworkStatus.Ok, 0))
        assertEquals(120_000L, NetworkMonitor.nextDelayMs(NetworkStatus.Stale(90, "x"), 2))
        assertEquals(60_000L, NetworkMonitor.nextDelayMs(NetworkStatus.Error("x"), 1))
        assertEquals(600_000L, NetworkMonitor.nextDelayMs(NetworkStatus.NoAccess, 0))
    }
}
