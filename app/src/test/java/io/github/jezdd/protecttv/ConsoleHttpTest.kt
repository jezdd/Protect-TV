package io.github.jezdd.protecttv

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException

// All addresses are documentation ranges (192.0.2.0/24, example.*); all keys are made up.
class ConsoleHttpTest {

    // ---- host validator ----

    @Test
    fun hostAcceptsIpv4AndPlainNames() {
        assertEquals("192.0.2.1", ConsoleInput.validateHost("192.0.2.1").value)
        assertEquals("192.0.2.1", ConsoleInput.validateHost("  192.0.2.1 ").value)
        assertEquals("console.example", ConsoleInput.validateHost("Console.Example").value)
        assertEquals("unifi", ConsoleInput.validateHost("unifi").value)
        assertEquals("my-console.home.example", ConsoleInput.validateHost("my-console.home.example").value)
    }

    @Test
    fun hostStripsSchemePathAndPort() {
        assertEquals("192.0.2.1", ConsoleInput.validateHost("https://192.0.2.1").value)
        assertEquals("192.0.2.1", ConsoleInput.validateHost("HTTP://192.0.2.1/").value)
        assertEquals("192.0.2.1", ConsoleInput.validateHost("https://192.0.2.1:443/protect/dashboard").value)
        assertEquals("console.example", ConsoleInput.validateHost("console.example:8443").value)
    }

    @Test
    fun hostRejectsHostileInput() {
        val hostile = listOf(
            "", "   ",
            "192.0.2.1@evil.example", "user:pass@192.0.2.1", "https://key@evil.example/",
            "192.0.2.1#frag", "192.0.2.1?x=1", "192.0.2.1/path?x=1", "192.0.2.1/a#b",
            "192.0.2.1 evil.example", "192.0.2.1\tevil", "192.0.2.1\nHost: evil.example",
            "192.0.2.1\\evil.example", "evil.example\\@192.0.2.1",
            "[2001:db8::1]", "2001:db8::1", "192.0.2.1:abc", "192.0.2.1:", "192.0.2.1:99999", "192.0.2.1:80:80",
            "999.0.2.1", "192.0.2", "192.0.2.1.5", "3232235777", "0x7f.0.0.1", "017.0.0.1", "192.0.2.01",
            "-bad.example", "bad-.example", "a..example", ".example", "example.", "exa_mple.test",
            "evil.example%2f", "ex\u00e4mple.test", "ftp://192.0.2.1", "https://", "//192.0.2.1",
            "a".repeat(64) + ".example", ("a".repeat(60) + ".").repeat(5) + "example",
        )
        for (input in hostile) {
            val result = ConsoleInput.validateHost(input)
            assertNull("should reject: $input", result.value)
            assertNotNull(result.error)
            assertFalse(result.isValid)
        }
        assertEquals(ConsoleInput.HOST_EMPTY, ConsoleInput.validateHost(null).error)
    }

    // ---- API key validator ----

    @Test
    fun apiKeyAcceptsPrintableAscii() {
        assertEquals("Abc-123_xyz.KEY~!", ConsoleInput.validateApiKey("Abc-123_xyz.KEY~!").value)
        assertEquals("trimmed", ConsoleInput.validateApiKey("  trimmed\n").value)
    }

    @Test
    fun apiKeyRejectsWithoutEchoingIt() {
        val bad = listOf("has space", "tab\there", "line\nbreak", "caf\u00e9-key", "nul\u0000byte", "del\u007f", "k".repeat(600))
        for (key in bad) {
            val result = ConsoleInput.validateApiKey(key)
            assertNull(result.value)
            assertEquals(ConsoleInput.KEY_INVALID, result.error)
            assertFalse(result.error!!.contains(key))
        }
        assertEquals(ConsoleInput.KEY_EMPTY, ConsoleInput.validateApiKey("").error)
        assertEquals(ConsoleInput.KEY_EMPTY, ConsoleInput.validateApiKey(null).error)
    }

    @Test
    fun targetThrowsFixedMessageForBadSettings() {
        try {
            ConsoleHttp.target("192.0.2.1", "bad key SECRETVALUE")
            fail()
        } catch (e: ConsoleConfigException) {
            assertEquals(ConsoleInput.KEY_INVALID, e.userMessage)
            assertFalse(e.message!!.contains("SECRETVALUE"))
            assertFalse(SafeErrors.userText(e).contains("SECRETVALUE"))
        }
        try {
            ConsoleHttp.target("192.0.2.1@evil.example", "goodkey")
            fail()
        } catch (e: ConsoleConfigException) {
            assertEquals(ConsoleInput.HOST_INVALID, e.userMessage)
        }
    }

    @Test
    fun safePathIds() {
        assertTrue(ConsoleInput.isSafePathId("0f1e2d3c-4b5a-4978-8695-a4b3c2d1e0f9"))
        assertTrue(ConsoleInput.isSafePathId("0123456789abcdef01234567"))
        for (bad in listOf(null, "", "../x", "a/b", "a?b", "a b", "a%2f", "a#b", "x".repeat(65))) {
            assertFalse(ConsoleInput.isSafePathId(bad))
        }
    }

    // ---- request building and the GET-only / same-host guard ----

    @Test
    fun requestIsAGetToTheConfiguredHostWithTheKeyHeader() {
        val target = ConsoleHttp.target("192.0.2.1", "fake-key-123")
        val request = ConsoleHttp.request(target, "/proxy/network/integration/v1/sites?limit=200&offset=0", "application/json")
        assertEquals("GET", request.method)
        assertEquals("https", request.url.scheme)
        assertEquals("192.0.2.1", request.url.host)
        assertEquals(443, request.url.port)
        assertEquals("fake-key-123", request.header("X-API-Key"))
        assertEquals("/proxy/network/integration/v1/sites", request.url.encodedPath)
    }

    @Test
    fun requestRefusesPathsThatCouldChangeTheHost() {
        val target = ConsoleHttp.target("192.0.2.1", "fake-key-123")
        for (path in listOf("@evil.example/x", "//evil.example/x", "evil.example", ".evil.example/x", "/a b", "/a\\b", "/a#b")) {
            try {
                ConsoleHttp.request(target, path, "application/json")
                fail("should refuse $path")
            } catch (e: ConsoleRequestBlockedException) {
                // expected
            }
        }
    }

    @Test
    fun guardAllowsOnlyHttpsGetToTheConsole() {
        ConsoleGuardInterceptor.checkAllowed("GET", "https", "192.0.2.1", 443, "192.0.2.1")
        ConsoleGuardInterceptor.checkAllowed("GET", "https", "Console.Example", 443, "console.example")
        val blocked = listOf(
            listOf("POST", "https", "192.0.2.1", 443),
            listOf("PUT", "https", "192.0.2.1", 443),
            listOf("PATCH", "https", "192.0.2.1", 443),
            listOf("DELETE", "https", "192.0.2.1", 443),
            listOf("HEAD", "https", "192.0.2.1", 443),
            listOf("GET", "http", "192.0.2.1", 80),
            listOf("GET", "https", "192.0.2.1", 8443),
            listOf("GET", "https", "evil.example", 443),
            listOf("GET", "https", "192.0.2.10", 443),
        )
        for ((method, scheme, host, port) in blocked) {
            try {
                ConsoleGuardInterceptor.checkAllowed(method as String, scheme as String, host as String, port as Int, "192.0.2.1")
                fail("should block $method $scheme://$host:$port")
            } catch (e: ConsoleRequestBlockedException) {
                // expected
            }
        }
        try {
            ConsoleGuardInterceptor.checkAllowed("GET", "https", "", 443, "")
            fail()
        } catch (e: ConsoleRequestBlockedException) {
            // an unset host never matches
        }
    }

    @Test
    fun clientNeverFollowsRedirectsAndHasGenerousReadTimeout() {
        ConsoleHttp.usePinStore(InMemoryPinStore())
        val client = ConsoleHttp.client("192.0.2.1")
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertEquals(8_000, client.connectTimeoutMillis)
        assertEquals(45_000, client.readTimeoutMillis)
        assertTrue(client.interceptors.any { it is ConsoleGuardInterceptor })
        assertTrue(client.networkInterceptors.any { it is ConsoleGuardInterceptor })
        assertSame(client, ConsoleHttp.client("192.0.2.1"))
    }

    // ---- trust on first use ----

    private val fpA = Pins.sha256Hex("certificate A".toByteArray())
    private val fpB = Pins.sha256Hex("certificate B".toByteArray())

    @Test
    fun firstUsePinsThenMismatchThrows() {
        val store = InMemoryPinStore()
        var reported: ConsoleCertificateChangedException? = null
        val tm = PinningTrustManager("192.0.2.1", 443, store) { reported = it }
        assertNull(store.get(Pins.key("192.0.2.1", 443)))
        tm.check(fpA) // first use: recorded
        assertEquals(fpA, store.get(Pins.key("192.0.2.1", 443)))
        tm.check(fpA) // same certificate: accepted
        assertNull(reported)
        try {
            tm.check(fpB)
            fail()
        } catch (e: ConsoleCertificateChangedException) {
            assertEquals("192.0.2.1", e.host)
            assertEquals(443, e.port)
            assertEquals(fpA, e.expected)
            assertEquals(fpB, e.presented)
            assertSame(e, reported)
        }
        assertEquals("the pin is not replaced by a mismatch", fpA, store.get(Pins.key("192.0.2.1", 443)))
    }

    @Test
    fun pinsArePerHostAndPort() {
        val store = InMemoryPinStore()
        PinningTrustManager("192.0.2.1", 443, store).check(fpA)
        PinningTrustManager("192.0.2.1", 7441, store).check(fpB) // the stream port may differ
        PinningTrustManager("192.0.2.2", 443, store).check(fpB)
        assertEquals(setOf("192.0.2.1|443", "192.0.2.1|7441", "192.0.2.2|443"), store.keys())
    }

    @Test
    fun emptyChainAndClientAuthAreRejected() {
        val tm = PinningTrustManager("192.0.2.1", 443, InMemoryPinStore())
        try {
            tm.checkServerTrusted(arrayOf(), "RSA")
            fail()
        } catch (e: CertificateException) {
            // expected
        }
        try {
            tm.checkServerTrusted(null, "RSA")
            fail()
        } catch (e: CertificateException) {
            // expected
        }
        try {
            tm.checkClientTrusted(arrayOf(), "RSA")
            fail()
        } catch (e: CertificateException) {
            // expected
        }
    }

    @Test
    fun trustNewCertificateReplacesThePinAndForgetClearsIt() {
        val store = InMemoryPinStore()
        ConsoleHttp.usePinStore(store)
        assertNull(ConsoleHttp.pinnedFingerprint("192.0.2.1"))
        store.put(Pins.key("192.0.2.1", 443), fpA)
        store.put(Pins.key("192.0.2.1", 7441), fpA)
        store.put(Pins.key("192.0.2.2", 443), fpA)
        assertEquals(fpA, ConsoleHttp.pinnedFingerprint("https://192.0.2.1/"))

        ConsoleHttp.trustNewCertificate(ConsoleCertificateChangedException("192.0.2.1", 443, fpA, fpB))
        assertEquals(fpB, ConsoleHttp.pinnedFingerprint("192.0.2.1"))
        assertEquals(fpA, ConsoleHttp.pinnedFingerprint("192.0.2.1", 7441))

        ConsoleHttp.trustNewCertificate(ConsoleCertificateChangedException("192.0.2.1", 443, fpB, "not a fingerprint"))
        assertEquals(fpB, ConsoleHttp.pinnedFingerprint("192.0.2.1"))

        ConsoleHttp.forgetCertificate("192.0.2.1")
        assertNull(ConsoleHttp.pinnedFingerprint("192.0.2.1"))
        assertNull(ConsoleHttp.pinnedFingerprint("192.0.2.1", 7441))
        assertEquals("other consoles keep their pin", fpA, ConsoleHttp.pinnedFingerprint("192.0.2.2"))
    }

    // ---- the "certificate changed" alert ----

    private fun mismatch(host: String, port: Int): ConsoleCertificateChangedException {
        try {
            ConsoleHttp.trustManager(host, port).check(fpB)
        } catch (e: ConsoleCertificateChangedException) {
            return e
        }
        throw AssertionError("expected a mismatch")
    }

    @Test
    fun alertIsClearedWhenThePinnedCertificateIsPresentedAgain() {
        ConsoleHttp.usePinStore(InMemoryPinStore())
        ConsoleHttp.trustManager("192.0.2.1", 443).check(fpA) // first use
        ConsoleHttp.trustManager("192.0.2.1", 7441).check(fpA)
        assertNull(ConsoleHttp.certificateAlert.value)

        val change = mismatch("192.0.2.1", 443)
        assertSame(change, ConsoleHttp.certificateAlert.value)

        // The pinned certificate on another port or another console says nothing about this one.
        ConsoleHttp.trustManager("192.0.2.1", 7441).check(fpA)
        ConsoleHttp.trustManager("192.0.2.2", 443).check(fpA)
        assertSame(change, ConsoleHttp.certificateAlert.value)

        // The real console answers again: the alert must not linger and offer to replace a good pin.
        ConsoleHttp.trustManager("192.0.2.1", 443).check(fpA)
        assertNull(ConsoleHttp.certificateAlert.value)
        assertEquals("the pin was never touched", fpA, ConsoleHttp.pinnedFingerprint("192.0.2.1"))
    }

    @Test
    fun alertCanBeDismissedAndIsDroppedWhenTheAddressChanges() {
        ConsoleHttp.usePinStore(InMemoryPinStore())
        ConsoleHttp.trustManager("192.0.2.1", 443).check(fpA)
        val first = mismatch("192.0.2.1", 443)
        ConsoleHttp.dismissAlert(ConsoleCertificateChangedException("192.0.2.1", 443, fpA, fpB))
        assertSame("only the pending alert itself is dismissed", first, ConsoleHttp.certificateAlert.value)
        ConsoleHttp.dismissAlert(first)
        assertNull(ConsoleHttp.certificateAlert.value)

        val second = mismatch("192.0.2.1", 443)
        ConsoleHttp.retainAlertFor("https://192.0.2.1/")
        assertSame("same console: kept", second, ConsoleHttp.certificateAlert.value)
        ConsoleHttp.retainAlertFor("192.0.2.9")
        assertNull("another console: dropped", ConsoleHttp.certificateAlert.value)
        mismatch("192.0.2.1", 443)
        ConsoleHttp.retainAlertFor("not a host")
        assertNull(ConsoleHttp.certificateAlert.value)
        ConsoleHttp.usePinStore(InMemoryPinStore())
    }

    @Test
    fun alertOnlyCountsForItsOwnConsoleAndPort() {
        val web = ConsoleCertificateChangedException("192.0.2.1", 443, fpA, fpB)
        val stream = ConsoleCertificateChangedException("192.0.2.1", 7441, fpA, fpB)
        val odd = ConsoleCertificateChangedException("192.0.2.1", 8443, fpA, fpB)

        assertSame(web, consoleCertificateChange(web, "192.0.2.1", includeStream = false))
        assertSame(web, consoleCertificateChange(web, "https://192.0.2.1/", includeStream = true))
        assertNull(consoleCertificateChange(web, "192.0.2.2", includeStream = true))
        assertNull(consoleCertificateChange(web, "", includeStream = true))
        assertNull(consoleCertificateChange(null, "192.0.2.1", includeStream = true))
        assertNull("stream alerts don't concern snapshots", consoleCertificateChange(stream, "192.0.2.1", includeStream = false))
        assertSame(stream, consoleCertificateChange(stream, "192.0.2.1", includeStream = true))
        assertNull(consoleCertificateChange(odd, "192.0.2.1", includeStream = true))

        val rtsps = "rtsps://192.0.2.1:7441/AbCd?enableSrtp"
        assertSame(stream, streamCertificateChange(stream, "192.0.2.1", rtsps))
        assertSame("default port", stream, streamCertificateChange(stream, "192.0.2.1", "rtsps://192.0.2.1/AbCd"))
        assertNull("plain RTSP has no certificate", streamCertificateChange(stream, "192.0.2.1", "rtsp://192.0.2.1:7447/AbCd"))
        assertNull("plain RTSP, even on the alert's port", streamCertificateChange(stream, "192.0.2.1", "rtsp://192.0.2.1:7441/AbCd"))
        assertNull("an alert from the web port is not about the stream", streamCertificateChange(web, "192.0.2.1", rtsps))
        assertNull("another console", streamCertificateChange(stream, "192.0.2.2", "rtsps://192.0.2.2:7441/AbCd"))
        assertNull(streamCertificateChange(stream, "192.0.2.1", "rtsps://192.0.2.2:7441/AbCd"))
        assertNull(streamCertificateChange(stream, "192.0.2.1", null))
        assertNull(streamCertificateChange(stream, "192.0.2.1", "not a url"))
        assertNull(streamCertificateChange(null, "192.0.2.1", rtsps))
    }

    @Test
    fun streamPinsAreOnlyMadeForTheRtspsPort() {
        ConsoleHttp.usePinStore(InMemoryPinStore())
        assertNotNull(ConsoleHttp.rtspsSocketFactory("192.0.2.1", 7441))
        for (port in listOf(443, 7447, 8554, 0)) {
            try {
                ConsoleHttp.rtspsSocketFactory("192.0.2.1", port)
                fail("port $port")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
        try {
            ConsoleHttp.rtspsSocketFactory("bad host", 7441)
            fail()
        } catch (e: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun snapshotFailureRethrowsACertificateChangeAndHidesEverythingElse() {
        assertNull(snapshotFailure(IOException("timeout")))
        assertNull(snapshotFailure(ConsoleHttpException(503)))
        val change = ConsoleCertificateChangedException("192.0.2.1", 443, fpA, fpB)
        try {
            snapshotFailure(SSLHandshakeException("handshake failed").apply { initCause(change) })
            fail("a certificate change must not look like a missing picture")
        } catch (e: ConsoleCertificateChangedException) {
            assertSame(change, e)
        }
    }

    @Test
    fun certificateChangeIsFoundThroughWrapping() {
        val change = ConsoleCertificateChangedException("192.0.2.1", 443, fpA, fpB)
        val handshake = SSLHandshakeException("handshake failed").apply { initCause(change) }
        val wrapped = ProtectApiException(SafeErrors.TLS, IOException("outer", handshake))
        assertSame(change, findCertificateChange(wrapped))
        assertSame(change, findCertificateChange(change))
        val suppressed = IOException("route failed").apply { addSuppressed(handshake) }
        assertSame(change, findCertificateChange(suppressed))
        assertNull(findCertificateChange(IOException("x")))
        assertNull(findCertificateChange(null))
        assertEquals(SafeErrors.CERT_CHANGED, SafeErrors.userText(wrapped))
    }

    @Test
    fun fingerprintFormatting() {
        assertEquals(64, fpA.length)
        assertTrue(Pins.isFingerprint(fpA))
        assertFalse(Pins.isFingerprint(fpA.uppercase()))
        assertFalse(Pins.isFingerprint("abc"))
        val shown = Pins.display(fpA, groups = 4)
        assertEquals(fpA.substring(0, 8).uppercase().chunked(2).joinToString(":") + "\u2026", shown)
        assertEquals(32 * 2 + 31, Pins.display(fpA).length)
    }

    // ---- safe error text ----

    @Test
    fun userTextNeverContainsTheExceptionMessage() {
        val secret = "SECRET-KEY-VALUE rtsps://192.0.2.1:7441/tokenTOKEN"
        val errors: List<Throwable> = listOf(
            IOException(secret), RuntimeException(secret), IllegalArgumentException("Unexpected char in X-API-Key value: $secret"),
            UnknownHostException(secret), ConnectException(secret), SocketTimeoutException(secret),
            SSLHandshakeException(secret), JSONException(secret), ConsoleHttpException(500),
            IOException("outer $secret", RuntimeException(secret)),
        )
        for (e in errors) {
            val text = SafeErrors.userText(e)
            assertFalse(text.contains("SECRET"))
            assertFalse(text.contains("token"))
            assertFalse(SafeErrors.logText(e).contains("SECRET"))
        }
    }

    @Test
    fun userTextMapsKnownFailures() {
        assertEquals(SafeErrors.UNKNOWN_HOST, SafeErrors.userText(UnknownHostException("x")))
        assertEquals(SafeErrors.NO_CONNECTION, SafeErrors.userText(ConnectException("x")))
        assertEquals(SafeErrors.TIMEOUT, SafeErrors.userText(SocketTimeoutException("x")))
        assertEquals(SafeErrors.TLS, SafeErrors.userText(SSLHandshakeException("x")))
        assertEquals(SafeErrors.BAD_REPLY, SafeErrors.userText(JSONException("x")))
        assertEquals(SafeErrors.KEY_REJECTED, SafeErrors.userText(ConsoleHttpException(401)))
        assertEquals(SafeErrors.KEY_REJECTED, SafeErrors.userText(ConsoleHttpException(403)))
        assertEquals(SafeErrors.NOT_FOUND, SafeErrors.userText(ConsoleHttpException(404)))
        assertEquals(SafeErrors.BUSY, SafeErrors.userText(ConsoleHttpException(429)))
        assertEquals(SafeErrors.SERVER_ERROR, SafeErrors.userText(ConsoleHttpException(503)))
        assertEquals(SafeErrors.BLOCKED, SafeErrors.userText(ConsoleRequestBlockedException("x")))
        assertEquals(SafeErrors.NETWORK, SafeErrors.userText(IOException("x")))
        assertEquals(SafeErrors.GENERIC, SafeErrors.userText(IllegalStateException("x")))
        assertEquals(SafeErrors.GENERIC, SafeErrors.userText(null))
        assertEquals(SafeErrors.TIMEOUT, SafeErrors.userText(IOException("wrapped", SocketTimeoutException("x"))))
    }

    @Test
    fun logTextIsClassNamesAndStatusOnly() {
        assertEquals("ConsoleHttpException(HTTP 503)", SafeErrors.logText(ConsoleHttpException(503)))
        assertEquals(
            "ProtectApiException <- SSLHandshakeException",
            SafeErrors.logText(ProtectApiException(SafeErrors.TLS, SSLHandshakeException("details"))),
        )
        assertEquals("unknown", SafeErrors.logText(null))
    }
}
