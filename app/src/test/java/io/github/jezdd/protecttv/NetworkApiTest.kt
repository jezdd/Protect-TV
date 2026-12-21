package io.github.jezdd.protecttv

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException

/** Answers GETs from a table keyed by path (without the query string). Records what was asked. */
class FakeTransport : ConsoleTransport {
    val routes = HashMap<String, (query: String) -> HttpReply>()
    val calls: MutableList<String> = java.util.Collections.synchronizedList(ArrayList<String>())
    var failWith: Throwable? = null
    var serverTimeMs: Long? = null
    private val inFlight = AtomicInteger()
    val maxInFlight = AtomicInteger()

    fun ok(path: String, body: String) {
        routes[path] = { HttpReply(200, body, serverTimeMs) }
    }

    fun status(path: String, code: Int) {
        routes[path] = { HttpReply(code, """{"statusCode":$code,"message":"SECRET server text"}""") }
    }

    override suspend fun get(path: String): HttpReply {
        calls += path
        val current = inFlight.incrementAndGet()
        maxInFlight.updateAndGet { maxOf(it, current) }
        try {
            delay(5) // lets concurrent callers overlap
            failWith?.let { throw it }
            val route = routes[path.substringBefore('?')] ?: return HttpReply(404, "")
            return route(path.substringAfter('?', ""))
        } finally {
            inFlight.decrementAndGet()
        }
    }

    /** Calls whose path (with query) starts with [prefix]. */
    fun count(prefix: String): Int = synchronized(calls) { calls.count { it.startsWith(prefix) } }

    /** Calls to exactly [path]. */
    fun exact(path: String): Int = synchronized(calls) { calls.count { it == path } }
}

class NetworkApiTest {
    private val site = Fixtures.SITE
    private val base = "/v1/sites/$site"

    private fun devicePage(from: Int, count: Int, total: Int): String {
        val items = (from until from + count).joinToString(",") {
            """{"id":"dev-$it","name":"Device $it","model":"U6 Lite","state":"ONLINE","features":["accessPoint"]}"""
        }
        return """{"offset":$from,"limit":200,"count":$count,"totalCount":$total,"data":[$items]}"""
    }

    @Test
    fun readsEveryEndpoint() = runBlocking {
        val t = FakeTransport()
        t.serverTimeMs = 777L
        t.ok("/v1/info", Fixtures.INFO)
        t.ok("/v1/sites", Fixtures.SITES)
        t.ok("$base/devices", Fixtures.DEVICES)
        t.ok("$base/devices/${Fixtures.SWITCH}", Fixtures.SWITCH_DETAIL)
        t.ok("$base/devices/${Fixtures.AP}/statistics/latest", Fixtures.AP_STATS)
        t.ok("$base/clients", Fixtures.CLIENTS)
        t.ok("$base/networks", Fixtures.NETWORKS)
        t.ok("$base/wifi/broadcasts", Fixtures.WIFI)
        t.ok("$base/wans", Fixtures.WANS)
        t.ok("/v1/pending-devices", Fixtures.PENDING)
        val api = NetworkApi(t)

        assertEquals("9.8.76", api.fetchInfo().valueOrNull()!!.applicationVersion)
        assertEquals(site, api.fetchSites().valueOrNull()!!.single().id)
        assertEquals(4, api.fetchDevices(site).valueOrNull()!!.size)
        assertEquals(5, api.fetchDevice(site, Fixtures.SWITCH).valueOrNull()!!.ports!!.size)
        val stats = api.fetchDeviceStats(site, Fixtures.AP).valueOrNull()!!
        assertEquals(3, stats.radios.size)
        assertEquals("stamped with the console's clock", 777L, stats.fetchedAt)
        assertEquals(4, api.fetchClients(site).valueOrNull()!!.size)
        assertEquals(2, api.fetchNetworks(site).valueOrNull()!!.size)
        assertEquals(2, api.fetchWifi(site).valueOrNull()!!.size)
        assertEquals(2, api.fetchWans(site).valueOrNull()!!.size)
        assertEquals(1, api.fetchPendingDevices().valueOrNull()!!.size)

        assertEquals(1, t.exact("$base/devices?limit=200&offset=0"))
        assertEquals(1, t.exact("/v1/pending-devices?limit=200&offset=0"))
        assertEquals(1, t.exact("$base/devices/${Fixtures.AP}/statistics/latest"))
        assertEquals(1, t.exact("/v1/info"))
    }

    @Test
    fun statsFallBackToTheLocalClock() = runBlocking {
        val t = FakeTransport()
        t.ok("$base/devices/${Fixtures.AP}/statistics/latest", Fixtures.AP_STATS)
        val stats = NetworkApi(t, clock = { 4242L }).fetchDeviceStats(site, Fixtures.AP).valueOrNull()!!
        assertEquals(4242L, stats.fetchedAt)
    }

    @Test
    fun paginatesUntilTotalCount() = runBlocking {
        val t = FakeTransport()
        t.routes["$base/devices"] = { query ->
            when (query) {
                "limit=200&offset=0" -> HttpReply(200, devicePage(0, 200, 250))
                "limit=200&offset=200" -> HttpReply(200, devicePage(200, 50, 250))
                else -> HttpReply(500, "")
            }
        }
        val devices = NetworkApi(t).fetchDevices(site).valueOrNull()!!
        assertEquals(250, devices.size)
        assertEquals("dev-0", devices.first().id)
        assertEquals("dev-249", devices.last().id)
        assertEquals(listOf("$base/devices?limit=200&offset=0", "$base/devices?limit=200&offset=200"), t.calls.toList())
    }

    @Test
    fun aFailedSecondPageFailsTheWholeRead() = runBlocking {
        val t = FakeTransport()
        t.routes["$base/devices"] = { query ->
            if (query.endsWith("offset=0")) HttpReply(200, devicePage(0, 200, 250)) else HttpReply(503, "")
        }
        val r = NetworkApi(t).fetchDevices(site)
        assertEquals(503, (r as NetResult.Failure).httpCode)
    }

    @Test
    fun paginationStopsOnAnEmptyPageAndIsBounded() = runBlocking {
        val lying = FakeTransport()
        lying.routes["$base/clients"] = { query ->
            if (query.endsWith("offset=0")) HttpReply(200, """{"count":1,"totalCount":999,"data":[{"id":"c1","type":"WIRED"}]}""")
            else HttpReply(200, """{"count":0,"totalCount":999,"data":[]}""")
        }
        assertEquals(1, NetworkApi(lying).fetchClients(site).valueOrNull()!!.size)
        assertEquals(2, lying.calls.size)

        val endless = FakeTransport()
        endless.routes["$base/clients"] = { HttpReply(200, """{"count":1,"totalCount":9999999,"data":[{"id":"c","type":"WIRED"}]}""") }
        assertEquals(NetworkApi.MAX_PAGES, NetworkApi(endless).fetchClients(site).valueOrNull()!!.size)
        assertEquals(NetworkApi.MAX_PAGES, endless.calls.size)
    }

    @Test
    fun emptyList() = runBlocking {
        val t = FakeTransport()
        t.ok("/v1/pending-devices", Fixtures.EMPTY_PAGE)
        assertEquals(NetResult.Ok(emptyList<NetPendingDevice>()), NetworkApi(t).fetchPendingDevices())
        assertEquals(1, t.calls.size)
    }

    @Test
    fun noAccessIsDistinctFromTransientFailure() = runBlocking {
        for (code in listOf(401, 403, 404)) {
            val t = FakeTransport()
            t.status("/v1/sites", code)
            assertEquals(NetResult.NoAccess(code), NetworkApi(t).fetchSites())
        }
        for (code in listOf(429, 500, 502, 503)) {
            val t = FakeTransport()
            t.status("/v1/sites", code)
            val r = NetworkApi(t).fetchSites() as NetResult.Failure
            assertEquals(code, r.httpCode)
            assertEquals(code, (r.error as ConsoleHttpException).code)
            // The reply body never reaches a message.
            assertFalse(r.userText.contains("SECRET"))
            assertFalse(r.error.message.orEmpty().contains("SECRET"))
        }
        val timeout = FakeTransport().apply { failWith = SocketTimeoutException("timeout") }
        val r = NetworkApi(timeout).fetchSites() as NetResult.Failure
        assertEquals(SafeErrors.TIMEOUT, r.userText)
        assertNull(r.httpCode)
    }

    @Test
    fun notFoundBelowASiteMeansUnsupportedNotNoAccess() = runBlocking {
        val t = FakeTransport() // every unknown path answers 404
        val api = NetworkApi(t)
        assertEquals(NetResult.NotFound(404), api.fetchWans(site))
        assertEquals(NetResult.NotFound(404), api.fetchNetworks(site))
        assertEquals(NetResult.NotFound(404), api.fetchPendingDevices())
        assertEquals(NetResult.NotFound(404), api.fetchDeviceStats(site, "gone-device"))
        assertEquals(NetResult.NoAccess(404), api.fetchInfo())
        t.status("$base/wifi/broadcasts", 403)
        assertEquals(NetResult.NoAccess(403), api.fetchWifi(site))
    }

    @Test
    fun unreadableReplyIsAFailure() = runBlocking {
        val t = FakeTransport()
        t.ok("/v1/sites", "<html>Sign in</html>")
        val r = NetworkApi(t).fetchSites() as NetResult.Failure
        assertEquals(SafeErrors.BAD_REPLY, r.userText)
    }

    @Test
    fun certificateChangeIsItsOwnResult() = runBlocking {
        val change = ConsoleCertificateChangedException("192.0.2.1", 443, "a".repeat(64), "b".repeat(64))
        val t = FakeTransport().apply { failWith = SSLHandshakeException("x").apply { initCause(change) } }
        val r = NetworkApi(t).fetchSites()
        assertSame(change, (r as NetResult.CertificateChanged).change)
    }

    @Test
    fun unsafeIdsAreNeverPutInAPath() = runBlocking {
        val t = FakeTransport()
        val api = NetworkApi(t)
        for (bad in listOf("../../../proxy/protect", "a/b", "x?y=1", "", "a b", "a%2Fb")) {
            assertTrue(api.fetchDevices(bad) is NetResult.Failure)
            assertTrue(api.fetchDevice(site, bad) is NetResult.Failure)
            assertTrue(api.fetchDeviceStats(bad, "ok") is NetResult.Failure)
            assertTrue(api.fetchClients(bad) is NetResult.Failure)
        }
        assertTrue("nothing was requested", t.calls.isEmpty())
    }

    @Test
    fun otherIoErrorsAreFailures() = runBlocking {
        val t = FakeTransport().apply { failWith = IOException("connection reset SECRET") }
        val r = NetworkApi(t).fetchDevices(site) as NetResult.Failure
        assertEquals(SafeErrors.NETWORK, r.userText)
    }
}
