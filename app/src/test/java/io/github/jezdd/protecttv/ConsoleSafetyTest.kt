package io.github.jezdd.protecttv

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

// Many cases come from christopher-nance's tests (github.com/jezdd/Protect-TV, pull request 1).
// Addresses are documentation ranges (192.0.2.0/24, *.example) unless noted; keys are made up.
class ConsoleSafetyTest {
    private val host = "192.0.2.1"

    // ---- console address ----

    @Test
    fun `usual ways of typing the address work`() {
        val accepted = mapOf(
            "192.168.1.1" to "192.168.1.1", "  192.0.2.1 " to host, "https://192.0.2.1" to host, "HTTP://192.0.2.1/" to host,
            "https://192.0.2.1:443/protect/dashboard" to host, "192.0.2.1:8443" to host,
            "unifi" to "unifi", "unifi.local" to "unifi.local", "Console.Example" to "console.example",
            "my-console.home.example" to "my-console.home.example", "my_console.local" to "my_console.local",
        )
        for ((typed, expected) in accepted) assertEquals(typed, expected, ConsoleInput.validateHost(typed).value)
        assertEquals(AppSettings.DEFAULT_HOST, ConsoleInput.validateHost(AppSettings.DEFAULT_HOST).value)
    }

    @Test
    fun `typos and hostile addresses are refused`() {
        val refused = listOf(
            "", "   ", "192.168.1", "192.168.1.999", "192.0.2.1.5", "3232235777", "017.0.0.1", "192.168.1.", "192.168..1",
            "192.0.2.1@evil.example", "user:pass@192.0.2.1", "https://key@evil.example/", "192.0.2.1#x", "192.0.2.1?x=1",
            "192.0.2.1 evil.example", "192.0.2.1\nHost: evil.example", "192.0.2.1\\evil.example", "[2001:db8::1]", "2001:db8::1",
            "192.0.2.1:abc", "192.0.2.1:", "192.0.2.1:99999", "-bad.example", "evil.example%2f", "ftp://192.0.2.1", "https://",
        )
        for (typed in refused) {
            assertNull("should refuse: $typed", ConsoleInput.validateHost(typed).value)
            assertNotNull(ConsoleInput.validateHost(typed).error)
        }
    }

    // ---- API key ----

    @Test
    fun `key is trimmed and bad characters are refused without repeating the key`() {
        assertEquals("Abc-123_xyz.KEY~!", ConsoleInput.validateApiKey(" Abc-123_xyz.KEY~!\n").value)
        for (key in listOf("SECRET VALUE", "SECRET\tVALUE", "SECRET\nVALUE", "SECRETVALU\u00c9", "SECRET".repeat(100))) {
            val result = ConsoleInput.validateApiKey(key)
            assertNull(result.value)
            assertEquals(ConsoleInput.KEY_INVALID, result.error)
        }
        assertEquals(ConsoleInput.KEY_EMPTY, ConsoleInput.validateApiKey(" ").error)
    }

    // ---- read-only gate and redirects, against real local servers ----

    private fun MockWebServer.request() = Request.Builder().url(url("/cameras")).header("X-API-Key", "fake-key")
    private fun OkHttpClient.limitedTo(server: MockWebServer) = limitedToConsole(server.hostName, "http", server.port)

    private fun withServers(test: (console: MockWebServer, other: MockWebServer) -> Unit) =
        MockWebServer().use { console -> MockWebServer().use { other -> console.start(); other.start(); test(console, other) } }

    @Test
    fun `reads reach the console with the key`() = withServers { console, _ ->
        console.enqueue(MockResponse().setBody("ok"))
        OkHttpClient().limitedTo(console).newCall(console.request().build()).execute().use { assertEquals("ok", it.body?.string()) }
        assertEquals("fake-key", console.takeRequest().getHeader("X-API-Key"))
    }

    @Test
    fun `an ordinary client passes the key on when redirected`() = withServers { console, other ->
        // Shows the problem is real, so the next test means something.
        console.enqueue(MockResponse().setResponseCode(302).setHeader("Location", other.url("/steal")))
        other.enqueue(MockResponse())
        OkHttpClient().newCall(console.request().build()).execute().close()
        assertEquals("fake-key", other.takeRequest().getHeader("X-API-Key"))
    }

    @Test
    fun `redirects are not followed`() = withServers { console, other ->
        for (code in listOf(301, 302, 303, 307, 308)) {
            console.enqueue(MockResponse().setResponseCode(code).setHeader("Location", other.url("/steal")))
            OkHttpClient().limitedTo(console).newCall(console.request().build()).execute().use { assertEquals(code, it.code) }
        }
        assertEquals(5, console.requestCount)
        assertEquals(0, other.requestCount)
    }

    @Test
    fun `anything that would change the console is blocked before it is sent`() = withServers { console, _ ->
        val client = OkHttpClient().limitedTo(console)
        for (method in listOf("POST", "PUT", "PATCH", "DELETE")) {
            val request = console.request().method(method, "{}".toRequestBody()).build()
            assertThrows(method, ConsoleRequestBlockedException::class.java) { client.newCall(request).execute() }
        }
        assertEquals(0, console.requestCount)
    }

    @Test
    fun `other addresses are blocked before anything is sent`() = withServers { console, other ->
        assertThrows(ConsoleRequestBlockedException::class.java) {
            OkHttpClient().limitedTo(console).newCall(other.request().build()).execute()
        }
        // The app's real settings: HTTPS on port 443 only.
        val real = OkHttpClient().limitedToConsole(host)
        for (url in listOf("http://192.0.2.1/", "https://192.0.2.1:8443/", "https://192.0.2.10/", "https://evil.example/")) {
            assertThrows(url, ConsoleRequestBlockedException::class.java) { real.newCall(Request.Builder().url(url).build()).execute() }
        }
        assertThrows(ConsoleRequestBlockedException::class.java) {
            OkHttpClient().limitedToConsole("").newCall(Request.Builder().url("https://192.0.2.1/").build()).execute()
        }
        assertEquals(0, other.requestCount)
    }

    // ---- stream links ----

    @Test
    fun `normal stream links play as before`() {
        val link = "rtsps://192.0.2.1:7441/AbCdEf0123456789?enableSrtp"
        assertEquals("rtsp://192.0.2.1:7447/AbCdEf0123456789", buildPlayableUrl(host, link, useRtsps = false))
        assertEquals(link, buildPlayableUrl(host, link, useRtsps = true))
        assertEquals("rtsp://192.0.2.1:8554/x1", buildPlayableUrl(host, "rtsp://192.0.2.1:8554/x1", useRtsps = false))
        assertEquals("rtsps://192.0.2.1:7441/x1", buildPlayableUrl(host, "RTSPS://192.0.2.1/x1", useRtsps = true))
    }

    @Test
    fun `playback always goes to the console in the settings`() {
        assertEquals("rtsp://192.0.2.1:7447/x1", buildPlayableUrl(host, "rtsps://evil.example:7441/x1", useRtsps = false))
        val refused = listOf(
            null, "", "@evil.example/x", "rtsps://user@evil.example/x", "rtsps://192.0.2.1:7441@evil.example/x",
            "192.0.2.1:7441/x1", "/x1", "http://192.0.2.1/x1", "file:///etc/hosts", "rtsps:x1", "rtsps:///x1",
            "rtsps://192.0.2.1:7441", "rtsps://192.0.2.1:7441/", "rtsps://192.0.2.1:7441/a b", "rtsps://192.0.2.1:99999/x",
            "rtsps://" + "a".repeat(3000) + "/x",
        )
        for (link in refused) for (rtsps in listOf(true, false)) assertNull("should refuse: $link", buildPlayableUrl(host, link, rtsps))
        assertNull(buildPlayableUrl("", "rtsps://192.0.2.1:7441/x1", useRtsps = false))
    }

    private fun camera(json: String) =
        parseStreamLinks(json, host).let { ProtectCamera("1", "Cam", it.links, hasAudio = false, streamsChecked = it.complete) }

    @Test
    fun `a bad link is not reported as RTSP OFF`() {
        val bad = camera("""{"high":"@evil.example/x","medium":null,"low":null}""")
        assertNull(bad.liveStream)
        assertFalse(bad.rtspOff)
        assertFalse(camera("""{"high":"rtsps://192.0.2.1:7441/H","medium":"@evil.example/x"}""").highOnly)
    }

    @Test
    fun `streams that are off or on are still recognised`() {
        assertTrue(camera("""{"high":null,"medium":null,"low":null}""").rtspOff)
        assertTrue(camera("""{"high":"rtsps://192.0.2.1:7441/H?enableSrtp","medium":null,"low":null}""").highOnly)
        val both = camera("""{"high":"rtsps://192.0.2.1:7441/H?enableSrtp","medium":"rtsps://192.0.2.1:7441/M?enableSrtp"}""")
        assertFalse(both.rtspOff || both.highOnly)
        assertEquals("rtsps://192.0.2.1:7441/H?enableSrtp", both.liveStream)
        assertEquals("rtsps://192.0.2.1:7441/M?enableSrtp", both.gridStream(4))
    }
}
