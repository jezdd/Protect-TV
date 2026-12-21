package io.github.jezdd.protecttv

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.time.Instant
import javax.net.ssl.SSLHandshakeException

class NetworkMonitorTest {
    private val site = Fixtures.SITE
    private val base = "/v1/sites/$site"

    /** A few seconds after the heartbeats in the fixtures. */
    private var now = Instant.parse("2026-03-14T09:26:20Z").toEpochMilli()

    private fun console(): FakeTransport = FakeTransport().apply {
        ok("/v1/info", Fixtures.INFO)
        ok("/v1/sites", Fixtures.SITES)
        ok("$base/devices", Fixtures.DEVICES)
        ok("$base/devices/${Fixtures.SWITCH}", Fixtures.SWITCH_DETAIL)
        ok("$base/devices/${Fixtures.GATEWAY}", Fixtures.MODEM_DETAIL)
        ok("$base/devices/${Fixtures.MODEM}", Fixtures.MODEM_DETAIL)
        ok("$base/devices/${Fixtures.AP}", Fixtures.AP_DETAIL)
        ok("$base/devices/${Fixtures.SWITCH}/statistics/latest", Fixtures.SPARSE_STATS)
        ok("$base/devices/${Fixtures.GATEWAY}/statistics/latest", Fixtures.GATEWAY_STATS)
        ok("$base/devices/${Fixtures.MODEM}/statistics/latest", Fixtures.SPARSE_STATS)
        ok("$base/devices/${Fixtures.AP}/statistics/latest", Fixtures.AP_STATS)
        ok("$base/clients", Fixtures.CLIENTS)
        ok("$base/networks", Fixtures.NETWORKS)
        ok("$base/wifi/broadcasts", Fixtures.WIFI)
        ok("$base/wans", Fixtures.WANS)
        ok("/v1/pending-devices", Fixtures.PENDING)
    }

    private fun monitor(t: FakeTransport) = NetworkMonitor(NetworkApi(t, clock = { now }), clock = { now })

    @Test
    fun firstPassBuildsTheWholeSnapshot() = runBlocking {
        val t = console()
        val m = monitor(t)
        val progress = ArrayList<NetworkState>()
        val state = m.pollOnce { progress += it }
        m.close()

        assertSame(NetworkStatus.Ok, state.status)
        val snap = state.snapshot!!
        assertEquals("Default", snap.site.name)
        assertEquals(4, snap.devices.size)
        assertEquals(4, snap.clients.size)
        assertEquals(2, snap.networks!!.size)
        assertEquals(2, snap.wifi!!.size)
        assertEquals(2, snap.wans!!.size)
        assertEquals(1, snap.pendingCount)
        assertEquals("9.8.76", snap.applicationVersion)
        assertEquals(now, snap.fetchedAt)
        assertEquals("the gateway is found by model name", Fixtures.GATEWAY, snap.gatewayId)
        assertEquals("Test House", snap.gateway!!.name)
        assertEquals(17.25, snap.gateway!!.stats!!.cpuPct!!, 0.001)
        val switch = snap.devices.first { it.id == Fixtures.SWITCH }
        assertEquals(5, switch.ports.size)
        assertEquals(Fixtures.GATEWAY, switch.uplinkDeviceId)
        assertEquals(2, snap.clientCount(Fixtures.AP))
        assertEquals(1, snap.clientCount(Fixtures.SWITCH))
        assertEquals(listOf(RateSample(now, 27250, 18500)), state.trend)

        // Early state: devices and statistics, before the slower lists.
        assertEquals(1, progress.size)
        assertEquals(4, progress[0].snapshot!!.devices.size)
        assertNotNull(progress[0].snapshot!!.gateway!!.stats)
        assertNull(progress[0].snapshot!!.networks)

        // From the fixtures: slow port 1 and limited PoE on port 3 of the switch, and a pending device.
        assertEquals(
            setOf(IssueKind.PORT_SLOW, IssueKind.POE_LIMITED, IssueKind.PENDING_DEVICES),
            state.issues.map { it.kind }.toSet(),
        )
        assertTrue("at most three requests at a time, was ${t.maxInFlight.get()}", t.maxInFlight.get() in 2..3)
    }

    @Test
    fun cadenceDevicesEveryPassClientsEveryMinuteSlowListsEveryFiveMinutes() = runBlocking {
        val t = console()
        val m = monitor(t)
        val apDetail = "$base/devices/${Fixtures.AP}"
        m.pollOnce()
        assertEquals(1, t.count("$base/devices?"))
        assertEquals(1, t.count("$base/clients"))
        assertEquals(1, t.count("$base/networks"))
        assertEquals(1, t.count("/v1/sites?"))
        assertEquals(1, t.exact(apDetail))

        now += 30_000
        m.pollOnce()
        assertEquals(2, t.count("$base/devices?"))
        assertEquals(2, t.exact("$apDetail/statistics/latest"))
        assertEquals("clients not due yet", 1, t.count("$base/clients"))
        assertEquals(1, t.exact(apDetail))

        now += 30_000
        m.pollOnce()
        assertEquals(2, t.count("$base/clients"))
        assertEquals(2, t.count("/v1/pending-devices"))
        assertEquals("slow lists not due yet", 1, t.count("$base/networks"))
        assertEquals(1, t.exact(apDetail))

        now += 4 * 60_000
        val state = m.pollOnce()
        m.close()
        assertEquals(2, t.count("$base/networks"))
        assertEquals(2, t.count("$base/wifi/broadcasts"))
        assertEquals(2, t.count("$base/wans"))
        assertEquals(2, t.exact(apDetail))
        assertEquals(2, t.exact("/v1/info"))
        assertEquals("the site is only looked up once", 1, t.count("/v1/sites?"))
        assertEquals(4, state.trend.size)
        assertTrue(t.maxInFlight.get() <= 3)
    }

    @Test
    fun aNewDeviceGetsItsDetailsStraightAway() = runBlocking {
        val t = console()
        val m = monitor(t)
        m.pollOnce()
        val extra = """{"offset":0,"limit":200,"count":1,"totalCount":1,"data":[{"id":"new-device","name":"New AP","model":"U6 Lite","state":"ONLINE","features":["accessPoint"]}]}"""
        t.ok("$base/devices", extra)
        t.ok("$base/devices/new-device", Fixtures.AP_DETAIL)
        now += 30_000
        val state = m.pollOnce()
        m.close()
        assertEquals(1, t.exact("$base/devices/new-device"))
        assertEquals(3, state.snapshot!!.devices.single().radios.size)
        assertNull("no gateway among the devices any more", state.snapshot!!.gatewayId)
    }

    @Test
    fun noAccessWhenSitesAreRefused() = runBlocking {
        for (code in listOf(401, 403, 404)) {
            val t = console()
            t.status("/v1/sites", code)
            val m = monitor(t)
            val state = m.pollOnce()
            m.close()
            assertSame(NetworkStatus.NoAccess, state.status)
            assertNull(state.snapshot)
            assertEquals(1, t.calls.size)
        }
    }

    @Test
    fun failureBeforeAnyDataIsAnErrorWithSafeText() = runBlocking {
        val t = console()
        t.failWith = SocketTimeoutException("timeout talking to SECRET")
        val m = monitor(t)
        val state = m.pollOnce()
        m.close()
        assertEquals(NetworkStatus.Error(SafeErrors.TIMEOUT), state.status)
        assertNull(state.snapshot)
    }

    @Test
    fun failureAfterGoodDataIsStaleAndKeepsIt() = runBlocking {
        val t = console()
        val m = monitor(t)
        val good = m.pollOnce()
        now += 30_000
        t.status("$base/devices", 503)
        val stale = m.pollOnce()
        assertEquals(NetworkStatus.Stale(30, SafeErrors.SERVER_ERROR), stale.status)
        assertSame(good.snapshot, stale.snapshot)
        assertEquals(good.issues, stale.issues)
        assertEquals(1, stale.trend.size)
        now += 60_000
        assertEquals(NetworkStatus.Stale(90, SafeErrors.SERVER_ERROR), m.pollOnce().status)

        t.ok("$base/devices", Fixtures.DEVICES)
        now += 120_000
        val recovered = m.pollOnce()
        m.close()
        assertSame(NetworkStatus.Ok, recovered.status)
        assertEquals(now, recovered.snapshot!!.fetchedAt)
        assertEquals(2, recovered.trend.size)
    }

    @Test
    fun certificateChangePausesWithItsOwnStatus() = runBlocking {
        val t = console()
        val m = monitor(t)
        m.pollOnce()
        val change = ConsoleCertificateChangedException("192.0.2.1", 443, "a".repeat(64), "b".repeat(64))
        t.failWith = SSLHandshakeException("x").apply { initCause(change) }
        now += 30_000
        val state = m.pollOnce()
        m.close()
        assertSame(change, (state.status as NetworkStatus.CertificateChanged).change)
        assertNotNull("last good data is kept", state.snapshot)
        assertEquals(60_000L, NetworkMonitor.nextDelayMs(state.status, 0))
    }

    @Test
    fun olderConsoleWithoutTheNewListsStillWorks() = runBlocking {
        val t = console()
        for (path in listOf("$base/networks", "$base/wifi/broadcasts", "$base/wans", "/v1/pending-devices")) t.routes.remove(path) // -> 404
        val m = monitor(t)
        val state = m.pollOnce()
        m.close()
        assertSame(NetworkStatus.Ok, state.status)
        val snap = state.snapshot!!
        assertNull(snap.networks)
        assertNull(snap.wifi)
        assertNull(snap.wans)
        assertNull(snap.pendingCount)
        assertEquals(4, snap.devices.size)
        assertEquals(4, snap.clients.size)
    }

    @Test
    fun oneFailedStatisticsCallKeepsTheLastReadingForAWhile() = runBlocking {
        val t = console()
        val m = monitor(t)
        m.pollOnce()
        t.status("$base/devices/${Fixtures.AP}/statistics/latest", 500)
        now += 30_000
        val kept = m.pollOnce()
        assertSame(NetworkStatus.Ok, kept.status)
        assertNotNull(kept.snapshot!!.devices.first { it.id == Fixtures.AP }.stats)
        now += 4 * 60_000
        val dropped = m.pollOnce()
        m.close()
        assertNull(dropped.snapshot!!.devices.first { it.id == Fixtures.AP }.stats)
        assertNotNull(dropped.snapshot!!.gateway!!.stats)
    }

    @Test
    fun cpuIssueAppearsOnTheSecondHighReading() = runBlocking {
        val t = console()
        t.ok("$base/devices/${Fixtures.GATEWAY}/statistics/latest", """{"cpuUtilizationPct":91.0,"memoryUtilizationPct":50.0}""")
        val m = monitor(t)
        assertFalse(m.pollOnce().issues.any { it.kind == IssueKind.CPU_HIGH })
        now += 30_000
        val second = m.pollOnce()
        val issue = second.issues.single { it.kind == IssueKind.CPU_HIGH }
        assertEquals("Test House is busy (CPU 91%)", issue.message)
        assertEquals(Fixtures.GATEWAY, issue.deviceId)
        t.ok("$base/devices/${Fixtures.GATEWAY}/statistics/latest", Fixtures.GATEWAY_STATS)
        now += 30_000
        assertFalse(m.pollOnce().issues.any { it.kind == IssueKind.CPU_HIGH })
        m.close()
    }

    @Test
    fun trendHoldsSixtySamples() = runBlocking {
        val t = console()
        val m = monitor(t)
        var state = m.pollOnce()
        repeat(70) {
            now += 30_000
            state = m.pollOnce()
        }
        m.close()
        assertEquals(60, state.trend.size)
        assertEquals(now, state.trend.last().at)
        assertEquals(now - 59 * 30_000L, state.trend.first().at)
    }

    @Test
    fun consoleFollowsTheProtectNvrMac() = runBlocking {
        val t = console()
        val m = monitor(t)
        m.protectNvrMac = "020000000001" // the switch's MAC, in Protect's format
        val state = m.pollOnce()
        m.close()
        assertEquals(Fixtures.SWITCH, state.snapshot!!.consoleId)
        assertEquals(Fixtures.GATEWAY, state.snapshot!!.gatewayId)
    }

    @Test
    fun collectingTheStateStartsPolling() = runBlocking {
        val t = console()
        val m = monitor(t)
        assertSame(NetworkStatus.Loading, m.state.value.status)
        assertTrue("nothing is requested until someone collects", t.calls.isEmpty())
        val state = withTimeout(10_000) { m.state.first { it.status is NetworkStatus.Ok && it.snapshot?.networks != null } }
        m.close()
        assertEquals(4, state.snapshot!!.devices.size)
    }
}
