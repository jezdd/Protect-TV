package io.github.jezdd.protecttv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayableUrlTest {
    private val host = "192.0.2.1"

    @Test
    fun plainRtspByDefault() {
        assertEquals(
            "rtsp://192.0.2.1:7447/AbCdEf0123456789",
            buildPlayableUrl(host, "rtsps://192.0.2.1:7441/AbCdEf0123456789?enableSrtp", useRtsps = false),
        )
        assertEquals("rtsp://192.0.2.1:7447/AbCdEf0123456789", buildPlayableUrl(host, "rtsps://192.0.2.1/AbCdEf0123456789", false))
        assertEquals("rtsp://192.0.2.1:8554/x1", buildPlayableUrl(host, "rtsp://192.0.2.1:8554/x1", false))
    }

    @Test
    fun rtspsKeepsPortAndQuery() {
        assertEquals(
            "rtsps://192.0.2.1:7441/AbCdEf0123456789?enableSrtp",
            buildPlayableUrl(host, "rtsps://192.0.2.1:7441/AbCdEf0123456789?enableSrtp", useRtsps = true),
        )
        assertEquals("rtsps://192.0.2.1:7441/x1", buildPlayableUrl(host, "RTSPS://192.0.2.1/x1", true))
    }

    @Test
    fun hostAlwaysComesFromSettings() {
        // Whatever host the console (or an impostor) names, playback goes to the configured one.
        assertEquals("rtsp://192.0.2.1:7447/x1", buildPlayableUrl(host, "rtsps://evil.example:7441/x1", false))
        assertEquals("rtsps://192.0.2.1:7441/x1?a=b", buildPlayableUrl(host, "rtsps://evil.example:7441/x1?a=b", true))
        assertEquals("rtsp://console.example:7447/x1", buildPlayableUrl("https://Console.Example/", "rtsps://198.51.100.7:7441/x1", false))
    }

    @Test
    fun atSignCaseIsRejected() {
        // Old behaviour: "rtsp://192.0.2.1:7447" + "@evil.example/x" -> connects to evil.example.
        assertNull(buildPlayableUrl(host, "@evil.example/x", false))
        assertNull(buildPlayableUrl(host, "@evil.example/x", true))
        assertNull(buildPlayableUrl(host, "rtsps://user@evil.example/x", false))
        assertNull(buildPlayableUrl(host, "rtsps://user:pw@192.0.2.1:7441/x", true))
        assertNull(buildPlayableUrl(host, "rtsps://192.0.2.1:7441@evil.example/x", true))
    }

    @Test
    fun schemelessAndOtherSchemesAreRejected() {
        for (value in listOf(
            "192.0.2.1:7441/x1", "//192.0.2.1:7441/x1", "/x1", "x1", "evil.example/x",
            "http://192.0.2.1/x1", "https://192.0.2.1/x1", "file:///etc/hosts", "javascript:alert(1)",
            "rtsps:x1", "rtsps:/x1", "rtsps:///x1",
        )) {
            assertNull("should reject $value", buildPlayableUrl(host, value, false))
            assertNull("should reject $value", buildPlayableUrl(host, value, true))
        }
    }

    @Test
    fun missingPathAndGarbageAreRejected() {
        for (value in listOf(
            null, "", "   ", "null", "rtsps://192.0.2.1:7441", "rtsps://192.0.2.1:7441/", "rtsps://192.0.2.1:7441?x",
            "rtsps://192.0.2.1:7441/a b", "rtsps://192.0.2.1:7441/a\\b", "rtsps://192.0.2.1:7441/a\nb",
            "rtsps://192.0.2.1:7441/\u00e9", "rtsps://192.0.2.1:99999/x", "rtsps://[bad/x", "rtsps://" + "a".repeat(3000) + "/x",
        )) {
            assertNull("should reject $value", buildPlayableUrl(host, value, true))
        }
    }

    @Test
    fun invalidConfiguredHostGivesNothing() {
        assertNull(buildPlayableUrl("", "rtsps://192.0.2.1:7441/x1", false))
        assertNull(buildPlayableUrl("192.0.2.1@evil.example", "rtsps://192.0.2.1:7441/x1", false))
    }

    @Test
    fun streamListKeepsOnlyValidEntries() {
        val body = """{"high":"rtsps://192.0.2.1:7441/HighToken000?enableSrtp","medium":"@evil.example/x",
            "low":null,"package":"rtsps://192.0.2.1:7441/Pkg"}"""
        assertEquals(mapOf("high" to "rtsps://192.0.2.1:7441/HighToken000?enableSrtp"), parseStreamUrls(body, host))
        assertEquals(emptyMap<String, String>(), parseStreamUrls("{}", host))
        assertEquals(emptyMap<String, String>(), parseStreamUrls("""{"high":7,"medium":"","low":"192.0.2.1/x"}""", host))
    }

    @Test
    fun encryptedStreamsAlwaysUseTheRtspsPort() {
        // The port named in the console's reply never decides where an encrypted stream (and
        // with it a first-use certificate pin) goes.
        assertEquals("rtsps://192.0.2.1:7441/x1", buildPlayableUrl(host, "rtsps://192.0.2.1:9999/x1", useRtsps = true))
        assertEquals("rtsps://192.0.2.1:7441/x1?a=b", buildPlayableUrl(host, "rtsps://192.0.2.1:443/x1?a=b", useRtsps = true))
        assertEquals("rtsps://192.0.2.1:7441/x1", buildPlayableUrl(host, "rtsp://192.0.2.1:7447/x1", useRtsps = true))
    }

    @Test
    fun clientUsesItsConfiguredHost() {
        val api = ProtectApiClient("https://192.0.2.1:443/", "fake-key")
        assertEquals("192.0.2.1", api.host)
        assertEquals("rtsp://192.0.2.1:7447/x1", api.playableUrl("rtsps://203.0.113.9:7441/x1", useRtsps = false))
        assertNull(api.playableUrl("@evil.example/x", useRtsps = false))
        assertEquals("", ProtectApiClient("bad host", "fake-key").host)
    }
}
