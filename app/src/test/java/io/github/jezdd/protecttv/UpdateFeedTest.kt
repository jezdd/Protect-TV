package io.github.jezdd.protecttv

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UpdateFeedTest {
    @get:Rule val tmp = TemporaryFolder()

    // ---- versions ----

    @Test fun parsesVersions() {
        assertEquals(listOf(1, 2, 3), UpdateLogic.parseVersion("v1.2.3"))
        assertEquals(listOf(1, 2, 3), UpdateLogic.parseVersion("1.2.3"))
        assertEquals(listOf(1, 2, 3), UpdateLogic.parseVersion(" V1.2.3 "))
        assertEquals(listOf(2), UpdateLogic.parseVersion("2"))
        assertEquals(listOf(1, 10), UpdateLogic.parseVersion("1.10"))
    }

    @Test fun refusesGarbageVersions() {
        for (t in listOf(null, "", "v", "abc", "1.2.3-rc1", "1.2.3+4", "1..2", "1.2.3.4", "1.100.0", "1.0.100", "-1.0", "v1.2.x", "1,2", "99999999.0")) {
            assertNull("[$t]", UpdateLogic.parseVersion(t))
        }
    }

    @Test fun comparesVersions() {
        assertTrue(UpdateLogic.isNewer("1.10", "1.9"))
        assertFalse(UpdateLogic.isNewer("1.9", "1.10"))
        assertTrue(UpdateLogic.isNewer("v1.4.1", "1.4.0"))
        assertFalse(UpdateLogic.isNewer("1.4.0", "1.4.0"))
        assertFalse(UpdateLogic.isNewer("1.4", "1.4.0"))
        assertFalse(UpdateLogic.isNewer("1.4.0", "1.4"))
        assertTrue(UpdateLogic.isNewer("2", "1.99.99"))
        assertFalse(UpdateLogic.isNewer("garbage", "1.0.0"))
        assertFalse(UpdateLogic.isNewer("2.0.0", "garbage"))
        assertFalse(UpdateLogic.isNewer("2.0.0", null))
        assertEquals("1.2.3", UpdateLogic.versionText("v1.2.3"))
    }

    // ---- release and asset ----

    private fun asset(name: String, tag: String = "v1.5.0", size: Long = 1000, url: String? = null) =
        """{"name":"$name","size":$size,"state":"uploaded","browser_download_url":"${url ?: "https://github.com/jezdd/Protect-TV/releases/download/$tag/$name"}"}"""

    private fun release(tag: String = "v1.5.0", assets: List<String>, extra: String = "") =
        """{"tag_name":"$tag","draft":false,"prerelease":false,"assets":[${assets.joinToString(",")}]$extra}"""

    @Test fun ignoresDraftsAndPrereleases() {
        assertNull(UpdateLogic.parseRelease("""{"tag_name":"v9.0.0","draft":true,"assets":[]}"""))
        assertNull(UpdateLogic.parseRelease("""{"tag_name":"v9.0.0","prerelease":true,"assets":[]}"""))
        assertNull(UpdateLogic.parseRelease("not json"))
        assertNull(UpdateLogic.parseRelease("""{"name":"x"}"""))
        assertNull(UpdateLogic.parseRelease("""{"tag_name":5}"""))
    }

    @Test fun choosesTheNamedAsset() {
        val r = UpdateLogic.parseRelease(release(assets = listOf(asset("other.apk"), asset("ProtectTV-1.5.0.apk"), asset("notes.txt"))))!!
        assertEquals("ProtectTV-1.5.0.apk", UpdateLogic.chooseAsset("1.5.0", r.assets)?.name)
    }

    @Test fun fallsBackToTheOnlyApk() {
        val r = UpdateLogic.parseRelease(release(assets = listOf(asset("app.apk"), asset("notes.txt"))))!!
        assertEquals("app.apk", UpdateLogic.chooseAsset("1.5.0", r.assets)?.name)
    }

    @Test fun refusesAmbiguousOrMissingApks() {
        val two = UpdateLogic.parseRelease(release(assets = listOf(asset("a.apk"), asset("b.apk"))))!!
        assertNull(UpdateLogic.chooseAsset("1.5.0", two.assets))
        val none = UpdateLogic.parseRelease(release(assets = listOf(asset("notes.txt"))))!!
        assertNull(UpdateLogic.chooseAsset("1.5.0", none.assets))
        // The wrong version's file name is not "the" file; with two apks there is no fallback either.
        val wrong = UpdateLogic.parseRelease(release(assets = listOf(asset("ProtectTV-1.4.0.apk"), asset("b.apk"))))!!
        assertNull(UpdateLogic.chooseAsset("1.5.0", wrong.assets))
    }

    @Test fun refusesOversizedAndEmptyAssets() {
        val r = UpdateLogic.parseRelease(release(assets = listOf(asset("ProtectTV-1.5.0.apk", size = UpdateLogic.MAX_APK_BYTES + 1))))!!
        assertNull(UpdateLogic.chooseAsset("1.5.0", r.assets))
        val z = UpdateLogic.parseRelease(release(assets = listOf(asset("ProtectTV-1.5.0.apk", size = 0))))!!
        assertNull(UpdateLogic.chooseAsset("1.5.0", z.assets))
    }

    @Test fun dropsAssetsWithForeignAddresses() {
        val hostile = listOf(
            "https://evil.example/jezdd/Protect-TV/releases/download/v1.5.0/ProtectTV-1.5.0.apk",
            "http://github.com/jezdd/Protect-TV/releases/download/v1.5.0/ProtectTV-1.5.0.apk",
            "https://github.com/someone/Protect-TV/releases/download/v1.5.0/ProtectTV-1.5.0.apk",
            "https://github.com/jezdd/Protect-TV/releases/download/v1.4.0/ProtectTV-1.5.0.apk",
            "https://github.com/jezdd/Protect-TV/releases/download/v1.5.0/ProtectTV-1.5.0.apk?x=1",
            "https://user@github.com/jezdd/Protect-TV/releases/download/v1.5.0/ProtectTV-1.5.0.apk",
        )
        for (u in hostile) {
            val r = UpdateLogic.parseRelease(release(assets = listOf(asset("ProtectTV-1.5.0.apk", url = u))))!!
            assertTrue(u, r.assets.isEmpty())
        }
        val missing = UpdateLogic.parseRelease(release(assets = listOf("""{"name":"ProtectTV-1.5.0.apk","size":5}""")))!!
        assertTrue(missing.assets.isEmpty())
    }

    @Test fun dropsUnfinishedAndOddlyNamedAssets() {
        val unfinished = """{"name":"ProtectTV-1.5.0.apk","size":5,"state":"starter","browser_download_url":"https://github.com/jezdd/Protect-TV/releases/download/v1.5.0/ProtectTV-1.5.0.apk"}"""
        assertTrue(UpdateLogic.parseRelease(release(assets = listOf(unfinished)))!!.assets.isEmpty())
        val odd = asset("../x.apk")
        assertTrue(UpdateLogic.parseRelease(release(assets = listOf(odd)))!!.assets.isEmpty())
    }

    @Test fun offersOnlyNewerVersionsWithAFile() {
        val r = UpdateLogic.parseRelease(release(assets = listOf(asset("ProtectTV-1.5.0.apk"))))
        assertEquals("1.5.0", UpdateLogic.offer(r, "1.4.0")?.version)
        assertNull(UpdateLogic.offer(r, "1.5.0"))
        assertNull(UpdateLogic.offer(r, "1.6.0"))
        assertNull(UpdateLogic.offer(r, "1.4.0-debug"))
        assertNull(UpdateLogic.offer(null, "1.4.0"))
        assertNull(UpdateLogic.offer(UpdateLogic.parseRelease(release(assets = emptyList())), "1.4.0"))
        // A tag that isn't a plain version is never offered, whatever it contains.
        assertNull(UpdateLogic.offer(UpdateLogic.parseRelease(release(tag = "v1.5.0-rc1", assets = listOf(asset("ProtectTV-1.5.0.apk", tag = "v1.5.0-rc1")))), "1.4.0"))
    }

    @Test fun readsTheDigestOnlyWhenWellFormed() {
        val good = "a".repeat(64)
        assertEquals(good, UpdateLogic.expectedSha256(ReleaseAsset("a.apk", 1, "u", "sha256:$good")))
        assertEquals(good, UpdateLogic.expectedSha256(ReleaseAsset("a.apk", 1, "u", " SHA256:${good.uppercase()} ".lowercase())))
        assertNull(UpdateLogic.expectedSha256(ReleaseAsset("a.apk", 1, "u", "sha256:zz")))
        assertNull(UpdateLogic.expectedSha256(ReleaseAsset("a.apk", 1, "u", null)))
    }

    // ---- the guard: table driven ----

    private val apiOk = "https://api.github.com/repos/jezdd/Protect-TV/releases/latest"
    private val webOk = "https://github.com/jezdd/Protect-TV/releases/download/v1.5.0/ProtectTV-1.5.0.apk"

    @Test fun apiRule() {
        val allowed = listOf(apiOk)
        val denied = listOf(
            "http://api.github.com/repos/jezdd/Protect-TV/releases/latest",
            "https://api.github.com:8443/repos/jezdd/Protect-TV/releases/latest",
            "https://api.github.com/repos/jezdd/Protect-TV/releases",
            "https://api.github.com/repos/jezdd/Protect-TV/releases/latest/x",
            "https://api.github.com/repos/jezdd/Protect-TV/releases/latest?x=1",
            "https://api.github.com/repos/other/Protect-TV/releases/latest",
            "https://api.github.com/repos/jezdd/Other/releases/latest",
            "https://api.github.com/repos/jezdd/protect-tv/releases/latest",
            "https://api.github.com/repos/jezdd/Protect-TV/releases/latest%2f..",
            "https://api.github.com/user",
            "https://api.github.com.evil.com/repos/jezdd/Protect-TV/releases/latest",
            "https://evil-api.github.com/repos/jezdd/Protect-TV/releases/latest",
            "https://user:pw@api.github.com/repos/jezdd/Protect-TV/releases/latest",
            "https://api.github.com@evil.com/repos/jezdd/Protect-TV/releases/latest",
            "https://api.github.com./repos/jezdd/Protect-TV/releases/latest",
            "https://github.com/repos/jezdd/Protect-TV/releases/latest",
        )
        for (u in allowed) assertTrue(u, UpdateLogic.apiAllowed("GET", u.toHttpUrl()))
        for (u in denied) assertFalse(u, UpdateLogic.apiAllowed("GET", u.toHttpUrl()))
        assertFalse(UpdateLogic.apiAllowed("POST", apiOk.toHttpUrl()))
        assertFalse(UpdateLogic.apiAllowed("HEAD", apiOk.toHttpUrl()))
    }

    @Test fun webRule() {
        val allowed = listOf(webOk, "https://github.com/jezdd/Protect-TV/releases/download/1.5.0/ProtectTV-1.5.0.apk")
        val denied = listOf(
            "http://github.com/jezdd/Protect-TV/releases/download/v1.5.0/a.apk",
            "https://github.com/jezdd/Protect-TV/releases/download/v1.5.0/a.apk?x=1",
            "https://github.com/jezdd/Protect-TV/releases/download/v1.5.0",
            "https://github.com/jezdd/Protect-TV/releases/download/v1.5.0/",
            "https://github.com/jezdd/Protect-TV/releases/download/v1.5.0/x/a.apk",
            "https://github.com/jezdd/Protect-TV/releases/download/../../../evil/x/a.apk",
            "https://github.com/jezdd/Protect-TV/releases/download/v1.5.0/%2e%2e/a.apk",
            "https://github.com/jezdd/Protect-TV/releases/download/v1.5.0/a%2fb.apk",
            "https://github.com/jezdd/Protect-TV/releases/tag/v1.5.0",
            "https://github.com/jezdd/Protect-TV/archive/v1.5.0.zip",
            "https://github.com/evil/Protect-TV/releases/download/v1.5.0/a.apk",
            "https://github.com/jezdd/Protect-TV-fork/releases/download/v1.5.0/a.apk",
            "https://www.github.com/jezdd/Protect-TV/releases/download/v1.5.0/a.apk",
            "https://evil-github.com/jezdd/Protect-TV/releases/download/v1.5.0/a.apk",
            "https://github.com.evil.com/jezdd/Protect-TV/releases/download/v1.5.0/a.apk",
            "https://github.com:444/jezdd/Protect-TV/releases/download/v1.5.0/a.apk",
            "https://u@github.com/jezdd/Protect-TV/releases/download/v1.5.0/a.apk",
            "https://github.com/jezdd/Protect-TV/releases/download/v1.5.0/a.apk#frag",
        )
        for (u in allowed) assertTrue(u, UpdateLogic.webAllowed("GET", u.toHttpUrl()))
        for (u in denied) assertFalse(u, UpdateLogic.webAllowed("GET", u.toHttpUrl()))
        assertFalse(UpdateLogic.webAllowed("POST", webOk.toHttpUrl()))
    }

    @Test fun cdnRule() {
        val allowed = listOf(
            "https://objects.githubusercontent.com/github-production-release-asset/1?X-Amz-Signature=abc",
            "https://release-assets.githubusercontent.com/a/b?sig=1",
            "https://a.b.githubusercontent.com/x",
        )
        val denied = listOf(
            "http://objects.githubusercontent.com/x",
            "https://objects.githubusercontent.com:8443/x",
            "https://githubusercontent.com/x",
            "https://.githubusercontent.com/x",
            "https://evil-githubusercontent.com/x",
            "https://evilgithubusercontent.com/x",
            "https://objects.githubusercontent.com.evil.com/x",
            "https://objects.githubusercontent.com@evil.com/x",
            "https://evil.com/objects.githubusercontent.com/x",
            "https://evil.com/?h=objects.githubusercontent.com",
            "https://user:pw@objects.githubusercontent.com/x",
            "https://objects.githubusercontent.com/x#f",
            "https://github.com/x",
            "https://api.github.com/x",
            "https://objects.github.io/x",
            "https://192.168.1.1/x",
            "https://[::1]/x",
        )
        for (u in allowed) assertTrue(u, UpdateLogic.cdnAllowed("GET", u.toHttpUrl()))
        for (u in denied) assertFalse(u, runCatching { UpdateLogic.cdnAllowed("GET", u.toHttpUrl()) }.getOrDefault(false))
        assertFalse(UpdateLogic.cdnAllowed("PUT", allowed[0].toHttpUrl()))
    }

    @Test fun redirectTargets() {
        assertNotNull(UpdateLogic.redirectTarget("https://objects.githubusercontent.com/x?sig=1"))
        assertNotNull(UpdateLogic.redirectTarget("  HTTPS://objects.githubusercontent.com/x "))
        for (l in listOf(null, "", "   ", "/relative/path", "//objects.githubusercontent.com/x", "http://objects.githubusercontent.com/x",
            "https://evil.com/x", "https://evil-githubusercontent.com/x", "https://objects.githubusercontent.com@evil.com/x",
            "ftp://objects.githubusercontent.com/x", "https://api.github.com/repos/jezdd/Protect-TV/releases/latest",
            "https://objects.githubusercontent.com/" + "a".repeat(5000))) {
            assertNull("[$l]", UpdateLogic.redirectTarget(l))
        }
    }

    @Test fun guardRefusesCredentialsAndAnyOtherHost() {
        val seen = ArrayList<String>()
        val terminal = Interceptor { chain -> seen += chain.request().url.toString(); respond(chain, 200, "{}") }
        val client = UpdateHttp.mainClient(terminal)
        fun status(req: okhttp3.Request): String = try { client.newCall(req).execute().use { "ok" } } catch (e: RequestBlockedException) { "blocked" }
        assertEquals("ok", status(okhttp3.Request.Builder().url(apiOk).build()))
        assertEquals("blocked", status(okhttp3.Request.Builder().url(apiOk).header("Authorization", "Bearer x").build()))
        assertEquals("blocked", status(okhttp3.Request.Builder().url(apiOk).header("Cookie", "a=b").build()))
        assertEquals("blocked", status(okhttp3.Request.Builder().url(apiOk).post("x".toRequestBodyForTest()).build()))
        assertEquals("blocked", status(okhttp3.Request.Builder().url("https://192.168.1.10/proxy/protect").build()))
        assertEquals("blocked", status(okhttp3.Request.Builder().url("https://example.com/").build()))
        assertEquals(listOf(apiOk), seen)
        val cdn = UpdateHttp.cdnClient(terminal)
        assertEquals("blocked", try { cdn.newCall(okhttp3.Request.Builder().url(apiOk).build()).execute().close(); "ok" } catch (e: RequestBlockedException) { "blocked" })
    }

    private fun String.toRequestBodyForTest() = okhttp3.RequestBody.create(null, this)

    @Test fun clientsAreBuiltFromNothing() {
        for (c in listOf(UpdateHttp.mainClient(), UpdateHttp.cdnClient())) {
            assertFalse(c.followRedirects)
            assertFalse(c.followSslRedirects)
            assertEquals(okhttp3.Authenticator.NONE, c.authenticator)
            assertEquals(okhttp3.CookieJar.NO_COOKIES, c.cookieJar)
            assertEquals(1, c.interceptors.size)
            assertEquals(GuardInterceptor::class.java, c.interceptors[0].javaClass)
            assertEquals(1, c.networkInterceptors.size)
            assertEquals(null, c.certificatePinner.pins.firstOrNull())
            assertEquals(okhttp3.OkHttpClient().hostnameVerifier.javaClass, c.hostnameVerifier.javaClass)
        }
    }

    @Test fun updateCodeNeverTouchesTheConsoleSide() {
        val dir = File("src/main/java/io/github/jezdd/protecttv")
        val files = listOf("UpdateFeed.kt", "UpdateController.kt", "UpdatePlatform.kt", "UpdateUi.kt").map { File(dir, it) }
        for (f in files) {
            assertTrue("missing ${f.path}", f.exists())
            val text = f.readText()
            for (word in listOf("Console" + "Http", "apiKey", "settings.host", "AppSettings", "Pins")) {
                assertFalse("${f.name} mentions $word", text.contains(word))
            }
        }
    }

    // ---- rate limits ----

    @Test fun rateLimits() {
        val now = 1_000_000_000_000L
        val min = UpdateLogic.MIN_RATE_LIMIT_WAIT_MS
        val max = UpdateLogic.MAX_RATE_LIMIT_WAIT_MS
        // Retry-After wins.
        assertEquals(now + 120_000, UpdateLogic.rateLimitUntil(429, "120", null, null, now))
        assertEquals(now + 120_000, UpdateLogic.rateLimitUntil(403, "120", "5", "1", now))
        // Exhausted quota waits for the reset time.
        val reset = (now + 600_000) / 1000
        assertEquals(reset * 1000, UpdateLogic.rateLimitUntil(403, null, "0", reset.toString(), now))
        // 429 without any hint, and 403 exhausted without reset: a default wait.
        assertEquals(now + UpdateLogic.DEFAULT_RATE_LIMIT_WAIT_MS, UpdateLogic.rateLimitUntil(429, null, null, null, now))
        assertEquals(now + UpdateLogic.DEFAULT_RATE_LIMIT_WAIT_MS, UpdateLogic.rateLimitUntil(403, null, "0", null, now))
        // Bounded: never less than a minute, never more than a day.
        assertEquals(now + min, UpdateLogic.rateLimitUntil(429, "0", null, null, now))
        assertEquals(now + min, UpdateLogic.rateLimitUntil(403, null, "0", (now / 1000 - 5000).toString(), now))
        assertEquals(now + max, UpdateLogic.rateLimitUntil(429, "99999999", null, null, now))
        assertEquals(now + max, UpdateLogic.rateLimitUntil(403, null, "0", (now / 1000 + 10_000_000).toString(), now))
        // Not a rate limit: a plain 403, other codes, garbage headers.
        assertNull(UpdateLogic.rateLimitUntil(403, null, "7", "123", now))
        assertNull(UpdateLogic.rateLimitUntil(403, null, null, null, now))
        assertNull(UpdateLogic.rateLimitUntil(200, "10", "0", null, now))
        assertNull(UpdateLogic.rateLimitUntil(500, "10", null, null, now))
        assertEquals(now + UpdateLogic.DEFAULT_RATE_LIMIT_WAIT_MS, UpdateLogic.rateLimitUntil(429, "soon", "x", "y", now))
    }

    // ---- certificates ----

    @Test fun signerComparison() {
        val a = byteArrayOf(1, 2, 3)
        val b = byteArrayOf(4, 5, 6)
        assertTrue(UpdateLogic.sameSigners(listOf(a), listOf(a.copyOf())))
        assertTrue(UpdateLogic.sameSigners(listOf(a, b), listOf(b, a)))
        assertFalse(UpdateLogic.sameSigners(listOf(a), listOf(b)))
        assertFalse(UpdateLogic.sameSigners(listOf(a), listOf(a, b)))
        assertFalse(UpdateLogic.sameSigners(listOf(a, b), listOf(a)))
        assertFalse(UpdateLogic.sameSigners(emptyList(), emptyList()))
        assertFalse(UpdateLogic.sameSigners(listOf(a), emptyList()))
        assertFalse(UpdateLogic.sameSigners(emptyList(), listOf(a)))
        assertFalse(UpdateLogic.sameSigners(listOf(ByteArray(0)), listOf(ByteArray(0))))
    }

    private val cert = byteArrayOf(9, 9, 9)
    private fun verify(
        apk: ApkInfo?, own: List<ByteArray> = listOf(cert), code: Long = 10400, pkg: String = "io.github.jezdd.protecttv",
        offered: String = "1.5.0", sha: String = "ab", expected: String? = null,
    ) = UpdateLogic.verify(pkg, code, own, apk, offered, sha, expected)

    private fun apk(pkg: String = "io.github.jezdd.protecttv", name: String? = "1.5.0", code: Long = 10500, signers: List<ByteArray> = listOf(cert)) =
        ApkInfo(pkg, name, code, signers)

    @Test fun verifyAcceptsOnlyTheRightFile() {
        assertNull(verify(apk()))
        assertEquals(UpdateFailure.NOT_AN_APP, verify(null))
        assertEquals(UpdateFailure.WRONG_APP, verify(apk(pkg = "com.evil.app")))
        assertEquals(UpdateFailure.WRONG_APP, verify(apk(), pkg = ""))
        assertEquals(UpdateFailure.NOT_NEWER, verify(apk(code = 10400)))
        assertEquals(UpdateFailure.NOT_NEWER, verify(apk(code = 1)))
        assertEquals(UpdateFailure.NOT_NEWER, verify(apk(), code = 0))
        assertEquals(UpdateFailure.MISLABELED, verify(apk(name = "1.4.9")))
        assertEquals(UpdateFailure.MISLABELED, verify(apk(name = null)))
        assertEquals(UpdateFailure.SIGNER_UNKNOWN, verify(apk(signers = emptyList())))
        assertEquals(UpdateFailure.SIGNER_UNKNOWN, verify(apk(), own = emptyList()))
        assertEquals(UpdateFailure.SIGNER_MISMATCH, verify(apk(signers = listOf(byteArrayOf(1)))))
        assertEquals(UpdateFailure.SIGNER_MISMATCH, verify(apk(signers = listOf(cert, byteArrayOf(1)))))
        assertEquals(UpdateFailure.HASH_MISMATCH, verify(apk(), sha = "ab", expected = "cd"))
        assertNull(verify(apk(), sha = "AB", expected = "ab"))
    }

    @Test fun userAgentNamesTheAppAndRepository() {
        assertEquals("ProtectTV/1.4.0 (+https://github.com/jezdd/Protect-TV)", UpdateLogic.userAgent("1.4.0"))
        assertEquals("ProtectTV/unknown (+https://github.com/jezdd/Protect-TV)", UpdateLogic.userAgent("\r\n"))
    }

    @Test fun schedule() {
        val day = UpdateLogic.CHECK_INTERVAL_MS
        assertTrue(UpdateLogic.dueForCheck(1000, 0))
        assertFalse(UpdateLogic.dueForCheck(1000, 5000))
        assertTrue(UpdateLogic.dueForCheck(5000, 5000))
        assertTrue(UpdateLogic.dueForCheck(1000, 1000 + day + 1)) // the clock went backwards
    }

    // ---- the source over a fake network ----

    private fun respond(chain: Interceptor.Chain, code: Int, body: String, headers: Map<String, String> = emptyMap()): Response =
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x")
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .body(body.toResponseBody()).build()

    private fun source(main: (okhttp3.Request) -> Triple<Int, String, Map<String, String>>, cdn: (okhttp3.Request) -> Triple<Int, String, Map<String, String>> = main) =
        GithubUpdateSource(
            "1.4.0",
            { UpdateHttp.mainClient(Interceptor { c -> main(c.request()).let { (code, body, h) -> respond(c, code, body, h) } }) },
            { UpdateHttp.cdnClient(Interceptor { c -> cdn(c.request()).let { (code, body, h) -> respond(c, code, body, h) } }) },
        )

    @Test fun latestSendsTheHonestHeadersOnly() = runBlocking {
        var seen: okhttp3.Request? = null
        val s = source({ req -> seen = req; Triple(200, release(assets = listOf(asset("ProtectTV-1.5.0.apk"))), emptyMap()) })
        val r = s.latest(0) as LatestResult.Ok
        assertEquals("v1.5.0", r.release?.tag)
        val req = seen!!
        assertEquals("GET", req.method)
        assertEquals("application/vnd.github+json", req.header("Accept"))
        assertEquals("ProtectTV/1.4.0 (+https://github.com/jezdd/Protect-TV)", req.header("User-Agent"))
        assertEquals(setOf("Accept", "User-Agent", "X-GitHub-Api-Version"), req.headers.names())
        assertEquals(apiOk, req.url.toString())
    }

    @Test fun latestMapsFailures() = runBlocking {
        suspend fun run(code: Int, body: String = "{}", h: Map<String, String> = emptyMap()) = source({ Triple(code, body, h) }).latest(1_000_000)
        assertEquals(UpdateFailure.NOT_FOUND, (run(404) as LatestResult.Failed).reason)
        assertEquals(UpdateFailure.BAD_REPLY, (run(500) as LatestResult.Failed).reason)
        assertEquals(UpdateFailure.BAD_REPLY, (run(200, "<html>") as LatestResult.Failed).reason)
        val limited = run(403, "{}", mapOf("Retry-After" to "120")) as LatestResult.Failed
        assertEquals(UpdateFailure.RATE_LIMITED, limited.reason)
        assertEquals(1_000_000L + 120_000L, limited.retryAtMs)
        assertEquals(UpdateFailure.RATE_LIMITED, (run(429) as LatestResult.Failed).reason)
        assertEquals(null, (run(500) as LatestResult.Failed).retryAtMs)
        assertEquals(null, (run(200, "{\"tag_name\":\"v9.0.0\",\"draft\":true}") as LatestResult.Ok).release)
    }

    private val goodAsset get() = ReleaseAsset("ProtectTV-1.5.0.apk", 5, webOk)
    private val cdnUrl = "https://objects.githubusercontent.com/x?sig=1"

    @Test fun downloadFollowsOneCheckedRedirectOnly() = runBlocking {
        val hops = ArrayList<String>()
        val s = source(
            { req -> hops += "web:${req.url}"; Triple(302, "", mapOf("Location" to cdnUrl)) },
            { req -> hops += "cdn:${req.url}"; Triple(200, "hello", emptyMap()) },
        )
        val dest = File(tmp.root, "u/update.apk")
        val progress = ArrayList<Long>()
        val r = s.download(goodAsset, dest) { progress += it }
        assertTrue(r.toString(), r is DownloadResult.Ok)
        assertEquals(UpdateLogic.sha256Hex("hello".toByteArray()), (r as DownloadResult.Ok).sha256)
        assertEquals(listOf("web:$webOk", "cdn:$cdnUrl"), hops)
        assertEquals("hello", dest.readText())
        assertEquals(5L, progress.last())
    }

    @Test fun downloadRefusesBadRedirects() = runBlocking {
        for (loc in listOf("https://evil.com/x", "https://evil-githubusercontent.com/x", "http://objects.githubusercontent.com/x", "/relative", "https://objects.githubusercontent.com@evil.com/x")) {
            val hops = ArrayList<String>()
            val s = source({ req -> hops += req.url.toString(); Triple(302, "", mapOf("Location" to loc)) })
            val dest = File(tmp.root, "d.apk")
            val r = s.download(goodAsset, dest) {}
            assertEquals(loc, DownloadResult.Failed(UpdateFailure.BLOCKED), r)
            assertEquals(listOf(webOk), hops)
            assertFalse(dest.exists())
        }
        // No redirect at all, a missing Location, and errors.
        for (code in listOf(200, 404, 403, 500)) {
            val r = source({ Triple(code, "x", emptyMap()) }).download(goodAsset, File(tmp.root, "e.apk")) {}
            assertTrue("$code", r is DownloadResult.Failed)
        }
        assertEquals(DownloadResult.Failed(UpdateFailure.BLOCKED), source({ Triple(302, "", emptyMap()) }).download(goodAsset, File(tmp.root, "f.apk")) {})
    }

    @Test fun downloadRefusesForeignAssetAddresses() = runBlocking {
        var calls = 0
        val s = source({ calls++; Triple(200, "x", emptyMap()) })
        val r = s.download(ReleaseAsset("a.apk", 5, "https://evil.com/a.apk"), File(tmp.root, "g.apk")) {}
        assertEquals(DownloadResult.Failed(UpdateFailure.BLOCKED), r)
        assertEquals(0, calls)
    }

    @Test fun downloadChecksSizeAndCleansUp() = runBlocking {
        fun s(body: String, code: Int = 200) = source({ Triple(302, "", mapOf("Location" to cdnUrl)) }, { Triple(code, body, emptyMap()) })
        val dest = File(tmp.root, "h.apk")
        assertEquals(DownloadResult.Failed(UpdateFailure.INCOMPLETE), s("hell").download(goodAsset, dest) {})
        assertFalse(dest.exists())
        assertEquals(DownloadResult.Failed(UpdateFailure.INCOMPLETE), s("hello!").download(goodAsset, dest) {})
        assertFalse(dest.exists())
        assertEquals(DownloadResult.Failed(UpdateFailure.INCOMPLETE), s("hello", 302).download(goodAsset, dest) {})
        assertFalse(dest.exists())
        assertTrue(s("hello").download(goodAsset, dest) {} is DownloadResult.Ok)
        assertTrue(dest.exists())
    }

    @Test fun blockBoundedAgainstClockChanges() {
        val max = UpdateLogic.MAX_RATE_LIMIT_WAIT_MS
        assertTrue(UpdateLogic.isBlocked(1000, 1000 + 3_600_000))
        assertTrue(UpdateLogic.isBlocked(1000, 1000 + max))
        assertFalse(UpdateLogic.isBlocked(1000, 1000 + max + 1))
        assertFalse(UpdateLogic.isBlocked(1000, 1000))
        assertFalse(UpdateLogic.isBlocked(1000, 0))
    }

    @Test fun pickSignersPerApiLevel() {
        val a = listOf(byteArrayOf(1)); val b = listOf(byteArrayOf(2))
        // API 28: signingInfo null on the archive, legacy list present.
        assertEquals(a, UpdateLogic.pickSigners(28, null, a))
        assertEquals(a, UpdateLogic.pickSigners(28, b, a)) // legacy wins on 28 for both files
        assertEquals(b, UpdateLogic.pickSigners(28, b, emptyList())) // fallback
        assertEquals(b, UpdateLogic.pickSigners(29, b, a))
        assertEquals(a, UpdateLogic.pickSigners(29, null, a))
        assertEquals(a, UpdateLogic.pickSigners(26, null, a))
        assertTrue(UpdateLogic.pickSigners(28, null, null).isEmpty())
        assertTrue(UpdateLogic.pickSigners(34, emptyList(), emptyList()).isEmpty())
    }
}
